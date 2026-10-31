-- ClickHouse 事件明细 + 分钟聚合。
-- docker-entrypoint-initdb.d 只在数据卷首次创建时执行；卷已存在时用
--   clickhouse-client / HTTP 接口重放本脚本（`make ch-schema`，全幂等）。
--
-- 变更顺序：先加列，再换 consumer，最后才换 jump。
-- 反过来会留一个"新 jump 已在消息里带 click_id、而列还不存在"的窗口：JSONEachRow 对未知字段直接报错，
-- 那段时间的事件写不进去——consumer 重试三次后抛错、不提交 offset，同一批被反复重投，分区停在这一批上
-- （当前没有死信表，也没有跳过路径）。

CREATE DATABASE IF NOT EXISTS xsl;

-- 明细表是 ReplacingMergeTree：重复行要等后台合并才折叠，所以读侧必须 FROM ... FINAL，
-- 否则 Kafka at-least-once 的重投会被算进 count 与聚合。
CREATE TABLE IF NOT EXISTS xsl.click_event
(
    event_id     String,
    short_code   LowCardinality(String),
    click_id     String,
    click_time   DateTime,
    ip_hash      String,
    user_agent   String,
    referer      String,
    device_type  LowCardinality(String),
    os           LowCardinality(String),
    province     LowCardinality(String),
    city         LowCardinality(String),
    channel_id   LowCardinality(String),
    campaign_id  LowCardinality(String),
    promoter_id  LowCardinality(String),
    utm_params   String,
    risk_score   UInt8,
    is_bot       UInt8,
    risk_flags   UInt8,
    feature_version LowCardinality(String),
    tenant_id    UInt64
)
ENGINE = ReplacingMergeTree
PARTITION BY toYYYYMM(click_time)
ORDER BY (short_code, click_time, event_id);

-- 老数据卷：ADD COLUMN 只改元数据，不重写已有 parts；读旧 part 时该列返回默认值空串
-- （空串有两种含义：该列写入前就存在的行，以及被频控拦下的点击）。
ALTER TABLE xsl.click_event ADD COLUMN IF NOT EXISTS click_id String AFTER short_code;

-- 事实位与判定版本：risk_flags bit0 被频控拦下 / bit1 UA 命中自动化特征 / bit2 Referer 缺失 /
-- bit3 命中 IDC 段；feature_version 记下这次判定用的是哪一版特征表。
-- 历史行的 bit0 不在这里回填：SQL 文件里没有条件判断，把 mutation 塞进这份幂等重放脚本，
-- 每次 `make ch-schema` 都会留下一条 mutation 记录。回填走 scripts/risk-backfill.sh（一次性、可重跑）。
ALTER TABLE xsl.click_event ADD COLUMN IF NOT EXISTS risk_flags UInt8 AFTER is_bot;
ALTER TABLE xsl.click_event ADD COLUMN IF NOT EXISTS feature_version LowCardinality(String) AFTER risk_flags;

-- 聚合表是 SummingMergeTree：合并会把同键行折叠、指标相加，所以行数不是稳定量、按维度 SUM 指标才是；
-- 未合并时同一个键可能仍有几行，取值要聚合而不是数行。
CREATE TABLE IF NOT EXISTS xsl.click_stat_minute
(
    minute       DateTime,
    tenant_id    UInt64,
    campaign_id  LowCardinality(String),
    channel_id   LowCardinality(String),
    pv           SimpleAggregateFunction(sum, UInt64),
    uv_state     AggregateFunction(uniq, String),
    bot_pv       SimpleAggregateFunction(sum, UInt64),
    wx_pv        SimpleAggregateFunction(sum, UInt64),
    douyin_pv    SimpleAggregateFunction(sum, UInt64),
    browser_pv   SimpleAggregateFunction(sum, UInt64)
)
ENGINE = SummingMergeTree
ORDER BY (tenant_id, campaign_id, channel_id, minute);

CREATE MATERIALIZED VIEW IF NOT EXISTS xsl.click_stat_minute_mv
TO xsl.click_stat_minute
AS SELECT
    toStartOfMinute(click_time)               AS minute,
    tenant_id,
    campaign_id,
    channel_id,
    count()                                   AS pv,
    uniqState(ip_hash)                        AS uv_state,
    countIf(is_bot = 1)                       AS bot_pv,
    countIf(device_type = 'wechat')           AS wx_pv,
    countIf(device_type = 'douyin')           AS douyin_pv,
    countIf(device_type NOT IN ('wechat', 'douyin')) AS browser_pv
FROM xsl.click_event
GROUP BY minute, tenant_id, campaign_id, channel_id;
