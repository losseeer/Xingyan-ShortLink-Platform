# 03 · 关键类与协作

> 本文回答：改代码时该看哪些类？它们各自的职责、不变量与陷阱是什么？
> 只列"改需求大概率会碰到"的类；完整的类清单见各模块目录。

---

## sl-common · 契约与纯工具

### `AttributionParamMerger` · 归因参数白名单拼接

把 `xy_click_id` 与白名单参数（`utm_*`）拼进目标 URL，插在 `#fragment` 之前；非白名单参数丢弃。
纯函数、无 IO，是数据面唯一允许的字符串加工点。

### `AttributionBatchCodec` · 回传批次的编号与校验和

`batch_id = xsl-{tenant}-{from}-{to}-{内容 hash 前 10 位}`，`checksum = sha1(规范化 items)`。
规范化会排序，所以 items 顺序不影响结果；发送端与接收端各算一遍、互相比对。

### `ShortCodeGenerator` · 不可预测短码

CSPRNG + Base62，长度 7。不用自增/时间戳，避免被枚举出"下一个可用的码"。

### `SnowflakeIdGenerator` · 雪花 ID

时间戳 + 节点 + 序列，含时钟回退处理；单机版，够用即可。

### `HmacSigner` · 签名与验签

定义四个头名、规范化串、`sign` / `verify` 与时间戳窗口。gateway 与 mock 回传接收共用同一套实现，
验收脚本也复用它——签名一处改、三处同时生效。

### `UrlAdmissionChecker` · 准入校验

按序拒绝：空 → 非法 URI → scheme 非 `https` → 含 userinfo → 含显式端口 → host 缺失 → host 不在白名单/IP 段。
白名单来自 `xsl.admission.allowed-hosts`。

### `ClickEvent` · 点击事件契约

字段与 `click_event` 列一一对应（SNAKE_CASE 序列化）。`eventId` 是幂等键；
`deviceType`/`os` 识别不出填 `unknown`，空串只表示"该列未写入"；`riskFlags` 位序见 `RiskRuleType`。

### `RouteConfig` / `RouteRule` · 路由快照与规则单元

`RouteConfig` 是 `link_route.route_json` 的快照：origin、状态、过期、配额、归因三字段、`rateLimitPerMinute`、
编译后的 `rules`。`RouteRule` 是通用三元组 `(condition_type, condition_op, condition_value)` + 四类 target。

### `RiskRuleType` / `RiskContract` · 事实位契约

`bit0` 频控拦截、`bit1` UA 自动化特征、`bit2` Referer 缺失、`bit3` 命中 IDC 段；`bit4`（配额耗尽）刻意放在
`RiskContract` 而不是规则类型里——它不是可配置规则，且绝不能复用 `bit0`，否则"被频控拦下"的口径会被污染。
**位只能往后加**，历史行已按旧位解释写入 ClickHouse。

### `RouteCacheContract` · 缓存键与 version 守卫

`sl:r:{code}` / `sl:r:nx:{code}` / `sl:cnt:{code}` 的键形态，以及 `SET_IF_NEWER_LUA`。
管理面写缓存、数据面回源写回，都用同一段 Lua 比较 version。

---

## sl-gateway

### `HmacAuthFilter` · 鉴权过滤器

见 [06 §4](06-core-flows.md)。两个坑：`/api/` 之外必须放行；成功分支要用哨兵值隔离，
否则 `switchIfEmpty` 会把"已放行"当成"未放行"再写 401。

---

## sl-admin · 管理面

### `LinkService` · 签发与治理（核心）

- **创建**：准入 → 短码分配（自定义/池）→ 选域 → `LinkTxWriter` 事务写 → 补写路由/索引 → 发缓存。
- **更新**：只允许 `access_limit` / `status` / `rate_limit_per_minute`，走 version 条件写；
  并发冲突重读重算（最多 8 次），用尽报 409。
- **规则替换**：`updateRules` 整体替换——规则集合有顺序语义（priority 冲突、default 唯一）。
- **归属校验**：`code_tenant_index` 比对租户，跨租户直接 403。
- **短码唯一性**：`Redis SETNX` 先占位，DB 主键兜底；`MAX_CODE_RETRIES=3`。
- 写路由时有 `sl:admin:route-write:{code}` 临界区锁（10s），覆盖一次事务写 + 缓存发布。

### `LinkTxWriter` · 同分片键本地事务

`short_link` + `outbox` 同 `tenant_id` 轴，一次本地事务。独立 bean 的存在是为了让
`@Transactional` 走代理——同类自调用会绕过事务。

### `ShortCodePoolService` · 预生成短码池

