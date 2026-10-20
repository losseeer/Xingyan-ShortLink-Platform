# ITER-M4 · 反作弊真的能数（行为评分层与事实位）

**时间跨度**：2026-10-20 开工（M4-00 起） **上游文档**：DESIGN 5.3 / 4.2 / 6.4 / 8.5 / 第十章 M4 行；DEVELOPMENT_PLAN 二-D

## 1. 本期目标回顾

把 DESIGN 5.3 第 3 层「行为评分」与第 4 层「事后审计」从纸面变成能数的东西，并还上一句欠了很久的出口标准：
第十章 M2 那行写着「bot 流量在双指标看板正确分类」，而 `is_bot` 恒 0、`bot_pv` 恒 0
（凭证：M3-09 的备份清单实测 `click_stat_minute` 的 48,513,041 个 pv 里 `bot_pv = 0`）。

三条边界在开工前定死，写在 DEVELOPMENT_PLAN 二-D 的落地口径里，这里只复述结论：

1. **分类读事实位，分数退出判定**——`risk_flags` 位图承担「被拦下 / UA 异常 / 无 Referer / 命中 IDC」四种事实，
   `risk_score` 只用于展示与排序。旧口径 `>= 25` 是拿阈值当代号，评分层一上线就失效（详见 DESIGN 附录 A v2.17.0 一行）。
2. **本期只标记、不处置**——不做验证码/安全落地页，改为单独断言「评分不改跳转结果」。
3. **默认只开两条规则**——`rate_over`、`ua_headless` 开；`referer_absent`、`idc_cidr` 默认关，依据是误伤率而不是「像不像风控」。

**出口标准**：同一批已知形态的流量投进链路后，看板三档（有效／被频控拦下／疑似刷量）的分类与验收脚本
**独立实现**的规则算式逐类相等、0 容差；且 M2 那句第一次有非零真数可点达。

**结论（2026-10-20 收口）：出口标准达成，M4-00…M4-11 十二格全部关闭。**
`scripts/accept-m4-08.sh` 八段 A–H **34/34**，其中 A 段是那条逐击 0 容差（`EVENTS 36 BAD 0`，判定由脚本独立实现）；
非零真数那一半由 M4-07 量到（`bot_pv=6`，明细／聚合表／stats 接口／平台台账四处同一个数）。
契约回归 `make verify` 绿 + 五套旧验收 16/16、19/19、37/37、78/78、55/55 + `make demo` 跑通。
第 4 层的形态在 M4-10 定为「手工触发的定向修正」，自动修正链路（旁路表 / 带版本列重建）写成带解除条件的 P2。
本期没有达成的那一半也照实记着：第 1 层 Sentinel 网关限流仍未做（这是刻意的单机收敛），
jump **启动那一刻**对 Redis 仍是硬依赖（见 §4 与 §6 的解除条件）。

## 2. 任务完成对照

