# 08 · 构建、运行与测试

> 本文回答：怎么构建？怎么跑？测试分几层？验收与压测的凭证在哪？
> 一键路径优先看 [README.md](../../README.md)；本文补充"为什么这么跑"。

---

## 1. 前置条件

- **JDK**：构建 target 17，本机用 21 编译（`JAVA21_CASK` 自动解析 keg-only 安装）。
- **Docker Desktop**：守护进程不随系统自启，先 `open -a Docker`，`docker info` 通过再往下。
- **凭据**：`make devenv` 生成 `deploy/compose/.env`（随机值、0600、已 gitignore）；仓库不含任何口令。
- **hosts**（浏览器演示需要）：

```bash
echo '127.0.0.1 xy1.test xy2.test xy3.test mock.ticketsales.test' | sudo tee -a /etc/hosts
```

---

## 2. 快速开始

```bash
make devenv     # 生成 .env（已存在则不覆盖）
make verify     # 全仓单元 + 活体测试（需 Docker 已起、MySQL 3307 / Redis 6380）
make images     # 5 个应用镜像：xsl/{gateway,admin,jump,consumer,mock}:dev
make web        # 看板 npm install + vite build → sl-console-web/dist
make tls        # mock 购票页自签证书（幂等，已 gitignore）
make up         # compose up -d --wait，11 个常驻容器 healthy
make db-init    # MySQL schema 幂等重放（四库）
make ch-schema  # ClickHouse 幂等补列/建表
make ch-init    # ClickHouse 应用账号 xsl_app
make seed       # 网关鉴权所需 api_key → tenant 字典
make demo       # 端到端演示
```

看板：`http://xy1.test:8081/`（或 `http://127.0.0.1:8081/`）；短码入口在 80。

---

## 3. 一键演示（`make demo`）

[scripts/demo.sh](../../scripts/demo.sh) 从空栈走到看板出数，逐环打印证据：

1. 自检 Docker 与 5 个镜像，`up -d --wait` 到全 healthy；
2. 幂等重放 MySQL init + 灌 `sl:tenant:api`；
3. 用 HMAC 签名经 nginx → gateway → admin 创建一条带归因三字段的链接（不注入 `X-Tenant-Id`，走真实鉴权）；
4. `curl --resolve` 三个域名各点若干击，打印每条 302 的 `Location`（归因参数插在 `#buy` 之前、非白名单参数被丢弃），
   并打印未登记 Host 的 444；
5. 跟着 302 打到 `https://mock.ticketsales.test/...`，断言 200 且落地的是回显页；
6. 轮询 `GET /api/v1/stats/links/{code}` 直到 ClickHouse 计数追平实际点击数；
7. 给出复看命令（直查 CH、nginx `$upstream_addr` 轮询证据、`docker restart` 滚动重启演练）。

---

## 4. 验收脚本（输出即凭证）

每个能力都有可重跑的验收命令，`docs/iterations/ITER-<M>.md` 只引用它们，而不是贴结论。

| 脚本 | 覆盖 |
|---|---|
| `accept-m1-04` | HMAC 签名/时间戳窗口/nonce 防重放/未知 key/幂等重放 |
| `accept-m1-06` | 创建链路：三表 + outbox + 缓存一致、准入 400、越权 403、自定义码冲突、规则双轨契约 |
| `accept-m1-07` | 跳转语义 302/404/403/410 + 冷码回源二查命中缓存 |
| `accept-m1-09` | 1000+ 击端到端一致、Kafka pause 期间 WAL 兜底与恢复重放、`click_id` 对齐 |
| `accept-m1-10` | 三域同一 Location、双实例分布、滚动重启 0×5xx、控制面宕机不影响跳转 |
| `accept-m2-13` | 频控：阈值内 302 / 越界 429、伪造 XFF 绕不过、被拦不计配额但仍入库、丢键重建、Redis 停机降级 |
| `accept-m2-32` | UA 特征表落库：13 条真实 UA 逐条对上 `device_type/os`，聚合层词汇表贯通 |
| `accept-m2-35` | 15 条 UA 重放：target_type/响应形态/中间页 `no-store`/跨维度排序/`direct302` 回退与复位 |
| `accept-m3-02` | outbox 补偿：双实例亚秒收敛、缺行成对补齐、旧事件重放不倒退、坏事件置 2 |
| `accept-m3-03` | 归因回传：四量一致、`batch_id` 幂等、校验和篡改 400、迟到覆盖、开关与定时任务 |
| `accept-m3-04` | 端到端对账：差异 0.00%、命中率 100.00%，含两组负向样本（证明 PASS 不是写死的） |
| `accept-m3-05` | 看板五接口与 CH 直查逐字段相等（69 字段、0 容差），边界护栏全部 400 |
| `accept-m4-08` | 风控出口：34/34，逐击 0 容差、规则开关翻转、阈值重建、越界字典行跳过计数 |
| `drill-8-3` | DESIGN 8.3 降级预案逐行真跑（41/41） |
| `drill-domain-switch` | 多域名：三域等价、封禁后 31s 换域、存量码仍可跳、`switch_time` 落库 |
| `recon-attribution` | 日常对账工具：传输完整性 / join 命中率 / 聚合偏差，按阈值给退出码 |
| `gen-risk-traffic` | 六类已知形态流量生成（同参数两次运行 DIST 逐字节相同） |
| `backup` + `restore-verify` | 备份三库 + CH 两表；读回灌一次性容器逐表比行数、CH 影子表比指标 |

