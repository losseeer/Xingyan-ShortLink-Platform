# 06 · 核心流程

> 本文回答：一次创建、一次点击、一条事件、一次配置变更分别经过哪些步骤？失败时会发生什么？
> 关键类的逐行说明见 [03-key-classes.md](03-key-classes.md)。

---

## 1. 短链创建（管理面）

```
POST /api/v1/links
  → gateway：HMAC 验签 → 注入 X-Tenant-Id
  → admin：IdempotencyFilter（Idempotency-Key 命中则直接回放 24h 内的响应）
  → LinkService.create
       ① 准入校验 UrlAdmissionChecker（https / 域名白名单 / 禁 IP）
       ② 短码分配：自定义码（Redis SETNX 占位 + DB 唯一约束兜底）或池租用（sl:pool:{ns}）
       ③ 选生效域名 DomainPolicy（xsl_base.domain_pool，30s 缓存）
       ④ 事务写（LinkTxWriter）：short_link + outbox，同一 tenant_id 分片
       ⑤ 事务后：补写 link_route（含编译后的 rules 快照）+ code_tenant_index（同一 short_code 分片）
       ⑥ 缓存发布 RouteCachePublisher：Lua version 守卫写 sl:r:{code} → 广播 xsl:route:evict
  → 返回 short_code / short_url / route_version
```

**一致性口径**：④ 是唯一的事务边界；⑤ 失败不影响创建成功，`outbox(status=0)` 由补偿链路在 5s 内收敛。
`route_version` 是"这次写入占到的版本"，缓存与 DB 必须取同一个值。

**短码唯一性**：Redis SETNX 是第一道防线，`code_tenant_index`/`link_route` 主键是第二道；
自定义码冲突回 `409 SL-4090`，并发写同码回 `409 SL-4091`。

---

## 2. 跳转（数据面主链路）

```
GET /s/{code}
  → JumpController → JumpChain（Direct302Resolver / DynamicRouteResolver 共用）
  ① 路由读取 RouteRepository：Caffeine(30s) → Redis sl:r:{code} → MySQL link_route
        · 空值标记 sl:r:nx:{code}（5min）防穿透
        · 回源写回用 Lua version 比较，旧值不会覆盖新值
  ② 状态与过期：status≠0 → 403；expire_time 已过 → 410
  ③ UA 分类：容器（wechat/douyin/qq/weibo/alipay/unknown）+ 设备（ios/android/desktop）
        真源是 xsl_base.ua_feature 的 30s 快照，yml 只做启动初值与回退
  ④ 频控 RateLimiter：(short_code, ip_hash) 60s 固定槽；超阈值 → 429 + Retry-After
        被拦仍继续走 ⑤⑥ 并发事件（risk_flags bit0），否则看板看不见"被拦的量"
  ⑤ 配额扣减 AccessCounter：sl:cnt:{code} Lua 原子扣减；耗尽 → 410（bit4）
  ⑥ 一级决策 chooseTarget：按 priority 取首条命中规则，四类 target 决定 302 还是 200 中间页
  ⑦ 归因拼接 AttributionParamMerger：白名单参数 + xy_click_id（一次）
  ⑧ 事件投递 ClickEventProducer：KafkaTemplate.send 异步，失败落 WAL
  ⑨ 响应：302（Location）或 200 中间页（Cache-Control: no-store）
```

**顺序即语义**：

- 频控在配额**之前**：否则刷量能自己把配额烧光（把"被刷"变成"链接失效"）。
- 频控在状态/过期**之后**：否则随机码探测会给每个猜测值都建一个 60s 键。
- 被拦/超配额仍发事件：`blocked_pv` 与 `quota` 才有数据可看。

**配额重建**：`sl:cnt:{code}` 丢失时（`Lua 返回 -2`）按
`access_limit − link_route.access_used − XSL_JUMP_CNT_REBUILD_BUFFER` 播种（宁可少放不可超放），
`access_used` 由管理面每 60s 回写。