| # | 来源 | 状态 | 说明 |
|---|---|---|---|
| M4-00 两个决策数字实测 | 计划内（第一格） | ✅ 完成（2026-10-20） | 见 §3 第一、二行与存档 `bench/reports/2026-10-20-1105-m4-00-probe.md`。两个预设都被数字推翻：全表 `ALTER UPDATE` 不是「重操作」而是 **953–1879 ms**；不带版本列的 Replacing 去重不是「版本大的赢」而是**后写的赢**（先写新内容再写旧内容，`FINAL` 读到旧的那条）。第三条顺带量到：`uniqExact(event_id)` 在 48M 行上撞 1.80 GiB 内存上限，所以「去重计数」不能当备份读回的不变量 |
| M4-01 契约先行 | 计划内 | ✅ 完成（2026-10-20） | DESIGN 4.2 两列新语义、5.3 第 2/3/4 层重写、6.4 三条公式重定 + 四者关系、8.5 五个新指标、第十章 M4 行、版本号 v2.17.0、本文件建档。**代码一行未动** |
| M4-02 risk_flags 列与消息体 | 计划内 | ✅ 完成（2026-10-20） | DDL 走 `make ch-schema` 幂等加列（新卷建表即带、老卷 `ADD COLUMN IF NOT EXISTS`，现在 20 列）；`ClickEvent` 两字段 + `ClickHouseWriter.toRow` 两列 + `UaClassifier.fingerprint()`（构造时算一次的 8 位短哈希）+ `JumpChain` 落 `ua-<hash>`；历史行按 M4-00 的数字**回填一次**（`scripts/risk-backfill.sh`，实测待回填 1 行 / 2s / 复跑根本不发 mutation），不留双口径兼容读法。**为什么 mutation 不写进 init SQL**：那里没有条件判断，放进去等于每次 `make ch-schema` 都新起一条 mutation 记录 |
| M4-03 risk_rule 行式真源与编译快照 | 计划内 | ✅ 完成（2026-10-20） | `xsl_base.risk_rule` + seed（四类各一行，默认开 `rate_over`/`ua_headless`）+ `RiskRuleService`（整批校验、非法 400 且库里一行不动、内容真变了才广播）+ `GET/PUT /api/v1/risk/rules`（全局字典，不带 X-Tenant-Id，也不对看板开放）+ jump 侧 `RiskRuleSource`（直读 MySQL、30s TTL、last-known-good、`xsl:risk:evict` 订阅）。**通道选的是新开一条**：复用 `xsl:route:evict` 等于让两类消息靠保留字区分，而「短码不可能长成保留字」是实现约束不是契约——多一个订阅者的代价只是同一个 Redis 上多一个 topic |
| M4-04 jump 侧评分执行 | 计划内 | ✅ 完成（2026-10-20） | `RiskScorer`（纯函数）+ `RiskService`（按 reason 计数）+ `JumpChain` 接线：评分在跳转决策全部完成之后才做，本期不改任何响应。含「全关时行为等价于今天」这条回归基线（`RiskScorerTest` 里以「只给一条规则时另一位不该出现」的形式钉住）|
| M4-05 UA 特征热更新 + `feature_version` | 计划内 | ✅ 完成（2026-10-20） | `xsl_base.ua_feature`（`dim/seq/feature_key/tokens`，**没有 enabled 列**：一条特征关掉之后那个类别就不存在，与删掉它是同一件事，留两副面孔只会让人以为能"临时停用而保住类别"）+ `UaFeatureService`/`GET/PUT /api/v1/ua/features`（整批校验，key 越出词汇表就 400）+ jump 侧 `UaFeatureSource`（yml 那份退成**启动初值与兜底**：读库失败沿用上一份，绝不出现"字典一抖、全都判 unknown"）+ **复用 `xsl:risk:evict`**，载荷仍是常量 `reload`。通道语义由这一格定下来：它是"判定依据变了，去重读字典"，两张表都发在上面、不加判别位——代价是改特征也会让规则快照重读一次（实测确实各加了一次）|
| M4-06 已知形态流量样本生成器 | 计划内 | ✅ 完成（2026-10-20） | `scripts/gen-risk-traffic.sh` 六类形态（wechat/desktop/noreferer/headless/burst/idc），`--count/--seed/--rate-limit/--via/--campaign/--wait` 可控，`--cleanup <campaign>` 收夹具。三点决定：① **默认直连 8020/8022 自带 `X-Real-IP`**，因为经 nginx 时来源 IP 全是入口地址，"burst 用同一个 IP"与"idc 落在机房段"两句就无从表达（这不是绕安全断言：accept-m2-13 的 C 段钉过"经 nginx 时自报 IP 不改变身份"，伪造只在直连这条路上成立）；② **来源 IP 取 RFC 5737 文档段**（203.0.113/198.51.100），它们既不会被当成真实访客、又恰好不在 `idc_cidr` 默认段里，所以"只有 idc 那一类碰到机房位"由地址段保证而不是靠运气；③ **DIST 行不含短码、不含数组渲染**，否则"跑两次一致"这条验收会被客户端渲染方式带跑（同一族坑第三次见）|
| M4-07 看板与回传按新口径出数 | 计划内 | ✅ 完成（2026-10-20） | `StatsService.AGG`、容器维度那条、`AttributionPushService` 的 `valid_pv` 三处一起从 `risk_score >= 25 / < 25` 换成 `bitAnd(risk_flags,1)`；三条旧验收脚本（`accept-m2-13` 的 E 段与 click_id 判别式、`accept-m3-03` 的 F 段算式、`accept-m3-05` 的 A 段直查与那份**独立实现**的 AGG）同步换基；`DualMetric.vue` 的图例与说明文案里"评分层未交付 / bot_pv 恒 0 / 唯一有效的风险信号是那个 25 分"三句现在是假的，一并改写按位读的说法 |
| M4-08 验收脚本 `accept-m4-08.sh` | 计划内 | ✅ 完成（2026-10-20） | **34/34**，八段 A–H。三处值得留下的做法：① 判定由脚本**独立实现**（位语义 + CIDR 匹配各重写一遍，走标准库 `ipaddress`，与 jump 那份手写 `IpRange` 是两条路）；② `bit0` 的依据是脚本自己收到的 429 清单（`gen-risk-traffic.sh --hits-out`）而不是库里的分数，join 键是每击带的 `utm_content=<类>-<序号>`——所以"逐击 0 容差"真的是逐击；③ 每次 `set_rule` 之后立刻读回来核对，不核对就把该段判红（第一轮的四条假红就是这么拦下来的，见 §4）|
| M4-09 契约回归 | 计划内 | ✅ 完成（2026-10-20） | `make verify` 绿 + 五套旧验收 **16/16、19/19、37/37、78/78、55/55** + `make demo` 跑通。旧断言只动过一处（`accept-m2-13` 的 E 段与 click_id 判别式）：它守的意图是"被频控拦下的击仍然进了事件流、且能被单独认出来"，`risk_score=25` 只是当时唯一的实现方式——M4-08 证明"仍被拦但 0 分"是合法状态，所以不改就会变成一条假红。改动处留了注释说明为什么变，没有放宽任何一条判定 |
| M4-10 第 4 层异步修正取舍 | 计划内 | ✅ 完成（2026-10-20） | **三条都没选成「新建」，选定 C**：本期已有的 `scripts/risk-backfill.sh`（手工触发 + guarded + 幂等）就是第 4 层今天的全部形态，A 旁路标记表与 B 带版本列重建各带解除条件留 P2。决定性的一条事实不是代价而是**没有生产者**：核验页在口径 2 里明确不做、模型判定在 P2、宣发平台也不回传结论——A/B 都是在给一个还不存在的来源铺管道。次一等的理由才是数字：A 让 `is_bot` 有两个真源，而「四处同一个数」刚被 M4-07/08 钉成验收；B 要一次 171 s 起的迁移 + 改排序键，换到的「重插修正」要等带版本的修正写入才有意义。选路规则与解除条件写进 DESIGN 5.3 第 4 层那一小节与第十章 P2 |
| M4-11 收口与文档回写 | 计划内 | ✅ 完成（2026-10-20） | DESIGN 第十章：M4 那行判「已达成」、M2 那句欠账标为已还、P2 那行补上「第 4 层自动修正链路 + 解除条件」；5.3 第 4 层那一小节加了 A/B/C 三种代价对比与选路规则；8.3 那张表补第四条事实（Redis 的启动期硬依赖）；6.4/8.5 的公式与指标名单按实现核对；版本号 → v2.19.0，附录 A 补「验收要能红才算测到」一行。**收尾动作（2026-10-20 做完）**：本地 tag `m4` 打在收口提交上，`origin/main` 同步推送；远程实测仍是 0 个 tag、没发 Release（按项目纪律 tag 只留本地）|

## 3. 实测数字与凭证

