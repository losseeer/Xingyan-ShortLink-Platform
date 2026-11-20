# 星演宣发短链平台 — 并行多 Agent 代码审查报告

- **审查日期**：2026-11-18
- **审查方式**：6 个子 agent 并行，分别聚焦 ①架构设计 ②注释冗余 ③代码逻辑 ④代码可读性 ⑤代码风格 ⑥潜在 bug；均覆盖核心链路（签发 → 302 跳转+归因 → 点击事件 → ClickHouse 聚合 → 归因回传）。
- **审查范围**：`sl-common` / `sl-gateway` / `sl-admin` / `sl-jump` / `sl-consumer` / `sl-mock` 的 `src/main`、`src/test`，各模块 `pom.xml`，`sl-console-web/src`，并与 `docs/DESIGN.md` 对照。
- **性质**：纯只读审查。未修改、未新增、未删除任何源代码文件。
- **去重结果**：6 份原始清单合计约 62 条发现，合并重复后为 **43 条独立问题**。严重程度分布：**Critical 2 / Major 24 / Minor 13 / Info 4**。
- **路径说明**：以下路径均相对于仓库根目录 `/Users/dedsecczk/Dev/Xingyan-ShortLink-Platform`。行号经主审复核关键项后确认。

---

## 1. 优先修复清单（Top 10）

按「可利用性 × 影响 × 修复成本」排序。P0 建议发布前处理，P1 本迭代内，P2 排期。

| # | 优先级 | 问题 | 位置 | 一句话修复 |
|---|---|---|---|---|
| 1 | P0 | 雪花 ID 时钟回拨持锁自旋，可冻结整条跳转链 | `sl-common/.../id/SnowflakeIdGenerator.java:41-57` | 改为逻辑时钟偏移，超阈值直接告警降级，不在锁内等墙上时钟 |
| 2 | P0 | 事件链写 ClickHouse 失败耗尽重试后永久丢数据、无死信 | `sl-consumer/.../ClickEventBatchListener.java:53-70` | 接 `DefaultErrorHandler` + DLQ，绝不吞异常推进 offset |
| 3 | P0 | `xy_click_id` 键分裂：URL 落地值与事件值不一致，归因静默作废 | `sl-common/.../attribution/AttributionParamMerger.java:48-53` | 拒绝 `origin_url` 预置该保留参数，或复用它作为事件 clickId |
| 4 | P0 | `batch_id` 编入查询窗口边界，重投幂等失效、台账持续膨胀 | `sl-common/.../attribution/AttributionBatchCodec.java:59-62` | batch_id 去掉 from/to，改用 items 自身 minute 边界 + 内容 hash |
| 5 | P0 | HMAC 时间戳 `Math.abs` 溢出，可绕过新鲜度窗口 | `sl-common/.../security/HmacSigner.java:51-53` | 改为不溢出的区间比较或 `subtractExact` |
| 6 | P0 | 配额耗尽（410）不发事件，数据面行为与频控拦截不一致 | `sl-jump/.../JumpChain.java:112-114` | 同样 `publish(buildEvent(...))`，并区分两类拦截事实位 |
| 7 | P1 | outbox 手动重放与定时任务并发捞取同一批事件 | `sl-admin/.../outbox/OutboxSyncService.java:113-149` | `SELECT ... FOR UPDATE SKIP LOCKED` 或 Redis 锁串行化 |
| 8 | P1 | 数据面运行期裸连管理面 `xsl_base` 字典库，绕过 enforcer | `sl-jump/.../dict/XslBaseJdbc.java:8-31` | 连接配方/表契约下沉 sl-common，抽象为 `DictionarySource` 端口 |
| 9 | P1 | 幂等执行超 2 分钟时 IN_PROGRESS 过期，重复创建链接 | `sl-admin/.../idem/IdempotencyFilter.java:79,98-102` | Lua 比较 token 后写结果，或看门狗续期 |
| 10 | P1 | `default` 规则 priority 未强制最大，配错即全量走默认目标且无告警 | `sl-jump/.../DynamicRouteResolver.java:81-95` | 无条件规则强制排最后匹配，或管理面校验其 priority 最大 |

---

## 2. Critical（严重：核心链路不可用或数据永久丢失）