---

## 3. 事件链路（异步归因）

```
jump ──send(键=short_code)──> Kafka shortlink-click (4 分区)
   │  send 失败（回调异常/同步抛错）
   └─> WalQueue：按天 JSONL 落盘 → @Scheduled 每 15s + 启动时重放（at-least-once）

consumer（batch=true, max-poll-records=5000, concurrency=4, manual_immediate）
   ① 整批序列化为 JSONEachRow → POST ClickHouse（async_insert=1&wait_for_async_insert=1）
   ② 单条脏消息：DeadLetterPublisher 写 shortlink-click-dlq 后跳过（带原 topic/partition/offset 头，供重放）
        · 同步等 broker 确认（≤5s），确认不了就不提交 offset
   ③ 整批写失败：3 次进程内退避重试，仍失败则抛异常——不 ack、不转死信，由容器退避重投
   ④ 成功后才提交 offset
```

**幂等**：`event_id` 是主键语义，`click_event` 是 `ReplacingMergeTree`，读侧 `FINAL` 去重。
WAL 与 Kafka 双写都不做"恰好一次"，重复由 `event_id` 消化。

---

## 4. HMAC 鉴权（gateway）

```
客户端：canonical(method, path, query, timestamp, nonce, body) → HMAC-SHA256
  → 头 X-Api-Key / X-Timestamp / X-Nonce / X-Signature

gateway HmacAuthFilter
  ① 仅 /api/** 生效
  ② 四头齐备？→ 否则 401
  ③ 时间戳窗口 ±5min
  ④ SETNX sl:nonce:{apiKey}:{nonce}（10min）→ 失败=重放 401
  ⑤ 重算签名比对
  ⑥ 查 sl:tenant:api 得 tenant_id → 装饰器注入 X-Tenant-Id → 转发 admin
```

**响应式陷阱（已修）**：成功链路 `chain.filter()` 返回 `Mono<Void>`（空完成），若在其后尾随
`switchIfEmpty(拒绝)`，会在放行后误触发写 401；修复方式是用 `thenReturn(TRUE)` 哨兵隔离成功/失败分支。

---

## 5. 创建幂等（admin）

`IdempotencyFilter` 的两段式：

1. 先占键 `sl:idem:{tenant}:{key}`（占位 TTL 2 分钟，看门狗续期）；占位失败说明有请求在飞。
2. 请求结束后写入 24h 的响应重放体；释放键时比对 token，只删自己那把。

因此"主办方网络抖动重试"不会产生重复链接，也不会读到别人的响应（租户参与键）。

---

## 6. 缓存一致性与 outbox 补偿

```
写路径（LinkService 直写）:
   UPDATE link_route SET route_json=?, version=v WHERE short_code=? AND version<v
   → RouteCachePublisher.setIfNewer(sl:r:{code}, v)
   → PUBLISH xsl:route:evict {code}         // 各 jump 实例清 L1

补偿路径（OutboxSyncService，每 5s）:
   SELECT ... FROM outbox WHERE status=0 LIMIT 500
   → 事件比表旧？用表里那份（最权威的一份）
   → 缺行 → 成对补 link_route + code_tenant_index
   → 条件写 + 缓存 version 守卫 + 广播
   → status=1；坏事件 retry_count++ → 上限置 2 并进积压指标
```

**为什么重放安全**：每次应用都是 `WHERE version<?` 的条件写，缓存侧同一守卫；
实测灌 1000 条与快照同版本的事件，全部判为"已被取代"（`applied=0`、一行没动、一条广播没发）。

**广播丢失**：只是"变慢"，L1 的 30s TTL 会自愈；正确性不依赖广播。

---

## 7. 多域名切换（`domain_pool`）

