# 架构评审（外部 agent）与逐条核验：M5 的来路

- 评审方：另一个 agent 的四路调研 + 其自评九条关键 claim（原文由当事人提供，2026-10-20）
- 核验方：本会话作者。**规则是"不转述"**——每一条要么我在代码里自己看到行号，要么标注"未核验"，要么明确写出我不同意的那一半
- 处置：本文件的结论清单变成 DEVELOPMENT_PLAN 二-E 的 M5 任务表（第一波 M5-00…M5-06 已开工，第二波只列不做）

## 为什么这份评审值得做

它挑出来的四条（F1/F2/F3/F4）不是代码风格问题，而是同一个形状：失败路径的终点是一行日志加一个计数器，
系统里没有后续的处理环节。这类缺陷的共同特征是测试全部通过——它们只在故障或崩溃的那一刻显形，
而验收套件全部运行在正常机器上。M4 建立的纪律（断言能测红才算测到）正是查这类问题需要的工具，
所以本文件每一条都附一个"为什么现有断言抓不到它"。

## 逐条核验

| # | claim | 我看到的证据 | 判定 |
|---|---|---|---|
| F1 | 归因回传漏 40% 的分钟：`fixedDelay` 5min 而窗口 `[to-3min, to)`，无重叠无水位 | `sl-consumer/src/main/resources/application.yml:51,54` + `AttributionPushService.pushOnce()` 取 `to = now 截断到分钟`、`from = to - lookback` | **成立**。现有 `accept-m3-03.sh` 全程走手动触发接口，验的是"一轮推得对"，从没验"两轮之间无缝"——接缝处的缺陷只有按时钟跑才能测到 |
| F2 | ClickHouse 长时间故障 ⇒ 批次被丢并**提交 offset**，而注释写"不提交 offset，Kafka 重投" | `ClickEventBatchListener.onBatch` 三次重试后 `throw last`；sl-consumer 无 `CommonErrorHandler`、无 DLQ、无 `KafkaTemplate` 投递路径 | **成立，但时点被低估**：容器级 `DefaultErrorHandler` 默认还会再投 10 轮，量级是数十秒到一分多钟而非"数秒"。这也正是 M3-09 的 C 段（停 CH **19s**）通过的原因——演练时长恰好落在容错窗内，造成了虚假的安全感。注释与 DESIGN 6.3/8.4 那句"堆积不丢"要按这个边界重写 |
| F3 | outbox `status=2` 是死路：relay 与定点补偿都只扫 `status = 0` | `OutboxSyncService` 扫描 SQL `:116/:118`、`markFailure :206`（10 次后置 2），全文再无 `status = 2` 的读方 | **成立**。有 gauge（`xsl_outbox_backlog{status="2"}`）但**没有动作** |
| F4 | `code_tenant_index` 孤儿无法被 outbox 修复（评审自己标了"建议先复现"） | `LinkService.insertRouteAndIndex` 是两条独立自动提交 INSERT；`OutboxSyncService.deliver` 里 `ensureTenantIndex` **只在 `stored == null` 分支**，而 `link_route` 已存在时 version 守卫影响 0 行 → SUPERSEDED → 标已投递 | **成立（静态可判，不必先复现）**：交错序列在代码里就在两处，逻辑链闭合。症状"跳转 302、主人看自己是 404"正是 6.4 越权反查走 index 表那条 |
| F5 | `/api/v1/stats/tenants/{id}/...` 无鉴权且从 :80 vhost 可达 ⇒ 可枚举任意租户 | `20-routes.conf:38-41`（stats 前缀直连 consumer，不经网关 HMAC） | **成立，但是已记账的接受项**：DESIGN 7.2/9.1 明确写了"浏览器不持密钥 ⇒ 聚合数字对入口开放"并把它放进风险表。**新信息是暴露面**（见 F6）让这条的爆炸半径被低估了 |
| F6 | 几乎所有端口发布在 0.0.0.0 | compose 实测：`"3307:3306"`、`"6380:6379"`、`"9094:9094"`、`"8123:8123"`、`"8030:8030"`、`"8040:8040"`、`"8050:8050"`、`"8110:8010"`、`"8020/8022"`，无一绑 127.0.0.1 | **成立**。而 `DESIGN:673` 写着"单机以『仅监听 localhost + compose 内部网络』等价收敛"——这是文档与现实不符，属于最应被标为不一致的一类（仓库还是 public） |
| F7 | 任何租户 key 可改写全局反作弊规则 | `RiskRuleController` / `UaFeatureController` 刻意不带租户校验，而网关对 `/api/**` 只验"是不是合法租户 key" | **成立**（我们把它记成了"这是运维动作"的口径，但没做任何区分租户 key 与 ops key 的事，等于把结论当作前提） |
| F8 | HMAC 的 key 即 secret，随每个请求明文传；种子密钥入库；`api_key_status` 无代码使用 ⇒ 无轮换 | `HmacAuthFilter` 用 apiKey 当 secret；`02-seed-tenant.sql` 三条明文 key | **成立**。设计口径 9.4 写着"本期 key 即 secret，分离与轮换欠着"——功能未实现是事实，但公网仓库里放着可用的密钥这件事让它从"功能未实现"升级为"存在暴露" |
| F9 | Redis 无认证 | compose 无 `requirepass`，各 yml 无 redis 密码；而它持有 `sl:tenant:api`（key→租户映射） | **成立**。与 F6 合起来：同网段读到即等于拿到全部管理面身份 |
| F10 | `XSL_IP_SALT:local-dev-salt` 提交在 yml 且 compose 未覆盖 ⇒ `ip_hash` 匿名化对任何有仓库的人可逆 | `sl-jump/application.yml:53` | **成立**（个人项目里 UV 不是秘密，但"匿名化"这个词因此名不副实，措辞要改） |
| F11 | 分片数据源无 connect/socket 超时 + `RouteRepository` 的 `queryForList` 未包异常 | `sharding.yaml:10,17`（URL 只有 useSSL/超时缺）+ `RouteRepository.java:112` | **成立**。字典池在 M3-10 已为同一问题加过超时，热路径没享受到 |
| F12 | 字典快照在 `synchronized` 里做 MySQL 往返，每 30s 一个请求线程持监视器 | `RiskRuleSource.reload()` / `UaFeatureSource.reload()`（都是本会话今天写的） | **成立**。今天写 §4 时我只断言了"空闲实例不预读"，没看到"预读的那个线程持锁" |
| F13 | L1 用 `getIfPresent + put`，无防击穿、无 TTL 抖动 | `RouteRepository.find` | **成立**（严重度低于报告口径：多数情况由 Redis 吸收，只有 L2 同时失效才构成真正的缓存击穿；但 TTL 抖动确实应加） |
| F14 | WAL 名不符实（失败后补写、无 fsync、take() 先删后发、无上限、`readAllLines` 无界读堆） | `ClickEventProducer` 与 `WalQueue` 现状 | **成立**。DESIGN 8.3/6.3 那句"堆积不丢"要写成有边界的话：**进程存活期不丢，崩溃时 32MB 缓冲内的丢**；正名或真做预写放在第二波 |
| F20 | 五个 `@Scheduled` 无 leader 选举 | grep 无 ShedLock/lockKey | **成立但当前不触发**（admin/consumer 各单实例）。要写成"扩到 2 实例前必须先加锁"的约束，不是现在动手 |
| F21 | 双分片轴使每次创建本质是跨分片写；`AccessQuotaReconciler` 那条 `SELECT ... WHERE access_limit IS NOT NULL` 不带分片键 ⇒ 每 60s 全广播 | `sharding.yaml` + `AccessQuotaReconciler.java:64-66` | **成立**（架构约束，报告自己也不建议现在解决——同意：写进 DESIGN 当已知约束 + 给那条广播加规模预警） |
| F22 | 幂等 `get → doFilter → set`，无 SETNX 占位；Redis 挂时意外 fail-closed | `IdempotencyFilter.java:51-60` | **成立**。"防重复创建"在它要防的并发下恰好无效，这条我们从没测过 |
| F23 | code 池：refill 锁无 owner token、他人持锁时直接抛 500、单次 create 可同步灌 5000 条、`seen` 集合无界 | `ShortCodePoolService` | **成立**（我在 M1 写的；当时验收用 5 次并发无法复现） |
| F24 | `nextRouteVersion` 无锁 read-modify-write ⇒ 并发 PATCH 后缓存与 DB 分歧到 24h TTL | `LinkService.java:307-310` | **成立** |
| F25 | 配额单向棘轮：重建播 `remaining - buffer`，下轮算 `used = limit - remaining` ⇒ 每次 Redis 丢失永久消耗一个 buffer | `AccessCounter.seedFromSnapshot:118-121` + `AccessQuotaReconciler:89` | **成立**，纯算术 |
| F26 | `click_stat_minute` 的 MV 在去重**之前**触发 ⇒ 每次重试永久重复计数 | `01-click-event.sql` MV 定义 + 明细表是 ReplacingMergeTree | **成立**。看板刻意不读它（M3-05 决定），但它仍在备份与 bench 链路里——**一张"已知永远错"的表留在运维路径上是陷阱** |
| F27 | 配置无单一事实源：8020 五处、3307 硬编码五处而 compose 注 3306、两份 sharding.yaml 已漂到 10 vs 5 | 抽验 `sharding.yaml` 与 compose | **成立**（两套默认值互为备份，正是 M4 那类"同一约定写成两种"的问题） |
| F15 | 四个有状态容器无 restart 策略 ⇒ 宿主重启后应用启动时数据库仍不可用 | compose 里 `restart:` 只出现在 7 个应用容器 + kafka-init 的 `"no"` | **成立**（报告说投入产出比最高的一行，同意） |
| F16/F17/F18 | 无 CI；observability 挂在 profile 后从不启动、无 dashboard、无告警脚本；无迁移工具 | `make up` 不传 `--profile`；`DESIGN:636` 承诺的 PromQL 脚本在 27 个脚本里不存在 | **成立**。注意 F17 的第二半更重要：DESIGN 8.5 说"每个指标名都要被脚本读到过一次"，而没有任何东西在**采集**——指标目前只服务于"验收脚本当场 curl"，不服务于"事后发现" |
| F19 | 备份需写静默（行数变化即 exit 2）；无调度、无保留策略；无 `make restore` | `backup.sh:74-79` + Makefile 注释"不装 cron" | **成立**。`DESIGN:611` 那句"每日 cron"是与事实不符的描述（与 F6 同类） |

