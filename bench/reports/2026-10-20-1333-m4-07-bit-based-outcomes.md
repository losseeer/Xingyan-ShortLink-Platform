# M4-07 出数那一侧换口径：分类读位不读分，疑似刷量第一次有非零真数

- 时间：2026-10-20 13:29–13:33
- 提交：`51454c6`（M4-06）+ 未提交的 M4-07 改动（`StatsService`/`AttributionPushService` 的算式、`DualMetric.vue` 的文案）
- 环境：完整栈（`make images && make up` 之后），入口 nginx :8081 的同源反代（等价于页面那条路）
- 脚本：`/tmp/probe-m4-07.sh`（一次性；永久版是 `scripts/accept-m4-08.sh`）

## 这一格真正要换的不是公式，是"公式靠什么成立"

M2 起 `blocked_pv = countIf(risk_score >= 25)` 一直是对的，靠的是一条没写在任何公式里的前提：
**超频是 `risk_score` 唯一的非 0 来源**。评分层上线后 UA 异常的 +20 进了同一个数，前提就没了——
而换掉的是看板与回传**对外报的数**，接口不会报错、脚本不会红（`accept-m3-05.sh` 那条 0 容差断言
比的是"接口值 == 脚本自己写的同一套算式"，两边引用同一个错口径时它必然绿）。
所以这一格的验收不能只问"数字对不对"，要问"**有没有一行数据能让新旧公式给出不同的数**"。

取证为此刻意改两条规则的**分值**（位一个不动）：`rate_over` 25→0、`ua_headless` 20→40。
前者造出"被拦下但 0 分"的行，后者造出"高分但没被拦"的行——这两类正是旧公式会读错、新公式读对的行。

## 结论（六类各 5 击，`--count 5 --seed 23 --rate-limit 3`）

| 层 | burst（被拦，score=0） | headless（score=40，过阈值） | wechat（干净） |
|---|---|---|---|
| 明细直查 `blocked_pv` | 新 **2** ／ 旧 0 | 新 **0** ／ 旧 5 | 新 0 ／ 旧 0 |
| 明细直查 `valid_pv` | 新 **3** ／ 旧 5 | 新 0 ／ 旧 0 | 新 5 ／ 旧 5 |
| 看板接口 `linkStats` | `pv=5 valid=3 blocked=2 bot=0 uv=1` | `pv=5 valid=0 blocked=0 `**`bot=5`** | — |
| 聚合表 `click_stat_minute` | `pv=5 bot_pv=0` | `pv=5 `**`bot_pv=5`** | `pv=5 bot_pv=0` |
| 宣发平台台账 | `pv=5 uv=1 `**`valid_pv=3`**（旧公式会是 5） | `pv=5 valid_pv=0 bot_pv=5` | `pv=5 valid_pv=5` |

三件事因此第一次成立：

1. **`bot_pv` 有非零真数**（5）。DESIGN 6.4 那句"式子已就位等数据变准"从这一格起不再是承诺；
   第十章 M2 那行"bot 流量在双指标看板正确分类"由此可以标成达成（M4-11 收口时改）。
2. **`blocked_pv` 与分数彻底脱钩**：那一类的 `risk_score` 全程是 0（`min/max_score=0`），
   而接口仍报 `blocked=2` —— 这就是"读位"的证据，不是"两边都没错时看不出差别"。
3. **回传侧同一条口径**：台账里 burst 那一行 `valid_pv=3`（旧公式会给 5），
   所以对外推给宣发平台的数与看板是同一套判据，不会出现"看板说拦了 2 颗、平台说 5 颗都有效"。

顺带两条形状上的事实，写下来免得下次再猜：

- `is_bot` 的阈值 40 与每条规则的分值都来自 `xsl_base.risk_rule`，**这次改分没有重启任何服务**（M4-03/04 的广播链路），
  六类的 `feature_version` 里 `rs-` 段整体换版（`rs-5a25ba5a` → `rs-4b058931`），`ua-` 段没动——
  这正是两段版本该表现出的样子：**只有所需依据真变了才换那一半**。
- `/stats/tenants/{id}/channels` 的行**只有 `channel_id` + 四档，没有 `campaign_id`**（`GROUP BY` 轴就是渠道）。
  所以"这批样本"要靠 `c-m4gen-*` 这个渠道前缀认，取证脚本一开始按 `campaign_id` 过滤渠道行，读回来是空的。
  聚合表与台账两边都带 `campaign_id`，逐渠道的分档数字从那里读。

## 一次复现：`make up` 又被 Redis 启动依赖咬了一次

