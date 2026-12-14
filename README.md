# 星演宣发短链平台

演出票务场景的短链与渠道归因平台：主办方在抖音、微博、微信分发一条短链，用户点击后 302 直达购票页并携带归因参数；点击事件经 Kafka 进入 ClickHouse，渠道看板据此区分有效点击与疑似刷量。

当前实现是单机 Docker Compose（16 GB 主机可跑），容量与 SLO 以「单机可证伪」为口径；生产化改造的差距与路径见本机 `docs/PRODUCTION_PLAN.md`。设计与计划的权威来源是本机 `docs/DESIGN.md`（v2.24.0）与 `docs/DEVELOPMENT_PLAN.md`；这三份文档不进版本控制，仓库内保留的是 [docs/wiki/](docs/wiki/)。

## 架构

```
                 nginx :80（唯一对外入口，server_name xy1/xy2/xy3.test）
                    │
   /api/v1/stats/**─┼──────────────> sl-consumer :8040 ──> ClickHouse（count FINAL）
   /api/**──────────┼──> sl-gateway :8010（HMAC 鉴权）──> sl-admin :8030 ──> MySQL xsl_00/xsl_01
   /s/{code}、/{code}┴──> upstream xsl_jump（jump-1 + jump-2 轮询）
                                      │
                        Caffeine→Redis→link_route 三级读，302 + 归因参数
                                      └──> Kafka shortlink-click ──> sl-consumer
                                          （不可达时落本地 WAL，恢复后重放）

   （刻意不经 nginx）sl-consumer ──每 5 分钟按分钟桶回传──> sl-mock :8050「宣发平台」
                                        batch_id + 校验和 + 幂等，落独立库 xsl_mock
```

| 模块 | 职责 |
|---|---|
| `sl-common` | 共享库：归因参数拼接（白名单 + `xy_click_id`）、短码与雪花 ID、错误码、`ClickEvent` DTO |
| `sl-gateway` | 管理面入口：HMAC 签名、时间戳窗口、nonce 防重放，验签后注入 `X-Tenant-Id` |
| `sl-admin` | 链接签发与治理：短码池、准入白名单、双分片轴写入 + outbox 补偿、缓存回写与失效广播 |
| `sl-jump` | 数据面：302 跳转与中间页 + 点击事件投递（Kafka / 本地 WAL 兜底），不依赖管理面 |
| `sl-consumer` | 事件消费：批量幂等写 ClickHouse、五条只读统计接口、每 5 分钟归因回传 |
| `sl-mock` | 外部系统替身：接收归因回传（验签 + 校验和 + `batch_id` 幂等），落独立库 `xsl_mock`；假订单接口用于对账。契约见 [sl-mock/README.md](sl-mock/README.md) |
| `sl-console-web` | 主办方看板：Vue 3 + Vite + ECharts 三页只读视图；不参与 Maven reactor，`dist/` 不入库，由 nginx 在 8081 静态托管并同源反代统计接口 |
| `deploy/` | `compose/`（编排、nginx、MySQL/ClickHouse 初始化、`overrides/` 压测叠加、`.env` 不入库）、`docker/`（镜像 Dockerfile）、`maven/`（构建 settings） |
| `scripts/` | 验收与运维脚本：`accept-*.sh`、`drill-*.sh`、`backup.sh` / `restore-verify.sh`、镜像构建与演示；口令统一经 `lib-devenv.sh` 从 `.env` 取 |
| `bench/` | 压测脚本、wrk lua、`reports/` 存档；DESIGN §1.3 的性能数字只引用这里 |
| `docs/` | 仓库内只保留 `wiki/`；`DESIGN.md`、`DEVELOPMENT_PLAN.md`、`PRODUCTION_PLAN.md` 与 `iterations/` 属本机维护，不进版本控制 |

依赖方向由 maven-enforcer 强制：`sl-jump` 不得依赖 `sl-admin` / `sl-gateway`，保证数据面独立性。

## 前置条件

- **JDK 21**（17+ 可构建）。macOS 上若系统 `java` 是 JDK 8，`make verify` / `make images` 会自动解析 Homebrew keg-only 的 `openjdk@21`，编译 target 仍为 17。
- **Docker Desktop 已启动**：`open -a Docker`，`docker info` 通过后再继续。
- **凭据**：`make devenv` 生成 `deploy/compose/.env`（随机口令、0600、已 gitignore）。仓库不含任何口令，compose 用 `${VAR:?}` 强制注入。模板见 [deploy/compose/.env.example](deploy/compose/.env.example)。
- **宿主端口偏移**：MySQL 3307、Redis 6380、网关 8110；容器网络内仍是 `mysql:3306` / `redis:6379` / `gateway:8010`。

## 快速开始

```bash
make devenv          # 生成 deploy/compose/.env（已存在则不覆盖）
make images          # 宿主 mvn package + JRE → xsl/{gateway,admin,jump,consumer,mock}:dev
make web             # 看板前端构建 → sl-console-web/dist
make up              # docker compose up -d --wait（自动先 make tls，并检查 dist）
make demo            # 建库 + seed + 签名建链 + 三域点击 + ClickHouse 出数
```

`make verify` 可选：全仓单元 + 契约测试；中间件不在时活体测试自动跳过（CI 同款）。不跑 `make demo` 时，需补 `make db-init`、`make ch-init`、`make seed`。

其他常用入口：`make ps` / `make logs` / `make down` / `make nginx-reload` / `make tls`（重新生成自签证书）/ `make outbox-resurrect`（人工复活 outbox 死信）/ `make backup` / `make restore-verify`。

浏览器访问前先解析本地域名（`.test` 是保留 TLD）：

```bash
echo '127.0.0.1 xy1.test xy2.test xy3.test mock.ticketsales.test' | sudo tee -a /etc/hosts
```

看板：<http://xy1.test:8081/>（或 <http://127.0.0.1:8081/>）。短码入口仍走 80，看板只是把 `/api/v1/stats/**` 在同一台 nginx 上转给 consumer。

轮换口令时只改 `.env` 不会改数据卷里的账号，顺序是：

```bash
XSL_MYSQL_PASSWORD_OLD=<旧口令> make mysql-rotate   # MySQL root 改成 .env 里的新值
make ch-init                                        # ClickHouse 账号同步（CREATE 后 ALTER）
make up                                             # 容器 env 与 healthcheck 用上新值
```

## 一键演示

`make demo` 从空栈走到看板出数，逐环打印证据：

1. 自检 Docker 与五个应用镜像，`up -d --wait` 到全 healthy；
2. 幂等重放 MySQL 初始化 SQL 并灌 `sl:tenant:api`；
3. 用 HMAC 签名经 nginx → gateway → admin 创建一条带渠道/活动/推广人的链接（走真实鉴权，不注入 `X-Tenant-Id`）；
4. 三个域名各点若干击，打印每条 302 的 `Location`（归因参数插在 `#buy` 之前、`utm_source` 透传、非白名单参数丢弃），顺带验证未登记 Host 的 444；
5. 跟着 302 打到 mock 购票页，断言 200 并确认归因参数已经落地；
6. 轮询 `/api/v1/stats/links/{code}` 直到 ClickHouse 可见计数追平点击数；
7. 打印复看命令（直查 ClickHouse、nginx 的 `$upstream_addr` 轮询证据、滚动重启演练）。

可调变量：`CLICKS_PER_DOMAIN`、`STATS_WAIT_SECS`、`NGINX_PORT`、`API_KEY`。从零复现先 `docker compose -f deploy/compose/docker-compose.yml down -v`。