## 我对评审的两处修正（不同意其修法或严重度）

1. **F1 的修法**：报告说"只调大 lookback 不解决未 ack 丢失"。这一半不成立——`batch_id` 内容寻址 + 接收端按桶覆盖 + 幂等吸收，
   **回看窗口本身就是恢复机制**：只要 `lookback ≥ 推送间隔`，失败那一轮覆盖的分钟在下一轮仍会被重推并被吸收。
   所以 M5-01 先做零新状态的 `lookback-minutes: 6`；持久化水位留作"要扛住超过 6 分钟的故障"时的下一步。
2. **F2 的时点**：丢失阈值不是"数秒"而是数十秒到一分多钟（容器级 `DefaultOffsetsNotCommitted` 重试再叠 10 轮）。
   严重度不变（注释与文档的承诺仍然与事实不符），但 M5 的验收要按这个边界设计时长，否则又会像 C 段那样"测在容错窗里"。

## 报告没说、但同样要紧的一条

这些缺陷没有一个被 13 套验收脚本抓到，而它们的存在恰恰依赖"跑真实链路"这一我们自认为擅长的地方。
共同原因是同一个：**验收都在正常机器上跑一次成功路径，不测接缝（跨轮、跨进程崩溃、跨并发）**。
所以 M5 的每条修复都必须带一条"当前必然测红"的断言（评审第八节"验证计划"这点我完全接受）。

