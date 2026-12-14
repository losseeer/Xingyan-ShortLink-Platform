# 02 · 模块职责

> 本文回答：仓库里每个目录/模块负责什么？它的依赖与对外契约是什么？关键文件在哪？
> 类的逐个说明见 [03-key-classes.md](03-key-classes.md)。

模块命名口径：**目录 = Maven `artifactId` = Java 包末段**。父 pom 见 [pom.xml](../../pom.xml)，
reactor 是 **6 个 Java 模块**；另有 1 个不在 reactor 的前端 `sl-console-web`。

---

## 模块总表

| 模块 | Maven 坐标 | 职责一句话 | 关键依赖 |
|---|---|---|---|
| `sl-common` | `com.xingyan.shortlink:sl-common` | 共享内核：DTO、契约、错误码、纯工具（无 Spring） | 仅 jqwik（test） |
| `sl-gateway` | `...:sl-gateway` | 接入层：HMAC 签名鉴权 → 注入 `X-Tenant-Id` | spring-cloud-starter-gateway、redis-reactive |
| `sl-admin` | `...:sl-admin` | 管理面：签发/治理、规则编译、短码池、outbox、配额对账 | web、redis、jdbc、shardingsphere-jdbc |
| `sl-jump` | `...:sl-jump` | 数据面：302/中间页决议 + 频控 + 风险评分 + 事件投递 | web、redis、kafka、caffeine、shardingsphere-jdbc |
| `sl-consumer` | `...:sl-consumer` | 事件消费：批量幂等写 CH、5 条统计接口、归因回传、死信 | kafka、web |
| `sl-mock` | `...:sl-mock` | 宣发平台等价物：接收归因回传 + 假订单落库 | web、jdbc |
| `sl-console-web` | （npm） | 主办方看板：Vue 3 + ECharts 三页只读 | vue、echarts、vite |

---

## sl-common · 共享内核

**定位**：被所有模块依赖的纯 Java 库，**刻意不引入 Spring**（`pom.xml` 只有 junit + jqwik 两个 test 依赖），
保证任何模块都能安全复用。

**能力单元**（包 → 职责）：

| 包 | 类 | 职责 |
|---|---|---|
| `common.attribution` | `AttributionParamMerger` / `AttributionBatchCodec` / `AttributionStat` | 归因参数白名单拼接；回传批次的 `batch_id`/校验和算法；分钟桶 DTO |
| `common.codec` | `ShortCodeGenerator` | 不可预测短码（CSPRNG + Base62，长度 7） |
| `common.id` | `SnowflakeIdGenerator` | 单机版雪花 ID（含时钟回退处理） |
| `common.security` | `HmacSigner` | HMAC-SHA256 签名/验签、规范化串、时间戳窗口 |
| `common.admission` | `UrlAdmissionChecker` | origin/target 准入校验（https/白名单/禁 IP） |
| `common.route` | `RouteConfig` / `RouteRule` / `RouteCacheContract` | 路由快照、规则单元、缓存 version 契约 |
| `common.risk` | `RiskRule` / `RiskRuleType` / `RiskContract` / `IpRange` | 事实位定义、CIDR 匹配、规则快照通道 |
| `common.ua`（`common.route` 内） | `UaFeature` / `UaFeatureContract` / `UaClassifier` | UA 特征表词汇表与分类 |
| `common.event` | `ClickEvent` | 点击事件 DTO（与 CH 列一一对齐） |
| `common.error` / `common.api` | `ErrorCode` / `ApiResponse` | 统一错误码与响应信封 |

**关键契约**：`ClickEvent`、`RouteConfig`、`RouteRule`、`RiskContract` 是管理面/数据面/消费端之间的**跨进程契约**，
改动它们即改动公共契约，收口前必须重跑受影响链路的全部验收脚本。

---

## sl-gateway · 接入层

**定位**：管理面入口，负责**鉴权与身份注入**，不做业务。基于 WebFlux（响应式）。

**关键行为**（[HmacAuthFilter](../../sl-gateway/src/main/java/com/xingyan/shortlink/gateway/auth/HmacAuthFilter.java)）：

1. 只拦截 `path.startsWith("/api/")`；`xsl.auth.enabled=false` 时整体旁路。
2. 校验 `X-Api-Key / X-Timestamp / X-Nonce / X-Signature` 四个头齐备。
3. 时间戳窗口校验（±5 分钟），`nonce` 经 Redis `SETNX`（`sl:nonce:{apiKey}:{nonce}`，TTL 10 分钟）防重放。
4. 读请求体 → 计算规范化串 → `HmacSigner.verify`。
5. 用 `apiKey` 查 Redis Hash `sl:tenant:api` 得到 `tenant_id` → 以请求装饰器注入 `X-Tenant-Id` 转发给 admin。