---

## 5. 测试分层与命名约定

54 个测试类，分三层：

| 层 | 例子 | 特征 |
|---|---|---|
| 纯单元 | `RiskScorerTest`、`AttributionParamMergerTest`、`StatsWindowTest` | 无 IO，毫秒级；算法与边界的主战场 |
| 属性测试（jqwik） | `AttributionParamMergerPropertyTest` | 用不变量代替枚举用例（任意输入都不产生非法 URL） |
| 活体集成 `*LiveTest` | `LinkServiceLiveTest`、`RouteRepositoryLiveTest`、`StatsServiceLiveTest`、`OutboxSyncServiceLiveTest` | 真连 MySQL/Redis/Kafka/CH；**读环境变量，缺变量自动跳过** |

命名约定：

- `*Test` = 不碰外部依赖；`*LiveTest` = 需要 Docker 环境，CI 缺环境时跳过而不是失败。
- 断言看**行为**而不是容器状态（例如"停 Redis 后 302 全拿到、频控 `mode=local`"）。
- 涉及并发/顺序的用 `*VersionGuardTest`、`*LockTest`、`*CaseTest` 显式命名。

`make verify` = `mvn clean verify`，会跑全部单元 + 可用的活体测试。

---

## 6. 构建与产物

- 父 pom 统一 `dependencyManagement`；`mvn -pl <module> -am package` 单模块构建。
- 应用镜像 = 宿主 `mvn package` 产物 + `eclipse-temurin:17-jre-jammy` 一层（`JAVA_OPTS="-XX:MaxRAMPercentage=55 -XX:+UseSerialGC"`）。
- 前端 `sl-console-web/dist` 不入库，由 `make web` 生成，`make up` 会检查它在不在。
- `maven-enforcer-plugin` 在构建期禁止 `sl-jump` 依赖 `sl-admin`/`sl-gateway`——删掉这条规则等于放弃数据面独立性。

---

## 7. 压测（bench/）

| 脚本 | 目的 |
|---|---|
| `run-jump-bench.sh` | 跳转基线（目标负载与饱和区分开判定） |
| `run-jump-loadcurve.sh` | 并发扫描，找 P99 拐点与容量上限 |
| `run-jump-attribution.sh` | 归因拼接路径 |
| `run-ratelimit-bench.sh` | 频控 Lua 单连接/多连接吞吐 |
| `run-kafka-bench.sh` | 事件链平顶与追赶 |
| `run-clickhouse-bench.sh` | 批量写入与查询 |
| `run-create-bench.sh` | 签发 TPS（未达标项照实记录） |
| `run-jump-diagnosis.sh` | 尾延迟归因（停 consumer 对照） |
| `setup-hot-links.sh` | 签发热码 + 预热缓存 |

口径（`bench/README.md`）：同机竞争如实声明、未达标就写未达标、报告只增不改、
报告里的命令不可执行。`bench/reports/` 是 DESIGN 1.3 数字的**唯一凭证**。

---

## 8. 当前状态与已收口的关键数字

| 里程碑 | 结论 |
|---|---|
| M1 跳转闭环 + 事件链路 | 13 项完成；目标负载 5,002 QPS 实测 P50 0.646ms / P99 21.08ms |
| M2 动态路由 + 防刷 | 规则双轨、UA 特征、中间页、频控、配额对账收口；事件链 12,185 → 18,193 QPS |
| M3 归因闭环 + 看板 | 回传/对账/看板三页/降级演练全表/多域名切换收口；对账差异 0.00%、命中率 100% |
| M4 行为评分 + 风控看板 | 事实位 + 规则表 + UA 表化；`accept-m4-08` 34/34 |
| M5 文档与收口 | 降级演练补断言后 41/41；本 wiki 与 README 对齐代码现状 |

对照实验（非 SLO 违例）：停掉 consumer 后同一入口 **24,525 QPS**——尾延迟在事件链，不在跳转本身。

---

## 9. 常见失败模式

| 现象 | 原因 | 处理 |
|---|---|---|
| `up` 卡在 consumer 重启 | topic 不存在 / kafka-init 未成功 | 看 `kafka-init` 日志；`make db-init` 不建 topic |
| `make up` 检查 dist 失败 | 前端未构建 | `make web` |
| nginx 502 指向旧 IP | 数据面 upstream 静态解析 | `make nginx-reload` |
| CH 写入报未知列 | 先换了 jump 后补列 | 顺序必须是：加列 → 换 consumer → 换 jump |
| 统计返回 503 `SL-5000` | CH 不可达或账号口令错 | `make ch-init` 后重启 consumer |
| 浏览器打不开短链 | hosts 未加 `*.test` | 按 §1 加 hosts |