| 指标 | 目标 | 实测 | 凭证 |
|---|---|---|---|
| 全表 `ALTER TABLE … UPDATE` 的代价（决定历史行是回填还是兼容读法） | 计划要求「由数字决定」 | 在 48,358,427 行 / 1.69 GiB / 5 个活跃 part 的副本上两次全表 mutation：**合计 953 ms 与 1879 ms**，最慢单 part（1.21 GiB / 34,706,141 行）1102 ms；`ALTER` 语句本身 0.17 s 返回（异步）；**读侧即时**——mutation 未完成时 `countIf` 已读到新值。参照量：整表 `INSERT INTO … SELECT *` 复制一份要 **171 s**（这才是「重建表加版本列」那条路的代价下限） | `bench/reports/2026-10-20-1105-m4-00-probe.md`（`system.part_log` 的 `MutatePart` 聚合，复现命令在存档末尾） |
| 不带版本列的 ReplacingMergeTree 重插同键行留哪条（决定第 4 层能不能靠重插修正） | 不能靠文档推，必须实测 | **后写入的那条赢**：同键两行 A=(is_bot=0,ver=1)、B=(is_bot=1,ver=2)，先 A 后 B 读 `FINAL` 得 B；**先 B 后 A 得 A**（较旧内容胜出，列里的 `ver` 完全不参与比较）。同 part / 跨 part / `OPTIMIZE FINAL` 后三种读法各 5 轮均一致。另一条对照：同分钟三条不同 `event_id` **不会被折叠**（排序键含 `event_id`），所以修正只覆盖同一事件 | 同上 |
| `uniqExact(event_id)` 能否当备份读回的不变量 | 我曾考虑它比 `count()` 更抗合并 | **不能**：48M 行上 `Code 241 Memory limit (total) exceeded: would use 1.81 GiB, maximum: 1.80 GiB`（容器 `mem_limit=2g`），两次独立尝试同样失败 ⇒ 校验要么按分区/天切片后再聚合，要么继续用计数区间 | 同上；M3-09 那次同样失败过一次（当时未记录） |
| 新两列的端到端可用性（事件 → Kafka → 批量消费 → CH 列） | 列加了但写不进去，等于 M4-07 换口径后所有点击都成「没被拦、依据不明」 | ✅ `ClickPipelineLiveTest` 加断言并全绿：`sum(risk_flags)=2`（两行各 1）、`uniqExact(feature_version)=1` 且值原样为 `ua-deadbeef`；jump 侧 `Direct302ResolverTest` 12 测全绿并新增一条断言「被频控拦下的那条事件 JSON 里有 `"feature_version":"ua-`」；`UaFeatureTableTest` 4 测全绿，含新加的一条：**同一张表两次构造指纹相同、加一个 token 必须换指纹**（否则 M4-05 的热更新在数据上仍不可见） | `make verify`（全仓 174 测的复跑在 M4-09 契约回归那一格做）本轮只跑了受影响的四个测试类：**25 测 / 0 失败 / 0 错误**——`UaFeatureTableTest` 4、`Direct302ResolverTest` 12、`ClickPipelineLiveTest` 1、`StatsServiceLiveTest` 8 |
| 部署后的端到端判定（三种已知 UA 各一击，走 nginx :80 真链路） | 表上有列不等于链路通 | 微信 UA → `risk_flags=0`、`risk_score=0`；`HeadlessChrome/120` → `flags=2`、`score=20`、`is_bot=0`（阈值 40）；空 UA → `flags=0`（`referer_absent` 默认关，所以缺 Referer 不再单独把一击判成 bot）。三行 `feature_version` 同为 `ua-7671cf17+rs-5a25ba5a` | `xsl.click_event FINAL` 按 `campaign_id='m4-e2e-<ts>'` 读回三行；全量原始输出存档 [`bench/reports/2026-10-20-1232-m4-034-risk-e2e.md`](../../bench/reports/2026-10-20-1232-m4-034-risk-e2e.md)（夹具短码已随取证清掉，存档里留着每一击的原文）。该存档还量到两件只有跑出来才知道的事：**关掉 `ua_headless` 后下一击 0s 就变 `flags=0`（不等 30s TTL）**，以及**把规则改回去之后 jump 侧快照版本精确回到同一个 `5a25ba5a`**——它是内容哈希而非写入时刻，所以"备注改一个字"不会让两台 jump 重编译 |
| UA 特征热更新的部署态判定（M4-05） | "改了没生效"和"生效了但没留痕"都不会报错，只能真跑 | 同一个带 `xsl-e2e-flag` 的 UA：改表前 `device_type=unknown`、`os=android`，`PUT /api/v1/ua/features` 把这段 token 归进 alipay 之后**下一击就是 `device_type=alipay`**（`os` 不动、三击全 302，没有重打镜像也没有重启）；`feature_version` 依次 `ua-7671cf17` → `ua-5dc0ae85` → 复原后**精确回到 `ua-7671cf17`**，三击 `uniqExact(feature_version)=2`；负向一行 `key=instagram` → `SL-4002`/400 且 `GET` 回来仍是 8 行 | [`bench/reports/2026-10-20-1252-m4-05-ua-hot-reload.md`](../../bench/reports/2026-10-20-1252-m4-05-ua-hot-reload.md)（含每一击原文）。附带量到两件写进 §4 的事：**Redis 在容器重建那一刻解析不到会让 jump 整个起不来**（8.3 那句"Redis 挂时跳转不能停"只覆盖运行期），以及 yml 与库两份表编译出**同一个指纹 `7671cf17`**——种子逐条对得上，"读库成功"没有让判定变严或变松 |
| 反作弊层的分类正确性（M4-08 全量跑） | "逐类相等、0 容差"要的是**分母固定 + 判定独立**；而"能红才说明是规则在驱动"要的是两组负向 | A 段 `EVENTS 36 BAD 0`；B 段全关 → 302=32 / 429=4 / 无第三种、位只剩 bit0；C/D 负向 `bit1 6→0→6`、`bit3 0→6→0`、`ua_headless` 分 20→40 使 `is_bot` 0→6；E 段阈值 0 → 36/36 全 bot、复原 40 → 0；F 段注入两行越界字典行使 `*_unusable_total` 在两台各 `0→1` 且判定不变；G 段 8.5 那八族指标全部读到；H 段看板与台账同一个数（`link/headless pv=6 valid=0 blocked=0 bot=6`；台账 `c-m4gen-burst pv=6 valid=2 bot=0`）| [`bench/reports/2026-10-20-1415-m4-08-acceptance.md`](../../bench/reports/2026-10-20-1415-m4-08-acceptance.md)：`RESULT accept-m4-08 pass=34 fail=0`，含第一轮四条假红的根因与修法 |
| 六类已知形态各投一遍，分类按位分开且可复现（M4-06） | 分母不固定，M4-08 的"逐类相等、0 容差"就没有意义 | `--count 8 --seed 5 --rate-limit 3` → 落地 48/48；wechat/desktop/noreferer/idc 各 `flags0=8`（noreferer 与 wechat 同形正是"`referer_absent` 默认关就不会成片误伤"的可数形式）、headless `bit1_ua=8`、burst `bit0_rate=5 + flags0=3 + uniq_ip=1`（脚本侧累计 429=5）；`is_bot` 六类恒 0——**这是对的**：单条 UA 规则只 20 分，阈值 40 要两条同时命中，真造 bot 是 M4-08 的构造动作而不是生成器该藏的隐式前提 | [`bench/reports/2026-10-20-1316-m4-06-gen-risk-traffic.md`](../../bench/reports/2026-10-20-1316-m4-06-gen-risk-traffic.md)：同参数连跑两次的 6 条 DIST 行 `diff` 无差异（这就是本格验收）；`--via nginx` 另跑一轮 12/12 落地并如实打印限制 |
| 出数侧换基之后，新旧公式必须能给出**不同**的数（M4-07） | "接口全绿、数字照有、含义已经空了"是这一格唯一可能的失败方式，而两边共用一条式子时 0 容差断言发现不了 | 把 `rate_over` 分值 25→0、`ua_headless` 20→40（**位不动**）造出两类"分数与位不一致"的行，六类各 5 击：明细直查 burst `blocked` 新 **2** / 旧 0、`valid` 新 **3** / 旧 5；headless `blocked` 新 **0** / 旧 5、`bot` 5；看板接口 `link/headless` `bot_pv=5`（`risk_score` 全程 40，阈值 40 由表里的分值决定，改分值没重启）；聚合表 `sum(bot_pv)=5`；平台台账 `valid_pv=3`（旧公式会给 5）。单测侧同一条道理：`StatsServiceLiveTest` 那 13 行里埋了三行不一致，并**把旧公式代回去断言它给出 6/7**（新公式 4/8）——第一次写完只埋一行，两套公式基数相同、测试全绿却什么都没证明 | [`bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md`](../../bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md)；`make verify` 全绿 |
| 历史行 bit0 回填的代价与幂等 | 「回填会不会变成每次都要重跑的慢操作」 | 待回填 **1 行**（本机 48M 行里只有这一行 `risk_score>=25`——历史点击大多被各验收脚本按码清掉了），mutation **2s** 完成并复核 `剩余待回填=0`；**复跑时待发 0 行、语句根本不发**（这就是幂等的形态） | `scripts/risk-backfill.sh` 两次输出（含 `RESULT risk-backfill pending=1 before=0 after=1 seconds=2`） |

