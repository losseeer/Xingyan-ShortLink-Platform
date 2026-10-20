# 架构评审（外部 agent）与逐条核验：M5 的来路

- 评审方：另一个 agent 的四路调研 + 其自评九条关键 claim（原文由当事人提供，2026-10-20）
- 核验方：本会话作者。**规则是"不转述"**——每一条要么我在代码里自己看到行号，要么标注"未核验"，要么明确写出我不同意的那一半
- 处置：本文件的结论清单变成 DEVELOPMENT_PLAN 二-E 的 M5 任务表（第一波 M5-00…M5-06 已开工，第二波只列不做）

## 为什么这份评审值得做

它挑出来的四条（F1/F2/F3/F4）不是"代码不够漂亮"，而是**同一个形状**：失败路径的终点是一行日志加一个计数器，
系统里没有"下一站"。这类缺陷的共同特征是**测试全绿**——它们只在故障或崩溃的那一刻显形，
而我们的验收套件全部跑在"没崩溃的机器"上。M4 刚建立的纪律（能红才算测到）正是查这类问题需要的工具，
所以本文件的每一条都带一个"为什么现有断言抓不到它"。

## 逐条核验

| # | claim | 我看到的证据 | 判定 |
|---|---|---|---|
| F1 | 归因回传漏 40% 的分钟：`fixedDelay` 5min 而窗口 `[to-3min, to)`，无重叠无水位 | `sl-consumer/src/main/resources/application.yml:51,54` + `AttributionPushService.pushOnce()` 取 `to = now 截断到分钟`、`from = to - lookback` | **成立**。现有 `accept-m3-03.sh` 全程走手动触发接口，验的是"一轮推得对"，从没验"两轮之间无缝"——**接缝处的 bug 只有按时钟跑才算测到** |
| F2 | ClickHouse 长时间故障 ⇒ 批次被丢并**提交 offset**，而注释写"不提交 offset，Kafka 重投" | `ClickEventBatchListener.onBatch` 三次重试后 `throw last`；sl-consumer 无 `CommonErrorHandler`、无 DLQ、无 `KafkaTemplate` 投递路径 | **成立，但时点被低估**：容器级 `DefaultErrorHandler` 默认还会再投 10 轮，量级是**数十秒到一分多钟**而非"数秒"。这也正是 M3-09 的 C 段（停 CH **19s**）通过的原因——**演练时长恰好落在容错窗内，给了假的安全感**。注释与 DESIGN 6.3/8.4 那句"堆积不丢"要按这个边界重写 |
| F3 | outbox `status=2` 是死路：relay 与定点补偿都只扫 `status = 0` | `OutboxSyncService` 扫描 SQL `:116/:118`、`markFailure :206`（10 次后置 2），全文再无 `status = 2` 的读方 | **成立**。有 gauge（`xsl_outbox_backlog{status="2"}`）但**没有动作** |
| F4 | `code_tenant_index` 孤儿无法被 outbox 修复（评审自己标了"建议先复现"） | `LinkService.insertRouteAndIndex` 是两条独立自动提交 INSERT；`OutboxSyncService.deliver` 里 `ensureTenantIndex` **只在 `stored == null` 分支**，而 `link_route` 已存在时 version 守卫影响 0 行 → SUPERSEDED → 标已投递 | **成立（静态可判，不必先复现）**：交错序列在代码里就在两处，逻辑链闭合。症状"跳转 302、主人看自己是 404"正是 6.4 越权反查走 index 表那条 |
| F5 | `/api/v1/stats/tenants/{id}/...` 无鉴权且从 :80 vhost 可达 ⇒ 可枚举任意租户 | `20-routes.conf:38-41`（stats 前缀直连 consumer，不经网关 HMAC） | **成立，但是已记账的接受项**：DESIGN 7.2/9.1 明确写了"浏览器不持密钥 ⇒ 聚合数字对入口开放"并把它放进风险表。**新信息是暴露面**（见 F6）让这条的爆炸半径被低估了 |
| F6 | 几乎所有端口发布在 0.0.0.0 | compose 实测：`"3307:3306"`、`"6380:6379"`、`"9094:9094"`、`"8123:8123"`、`"8030:8030"`、`"8040:8040"`、`"8050:8050"`、`"8110:8010"`、`"8020/8022"`，**无一绑 127.0.0.1** | **成立**。而 `DESIGN:673` 写着"单机以『仅监听 localhost + compose 内部网络』等价收敛"——**这是文档与现实不符，且是我们自己纪律里最该红的那类**（仓库还是 public） |
| F7 | 任何租户 key 可改写全局反作弊规则 | `RiskRuleController` / `UaFeatureController` 刻意不带租户校验，而网关对 `/api/**` 只验"是不是合法租户 key" | **成立**（我们把它记成了"这是运维动作"的口径，但**没做任何区分租户 key 与 ops key** 的事，等于把结论当前提用） |
| F8 | HMAC 的 key 即 secret，随每个请求明文传；种子密钥入库；`api_key_status` 无代码使用 ⇒ 无轮换 | `HmacAuthFilter` 用 apiKey 当 secret；`02-seed-tenant.sql` 三条明文 key | **成立**。设计口径 9.4 写着"本期 key 即 secret，分离与轮换欠着"——欠的是事实，但**公网仓库里放着能用的密钥**这件事让它从"欠功能"升级成"有暴露" |
| F9 | Redis 无认证 | compose 无 `requirepass`，各 yml 无 redis 密码；而它持有 `sl:tenant:api`（key→租户映射） | **成立**。与 F6 合起来：同网段读到即等于拿到全部管理面身份 |
| F10 | `XSL_IP_SALT:local-dev-salt` 提交在 yml 且 compose 未覆盖 ⇒ `ip_hash` 匿名化对任何有仓库的人可逆 | `sl-jump/application.yml:53` | **成立**（个人项目里 UV 不是秘密，但"匿名化"这个词因此名不副实，措辞要改） |
| F11 | 分片数据源无 connect/socket 超时 + `RouteRepository` 的 `queryForList` 未包异常 | `sharding.yaml:10,17`（URL 只有 useSSL/超时缺）+ `RouteRepository.java:112` | **成立**。讽刺之处在于字典池在 M3-10 已为同一问题加固过，热路径没享受到 |
| F12 | 字典快照在 `synchronized` 里做 MySQL 往返，每 30s 一个请求线程持监视器 | `RiskRuleSource.reload()` / `UaFeatureSource.reload()`（**都是本会话今天写的**） | **成立**。今天写 §4 时我只断言了"空闲实例不预读"，没看到"预读的那个人持锁" |
| F13 | L1 用 `getIfPresent + put`，无防击穿、无 TTL 抖动 | `RouteRepository.find` | **成立**（严重度低于报告口径：多数情况由 Redis 吸收，只有 L2 同时失效才是真 herd；但 TTL 抖动确实该加） |
| F14 | WAL 名不符实（失败后补写、无 fsync、take() 先删后发、无上限、`readAllLines` 无界读堆） | `ClickEventProducer` 与 `WalQueue` 现状 | **成立**。DESIGN 8.3/6.3 那句"堆积不丢"要写成有边界的话：**进程存活期不丢，崩溃时 32MB 缓冲内的丢**；正名或真做预写放在第二波 |
| F20 | 五个 `@Scheduled` 无 leader 选举 | grep 无 ShedLock/lockKey | **成立但当前不触发**（admin/consumer 各单实例）。要写成"扩到 2 实例前必须先加锁"的约束，不是现在动手 |
| F21 | 双分片轴使每次创建本质是跨分片写；`AccessQuotaReconciler` 那条 `SELECT ... WHERE access_limit IS NOT NULL` 不带分片键 ⇒ 每 60s 全广播 | `sharding.yaml` + `AccessQuotaReconciler.java:64-66` | **成立**（架构约束，报告自己也不建议现在解决——同意：写进 DESIGN 当已知约束 + 给那条广播加规模预警） |
| F22 | 幂等 `get → doFilter → set`，无 SETNX 占位；Redis 挂时意外 fail-closed | `IdempotencyFilter.java:51-60` | **成立**。"防重复创建"在它要防的并发下恰好无效，这条我们从没测过 |
| F23 | code 池：refill 锁无 owner token、他人持锁时直接抛 500、单次 create 可同步灌 5000 条、`seen` 集合无界 | `ShortCodePoolService` | **成立**（我在 M1 写的；当时验收用 5 次并发压不出来） |
| F24 | `nextRouteVersion` 无锁 read-modify-write ⇒ 并发 PATCH 后缓存与 DB 分歧到 24h TTL | `LinkService.java:307-310` | **成立** |
| F25 | 配额单向棘轮：重建播 `remaining - buffer`，下轮算 `used = limit - remaining` ⇒ 每次 Redis 丢失永久吃掉一个 buffer | `AccessCounter.seedFromSnapshot:118-121` + `AccessQuotaReconciler:89` | **成立**，纯算术 |
| F26 | `click_stat_minute` 的 MV 在去重**之前**触发 ⇒ 每次重试永久重复计数 | `01-click-event.sql` MV 定义 + 明细表是 ReplacingMergeTree | **成立**。看板刻意不读它（M3-05 决定），但它仍在备份与 bench 链路里——**一张"已知永远错"的表留在运维路径上是陷阱** |
| F27 | 配置无单一事实源：8020 五处、3307 硬编码五处而 compose 注 3306、两份 sharding.yaml 已漂到 10 vs 5 | 抽验 `sharding.yaml` 与 compose | **成立**（两套默认值互为备份这件事，正是 M4 那类"同一约定写成两种"的坑） |
| F15 | 四个有状态容器无 restart 策略 ⇒ 宿主重启后应用起来面对死库 | compose 里 `restart:` 只出现在 7 个应用容器 + kafka-init 的 `"no"` | **成立**（报告说投入产出比最高的一行，同意） |
| F16/F17/F18 | 无 CI；observability 挂在 profile 后从不启动、无 dashboard、无告警脚本；无迁移工具 | `make up` 不传 `--profile`；`DESIGN:636` 承诺的 PromQL 脚本在 27 个脚本里不存在 | **成立**。**注意 F17 的第二半更要紧**：DESIGN 8.5 说"每个指标名都要被脚本读到过一次"，而没有任何东西在**采集**——我们的指标目前只服务于"验收脚本当场 curl"，不服务于"事后发现" |
| F19 | 备份需写静默（行数变化即 exit 2）；无调度、无保留策略；无 `make restore` | `backup.sh:74-79` + Makefile 注释"不装 cron" | **成立**。`DESIGN:611` 那句"每日 cron"是文档假话（与 F6 同类） |

