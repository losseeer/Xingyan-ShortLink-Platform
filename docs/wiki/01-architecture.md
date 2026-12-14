# 01 · 整体架构

> 本文回答：系统分成几层？进程如何拆分？请求怎么流？模块之间允许谁依赖谁？
> 代码现状对应 M5 收口后的仓库（2026-11）。

---

## 1. 分层架构

```
┌───────────────────────────────────────────────────────────────────────┐
│  接入层（唯一对外入口）                                                  │
│  Nginx  :80  按 Host(server_name) + Path 分流；数据面 upstream 轮询      │
│         :443 mock 购票页（自签证书）   :8081 看板静态托管 + 同源反代统计  │
├───────────────────────────────────────────────────────────────────────┤
│  展示层                                                                 │
│  sl-console-web（Vue 3 + ECharts，三页只读：链接列表 / 渠道漏斗 / 双指标）│
├───────────────────────────────────────────────────────────────────────┤
│  管理面（control plane）                                                │
│  sl-gateway :8010 ── HMAC 验签 / 时间戳窗口 / nonce 防重放 ──> sl-admin │
│  sl-admin  :8030   链接签发与治理、规则编译、短码池、outbox、配额对账     │
├───────────────────────────────────────────────────────────────────────┤
│  数据面（data plane，与管理面物理隔离）                                  │
│  sl-jump :8020 ×2  route → status/过期 → UA 分类 → 频控 → 配额扣减       │
│                    → 一级决策 → 归因拼接 → ClickEvent → 302 / 中间页      │
│                    事件投递 Kafka / 失败落本地 WAL（不阻塞响应）          │
├───────────────────────────────────────────────────────────────────────┤
│  事件链路（异步）                                                        │
│  sl-consumer :8040  批量消费 Kafka → ClickHouse 明细/聚合；5 条只读统计   │
│                     每 5 分钟把分钟桶回传给宣发平台（本机是 sl-mock）     │
├───────────────────────────────────────────────────────────────────────┤
│  外部系统等价物                                                          │
│  sl-mock :8050  归因回传接收（验签 + 校验和 + batch_id 幂等）+ 假订单      │
│                 扮演"宣发平台"，刻意不挂 nginx 对外路由                   │
├───────────────────────────────────────────────────────────────────────┤
│  数据层                                                                  │
│  MySQL 8   xsl_00/xsl_01（双分片轴）+ xsl_base（字典）+ xsl_mock（外部）   │
│  Redis 7   路由缓存/短码池/频控槽/配额计数/nonce/失效广播                  │
│  Kafka     shortlink-click（4 分区，键 short_code）+ shortlink-click-dlq  │
│  ClickHouse click_event(明细) + click_stat_minute(分钟聚合) + MV          │
└───────────────────────────────────────────────────────────────────────┘
```

**关键分层原则**：

1. **数据面不依赖管理面**。`sl-jump` 的请求链路完全不经过 `sl-gateway`/`sl-admin`，管理面宕机不影响存量短链跳转。
   这条约束由 Maven Enforcer 在**构建期强制**（见 [sl-jump/pom.xml](../../sl-jump/pom.xml) 的 `bannedDependencies`）。
2. **数据面默认多实例**。`jump ×2 + nginx upstream 轮询` 是无状态设计、滚动重启零中断、Pub/Sub 跨实例失效的物理前提。
3. **管理面读侧外置到 consumer**。统计与看板统一读 ClickHouse，管理面 MySQL 不参与统计查询。
4. **mock 是"外部系统"**。它有自己的库 `xsl_mock`、自己的端口 8050，不挂 nginx 对外路由——把它画在架构图里是为了让
   "点击 → 回传 → 订单"的闭环可验证，而不是当成平台的一部分。

---

## 2. 单机部署拓扑（Docker Compose）

`deploy/compose/docker-compose.yml` 有 14 个 service：**11 个常驻容器**（README 里"十一个容器全部 healthy"）、
1 个一次性 `kafka-init`、2 个 `observability` profile 下的可选组件。