---

## 收口时回填（2026-10-21，M5-01…M5-04 已跑完；M5-05/06 在同一天后半段）

这一节是上面那张判定表的事后记录。原文一字不改地保留，因为"当时是怎么判的"本身就要归档；
但读者必须知道哪几条已被实测覆盖、哪一条的幅度被证伪。

| claim | 事后结论 | 证据 |
|---|---|---|
| F1 归因回传漏分钟 | **已修**。默认 `lookback` 3 → 6，下限（间隔分钟 + 1）写进 `effectiveLookback()`。我原先对评审那处修正成立：回看窗口本身就是恢复机制，不必先上水位 | `scripts/accept-m5-01.sh` 11/11（修复前 6 个有点击的分钟只收到 3 个） |
| F11 热路径无超时 | **已修，但报告低估了结构**：连接池有内外两层（外层 Boot 借 ShardingSphere 的逻辑连接、默认 30s），只压内层仍会挂到 nginx 的 10s。冷码从 504 变 404／1.02s | `scripts/drill-8-3.sh` M 段 12/12、全表 41/41 |
| F15 状态容器无 restart 策略 | **已修**（`unless-stopped`，与 `always` 的差别写进 compose 注释）。同时暴露出**报告和我都错**的一件事：`kill -9 1` 打不进容器内的 PID 1，而 8.3 从 v2.16.0 起把"被 kill -9 之后 19s 自愈"当成实测事实 | `scripts/accept-m5-03.sh` 16/16（真证据是 `RestartCount` 增加） |
| F6/F9 暴露面 + Redis 免密 | **已修**：11 个宿主端口只绑 127.0.0.1（入口 80/443/8081 保留）、Redis 起 `--requirepass`。9.4 那句"仅监听 localhost"由不实表述变成被断言过的事实 | `scripts/accept-m5-04.sh` 13/13（本项目第一条安全类负向断言） |
| F12 字典刷新持锁做 IO | **结构成立、幅度不成立**。`reload()` 确实在 `synchronized` 里查库（已改成可跳过的锁 + `contended` 观测位），但"其余请求整批排在监视器上"没测出来：`doReload()` 在查询之前就把 `nextLoadAt` 置到未来，后到的请求走 `snapshot()` 短路。MySQL 冻住、20 并发修复前也只有 **2/20** 击受影响（p50 47ms，基线 35ms；等待的那两击约 5s） | `scripts/accept-m5-06.sh` 的 A/B 段就是这份对照数据 |
| F3 outbox 死信无人救 | **成立且已修**：`?includeDead=true` / `make outbox-resurrect`，定时任务永不自动捞；`markDelivered` 带上原状态，否则复活成功也收不到 1 | `scripts/accept-m5-05.sh` |
| F7 全局字典可被任意租户 key 改写 | **已修（审查轮内做的，不在第一波任务表里）**：两个写接口移到 `/internal/**`，nginx 没有这个前缀的 location、网关只护 `/api/**`，租户从入口到不了。实现的是"移出租户可达面"，不是评审设想的 ops key 与租户 key 区分 | `sl-admin/.../risk/RiskRuleController.java:20`、`sl-admin/.../ua/UaFeatureController.java:18` |
| F10 IP 盐随 yml 入库 | **修了两次才对**：compose 改成 `${XSL_IP_SALT:?}` 只是把要求写出来，注入通道其实没通——Makefile 的 export 清单里没有这个键，本机 `.env` 也没有这一行，于是 `make up` 在插值阶段直接失败，而在跑的 jump 一直用着 yml 的默认盐。补齐 export 与 `.env` 后实测：`make up` 退出码 0，两个 jump 容器环境里各有 32 位十六进制的盐 | `Makefile:23`、`deploy/compose/docker-compose.yml:204`、`:230` |
| F22 幂等是 get→执行→set | **一半已修**：改成 `setIfAbsent(IN_PROGRESS)` 先占键、抢不到就按"执行中"返 409；但占键与查询这段没有 catch，Redis 本身不可用时仍返回 500，评审提的 fail-open 策略待定 | `sl-admin/.../idem/IdempotencyFilter.java:65`、`:63-71` |
| F23 补池锁无 owner、抢不到就抛 | **一半已修**：抢不到锁改为跳过并返回 0（审查轮）；锁值改成每次获取生成的随机标识，释放走"值相等才删"的 Lua——补池超过锁 TTL 时锁已易主，无条件 delete 会解掉别人的锁。**未修**：单次同步灌满 capacity、`sl:pool:<ns>:seen` 无 TTL 无上限 | `sl-admin/.../pool/ShortCodePoolService.java:73`、`RELEASE_LOCK` |
| F24 版本号是读-改-写 | **已修**：`commitRoute` 先抢同一条码的 Redis 临界区锁（拿不到就在任何写入之前报 409），再在锁内读 `short_link` 与规则、编译快照、带 `version = 读到的那版` 条件写；`link_route.version` 与 `route_json` 里记的那版必须一致，由测试钉住。只加条件写不够，两处补过：一是每次尝试都会提交一次 `short_link` 与 outbox，重试耗尽后报 409 就成了"说没改成、其实改了"；二是取数原本在锁外，两个 PATCH 改不同字段时会各拿自己锁外读到的旧值互相覆盖。409 用独立错误码 `SL-4091`，不再借 `SL-5000` | `sl-admin/.../link/LinkService.java` 的 `commitRoute`；`LinkServiceVersionGuardTest` 两个用例 |

## 这份回填里最该记住的一条，不是任何单个缺陷

两轮下来，最先让测量本身失效的是同一类问题：崩溃注入打不进去（SIGKILL 对 namespaced init 无效）、
台账按"最后一批"的 id 反查所以永远看不见重叠、验收脚本拿 `now()` 定窗而数据点是另一把时钟。
三处的共同点是**断言的基准没被证明存在**——被测系统没死、没跨轮、窗口里没数据的时候，断言照样通过。
所以 M5 的出口标准写成"每条修复先有一条能把它测红的断言"；这一句应该反过来读：
**先证明注入和基准是真的，再谈测红。**