Redis List `sl:pool:{ns}` + 已用集合 `sl:pool:{ns}:seen`；低于水位按 `refill-ratio` 补池，补池有互斥锁。
租用是 `LPOP`，管理面事务里登记 `short_code_pool`。

### `IdempotencyFilter` · 创建幂等

见 [06 §5](06-core-flows.md)。占位键带 token，释放时只删自己那把；24h 内同 key 直接回放响应。

### `RouteRuleService` · 规则行式真源 ↔ 编译快照

校验（priority 唯一、default 至多一条、target 四类字段完整）→ 写 `route_rule` → 编译成 `List<RouteRule>`
塞进 `route_json.rules`。数据面永远不查 `route_rule`；两者不一致时以快照为准。

### `RouteCachePublisher` · 缓存回写 + 失效广播

`SET_IF_NEWER_LUA` 写 L2（TTL 24h + 随机抖动 2h，防同批过期同时击穿），写动了才广播 `xsl:route:evict`。
缓存写失败**向上抛**（留给 outbox 补偿），广播失败**不抛**（数据已在 DB 与 L2，为一条通知把成功写判成失败只会放大重放）。

### `OutboxSyncService` · 补偿同步器

每 5s、≤500 行、`status=0→1`、`retry_count` 到 `max-retry=10` 置 2。
应用事件前先比 version：事件比表旧就改用表里那份，任何情况下都不拿旧事件覆盖缓存。

### `AccessQuotaReconciler` · 配额快照

每 60s 把 Redis 权威扣减镜像进 `link_route.access_used`。快照独立成列而不是塞进 `route_json`，
避免每分钟一次的写击穿缓存。

### `DomainPolicy` · 生效域名

`status=0 ORDER BY weight DESC, domain ASC LIMIT 1`，30s 缓存。读不到表退回 `xsl.link.base-domain` 并计数。
平手排序必须固定，否则切换结果不可断言。

### `RiskRuleService` / `UaFeatureService` · 字典维护

`/internal/risk/rules`、`/internal/ua/features` 的整体替换语义：一次提交全量，未提交的被删除。
校验器挡住"清空某个 dim"（空表等于所有流量判 `unknown`）。写入后广播 `xsl:risk:evict`。

### `DictStore` / `XslBase` · 字典库访问

`xsl_base` 不分片，走独立 JDBC 连接，DataSource 刻意不注册为 Spring bean，避免被 ShardingSphere 接管。

---

## sl-jump · 数据面

### `JumpController` → `JumpResolver` / `JumpChain`

`JumpController` 只做 HTTP 编解码；`JumpResolver` 是按 `xsl.jump.mode` 条件装配的唯一实现；
`JumpChain` 是两条实现共用的抽象基类（顺序见 [06 §2](06-core-flows.md)）。

### `DynamicRouteResolver` / `Direct302Resolver`

只有 `chooseTarget` 不同：前者按 `rules` 的 priority 取首条命中，后者永远 302 到 `originUrl`。
回退只需 `XSL_JUMP_MODE=direct302`，频控/配额/事件顺序完全不变。

### `RouteRepository` · 三级读 + 防穿透

L1 Caffeine（30s，含空结果）→ L2 `sl:r:{code}` → L3 `link_route`；空值写 `sl:r:nx:{code}`（5min）。
回源写回用 version 守卫。命中层级进 `xsl_jump_route_lookup_total{level=local|redis|db|miss}`——
没有这层指标就无法回答"L1 到底有没有用"。

### `RateLimiter` · 频控

`(short_code, ip_hash)` 60s 固定槽，Lua `INCR + 首次 EXPIRE` 单键原子完成；阈值可被
`route_json.rate_limit_per_minute` 覆盖。Redis 不可用时退化为进程内窗口计数（`mode=local`），跳转不断。

### `AccessCounter` · 配额扣减

`sl:cnt:{code}` Lua 原子扣减，返回 `-1` 耗尽、`-2` 键缺失。键缺失时按
`access_limit − access_used − 重建缓冲` 播种；键不绑定路由版本，故管理面改 `access_limit` 时删键，
下次点击按新上限冷重建（只有删键失败才等 TTL 到期）。

### `RiskScorer` / `RiskService` / `RiskRuleSource`

纯函数评分：遍历快照规则累加 `risk_score`，命中的事实位或进 `risk_flags`；
`is_bot = score >= threshold`。`bit0` 由"本次是否被频控拦下"无条件置位，与规则开关无关。
`RiskRuleSource` 每 30s 刷新 `xsl_base.risk_rule` 快照，收 `xsl:risk:evict` 立即失效；MySQL 挂时沿用旧快照并计数。

### `ClientIdentity` · 客户端身份