1. `DomainPolicy` 每 30s 从 `xsl_base.domain_pool` 读一次：`status=0` 中 `weight DESC, domain ASC` 取第一条。
2. 把某个域置 `status=2` 就是一次切域：**31 秒后新建的链接换到下一个域**（这个界就是缓存 TTL）。
3. 存量码在旧域仍然照常跳转——封禁的语义是"不再用它发新码"，不是作废已发放物料。
4. 字典库读不到：退回 `xsl.link.base-domain` 并计数 `xsl_domain_pool_total{result=fallback}`，连接超时压到 1.5s。

---

## 8. 归因回传闭环（consumer → mock）

```
每 5 分钟（XSL_PUSH_INTERVAL）：
  ① 回看 6 个"已关闭"的分钟（6 不是余量，是接缝下限：回看短于间隔时会有分钟永远不进窗口）
  ② 从 click_event FINAL 现算 pv/uv/valid_pv/bot_pv（不读聚合表：聚合表没有 valid_pv）
  ③ 按租户组装 batch：batch_id = f(分钟边界 + 内容 hash)，checksum = sha1(规范化 items)
  ④ HMAC 签名 → POST {XSL_PUSH_ENDPOINT}/mock/attribution/batches
  ⑤ mock 侧重算 checksum/batch_id：不符 400 不入台账；同 id 只加 times_received
  ⑥ 迟到变全的新版是覆盖（主键 = 聚合轴），不会被幂等当成重复丢掉
```

不重试、不维护水位：失败等下一轮，同内容算出同一个 `batch_id`。代价是迟到超过回看窗口的点击不进回传，这条边界写在文档里。

---

## 9. 配额对账（admin）

```
每 60s（XSL_QUOTA_RECONCILE）：
  SCAN/批量读 sl:cnt:{code} → UPDATE link_route SET access_used=?, access_used_at=NOW()
```

Redis 是权威值、MySQL 是快照。快照放独立列而不是 `route_json` 字段，因为 `route_json` 带 version、
是缓存契约，每分钟一次的写会击穿 L1/L2。

---

## 10. 故障降级矩阵

| 故障 | 行为 | 代价 |
|---|---|---|
| admin / gateway 挂 | 存量短链照常 302 | 新链接无法签发 |
| MySQL 挂 | 热码命中 L1/L2 继续跳；冷码 504 | 管理面快速失败（500 + `SL-5000`，不回 `short_code`） |
| Redis 挂 | 频控退化进程内（`mode=local`）、配额按快照重建；302 全部拿到 | 每击 44ms → 560ms（要等一次调用失败才回落） |
| Kafka 挂 | 事件落 WAL，302 不受影响 | 事件延迟，WAL 积压（`xsl_jump_wal_backlog_bytes`） |
| consumer 挂 | 事件在 Kafka 堆积；统计停在旧数据 | lag 增长 |
| ClickHouse 挂 | 统计 503 + `SL-5000`；消费整批退避重试（不 ack，逐轮重投） | 看板不可用，事件留在 Kafka 不丢 |
| 单台 jump 挂 | nginx `max_fails=3 fail_timeout=5s` 摘除 | 另一实例继续服务 |

完整逐行演练见 [drill-8-3.sh](../../scripts/drill-8-3.sh)（41/41）与 `bench/reports/2026-10-15-1501-m3-drill-8-3.md`。

---

## 11. 一次点击的完整调用链（速查）

```
Nginx :80 /s/{code}
  → sl-jump :8020
      RouteRepository（L1/L2/L3） → status/expire → UA 分类
      → RateLimiter → AccessCounter → chooseTarget → 归因拼接
      → ClickEventProducer → Kafka（异步）
      → 302 Location（含 xy_click_id + 白名单参数）
浏览器 → mock 购票页 :443
点击事件 → Kafka → sl-consumer → ClickHouse(click_event)
                             └→ 5 分钟回传 → sl-mock（对账基准）
看板 :8081 → nginx → consumer /api/v1/stats/** → ClickHouse(FINAL)
```
