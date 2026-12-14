# 04 · 数据模型与存储设计

> 本文覆盖：MySQL 双分片轴与表结构、ClickHouse 明细+聚合、Redis 键设计、outbox 驱动的一致性模型。
> DDL 的权威来源：[deploy/compose/init/mysql/01-schema.sql](../../deploy/compose/init/mysql/01-schema.sql)（含 03-mock/04-risk/05-ua）、
> [deploy/compose/init/clickhouse/01-click-event.sql](../../deploy/compose/init/clickhouse/01-click-event.sql)。

---

## 1. 读写拆表 + 双分片轴（核心修正）

初稿的缺陷是：`short_link` 按 `tenant_id` 分片，但跳转查询按 `short_code` → 每次跳转都要广播所有分片，读路径不可接受。

**修正方案**：读写路径拆表，两张表用**不同分片键**，用全局索引表打通。

| 表 | 分片键 | 服务路径 | 说明 |
|---|---|---|---|
| `link_route` | `short_code` 哈希 | **数据面**跳转 | 只存跳转必需字段（`route_json` 快照 + `version` + `access_used`） |
| `short_link` | `tenant_id` 哈希 | **管理面** CRUD/看板 | 状态、配额、审计所需全字段 |
| `code_tenant_index` | `short_code` 哈希 | 管理面反查 | `short_code → tenant_id`，供越权校验 |
| `short_code_pool` | `short_code` 哈希 | 短码池登记 | 预生成短码的账本 |
| `route_rule` | `tenant_id` 哈希 | 管理面 | 动态路由规则行式真源（随 `short_link` 同分片） |
| `audit_log` | `tenant_id` 哈希 | 审计 | 操作审计 |
| `outbox` | `tenant_id` 哈希 | 一致性 | 本地事务表（随 `short_link` 同分片） |

**单机落地**：单 MySQL 实例建 `xsl_00`/`xsl_01` 两库（表结构完全一致），ShardingSphere 按上述分片键哈希路由。
**不分片的字典表**（`tenant` / `domain_pool` / `risk_rule` / `ua_feature`）落 `xsl_base`；
**外部平台表**（`attribution_batch` / `attribution_stat` / `mock_order`）落独立库 `xsl_mock`，不经 ShardingSphere。

**ShardingSphere 配置**（[sl-admin/sharding.yaml](../../sl-admin/src/main/resources/sharding.yaml)）：

```yaml
code-hash-mod:   INLINE  ds$->{Math.abs(short_code.hashCode()) % 2}
tenant-hash-mod: INLINE  ds$->{tenant_id % 2}
```

`props.sql-show: true` 输出 Actual SQL，是路由正确性的**观察凭证**。数据面独立持有
[sl-jump/sharding.yaml](../../sl-jump/src/main/resources/sharding.yaml)（只声明 `link_route` 单表），
因为 Enforcer 禁止 `sl-jump` 依赖 `sl-admin`，无法复用 admin 的配置。

### 连接参数注入口径（踩坑记录）

`jdbc:shardingsphere:classpath:sharding.yaml?placeholder-type=environment` +
`$${VAR::default}` 语法。注意：`$${VAR::}` 表示"要环境变量但不给默认值"；
错误写法 `$${VAR:::default}` 会把默认值解析成空串；`;` 分隔符不被 classpath URL 解析。

---

## 2. MySQL 表结构

### `short_link`（链接元数据 · 按 `tenant_id` 分片）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | bigint PK | 雪花 ID |
| short_code | varchar(12) | 短码（`idx_short_code`） |
| origin_url | varchar(2048) | 原始长链接（入库前经准入校验） |
| tenant_id | bigint | 租户 ID（=演出项目/主办方） |
| channel_id / campaign_id / promoter_id | varchar(64) | 归因三字段 |
| redirect_type | tinyint | 1-302 2-中间页；**不支持 301** |
| expire_time | datetime | 过期时间，NULL 永久 |
| access_limit | int | 最大访问次数，NULL 不限 |
| status | tinyint | 0-正常 1-停用 2-封禁 3-待审核 |
| review_remark | varchar(256) | 审核备注 |
| create_time / update_time | datetime | |

### `link_route`（跳转路由表 · 按 `short_code` 分片）

| 字段 | 类型 | 说明 |
|---|---|---|
| short_code | varchar(12) PK | 短码 |
| route_json | json | 序列化的 `RouteConfig` 快照（含编译后的 `rules`） |
| version | bigint | 配置版本号，缓存一致性用 |
| access_used | int | Redis 权威扣减的 MySQL 快照（`AccessQuotaReconciler` 60s 回写） |
| access_used_at | datetime | 快照写入时刻，重建时判断新鲜度 |
| update_time | datetime | |

### `code_tenant_index`（全局索引 · 按 `short_code` 分片）

`short_code → tenant_id`，供管理接口越权校验与归属反查。

### `route_rule`（规则行式真源 · 按 `tenant_id` 分片）

通用条件三元组 `(condition_type, condition_op, condition_value)` + 目标四件套：

