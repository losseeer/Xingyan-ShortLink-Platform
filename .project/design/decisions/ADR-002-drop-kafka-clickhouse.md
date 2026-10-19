# ADR-002：用 Redis Stream + MySQL 聚合替代 Kafka + ClickHouse，并去掉双分片

- 状态：proposed
- 日期：2026-10-19
- 相关：SEL-003、SEL-004、REQ-006、REQ-007、REQ-008

## 背景

试点口径是 **1-2 家客户、合计日点击 ≤ 1 万**，峰值几百 QPS。按这个量级：

- 日 1 万条 → 年 365 万条明细，MySQL 单表按 `click_time` 月分区完全够用；
- 分钟聚合每天 1,440 行/租户，一年 52 万行，普通表 + 唯一键 upsert 即可；
- Kafka 与 ClickHouse 是为"5 万 QPS、500 个演出项目"的推演准备的。仓库里 4,836 万行明细主要来自压测，不是真实流量。

同时定位卡要求"不新增分布式组件"，而 Redis 已经是跳转路径的既有依赖（缓存 + 频控）。

## 决策

- 事件传输：`xsl:click:events` Redis Stream，消费组 `xsl-consumer`，未 ACK 留在 pending；jump 侧保留本地 WAL 兜底（Kafka 不可达 → Redis 不可达，语义不变）。
- 明细：MySQL `click_event`，按 `click_time` 月分区，`event_id` 唯一键去重，保留 180 天后按分区删除。
- 聚合：MySQL `click_stat_minute`，唯一键 `(tenant_id, short_code, minute_bucket)`，消费端按桶 upsert（`ON DUPLICATE KEY UPDATE`），迟到事件覆盖旧值。
- 分片：去掉 ShardingSphere 双库，单库 + `tenant_id` 索引。`link_route` 与 `short_link` 同库，事务一致性反而更简单。

## 代价

- **失去列式扫描**：30 天以上的聚合会明显变慢。缓解是把看板窗口上限压到 8 天（沿用 M3-05 的决定），长窗口走离线对账脚本。
- **失去 Kafka 的回放窗口与多消费组**：Redis Stream 的 pending 列表不是长期存储，消费者长时间离线会丢历史。缓解是 WAL + 每日备份；但**这不等于 Kafka 的 7 天保留**，必须写进 8.3 的边界。
- **Redis 内存成为事件缓冲上限**：需要设 `maxmemory` 与淘汰策略，且必须保证事件键不被淘汰（用独立 DB 或 `noeviction` 分区）。这是新增的运维约束。
- **`click_id` 点查性能要重测**：原口径 0.3-0.5s 是 ClickHouse 的数字，MySQL 上必须重新量，再决定加不加索引。
- **迁移期双写**：迁移完成前两套存储并存，磁盘占用与对账成本翻倍。

## 复审条件

- 单客户日点击 > 50 万，或峰值 > 2000 QPS 连续 3 天（对应 RT-002）；
- 需要多消费组（例如同时做实时告警与离线对账）；
- 需要保留超过 7 天的事件用于重放；
- 8 天窗口的聚合查询 P99 超过 500ms。

## 被否决的方案

| 方案 | 否决理由 |
|---|---|
| 保留 Kafka + ClickHouse | 为一个数量级用不到的查询能力多养两个有状态集群，与维护预算冲突 |
| 事件同步直写 MySQL | 把数据库抖动直接传导到 302 路径，破坏数据面独立性 |
| 保留 ShardingSphere 双分片 | 万级/日下分片只会让迁移、备份、跨分片查询变复杂，没有任何容量收益 |