### C1. 雪花 ID 时钟回拨时在持锁状态下自旋等待
- **问题类型**：代码逻辑 / 容错
- **位置**：`sl-common/src/main/java/com/xingyan/shortlink/common/id/SnowflakeIdGenerator.java:41-57`（`waitUntil` 见 60-67）
- **问题**：`now < lastTimestamp` 时把 `now` 钉在 `lastTimestamp`（一个"未来"时间戳）继续发号；一旦 12 位序列耗尽（`sequence == 0`），`waitUntil(lastTimestamp)` 在 `synchronized` 方法内自旋，直到墙上时钟追平那个未来时间点。回拨幅度越大，阻塞越久。
- **影响**：`nextId()` 供 `xy_click_id`/`traceId` 及事件 ID 共用。宿主机睡眠或 NTP 大幅校时后，整条 jump 跳转链（所有 302）会卡在锁上，与类注释"不放大故障"的意图相反。
- **建议**：引入 `clockOffset`，回拨时在偏移后的逻辑时钟上发号；设回拨容忍阈值，超阈值时 fail-fast 告警或用独立 backoff 生成器，绝不在持锁状态下等待墙上时钟追平。
- **来源**：逻辑 agent（独立复核确认）。

### C2. 事件链路缺乏死信兜底，写 ClickHouse 失败即永久丢数据
- **问题类型**：架构设计 / 一致性
- **位置**：`sl-consumer/src/main/java/com/xingyan/shortlink/consumer/ClickEventBatchListener.java:53-70`；关联反序列化丢弃 `44-51`
- **问题**：写失败走「进程内 3 次 + 容器默认 9 次」有界重试，耗尽后抛异常由容器推进 offset；脏消息反序列化失败仅计数丢弃。两条路径均无 DLQ。类注释已诚实承认"这一批即丢失（未接死信）"。
- **影响**：ClickHouse 停机超过约 2 分钟即发生静默数据丢失；jump 侧 WAL 只覆盖 Kafka 发送失败、不覆盖 CH 写入失败，因此该链路无任何兜底。与 DESIGN §6.3/§8.3"恢复后一行不少"及"丢失率 <0.01%"的口径冲突。现有演练只覆盖 19s 短时故障，掩盖该缺口。
- **建议**：配置 `DefaultErrorHandler` + `RecoveryCallback`，失败批写持久化 DLQ（Kafka topic 或 CH 表）供重放；或带上限告警的无限退避重试，绝不吞异常推进 offset；在 DESIGN §8.3 写明"最长可容忍 CH 停机时长"并补长时停机演练。
- **来源**：架构 agent、bug agent（合并）；主审复核确认属已知设计取舍但影响重大。

---

## 3. Major（严重：核心功能错误 / 静默数据错误 / 安全隐患 / 系统性规范缺失）

### 3.1 一致性与幂等

**M1. `xy_click_id` 对账键分裂**
- **位置**：`sl-common/.../attribution/AttributionParamMerger.java:48-53,70`
- **问题**：目标 URL 已含 `xy_click_id` 时，`existing.contains(CLICK_ID_KEY)` 为真，新生成的 `clickId` 不注入 URL，但 `Result.clickId()` 仍返回这个新值并被写入 ClickEvent。
- **影响**：落地页携带的是旧值、事件里是新值，订单回传按 URL 键无法匹配任何事件，归因对账命中率静默下降。准入检查 `UrlAdmissionChecker` 不校验 query，运营在 `origin_url` 预置该参数是合法输入。
- **建议**：在创建接口/准入校验中拒绝 `origin_url` 含 `xy_click_id`（推荐，视为保留参数），或复用该值作为事件 clickId；两者必须同源。补对应用例。
- **来源**：架构 agent、逻辑 agent（去重合并）；主审复核确认。

**M2. `batch_id` 编入查询窗口边界，内容寻址幂等失效**
- **位置**：`sl-common/.../attribution/AttributionBatchCodec.java:59-62`；调用 `sl-consumer/.../push/AttributionPushService.java:119-122,175`
- **问题**：`batch_id = xsl-{tenant}-{from}-{to}-{hash}`，而 `pushOnce()` 每轮用 `LocalDateTime.now()` 重算窗口（5 分钟右移）。连续两轮 items 内容未变（低流量常见）或失败后等下一轮重投时，窗口已变 → batch_id 必不同。
- **影响**：接收端以 batch_id 为主键幂等，"内容没变 → id 相同被吸收"的设计失效：`times_received` 恒为 1、`duplicated` 指标永不增长、台账每轮每租户新增一行持续膨胀。
- **建议**：batch_id 去掉 from/to，只用 `tenant + 排序后的 items (minute,campaign,channel) + checksum`；若需窗口语义，用 items 自身的最小/最大 minute 而非查询窗口边界。
- **来源**：bug agent；主审复核确认。

**M3. outbox 手动重放与定时任务并发捞取同一批事件**
- **位置**：`sl-admin/.../outbox/OutboxSyncService.java:113-149,183,199-205`
- **问题**：`syncOnce()` 同时被 `@Scheduled`（5s）与 `/internal/outbox/replay` 触发，捞取用普通 `SELECT`，无 `FOR UPDATE SKIP LOCKED`、无分布式锁；两线程可拿到同一批 `status=0` 事件并发 `deliver()`。
- **影响**：`ensureTenantIndex()` 双方都读到空 owners 又都 INSERT，一方抛 `DuplicateKeyException` 被 `markFailure()` 记失败；已投递成功的事件被误加 `retry_count` 甚至置 `status=2` 死信，outbox 状态与真实进度错乱。
- **建议**：捞取加 `FOR UPDATE SKIP LOCKED` 或 Redis 锁串行化 `syncOnce`；`markFailure`/`markDelivered` 按影响行数判断，避免误记。