| 容器 | 镜像 | 宿主端口 | 角色 |
|---|---|---|---|
| `mysql` | mysql:8.4 | 3307 | 单实例四库：`xsl_00`/`xsl_01`/`xsl_base`/`xsl_mock` |
| `redis` | redis:7.4-alpine | 6380 | 单实例；路由缓存、频控、配额、nonce、广播通道 |
| `kafka` | apache/kafka:3.8.1 | 9094 | KRaft 单节点，双 listener（容器内 `kafka:9092`） |
| `kafka-init` | apache/kafka:3.8.1 | — | 一次性：建 `shortlink-click`（4 分区）与 DLQ topic 后退出 0 |
| `clickhouse` | clickhouse/clickhouse-server:24.8 | 8123 / 9000 | 单节点单副本 |
| `gateway` | xsl/gateway:dev | 8110→8010 | 宿主 8010 被占用，故映射 8110 |
| `admin` | xsl/admin:dev | 8030 | 管理面 |
| `jump-1` / `jump-2` | xsl/jump:dev | 8020 / 8022 | 数据面双实例（宿主端口仅供直连调试） |
| `consumer` | xsl/consumer:dev | 8040 | 事件消费 + 统计查询 + 归因回传 |
| `mock` | xsl/mock:dev | 8050 | 宣发平台等价物 |
| `nginx` | nginx:1.27-alpine | 80 / 443 / 8081 | 唯一对外入口；看板与 mock 页也由它托管 |
| `prometheus` / `grafana` | — | 9090 / 3000 | 可选 `--profile observability` |

**依赖编排的关键点**：

- `consumer` 依赖 `kafka-init: service_completed_successfully`——topic 不存在时 spring-kafka 启动即抛
  `ConfigException` 并 crash-loop，一次性容器用"成功退出"语义表达。
- `jump-*` 的 `depends_on` **刻意不含 kafka**：事件通道不可达时必须继续 302（走 WAL）。
- `nginx` 对上游用 `service_started` 而非 `healthy`：nginx 只在启动时解析数据面 upstream 容器名；
  若配 healthy，验收里 kill 掉 jump-1 后 nginx 无法重启。
- `make up` 前置 `make tls`：443 上的 mock 购票页需要自签证书，缺证书 nginx 起不来。

---

## 3. 请求路由（Nginx 分流）

配置见 [20-routes.conf](../../deploy/compose/nginx/conf.d/20-routes.conf)、
[30-mock-page.conf](../../deploy/compose/nginx/conf.d/30-mock-page.conf)、
[40-console.conf](../../deploy/compose/nginx/conf.d/40-console.conf)。

```
Host = xy1/xy2/xy3.test :80
  /api/v1/stats/  ──> consumer:8040      统计查询（最长前缀优先）
  /api/           ──> gateway:8010 ──> admin:8030   管理面（HMAC 鉴权）
  /s/ 、 /{code}  ──> upstream xsl_jump   数据面（jump-1/jump-2 轮询）
Host 其他（default_server）→ 除 /healthz 外一律 444

:8081  xy1/xy2/xy3.test
  /            → sl-console-web 静态件（SPA fallback）
  /assets/     → 7d immutable；/index.html → no-store
  /api/v1/stats/ → consumer:8040（同源反代）
  /api/        → 404（看板不该碰写侧）

:443  mock.ticketsales.test → mock-ticket.html（query/fragment 由页内 JS 回显）
:80   mock.ticketsales.test → 同一张回显页（便于本地 http 调试）
```

要点：

- **数据面与管理面在 nginx 这一层就分流**，跳转链路不叠加管理面跳数。
- 控制面（gateway/admin）用 `resolver 127.0.0.11 valid=2s` + 变量 `proxy_pass` 自愈（容器 stop/start 后 IP 可能重分配）；
  数据面保留静态 `upstream` 块以换取 **LB + `proxy_next_upstream`**，代价是容器换 IP 后需 `make nginx-reload`。
- `xy1/xy2/xy3.test` 三个 `server_name` 指向同一组 location：**短码与域名无绑定，跨域通用**；真正决定新码用哪个域的是
  `xsl_base.domain_pool`（见 06 §7）。
- 看板单开 8081 而不是塞进 80：80 的 `/` 已被数据面占用，短码就在根路径。

---

## 4. 模块依赖关系