| 出口标准本身（分类逐击相等 + 非零真数） | 「三处一致」这种话最容易写在契约里而从没在同一条数据上看过 | `accept-m4-08.sh` 八段 A–H **34/34**（A 段 `EVENTS 36 BAD 0`；C/D 两组负向 `bit1 6→0→6`、`bit3 0→6→0`、`ua_headless` 分 20→40 让 `is_bot` 0→6；E 段阈值 0 → 36/36 全 bot、复原后 0；F 段注入越界字典行两台各自 `0→1`；G 段八族指标全读到；H 段看板与台账同一个数）。契约回归 `make verify` 绿 + 五套旧验收 16/16、19/19、37/37、78/78、55/55 + `make demo` 通过 | [`bench/reports/2026-10-20-1415-m4-08-acceptance.md`](../../bench/reports/2026-10-20-1415-m4-08-acceptance.md)（A–H 原文）、[`bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md`](../../bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md)（四处同一个数）|
| 看板页面上那句解释文案（渲染后 DOM） | UI 文案是对活人的承诺，但它不会有任何测试来纠正——只能去页面上读 | `http://localhost:8081/#/dual` 渲染后 `.hint` 读到的是新口径那段（「三条都读事实位，不读 `risk_score`…三条相加可以大于点击」），三张卡片 `有效 valid_pv=32`、`被拦 blocked_pv=5`、`疑似刷量 bot_pv=0` | 见下面 §4 那两条：`bot_pv` 在 `make demo` 的数据下**合法地仍是 0**|
## 4. 与设计的偏差及回写

