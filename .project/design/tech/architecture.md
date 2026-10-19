# 目标架构 v0.1

## 一句话

把"10 个容器的演示栈"收敛为"4-5 个容器的试点服务"：**跳转面独立、管理面合并、事件走 Redis、明细与聚合回 MySQL**。

## 目标拓扑

```
                    云主机（8C/16G，单台）
  ┌──────────────────────────────────────────────────────────┐
  │  nginx :443（受信证书，唯一入口）                          │
  │    ├── /api/v1/stats/**  ──> sl-app :8080（静态 + 反代）   │
  │    ├── /api/**           ──> sl-app :8080（HMAC 验签）     │
  │    └── /{code} /s/{code} ──> jump-1 / jump-2 :8010 轮询    │
  │                                                          │
  │  sl-app（合并 gateway + admin + consumer + push）          │
  │    ├── 管理 API / 看板会话 / 统计查询                       │
  │    ├── outbox 同步器 → link_route + 缓存失效广播            │
  │    ├── Stream 消费组 → click_event → click_stat_minute     │
  │    └── 每 5 分钟归因回传 → 客户接收端                       │
  │                                                          │
  │  MySQL 8（单库、月分区）   Redis（缓存 + 频控 + Stream）     │
  └──────────────────────────────────────────────────────────┘
```

对比现状：去掉 Kafka、ClickHouse、ShardingSphere、独立 gateway/admin/consumer 进程；`sl-mock` 只在 demo profile 中存在。

## 分层与边界

| 层 | 职责 | 不允许 |
|---|---|---|
| 接入层 nginx | TLS、Host 路由、限流兜底、444 拦截 | 不做业务判断，不解析短码 |
| 数据面 sl-jump | 读路由、频控、302/中间页、投递事件 | 不写 MySQL 业务表、不调用管理面、不依赖 admin 的可用性 |
| 管理面 sl-app | 签发、规则、租户、统计、回传、清理 | 不参与 302 路径、不在请求线程里做批量聚合 |
| 存储 | MySQL 事实源、Redis 加速与队列 | 不把 Redis 当作事实源（丢键必须能从 MySQL 重建） |

三条硬边界：

1. **数据面不依赖管理面**：`sl-app` 宕机时，已缓存/已入 `link_route` 的链接必须继续 302。这条由 8.3 的 M 段守住。
2. **Redis 不是事实源**：缓存丢失从 `link_route` 重建，频控计数丢失从 `access_used` 快照重建，Stream 丢消息从 WAL 重放。
3. **分数不参与分类**：`risk_flags` 决定"是不是"，`risk_score` 只决定"排多前"。

## 关键数据流

**签发**：`POST /api/v1/links` → 校验白名单/配额 → 取码或占自定义码 → 选域 → 事务写 `short_link` + `outbox` → 返回 `short_url`。

**同步**：outbox 同步器（5s/轮，≤500 行）→ 条件写 `link_route`（`WHERE version < ?`）→ 写缓存（Lua version 比较）→ 写动了才发 `xsl:route:evict`。

**跳转**：nginx → jump → Caffeine → Redis → `link_route` → 频控 Lua → 拼归因参数 → 302 → `XADD xsl:click:events`（失败落 WAL）。

**消费**：消费组 `XREADGROUP` → 批量 500 行 → `INSERT ... ON DUPLICATE KEY UPDATE`（event_id 唯一）→ 按桶 upsert `click_stat_minute` → ACK。

**回传**：每 5 分钟回看 3 个已关闭分钟 → 从 `click_event` 现算 → `batch_id = hash(window + content)` → 推送 → 落 `push_batch`。

## 故障时的行为（沿用 8.3，改动处标注）

| 故障 | 目标行为 | 与现状差异 |
|---|---|---|
| Redis 挂 | 热码走 Caffeine、冷码回源 MySQL；频控退化进程内；跳转零 5xx | 事件投递也失败 → 落 WAL（现为 Kafka 失败落 WAL，语义不变） |
| MySQL 挂 | 管理面快速失败（500 + SL-5000）；跳转靠缓存存活 | 明细与聚合同时不可写，恢复后由 WAL 补齐；**新增：Redis Stream 里未 ACK 的消息仍在** |
| sl-app 挂 | 跳转不受影响；看板与签发不可用 | 合并后 consumer 与 admin 同生共死（ADR-001 的代价） |
| nginx 挂 | 全部不可用 | 不变；单机没有第二入口 |
| 主机挂 | 全部不可用 | 靠对象存储备份恢复；RTO 目标 2 小时 |

## 容量口径

- 试点：日 1 万点击、峰值 < 300 QPS。
- 设计余量：跳转 P99 < 50ms @ 2000 QPS（保留现有实测基线，不再承诺 5 万 QPS）。
- 扩容路径：先加 jump 实例 → 再拆 sl-app 的 consumer → 最后才考虑列式库（触发条件 RT-002）。

## 与现有文档的冲突（必须在迁移时回写）

1. DESIGN 1.3 / 8.1-B 的 5 万 QPS 与 500 演出项目 → 改为试点口径 + 扩容路径。
2. DESIGN 9.6 的"全程模拟数据" → 改为真实数据 + PIPL 基线。
3. DESIGN 3.1 的 10 容器拓扑 → 改为 4-5 容器。
4. README 首段"个人项目，单机定位" → 改为"1-2 家客户的免费试点"。
