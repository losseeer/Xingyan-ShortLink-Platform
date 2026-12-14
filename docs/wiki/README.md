# 星演宣发短链平台 · Code Wiki

> 面向**开发者**（新同学 / 面试追问 / 二次开发）：在不读完全部源码的前提下，建立
> "系统由什么组成、每个模块做什么、关键类怎么协作、怎么跑起来"的心智模型。
>
> 设计与计划的**权威来源**是 [DESIGN.md](../DESIGN.md) 与 [DEVELOPMENT_PLAN.md](../DEVELOPMENT_PLAN.md)；
> 本 Wiki 是对**代码现状**的解读，与实现一一对应（以 M5 收口后的仓库为准，2026-11）。

---

## 一句话定位

演出票务场景的**短链 + 渠道归因平台**：主办方在抖音/微博/微信分发一条短链，用户点击后
**302 直达购票页并携带归因参数**（或按 UA/设备/时段走中间页），点击事件经 **Kafka → ClickHouse** 落库，
看板据此区分有效点击、频控拦截与疑似刷量。

个人项目，**单机 Docker Compose** 定位；逻辑上坚持**数据面（jump）与管理面（gateway/admin）物理分离**。

---

## 文档导航

| 文档 | 内容 | 适合什么时候读 |
|---|---|---|
| [01-architecture.md](01-architecture.md) | 分层架构、单机拓扑、请求路由、模块依赖、架构决策 | 想先建立全局认知 |
| [02-modules.md](02-modules.md) | 6 个 Java 模块 + 看板的职责、依赖、对外契约、关键文件 | 想知道"哪个功能在哪个模块" |
| [03-key-classes.md](03-key-classes.md) | 关键类的不变量、行为细节、协作关系、改代码前的三件事 | 要改代码、要读懂调用链 |
| [04-data-model.md](04-data-model.md) | MySQL 双分片轴与全部表、ClickHouse 明细+聚合、Redis 键、outbox 一致性 | 关心存储与一致性 |
| [05-api-reference.md](05-api-reference.md) | 数据面/管理面/统计/mock 接口、鉴权、错误码表 | 要联调或对接 |
| [06-core-flows.md](06-core-flows.md) | 创建、跳转、事件、鉴权、幂等、缓存一致性、域名切换、归因回传、故障矩阵 | 要理解"一次点击发生了什么" |
| [07-deploy-and-config.md](07-deploy-and-config.md) | compose 服务清单、端口、nginx 配置、环境变量、凭据、可观测性 | 要部署 / 排障 |
| [08-build-run-testing.md](08-build-run-testing.md) | 构建、一键演示、验收脚本、测试分层、压测存档、失败模式 | 要跑起来 / 跑测试 |

---

## 技术栈一览

| 维度 | 选型 | 说明 |
|---|---|---|
| 语言 / 框架 | JDK 17（本机 JDK 21 编译）+ Spring Boot 3.3.4 + Spring Cloud 2023.0.3 | 见 [pom.xml](../../pom.xml) |
| 接入层 | Spring Cloud Gateway（WebFlux 响应式） | HMAC 鉴权过滤器 |
| 分库分表 | ShardingSphere-JDBC 5.5.1 | 单实例两库 `xsl_00/xsl_01`，INLINE 哈希路由 |
| 缓存 | Redis 7 | 路由快照 L2、短码池、频控槽、配额计数、nonce、失效广播 |
| 本地缓存 | Caffeine | 跳转 L1（30s，含空结果） |
| 消息队列 | Kafka 3.8.1（KRaft，免 ZK） | `shortlink-click`（4 分区）+ `shortlink-click-dlq` |
| OLAP | ClickHouse 24.8 | `ReplacingMergeTree` 明细 + `SummingMergeTree` 分钟聚合 + MV |
| 反向代理 | Nginx 1.27 | 唯一对外入口：80 分流、443 mock 页、8081 看板 |
| 前端 | Vue 3 + Vite + ECharts | 看板三页只读，不在 Maven reactor |
| 属性测试 | jqwik 1.9.1 | 归因拼接的健壮性验证 |
| 指标 | Micrometer + Prometheus（可选 Grafana） | 八族指标，`/actuator/prometheus` |
| 压测 | wrk + 自写脚本 | `bench/`，报告只增不改 |

---

## 仓库结构

```
Xingyan-ShortLink-Platform/
├── sl-common/       # 共享内核：DTO/契约/错误码/纯工具（无 Spring 依赖）
├── sl-gateway/      # 接入层：HMAC 鉴权（时间戳窗口 + nonce）→ 注入 X-Tenant-Id
├── sl-admin/        # 管理面：签发与治理、规则编译、短码池、outbox、配额对账
├── sl-jump/         # 数据面：302/中间页、频控、配额、风险评分、事件投递（Kafka/WAL）
├── sl-consumer/     # 事件消费：批量写 ClickHouse、5 条统计接口、归因回传、死信
├── sl-mock/         # 宣发平台等价物：归因回传接收 + 假订单（端口 8050，不挂 nginx）
├── sl-console-web/  # 主办方看板（Vue 3 + ECharts），由 nginx 8081 托管
├── deploy/
│   ├── compose/     # docker-compose.yml、nginx/conf.d、MySQL/CH 初始化 SQL、observability/
│   ├── docker/      # 应用镜像 Dockerfile
│   └── maven/       # 构建用 settings
├── scripts/         # 一键演示、验收脚本、演练、对账工具、备份/读回
├── bench/           # 压测脚本与 reports/（DESIGN 数字的唯一凭证）
└── docs/            # DESIGN、DEVELOPMENT_PLAN、iterations/、本 Wiki
```

命名口径：**模块目录 = Maven `artifactId` = Java 包末段**（`sl-jump` ↔ `com.xingyan.shortlink.jump`）。

---

## 30 秒跑起来（详见 [08](08-build-run-testing.md)）

```bash
make devenv     # 生成 deploy/compose/.env（随机口令，0600，不入库）
make images     # 5 个应用镜像
make web        # 看板构建产物
make tls        # mock 购票页自签证书
make up         # 11 个常驻容器 healthy
make demo       # 签名创建 → 三域 302 归因 → ClickHouse 出数 → 看板
```

端口偏移已固化：MySQL 宿主 **3307**、Redis **6380**、gateway 宿主 **8110**（容器内仍是标准端口）。

---

## 当前状态

M1–M5 全部收口，关键数字（全部来自 `bench/reports/` 与验收脚本）：

- 跳转：目标负载 **5,002 QPS**，P50 **0.646ms**、P99 **21.08ms**（SLO：≥2,000 QPS、P99<50ms）。
- 事件链：**18,193 QPS** 平顶、追赶 **41,223 events/s**、丢失率 **0.0000%**。
- 归因：端到端对账差异 **0.00%**、join 命中率 **100.00%**。
- 降级：`drill-8-3` **41/41**；风控 `accept-m4-08` **34/34**；看板零容差比对 **69 字段**。

已知边界（不当成已覆盖的能力）：`wx_urllink` 仍是 mock 实现；活动"转化"档位未接订单侧；看板 8081 无鉴权；
统计窗口上限 8 天（30 天档要读近 5,000 万行）。