```
                      ┌──────────────────────────────┐
                      │  sl-common（无 Spring 依赖）  │  DTO / 错误码 / 纯工具 / 契约
                      └──────────────┬───────────────┘
        ┌──────────────┬─────────────┼──────────────┬──────────────┐
        ▼              ▼             ▼              ▼              ▼
   sl-gateway      sl-admin      sl-jump      sl-consumer       sl-mock
   (接入/鉴权)      (管理面)      (数据面)      (事件消费)      (外部平台)

   ✗ sl-jump ──不得依赖──> sl-admin / sl-gateway（Enforcer 构建期强制）

   sl-console-web（Vue 3 + Vite）不在 Maven reactor，`dist/` 不入库，由 nginx 静态托管
```

- 所有 Java 模块都依赖 `sl-common`；它是跨进程契约的收口处（`ClickEvent`、`RouteConfig`、`RouteRule`、
  `RiskContract`、`AttributionBatchCodec`、`HmacSigner`）。改这些类等于改公共契约。
- 唯一的**反向禁依赖**：`sl-jump` 不得依赖 `sl-admin`/`sl-gateway`（含传递依赖）。
- 因此 `sl-jump` **独立持有一份最小分片配置** [sharding.yaml](../../sl-jump/src/main/resources/sharding.yaml)
  （只声明 `link_route` 单表），无法复用 admin 的配置。
- `sl-mock` 只依赖 `sl-common`，不依赖任何业务模块——它扮演的是外部系统。

---

## 5. 架构决策要点（为什么这么设计）

| 决策 | 原因 |
|---|---|
| **只用 302，禁用 301** | 301 被浏览器/CDN 长期缓存后，后续点击不再经过服务端，点击统计与防刷全部失效，链接失效也无法服务端回收。 |
| **读写拆表 + 全局索引** | 初稿 `short_link` 按 `tenant_id` 分片、但跳转按 `short_code` 查询 → 每次跳转需广播全分片。修正为跳转只读 `link_route`（按 `short_code` 分片），管理面走 `short_link`（按 `tenant_id` 分片），`code_tenant_index` 做全局反查。 |
| **monorepo + 细粒度部署** | 仓库组织与架构粒度正交：是否"微服务"由进程边界决定，与放几个 git 仓库无关。 |
| **归因三字段进 `route_json` 快照** | 让数据面只读 `link_route` 单表即可拿到 channel/campaign/promoter，跳转链路无同步磁盘 IO。 |
| **事件投递失败落 WAL** | Kafka 不可达时不能阻塞 302，也不能丢归因数据；按天 JSONL 落盘 + 15s 重放（at-least-once + `event_id` 幂等消化重复）。 |
| **`event_id` + `ReplacingMergeTree` 幂等** | Kafka at-least-once 必然产生重复消费，读时 `FINAL` 去重即可，无需消费端强去重。 |
| **频控用固定槽而非滑动窗口** | 单键单脚本（INCR + 首次 EXPIRE）原子、无跨槽状态，多实例轮询不会低估计数；代价是窗口边界最坏放行约 2× 阈值，写进文档。 |
| **风险用"事实位 + 分数"两套语义** | `risk_flags` 回答发生了什么（bit0 频控 / bit1 UA 自动化 / bit2 无 Referer / bit3 机房段 / bit4 配额耗尽），分数只用于展示与排序；看板分类读位，`is_bot` 读阈值。把分数当"被拦下"会随规则分值静默换含义。 |
| **规则与特征表化（不写死在代码里）** | 动态路由规则、UA 特征、评分规则都是"行式真源 + 编译快照"：管理面维护行，jump 只读带 TTL 的内存快照，改一行不需要发版，跳转路径零数据库往返。 |

---

## 6. 相关文档

- 设计与 SLO 目标：[DESIGN.md](../DESIGN.md)
- 里程碑与任务拆解：[DEVELOPMENT_PLAN.md](../DEVELOPMENT_PLAN.md)、`docs/iterations/ITER-<M>.md`
- 模块细节：[02-modules.md](02-modules.md) → 关键类：[03-key-classes.md](03-key-classes.md)
- 存储与一致性：[04-data-model.md](04-data-model.md)