## 我对评审的两处修正（不同意其修法或严重度）

1. **F1 的修法**：报告说"只调大 lookback 不解决未 ack 丢失"。这一半不成立——`batch_id` 内容寻址 + 接收端按桶覆盖 + 幂等吸收，
   **回看窗口本身就是恢复机制**：只要 `lookback ≥ 推送间隔`，失败那一轮覆盖的分钟在下一轮仍会被重推并被吸收。
   所以 M5-01 先做零新状态的 `lookback-minutes: 6`；持久化水位留作"要扛住超过 6 分钟的故障"时的下一步。
2. **F2 的时点**：丢失阈值不是"数秒"而是数十秒到一分多钟（容器级 `DefaultOffsetsNotCommitted` 重试再叠 10 轮）。
   严重度不变（注释与文档的承诺仍然是假的），但 M5 的验收要按这个边界设计时长，否则又会像 C 段那样"测在容错窗里"。

## 报告没说、但同样要紧的一条

这些缺陷**没有一个**被 13 套验收脚本抓到，而它们的存在恰恰依赖"跑真链路"这一我们自认为强项的东西。
共同原因是同一个：**验收都在健康机器上跑一次成功路径，不测接缝（跨轮、跨进程崩溃、跨并发）**。
所以 M5 的每条修复都必须带一条"当前必然红"的断言（评审的第八节"验证计划"这点我全盘接受）。