| 偏差点 | 原因 | 处理（改代码回 DESIGN / 改 DESIGN 记录现状，注明小节） |
|---|---|---|
| **活体测试缺口令时不是跳过，而是报「ClickHouse 认证失败」**：`ClickPipelineLiveTest` 直接 403 `password is incorrect`，看起来像产品把口令配错了 | 那两个 consumer 测试写的是 `getOrDefault("XSL_CH_PASSWORD", "")`——拿空串去连；而 `infraUp()` 只探端口通不通，探不到"凭据没加载"。其余活体测试（`DomainPolicyLiveTest`、`ShardingRoutingVerificationTest`、mock 那两个）都是 `assumeTrue(password != null && !isBlank)` 的跳过形状，**同一个约定在两处被写成了另一种** | 两个 consumer 测试改成同一形状（缺变量 → 跳过并写明「make verify 会从 .env 注入」），并实测两种路径：**不加载 .env 跑 ⇒ `Tests run: 0`（跳过）**，`set -a; . deploy/compose/.env` 后跑 ⇒ 9 测全绿。**教训：端口可达 ≠ 环境就绪**，凡是"从环境变量取凭据"的活体测试都要把"没取到"当成环境不满足来跳过，否则报出来的是一条假的产品故障（这条与 ITER-M3 §4「构建工具消失是虚惊一场」同一族） |
| 断言里我一开始写的是 `2\|["ua-deadbeef"]`，实际读回 `2\|['ua-deadbeef']` | `clickhouse-client` 原生协议把数组元素渲染成单引号，HTTP + `JSONEachRow` 才是双引号——**拿数组字符串当期望值，测的其实是客户端格式** | 改成三个标量拼一条串（`sum(risk_flags)`、`uniqExact(feature_version)`、`any(feature_version)` 用 concat 连起来），期望值 `2\|1\|ua-deadbeef`，值与格式都唯一。这类"断言碰巧依赖渲染方式"的坑与 ITER-M3 §4 那条 UInt64 输出成字符串是同族 |
| `make db-init` 灌进库的中文是双重编码（`xsl_base.tenant.name` 和 M4-03 新加的 `risk_rule.remark` 都中招，JDBC 读回来是乱码） | 容器里的 mysql 客户端在非交互（C locale）下默认按 latin1 读进来的 SQL 文件，于是每个 UTF-8 字节被当成一个字符再存一遍；**同一个客户端读回来「看着是对的」**，只有换一条正确解码的通路（JDBC，或显式带字符集的客户端）才露出来。这不是 M4 引入的——seed 从 M1 起就这么灌，只是以前库里的中文从没被 Java 侧读过 | `Makefile` 的 `MYSQL_EXEC` 与 `scripts/lib-devenv.sh` 各补 `--default-character-set=utf8mb4`（Makefile 里注明这条不是装饰），重新 `make db-init` 后实测库中字节为 `E6A8A1E68B9F`（正确 UTF-8）、JDBC 读回正常。没有对应的 DESIGN 小节要改（属构建脚本口径），但记一条约束：**凡走 `docker compose exec mysql` 灌 SQL 必须显式带字符集**，否则等于悄悄写坏字典表 |
| admin 镜像起来就 crash-loop：`No default constructor found` | `RiskRuleService` 写了两个构造器（一条给 Spring 注入、一条给测试手搓依赖），而 `@Component` 上有多个构造器时 Spring 不猜——必须有一条标 `@Autowired`。**`make verify` 全绿抓不到它**，因为单测直接 new 的是测试那条，压根不经过容器 | 给注入用的构造器标 `@Autowired`。真正捞到它的是 `make up` 末尾的 `--wait` 健康检查，所以"部署态活体跑一遍"留在验收流程里不是仪式；这条与上面那条环境类虚惊互为反例——那次是环境没问题、报告有问题，这次是测试全绿、产品代码坏了 |
| 计划里 M4-05 那格的原话是「词汇表约束不破（**改错照样启动失败**）」，实现里改错**不会**让启动失败 | 那句话依赖一个没说出口的前提：特征是随进程启动读进来的，所以"启动"这个时机覆盖了全部配置。特征迁进 `xsl_base.ua_feature` 之后一天里可以改十次、一次都不重启，启动校验就只管得到 yml 那一份了。约束本身要保住（一条 `feature_key=instgrma` 的症状是"这一类流量全变 unknown"，接口上全是绿的），能换的是它的受力点 | 拆成两道：写侧 `UaFeatureService` 整批校验，key 越出词汇表就 400 且库里一行不动（报错里带出可用值）；读侧 `UaFeatureSource` 对认不出的 key **跳过并计数**（库里可能躺着一条比当前枚举更老的数据，跳转不能因为字典脏了就崩）。**yml 那份的启动校验原样保留**——它现在是初值与兜底，仍然"配错就起不来"。已回写 DEVELOPMENT_PLAN 二-D M4-05 行与 DESIGN 6.2 |
| `make up` 第一次失败：`xsl-jump-1-1` unhealthy，`Failed to start bean 'routeEvictContainer'` → `Unable to connect to redis/<unresolved>:6379` | 失效订阅是作为 Spring bean 启动的，bean 启动失败会否决整个应用上下文；容器重建那一刻 Docker DNS 短暂解析不到 `redis` 这个主机名，jump 就整个起不来（重跑一次 `make up` 即两台 healthy）。8.3 那行"Redis 挂时跳转不能停"讲的是**运行期**（M3-09 的 R 段量的就是运行期，零 5xx 是真的），启动那一刻从来没被任何一格覆盖过 | **本格没顺手改**：要让启动也扛住，要么给 listener 容器设容错启动、要么把 Redis 连接失败降级成"订阅晚点再挂"，两种改法都得把 8.3 整张表重跑才算有证据。已在 8.3 那三条事实后面补第四条把时点讲清楚（**这句只覆盖运行期**），并把它挂到 §6 待办带解除条件：**M4-08 之后若要动启动韧性，就与 8.3 整表重跑一起做** |
| 8.5 承诺"这里写下的每一个指标名都要被验收脚本读到过一次"，但 `xsl_jump_ua_feature_unusable_total` 在部署态**读不到** | 它的触发条件是"库里有认不出的 key"，而这一格的写侧校验正好把这种行挡在外面——M4-05 之后部署态不可能出现它。同一条约束在两处：校验越强，那条"静默跳过必须可数"的指标越没有出口 | 记成 M4-08 的实现约束而不是改设计：验收脚本要用 **raw SQL 注入一行**越界 key（绕开校验器，模拟库里已有的老数据或手工改库），读到该指标 +1，再删掉那行；这与 `RiskRuleSourceLiveTest.unknownRuleTypeIsSkippedAndCounted` 是同一条断言的部署态版本。**已写进 §6**，M4-08 依此实现 |
| `gen-risk-traffic.sh --cleanup` **报"清了"而一行没删**（第一次连报三轮 `codes=none` 并 exit 0，实际 30 条链接 + 138 行明细都在） | 两个错叠在一起：① MySQL 的串聚合是 `group_concat`，写成 ClickHouse 那套驼峰 `groupConcat` 会报 `1046 No database selected`——一句与拼写毫不相关的错；② IN 列表用 `in="($(printf "'%s'," $list))"; in="${in%,}"` 剥不掉尾逗号（`%,` 只剥末尾，而那一步串尾已是 `)`），SQL 成 `('a','b',)`。两个错都被 `MY()` 里的 `2>/dev/null` 吞掉，于是**查询失败与"确实没有东西要清"在输出上长得一模一样** | `group_concat` 改对、派生表补别名（漏了是 1248）、`${joined%,}` 先去尾逗号再包括号，并把 `--cleanup` 那条查询改成**失败就 exit 1**（不再吞 stderr）。修完重跑一轮 `--count 2 --seed 9` → `--cleanup` 实测：明细 `rows=0`、两分片 `short_link` 计数 0；再清五批历史残留后 `mysql/ch 残留=0`。取证原文在 M4-06 存档里。**教训：验收脚本里"清理"与"投样本"一样是断言**——它报清了而没清，下一批人是在它保证过的干净环境里读数 |
| 这台机器的 `/bin/bash` 是 **3.2.57**，`declare -A` 直接 `invalid option`；`set -u` 下空数组展开 `"${arr[@]}"` 报 unbound variable | macOS 自带 bash 停在 3.2（GPL v3 之后不再升级），仓库里其余脚本一直用并行数组，这格第一次上了关联数组就撞；`noreferer` 那 6 击第一次就是这么**一颗没发出去**（报的是 `hdr[@]: unbound variable`，而循环照跑，看上去像"投了但没落库"） | 改成与 `CLASSES` 按下标并行的数组 + `${arr[@]+"${arr[@]}"}` 的形态（与 `accept-m2-13.sh` 一致），并把这条环境事实写进存档：本机脚本一律按 bash 3.2 可移植来写 |
| `accept-m3-04` 在契约回归第一次跑时红了 **36 条**，但产品一条没坏 | 它自己的 P0 会 `set_push false` **重建 consumer**（改环境变量必须重建容器），而那次重建之后 `printenv` 读到空串、脚本却继续往下跑——于是 consumer 停机的两分钟里所有点击都堆在 Kafka，A/B/C…每一段读回来都是 0 行。compose 的 stdout 被 `>/dev/null 2>&1` 丢掉，故障信息一条没留下。**一次环境动作被写成了一堆产品回归** | `set_push` 加固：不吞 compose 输出、轮询到容器真回来（最多 40s）为止，拿不到就 `FATAL` 当场停下——一条清楚的红色胜过三十五条假的红色。改完重跑 **78/78 全绿**，`xsl.click_event` 里那两批 campaign 的计数差也核对过（第一次那 20 击确实在 14:26 之后被补齐，不是丢数据） |
| 双指标页上三句话在 M4-07 之后**变成假的**：图例写着"疑似刷量（评分层未交付）"、说明段写着"`bot_pv` 现在恒 0…当前唯一有效的风险信号是频控那个 25 分" | 那是 M3-07 交付时的能力边界陈述，当时每一条都如实；换口径之后不改就是**页面在对用户陈述一个已经不成立的事实**，而这种文案不会有任何测试来纠正它。本项目的 UI 文案按契约对待 | `DualMetric.vue` 的图例与说明段改写为按位读的说法（被拦＝bit0、疑似刷量＝`is_bot`、阈值与分值都在 `xsl_base.risk_rule` 且可改不重启、三条相加可以大于点击）。**教训：换口径的清单里要有一条"谁把这些话讲给活人听过"**——文档、注释、UI 文案是同一类负债 |
| `/stats/tenants/{id}/channels` 的行里**没有 `campaign_id`**（取证脚本按它过滤渠道行，读回来是空的） | 不是缺陷：那条接口 `GROUP BY` 的轴就是渠道，`dimension()` 只回渠道 + 四档。要按批认样本得靠渠道前缀（`gen-risk-traffic.sh` 给的 `c-m4gen-*` 正是为此），聚合表与平台台账两边都带 `campaign_id`，逐渠道数字从那里读 | 只记进 DESIGN 6.4 与本条，不改接口（改了就多一个维度、`uv` 还要按轴各自去重，M3-05 那条"不能拿分组值相加"的约束会跟着复杂）；取证存档里写明这一步走错了一次 |
| `make up` 又被 Redis 的启动期硬依赖咬了一次（**同一件事第二次复现**） | 日志与 M4-05 那次逐字相同（`Failed to start bean 'routeEvictContainer'`），说明它不是偶发竞态而是已知缺陷。这次看清了一件上一轮没说对的事：**它会自愈**——`RestartCount=1`，约 40s 后两台 healthy，因为 JVM 启动失败退出属于"进程自己死了"，正好在 `restart: always` 的覆盖范围内 | 把 M4-05 那句"重跑一次 `make up` 就好"更正为：**它会自愈，但 `make up` 的 `--wait` 会先以非零退出**，脚本化流程不能把这次退出读成"部署坏了"（8.3 那一行与本条 §4 的措辞已同步更正）。修法与解除条件不变：动装配就要重跑 8.3 整表 |
| 表里**没有 `flag_bit` 列**（计划里 M4-03 那格写的是 `type / value / score / flag_bit / enabled / priority`），随之两条校验也换了名字：「位重复」→「同批内类型重复」，「分数溢出 UInt8」→「分数越出 0–100」 | 位是 `RiskRuleType` 枚举自带的常量（1/2/4/8），把它抄进表就等于允许"同一个事实占两个位"这种状态存在——库里能写出 `bit=3` 的两行，而 `risk_flags` 只有 4 位，读侧的 `bitAnd` 会安静地算错。让代码持有位、表持有事实，两边不可能不一致；分数上限也从"塞得进 UInt8"（255）收到口径里的 100 | 改计划那一格的字段清单并注明此决定；`04-risk-rule.sql` 的列序与 `RiskRuleService` 的报错文案按现实写。**已回写 DEVELOPMENT_PLAN 二-D M4-03 行** |
| 验收口径「改规则后**两个 jump 实例在 3s 内用同一份快照**」实测不成立 | 快照是**读时刷新**的：广播只做一件事（把下次读取时间提前），真正的 MySQL 往返发生在下一击的请求线程里。所以一台**没接到请求**的实例会一直握着旧快照——日志停在上一版，指标也不加。这是 M3-02 订阅端「不在订阅线程里做 IO」那条决定在评分层的自然结果，不是新 bug | 口径改成现实的那句：**两台各自的下一击就用到新快照**（实测：关规则后 0s 内那一击已变、恢复后版本精确复原）。对本期够用，因为判定只在请求里发生；若以后要做「当前生效规则版本」的界面，需要的是每台**主动**上报快照版本，而不是把 IO 塞进订阅线程。**已回写 DEVELOPMENT_PLAN 二-D M4-03 行**，取舍细节见 [`bench/reports/2026-10-20-1232-m4-034-risk-e2e.md`](../../bench/reports/2026-10-20-1232-m4-034-risk-e2e.md) |
| `accept-m4-08.sh` 第一轮红了四条（B/C/D/H），但**产品一条都没错**——错的是脚本自己那把"扳手" | ① `set_rule`/`set_all_off` 把 `GET /risk/rules` 的**响应信封**当裸数组读（`d['rules']` 而不是 `d['data']['rules']`），python 抛 KeyError、PUT 从未发生，规则一直停在原样；于是"关掉 ua_headless 后 bit1 应当归零"当然红。② 台账那条查不到行，是因为 `gen()` 在 `$( … )` 里跑，**函数内的 `CAM_NOW=` 赋值出不了子 shell**，父 shell 拿着旧值去查 `attribution_stat` 永远查空（而 push 自己明明报了 `items=6`）。③ H 段一开始"随便等 80 秒再推"，等到第 3、4 轮时**窗口已经越过本次点击所在的那一分钟**，自己的数据反而掉出了回看范围——回传只看"已关闭的三分钟"这条口径（M3-03 定的）反过来咬了取证脚本 | 三条都改：读信封统一走 `['data']`；`use_campaign <后缀>` 在父 shell 里定名，`gen()` 只负责投；改成"等到本次那一分钟关闭"再推（`sleep 到整分钟 + 余量`），并把重试压在三分钟窗口之内。**并且加了一道自检**：每次 `set_rule` 之后立刻读回来核对，不核对就把那段判红——"扳手没扳动"绝不能伪装成"产品判定错了"（同一族的第三次：前两次是构建工具消失与缺口令连空串） |
| 8.5 那句"这里写下的每一个指标名都要被验收脚本读到过一次"，在 `*_unusable_total` 这一族上**第一次跑是 0** | 两份快照都是**读时刷新**的：注入一行越界数据之后，若 TTL（30s）还没到、又恰好没人打第一击，实例根本不会回源，计数器合法地停在 0。这不是缺陷，是"空闲实例不预读"那条决定的另一面（本文件 §4 关于 3s 口径那条） | F 段改成"注入 → 等过 TTL → 再打"，并在两台上分别断言增量 ≥1（实测 jump-1/2 各 `0→1`）。**教训：拿"必须被读到过"当纪律时，要先问清楚这个数在什么时刻才有资格非零**——M3-09 的 R3（热码路径不回源）是同一件事的另一种写法 |
| M4-08 的 H 段一开始把 `PASS/FAIL` 直接由内嵌 python `print` 出来，**没有计入 `fail` 计数** | 那条断言写在 heredoc 里，脚本的 `check()` 摸不到它；结果"合计 FAIL=1"掩盖了实际两条红（第一次全量跑 31 PASS/1 FAIL，但日志里有两条 FAIL） | 改成 python 只吐 `yes/no` 与说明行，由 bash 的 `check` 判定与计数；这一手也让脚本末尾那句 `fail 为 0 才 exit 0` 真正代表"全绿" |
| 改了 `DualMetric.vue` 的文案，页面上一个小时还是旧的那段 | `make up` 的前置 `console-dist` 只检查 `dist/index.html` **存在不存在**，从不重建——`dist/` 不入库、由 `make web` 现场构建（这是 M3-06 定的形态，不是缺陷）。我当时按「跑过 `make up` 了」就以为部署态是新的，而 nginx 一直在发 10 月 11 日那份 bundle | `make web` 重跑（新 bundle `index-hKPCv43Q.js`，`grep 事实位` 命中 1，线上 `index.html` 已指向它），再看渲染后 DOM 确认。**收口时留下的口径：改过 `sl-console-web/src/**` 之后，「部署态」这句话必须包含一次 `make web`**；只跑 `make up` 不构成证据 |
| `make demo` 的看板上 `bot_pv` 仍然是 0 | 合法：演示那批点击的形状没有任何一类过 `is_bot` 阈值（默认阈值 40，单条规则最多 20~30 分）。非零真数是在 M4-07/08 用**已知形态样本 + 表里的分/阈值**量出来的，不是演示数据自带的 | 不为了让演示好看而调低默认阈值——那会把「阈值是运维旋钮」变成「默认值迁就演示」。这一条写在 §6 的待办里：若要演示里有 bot，应新增一类显式样本（比如把 burst + headless 叠到同一击），而不是改默认阈值 |

