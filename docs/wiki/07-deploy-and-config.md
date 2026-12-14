# 07 · 部署与配置

> 本文回答：怎么把这套东西拉起来？端口怎么映射？有哪些开关？出问题先看哪里？
> 权威来源：[deploy/compose/docker-compose.yml](../../deploy/compose/docker-compose.yml) 与
> [deploy/compose/.env.example](../../deploy/compose/.env.example)。

---

## 1. 部署形态

单机 Docker Compose：**11 个常驻容器** + 1 个一次性容器 + 2 个可观测组件（`--profile observability`）。

- **重启策略**：6 个应用容器 `restart: always`；5 个有状态容器 `unless-stopped`。
  注意 `restart` 只管"进程自己结束"——`docker kill`（人为停止）不会被自动拉起，这是 Docker 的语义，不是 bug。
- **健康检查**：应用容器统一 `GET /actuator/health`；中间件各自 `mysqladmin ping` / `redis-cli ping` /
  Kafka `kafka-broker-api-versions` / ClickHouse `HTTP /ping`。
- **依赖编排**：`consumer` 等 `kafka-init` 成功退出；`jump-*` 不等 Kafka（事件通道不可用也要能 302）；
  `nginx` 等上游 `service_started`（容器已创建即可解析 upstream 名）。
- **启动前置**：`make tls` → 443 上的 mock 购票页需要自签证书，缺证书 nginx 起不来。

---

## 2. 端口映射

| 服务 | 容器端口 | 宿主端口 | 说明 |
|---|---|---|---|
| nginx | 80 / 443 / 8081 | 同左 | 唯一对外入口；8081 是看板，443 是 mock 页 |
| gateway | 8010 | **8110** | 宿主 8010 被本机其他项目占用 |
| admin | 8030 | 8030 | |
| jump-1 / jump-2 | 8020 | 8020 / 8022 | 仅供直连调试；对外走 nginx |
| consumer | 8040 | 8040 | 统计 + 内部接口 |
| mock | 8050 | 8050 | 不挂 nginx 对外路由（扮演外部系统） |
| mysql | 3306 | **3307** | |
| redis | 6379 | **6380** | |
| kafka | 9092 / 9094 / 9093 | 9094 | 容器内 `kafka:9092`；宿主 `localhost:9094` |
| clickhouse | 8123 / 9000 | 8123 / 9000 | |
| prometheus / grafana | 9090 / 3000 | 同左 | 可选 profile |

全部端口只绑 `127.0.0.1`（除 nginx 的 80/443/8081），避免同网段可访问。

---

## 3. Nginx 分流

三份配置各有分工：

| 文件 | 监听 | 作用 |
|---|---|---|
| [10-proxy-common.conf](../../deploy/compose/nginx/conf.d/10-proxy-common.conf) | — | 通用代理头（`X-Real-IP`、超时、缓冲） |
| [20-routes.conf](../../deploy/compose/nginx/conf.d/20-routes.conf) | 80 | 管理面 `/api/`、统计 `/api/v1/stats/`、数据面 `/s/` 与 `/{code}`；未登记 Host 444 |
| [40-console.conf](../../deploy/compose/nginx/conf.d/40-console.conf) | 8081 | 看板静态件 + 同源反代统计；其余 `/api/` 404 |
| [30-mock-page.conf](../../deploy/compose/nginx/conf.d/30-mock-page.conf) | 443（+80） | `mock.ticketsales.test` 回显页 |

数据面用**静态 upstream**（换 LB 与 `proxy_next_upstream`），控制面用 **Docker DNS 变量反代**（换自愈）。
容器换 IP 后数据面需 `make nginx-reload`。

---

## 4. 环境变量

### 4.1 必填（`deploy/compose/.env`，不入库）

| 变量 | 说明 |
|---|---|
| `XSL_MYSQL_PASSWORD` | MySQL root 口令 |
| `XSL_REDIS_PASSWORD` | Redis 口令 |
| `XSL_CH_PASSWORD` | ClickHouse `xsl_app` 账号口令 |
| `GRAFANA_PASSWORD` | 可观测 profile 用 |
| `XSL_IP_SALT` | `ip_hash` 加盐，必须是部署侧的值 |

`make devenv` 生成随机值（0600）；compose 用 `${VAR:?}` 强制注入，缺失立即报错而不是静默用空口令。

### 4.2 中间件地址（compose 注入，容器网络内）

`XSL_MYSQL_HOST=mysql`、`XSL_REDIS_HOST=redis`、`XSL_KAFKA_BOOTSTRAP=kafka:9092`、
`XSL_CH_URL=http://clickhouse:8123/`、`XSL_CH_USER=xsl_app`。

### 4.3 应用开关（`xsl.*` / `XSL_*`）