这次 redeploy 第一次 `make up` 仍以 `xsl-jump-1-1 is unhealthy` 失败，日志与 M4-05 那次逐字相同
（`Failed to start bean 'routeEvictContainer'`）。差别是这次看清了**它自己好了**：
`docker inspect` 显示 `RestartCount=1`，约 40s 后两台都 healthy——`restart: always` 覆盖的是进程自己死掉，
而 JVM 启动失败退出正是这一类。所以那句"重跑一次 `make up` 就好"要修正为：
**它会自愈，但 `make up` 的 `--wait` 会先失败退出**，脚本化的流程不能把这次非零退出当成"部署坏了"。
（同一件事第二次撞上，记进 ITER-M4 §4 的那条由"一次巧合"升格为"已知缺陷"。）

## 原始输出

```text
== 1. 把两条规则的**分值**改成会让新旧公式分开的样子（位不动）==
   rate_over: 25 → 0（被拦下的那几击分数为 0，但 bit0 还在）
   ua_headless: 20 → 40（单条 UA 形态就够过 is_bot 阈值 40）
   changed= True version= 0a3b63c0

== 2. 投样本（六类各 5 击，rate_limit=3）==
   DIST wechat     rows=5 bit0_rate=0 bit1_ua=0 bit2_norefer=0 bit3_idc=0 flags0=5 bot=0 uniq_ip=5 version=ua-7671cf17+rs-4b058931
   DIST desktop    rows=5 bit0_rate=0 bit1_ua=0 bit2_norefer=0 bit3_idc=0 flags0=5 bot=0 uniq_ip=5 version=ua-7671cf17+rs-4b058931
   DIST noreferer  rows=5 bit0_rate=0 bit1_ua=0 bit2_norefer=0 bit3_idc=0 flags0=5 bot=0 uniq_ip=5 version=ua-7671cf17+rs-4b058931
   DIST headless   rows=5 bit0_rate=0 bit1_ua=5 bit2_norefer=0 bit3_idc=0 flags0=0 bot=5 uniq_ip=5 version=ua-7671cf17+rs-4b058931
   DIST burst      rows=5 bit0_rate=2 bit1_ua=0 bit2_norefer=0 bit3_idc=0 flags0=3 bot=0 uniq_ip=1 version=ua-7671cf17+rs-4b058931
   DIST idc        rows=5 bit0_rate=0 bit1_ua=0 bit2_norefer=0 bit3_idc=0 flags0=5 bot=0 uniq_ip=5 version=ua-7671cf17+rs-4b058931
   wechat=Ha8LrqJ,desktop=fkTGl3E,noreferer=JgISkwC,headless=R7x5gVW,burst=rfwdm5l,idc=kkyZnbb

== 3. 明细层：同一个 code 上，新旧公式给出不同的数（这一步是整格的落点）==
   burst	5	2	0	3	5	0	0	0	ua-7671cf17+rs-4b058931
   headless	5	0	5	0	0	5	40	40	ua-7671cf17+rs-4b058931
   wechat	5	0	0	5	5	0	0	0	ua-7671cf17+rs-4b058931
   （列序：类 pv blocked_new blocked_old valid_new valid_old bot min_score max_score feature_version）

== 4. 看板接口（走 8081 同源反代，等价于页面那条路）==
   link/burst pv=5 valid=3 blocked=2 bot=0 uv=1
   link/headless pv=5 valid=0 blocked=0 bot=5 uv=5
   channels 里本批的两条：
    timeseries totals: pv= 30 bot_pv= 5
       2026-10-20T13:29:00 pv= 30 valid= 23 blocked= 2 bot= 5

== 5. 聚合表（MV 走 is_bot，与分数无关）==
   c-m4gen-burst	5	0
   c-m4gen-desktop	5	0
   c-m4gen-headless	5	5
   c-m4gen-idc	5	0
   c-m4gen-noreferer	5	0
   c-m4gen-wechat	5	0

== 6. 回传侧：等分钟关闭后手动推一轮，读宣发平台台账==
   push → window=2026-10-20T13:28~2026-10-20T13:31 items=6 query_millis=87
   c-m4gen-burst	2026-10-20 13:29:00	5	1	3	0
   c-m4gen-desktop	2026-10-20 13:29:00	5	5	5	0
   c-m4gen-headless	2026-10-20 13:29:00	5	5	0	5
   c-m4gen-idc	2026-10-20 13:29:00	5	5	5	0
   c-m4gen-noreferer	2026-10-20 13:29:00	5	5	5	0
   c-m4gen-wechat	2026-10-20 13:29:00	5	5	5	0

== 7. 复原规则并清夹具 ==
   复原 changed= True version= 407c343b
    rate_over score= 25
    ua_headless score= 20
    referer_absent score= 20
    idc_cidr score= 30
RESULT gen-risk-traffic cleanup=m407-1792474181 codes=Ha8LrqJ JgISkwC R7x5gVW fkTGl3E kkyZnbb rfwdm5l
RESULT m4-07 campaign=m407-1792474181 burst=rfwdm5l headless=R7x5gVW wechat=Ha8LrqJ
```