## 5. 本期决策记录

1. **分类与分数分家**（M4-01）：`risk_flags` 位图承担四种事实，`risk_score` 只用于展示与排序。
   直接原因是 6.4 那个隐式前提——「`>= 25` 就是被频控拦下」只在超频是唯一分源时成立；一旦第二种贡献进来，   看板与对账口径会在没人宣布的情况下换含义，而 0 容差测试抓不到（两边共用同一个错算式）。
2. **本期只标记、不处置**（见 DEVELOPMENT_PLAN 二-D 口径 2）。
3. **默认规则集只开两条**（`rate_over`、`ua_headless`），另两条 ship 时 `enabled=0`：真实粉丝从 App 内点开常无 Referer，   而本机全部测试流量都带 `curl/` 且无 Referer，两条同开会让 `valid_pv` 恒 0、看板失去可读性。默认开不开看误伤率，不看形似。
4. **第 4 层的形态：只做手工触发的定向修正**（M4-10）。理由的顺序要说清——排第一的是「本期没有修正数据来源」这条事实
   （核验页不做、模型在 P2、平台不回传结论），排第二才是 M4-00 量到的代价。解除条件写在 DESIGN 5.3 第 4 层那一小节：
   按写频选路——常态每分钟级 → 旁路标记表；一次性或大批 → 沿用那条 guarded mutation；并发修正者出现 → 才考虑带版本列重建。