**M4. 幂等执行超 2 分钟时重复创建链接**
- **位置**：`sl-admin/.../idem/IdempotencyFilter.java:79,98-102`
- **问题**：`IN_PROGRESS_TTL=2min`，但完成后无条件 `redis.set(redisKey, result, 24h)` 覆盖。执行超 2 分钟时首个请求标记过期、第二请求 `setIfAbsent` 成功并执行，首个请求完成后再覆盖第二请求状态。
- **影响**：两个同幂等键请求都执行 `chain.doFilter`，`create()` 用池码创建两条同 URL 链接，幂等保证被打破。
- **建议**：写结果前用 Lua 比较 token，仅当当前值仍是自己的 `in-progress:<uuid>` 才写入；或用看门狗续期使 TTL 覆盖最大请求时长。

**M10. 归因按桶覆盖无单调性护栏**
- **位置**：`sl-mock/.../attribution/MockAttributionService.java:71-88`
- **问题**：`ON DUPLICATE KEY UPDATE ... = new.pv` 无条件覆盖，没有时间戳/序号判断"新批次是否真更新"；迟到的旧版本（内容不同→新 batch_id→判 ACCEPTED）会覆盖较新的已修正值。
- **影响**：乱序投递时统计回退，与"补投按桶覆盖取更准值"的设计意图相反。
- **建议**：`attribution_stat` 增加版本/接收时间列，覆盖加单调条件；或用窗口末位纳入版本排序，只接受更晚版本。

### 3.2 数据面/管理面边界与跨模块契约

**M5. enforcer 掩盖的数据面运行期强耦合**
- **位置**：`sl-jump/.../dict/XslBaseJdbc.java:8-31`；`sl-admin/.../link/XslBase.java:14,24-38`；`sl-jump/pom.xml:77-100`
- **问题**：maven-enforcer 只禁止 jump→admin/gateway 的**编译期**依赖，但 jump 自建 Hikari 连接池裸连管理面拥有的 `xsl_base` 库读 `risk_rule`/`ua_feature` 真源表，连接配方从 admin 逐行复制（源码注释"形状相同但各留一份"）。enforcer 还是单向的，未禁 admin→jump。
- **影响**："数据面不依赖管理面"仅构建期成立；运行期强依赖字典库 schema 与连接参数，任一漂移静默改变 UA 分类与风控判定且无告警。未来新增管理面对数据面的依赖不会被拦截。
- **建议**：连接配方、库名、表/SQL 契约下沉 sl-common 零依赖 contract 类，或抽象 `DictionarySource` 端口由部署注入；根 pom 增加全局双向依赖方向规则 + ArchUnit 测试禁止跨库表名硬编码。

**M16. Redis 键前缀作为跨模块契约却散落魔法字符串**
- **位置**：`sl-admin/.../route/RouteCachePublisher.java:51`；`sl-jump/.../route/RouteRepository.java:106,108,134,149`；`sl-jump/.../AccessCounter.java:75`；`sl-admin/.../recon/AccessQuotaReconciler.java:72`
- **问题**：DESIGN §4.3 定为跨模块契约的 `sl:r:{code}`、`sl:r:nx:{code}`、`sl:cnt:{code}` 未进 `RouteCacheContract`，以字面量散落 admin/jump 多处。
- **影响**：任一处改前缀，对端静默读写错位——L2 永久 miss 打爆 DB，或对账读错键算错配额，无编译期/运行期告警。另 `RouteCachePublisher`（24h+jitter）与 `RouteRepository.writeBackIfNewer`（24h 固定）TTL 口径不一。
- **建议**：在 `RouteCacheContract` 增加 `routeKey/nullMarkKey/accessCounterKey` 静态方法统一调用；CI 扫描禁止业务代码出现键前缀字面量；统一 TTL 口径。

**M20. 订阅容器启动失败否决整个 jump，注释给出错误安全承诺**
- **位置**：`sl-jump/.../route/RouteEvictSubscription.java:18-20`；`sl-jump/.../risk/RiskEvictSubscription.java:12-13`；`docs/DESIGN.md:634`
- **问题**：两处注释声称"不因订阅失败影响启动"，但 DESIGN §8.3 两次实测记录：Redis 主机名解析不到时监听 bean 启动失败会否决整个应用上下文，jump 起不来。
- **影响**：按注释判断"启动期无需关心 Redis"会被打脸；脚本化部署把可自愈的 JVM 启动失败误判为部署故障，削弱"Redis 挂时跳转不能停"的核心架构表达。
- **建议**：给 `RedisMessageListenerContainer` 配容错启动（延迟订阅或失败降级为不订阅并打点）使注释成立；否则修正注释并与 DESIGN 对齐，作为已知缺口统一处理。