| 字段 | 说明 |
|---|---|
| condition_type | `ua_container` / `device` / `geo_province` / `time_window` / `default` |
| condition_op | `eq` / `in` / `between` / `any` |
| condition_value | `time_window` 存 JSON 数组串 `["from","to"]` |
| target_type | `h5` / `app_scheme` / `wx_urllink` / `intermediate` |
| target_url / scheme_url / fallback_url | h5/intermediate 的落地或失败引导；app_scheme 与 wx_urllink 复用 scheme_url 列 |

### `outbox`（一致性 · 按 `tenant_id` 分片）

`status 0-待投递 1-已投递 2-失败`、`retry_count`、`payload_json`；`aggregate_id = short_code`。

### 字典库 `xsl_base`（不分片）

| 表 | 说明 |
|---|---|
| `tenant` | 租户 |
| `domain_pool` | 生效域名池：`status 0-可用 1-被举报 2-封禁`、`weight`、`switch_time` |
| `risk_rule` | 行为评分规则（第 3 层）：`rule_type`（rate_over / ua_headless / referer_absent / idc_cidr）、`score`、`priority`、`enabled` |
| `ua_feature` | UA 特征表：`dim container|device`、`seq` 求值顺序、`feature_key`（=词汇表值）、`tokens`（UA 子串） |

### 外部库 `xsl_mock`（不分片）

| 表 | 说明 |
|---|---|
| `attribution_batch` | 批次台账：`batch_id` PK、`checksum`、`times_received` |
| `attribution_stat` | 桶级最终值：主键 `(tenant_id, campaign_id, channel_id, minute)`，迟到新版**覆盖** |
| `mock_order` | 假订单：`order_id` 幂等键、`click_id`（对账键）、`times_submitted` |

---

## 3. ClickHouse（事件明细 + 分钟聚合）

### `click_event`（明细 · ReplacingMergeTree）

按 `(short_code, click_time, event_id)` 排序、按 `toYYYYMM(click_time)` 分区。`event_id` 是幂等键，
读侧必须 `FINAL`，否则 Kafka at-least-once 的重投会被算进 count。

| 字段 | 说明 |
|---|---|
| click_id | 对账键 = 跳转 URL 上的 `xy_click_id`；被拦下的点击为空串 |
| device_type / os | 容器/设备大类（`unknown` 表示识别不出，与空串含义不同） |
| risk_score | 规则分累加（封顶 100） |
| is_bot | 分数 ≥ 阈值（`XSL_RISK_IS_BOT_THRESHOLD`，默认 40） |
| risk_flags | 事实位：bit0 频控拦截 / bit1 UA 自动化 / bit2 无 Referer / bit3 机房段 / bit4 配额耗尽 |
| feature_version | 判定所用快照短哈希，用于区分特征/规则变更 |

### `click_stat_minute`（聚合 · SummingMergeTree + 物化视图）

按 `(tenant_id, campaign_id, channel_id, minute)` 排序；`pv/uv_state/bot_pv/wx_pv/douyin_pv/browser_pv`。
SummingMergeTree 会折叠同键行、指标相加，**行数不是稳定量、按维度 SUM 才是**。
聚合表没有"被频控拦下"一档，所以看板的渠道/双指标视图读明细，不读聚合表。

---

## 4. Redis 键设计

| 键 | 用途 | TTL / 备注 |
|---|---|---|
| `sl:r:{code}` | 路由快照 L2 | 24h + 随机抖动 2h，`version` 守卫只允许变新 |
| `sl:r:nx:{code}` | 空值标记（防穿透） | 5 分钟 |
| `sl:cnt:{code}` | access_limit 剩余次数 | 1h；Lua 扣减，`-1` 耗尽、`-2` 键缺失需重建 |
| `sl:rl:{code}:{iphash}:{slot}` | 频控 60s 固定槽 | 单脚本 INCR + 首次 EXPIRE |
| `sl:nonce:{apiKey}:{nonce}` | 防重放 | 10 分钟 |
| `sl:tenant:api` | Hash：apiKey → tenant_id | gateway 鉴权唯一数据源 |
| `sl:pool:{ns}` / `sl:pool:{ns}:seen` | 短码池 List + 已用去重 | 预生成短码账本 |
| `sl:idem:{tenant}:{key}` | 创建幂等 | 24h 响应重放；占位 2 分钟看门狗续期 |
| `sl:admin:route-write:{code}` | 路由写临界区 | 10s |
| `sl:pool:refill:lock:{ns}` | 补池互斥 | — |
| 广播通道 `xsl:route:evict` / `xsl:risk:evict` | 清各实例 L1 / 标记风险快照过期 | 尽力而为，丢消息由 TTL 自愈 |

---

## 5. outbox 驱动的一致性模型

- **同事务**：`short_link` + `outbox` 同 `tenant_id` 分片轴，本地事务一次提交（`LinkTxWriter`）。
- **补偿**：`OutboxSyncService` 每 5s 扫 `status=0`（≤500 行），条件写 `UPDATE link_route ... WHERE version<?`，
  缺行时把 `link_route` 与 `code_tenant_index` 成对补齐，再走 `RouteCachePublisher` 写缓存 + 广播。
- **重放安全**：缓存侧同一 `version` 守卫；整表重放只会补齐，不会写回旧值（实测灌 1000 条同版本事件：`applied=0`、一行没动）。
- **坏事件**：`retry_count++` 到上限置 `status=2`，进积压指标 `xsl_outbox_backlog*`；`make outbox-resurrect` 人工复活。