5. **两张字典共用一条失效广播 `xsl:risk:evict`，载荷不带判别位**（M4-03 定通道、M4-05 定语义）：通道的语义是「判定依据变了，去重读字典」，
   `risk_rule` 与 `ua_feature` 都属于它。判别位一旦加回来，就退回到「靠保留字区分两类消息」那个被明确避开过的坑；
   代价是改一张表会让另一张也重读一次（M4-05 存档里两台 jump 的两个 `fresh` 计数同时 +1 就是这件事的痕迹）。
6. **「配错就起不来」搬到「配错就存不进 + 读侧跳过并计数」**（M4-05）。热更新让「启动时机覆盖全部配置」这个前提消失，
   约束本身要保住，能换的只有受力点；yml 那份的启动校验原样保留（它现在是初值与兜底）。
7. **判定与响应解耦是实现顺序，不是配置**（M4-04）：`JumpChain` 里评分发生在「这次点击去哪儿」全部定完之后、事件之前；
   M4-08 的 B 段拿「四条规则全关后再投同一批形态，响应分布逐类不变」把它钉成了可跑断言，而不是注释里的一句承诺。
8. **不引第三方库**：IDC/代理判定用一份可配 CIDR 表而不是 GeoIP；判定快照版本用一个短哈希字符串而不是引入版本管理组件。