### 3.3 安全

**M6. `X-Api-Key` 明文既作身份标识又直接充当 HMAC 密钥**
- **位置**：`sl-gateway/.../auth/HmacAuthFilter.java:73-77`；`sl-mock/.../attribution/MockSignature.java:7,39`
- **问题**：验签密钥直接取请求头 `X-Api-Key`，key 同时是查租户的键，注释亦承认"api key 同时就是密钥"。
- **影响**：HMAC 只证明"持有这把 key"，未提供超越"key 存在于字典"的额外保证；key 一旦泄露（配置库、日志、抓包），即可对该租户伪造任意签名请求。无密钥轮换隔离。
- **建议**：身份标识 `api_key` 与签名密钥 `api_secret` 分离，请求头只带 key，服务端查字典得 secret 验签；支持轮换与吊销。

**M13. `ip_hash` 计算失败静默返回空串**
- **位置**：`sl-jump/.../risk/ClientIdentity.java:47-49`
- **问题**：`hash()` 的 `catch (Exception e) { return ""; }` 无日志、无指标。
- **影响**：`ip_hash` 是脱敏标识、频控键与 `ClickEvent.ip_hash` 唯一来源。SHA-256 一旦取不到，所有 IP 变空串：`(code, "")` 频控键全局共享、点击明细脱敏列失效，且系统无任何告警——典型的"把失败伪装成结果"。
- **建议**：SHA-256 属平台必备算法，失败应 fail-fast 抛 `IllegalStateException`；若确需降级必须 log.error + 计数器，并让事件明确标注不可用，不给看似合法的空值。

**M21. HMAC 时间戳新鲜度校验整数溢出**
- **位置**：`sl-common/.../security/HmacSigner.java:51-53`；同类 `sl-gateway/.../HmacAuthFilter.java:69`、`sl-mock/.../MockSignature.java:36`
- **问题**：`Math.abs(nowMillis - timestampMillis)`，两 long 相减可溢出；`timestamp = Long.MIN_VALUE` 时 `Math.abs(Long.MIN_VALUE)` 仍为负，`<= 窗口` 判为 true。
- **影响**：构造 `X-Timestamp: -9223372036854775808` 可绕过 5 分钟新鲜度窗口。因时间戳参与签名，单独无法伪造身份，但使时间窗判断失效。
- **建议**：改为 `ts > now + WINDOW || ts < now - WINDOW`（对边界做溢出保护），或用 `Math.subtractExact` 捕获 `ArithmeticException` 后拒绝。

### 3.4 逻辑正确性

**M7. `default` 规则 priority 未强制最大，配置错误即全量走默认目标**
- **位置**：`sl-jump/.../DynamicRouteResolver.java:81-95`；`sl-admin/.../link/RouteRuleService.java:88-105`
- **问题**：规则按 priority 升序取首条命中、`default` 恒真；管理面只校验 priority 唯一与 default 唯一，不强制 default 的 priority 最大。
- **影响**：default 配了较小 priority 就永远先命中，UA/设备/时间窗规则全部不可达，所有流量静默走默认目标且无告警。
- **建议**：数据面把 `unconditional()` 规则强制排最后匹配，或管理面校验其 priority 大于所有条件规则。

**M8. 一行 `feature_key='unknown'` 导致整份 UA 特征表刷新被静默丢弃**
- **位置**：`sl-jump/.../ua/UaFeatureSource.java:117-144`；`sl-common/.../route/UaClassifier.java:121-124`
- **问题**：读侧 `compile()` 用 `UaContainer.fromKey(key).isPresent()` 判合法，该方法对 `"unknown"` 返回 present，于是该行被接受；随后 `new UaClassifier(...)` 因显式拒绝 `"unknown"` 抛异常，被 `load()` catch 吞掉并 `return current`。
- **影响**：只要库里出现这样一行（写侧 API 拒绝，但直接改库/迁移不会），整表刷新永久停留在旧版本，动态路由与事件分类依据无法更新。
- **建议**：读侧与写侧 `validate` 对齐，显式跳过 `"unknown"` 并单独计数，让单行脏数据只影响该行。

**M9. 配额耗尽返回 410 时不发事件，与频控拦截行为不一致**
- **位置**：`sl-jump/.../JumpChain.java:112-114`（对比频控分支 `103-110`）
- **问题**：频控命中会发带 RATE_OVER 位的事件，而 `access_limit` 耗尽分支不发任何事件。
- **影响**：配额耗尽的点击在 ClickHouse 完全不可见（既不计 pv 也不计 blocked_pv），看板无法观测配额拦截，`valid+blocked+bot >= pv` 口径失真。
- **建议**：配额拦截分支同样 `publish(buildEvent(...))`，并引入独立事实位区分"频控拦截"与"配额耗尽"。