**路由**：仅一条 `Path=/api/**` → `http://{XSL_ADMIN_HOST}:{XSL_ADMIN_PORT}`。`/s/**` 不经过 gateway。

**为什么 gateway 不依赖 MySQL**：租户字典走 Redis `sl:tenant:api`，与管理面数据源隔离，从第一天起成立。

---

## sl-admin · 管理面

**定位**：链接的**签发与治理**，是 `short_link`、`route_rule`、`outbox` 等元数据表的唯一写入口。

**核心能力**：

| 能力 | 落点 |
|---|---|
| 准入校验（https + 域名白名单） | `LinkService.create` + `UrlAdmissionChecker` |
| 短码分配（自定义 / 池租用） | `LinkService.allocateCode` + `ShortCodePoolService`（Redis List `sl:pool:{ns}`） |
| 事务写 `short_link` + `outbox`（同 `tenant_id` 分片轴） | `LinkTxWriter`（独立 bean，避免自调用绕过事务代理） |
| 补写 `link_route` + `code_tenant_index`（同 `short_code` 轴）+ 缓存 | `LinkService.insertRouteAndIndex` / `RouteCachePublisher` |
| 路由规则编译（行式真源 → 快照） | `RouteRuleService` + `PUT /api/v1/links/{code}/rules` |
| 生效域名选择（`domain_pool`） | `DomainPolicy`（30s 缓存；`status=0`，`weight DESC, domain ASC`） |
| 越权防护 | `LinkService.requireOwnership`（查 `code_tenant_index` 比对租户） |
| 创建幂等 | `IdempotencyFilter`（`Idempotency-Key` + Redis 24h 响应重放） |
| outbox 补偿 | `OutboxSyncService`（5s/轮、≤500 行、`version` 条件写、`max-retry=10`） |
| 配额对账 | `AccessQuotaReconciler`（60s 把 Redis 权威扣减镜像进 `link_route.access_used`） |
| 字典维护 | `RiskRuleController`、`UaFeatureController`（`/internal/*`，整体替换语义） |

**数据源**：经 ShardingSphere-JDBC（`jdbc:shardingsphere:classpath:sharding.yaml?placeholder-type=environment`），
配置见 [sharding.yaml](../../sl-admin/src/main/resources/sharding.yaml)（双分片轴，7 张分片表）；
字典库 `xsl_base` 走独立 JDBC（不注册为 Spring bean，见 `XslBase`）。

**内部接口**（不过 gateway、不加 HMAC，只供运维脚本/本机使用）：
`POST /internal/outbox/replay`、`GET|PUT /internal/risk/rules`、`GET|PUT /internal/ua/features`。

---

## sl-jump · 数据面

**定位**：**跳转决议 + 风险判定 + 事件投递**，无状态、可多实例，是整个系统的性能与可用性核心。
形态由 `xsl.jump.mode` 决定：`dynamic`（默认，按规则做一级决策）／`direct302`（回退成纯 302）。

**请求处理链**（[JumpChain](../../sl-jump/src/main/java/com/xingyan/shortlink/jump/JumpChain.java)，
两个实现 `Direct302Resolver` / `DynamicRouteResolver` 共用）：

```
route 存在性（三级读） → status / 过期 → UA 分类（容器 + 设备）
  → 频控（60s 固定槽，429） → access_limit 扣减（Lua，配额耗尽）
  → 一级决策（选 target） → 归因白名单拼接（一次） → ClickEvent 异步投递
  → 302 或 200 中间页（no-store）
```

顺序是语义：频控排在配额**之前**（否则刷量能自己烧光配额）、排在 status/过期**之后**（否则随机码探测会给每个猜测值建键）；
被频控拦下/配额耗尽的点击**仍然发事件**（置 bit0 / bit4），这样才能在看板上区分"被拦"与"没来"。

**三级读**（[RouteRepository](../../sl-jump/src/main/java/com/xingyan/shortlink/jump/route/RouteRepository.java)）：
`Caffeine(L1, 30s, 含空结果)` → `Redis sl:r:{code}`(L2) → `link_route` 回源(L3)；
空值标记 `sl:r:nx:{code}`(5min) 防穿透；回源写回用 Lua **version 比较**防旧值覆盖新值；
配置变更靠 Redis `xsl:route:evict` 广播清 L1。

**三层风控**：

| 层 | 组件 | 说明 |
|---|---|---|
| 频控 | `RateLimiter` | `(short_code, ip_hash)` 固定槽；Redis 不可用退化为进程内计数（`mode=local`） |
| 配额 | `AccessCounter` | `sl:cnt:{code}` Lua 原子扣减；键缺失按 `access_limit − 快照已用 − 缓冲` 重建 |
| 评分 | `RiskScorer` + `RiskService` | 规则来自 `xsl_base.risk_rule` 的 30s 快照；输出 `risk_score` + `risk_flags` + `feature_version` |