## 6. 下期待办与风险

（随进度补；顺延项一律写「未跑 + 解除条件」。）

- **jump 启动时对 Redis 是硬依赖**（M4-05 撞上、M4-07 二次复现，见 §4）。**未跑**：没有一格的验收断言覆盖"字典中间件在启动那一刻不可达"。
  **解除条件**：M4-08 收口之后，若要把启动韧性也算进 8.3，就得同时改 listener 容器的装配（容错启动或延后订阅）
  **并把 `scripts/drill-8-3.sh` 整张表重跑**——只改装配不重跑，等于把"Redis 挂时跳转不能停"这句话的覆盖范围
  悄悄扩大到一格从没量过的时点。本期不动它：`make up` 重跑一次就好，且崩溃自愈（J-b 那一行）与它无关。
- **`xsl_jump_ua_feature_unusable_total` 与 `xsl_jump_risk_rule_unusable_total` 在部署态没有出口**（M4-05，见 §4）。
  **未跑**：8.5 那条"每个指标名都要被验收脚本读到过一次"目前没有脚本读到它们——写侧校验越强，库里有脏行的可能性越低。
  **解除条件（2026-10-20 由 M4-08 的 F 段兑现：两台 jump 各自 `*_unusable_total 0→1`，判定逐击不变）**：`accept-m4-08.sh` 用 raw SQL 各注入一行越界的 `rule_type` / `feature_key`（绕开校验器，模拟手工改库或历史数据），
  断言指标 +1、判定不受影响、然后把那行删掉。单测里已有同一条断言的进程内版本（`unknownRuleTypeIsSkippedAndCounted`
  与 `UaFeatureSourceLiveTest.unknownKeyIsSkippedAndCounted`），这一步要的是部署态版本。
- **`*_unusable_total` 那一族要求「注入后先过 TTL 再打第一击」**（M4-08 的 F 段实测）：快照是读时刷新的，注入完立刻打可能整批还是旧快照，计数器合法地停在 0——这不是缺陷，但验收脚本不等就会读出一条假红。已把 `REFRESH_SECONDS`（默认 30）做成参数并写进脚本注释。
- **`make demo` 的看板页面上 `bot_pv` 仍是 0**（M4-11 收口时核对渲染后 DOM 看到）。**未做**：让演示自带一档非零的"疑似刷量"。
  **不做的原因**：唯一省事的做法是把默认阈值从 40 压低，而那等于让"阈值是运维旋钮"这件事迁就演示；
  **解除条件**：真要加就在样本侧加——给 `gen-risk-traffic.sh` 增一类"同一击叠两种形态"（无 Referer 的 headless 串，或超频 + headless），
  让 `is_bot` 由规则本身过线，而不是由默认阈值让步。演示里目前那一档是 0 这个事实，DESIGN 6.4 与本页都如实写着，不属于"文档与现实不符"。
- **特征表与规则表的 seed 都是"只插不改"**（`ON DUPLICATE KEY UPDATE` 写成空操作）。带来的后果：
  改了 `04-risk-rule.sql` / `05-ua-feature.sql` 里的默认值，**重放 `make db-init` 不会把库里的行刷成新默认值**。
  这一条是有意的（运维改动不能被重启刷掉），但它意味着"默认值就是种子里那几条"这句话要靠读者自己去库里核对。
  若以后需要"复位到出厂形态"，应该新开一条 `make risk-reset` 之类的显式命令，而不是把 seed 改成覆盖式。