**M11. 雪花节点号由哈希/随机数生成，集群内不保证唯一**
- **位置**：`sl-common/.../id/SnowflakeIdGenerator.java:22-32`；`sl-jump/.../JumpConfig.java:20-24`；`sl-admin/.../LinkInfraConfig.java:23-26`
- **问题**：jump 用 `identity.hashCode() & 0x3FF`（约 1/1024 碰撞），admin 默认构造器用 `SecureRandom` 随机节点号，均非确定性唯一。
- **影响**：两实例节点号碰撞时，同一毫秒生成的 `xy_click_id`/事件 ID 可能重复，破坏 ReplacingMergeTree 幂等前提与对账唯一性。
- **建议**：部署侧显式配置 `XSL_NODE_ID`（0..1023）并启动日志打印，或向 Redis 注册仲裁唯一 nodeId。
- **来源**：架构、逻辑、风格、bug 四 agent 重复报告（已合并）；主审复核确认。

**M22. App 唤起中间页 `mark()` 在任意 `visibilitychange` 都置位**
- **位置**：`sl-jump/.../target/IntermediatePage.java:28-35`
- **问题**：脚本 `function mark(){left=true;}` 不判断 `document.hidden`，切到其它标签页再切回（仍在该页）也触发，2.5s 后 `if(!left)` 不成立，H5 兜底 `replace(landing)` 不执行。
- **影响**：App 实际未唤起、用户只是切换标签页的场景，被卡在中间页无法自动进入带 `xy_click_id` 的落地页，转化流失。
- **建议**：`mark()` 改为 `if (document.hidden || document.visibilityState === 'hidden') left = true;`。

### 3.5 容错 / 可观测性（静默降级）

**M12. `build_error` 指标是死代码，事件发布失败无日志**
- **位置**：`sl-jump/.../JumpChain.java:153-159`；`sl-jump/.../event/ClickEventProducer.java:51-83`
- **问题**：`publish()` 的 catch 只增 `build_error` 计数、无日志；但 `ClickEventProducer.publish/sendLine` 内部已吞掉序列化与发送异常（转 WAL），从不向外抛，该 catch 永不触发。
- **影响**：指标恒为 0，让"从没发生过"与"根本没埋点"同形（DESIGN §8.5 把该指标列为验收口径）；真正失败无任何日志，运维无感知。
- **建议**：删除死分支并移除该指标口径，或让 Producer 在无法落 WAL 时向上抛出使分支可触发；补 `log.error`，并在验收脚本中实际读到一次非零值。

**M14. WAL `take()` 先读后删，重放中崩溃丢整段事件**
- **位置**：`sl-jump/.../event/WalQueue.java:60-69`；`sl-jump/.../event/ClickEventProducer.java:85-93,96-101`
- **问题**：`take()` 在异步 send 回调成功前就删文件；进程在删除后、回调成功前崩溃即丢整段未确认事件（类注释已自认）。序列化失败写 `{"_serialize_error":"..."}` 占位行，重放时 `replayKey()` 解析失败返回 `null` 作 Kafka 分区键，破坏按 short_code 分区约定且无日志。
- **影响**：小概率窗口下事件永久丢失；所有不可解析事件落入默认分区，顺序与局部性失控且失败不可见。
- **建议**：改为按行 ack 成功后删除（或分段文件 + 成功 rename）；序列化失败写完整原始载荷而非占位；`replayKey` 失败用哨兵键或跳过并 log.error，禁止 null 流入分区键。

**M15. 失败被伪装成业务结果（404 / 成功信封）**
- **位置**：`sl-jump/.../route/RouteRepository.java:125-129`；`sl-admin/.../link/LinkService.java:136-142`
- **问题**：DB 回源异常被 catch 后返回 `Optional.empty()`，最终对用户返回 404"短链不存在"；创建流程中 `insertRouteAndIndex`/`routeCache.publish`/`consumeFromPool` 抛异常后仅 log.error，仍组装数据以成功信封（`status=0`）返回。
- **影响**：数据库故障被说成"事实不存在"（虽有 dbError 指标与 warn 日志，对外语义错误）；调用方收到"创建成功"但 `link_route` 可能未落库，新链立即访问 404，只能等 outbox 补偿。
- **建议**：区分"命中/未命中/不可用"三态，不可用时返回 503 + `Retry-After`；创建响应增加 `compensation_pending` 标志，让失败在响应上诚实可见。