**事件投递**（`ClickEventProducer`）：`KafkaTemplate.send` 异步，分区键 `short_code`；
失败（回调异常或同步抛错）落 [WalQueue](../../sl-jump/src/main/java/com/xingyan/shortlink/jump/event/WalQueue.java)
（按天 JSONL），`@Scheduled` 每 15s + 启动时重放。

**回退开关**：`xsl.jump.mode` 用 `@ConditionalOnProperty` 在 `Direct302Resolver` 与 `DynamicRouteResolver` 之间选一，
两者共用 `JumpChain`，只有 `chooseTarget` 不同；部署侧靠 compose 透传 `XSL_JUMP_MODE`。

---

## sl-consumer · 事件链路

**定位**：Kafka → ClickHouse 的**批量幂等落库**，并提供统计查询、归因回传与死信转存。

| 能力 | 落点 |
|---|---|
| 批量消费 | `ClickEventBatchListener`：`batch=true`，`max-poll-records=5000`，`concurrency=4`，手动 ack |
| 写 CH | `ClickHouseWriter`：HTTP + `JSONEachRow`，`async_insert=1&wait_for_async_insert=1` |
| 死信 | `DeadLetterPublisher`：写不进 CH 的事件原样转 `shortlink-click-dlq`（带原 topic/partition/offset 头） |
| 统计查询 | `StatsController` + `StatsService`：5 条只读接口，全部读 `click_event FINAL` |
| 归因回传 | `AttributionPushService`：5 分钟一轮、回看 6 个已关闭分钟，POST 给宣发平台 |

**为什么统计读明细不读聚合表**：`click_stat_minute` 没有"被频控拦下"这一档，而渠道视图必须有第三档；
聚合表还依赖 `async_insert` 的后台合并，未合并时行数不是稳定量。

---

## sl-mock · 宣发平台等价物

**定位**：让"点击 → 回传 → 订单"的外循环在单机上可验证的**外部系统替身**，端口 8050，库 `xsl_mock`。

| 能力 | 接口 | 语义 |
|---|---|---|
| 接收归因回传 | `POST /mock/attribution/batches` | 服务端重算校验和与 `batch_id`；同 `batch_id` 重投只加 `times_received` |
| 批次台账 | `GET /mock/attribution/batches` | 收到过哪些批次、窗口、内容 hash |
| 桶级最终值 | `GET /mock/attribution/stats` | 迟到变全的新版是**覆盖**而不是被幂等丢弃 |
| 假订单 | `POST /mock/orders`、`GET /mock/orders` | `order_id` 幂等，重复提交只加 `times_submitted` |

---

## sl-console-web · 主办方看板

Vue 3 + Vite + ECharts，**三页只读**：[LinkList](../../sl-console-web/src/views/LinkList.vue)（点击统计列表）、
[ChannelFunnel](../../sl-console-web/src/views/ChannelFunnel.vue)（渠道漏斗）、
[DualMetric](../../sl-console-web/src/views/DualMetric.vue)（有效 / 疑似刷量双指标）。
由 nginx 在 8081 静态托管并同源反代 `/api/v1/stats/`，浏览器里不放任何密钥。

---

## deploy/ · 部署资产

| 子目录 | 内容 |
|---|---|
| `compose/` | `docker-compose.yml`、`nginx/`（主配置 + 4 个 conf.d：代理通用/分流/mock 页/看板）、`init/mysql/*.sql`（建库+seed+字典+风控+UA）、`init/clickhouse/*.sql`、`observability/`、`.env.example` |
| `docker/` | `Dockerfile.app`：`eclipse-temurin:17-jre-jammy` + 宿主 jar |
| `maven/` | `settings-aliyun.xml`（构建镜像源） |

## scripts/ · 运维与验收脚本

`lib-devenv.sh`（凭据装载）、`build-images.sh`、`init-ch-user.sh`、`rotate-mysql-password.sh`、`demo.sh`（一键端到端）、
一任务一验收脚本 `accept-m1-*.sh` … `accept-m4-*.sh`、演练 `drill-8-3.sh` / `drill-domain-switch.sh`、
`recon-attribution.sh`（归因对账工具）、`gen-risk-traffic.sh`（已知形态流量生成）、`backup.sh` / `restore-verify.sh`。

## bench/ · 压测存档

`lib-bench.sh`（凭据/指标快照/lag/报告头）、`setup-hot-links.sh`、`wrk/jump-path.lua`、4 类 `run-*.sh`、
`reports/`（只增不改）。口径约定：同机竞争如实声明、未达标就写未达标、报告文本里的命令不可执行。

## docs/ · 文档

`DESIGN.md`（设计与 SLO 权威来源）、`DEVELOPMENT_PLAN.md`、`iterations/ITER-<M>.md`、本 `wiki/`。