只信 nginx 覆盖写入的 `X-Real-IP`（早期取 `X-Forwarded-For` 首元素可被伪造，频控可绕）；
`ip_hash` 用 `XSL_IP_SALT` 加盐，原始 IP 不落库。

### `UaFeatureSource` / `UaClassifier`

启动读 `xsl_base.ua_feature` 建快照（30s 刷新 + 广播失效），yml 那份只做初值和回退。
容器与设备是两次独立判定；`feature_key` 同时是规则条件值与 `click_event` 的取值，三者必须同一套词汇表。

### `Target` / `IntermediatePage` / `UrlLinkProvider`

四类 target 映射到两种响应形态；`app_scheme` 与 `wx_urllink` 需要中间页，
页内带本次 `xy_click_id`，所以**必须 `no-store`**（缓存会把 A 的 click_id 发给 B）。

### `ClickEventProducer` / `WalQueue`

异步 `send`，失败落 `${XSL_JUMP_WAL_DIR}` 按天 JSONL；15s 重放 + 启动时重放。
`WalQueue` 的关键约束是"重放不能阻塞请求线程"，以及重放失败要留可观测的积压指标。

### `RouteEvictSubscription` / `RiskEvictSubscription`

Redis Pub/Sub 订阅，收到即清对应 L1 或标记快照过期。尽力而为：丢消息由 TTL 自愈。

---

## sl-consumer

### `ClickEventBatchListener` · 批量消费

`batch=true` + `manual_immediate`：整批成功才 ack。单条反序列化失败转死信后跳过（毒消息重试无用）；
整批写失败先做 3 次进程内退避重试，仍失败则抛异常——不 ack、不转死信，让容器退避重投，
CH 恢复后整批写成功再提交 offset（死信投递本身失败同样抛异常、不推进 offset）。

### `ClickHouseWriter` · CH 写入与查询

HTTP + `JSONEachRow`，`async_insert=1&wait_for_async_insert=1`（`wait=1` 是 offset 语义的前提）。
提供 `writeBatch` / `execute` / 多行查询。

### `StatsController` / `StatsService` / `StatsWindow`

5 条只读接口；`StatsWindow` 负责解析、规范化时间串（先解析成时间对象再打回固定格式，杜绝注入）、
选择粒度、限制 8 天窗口。分类读 `risk_flags` 位，不读 `risk_score`。

### `AttributionPushService` / `AttributionPushController`

每 5 分钟回看 6 个已关闭分钟，从 `click_event FINAL` 现算四指标，按租户打包、HMAC 签名后 POST。
`batch_id` 内容寻址，所以"迟到变全"的那一版是覆盖而不是被幂等丢掉。

### `DeadLetterPublisher`

把解析失败的毒消息按原始 `ConsumerRecord` 原样转 DLQ，头里带原 topic/partition/offset 与失败原因。
同步等 broker 确认（≤5s）：死信本身失败时绝不推进主 offset。CH 写失败不走这里（无回灌路径，靠整批重试）。

---

## sl-mock

### `MockAttributionService` · 回传接收

顺序固定：**重算（checksum / batch_id）→ 幂等（batch_id 台账）→ 落库（按桶覆盖）**。
拒收的坏批次不入台账，否则"收到过一批坏数据"会污染台账口径。

### `MockOrderService` · 假订单

`order_id` 是幂等键，重复提交只加 `times_submitted`；对账工具用它算"订单 ↔ 点击"的 join 命中率。

### `MockSignature` · 回传验签

用收到的**原始字节**验签：重新序列化会改键序与空格，签名永远对不上。时间戳窗口与 gateway 同口径。

---

## 关键协作（一次点击，类视角）

```
JumpController
  → RouteRepository（Caffeine → Redis → MySQL）
  → JumpChain: status/expire → UaFeatureSource/UaClassifier
              → RateLimiter → AccessCounter
              → DynamicRouteResolver.chooseTarget
              → AttributionParamMerger → ClickEventProducer → WalQueue(失败)
  → 302 / IntermediatePage
ClickEvent → Kafka → ClickEventBatchListener → ClickHouseWriter → click_event
                                          └→ AttributionPushService → sl-mock
StatsService ← click_event FINAL ← StatsController ← nginx ← sl-console-web
```

---

## 改代码前的三件事

1. 动了 `sl-common` 的契约（`ClickEvent` / `RouteConfig` / `RiskContract` / `AttributionBatchCodec`）→ 三个进程一起改。
2. 动了 `risk_flags` 位序 → ClickHouse 里的历史行会失去解释，只能**新增位**，不能改含义。
3. 动了 `route_json` 结构 → 先确认 `RouteRepository` 的缓存 version 与 outbox 重放能消化旧快照。