**M17. 日志普遍不传异常堆栈，排障信息丢失**
- **位置**：`sl-jump/.../risk/RiskRuleSource.java:81`、`sl-jump/.../ua/UaFeatureSource.java:81,89`、`sl-jump/.../route/RouteRepository.java:111,128`、`sl-jump/.../AccessCounter.java:79,97`、`sl-consumer/.../push/AttributionPushService.java:129,189,236`、`sl-admin/.../outbox/OutboxSyncService.java:221,224` 等十余处
- **问题**：用 `e.getMessage()`/`e.toString()` 拼字符串，未把 `e` 作为最后参数传给 SLF4J。
- **影响**：堆栈全部丢失，降级根因无法追溯。是全项目最普遍的日志规范问题。
- **建议**：统一为 `log.warn("[xx] 上下文 code={}: {}", code, e.getMessage(), e)` 形式。

**M18. 核心算法 DTO 全面缺失 Bean Validation**
- **位置**：`sl-admin/.../link/CreateLinkRequest.java:11-21`、`UpdateLinkRequest.java:8-13`、`UpdateRulesRequest.java:11`、`LinkController.java:35,50,59`
- **问题**：`src/main` 中无任何 `@Valid`/`@NotNull` 等注解，三个 Request record 零注解、Controller 的 `@RequestBody` 零 `@Valid`，校验完全依赖 Service 手写 if。
- **影响**：同一约束在 DTO 与 Service 两处无统一表达，新增端点易漏校验，边界责任分散。
- **建议**：入口 DTO 加 `@NotBlank`/`@Positive` 与 `@Valid`，基础约束前移到框架层，Service 保留跨字段业务校验。

**M23. `StatsService` 丢弃异常 cause + 错误体透传前端**
- **位置**：`sl-consumer/.../stats/StatsService.java:324`；`sl-consumer/.../stats/StatsExceptionHandler.java:33`
- **问题**：`throw new StatsBackendException("...: " + e.getMessage())` 丢弃 cause，且该异常类只接受 message；同时 `onBackendDown` 把 message 直接返回浏览器，而该 message 源自 `ClickHouseWriter.post` 的 `body=resp.body()`。
- **影响**：排障只剩一行文字；ClickHouse 返回的库表名、版本、查询片段被透传到前端，可能信息泄露。
- **建议**：给异常类加 `(String, Throwable)` 构造并传 cause；503 响应统一固定文案，细节只写服务端日志并关联 request_id。

**M24. 契约位掩码在 SQL 中硬编码字面量 `1`**
- **位置**：`sl-consumer/.../stats/StatsService.java:46,47,194`、`sl-consumer/.../push/AttributionPushService.java:245`、`sl-common/.../attribution/AttributionStat.java:16`
- **问题**：`bitAnd(risk_flags, 1)` 的 `1` 即 `RATE_OVER` 位（`RiskRuleType.RATE_OVER.bit() == 1`），项目已定义位契约常量，但 5 处 SQL 写死字面量，无一处引用。
- **影响**：位定义若调整（新增/重排），SQL 侧不同步且编译器/测试发现不了，造成"被频控拦下"统计静默错位。
- **建议**：抽公共常量 `RATE_OVER_BIT` 于 sl-common，建 SQL 时拼入该值。

**M19. 核心容错组件无单元测试**
- **位置**：`sl-jump/src/test/`（缺失）；对应 `sl-jump/.../AccessCounter.java`、`event/ClickEventProducer.java`、`event/WalQueue.java`
- **问题**：配额扣减、事件投递、WAL 队列三个核心容错组件均无 `*Test.java`，而这里正是静默降级最集中的地方。
- **影响**："Redis 不可用放行、Kafka 失败落 WAL、重放 null key"等失败分支语义无自动化防线，最易回归。
- **建议**：用 Mockito + `SimpleMeterRegistry` 补单测，断言降级分支的返回值与可观测计数。

**M25. 核心容错逻辑大量 `catch (Exception)` 通吃**
- **位置**：`sl-jump/.../event/ClickEventProducer.java:55,78,99`、`sl-jump/.../route/RouteRepository.java:110,125,135` 等多处
- **问题**：无法区分"预期 IO 故障"与"编码缺陷/配置错误"（NPE、类型转换），与同项目别处用 `catch (RuntimeException)` 的风格不一致。
- **影响**：把编程错误也当"可降级故障"吞掉，缺陷被掩盖，长期演化为全部静默。
- **建议**：按可恢复性细化到 `IOException`/`RedisConnectionFailureException` 等具体类型，可疑 NPE 保留 fail-fast。

---

## 4. Minor（局部问题 / 代码质量，不影响主链路正确性）