| 组 | 变量 | 默认 | 作用 |
|---|---|---|---|
| 跳转形态 | `XSL_JUMP_MODE` | `dynamic` | `direct302` 一键回退（两个 jump 都要透传） |
| L1 缓存 | `XSL_JUMP_L1_SIZE` / `XSL_JUMP_L1_TTL` | 10000 / 30s | Caffeine 容量与 TTL |
| 频控 | `XSL_JUMP_RL_ENABLED` / `..._WINDOW` / `..._PERMITS` | true / 60 / 60 | 固定槽窗口 |
| 配额重建 | `XSL_JUMP_CNT_REBUILD_BUFFER` | 100 | 冷重建时的保守缓冲 |
| 风险评分 | `XSL_RISK_IS_BOT_THRESHOLD` / `XSL_RISK_REFRESH_SECONDS` | 40 / 30 | 阈值与快照刷新 |
| UA 特征 | `XSL_UA_REFRESH_SECONDS` | 30 | 特征快照刷新 |
| WAL | `XSL_JUMP_WAL_DIR` / `XSL_JUMP_WAL_REPLAY_MS` | `/app/data/wal` / 15000 | 失败落盘与重放 |
| outbox | `XSL_OUTBOX_SYNC` / `..._INTERVAL` / `..._BATCH` | true / 5000 / 500 | 补偿节奏 |
| 配额对账 | `XSL_QUOTA_RECONCILE` / `..._INTERVAL` | true / 60000 | 快照回写节奏 |
| 域名池 | `XSL_DOMAIN_POOL` / `XSL_DOMAIN_POOL_TTL` | true / 30 | 生效域缓存 |
| 消费 | `XSL_CH_BATCH_SIZE` / `XSL_CONSUMER_CONCURRENCY` | 5000 / 4 | 批大小与并发 |
| 统计 | `XSL_STATS_MAX_DAYS` | 8 | 窗口上限，超出 400 |
| 回传 | `XSL_PUSH_ENABLED` / `..._INTERVAL` / `..._LOOKBACK` | true / 300000 / 6 | 开关、周期、回看分钟 |
| 回传目标 | `XSL_PUSH_ENDPOINT` / `XSL_PUSH_API_KEY` / `XSL_PUSH_TENANT_ID` | mock:8050 / xy-key-push-mock-001 / 1001 |  endpoint 与签名 |
| URL Link | `XSL_JUMP_URLLINK_PROVIDER` | `mock` | 换真实实现时改 bean 名 |

### 4.4 ShardingSphere 连接占位符

`jdbc:shardingsphere:classpath:sharding.yaml?placeholder-type=environment` + `$${VAR::default}`。
`$${VAR::}` = 要变量不给默认值；`$${VAR:::default}` 会把默认值解析成空串。`ds0/ds1` 是内层物理池，
外层 Hikari 也要限时（jump 外层 `connection-timeout=1000ms`，否则 MySQL 冻住时一次回源能拖到 nginx 10s 上限）。

---

## 5. 凭据管理

- 仓库不含任何口令；compose 用 `${VAR:?}`，脚本经 [lib-devenv.sh](../../scripts/lib-devenv.sh) 从 `.env` 取。
- ClickHouse 应用账号由 [init-ch-user.sh](../../scripts/init-ch-user.sh) 运行时创建/授权，口令用 SQL 写入、不落仓库。
- 轮换顺序：改 `.env` → `XSL_MYSQL_PASSWORD_OLD=... make mysql-rotate` → `make ch-init` → `make up`。
  只改 `.env` 不会改数据卷里的真实账号。
- 环境变量里没有 `XSL_IP_SALT` 时，落库的 `ip_hash` 无法与历史数据对齐——换盐等于换一套身份。

---

## 6. 运维入口（Makefile）

`make devenv / db-init / ch-schema / ch-init / seed / tls / images / web / up / down / ps / logs / nginx-reload /
demo / outbox-resurrect / backup / restore-verify / mysql-rotate / verify`。

常用组合：

```bash
make devenv && make images && make web   # 首次
make up                                  # 11 个常驻容器 healthy
make demo                                # 从空栈到看板出数的端到端演示
docker restart xsl-jump-1-1              # 滚动重启演练（期间 0×5xx 由 accept-m1-10 断言）
```

---

## 7. 可观测性

`/actuator/prometheus` 暴露，prometheus 抓取配置在 `deploy/compose/observability/prometheus.yml`。

| 域 | 指标 |
|---|---|
| 跳转 | `xsl_jump_requests_total{outcome}`、`xsl_jump_route_lookup_total{level}`、`xsl_jump_route_target_total{kind}` |
| 风控 | `xsl_jump_rate_limit_total{result,mode}`、`xsl_jump_is_bot_total`、`xsl_jump_risk_score_total`、`xsl_jump_risk_snapshot_total{result}` |
| 缓存/配额 | `xsl_jump_access_counter_total{result}`、`xsl_jump_route_evict_total`、`xsl_quota_reconcile_total` |
| 事件 | `xsl_jump_clickevent_total{result}`、`xsl_jump_wal_backlog_bytes`、`xsl_jump_wal_replayed_total`、`xsl_consumer_events_written_total`、`xsl_consumer_dlq_published_total` |
| 管理面一致性 | `xsl_outbox_backlog`、`xsl_outbox_backlog_age_seconds`、`xsl_outbox_sync_total`、`xsl_route_cache_write_total` |
| 回传/统计 | `xsl_push_total`、`xsl_push_seconds`、`xsl_push_items_total`、`xsl_stats_seconds{endpoint,window}` |

排障顺序：先看 `requests_total{outcome}` 分档 → 再看 `route_lookup{level}` 是否击穿到 db →
再看 `wal_backlog` 与 `outbox_backlog` → 最后看 `stats_seconds` 与 `push_seconds`。

---

## 8. 调优与已知边界

- **Redis 超时压到 500ms**：Lettuce 默认命令超时 60s，Redis 一挂跳转会在请求线程里等十几秒，"降级"变成"卡死"。
- **Kafka producer**：`acks=all`、`linger.ms=5`、`lz4`、`batch=64KB`、`delivery.timeout=2s`、`max.block=1s`；
  故障快速转 WAL。
- **单机 ≠ 单实例**：资源预算在 `ITER-M2`；`jump ×2` 是可用性前提，压测时同机竞争要如实声明。
- **看板 8081 无鉴权**：只读聚合数字对能访问入口的人开放，写接口仍需 HMAC。
- **mock 443 是自签证书**：浏览器会告警，这里不宣称"证书受信"。