| 位置 | 类型 | 问题与影响 | 建议 |
|---|---|---|---|
| `sl-jump/.../risk/RiskScorer.java:17-18,51-53` | 注释错误 | 类 Javadoc 称 bit0 "由 JumpChain 直接置位"，实际在本类第 52 行置位，JumpChain 无 flags 置位。误导维护者找错位置。 | 改写为"bit0 由本类按 rateLimited 无条件置位，与规则 enabled/分值无关" |
| `sl-common/.../id/SnowflakeIdGenerator.java:12` | 注释错误 | `EPOCH_MILLIS` 注释 `2024-01-01T00:00:00Z`，实际该值是 `2023-12-31T16:00:00Z`（= 北京 2024-01-01 00:00+08:00），差 8 小时。 | 改为正确 UTC 标注 |
| `sl-jump/.../JumpChain.java:31` | 注释错误 | 类注释顺序写为"频控 → access_limit → UA 分类"，实际代码是 UA 分类(101-102) 在频控(103)之前。总纲顺序写反误导读者。 | 按实际顺序改写 |
| `sl-jump/.../dict/RefreshedSnapshot.java:83` | 注释错误 | Javadoc `{@link #current()}` 引用不存在的方法（只有字段 `current`），生成断链警告。 | 改 `{@code current}` 或 `{@link #value()}` |
| `sl-consumer/.../stats/StatsService.java:26` | 注释错误 | "放宽到 1–32 是为了让空串也被拒"因果不成立，拒空串是 `{1,}` 的作用。 | 改为准确动机说明 |
| `sl-mock/.../MockSignature.java:7`、`MockAttributionController.java:32` | 注释错误 | "不查 nonce"，但代码校验 nonce 非空且纳入签名串；想表达的只是"不做 nonce 去重缓存"。 | 改为"不做 nonce 重放去重，nonce 仍参与签名" |
| `sl-jump/.../JumpChain.java:122`、`sl-mock/.../MockSignature.java:39` | 悬置措辞 | "本期只标记不处置""当前实现中"无版本/期限，是无期限隐性 TODO。 | 写明版本/工单，或改为正式设计陈述 |
| `sl-jump/.../JumpChain.java:107` vs `AttributionParamMerger.java:50` | 字段口径 | `traceId` 正常路径为十六进制、限流路径为十进制，同一字段两种格式，下游无法统一检索。 | 统一编码（建议全十六进制或加固定前缀） |
| `sl-jump/.../JumpChain.java:92` | 时钟口径 | 过期判断用 `LocalDateTime.now()`（墙上时钟），时间窗判定用注入的 `Clock`，口径不一且过期分支不可测。 | 统一从注入 Clock 派生 |
| `sl-jump/.../AccessCounter.java:90-107` | 逻辑边界 | 重建缓冲 `min(rebuildBuffer, remaining/4)` 在快照已含全部点击时仍扣减，小配额最多少 25% 可用额。 | 仅在对账明显滞后时施加缓冲 |
| `sl-jump/.../AccessCounter.java:90-107`；`sl-admin/.../AccessQuotaReconciler.java:89` | 逻辑边界 | `access_limit` 调小后按新上限算 used（旧 remain 可能 > 新 limit → used 记 0），TTL 到期后按新上限满额播种，已消耗配额被"复活"。 | 配额变更时重写计数或置 `access_used_at=NULL` 强制满额重建 |
| `sl-jump/.../risk/RiskRuleSource.java:33-35`；`RiskScorer.java:37-50` | 死逻辑 | 评分规则按 priority 排序，但评分是求和+位或，与顺序无关，priority 无实际作用，易被误解为命中优先级。 | 移除排序语义并文档说明"累加无序"，或改首条命中即停 |
| `sl-mock/.../MockAttributionService.java:51,65` | NPE 边界 | `batch.from().isBefore(batch.to())` 等未判空，缺字段的合法签名请求触发 NPE→500 而非 400。 | 入口统一判空 `from/to/minute/checksum/batchId`，走 reject(400) |
| `sl-admin/.../link/LinkService.java:252` | NPE 边界 | `pool.lease(1).get(0)` 未检查空列表，短码池耗尽时抛 `IndexOutOfBoundsException`→500。 | 显式判空并抛领域 `BizException`，与其他重试耗尽处理一致 |
| `sl-admin/.../link/DomainPolicy.java:33-34,99-102` | 并发 | `cached` 与 `cachedAt` 两个 volatile 分两步写，非原子组合，并发读可能多用旧域名一个 TTL。 | 合并为不可变 `record Cache` 单引用 + CAS |
| `sl-jump/.../dict/RefreshedSnapshot.java:55-57,73-81` | 并发 | `invalidate()` 直接写 `nextLoadAt=0`，与持锁 `refresh()` 无同步；广播落在刷新中会多触发一次刷新（正确性无损）。 | 用同一把锁保护 `nextLoadAt` 写 |
| `sl-jump/.../jump/risk/RateLimiter.java:93-96` | 静默降级 | Redis 异常后走进程内窗口，catch 内无日志（仅有 mode=local 指标）。 | 加节流 warn（如每 60s 一次） |
| `sl-consumer/.../push/AttributionPushService.java:62,73,88,168` | 命名误导 | 单个租户 ID 字段名为 `tenantAllowList`，名不副实（不是列表），另有 `tenantId`/`推送身份` 三种叫法。 | 统一为 `pushTenantId` |
| `sl-admin/.../link/LinkController.java:32-37` 等 | REST 约定 | 全项目 POST 一律 200，未用 201+Location；返回类型混用 `ResponseEntity` 与裸 Map。 | create 返回 201+Location，统一返回类型 |
| `sl-admin/.../api/PingController.java:19-26` | 约定一致性 | 手写 camelCase 信封，未用 `ApiResponse`，与其余 `/api/v1/**` 的 snake_case 信封不一致。 | 改用 `ApiResponse.ok(...)` |
| `sl-consumer/.../StatsExceptionHandler.java:30-34` | 错误码 | 503 用 `ErrorCode.INTERNAL_ERROR`（SL-5000），前端无法从信封区分真 500 与依赖不可用。 | 新增 `BACKEND_UNAVAILABLE`（如 SL-5030） |

---

## 5. Info（提示 / 观察）

| 位置 | 类型 | 说明 |
|---|---|---|
| `sl-jump/.../risk/ClientIdentity.java:23-26` | 安全前提 | `ip()` 完全信任 `X-Real-IP`，仅当能直连 jump 端口（8020）绕过 nginx 覆盖写入时可伪造频控维度。设计本身依赖 nginx 覆盖，属纵深防御建议：网络层限制 jump 只接受可信代理连接。 |
| `sl-consumer/.../stats/StatsService.java:106`、`sl-common/.../route/UaClassifier.java:67` | 注释冗余 | 零星复述型注释（"换下一个形态""一次 UA 的两条判定结果"），信息量低。项目整体几乎无注释掉的代码、无 TODO/FIXME 悬置，这是优点。 |
| `docs/DESIGN.md:470` vs `sl-jump/.../JumpChain.java:80` | 文档漂移 | DESIGN 称回退在 `TargetResolver` 两实现间切换，实际是 `JumpChain.chooseTarget()` + `Direct302Resolver`/`DynamicRouteResolver`，无 `TargetResolver` 接口。不违反设计意图，仅增加理解成本。 |
| 全项目 | 正面结论 | 日志未发现打印签名 key/CK 口令/手机号明文；jqwik 属性测试真验证不变量（原 query 逐字节保留、注入不改参数对数等）；核心算法测试用断言而非打印；线程安全处理总体规范（synchronized/volatile/ReentrantLock 使用正确）。 |

---

## 6. 注释维度专项结论

六个维度中"注释冗余"维度的独立判断：

- **整体偏高质量，既不偏冗余也不偏缺失。** 绝大多数注释是解释"为什么"的决策型注释（频控为何不做滑动窗口、UA 为何转小写一次、为何读明细不读聚合表、TTL 抖动、幂等键释放协议等），信息密度高且与代码吻合；核心算法均配有必要背景。
- **风险集中在"错误注释"一端，而非冗余。** 最严重的是 `RiskScorer` 对 bit0 归属的描述与实现完全相反（M 级，见 Minor 表首行），以及雪花 epoch 时区标注错误；这两条比任何冗余注释都危险。
- **冗余仅零星几处**（Minor 表末两行），不构成维护负担。
- **无注释掉的代码块、无 TODO/FIXME/HACK、`src/main` 无 [DEV ONLY] 标记**；两处"已知残余缺口"说明（归因回传窗口、WAL 取舍）是诚实标注，属良好实践，不计为问题。

---

## 7. 去重与核实说明

- **合并的重复报告**：雪花节点号碰撞（4 个 agent）→ M11；`xy_click_id` 分裂（2 个）→ M1；HMAC key=secret（2 个）→ M6；时间戳溢出（2 个）→ M21；WAL 丢数据（2 个）→ M14；CH 无死信（2 个）→ C2；`build_error` 死代码（2 个）→ M12；`RiskScorer` bit0 注释（2 个）→ Minor 首行；字符串工具重复（可读性 agent 内多处）→ 归入代码质量观察。
- **主审复核**：对 C1、C2、M1、M2、M12、M13 及三处错误注释直接阅读源码确认；对与"设计已知取舍"重合的项（C2、M14）在影响说明中注明取舍背景，未因注释已承认就忽略其风险。
- **定级原则**：以"是否导致核心链路不可用/数据永久丢失"为 Critical；"核心功能错误、静默数据错误、安全缺口、系统性规范缺失"为 Major；局部边界与代码质量为 Minor。
- 本报告为审查产物，未对代码做任何修改。如需按清单修复，请在逐项确认后另行授权。
