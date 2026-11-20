# 星演宣发短链平台设计文档

**项目名称**：星演宣发短链平台（Xingyan ShortLink Platform）

**版本**：v2.24.0（v2.0 修订自初稿，v2.1 单机环境收敛，v2.1.1 修正单机/单实例混同，v2.2 确定 Vue 看板与 monorepo 代码组织，v2.2.1 随 m1 收口在 1.3 增"实测"列，v2.2.2 回填 M1-11 压测实测值含未达标项，v2.2.3 由 M2-00 修正延迟 SLO 的判定负载并回填归因，v2.3.0 防刷主线：频控第 2 层落地口径与 access_limit 对账落点，v2.4.0 M2-01 事件链批量化并改写容量上限归属，v2.5.0 动态路由引擎的实现口径（特征表自维护、能力边界、真回退开关），v2.6.0 M2-31 route_rule 双轨落地：`route_json.rules` 实际形状与六条落地口径，v2.7.0 M2-32 UA 特征表落地形状与 `device_type/os` 取值词汇表，v2.8.0 M2-33 一级决策口径（匹配语义、四类 target、中间页不可缓存、真开关的装配层），v2.9.0 M2-34 mock 购票页的回显方式与 443/自签证书前提，v2.10.0 M3-01 对账键 `click_id` 进明细表，v2.11.0 M3-02 outbox 同步器落地：状态机、version 条件写（"强校验通道"的具体形态）、`xsl:route:evict` 广播与 `/internal/**` 的可达性，v2.12.0 M3-03 归因回传落地：发送端与事实源、`batch_id` 内容寻址、接收端幂等与 checksum，并补上 `<2%` 的判定式与 `valid_pv/bot_pv` 的临时口径，v2.13.0 M3-04 端到端对账落地：假订单接口与 `order_id` 幂等、对账拆成核对工具与验收脚本两份、窗口对齐与负向样本，v2.13.1 M3-04 收口回填：① 也配负样本（"只点击不回传"必须报 100.00% 而不是 `n/a`）、② 的窗口按订单自带的 `first_click_time` 而非 `create_time`（两把时钟）、核对工具的机器可读行改成一字段一值、8.5 的订单计数补 `rejected_validation`；v2.14.0 M3-05 看板定口径：只读 stats 四条接口的实际契约与可达性边界（浏览器不持密钥、聚合数字对入口开放这条如实写进 9.1 风险表）、取数走明细 `FINAL` 并由 24h/7d 实测决定是否换聚合表、`blocked_pv` 定义、本期不做真转化、前端依赖收敛（去 Element Plus/TS/Pinia）、console-web 的部署形态改成 nginx 静态 + 8081 同源反代，v2.14.1 M3-06/07 落地：看板接口从四条补成**五条**（双指标页要的是租户时间序列，与渠道分布不是同一条 GROUP BY 轴——原先页面借用了渠道接口，症状是"页面说没点击而后端一切正常"），并记下两处只有浏览器实测才抓得到的缺陷，v2.15.0 M3-09/M3-10 演练两格定口径：8.3 那张表的"验证方式"逐行改成真存在的脚本与断言（含 `make backup` / `make restore-verify` —— 此前那行写的 `make restore-verify` 根本不存在）、9.5 那句"切换机制完整实现"修正为"表在、选域本轮补、告警自动检测留推演"，并写死选域平手规则与"封禁 = 不再发新码而非旧域下线"，v2.16.0 M3-09 演练跑完：8.3 六行逐条给出停期间行为断言、恢复秒数与完整性断言（`scripts/drill-8-3.sh` 36/36，存档 `bench/reports/2026-10-15-1501-m3-drill-8-3.md`），`make backup`/`make restore-verify` 首次存在并被脚本读到，同时按实测改掉"`restart: always` 覆盖一切停机"与"管理面熔断"两句、把聚合表的读回断言从行数换成指标；v2.17.0 M4-01 定反作弊层的契约：分类改读 `risk_flags` 位图、`risk_score` 退出判定（旧口径 `>= 25` 在评分层上线后会静默换含义），`is_bot` 由规则快照判出、新增 `feature_version` 让「改了特征」在数据上可见，第 3/4 层的落地形态按 M4-00 实测的两个数字定；v2.18.0 M4-05 把 UA 特征表也迁进行式真源（`xsl_base.ua_feature`）从而实现热更新：校验受力点从「启动失败」搬到「保存整批 400 + 读侧跳过并计数」，yml 退成初值与兜底（启动校验保留），失效广播复用 `xsl:risk:evict` 并把该通道语义定为「判定依据变了，去重读字典」，`feature_version` 的 `ua-` 段从此不再恒为同一个值；v2.19.0 M4 收口：出数那一侧（看板四条 + 归因回传）全部改读 `risk_flags`/`is_bot`，`risk_score` 退出判定——取证为此刻意把 `rate_over` 分值调成 0、`ua_headless` 调过阈值，让新旧公式必须给出不同的数才算测到；第十章 M4 那行的出口标准判「已达成」（`accept-m4-08.sh` 34/34），M2 那句未达成项标为已达成，第 4 层的形态在 M4-10 定为「手工触发的定向修正」并把 A/B 两条自动路径写成带解除条件的 P2；5.3 第 4 层那一小节新增三种代价对比与选路规则，8.3 那张表补上第四条事实（Redis 的启动期硬依赖——「只覆盖运行期」那句）；v2.20.0 M5 第一波开工（外部架构评审驱动）：M5-00 逐条核验后回写四处（6.3-3 回传窗口连续性口径、8.3 的 MySQL 热路径行与「Redis 启动期硬依赖」那条事实、9.4 与「只绑 127.0.0.1」那句不实表述、8.5「被读到 ≠ 被采集」），M5-01 据此把归因回传的 `lookback-minutes` 默认 3 → 6 并把「≥ 间隔分钟 + 1」写进代码，新增跨轮接缝验收与下限单测，并按实测一并修正 `accept-m3-03.sh` 用 CH `now()`（UTC）定窗那处两把时钟的错误；v2.21.0 M5-02 热路径的 MySQL 预算与降级语义：三层各给数字（内层池 `connectionTimeoutMilliseconds=1000`、外层 Boot 池 `connection-timeout=1000`、驱动 `connectTimeout=2000/socketTimeout=1500`，管理面按侧放宽到 3000/2000/10000），`RouteRepository` 回源失败改判「未命中且**不缓存**」并计 `{level="error"}`；8.3 的 MySQL 行按实测重写（冷码 504 → 404／1.02s）并补两条只有跑过才看得见的事实：连接池有内外两层、`docker network disconnect` 会弄丢 compose 服务别名（演练手法因此改用 `docker pause`）；v2.22.0 M5-03 把重启策略补到状态面并**纠正一条被误记为实测事实的不实记录**：五个有状态容器此前一条 restart 策略都没有（守护进程重启后应用回来了、数据库没回来），现在统一 `unless-stopped`；而 8.3「应用容器崩溃」那行的 J-b 一直写着「容器内 PID 1 被 `kill -9` → 19s 自愈」——**SIGKILL 打不进容器内的 PID 1**（namespaced init 只收它自己装了 handler 的信号），那次量到的其实是一个从未真正退出的容器；改用 SIGTERM 让 PID 1 自己退出并以 `RestartCount` 增加为证据，19s 这个数恰好没变，这次是真实的自愈；v2.23.0 M5-04 暴露面收窄与 Redis 认证：11 个宿主端口改绑 127.0.0.1（入口 80/443/8081 保持对外）、Redis 起 `--requirepass` 且口令只进容器 env（`REDISCLI_AUTH`，20 多处 redis-cli 调用一行不用改），9.4 那句"仅监听 localhost"由不实表述改为经实测确认的事实，新增本项目第一条安全类负向断言 `accept-m5-04.sh` 13/13；组件之间无 TLS 这一半未消解，照实写进 9.4；v2.24.0 M5-05 与 M5-06：outbox 死信从"有指标、没动作"变成可由人点名复活（`?includeDead=true` / `make outbox-resurrect`，定时任务永不自动捞；`markDelivered` 的 WHERE 带上原状态，否则复活成功也收不到 1）；jump 两份字典快照的刷新改成**可跳过的锁**并加 `result="contended"` 观测位——同时**证伪了评审给这条的幅度**：`nextLoadAt` 在查询之前就置，MySQL 冻住时 20 并发里修复前只有 2 击受影响，所以这次改的是结构而不是"消掉一次全实例尖刺"；修订记录见附录 A）

**项目性质**：个人独立项目（非企业合作项目）。全部组件按常规个人 PC（16G 内存、Docker Compose 单机）部署设计；原企业级能力（分片、多可用区、跨团队契约）保留为**设计推演**，实现上做单机化收敛并全部可本地验证（见 3.3、8.1）。

**定位**：面向演出票务场景的宣发追踪与流量调度中间层（模拟），提供跨平台链接分发、渠道归因、动态路由与安全核验能力。

---

## 一、概述

### 1.1 业务背景与痛点

星演票务作为综合类现场娱乐票务平台，业务覆盖演唱会、话剧、体育赛事。宣发链条存在三类核心痛点：

1. **跨平台引流断层**。宣发需触达抖音、微信、微博、小红书等渠道，各平台对链接形态限制不同。用户从"看到演出信息"到"完成购票"需要复制、切换 App、搜索，路径过长导致意向用户在跳转环节大量流失。
2. **渠道归因黑盒**。主办方多渠道同时投放时，无法量化"哪个渠道带来多少点击、多少购票转化"，宣发预算分配依赖经验而非数据。
3. **安全与风控压力**。票务黄牛问题严重，短链接入口若缺乏防刷机制，会成为脚本批量探测票务信息的通道；同时宣发数据若不含反作弊标记，渠道看板会被刷量数据污染。

### 1.2 项目定位与目标

**一句话定位**：星演宣发体系的"流量入口 + 数据触角"，承载宣发物料与购票页之间的短链生成、跳转、追踪与安全控制。

**本期目标**：

| 目标 | 度量 |
|---|---|
| 缩短跳转路径 | 跳转链路端到端 P99 < 1s（不含目标页加载），服务端处理 P99 < 50ms |
| 渠道归因可量化 | 归因参数透传覆盖率 ≥ 98%，ClickEvent 端到端可见延迟 < 30s |
| 抗刷 | 高风险流量识别并降级，渠道看板区分"有效点击/疑似刷量" |
| 规模化 | 架构可扩展至 500+ 演出项目、峰值 5 万 QPS（水平扩展推演见 8.1-B）；个人 PC 单机基线：跳转 ≥ 2000 QPS、全链路本地可承载（8.1-A） |

**非目标（明确不做）**：

- ❌ 不做星演购票主链路（选座、下单、支付、库存）。
- ❌ **本期不做电子票入场核验**（初稿场景四）。理由：核验是强一致、不可降级的环节，与本系统"尽力而为的流量层"定位冲突，短链故障直接影响入场。该场景移到扩展规划（第十二章），且届时必须配套离线兜底才可上线。
- ❌ 不做通用埋点平台，仅覆盖短链点击域内的行为数据。

### 1.3 成功指标（SLO）

以下为**设计目标值**，以个人 PC 单机压测（wrk/JMeter，见 8.1-A）回填实测数据；延迟类指标在 loopback 环境达标，吞吐类以单机基线为准，企业级数字标注为水平扩展推演。**简历/分享中引用的所有数字必须来自本节实测记录**（commit 内保存压测输出），不得以目标值冒充实测。初稿中以"已达成"口吻出现的数字统一收敛至此（见附录 A）。

"实测"列只登记**已存档、可重跑复现**的数字：验收脚本输出进 `scripts/accept-m1-*.sh`，压测输出进 `bench/reports/`（M1-11 于 2026-10-01 补跑，前置是本机 Docker VM 内存提到 8G）。未达标项照实写未达标并附瓶颈分析，**不为凑齐一列而引用目标值**。

| 指标 | 目标 | 实测（单机：`m1` 收口验收 + M1-11 压测补跑） | 凭证 |
|---|---|---|---|
| 跳转接口可用性 | 99.9%（单机连续 72h 压测无 5xx） | 滚动重启窗口 3760 击 **0 次 5xx**；M1-11 三轮共 **3,614,754 击，非 302 响应 0 次**（服务侧计数交叉验证）；**72h 连续压测未跑** | `scripts/accept-m1-10.sh` C/D 段、`bench/reports/2026-10-01-1325-m1-11-jump.md` |
| 跳转服务端延迟 | P50 < 10ms，P99 < 50ms（**判定负载＝目标负载 ≥2000 QPS**，M2-00 明确此口径） | **达标**：c=4 点 5,002 QPS（约 2.5× 目标）P50 0.646ms／P99 21.08ms，c=8／c=16（6,439／6,459 QPS）P99 23.76／37.74ms，三点均在阈值内；P50 直到 c=64（6.92ms）仍未破 10ms。**c=32 起 P99 越线**（116ms），且与 c=64（103ms）不单调——该段同时受本机宿主饱和影响，属容量描述而非 SLO 违例，对外引用前需在安静宿主复跑。归因：jump 自测处理 0.12–1.62ms、nginx `urt≈rt`、线程 blocked=0／runnable≈23 ⇒ CPU 排队而非业务代码慢；GC 假设已由对照实验证伪（G1+768M 无改善）。**M2-11 频控进路径后同日复跑**（40s 档）：4,536／5,389／5,958 QPS 时 P99 = **5.36／20.32／20.61ms 仍达标**，jump 自测均值由 0.124–0.247ms 升到 0.328–0.937ms（每请求多一次 Redis EVAL + 阈值判定），绝对值仍 <1ms、尾延迟构成未变；`bench/reports/2026-10-03-1656-m2-00-jump-loadcurve.md`。**M2-21/22 事件链批量化后再复采**：c=4 三档独立测量 P99 = **1.53／2.08／2.56ms**（QPS 8,483／7,344／6,697），c=8/16 = 2.09/4.29ms，全曲线恢复单调；jump 自测均值回落到 0.163–0.215ms（CPU 不再饱和，频控那两次 Redis 往返的等待被消化掉）。值得注意的是**最忙的那轮 loadavg 11.19 仍只 2.56ms**，而改前 loadavg 5.84 却测到 49.26ms ⇒ 之前"p99 跨轮不可复现"本身就是 CPU 饱和的症状，不是测量方法缺陷（见 8.1-A 第 4 条与 ITER-M2 §4）；`bench/reports/2026-10-03-1955-…`、`-2001-`、`-2003-` | `bench/reports/2026-10-03-1414-m2-00-jump-loadcurve.md`、`bench/reports/2026-10-03-1418-m2-00-jump-attribution-c64.md`、`bench/reports/2026-10-01-1348-m1-11-jump-g1.md` |
| 短码生成接口延迟 | P99 < 20ms，可用性 99.9% | **未达标**：16 并发 ×2000 次实测 p50 36.5 / p95 61.4 / **p99 91.6ms**，0 失败、2000 码全唯一；工具口径=python 逐请求 HMAC（含 nginx+gateway 两跳与客户端自身开销） | `bench/reports/2026-10-01-1355-m1-11-create.md` |
| 跳转链路缓存命中率 | > 99.5% | **100.000%**（三轮分层增量 local +1,421,632 / +1,189,678 / +986,908，redis +5,935 / +5,526 / +5,652，每轮 **db=0** / **miss=0**：热码全程未回源） | `bench/reports/2026-10-01-1325-m1-11-jump.md`、`scripts/accept-m1-07.sh` |
| ClickEvent 丢失率 | < 0.01%（本地重试队列兜底后） | **0 / 1,104,470**（M1-11 停 consumer 打 45s 造积压，放开后 33s 追平，生产数=CH 落库数差值 0）；另有 M1-09 的 0/1204 含 Kafka pause 走 WAL 的演练 | `bench/reports/2026-10-01-1336-m1-11-kafka.md`、`scripts/accept-m1-09.sh` |
| 归因数据看板延迟 | 分钟级（≤ 5min） | 正常链路 **2s**（1003 条批量可见）；极端积压下 **33s** 追平 110 万条（consumer 追赶吞吐 33,469 events/s） | `scripts/accept-m1-09.sh`、`bench/reports/2026-10-01-1336-m1-11-kafka.md` |
| 看板取数延迟（五条只读统计接口） | 这一条为 M3-05 补充（1.3 原本没有）：看板取数应当即时返回，不应让使用方等待一次全表扫描 | 默认 24h 与 7d 档五条接口各自 **7–35ms**（同形态直查读 6,841 行 / 575 KB）；但窗口拉到 30d 是 **3.0–4.5s/条**（读 48,853,697 行）⇒ **窗口上限压到 8 天**，长窗口走 `recon-attribution.sh` 那条离线路 | `scripts/accept-m3-05.sh` E 段（响应里的 `meta.query_millis` + `xsl_stats_seconds`），原始数字与推演口径见 ITER-M3 §3 |

---

## 二、业务场景

### 2.1 场景一：跨平台一键直达购票页

主办方在抖音、微博、微信等渠道统一使用短链接作为购票入口。用户点击后系统按环境选择跳转目标：

- 微信内 → 中间页唤起星演小程序购票页，失败降级 H5；
- 抖音内 → 中间页尝试 URL Scheme 唤起星演 App，失败降级 H5；
- 普通浏览器 → 302 直达 H5 购票页。

> **技术边界说明（修正初稿）**：服务端 302 一次响应只能给出一个 Location，**无法感知"唤起失败"**。因此"尝试唤起 + 失败降级"必须由前端中间页完成（Scheme 唤起后 setTimeout 内 `visibilitychange` 未触发则跳 H5），微信小程序场景优先使用 URL Link / URL Scheme 由服务端生成（微信开放能力接口），而非裸 `weixin://` 拼接。服务端动态路由只负责"选定第一个目标 + 决定是否需要中间页"。详见 6.2。

核心指标：跳达到位率（用户最终停留在购票页比例）、平均跳转层级数。

### 2.2 场景二：渠道归因与宣发效果量化

本系统对星演宣发体系最具增量价值的场景。每个宣发渠道（博主 A、抖音信息流、粉丝群 B、线下海报 C）使用独立短链接，链接绑定 `channel_id / campaign_id / promoter_id`。用户点击后：

1. 参数随跳转写入目标 URL query string；
2. 星演购票页接收后存入会话上下文，订单创建时写入归因字段；
3. 点击数据经 Kafka → ClickHouse 聚合后回传宣发数据平台，与订单数据 Join 生成"渠道 → 点击 → 转化"漏斗。

主办方据此获得"抖音渠道 12 万点击 / 转化率 3.2%；博主 A 8000 点击 / 6.1%"级别的决策数据。

**依赖约定**：归因闭环依赖目标购票页配合（接收并透传归因参数、落库订单归因字段），字段契约见附录 B。个人环境自建 **mock 购票页 + mock 宣发平台**等价实现（见第十一章风险 #1）。

### 2.3 场景三：粉丝裂变活动的追踪底座

为裂变活动（如"最热现场加热"）的每个参与用户生成专属短链（支持自定义短码，如 `xy.lk/jie-userA`），统计该链接的点击量与带来的新客。配套有效期与访问次数上限，防止被机器人刷量。

> 自定义短码需通过敏感词审核与保留字校验（见 9.3）。

### 2.4 场景四（降级为扩展方向）：电子票短链入口

初稿将"电子票核验安全入口"列为核心场景，本版**移出本期范围**（理由见 1.2 非目标）。作为扩展方向保留，且要求：核验链路必须支持服务端不可用时的离线兜底（如主链路 App 内离线二维码），短链入口仅作增强而非唯一路径。

---

## 三、总体架构

### 3.1 分层架构

```
┌─────────────────────────────────────────────────────────────┐
│                       接入层                                 │
│   Spring Cloud Gateway                                      │
│   路由 / 多维度限流(Sentinel) / 内部API鉴权 / 访问日志        │
│   多域名接入（域名池，抗封禁轮换，见 9.5）                    │
├─────────────────────────────────────────────────────────────┤
│                      应用服务层                              │
│  ┌───────────┐ ┌───────────┐ ┌───────────┐ ┌───────────┐   │
│  │ 短链生成   │ │ 跳转服务   │ │ 动态路由   │ │ 归因服务   │   │
│  │ Service    │ │ Service    │ │ Service    │ │ Service    │   │
│  └───────────┘ └───────────┘ └───────────┘ └───────────┘   │
│  ┌───────────┐ ┌───────────┐ ┌───────────┐                │
│  │ 统计服务   │ │ 风控防刷   │ │ 租户/配额   │                │
│  │ Service    │ │ Service    │ │ Service    │                │
│  └───────────┘ └───────────┘ └───────────┘                │
│  （同一 Spring Boot 应用逻辑模块起步；跳转服务独立部署，        │
│    与管理面隔离，见 3.3）                                    │
├─────────────────────────────────────────────────────────────┤
│                        数据层                                │
│  Redis Cluster   路由缓存 / 短码池 / 频控计数 / 布隆·Cuckoo   │
│  MySQL           链接元数据·租户·规则 (ShardingSphere)        │
│  Kafka           ClickEvent 异步管道 (at-least-once)        │
│  ClickHouse      点击明细 + 分钟级聚合，看板查询               │
├─────────────────────────────────────────────────────────────┤
│                       外部集成                               │
│  宣发数据平台(归因回传) │ 星演小程序/App(跳转目标)             │
│  微信开放能力(URL Link) │ 短信/推送平台 │ IP 地理库/代理库     │
└─────────────────────────────────────────────────────────────┘
```

### 3.2 技术选型

| 组件 | 方案 | 理由 |
|---|---|---|
| 语言/框架 | JDK 17 + Spring Boot 3 + Spring Cloud | 与 `nageoffer/shortlink` 生态一致，降低学习与招聘成本 |
| 注册/配置中心 | Nacos | 星演微服务体系标准件 |
| 缓存 | Redis Cluster | 跳转读密集（读写比约 100:1），Redis 承担 99%+ 读流量 |
| 消息队列 | Kafka | ClickEvent 异步解耦跳转与统计；峰值缓冲开票瞬间流量 |
| 分库分表 | ShardingSphere | 按 4.1 的分片策略水平扩展 |
| 限流熔断 | Sentinel | 体系标配；网关按 IP/短码/租户多维度限流 |
| OLAP | ClickHouse | MergeTree 时序聚合，支撑渠道看板 |
| 链路追踪 | SkyWalking / OpenTelemetry | 星演体系标配（新增，初稿缺失） |
| 前端看板 | Vue 3 + Vite + ECharts | 主办方轻量看板 `console-web`：链接列表、渠道漏斗、有效/疑似刷量双指标（v2.2 决定，不做管理后台全家桶）。**v2.14.0 收敛：不引 Element Plus**——三页的实质是"一张表 + 两张图 + 几个卡片"，而组件库面向完整后台场景，与本行"不做全家桶"的范围声明不符；同理不引 TypeScript 与 Pinia（三页各自取数、无跨页共享状态）。见 DEVELOPMENT_PLAN「M3-05…M3-08 的落地口径」第 9 条 |

### 3.3 单机部署拓扑（Docker Compose，常规个人 PC）

逻辑上仍坚持**数据面与管理面分离**：跳转服务（`/s/{code}`）独立进程部署、不依赖管理面写路径，管理面宕机不影响存量链接跳转——该原则在单机下依然成立，且可用 `docker stop` 直接验证，是核心架构表达点。

> **单机 ≠ 单实例**：宿主机只有一台，但实例数由资源预算决定、与机器数无关。因此**数据面默认就是多实例**（jump ×2 + Nginx upstream），否则无状态设计、负载均衡、滚动重启不中断、Pub/Sub 跨实例缓存失效广播（8.4）等核心设计点全部退化为纸面声明——这些恰是本项目的价值所在，单机环境一个都不该省。中间件默认单实例的实际原因是：同宿主主从共享同一块盘和同一电源，容灾收益为零、只剩内存开销；复制/故障转移的**语义**演示放入可选 profile。

`docker compose up -d` 一键拉起，宿主机建议 16G 内存（macOS Apple Silicon / Windows+WSL2 均可）：

| 容器 | 内存上限 | 说明 |
|---|---|---|
| MySQL 8 | 未设上限 | compose 里这一段没有 `mem_limit`，上限就是整台 VM；实测某次演练时它用掉 473MiB。分片以同实例两库 `xsl_00/xsl_01` 演示（见 4.1） |
| Redis 7 | 512M | 单实例；Cluster 能力以单机 + Lua 等价实现，键设计预留 hash tag 兼容跨槽约束 |
| Nacos standalone | 1G | 设计推演：compose 里没有这个服务，代码里也没有 Nacos 依赖，注册/配置在单机形态下就是 compose 静态服务名 |
| Kafka（KRaft，免 ZK） | 1G | 单 broker，topic 1 分区起步（扩容路径见 8.1-B） |
| ClickHouse | 2G | 单节点单副本 |
| gateway | 512M | compose `mem_limit: 512m` |
| app（管理面） | 640M | compose `mem_limit: 640m`；consumer 另占 512M（这一行表里没有，见下方合计） |
| **jump（数据面）×2** | 2×768M | `--scale jump=2`，Nginx upstream 轮询；验证无状态、滚动重启（逐个 kill 观察零中断）、Pub/Sub 多实例失效收敛。上限由 2×512M 提到 2×768M：压测中常驻 RSS 顶在 473–509MiB/512MiB，留的是 **OOM-kill 余量**而非性能（GC/内存两条线均已实测排除，见 8.1-A 第 1 条与 ITER-M2 §5） |
| mock 宣发平台（sl-mock） | 256M | M3-03 起是真模块：接收归因回传（HMAC 验签 + checksum + `batch_id` 幂等）与假订单接口，MySQL 独立库 `xsl_mock`；端口 8050 只在 compose 内网与 localhost 可达，**不挂 nginx 对外路由**（它是"外部平台"的等价物）。mock 购票页仍是 nginx 静态回显，不占容器（6.2） |
| console-web（Vue 看板） | 0（不占独立容器） | v2.14.0 落地形态确定：**不是新容器**，而是既有 nginx 静态托管 `sl-console-web/dist` + 同源反代。新开一个 `listen 8081` 的 server block（同 `server_name xy1.test`）：`/` → dist（`try_files … /index.html`）、`/api/v1/stats/` → consumer:8040，浏览器只跟一个 origin 说话所以不需要 CORS。**反代的是 consumer 的只读统计而不是管理面 API**（原计划写的是"同源反代管理面 API"，那句在 M3-05 定口径时改掉了，理由见 7.2）。**为什么是 8081 不是 80**：80 端口上 `xy*.test` 的 `/` 已经被 jump 占了（短码就在根路径），看板抢不到前缀。原计划的 128M 是"独立容器 + 内存预算"的写法，实际形态里没有那个进程，就不占那份预算（内存预算表按实际形态修正，见 DEVELOPMENT_PLAN 二-C 第 10 条） |
| Sentinel dashboard | 512M | 设计推演：compose 里没有这个 profile，也没有这个服务 |
| Prometheus + Grafana | 1G | 可选 profile（`--profile observability`），默认不起 |
| Redis 主从×3 + Sentinel | +1G | 设计推演：`--profile redis-ha` 在 compose 里没有定义，请求它不会有任何效果；单机形态只有一个 Redis 实例 |

compose 里写明上限的容器合计 6.9G（redis 512M、kafka 1G、clickhouse 2G、gateway 512M、admin 640M、jump 2×768M、consumer 512M、mock 256M），MySQL 与 nginx 没写上限，实际与 ClickHouse 争同一台 VM 的余量；observability 那两个容器默认不起。16G 宿主留安全余量；8G 机器走「极简模式」：去 Kafka/ClickHouse/Nacos，事件改 Redis Stream、统计落 MySQL 聚合表、配置走本地文件——核心链路完整保留，**jump 仍保持 ×2**（见 8.1-C，该模式的代码前置未做）。所有中间件只绑 127.0.0.1，无公网暴露面。

### 3.4 代码组织：单 monorepo ≠ 单体（v2.2 决定）

仓库组织与架构粒度是**正交的两个维度**：是否"微服务"由进程边界决定（独立部署、独立扩缩、网络通信），与代码放几个 git 仓库无关。本设计的形态：

- **仓库维度：单 monorepo**（Maven 多模块 + 一个前端模块；当前 reactor 是 6 个 Java 模块，`sl-console-web` 见下图标注）：

```
Xingyan-ShortLink-Platform/          # 实际仓库名（下图按 m1 收口时的真实布局，M3-03 时 sl-mock 已成模块）
├── sl-common/          # DTO、错误码、归因拼接、短码与雪花生成、准入校验、HMAC 签名、路由缓存契约
├── sl-gateway/         # Spring Cloud Gateway：HMAC 鉴权、时间戳窗口、nonce 防重放
├── sl-admin/           # 管理面：签发、短码池、准入白名单、outbox 补偿、缓存回写与失效广播
├── sl-jump/            # 数据面：纯 302 跳转 + 事件投递（Kafka/WAL），无状态 ×2 实例
├── sl-consumer/        # Kafka → ClickHouse 批量幂等写入 + 统计查询 + 归因回传（M3-03）
├── sl-mock/            # 扮演外部世界（M3-03 起进 reactor）：接收归因回传 + 假订单接口（M3-04），独立库 xsl_mock
├── sl-console-web/     # Vue 3 主办方看板：三页只读视图（M3-06 交付；不在 Maven reactor 里，构建走 `make web` = npm ci + vite build，产物 dist/ 不入库）
├── deploy/
│   ├── compose/        # docker-compose.yml、nginx 配置、MySQL/ClickHouse 初始化、overrides/、.env（不入库）
│   ├── docker/         # 应用镜像 Dockerfile（宿主 jar + JRE 一层）
│   └── maven/          # 构建用 settings 镜像配置
├── scripts/            # 一任务一验收脚本 accept-m1-NN.sh + build-images/demo/init-ch-user/rotate-mysql-password + lib-devenv
├── bench/              # 压测脚本、wrk lua、lib-bench.sh + reports/ 存档（1.3 口径凭证）
└── docs/               # DESIGN.md、DEVELOPMENT_PLAN.md、iterations/ITER-<M>.md + 模板
```

> 命名口径：模块目录 = Maven `artifactId` = Java 包末段（`sl-jump` ↔ `com.xingyan.shortlink.jump`），一一对应；
> 验收脚本按任务编号命名（`scripts/accept-m1-07.sh` ↔ 计划表 M1-07），压测产物按
> `YYYY-MM-DD-HHMM-m1-<任务>-<对象>[-<变体>].md` 命名，两者都保证"看名字就知道对应哪条验收项"。


- **部署维度：进程已拆分**（gateway / admin / jump×2 / consumer 各自独立进程与伸缩），即 **monorepo + 细粒度部署（分布式单体）**——不是传统单体，也不引入服务网格、每服务独立库等全套微服务装具。Nacos 仅做配置下发与注册发现。
- 单人开发下多仓只有版本联动摩擦、没有收益；模块间依赖方向由 Maven 强制（`sl-jump` 不得依赖 `sl-admin`），这条约束比仓库数量更能防架构腐化。面试口径："按微服务粒度部署、按 monorepo 管理"是 `nageoffer/shortlink`（单仓多服务）的同款形态。

---

## 四、数据模型设计

### 4.1 分片策略（修正初稿关键缺陷）

**初稿缺陷**：`short_link` 按 `tenant_id` 分片，但跳转查询按 `short_code` → 每次跳转需广播所有分片，读路径不可接受。

**修正方案：读写路径拆表 + 全局索引。**

| 表 | 分片键 | 服务路径 | 说明 |
|---|---|---|---|
| `link_route`（跳转路由表） | `short_code` 哈希 | 数据面跳转 | 只存跳转必需字段，`SELECT ... WHERE short_code=?` 精确路由单分片 |
| `short_link`（链接元数据表） | `tenant_id` 哈希 | 管理面 CRUD/看板 | 状态、配额、审计所需全字段 |
| `code_tenant_index`（全局索引表） | `short_code` 哈希 | 管理面反查 | `short_code → tenant_id`，供管理接口鉴权与两表关联 |

跳转链路平时只走 Redis，`link_route` 是回源表；两表写入通过本地事务表（outbox）+ 消息保证最终一致（见 8.4）。

> **个人环境落地**：读写拆表与分片键设计作为架构能力保留，实际以单 MySQL 实例建 `xsl_00`/`xsl_01` 两库、ShardingSphere 按 `short_code`/`tenant_id` 哈希路由（表结构完全一致），验证路由正确性（断点观察实际命中库）即可，无需真实 256 分片。

### 4.2 核心表结构

**short_link（链接元数据，MySQL，按 tenant_id 分片）**

| 字段 | 类型 | 说明 |
|---|---|---|
| id | bigint | 雪花 ID |
| short_code | varchar(12) | 短码，唯一索引（配合全局索引表） |
| origin_url | varchar(2048) | 原始长链接（入库前通过安全校验，见 9.2） |
| tenant_id | bigint | 租户 ID（= 演出项目/主办方） |
| channel_id | varchar(64) | 渠道标识 |
| campaign_id | varchar(64) | 宣发活动 ID |
| promoter_id | varchar(64) | 推广者/博主 ID |
| redirect_type | tinyint | 1-302 2-中间页(动态降级) ；**不支持 301**，理由见 5.2 |
| expire_time | datetime | 过期时间，NULL 为永久 |
| access_limit | int | 最大访问次数，NULL 不限 |
| status | tinyint | 0-正常 1-停用 2-封禁 3-待审核 |
| review_remark | varchar(256) | 审核备注 |
| create_time / update_time | datetime | |

**link_route（跳转路由表，MySQL，按 short_code 分片）**

| 字段 | 类型 | 说明 |
|---|---|---|
| short_code | varchar(12) | 主键 |
| route_json | json | 序列化路由配置：origin_url + 规则引用 + 有效期/次数上限 + status |
| version | bigint | 配置版本号，缓存一致性用（见 8.4） |
| update_time | datetime | |

**short_code_pool（预生成短码池，MySQL 登记 + Redis 分发）**

| 字段 | 类型 | 说明 |
|---|---|---|
| short_code | varchar(12) | 主键 |
| namespace | int | 池分片号 |
| status | tinyint | 0-空闲 1-已租用 2-已消耗 |
| lease_owner / lease_time | | 租约追踪，支持超时回收 |

**route_rule（动态路由规则，MySQL，随 short_link 同分片）**

| 字段 | 类型 | 说明 |
|---|---|---|
| id | bigint | 主键 |
| short_code | varchar(12) | 短码 |
| priority | int | 数字小者优先 |
| condition_type | varchar(32) | ua_container / device / geo_province / time_window |
| condition_op | varchar(16) | eq / in / gt / between（新增，条件需比较符） |
| condition_value | varchar(128) | 条件值 |
| target_url | varchar(2048) | 目标 URL |
| target_type | varchar(16) | h5 / app_scheme / wx_urllink / intermediate |

**tenant（租户表，不分片）**：`tenant_id, name, type(主办方/项目/内部), quota_links, quota_qps, status, api_key, api_key_status`。

**audit_log（操作审计，按 tenant_id 分片）**：谁在何时创建/停用/改路由/换域名，票务场景合规追溯必需（新增）。

**domain_pool（域名字典表，新增）**：`domain, status(可用/被举报/封禁), weight, switch_time`，支撑 9.5 抗封禁轮换。

**outbox（本地事务表，随 short_link 同分片键，v2.1.1 补入——4.1/8.4 一直引用但此前漏建条目）**：`id, aggregate_type, aggregate_id(=short_code), event_type, payload_json, status(待投递/已投递/失败), retry_count, create_time`；异步任务据此同步 `link_route.route_json` 与缓存失效。v2.11.0 起这个"异步任务"有了具体形态：sl-admin 的 `OutboxSyncService`（定时 + `POST /internal/outbox/replay` 手动触发同一轮逻辑），落地口径见 8.4。

> 规则存储双轨澄清：`route_rule`（行式，管理面唯一真源，支持逐条校验/冲突检查）在保存时编译为 `link_route.route_json`（文档式，数据面唯一读取源）；两者不一致时以重编译为准，outbox 事件驱动。

**ClickHouse 表**

`click_event`（明细，MergeTree，按 `toYYYYMM(click_time)` 分区、`click_time` 排序键）：

| 字段 | 类型 | 说明 |
|---|---|---|
| event_id | String | 幂等键（Kafka 重复消费去重，ReplacingMergeTree） |
| short_code | String | |
| click_id | String | **对账键**（M3-01 补）：值就是跳转 URL 上的 `xy_click_id`，也是订单回传时带回的那个串，所以「这笔订单来自哪一次点击」能按它 join。空串有两类含义且不可区分地共存：① M3-01 之前的历史行（那时有这个值从没进过消息体，不回填）；② 被频控拦下的点击（根本没有跳转目标，也就没有 URL 上的 click_id）——区分二者**从 v2.17.0 起读 `bitAnd(risk_flags, 1) = 1`**（旧的 `risk_score = 25` 判法在评分层上线后会误伤：分数从此不只由超频贡献，见 6.4） |
| click_time | DateTime | |
| ip_hash | String | 加盐 SHA-256，盐由部署侧注入且不落盘；轮换与 KMS 属生产要求，本机未做（见 9.6）。IP 取 nginx 覆盖写入的 `X-Real-IP`，不用客户端可伪造的 `X-Forwarded-For` 首元素（口径同 5.3 第 2 层，v2.3.0） |
| user_agent / referer | String | |
| device_type / os | String | 服务端 UA 解析（自维护特征表，见 6.2）。**取值词汇表**：`device_type` = 容器 key（`wechat`/`douyin`/`qq`/`weibo`/`alipay`/`unknown`），与 `route_rule` 的 `ua_container` 条件值**同一个字符串**；`os` = 设备大类 key（`ios`/`android`/`desktop`/`unknown`），与 `device` 条件值同源。列名与语义不完全对得上（`device_type` 装的是容器）是 M1 建表时就定下的事实——`click_stat_minute_mv` 里的 `countIf(device_type='wechat')` 与 M1-11 存档数据都按这个字面量在跑，改名要动 CH 迁移并让历史行的分类失效，所以本轮只固定取值、不改列名 |
| province / city | String | IP 地理库离线解析，不落明文 IP |
| channel_id / campaign_id / promoter_id | String | 冗余，聚合免 Join |
| utm_params | String(JSON) | |
| risk_score | UInt8 | 0-100 的**贡献分之和**，来自 `risk_rule` 命中的各条规则（5.3 第 3 层）。**只用于展示与排序，不参与任何分类判定**（v2.17.0 明确，理由见 6.4） |
| is_bot | UInt8 | 风控判定标记：`risk_score >= is-bot-threshold`（默认 40）时由 jump 同步置 1（5.3 第 3 层）。第 4 层的低频修正**已在 M4-10 定为「手工触发的 guarded mutation」**（`scripts/risk-backfill.sh`），自动修正链路留 P2，理由与解除条件见 5.3 |
| risk_flags | UInt8 | **事实位图**（v2.17.0，M4-02）：bit0=被频控拦下、bit1=UA 命中自动化/无头特征、bit2=Referer 缺失或异常、bit3=命中 IDC/代理 CIDR 段。分类一律读它，不读分数；多位可同时为真 |
| feature_version | LowCardinality(String) | 判定所依据的**快照版本号**（UA 特征表 + 已启用规则集合的合并短哈希，M4-05）。没有它，「改了特征」在数据上和「没改」长得一样 |

`click_stat_minute`（聚合，SummingMergeTree，`ORDER BY (tenant_id, campaign_id, channel_id, minute)`）：PV、UV（`uniqState` 近似）、bot_pv、分容器（微信/抖音/浏览器）PV。

### 4.3 Redis 键设计（新增，初稿散落）

| 键 | 内容 | TTL |
|---|---|---|
| `sl:r:{code}` | 路由配置 JSON（link_route.route_json） | 24h + rand(0,2h) 随机偏移防雪崩 |
| `sl:r:nx:{code}` | 空值标记（防穿透，布隆误判兜底） | 5min |
| `sl:pool:{ns}` | List，预生成短码池分片 | 常驻 |
| `sl:cnt:{code}` | 剩余可访问次数（Lua 原子扣减） | 常驻，与 DB 定期对账 |
| `sl:rl:{code}:{iphash}:{slot}` | 窗口频控计数（固定槽，槽长默认 60s、由 `window-seconds` 配；`slot` = epoch 秒 / 槽长。实现口径见 5.3 第 2 层） | 一个槽长 |
| `sl:bloom` | Cuckoo Filter（支持删除，见 5.2 步骤 1）——未实现：代码与脚本里都没有这个键；当前的穿透防线是 `sl:r:nx:` 空值标记（5min）+ L1 负缓存 | 常驻 |

---

## 五、核心流程设计

### 5.1 短链接生成流程

```
主办方/运营 → POST /api/v1/links（origin_url + channel_id + campaign_id + 可选自定义短码）
    ▼
生成服务：
    1. 鉴权：API Key → 租户身份；校验状态与配额（quota_links / 速率）
    2. origin_url 安全校验：https 强制、域名白名单/审核（见 9.2）
    3. 短码分配：
       - 自定义短码 → 保留字 + 敏感词 + 唯一性校验（SETNX）
       - 系统短码 → 从 Redis 池 `sl:pool:{ns}` LPOP 批量租用（每批 1000）
         池水位 < 20% 时后台异步补充（多实例用分布式锁防重复补充）
    4. 事务写入：short_link + link_route + code_tenant_index + outbox 消息
    5. 建立/失效 Redis 缓存；布隆过滤器 add
    6. 返回短链 https://{当前主域}/{code}
```

**短码方案**：Base62 编码，系统短码使用**不可预测混淆**（雪花 ID → XOR 随机掩码 → Base62，或池预生成随机码），防止枚举遍历（见 9.3）。7 位短码空间 62⁷ ≈ 3.5 万亿，容量无忧；真实约束是池的 Redis 内存（1 亿码约 5GB，按 namespace 分片）。

### 5.2 跳转流程（数据面核心）

```
用户点击 https://xy.lk/{code} → Gateway（IP 维度限流）
    ▼
跳转服务：
    1. Cuckoo Filter 检查短码是否存在（设计推演，未实现：没有 `sl:bloom` 键，也没有任何过滤器代码）
       - 不存在 → 302 统一 404 落地页；结束
         （当前形态里这一步由步骤 2 的三级读承担：未命中写 `sl:r:nx:` 空值标记，
           5 分钟内同一码不再回源；Cuckoo 支持删除、短码封禁可移除这一点是当初修正初稿的理由）
    2. 路由配置查询：Caffeine 本地缓存 → Redis `sl:r:{code}` → link_route 回源
       （回源命中写回 Redis，TTL 带随机偏移；未命中写空值标记）
    3. 有效性检查（只读、不消耗配额的部分）：status / expire_time
    4. 频控与风控（见 5.3；命中 → 429 + Retry-After，不发送真实跳转，也**不扣配额**，
       但事件仍记录并计入 risk_score）
       —— v2.3.0 把频控提到配额扣减之前：原序（先扣 access_limit 再频控）会让攻击者
       用高频请求在数秒内耗尽一条链接的配额，把限流变成"配额自耗开关"。
       仍排在存在性/状态检查之后：否则对随机码的探测会给每个猜测值都建一个 60s 频控键，
       攻击成本从"被拦下"变成"推高防守方内存"。
    5. 配额扣减：access_limit（Lua 原子扣减 `sl:cnt:{code}`，超限 → 410 或自定义落地页）
    6. 动态路由匹配（见 6.2）：
       - 命中简单规则（目标为 H5/浏览器直达）→ 步骤 8
       - 命中需客户端降级的目标（小程序/App Scheme）→ 返回中间页 HTML
    7. ClickEvent 投递 Kafka：异步发送 + 失败落本地磁盘重试队列（新增，见 6.3/8.3）
    8. 返回 302 Location = target_url + 归因参数
```

**为何只用 302、禁用 301（新增说明）**：301 被浏览器/CDN 长期缓存后，后续点击不再经过服务端，点击统计与防刷全部失效，且链接失效后无法服务端回收（缓存不受控）。牺牲少量重复点击流量换取数据完整性，是本场景的正确取舍。

**归因参数透传**：目标 URL query 追加 `channel_id / campaign_id / promoter_id / utm_* / xy_click_id`（点击级 ID，供订单精确 Join）。拼接规则：目标 URL 已有 query 用 `&` 续接；所有参数值 URL-encode；**只允许追加白名单参数，禁止覆盖目标 URL 原有参数**（防参数注入）。

### 5.3 防刷风控流程（四层过滤）

1. **网关层**：Sentinel 对 `/s/{code}` 按 IP 限流，默认 60 次/分钟；按租户可配。超限返回 429。
2. **Redis 窗口频控**：`(short_code, ip_hash)` 维度 Lua 原子 `INCR + 首次 EXPIRE`（单脚本执行，消除 inc/expire 竞态）。
   - **口径澄清（v2.3.0）**：这一层实现的是**固定窗口计数**（键里带槽位，槽长默认 60s、由 `xsl.jump.rate-limit.window-seconds` 配；阈值按一个槽计，所以改槽长会让 `rate_limit_per_minute` 不再等于"每分钟"），不是严格滑动窗口——初稿写"滑动"名不副实，现按实现改口径。代价是窗口边界最坏可放行约 2× 阈值；不做成滑动有两个具体理由：① 加权滑动要同时读"当前槽 + 上一槽"，多键 Lua 在 Redis Cluster 下要求两键同槽，与 8.1-B「键设计已预留无跨槽操作约束」的扩展承诺冲突（要做滑动必须同时给键加 hash tag，属另一轮改动）；② jump 是 ×2 实例，上一槽计数若走进程内缓存会因轮询被劈成两半而低估，若多读一次 Redis 则热路径上每次跳转多一个往返。
   - **IP 取值**：以 nginx **覆盖写入**的 `X-Real-IP`（= `$remote_addr`）为准，其次才取 `X-Forwarded-For` 的**末段**（nginx `$proxy_add_x_forwarded_for` 追加的那一跳），最后回落 `remoteAddr`。客户端自带的 XFF 首元素可任意伪造，不能作为频控维度（同一口径也用于 4.2 的 `ip_hash`）。
   - 命中后：返回 429 + `Retry-After`（到本槽结束的秒数），不发 302、不扣 `access_limit`（见 5.2 步骤 3）；被拦击**仍发 ClickEvent**，置 `risk_flags` 的 bit0（=「被频控拦下」这一事实的唯一来源）并累加 `rate_over` 那条规则的分（默认 +25，v2.17.0 起这个分值来自 `risk_rule` 表而不是常量）；`is_bot` 由第 3 层评分判定后写，本层不越权标注。
   - 降级：Redis 不可用时退化为进程内窗口计数（见 8.3），并以 `xsl_jump_rate_limit_total{mode="local"}` 与正常路径区分（实现里的标签是 `result=allow|block|error` + `mode=redis|local`，不是把降级塞进 result；本句此前写的是 `{result="degraded"}`，属文档与现实不符，M2-36 按实现改正）。
3. **行为评分（同步、轻量，v2.17.0 = M4 落地）**：判定依据是 **`xsl_base.risk_rule` 行式真源**（`rule_type / match_value / score / priority / enabled / remark`——**位不在表里**，由代码侧的 `RiskRuleType` 持有，否则库里能写出"同一个事实占两个位"这种读侧算错的状态；复用 6.2 规则双轨的「行式真源 + 编译快照」做法，避免硬编码）；jump 读的是编译快照（带 `feature_version`），不逐请求查库。四类事实位与默认分：bit0 `rate_over` +25（第 2 层置位）、bit1 `ua_headless` +20（无头/自动化串：HeadlessChrome、phantomjs、puppeteer、selenium、playwright、python-requests、okhttp、curl/、spider、bot）、bit2 `referer_absent` +20、bit3 `idc_cidr` +30（单机的等价物是一份可配 CIDR 表，不引 GeoIP）。`risk_score` = 命中规则的分之和（上限 100，UInt8 溢出在校验器里就挡住）；**`is_bot = risk_score >= 40`**。
   - **默认启用哪两条是有依据的**：`rate_over` 与 `ua_headless` 开，`referer_absent` 与 `idc_cidr` **默认关**。理由不是求稳：粉丝从 App 内点开常常没有 Referer，把「无 Referer」单独当 bot 证据在生产里会成片误伤；而本机所有测试流量同时命中它和 `curl/` 串，两条同开会让 `valid_pv` 恒为 0，看板失去可用数据。**一条规则默认开不开，看它在真实流量里的误伤率，不看它看起来像不像风控**。开它们是运维动作（改一行 `enabled`），而「分类真的由规则表驱动、不是硬编码」这件事由 `accept-m4-08.sh` 用「关掉/打开某条规则，那一位必须跟着变」来证明。
   - **改规则的入口是 `PUT /internal/risk/rules`**：整体替换语义与路由规则一致，任一条非法就整批 400 且库里一行不动；保存成功且内容确实变了才发一次 `xsl:risk:evict` 广播。它是全局字典、不按租户分，所以这组端点不要 `X-Tenant-Id`，也不对看板开放。
   - **本期只标记、不处置**：初稿那句「score >= 40 → 返回验证页/安全落地页」在 M4 **不做**。理由是验收：加一个核验页会把「评分判定是否正确」与「处置拦截是否正确」混入同一条断言，出错时难以区分环节。取而代之的是一条独立断言：**评分层的任何命中都不改变跳转结果**（302/200/429 的分布与关掉评分层时完全一致）。
4. **事后审计（异步）**：Consumer 侧二次判定修正 `is_bot`，看板输出「有效点击 / 疑似刷量」双指标。**M4-00 已把两条实现路径的代价量出来**（`bench/reports/2026-10-20-1105-m4-00-probe.md`）：① 直接改明细列的 `ALTER TABLE … UPDATE` 在 48,358,427 行 / 1.69 GiB 的表上**合计 953–1879 ms**（最大单 part 1102 ms），且读侧即时生效（排队期间读到的已是新值）；② 靠重插同键行修正也行得通，但**不带版本列的 ReplacingMergeTree 是「后写的赢」而不是「版本大的赢」**——实测先写 `(is_bot=1, ver=2)` 再写 `(is_bot=0, ver=1)` 时，`FINAL` 读到 0，较旧那份内容胜出。所以第 4 层的形态由 M4-10 按这两个数字定，倾向**低频、串行、幂等的 mutation 修正**，而不是每分钟一次的常态任务：每次 mutation 都要重写 part，跑成分钟级会把 IO 变成长期开销。模型化判定（UA 分布突变、点击-下单时间差聚类）仍在 P2。
   - **第 4 层的形态在 M4-10 定下来：本期只做"手工触发的定向修正"这一种最小形态，自动修正链路整体留 P2**。这不是回避，是三条代价与一条事实的比对结果——**本期没有"修正的数据来源"**：核验页明确不做（5.3 上面那条"只标记不处置"），模型判定在 P2，宣发平台也没有回传"这批是刷的"这类结论。三条路的代价分别是：
     - **A 旁路标记表** `click_bot_flag(event_id, is_bot, reason, flagged_at)`：不碰明细表引擎，但看板与回传每条查询多一次 join，而 M4-07/M4-08 刚把"明细 / 聚合表 / stats 接口 / 平台台账四处同一个数"定为验收要求——`is_bot` 一旦有两个真源，这句话就得改写成"看两张表哪张赢"，把已经可测的纪律换成要解释的优先级。
     - **B 明细表带版本列重建**：一次 48M 行 / 171 s 起的迁移 + 换排序键，而它买到的"重插修正"要等**带版本的修正写入**才有意义；本期一条都没有。M4-00 实测的"不带版本列时后写赢"确实是个隐患，但隐患成立的前提是"有并发修正者"，那也属于 P2。
     - **C 现状（选定）**：`scripts/risk-backfill.sh`——guarded（谓词里就写死 `bitAnd(risk_flags,1)=0`）、幂等（第二次跑待回填为 0 就根本不发 mutation）、手动触发，用 M4-00 量到的"一次全表 mutation 953–1879 ms 且读侧即时生效"这条性质。**第 4 层今天的全部形态就是它**：一次运维动作，不是一个常态任务。
     **解除条件（写进第十章 P2）**：当出现第一个真实的修正来源（人工复核入口 / 模型判定 / 宣发平台回传结论）时再来选 A 或 B，并按**写频**决定：常态每分钟级 → A（不重写 part 是硬要求）；一次性或大批 → 直接沿用 C 那条 guarded mutation（秒级、即时生效，数字已经在那）。选 B 的前提是并发修正者出现，否则只是给一次迁移找理由。

> 评分规则以可配置规则表落地（复用 route_rule 的条件模型思路），避免硬编码；MVP 只做第 1、2、3 层 + 第四层标记透传，模型判定放 P2。
>
> 实施进度（v2.3.0 起记，v2.17.0 M4-01 更新）：**第 2 层已落地**（M2-11：固定 60s 窗口 + 429 + 进程内降级）；**第 3 层已落地**（`risk_rule` + `ua_feature` 双轨、`risk_flags` 事实位、`is_bot` 阈值判定，M4-01…M4-05；出数侧按位换口径是 M4-07）；第 1 层的 Sentinel 网关限流未做（网关只承担 HMAC 与路由，频控整体由第 2 层负责——这是刻意的单机收敛，不是遗漏）；第 4 层的形态**已在 M4-10 定**：本期只保留「手工触发 + guarded + 幂等」那一条 mutation 路径（`scripts/risk-backfill.sh`），A 旁路标记表与 B 明细表带版本列重建都留 P2 并各带解除条件（见 5.3 第 4 层那一小节）；**模型化二次判定同样在 P2**。自 M2-11 起 `click_event.risk_score` 不再恒 0（超频贡献 +25 开始写入），`is_bot` 与 `risk_flags` 自 M4-02/M4-04 起有真值。DESIGN 第十章 M2 那句「bot 流量在双指标看板正确分类」由此**已达成**：M4-07 在已知形态的样本上量到 `bot_pv=5` 且四处（明细 / 聚合表 / stats 接口 / 平台台账）同一个数；此前 M3-09 备份清单里那个 48,513,041 pv 全 `bot_pv = 0` 的历史窗口不会回溯性变脏——**旧行的 `risk_flags`/`is_bot` 是 0，这是"那时没判过"而不是"那时判过且干净"**，所以历史数据不能拿来做 bot 结论（bit0 那一位例外，它由 `scripts/risk-backfill.sh` 按旧口径 `risk_score>=25` 回填过一行）。

---

## 六、关键模块设计

### 6.1 多租户与数据隔离

- 租户模型：`tenant_id` = 演出项目/主办方；主办方下辖多个项目共享配额。
- 隔离实现：`X-Api-Key` 经网关换出 `X-Tenant-Id`；管理面按租户的查询显式写 `tenant_id` 条件，按 `short_code` 先查 `code_tenant_index` 反查归属；字典表与配额对账那几条全局查询不带该条件（它们本身不分租户）。拦截器式自动注入未实现（DEVELOPMENT_PLAN 二 的粗项），漏写条件不会被自动补上；分片键选择见 4.1。
- 越权防护：所有按 `short_code` 的管理接口先经 `code_tenant_index` 反查归属并比对请求者身份。
- 配额：链接总数、生成速率、访问次数上限（防单租户挤占）三级配额，Redis 计数 + 定时对账。

### 6.2 动态路由引擎

**修正一处初稿的自相矛盾（M2-33）**：客户端二级降级那节原话说中间页"本身可缓存 CDN"。中间页里带着**这一次点击**的 `xy_click_id` 与归因参数（附录 B 的闭环要求购票页能拿到它们），一旦可缓存就会把 A 用户的 click_id 发给 B 用户——归因数据当场作废，且是静默作废。所以口径改为：**中间页一律 `Cache-Control: no-store`**，可缓存的只是它引用的静态资源（图标/样式）；CDN 那层收益本来就是"少一次 HTML 传输"，而我们付出的代价是归因链路，不划算。

**两级路由模型（修正初稿"302 完成唤起降级"的不可行描述）**：

- **服务端一级决策**：跳转服务读取编译进 `route_json.rules` 的**快照**（已按 priority 升序，首条匹配生效），不回查 `route_rule`；条件维度：UA 容器（wechat/douyin/qq）、device、geo_province、time_window。`route_rule` 是管理面的**行式真源**（逐条可校验、可查冲突），二者是"源→编译产物"的关系（见下"双轨"）。
- **客户端二级降级**：一级决策目标为 `app_scheme` 或小程序时，返回**中间页**（HTML，**不可缓存**，理由见本节开头那条修正）：
  - 微信容器 + 目标小程序：服务端调用微信开放接口生成 **URL Link / Scheme**（带 30 天有效期控制），中间页直接跳转；失败展示引导。
  - 抖音等容器 + App：中间页 JS `location.href = xingyan://...`，`setTimeout(2.5s)` 内未触发 `visibilitychange/pagehide` 则降级 `location.href = h5_url`；iOS 优先 **Universal Link**（无失败态、更可靠）。

`route_json.rules` 的实际形状（M2-31 落地形状；一行 = 一个条件维度 + 一个目标）：

```json
{"origin_url":"https://m.xingyan.com/item/123","version":3,"rules":[
  {"priority":10,"condition_type":"ua_container","condition_op":"eq","condition_value":"wechat",
   "target_type":"wx_urllink","target_url":"https://m.xingyan.com/item/123","scheme_url":"pages/ticket/detail?itemId=123","fallback_url":null},
  {"priority":20,"condition_type":"ua_container","condition_op":"eq","condition_value":"douyin",
   "target_type":"app_scheme","target_url":null,"scheme_url":"xingyan://item/detail?id=123","fallback_url":"https://m.xingyan.com/item/123"},
  {"priority":30,"condition_type":"time_window","condition_op":"between","condition_value":"[\"2026-09-20\",\"2026-09-30\"]",
   "target_type":"h5","target_url":"https://m.xingyan.com/shanghai/pre-sale","scheme_url":null,"fallback_url":null},
  {"priority":99,"condition_type":"default","condition_op":"any","condition_value":null,
   "target_type":"h5","target_url":"https://m.xingyan.com/item/123","scheme_url":null,"fallback_url":null}
]}
```

UA 解析库维护已知容器特征表（月度更新），未识别 UA 一律落到 default 规则（H5），保证新环境不误伤。

**实现口径（M2-30 写定，避免实现时不一致）**：

- **特征表自维护、可配置，不引第三方 UA 库**。单机个人项目里 yauaa/ua-parser 这类库带来的是"看起来权威"而不是"更准"：本项目只需要区分 5 个容器 + 2 类设备 + 未知。DESIGN 说的"月度更新"在单机的等价物就是**改配置不改代码**（特征表从 `application.yml` 加载）。代价如实写明：覆盖面窄于通用库，但"未识别一律 default"保证新容器只是不走高级规则，不会被完全阻断。**M4-05 把"改配置"再推进一步：改表无需重启**（见下面那条"行式真源与热更新"），yml 退成初值与兜底。
- **未知事实一律不匹配**（不是"匹配失败就报错"）：`geo_province` 在没有离线地理库之前恒为未知、`time_window` 只信服务端时钟，因此这两类条件在能力接入前永远走 default。这是能力边界而不是缺陷，写清楚免得被当成已实现。
- **`xsl.jump.mode` 必须是真开关**：`direct302`（回退形态）与 `dynamic` 各对应一个 `JumpResolver` 实现，由条件装配选择。此前这个配置只存在于注释里，等于"DESIGN 第十章承诺的回退开关"没有落地——一个不能通过改环境变量退回去的架构主张，是不成立的。
- **`wx_urllink` 是接口位 + 本地 mock provider，不接真实微信开放接口**：个人项目没有公众号凭据，也不该把外部 API 写进单机验收路径。`UrlLinkProvider` 接口留好（真实实现只要换一个 bean），本期实现返回可断言的本地 mock 链接。
- **中间页由 jump 返回 200 HTML**，不新增服务：302 之后没有 HTML 控制权，所以降级判断只能在服务端给出的这一页里做——这也是"301 被禁用"（5.2）的同一取舍的另一面。响应头是 **`Cache-Control: no-store`**（M2-33 改的，理由见本节开头那条修正）。
- **mock 购票页落地为 nginx 静态回显页**（`mock.ticketsales.test`），不建 Java 模块：它只需要回显 query/fragment 供 UA 重放断言与演示看效果；假订单接口与归因回传属 M3。
- **mock 购票页的回显机制与"可看点"的前提（M2-34）**：fragment **不会随请求上行**（浏览器只把 `#…` 留在本地），所以 nginx 侧回显 fragment 是做不到的事——页面用一小段 JS 读 `location.search` 与 `location.hash` 自己渲染。而 302 的终点是 `https://mock.ticketsales.test/…`（9.2 强制 https，不为了让演示省事就把它降级成 http），要真能在浏览器里点开需要两件事：宿主 `hosts` 里把 `mock.ticketsales.test` 指到 `127.0.0.1`，以及 nginx 在 443 上用**本地自签证书**应答（`make tls` 幂等生成到 `deploy/compose/tls/`，不入库；浏览器会警告，手动继续即可——这是本地演示，不是"证书已受信"的宣称）。缺了这两步，演示里看到的仍然是打不开，那句"302 终点可看"也就无法落实。

- **UA 特征表的落地形状（M2-32）**：特征表放在 `sl-jump` 的 `application.yml`（`xsl.jump.ua.containers[] = {key, tokens[]}` 与 `devices[]`，代码里不留第二份默认表），按声明顺序对 UA 小写串做**首个子串命中即定类**，全不中 → `unknown`；容器与设备是**两次独立判定**（微信里的 iPhone 同时给出 `wechat` + `ios`）。三条约束：① `key` 就是 `route_rule` 的条件值 **也是** `click_event.device_type/os` 的取值——一套词汇表，避免"规则命中微信但统计里叫别的名字"这种漂移；② `tokens` 才是 UA 里的实际串（微信 UA 里是 `micromessenger`、抖音除 `douyin` 外还要 `aweme`），所以"某容器换了 UA 标识"＝改配置；③ 但**新增一个类别**（看板多一列、规则多一个可选值）必须动 `UaContainer`/`UaDevice` 枚举，因为这三处共用词汇表——配置化它等于让三处各配一份。启动时校验 `key` 必须在枚举里，配错就直接起不来，而不是留一条永远匹配不上的静默规则。

- **UA 特征表的行式真源与热更新（M4-05）**：上面那句"配错就起不来"依赖一个前提——**特征是随进程启动读进来的**。特征迁进表以后这个前提没了（一天里改十次也不重启），所以校验必须换一个受力点，而不是取消。落地口径：
  - **真源是 `xsl_base.ua_feature`**（`dim` / `seq` / `feature_key` / `tokens`，`dim` 只有 `container` 与 `device` 两个值，一行 = 一个类别 + 它的候选串，按 `seq` 升序取首个子串命中）。`xsl.jump.ua.*` 那份 yml **不删**，退成两件事：进程启动时的**初值**（第一份能用的表，MySQL 还没起来也要能判），以及**词汇表校验的落点**（yml 写错照样起不来）。库里没有这张表或读不到时，jump 沿用上一份并打 `xsl_jump_ua_snapshot_total{result="stale"}`——**不允许出现"字典读取瞬时失败、全部流量判成 unknown"**，那等于把动态路由静默退回 default。
  - **校验受力点从"启动"搬到"保存"**：`PUT /internal/ua/features` 整批校验（`dim` 合法、`feature_key` 在对应枚举里、`tokens` 非空、`seq` 在范围内、每个 `dim` 至少一条），任一条非法整批 400 且库里一行不动。读侧还有一道：jump 编译时遇到认不出的 key **跳过并计数**（`xsl_jump_ua_feature_unusable_total`），因为库里可能躺着一条比当前枚举更老/更新的数据，而跳转不能因为字典脏了就崩。
  - **失效通知复用 `xsl:risk:evict`，载荷仍是常量 `reload`**。这不是把两类消息塞进一个通道（M4-03 特意避开的那件事）：那条通道的语义本来就是"判定依据变了，去重读字典"，两张表都属于它。订阅端不区分哪张表，各自重读自己那份——一次改动让规则与特征同时刷新，代价是多一次 MySQL 往返。
  - **新增一个类别仍然要动枚举**（`route_rule` 条件值、`click_event.device_type/os`、特征表三处共用词汇表，M2-32 那条不变）。可配置的是"哪个串算这类"，不是"有哪几类"。
  - **`feature_version` 的 `ua-` 段就是这份编译快照的短哈希**，所以"改了特征"在数据上留下痕迹：一条 SQL（`groupUniqArray(feature_version)`）就能看出某批点击各是哪版特征判的。M4-02 只把 `rs-` 段接进快照，`ua-` 段当时恒为同一个值——本次改动正是为消除这一恒定状态。

**双轨的落地口径（M2-31）**：
- **写路径只有一条**：`route_rule` 行（与 `short_link` 同一 `tenant_id` 分片轴、同一本地事务）→ 校验器 → 编译器（按 priority 升序）→ `link_route.route_json.rules` + Redis 快照。jump 的 `sharding.yaml` 里不声明 `route_rule`，数据面因此拿不到"回查真源"这条退路——这是 3.4 数据面/管理面部署分离原则的延续，也让"缓存与库里不一致"变成可直接判定的实现 bug 而不是运行时自愈问题。
- **一条规则只有一个条件维度**（`(condition_type, condition_op, condition_value)` 三元组 + 一个目标）。初稿示例里"上海 **且** 大促期内"那种同条 AND 组合**未实现**：要表达就写两条不同 priority 的规则近似，或等 `route_rule` 加列。这个收窄写在这里是为了让"通用三元组"不被误读成"已支持组合条件"。
- **算子按维度收窄**：枚举类（ua_container/device/geo_province）只接受 `eq|in`，`time_window` 只接受 `between`（值形如 `["2026-09-20","2026-09-30"]`），`default` 只接受 `any`；表注释里的 `gt` 不受理——这几类条件没有可比大小语义，留着只会让人以为能配出"号段之后生效"。`app_scheme` 的 `scheme_url` 同样禁 `http(s)`（那就是 h5 规则，混淆了中间页的降级判定）。
- **`PUT /links/{code}/rules` 是整体替换**：规则集合是有顺序语义的整体，逐条 patch 的合并语义容易让人配出一套自己也预测不了结果的规则集。空数组即清空；`rules` 为空时快照里写显式 `"rules": null`，与快照其余字段同口径（null 字段一律序列化出来、跳转侧按 key 读，由 `routeJsonContainsExplicitNulls` 用例约束），数据面按 `rulesOrEmpty()` 收口，M1 写的老快照（没有这个键）因此走同一条路径。
- **两处顺序约束**：规则校验在短码分配**之前**（非法规则不该占用 `sl:code:*` CLAIM 和池码）；`PATCH /links/{code}` 改元数据时必须把既有规则带进新快照重编译，否则"改了个过期时间"会静默清空规则——由 `patchMetadataDoesNotClearRules` 用例与 `accept-m1-06` 第 8 段约束。
- 版本递增与缓存回写沿用 `PATCH` 那条现路径（version+1 → 写 `link_route` → 回写 Redis）。**跨实例缓存失效仍是 Pub/Sub 缺位的那一项（M3）**：本期单机下靠 TTL + 冷重建收口，验收里 jump×2 的一致性以"重编译后两份快照同源"为准。

**一级决策的落地口径（M2-33）**：

- **匹配语义**：按 priority 升序取**首条命中**就出目标，不再往下看。各维度的判定方式是——`ua_container`/`device` 拿 `UaClassifier` 的 key 比 `eq`/`in`（`in` 的值是逗号分隔）；`geo_province` 在没有离线地理库之前**恒不匹配**（不是报错，见上面"未知事实一律不匹配"）；`time_window` 用 `between` 判日期区间、**含首尾**、以服务端时钟为准；`default` 恒真。全部不命中 → 没有目标 → 落 `origin_url`，这不算错误，也与"这条链接根本没规则"同形。
- **`unknown` 是被判出来的值，可以命中 `eq`**："只给认不出的流量展示引导页"是合法需求，所以不屏蔽它；但常规兜底仍应写 `default`（差别在于 `unknown` 只覆盖"扫过但没匹配上"，`default` 覆盖所有落空）。
- **四类 target 落到响应形态**：`h5` → 302 到 `target_url`（缺省则 `origin_url`）；`app_scheme` → 200 中间页，JS `location.href = scheme_url`，2.5s 内没有 `visibilitychange/pagehide` 就跳 `fallback_url`；`wx_urllink` → 200 中间页，服务端先向 `UrlLinkProvider` 取链接后自动跳，取不到就展示 `target_url` 引导；`intermediate` → 200 引导页，**不自动跳**，把落地地址做成按钮（用于"先说明再走"的场景，比如需要提示票种规则的场次）。
- **归因参数拼到每一个 H5 地址上，但不拼进 scheme**：`h5`/`intermediate` 的目标、中间页里的 `fallback_url` 与引导地址都走 5.2 的白名单拼接（同一次点击共用一个 `xy_click_id`，事件里的那个就是它）；`app_scheme` 的 `scheme://…` 原样下发——App deeplink 的归因是另一条链路（要 SDK 配合），本期 mock 不做，硬拼上去会让「归因已贯通」这一说法不成立。
- **中间页 `Cache-Control: no-store`，且串进 HTML/JS 的每个值都要转义两次**：URL 里带的 `utm_*` 是用户可控输入，拼进 `<script>` 的字符串常量时必须按 JS 字符串转义、拼进 `href` 时按 URL/HTML 转义（9.x 的同一条要求在这里最容易被"值是我们自己校验过的"带过去——校验过形状不等于内容安全）。
- **`xsl.jump.mode` 的开关落在目标决策这一层**，用 `@ConditionalOnProperty` 在 `JumpChain.chooseTarget()` 的两个实现 `Direct302Resolver` / `DynamicRouteResolver` 之间选（`direct302` / `dynamic`，默认 `dynamic`）；**不是**两个 `JumpResolver`：链路里"频控在配额之前、被拦仍发事件、冷重建播种"这些顺序是 M2-00/M2-11/M2-12 一轮轮修出来的，复制成两份实现等于埋下一份会漂移的副本。可证伪的性质保持不变——`XSL_JUMP_MODE=direct302` 时任何请求都不会返回 200 HTML（M2-35 的开关验证段就断言这一条）。
- **规则为空的链接在 `dynamic` 下与 `direct302` 逐字节同形**：`rules` 空 → `origin_url` → 302，Location 的构造路径完全不变。这是"新默认值不影响老链路"的验证方式，也是 `accept-m1-07` 不改一行仍应 15/15 的依据。
- **`UrlLinkProvider` 本期只有 mock 实现**：返回可断言的稳定串（`https://wxaurl.cn/xsl-mock/{path 的 sha1 前 8 位}`），真实实现（凭据 + 30 天有效期 + 频控重试）不在这期，接口位与降级路径先留好。

### 6.3 归因数据链路

1. **实时写入**：跳转服务 → Kafka topic `shortlink-click`（分区键 `short_code`，同链接事件保序）。发送失败进本地磁盘重试队列（WAL），不阻塞响应。
   M2-22 起分区数 1 → 4：并行消费的单位是分区，1 分区把 consumer 的追赶吞吐限制为单线程。
   扩容不改变正确性——producer 按 `short_code` 选分区，**同一链接的事件仍落在同一分区内保持有序**，跨链接之间本来就没有顺序语义；幂等仍由 `event_id` + ReplacingMergeTree 消化（第 2 点）。
   M2-21 起发送侧带攒批（`linger.ms=5`、`batch.size=64KB`、`compression.type=lz4`）：`send()` 是异步的，攒批发生在 sender 线程，**不给跳转加延迟**；请求路径上唯一可能被卡的点仍是缓冲区满时的 `max.block.ms`（保持 1000ms，超时即转 WAL）。
2. **异步聚合**：Consumer 批量拉取（`max.poll` + 手动提交 offset，at-least-once），按 `event_id` 幂等去重后写 ClickHouse `click_event`；分钟级物化到 `click_stat_minute`。
   M2-21/22 的批量口径：`max.poll.records` 500 → 5000、`listener.concurrency` = 分区数（4）、写入请求带 `async_insert=1&wait_for_async_insert=1&busy_timeout_ms=200`。
   **`wait_for_async_insert` 必须是 1**：提交 offset 的前提是"数据已落库"，若让 POST 先返回、服务端后台再刷盘，进程或容器重启后这段数据既不在 CH 也回不来（offset 已提交），1.3 的 0.0000% 丢失率就不成立。也就是说这里换的是 **part 数量与请求次数**，不换持久性语义。
3. **归因回传**：每 5 分钟按 `(campaign_id, channel_id, minute)` 聚合推送宣发数据平台 API；宣发平台以 `xy_click_id` 与订单归因字段 Join，生成"渠道→点击→转化"漏斗。回传带 `batch_id + 校验和`，平台侧幂等。
   v2.12.0 落点细化（M3-03）：发送端是 **sl-consumer** 的 `@Scheduled`（`xsl.push.interval-ms` 默认 300000、`lookback-minutes` 默认 6（**这个 6 是 M5-01 改的**，此前一直是 3，而 3 正是下面那条接缝缺陷的成因））——放 consumer 而不是 admin 是因为 **ClickHouse 只有 consumer 会读**（6.4 的面分离）。事实源取 **`click_event` 明细表 + `FINAL`** 现算，不取 `click_stat_minute`：聚合表没有 `valid_pv` 列，且它靠 `async_insert` + 后台合并，part 未合并时读它本身就有重复/缺失风险，而回传给外部平台的必须是最权威的那份数（代价是每轮扫一遍窗口明细，**耗时由 M3-03 实测给出，不可接受就换回聚合表并加列**）。一轮按 `tenant_id` 分组，一个租户一个 batch；`batch_id = xsl-{tenant}-{首桶}-{末桶}-{sha1(规范化 items) 前 10 位}`，`checksum = sha1(规范化 items)` 全串——**首末桶取 items 自身 minute 的 min/max，不是查询窗口**（窗口每轮右移，会把同内容重投算成新 id、幂等失效）；信封 `from/to` 只用于窗口校验。**id 里带内容 hash 是刻意的**：同一窗口的数会因迟到而变全，纯窗口 id 会把"更全的那一版"当重复丢掉。**失败不重试也不推进水位**（不新增任何持久化游标）：下一轮回看窗口内同批内容算出同一个 `batch_id` 重投，由接收端幂等吸收；**边界照实写：迟到超过回看窗口（默认 6 分钟）的点击不进回传**，转化率因此是偏保守的一侧。 **M5-01 补的窗口连续性口径（此前是缺陷，不是边界）**：回看窗口只写了「吸收迟到」，却没写它与推送间隔的关系——
`interval-ms=300000`（5 分钟）配 `lookback-minutes=3` 时，相邻两轮覆盖 `[t-3,t)` 与 `[t+2,t+5)`，
**分钟 `[t,t+2)` 从未进入任何窗口**，也就是 40% 的桶静默不回传。定死的口径是
**`lookback-minutes ≥ 间隔的分钟数 + 1`**（5 分钟 ⇒ 6），使窗口首尾相接且留一段重叠；失败轮不必另设水位，
理由就是本节上面那条已有的机制——`batch_id` 由内容决定、接收端按桶覆盖并幂等吸收，
**回看窗口本身就是恢复机制**，下一轮会重推同一分钟并被吸收。持久化水位属于「要扛住超过一个回看窗口的故障」时才需要的东西，列为 P2 并带解除条件。
**为什么现有验收没抓到**：`accept-m3-03.sh` 全程走手动触发接口，验的是「一轮推得对」，从没验「两轮之间无缝」——
接缝处的缺陷只有按时钟跑才算测到（与 ITER-M4 §4 那条「样本必须有区分力」同族）。
**M5-01 落地（2026-10-20）**：下限进代码——`AttributionPushService.effectiveLookback()` 保证
`lookback-minutes ≥ 间隔的分钟数 + 1`（配小了自动上调，并在启动日志留一行「回看下限」；60 分钟的上限撑不住小时级间隔，
那条**残余缺口**由同名单测 `capBitesAndLeavesAKnownHole` 固定记录而不是遗忘），`application.yml` 与 compose 的默认值**同时**改到 6
（只改一处不生效，见 M2-33 的教训）。验收是新写的 `scripts/accept-m5-01.sh`：跨 ≥3 轮真定时推送，基准取 ClickHouse 里
「有点击的分钟」这个事实，而不是脚本自己记的账——同一份窗口既用来判缺口又用来当基准，就永远测不出窗口本身错了。

### 6.4 统计服务

- 看板查询统一走 ClickHouse（明细抽样 + 聚合表），管理面 MySQL 不参与统计查询。
- 对外指标：PV/UV、有效点击、疑似刷量、分容器到达率、（Join 订单后）转化率。
- 与宣发数据平台的边界：本系统只负责**点击侧**事实数据与归因参数签发；转化侧口径由宣发平台定义，`xy_click_id` 为唯一对账键。
- **对账键 = `click_id`**（M3-01 落库）：点击明细、跳转 URL、订单回传三处用同一个串，「这笔订单来自哪一次点击」因此可以 join。两条边界写清：M3-01 之前的**历史行是空串**（那个值从来没进过消息体，不回填）；**被频控拦下的点击也是空串**（没有跳转目标就没有 click_id）。区分二者**v2.17.0 起读 `bitAnd(risk_flags, 1) = 1`**——旧的「用 `risk_score = 25` 区分」在评分层上线后不再唯一（分数还会被别的规则贡献），这条改法同时进 `recon-attribution.sh`。
- **对外四个量的口径固定**（v2.12.0 立，**v2.17.0 M4-01 重定：分类改读事实位，分数退出判定**）。`pv = count()`；`uv = uniqExact(ip_hash)`（明细侧精确去重，聚合表那条 `uniqState` 近似串留给看板）；**`blocked_pv = countIf(bitAnd(risk_flags, 1) = 1)`**（被频控拦下，看位不看分）；**`bot_pv = countIf(is_bot = 1)`**（评分判定为刷量）；**`valid_pv = countIf(is_bot = 0 AND bitAnd(risk_flags, 1 + 16) = 0)`**（既没被频控(bit0)或配额耗尽(bit4)拦下，也没被判 bot；bit4 由 M5-07 补入）。四者关系写清楚，免得有人拿它当恒等式核对：`pv = valid_pv + blocked_pv + bot_pv - countIf(bitAnd(risk_flags,1)=1 AND is_bot=1)`——**被拦下且同时被判 bot 的那部分会被 `blocked_pv` 与 `bot_pv` 各数一次**（一个讲「链路拦了它」，一个讲「评分认了它」，两件事都要能各自说清），所以 `blocked + bot + valid` 只会 `>= pv`、绝不 `< pv`，这条不等式本身进验收当一条断言。
   - **为什么必须现在改**（本期最容易出错的一处）：旧口径 `valid_pv = countIf(is_bot = 0 AND risk_score < 25)` 与 `blocked_pv = countIf(risk_score >= 25)` 都把 **25 这个数字**当作「被频控拦下」的代称，而它之所以等价，仅仅因为「超频是 `risk_score` 唯一的非 0 来源」（`JumpChain` 里那条常量的注释原话）。评分层一上线，UA 异常的 +20 也进同一个数：「超频 + UA 异常」得 45 分、「只 UA 异常」得 20 分——`>= 25` 会把前者算进被拦下、把后者排除在外，**看板与对账的口径在任何人都未宣布的情况下改变了含义**。而且 M3-05 那条 0 容差断言是「接口值 == 脚本自己实现的直查算式」，两边同时引用同一个错口径时它是绿的——**这处必须由文档固定，不能指望测试暴露它**（这是本项目第一次出现「测试与实现同时错、而且注定测不出来」的形态）。
   - `is_bot` 与 `risk_flags` **已交付**（M4-02/M4-04），`bot_pv` 第一次有非零真数是在 M4-07 的取证里：一批五击的 headless 样本在把 `ua_headless` 的分值调过阈值之后报出 `bot_pv=5`（明细、聚合表、看板接口、宣发平台台账四处同一个数，存档 `bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md`）。v2.12.0 那句「式子已经钉死、数值自然变对」现在要多看一眼：**式子确实不用改，但旧式子的含义会变**，所以这次是把式子换掉，而不是等数值自己变对。

  v2.14.0 看板取数口径细化（M3-05）：**四条 stats 接口全部从 `click_event` 明细 `FINAL` 现算，不读 `click_stat_minute`**。三个理由：① 聚合表**没有"被频控拦下"这一档**（它的列是 `pv/uv_state/bot_pv/wx_pv/douyin_pv/browser_pv`），而漏斗必须有第三档；② 聚合表靠 `async_insert` + 后台合并，part 未合并时读它本身有重复/缺失的不确定性，看板要能被人拿去和直查对上；③ M3-03 已经实测过明细窗口很便宜（10 分钟 5ms / 读 6,755 行）。**但那个实测的窗口是 10 分钟，看板默认窗口是 24h、还要能拉 7d——这两个尺寸没测过**，所以 M3-05 的验收必须实测 24h 与 7d 两个窗口的 `read_rows`/耗时并写进 ITER-M3 §3；**如果数字不可接受就换聚合表**，届时代价一并认（重建 MV 加 `blocked_pv` 列、触碰历史分区、`bot_pv` 那一档仍恒 0）。这是本项目第四次"由数字决定而不是先预防性优化"（前三次：M3-01 跳数索引、M3-03 的 `valid_pv` 列、M3-02 的 batch 大小）。

  **M3-05 实测结论（原始数字记在 ITER-M3 §3，凭证是那条测量输出）**：默认 24h 与 7d 档每条 **10–35ms**（同一形态的直查读 **6,841 行 / 575 KB / 10–22ms**），所以**明细 FINAL 够用，不给聚合表加列、不动 MV、不触碰历史分区**。但把窗口拉到 30d 就要读 **48,853,697 行、单条 3.0–4.5s**，而一页要跑两三条这样的查询——这不是看板可接受的响应体验。于是收口时把**窗口上限压到 8 天**（`xsl.stats.max-window-days:8`，超了直接 400 而不是慢慢等）：长窗口本来就有 `recon-attribution.sh` 那条离线路，看板只管"最近投放得怎么样"。**要放开这一限制的前提**是先给 `click_stat_minute` 加上 `blocked_pv` 并重建 MV（那是独立的一项改动，本轮明确不做）。
  另外照实写一句这台机器上的读数为什么 24h 与 7d 一样：本机近期数据稀疏，`read_rows` 是被 09-30～10-04 那几批压测历史撑起来的（同月分区、`PARTITION BY toYYYYMM`），所以**真实形态请按"窗口内行数"线性推演**，不要把 6,841 行当作 7 天窗口的必然读取量。
- **看板的第五个量**（v2.14.0 立，**v2.17.0 换判据**）：`blocked_pv` 从 `countIf(risk_score >= 25)` 改为 `countIf(bitAnd(risk_flags, 1) = 1)`，理由见上一条。阈值 `< 25 / >= 25` 这对门槛整体退役，改为「位」与「分」各管各的：位管分类、分管排序与展示。`valid_pv` 用的也是位，不再是分数的补集。
- **UV 在本期是精确值**：明细侧走 `uniqExact(ip_hash)`，所以 1.3 与附录 A 风险 #5 那句"±0.81% 误差"**不适用于看板页面**（那条近似串属于聚合表路径，本期没用它）。
- **窗口与粒度**：`from`/`to` 用点击侧墙上时钟（同 4.2 与 `03-mock-schema.sql` 那条约定），**左闭右开**，缺省最近 24h；`granularity` 取 `minute|hour|day`，不给就按区间长度自动（≤2h→分钟、≤7d→小时、更长→天）；响应里回显实际使用的窗口与粒度，验收脚本据此与直查对数。
- **转化那一档本期为空**：ClickHouse 里没有任何订单数据（假订单在 MySQL `xsl_mock.mock_order`），6.4 又定着"看板查询统一走 ClickHouse"，所以跨源现读被否掉——**宁可空着并注明"未接入"**，因为一旦两个源各有延迟与时钟，页面上的"转化率"会自己跳动，那种数字比空着更糟（解除条件见 DEVELOPMENT_PLAN 二-C 第 6 条与 ITER-M3 §6）。
- **端到端对账的判定式**（v2.12.0 补：10 那行出口标准只写了"< 2%"却没写算式，而"目标没写判定条件"这个项目已经踩过两次，ITER-M1/M2 各记过一笔）。两条各自给数字、**不合成一个总分**：
  ① **传输完整性**（验证 CH → 宣发平台这段链路，含迟到与幂等）＝「平台收到的 Σpv 与 ClickHouse 明细同窗口 pv 之差的绝对值」÷「明细 pv」，要求 < 2%；
  ② **归因可 join**（验证 `click_id` 这把键真的能用）＝「订单里能在明细表找到对应 `click_id` 的条数」÷「订单总数」，要求 ≥ 98%。
  基准一律取 **`click_event` 明细 FINAL**；`click_stat_minute` 聚合表与明细的差异**不混进这两个阈值**（async_insert 的未合并 part 会带来已知偏差，混进去就会掩盖真问题），它单独作为观测项记录。
  v2.13.0 补两条执行细节（M3-04）：① 的两侧必须取自**同一个已关闭的 `[from,to)` 分钟区间**——回传只推已关闭分钟（6.3-3），拿"现在"对"现在"会得到一个永远不为零的假差异；所以核对顺序是"点击 → 确认已落进明细 → 等分钟关闭 → 触发一轮回传 → 再比"。② 除了主组（全部引用真实 `click_id`，要求 ≥98%，实际应为 100%）还要**故意注入几条引用不存在 `click_id` 的订单**，断言对账报出的缺失条数恰好等于注入条数——只测主组的话，"100% 命中"可能只是因为两边取了同一个集合；负向样本才是该键确实生效的证据。落地成两份脚本：`scripts/recon-attribution.sh`（可反复跑的核对工具，T+1 也用它，按阈值给退出码）与 `scripts/accept-m3-04.sh`（铺数据 + 断言），不合并的理由是同一条工程纪律：对账是运维动作、验收是证据动作，生命周期不同。

收口时（2026-10-11，`accept-m3-04.sh` **78/78**：① 差异 **0.00%**、② 命中率 **100.00%**）补三条执行口径，都是"算错了不会被发现"的那类：① **两条判定式各自都要有负样本**——原计划只给 ② 配（注入引用不存在 `click_id` 的订单，报出的缺失必须恰好等于注入条数），① 也要一组：另起一批"只点击、不回传"的活动，差异必须报 **100.00% 而不是 `n/a`**，因为"两侧都没数"与"数丢光了"如果是同一个值，最坏的失败形态就会呈现为无害的那个；② **② 的窗口按订单自带的 `first_click_time` 切，不按 `create_time`**——前者与 `click_time`/`minute` 同属点击侧墙上时钟，后者是 mock 服务器的 UTC 时钟（见附录 B 与 `03-mock-schema.sql` 的"两把时钟"注释），用错会把整批正确订单算成找不到，报出一个纯假造的 100% 缺失；③ 核对工具的机器可读行（`RESULT …`）**一个字段一个值**，所以窗口写成 ISO 的 `T` 形式，人类可读的说明行才保留空格形式。阈值是给**生产**留的余量：本轮 0.00% 是 mock 闭环的性质（两端同机、时钟同源、幂等同代码），`<2%` 达成不等于链路无损。

---

## 七、接口设计（新增，初稿缺失）

### 7.1 数据面

| 接口 | 方法 | 说明 |
|---|---|---|
| `/s/{code}` | GET | 跳转入口（302 或中间页 HTML）；亦作根路径 `/{code}`，`/s/` 前缀用于网关规则清晰与域名共享时路由隔离 |

响应约定：302（正常跳转）/ 200+HTML（中间页）/ 410（过期超限，自定义落地页）/ 404（不存在）/ 429（限流）/ 200 验证页（风控命中）。

### 7.2 管理面（内部 REST，HMAC api_key 鉴权，前缀 `/api/v1`）

| 接口 | 方法 | 关键参数 |
|---|---|---|
| `POST /links` | 创建 | origin_url*, channel_id*, campaign_id*, short_code(可选), expire_time, access_limit, rules[] |
| `GET /links/{code}` | 详情 | — |
| `PATCH /links/{code}` | 更新 | expire_time / access_limit / status |
| `PUT /links/{code}/rules` | 全量替换路由规则 | rules[]（服务端校验 JSON schema + 目标域名白名单） |
| `GET /risk/rules` | 读行为评分规则（M4-03） | — |
| `PUT /risk/rules` | 全量替换评分规则，内容变了才触发失效广播 | rules[]：type/match_value/score/priority/enabled/remark |
| `GET /ua/features` | 读 UA 特征表（M4-05） | — |
| `PUT /ua/features` | 全量替换 UA 特征表，同样是内容变了才广播；key 越出词汇表整批 400 | features[]：dim/seq/key/tokens |
| `GET /stats/links/{code}` | 单链接统计 + 时间序列；响应**保留 `click_count` 字段**——`make demo` 与 `accept-m1-09.sh` 都在读它，改名或删掉就是契约破坏 | from,to,granularity=`minute\|hour\|day` |
| `GET /stats/tenants/{id}/links` | **链接列表**（准确说是"有点击的短码列表"，管理面台账字段不在这里，见 7.2） | from,to,limit,offset |
| `GET /stats/tenants/{id}/channels` | **渠道漏斗**：渠道 → 点击 →（有效／被频控拦下）三档 + 容器维度细分 | from,to |
| `GET /stats/tenants/{id}/timeseries` | **双指标页的走势**（有效／被拦／疑似刷量随时间的桶）。v2.14.1 补：这条不是漏写，是 M3-07 做页面时才发现渠道接口给不了时间桶——两者的 `GROUP BY` 轴不同 | from,to,granularity |
| `GET /stats/campaigns/{id}` | 活动趋势（v2.2 那行"活动漏斗"的落实；**转化那一档本期为空**，理由见 6.4 末与 DEVELOPMENT_PLAN 二-C 第 6 条） | from,to,granularity |
| `POST /internal/outbox/replay` | 内部：outbox 补偿 | —（运维触发，见下条可达性说明）；`?short_code=` 定点、`?includeDead=true` 才捞 `status=2` 的死信（M5-05） |
| `POST /internal/attribution/push` | 内部：手动跑一轮归因回传 | —（运维/验收触发，响应里带本轮取数耗时） |

创建/更新接口全部幂等化：支持 `Idempotency-Key` 请求头（Redis 24h），防止主办方重试产生重复链接。

**`/internal/**` 的可达性**：它们**刻意不在 `/api/` 前缀下**。网关只路由 `/api/**`，nginx 没有 `/internal` 这一前缀的 location（裸 `/{code}` 会把请求交给 jump，而 jump 没有这些路由），所以这些接口既不经租户 HMAC 也不从对外域名可达，只在 compose 网络内与各服务自己的直连端口上存在——"内部：运维触发"这句话由此变成拓扑事实而不是命名约定。住在这里的有 outbox 补偿、归因回传手动触发，以及两张全局字典（`/internal/risk/rules`、`/internal/ua/features`）：整体替换级的动作放进租户 key 可达的 `/api/`，等于让任一主办方改所有人的判定依据。它们跑的都是与定时任务同一份逻辑（outbox 那个带 `?short_code=xxx` 可只补一条链接：扫描按 `id` 升序，大批积压时新事件排在队尾，运维无法等待该延迟），而幂等性由各自的机制保证——8.4 的 version 条件写让重放只会补齐路由表与缓存、不可能写回旧值；归因回传则因为 `batch_id` 由内容决定，多跑一轮至多被对端判成重复。**因此不再为它们单独造一套凭据。** 回传那个的响应里带 `query_millis`：每轮扫明细到底多贵，就从这里读。

**`/api/v1/stats/**` 的可达性与边界（v2.14.0，M3-05 定口径时写下）**：看板是这条前缀的第一个真实消费者，所以需要先明确它到底对谁开放。
- **不经网关 HMAC**：nginx 把 `/api/v1/stats/` 直接反代到 consumer（`20-routes.conf`，v2.2 起就是这条路），而网关的签名过滤器只挂在 `/api/` 的管理面路径上。这是**既有事实**，不是本期新开的口子——本期只是第一次有个浏览器界面去用它。
- **因此浏览器里不放任何密钥**：那把 `api_key` 本身就是 HMAC 的 secret（`02-seed-tenant.sql`），进浏览器等于公开它——公开出去丢的是**写权限**（能签创建/改链接的请求）。同理**不做"看板专用 token"**：一把只挡"随便翻"的凭据进了浏览器还是明文，加它只会让人误以为隔离已经做了。真正的租户隔离等 9.4 的 key/secret 分离一起做。
- **代价照实写**：只读聚合数字对任何能访问入口的人是开放的，路径里换个租户号就能看到别的主办方的 `pv/uv/渠道` 分布。所以租户号**放在 URL 路径里**（`/stats/tenants/{id}/…`）而不是请求头——放头里容易被读成"有租户隔离"，放路径里等于把这件事摆在明面上，也让验收脚本能直接 curl 逐字段比对。这一条已进第十章风险表。
- **看板看不到管理面字段**：`origin_url`、`status`、`expire_time` 这些在 `short_link`（管理面、要 HMAC），所以"链接列表"这一页列的是**有点击的短码**及其统计，不是链接台账；页面标题直接写"点击统计列表"，不让主办方误以为那是台账。
- **数据源单一**：四条接口全部只读 ClickHouse（`click_event` 明细 `FINAL`，理由与"为什么不是聚合表"见 6.4 末），MySQL 与 `xsl_mock` 都不参与看板查询。

### 7.3 外部契约

- **星演购票页**：接收 query 中 `xy_click_id / channel_id / campaign_id / promoter_id / utm_*`，会话内保持，订单落库归因字段（字段清单附录 B）。
- **宣发数据平台**：回传 batch JSON `{batch_id, from, to, items:[{campaign_id, channel_id, minute, pv, uv, valid_pv, bot_pv}]}`，签名鉴权。
  v2.12.0 契约细化（M3-03，等价实现见 sl-mock）：① **一个 batch 只属于一个租户**：**信封带 `tenant_id`、`items` 里不带**——`items` 带租户等于给接收方一个可以越权的字段，而信封里那个要由接收端与"这把 key 属于哪个租户"对齐后才收（对不齐 401）；单机 mock 只配一把 key、一个租户，真实形态是每租户一把，这一条边界随 9.4 的 key/secret 分离一并补齐；② `from`/`to` 是分钟对齐的 ISO 串，`items` 按 `(campaign_id, channel_id, minute)` 升序（**顺序是 checksum 的一部分**，乱序会变出另一个 batch_id）；③ `checksum = sha1(规范化 items)`，接收端重算比对，不符直接 **400 拒收且台账不留值**；④ 鉴权复用 9.4 那套 HMAC 四头（`X-Api-Key/X-Timestamp/X-Nonce/X-Signature`，规范化串同 `HmacSigner`），但**接收端只做验签 + 时间戳窗口，不查 nonce 表**——`batch_id` 幂等已经把重复投递消化掉了，再养一份 nonce 状态没有收益；⑤ 同一 `batch_id` 重复到达 → 返回 200 且 `duplicated=true`，数值不重复计入、`times_received+1`；内容变了 → 新 `batch_id` → 按 `(campaign_id, channel_id, minute)` **覆盖更新**（这是迟到数据被吸收的正确姿势）。

---

## 八、非功能设计（新增，初稿缺失）

### 8.1 单机基线、极简模式与容量推演

**A. 个人 PC 实测基线（简历数据的合法来源）**

| 项 | 目标（16G 宿主、Docker 单机） | 测量方式 | 实测（2026-10-01 补跑，存档 `bench/reports/`） |
|---|---|---|---|
| 跳转吞吐 | ≥ 2000 QPS（缓存全命中路径）；**目标负载判定见 1.3 与本节第 4 条** | wrk `-t8 -c200 -d60s`，loopback；上限取并发曲线平顶档 | **达标且余量充足**：目标负载 ≥2000 QPS 早在 c=4 就满足（改前 3,810–5,002 QPS，M2-22 后 c=4 到 **6,697–8,483 QPS**）。chain-live 平顶上限 **12,185 → 18,193 QPS（M2-21/22 批量化，+49%）**，事件链停摆时 24,525 QPS（M1-11 段）作参照。上限目标的 ≥20k **未达成（差 9%）**，剩余瓶颈已移到数据面（见第 4 条）。存档：`bench/reports/2026-10-03-1955-m2-00-jump-loadcurve.md`（改后）、`-1839-`（改前）、`2026-10-01-1336-m1-11-kafka.md` |
| 跳转延迟 | P99 < 50ms | 同上 `--latency`；判定改在**目标负载**上做（M2-00，见 1.3） | **达标（判定负载＝目标负载）**：M2-00 并发曲线在 c=4/8/16（5,002／6,439／6,459 QPS）P99 = **21.08／23.76／37.74ms**（`2026-10-03-1414-m2-00-jump-loadcurve.md`）；c=32 起越线（116ms，饱和段）。M1-11 当年在 200 连接判未达标（52.59／57.64／74.16ms）属口径混用；其并发敏感度曲线仍有效：16/50/100 连接 P99 = 61.03/10.50/**30.71ms**，拐点≈100 连接、该处 19,284 QPS（`2026-10-01-1353-m1-11-jump-sensitivity.md`） |
| Kafka 投递 | ≥ 1 万 events/s 不丢 | 生产者 burst → 查 consumer lag → 追赶清零 | 生产 **24,544 events/s**（M1-11）→ M2-21/22 批量化后 **22,413／24,426／24,734 events/s**（并发 1/2/4 三档）；追赶 **33,469 → 41,223 events/s**（改前同场基线 29,578，+39%；并行度 2→4 只再涨 1.3%，收益已饱和）；对账生产数=CH 落库数，**三档丢失率全部 0.0000%** |
| ClickHouse 聚合 | 千万级明细秒级聚合 | 物化视图 + 基准 SQL 脚本 | 跑在**真实积累**的 16,595,224 行明细上：渠道聚合 37ms、小时×设备 70ms、推广人+uniqExact 78ms、`count() FINAL` 21ms、MV `sum+uniqMerge` 18ms、单码 `FINAL` 18ms → 达标；另测写入 1,059,322 rows/s（1M 行 / 944ms，含 MV 同步聚合） |
| 频控 Lua | ≥ 3 万次/s（**目标原先没写连接数/流水线口径**，故三档同报，见本节第 6 条） | redis-benchmark 自定义脚本：容器内 loopback 跑 jump 运行时加载的同一份 `sl-jump/src/main/resources/lua/rate_limit_window.lua` | 单连接不流水线 **27,803/s**（avg 0.034ms、p99 0.095ms）——比 3 万低 7%；10 连接 **166,852/s**、50 连接 **211,894/s**——超目标 5.6–7.1 倍。结论按"能不能撑住跳转"回答：jump 端到端上限 ~13.8k QPS 由两实例分摊，单连接口径就有 2× 余量，**脚本不是瓶颈**；`bench/reports/2026-10-03-1652-m2-14-ratelimit-lua.md` |
| 短码生成 | ≥ 1000 TPS，无重复码 | JMeter 并发创建 + 唯一性断言 | **未达标**：16 并发 ×2000 次 = **396 TPS**（另一次 541 TPS），p99 91.6ms（目标 <20ms）；**唯一性通过（2000 码 0 重复）**。工具口径=python 逐请求 HMAC（wrk 的 Lua 无 HMAC 原语，如实记录而非谎称 wrk） |

压测注意：压测脚本与服务同机抢 CPU，数字按保守口径报告；ClickEvent 分两段测（先关 consumer 测堆积，再开 consumer 测追赶）；每轮压测输出存档进仓库 `bench/`，作为可追溯凭证。

实测进度（2026-10-01 补跑，2026-10-03 M2-00 修正口径、M2-14 补频控基线）：上表六项**全部有实测存档**——五项达标（跳转吞吐、跳转延迟、Kafka、ClickHouse、频控 Lua），一项未达标（签发，且已证明是压测客户端自身上限）。六条必须一起读的限制说明：

1. **拐点与尾部归因**：200 连接把跳转推过拐点，P99 落入排队时延；已用对照实验证伪"GC 是主因"——`-XX:+UseG1GC -XX:MaxGCPauseMillis=20` + 768M 的变体 P99 为 57.93/57.63ms，与默认 SerialGC 同档（存档 `2026-10-01-1348-m1-11-jump-g1.md`），故 **GC 维持 SerialGC 不改**；jump 的 `mem_limit` 后由 512m 提到 768m，理由是常驻 RSS 长期贴顶带来的 OOM-kill 风险，**不是性能决定**（ITER-M2 §5）。
2. **宿主内存会污染跨天对比**：M2-00 复测时宿主 16G 仅剩约 100MiB 空闲、compressor 约 6G，同参数曲线吞吐比 M1-11 低 2–3 倍——所以报告头部新增了 `env_snapshot`，绝对值不再跨天直接比较。
3. **资源上限是被测口径的一部分**：jump 容器 RSS 实测顶在 502–509MiB/512MiB，ClickHouse 在 2GiB 上限下批量插入 10M 行会触发 `Code: 241 Memory limit exceeded`——这两条都是**如实记录**而非绕过（分块 100k 行/批后写入吞吐测得 1.06M rows/s）。
4. **容量上限的归属：改前测得、改后复测，结论已被这次改动改变（这正是当初归因的价值）**：M2-00 用逐容器 CPU（`bench/run-jump-attribution.sh`）测得负载中 ClickHouse ≈1.9 核、nginx ≈1.4 核、jump ≈1.3 核×2、kafka ≈0.6 核，且停掉 consumer（CH 不再写入）后同一入口从 ~7k 跳到 24,525 QPS ⇒ 当时的上限确实在 ClickHouse 写入/合并。M2-21/22 据此做批量化后复测：ClickHouse 1.32→**0.43 核**、kafka 0.60→0.38、consumer 0.25→0.11，VM 内合计 10.4→**5.3 核**，chain-live 上限 12,185→**18,193 QPS** ⇒ **事件链已不再是瓶颈，上限回到数据面自身（jump ≈1.4 核×2 + nginx ≈1.3 核）**。下一根杠杆因此是数据面（每请求两次 Redis 往返合成一次、nginx worker/连接），不是继续压 CH（见 ITER-M2 §6）。
5. **签发链路需要独立复测**：396–541 TPS 的波动来自客户端（python + 逐请求签名）与服务侧未分离，M2 要换 JMeter/预签名脚本重测后再谈优化结论。
6. **频控 Lua 这一行的目标本来是不完整的**：「≥3 万次/s」没写连接数与是否流水线，而同一份脚本单连接不流水线测得 2.78 万/s（差目标 7%）、10 连接起 16.7 万+/s（超 5.6 倍）——**达不达标完全取决于那个没写出来的条件**。这与 M2-00 在跳转延迟行上犯的错同构（那条漏写"判定负载"，这条漏写"判定并发"），所以三档全部报出来、判定按"能不能撑住跳转"给，并把"目标必须自带判定条件"写进 `bench/README` 的口径约定。

**B. 企业级容量推演（设计能力，不作实测）**

目标形态：日常 5000 万点击/日，开票峰值 ≈ 5 万 QPS（峰值/均值 10）。水平扩展路径中**第一步（jump 多实例 + LB）已在单机默认拓扑实测**（3.3），多机化只是给同一拓扑加宿主；后续：Redis 单机 → Cluster（键设计已预留无跨槽操作约束，见 4.3）；MySQL 两库 → ShardingSphere 扩 N 库（分片算法单机两库已验证，加宿主即扩）；Kafka 1 分区 → 24 分区；ClickHouse 单机 → 2 分片×2 副本。每步只改配置与拓扑不改代码——扩展路径本身就是架构正确性的证明点，且其中可单机证伪的部分全部已证。

**C. 极简模式（8G 内存机器）**

去 Kafka / ClickHouse / Nacos：ClickEvent 改 Redis Stream + 批量落 MySQL 月分表聚合，统计 SQL 直查 MySQL，注册发现退化为 compose 静态地址。核心链路（池方案、跳转、动态路由、频控防刷、多租户）完整保留。恢复为完整栈要改的是 `ClickEventProducer` 与 `RouteRepository` 本身及其引用点——当前没有端口/适配器接口，「换个实现」这一步的代码前置未做。

### 8.2 性能设计

- 跳转链路目标见 1.3。关键路径操作只有：本地缓存/Redis GET + Lua 频控 + Kafka 异步 send，全程无同步磁盘 IO、无同步 RPC。
- Caffeine 本地缓存 TTL 30s + `version` 号失效：牺牲 30s 内的配置实时性换取 Redis 故障时的存活能力。

### 8.3 可靠性与降级预案（全部可在单机实测）

| 故障 | 表现 | 预案 | 验证方式与实测（2026-10-15，`scripts/drill-8-3.sh` **36/36**，存档 `bench/reports/2026-10-15-1501-m3-drill-8-3.md`） |
|---|---|---|---|
| Redis 挂 | 每击变慢约 13 倍，可用性不掉 | Caffeine 兜住热码 + link_route 直读（冷码回源）+ 频控退化为进程内计数 | R 段：停 16s、**零 5xx**。冷码三次全 **302** 且 `xsl_jump_route_lookup_total{level="db"}` 两实例各 +1——"直读"这半条预案第一次真的被走到（热码全被本地缓存接住，根本不碰 DB，所以断言必须挂在冷码上：第一版挂在热码上量到 0→0，那是没必要回源而不是没回源）。`xsl_jump_rate_limit_total{mode="local"}` 两实例各 +14。代价量出来了：**每击 44ms → 560ms**（同一循环、同一条码），因为每一击都要先等 Redis 调用失败才回落。恢复 7s；**订阅恢复 12s**，之后跨实例封禁仍是 0ms 改口 |
| Kafka 挂 | 事件积压 | 本地 WAL 队列暂存（磁盘 4h 余量），恢复后重放；跳转不受影响 | K 段：停 19s，窗口内 **348 击 → `xsl_jump_clickevent_total{result="wal"}` +348 → 两实例 WAL 文件 348 行 → 恢复后明细恰 348 行**，两端都精确对上（不重不丢），排空后 WAL 残留 0 行、**lag 归零**，跳转零 5xx；Kafka 回 healthy 12s、重放+入库 15s。先行版是 `accept-m1-09.sh` 的 pause/resume 那条 |
| MySQL 挂 | 新码不可生成；**缓存未命中的冷码给 404**（M5-02 之前是 504：热路径挂满 Hikari 默认 30s，由 nginx 先于数据库返回 504（每跳 `proxy_read_timeout 5s`、`proxy_next_upstream_tries 2`，合计 10s）） | 数据面两级兜底：`sharding.yaml` 内层池 `connectionTimeoutMilliseconds=1000` + 外层 `spring.datasource.hikari.connection-timeout=1000` + 驱动 `connectTimeout=2000/socketTimeout=1500`，且 `RouteRepository` 回源失败**按未命中处理、不写空值标记、不进 L1**；管理面**快速失败**（v2.16.0 改掉原写的"熔断"，实测没有熔断器，见下注）；热码靠 Redis + 本地缓存存活；短码池本地 LRU 只读消费 | M 段（M5-02 复跑 **10/10**，脚本里是 M1…M10，存档 `bench/reports/2026-10-21-0059-m3-drill-8-3.md`）：热码 194/194 全 302、零 5xx；`POST /links` 500 + `SL-5000` 且不回 `short_code`（本轮 0s 就回来；上一次排练同一处耗满 30s，取决于池子当时是排队还是立刻拿不到）；同一时刻 stats 五条仍 200（CH 独立）；**冷码 404、1.046s**（新断言 M7/M8，此前量到的是 504）；停机期间 `sl:r:nx:{code}` **保持为空**（M9：写了就把 1 秒故障缓存成 5 分钟的 404）且 `xsl_jump_route_lookup_total{level="error"}` 5→6（M10：降级不是静默的）；MySQL 回 healthy **11s** 后新建与冷码**各自第一次就成功**（M5/M6——这两条改之前就是绿的，留着是因为"快速失败"的新口径不许把恢复也弄坏）。3.3 那句"管理面宕机不影响存量链接跳转"靠的就是这三条 |
| ClickHouse 挂 | 看板停更 | Kafka 堆积不丢，恢复后追赶；不影响跳转 | C 段：① 五条 stats 接口全 **503**，响应是错误信封 `code=SL-5000` 而**不是** 200 + 空数据（M3-05 把 400/503 分开就是为这一刻；`StatsBackendException` 那条分支此前从未被测过，本轮第一次被测到）；② 跳转零 5xx，`xsl_consumer_ch_posts_total{result="fail"}` +27 且**不提交 offset** ⇒ 恢复后 **517/517 一行不少**、追赶 19s、CH 回 healthy 6s（M2-21 那个 `wait_for_async_insert=1` 的现证） |
| 容器自己结束（应用面**与状态面**，M5-03 把状态面补进来） | 单点中断；状态面那五个此前是"应用回来了、数据库没回来" | 应用容器 `restart: always`；**mysql/redis/kafka/clickhouse/nginx 补 `unless-stopped`**（选它而不是 always：人为停过的东西在守护进程重启后不该被后台唤醒——演练、备份、轮换口令期间它就是该停着）；jump ×2 + LB，与管理进程互不影响 | J 段（M5-03 复跑 **5/5**，脚本里是 J1…J5，存档 `bench/reports/2026-10-21-0140-m3-drill-8-3.md`）：**J-b 用 SIGTERM 让容器内 PID 1 自己退出** → `RestartCount 0→1`、**19s 自动回 healthy**、期间 275 击零 5xx、两实例回到轮询且**不需要 nginx reload**；**J-a `docker kill`** → 20s 后仍停在 `exited`（策略不覆盖人为停止），得手工 `docker start`（15s）。状态面同口径由 `scripts/accept-m5-03.sh` **16/16** 量：MySQL 自愈 `RestartCount 1→2`、5s 回来、11s healthy，自愈前后 11 张表行数逐张相等（数据在卷上），nginx 1s 回来、12s healthy、入口没留 502，`docker stop` 的 Redis 25s 内**确实没**自己回来（S5，这是语义不是缺陷）。先行版是 `accept-m1-10.sh` 的滚动重启段 |
| 数据丢失 | — | 每日 cron：mysqldump + ClickHouse BACKUP 至本地第二磁盘/移动介质 | `make backup`（**16s**：mysqldump 三库 504 KB gz + CH `BACKUP TABLE click_event, click_stat_minute` 共 **1.7 G**，落 `deploy/backup/<ts>/`，不入库；备份前后各取一次行数并要求相等，否则清单不唯一、直接停住）→ `make restore-verify`（**27s**）：MySQL dump 灌进**一次性容器**（数据目录 tmpfs、不发布端口、`--rm`），**16 张表逐表行数与清单精确相等**（36,607 行）；CH 备份 `docker cp` 回 allowed_path 后 `RESTORE … AS xsl.*_vfy` 建**影子表**，明细行数落回备份前后区间（48,360,237）、聚合表**六项指标**各落回区间，比完立刻 DROP——`live-untouched` 那条断言就是"没碰现有数据"的证据 |

v2.15.0 把这张表从"写在文档里的预案"变成"有一条脚本能重跑的表"，v2.16.0 跑完并把每格填上数字。以下问题只有真去演练才会暴露，记录在这里而不是埋在脚本注释里：

- **`restart: always` 管的是"进程自己死了"，不管"你把它停了"**。Docker 对 `docker stop`/`docker kill` 的容器标记为人为停止、不再自愈。所以这一行的预案只对崩溃/OOM 成立；反过来，做故障演练时 `docker stop` 才是正确的工具（它停了就真的停着），而"演练完把它起来"是要在收尾里写明的动作（脚本的复位段就是这么做的）。
- **`kill -9 1` 打不进容器内的 PID 1**（M5-03 实测，mysql/nginx/jump 三个容器一致）。namespaced init 只收"它自己装了 handler 的信号"，SIGKILL 的默认动作是终止 ⇒ 被内核丢掉，`docker exec` 里那条命令返回 0 却什么都没发生。**因此"崩溃注入"要用 SIGTERM**（mysqld/nginx/JVM 都装了 SIGTERM handler，收到就自己退出），并且断言 `RestartCount` 真的增加——否则测的是一个从未退出的容器。这条同时是对 8.3 此前那行 J-b 的**更正**：v2.16.0 记的"容器内 PID 1 被 `kill -9` 之后 19s 自动回 healthy"，量的其实是 J-a 手工 start 之后一直健康的容器；换成 SIGTERM 并加上 RestartCount 断言之后，19s 这个数恰好没变，但这次是真实的自愈。
- **状态面此前一条重启策略都没有**（评审 F15）。六个应用容器一直是 `always`，而 mysql/redis/kafka/clickhouse/nginx 一个都没写——于是宿主机或 Docker 守护进程重启之后应用回来了、数据库没回来，应用对着死库空转，"修好它"这件事一直由下一次 `make up` 附带完成，所以从没被当成缺陷。它也没被任何验收抓到：所有脚本都在"栈已经是活的"这个前提上跑。
- **管理面没有熔断器**。MySQL 挂时 `POST /links` 一定失败得可见，但**快慢不稳**：本轮 0s 返回 500，同一条断言在上一次排练里耗满 30s 才由客户端超时放弃（那时 Hikari 正在排队等连接）。把它做成真正的"熔断"需要显式的短路与超时预算，属 P2。
- **连接池有内外两层，只压一层不算压住**（M5-02 实测）。外层是 Boot 的 `spring.datasource.hikari`（借的是 ShardingSphere 的**逻辑**连接），内层是 `sharding.yaml` 里 ds0/ds1 各自的 Hikari（借的才是真 MySQL 连接）。日志里两种报文都在：`HikariPool-1 - Connection … ShardingSphereConnection marked as broken` 是外层，`HikariPool-3/4 - Connection is not available, request timed out after 1005ms` 是内层。两层都压到 1000ms 之后，**停机形态**（`docker stop`，端口拒连）的冷码稳定在 1.05s 给 404。
- **冻结形态（`docker pause`：TCP 还连着、只是不回包）仍存在一条 10s 的长尾延迟**。同一份探测连打 6 次量到 `10.0s、10.0s、1.02s、1.05s、1.04s、1.03s`——前两次先由 nginx 的 `proxy_read_timeout` 截断成 504，之后稳定在 1s 档。未消解的假设是这条长尾与**字典刷新在 `synchronized` 里读 MySQL**（M5-06）同源：冻结时刷新线程持锁等驱动，同批请求线程全排在监视器上。**M5-06 做完要用同一组探测复跑一次**——长尾消失则归因成立，不消失就把这条改回"另有原因"。（演练手法记一句：这条形态**不能**用 `docker network disconnect` 制造，它会连带丢掉 compose 的服务别名，实测 `mysql` 这个 DNS 名从此解析不出来，使环境呈现为"恢复不了"。）
- **SummingMergeTree 的行数不是稳定量**，所以聚合表的读回验证比的是**指标**（`sum(pv)/sum(bot_pv)/sum(wx_pv)/sum(douyin_pv)/sum(browser_pv)/uniq(uv_state)`）而不是行数：同键行被合并折叠时行数会掉（实测 387 → 384）而指标恒定——恰好看板读的就是这些指标。影子表落地后先 `SYSTEM STOP MERGES`，否则一边合并一边数，读到的还是别的数。
- **"Redis 挂时跳转不能停"这句只覆盖运行期，不覆盖启动那一刻**（v2.18.0，M4-05 部署时暴露）。失效订阅是以 Spring bean 形式启动的（`routeEvictContainer`/`riskEvictContainer`），`docker compose up` 重建容器时若 Redis 主机名恰好解析不到，bean 启动失败会**否决整个应用上下文**，jump 直接起不来（实测：第一次 `make up` 因 `xsl-jump-1-1` unhealthy 退出，重跑一次即两台 healthy）。M3-09 那条 R 段量的是"已经起来的实例遇到 Redis 停机"，两者不是同一个时点，所以那一行的零 5xx 不能拿来印证这句话。**这一句在 M4-07 的 redeploy 里第二次复现**，并且看清了恢复方式：它会自愈（`RestartCount=1`，约 40s 后两台 healthy——JVM 启动失败退出属于"进程自己死了"，正落在 `restart: always` 的覆盖范围里），但 `make up` 的 `--wait` 会先以非零退出，所以脚本化流程不能把这次退出读成"部署坏了"。**本项未随本轮一并修改**：要让启动也扛住，要么给 listener 容器设容错启动、要么把 Redis 连接失败降级成"订阅晚点再挂"，而这两种改法都要把 8.3 这张表整张重跑一遍才算有证据——留到 M4-08 之后统一决定（ITER-M4 §6 的待办里带解除条件）。

两个执行细节也留在这里：**① 顺序**——影响面从小到大（kill 一个 jump → CH → Kafka → Redis → MySQL → 备份读回）；Redis 停过之后 jump 的订阅要 **12s**（历史量 12–18s）才回来，所以依赖广播的断言必须排在"探测到两实例都收得到"之后，否则拿到的是假回归（本轮 R5 先探测、R6 才断言）。**② 平手规则**——`domain_pool` 里三个域 `weight` 相同，选域必须按 `status=0 → weight DESC → domain ASC` 排死，否则"切到哪个域"是随机事件、没法断言（见 9.5）。

原企业级预案（多可用区 GSLB 切流、微信封域域名池轮换）保留为 9.5 的设计推演，机制本身用本地多域名模拟验证。

### 8.4 一致性与幂等（新增）

- **元数据 → 路由表**：`short_link`、`link_route` 同库同分片键不同时，采用事务内写主表 + outbox 表，异步同步路由表 + 失效缓存；`version` 单调递增，缓存回写用 Lua `version 比较` 防旧值覆盖新值。
  v2.11.0 落点细化（M3-02）：同步器是 **sl-admin** 里的 `@Scheduled` 任务（默认 5s 一轮、每轮 ≤500 行、按 `id` 升序；`xsl.outbox-sync.*` 可调），状态机 `0 待投递 → 1 已投递`，抛异常则留在 0 并 `retry_count++`，超阈值（默认 10）置 `2 失败` 并**停止自动重试**——一条坏 payload 不应每轮都占用一次批次容量。"异步同步路由表"落到两条**条件写**上：`UPDATE link_route SET route_json=?, version=? WHERE short_code=? AND version<?`；0 行受影响时要分辨两种情形——这一行**不存在**（补插，并一并补上同批失败的归属索引行 `code_tenant_index`：只补路由会得到一条"跳转能 302、管理面按码查归属却 404"的链接）还是**已有更高 version**（置 1 即"被更新的事件取代"，重试无意义）。缓存这一侧写的是**当时最权威的那一份**：前两种情形用事件里的快照，被取代时用表里那份更高的去修缓存。反过来说就是任何情况下都不拿旧事件覆盖缓存——否则会得到"路由表 v5、缓存 v4"，跳转要等缓存 24h 过期才回到 v5（这条由活体测试发现，见 ITER-M3 §4）。而**只有真的写动了缓存才发广播**：重放历史积压时绝大多数事件一行都不用改，为它们各发一条通知只会让两个 jump 实例无谓地清一遍本地缓存。由此得到一条要拿去测的性质：**重放整张 outbox 是安全的**，老事件只会把路由表与缓存补齐，不可能把任何一侧写回旧值。
v2.24.0 补死信那一项（M5-05，评审 F3）：置 `2 失败` 的原意是"别再每轮占用批次额度"，但它同时关掉了**唯一的人工补救入口**——
relay 与 `POST /internal/outbox/replay` 都只扫 `status=0`，于是指标上 `xsl_outbox_backlog{status="2"}` 有数、系统里没动作，
运维只剩"直接改库"这一条路，而手工 `UPDATE link_route` 恰恰绕过了本节整套 version 条件写，比跑一次重放危险得多。
现在补偿入口多一个**必须由人点名**的开关：`?includeDead=true`（或 `make outbox-resurrect`）才把 `status=2` 一起扫，
定时任务永远是 false——死信之所以是死信，是因为上一次跑到它就失败，自动捞回来会让一条坏 payload 重新占满整批额度。
安全性沿用上面那条性质（应用仍是 `WHERE version<?`，被更高版本取代的死信只会算 superseded）；
成功即置 1（`markDelivered` 的 WHERE 带上"这一行被扫出来时的状态"而不是写死 0，否则死信重放成功了还停在 2，
台账与指标互相矛盾），失败由 `markFailure` 原样退回 2。
- **缓存失效广播**：配置变更后 Redis Pub/Sub 通知各实例清 Caffeine（接受 30s 收敛窗口，紧急封禁走 `version` 强校验通道立即失效）。jump 默认 ×2 实例，跨实例收敛时间在单机即可实测（改配置 → 两实例分别命中新值的时差）。
  v2.11.0 落点细化（M3-02）：通道 `xsl:route:evict`，载荷就是短码字符串（订阅方只做一件事，不必传 JSON）；发布点在管理面每次写完 `link_route` 与缓存之后（**直写路径与同步器路径都发**），jump×2 各起一个订阅容器、收到即 `invalidate(code)` 清 L1。广播**不进正确性链路**：Redis 重启或订阅瞬断会丢消息，此时由 L1 的 30s TTL 自愈；"立即失效"成立的前提是上面那两条条件写先把 `link_route` 与 L2 改对，广播只负责让两个实例把本地那层扔掉。停机后订阅回来的时间本机已量过五次：**停 5s 再起 ≤5s、停 25s 再起约 12–18s**；M3-09 演练里又量到 **2s / 4s / 12s 各一次，以及一次 30s 内没回来**（连续两次快速停起 Redis 之后）。离散度比当初那句「12–18s」大得多，所以这条时间被做成**闸门而不是判据**：探测窗给到 60s，量到的真实秒数记进存档，两个实例同步恢复（v2.12.0 补，M3-03 回归时发现）——这段窗口里发出的广播确实会丢，所以 `accept-m3-02` 的 A 段现在先做一次"两个实例都收得到探测消息"的前置断言再开始计时，否则那个窗口会被误判为一次产品回归。收敛时间做成 `scripts/accept-m3-02.sh` 的实测项（断言"两实例都在 2s 内命中新值"——只有 30s TTL 的旧实现下这条必红，所以它自带对照）。
- **access_limit 计数**：Redis Lua 扣减为权威，每分钟对账回写 MySQL 快照；Redis 灾难重建以快照 + 保守缓冲恢复（宁可少放不可超放）。
  v2.3.0 落点细化：快照列在 **`link_route`**（`access_used` / `access_used_at`，与 `short_code` 同分片轴，jump 本就读这张表）而不是 `short_link`（按 `tenant_id` 分片，jump 的 ShardingSphere 配置里没有该表）；对账任务放**管理面 sl-admin** 的 `@Scheduled`（它已有 MySQL 写权与 Redis 读，数据面继续保持"只写 Redis、不写业务表"）；jump 只在 `sl:cnt:{code}` 缺失这一条冷路径上读快照并以其为初值 seed，重建公式 `剩余 = access_limit − 快照已用 − 保守缓冲`。快照独立成列、不进 `route_json`，因此不触碰缓存 `version` 语义（否则每分钟一次的写会让 L1/L2 缓存反复失效）。
- **事件幂等**：`event_id`（点击级 UUID）+ ClickHouse ReplacingMergeTree 去重，Kafka at-least-once。

### 8.5 可观测性（新增）

- Metrics：跳转 QPS/延迟分位/缓存命中率/频控拦截数/bot 比例/池水位/outbox 积压/Kafka lag/评分命中分布，Prometheus + Grafana（compose 可选 profile，见 3.3）；告警以 cron 脚本查PromQL 阈值等价实现（单机无 Alertmanager 必要）。核心 5 项：跳转错误率、命中率 < 97%、Kafka lag、池水位 < 20%、WAL 积压。
- **数据面现有指标（M2-36 按实现核对，命名即验收口径）**：`xsl_jump_requests_total{outcome}`、`xsl_jump_route_lookup_total{level=local|redis|db|miss|error}`（`error` 由 M5-02 加：回源失败按未命中降级，没有这一位就和"这条链接真的不存在"混成同一个数）、`xsl_jump_rate_limit_total{result,mode}`、`xsl_jump_access_counter_total{result=rebuild|degraded_allow}`、`xsl_jump_clickevent_total{result=sent|wal|build_error}`、`xsl_jump_wal_replayed_total`/`xsl_jump_wal_replay_failed_total`/`xsl_jump_wal_backlog_bytes`、`xsl_jump_route_target_total{kind=h5|app_scheme|wx_urllink|intermediate}`（M2-33，一级决策命中分布）、`xsl_jump_route_rule_unusable_total{type}`（命中了但目标残缺/时间窗串形不对——这类"静默跳过"必须可数）、`xsl_jump_route_evict_total`（M3-02，收到多少次缓存失效广播：它是"亚秒收敛"到底有没有在跑的旁证，与 `accept-m3-02` 的时差实测对照看）；管理面 `xsl_quota_reconcile_total`、`xsl_outbox_sync_total{result=applied|inserted|superseded|failed}`、`xsl_outbox_backlog{status=0|2}`（积压行数，即 8.5 开头那句"outbox 积压"指标的具体落点）、`xsl_outbox_backlog_age_seconds`（最老待投递事件的年龄——行数不涨但年龄持续涨，说明同一批事件在反复失败）；缓存这一侧 `xsl_route_cache_write_total{result=written|kept}`（`kept`=被 version 守卫挡下、因而**没有**发广播）与 `xsl_route_evict_total{result=sent|error}`（广播发送成/败，见 8.4 那句"写动了才广播"），归因回传 `xsl_push_total{result=sent|duplicated|rejected|skipped|error}`（一轮一租户一条：2xx 且新计入=sent、幂等吸收=duplicated、对端明说拒收（校验和/签名/身份不符）=rejected、**本机决定不推=skipped**、送不到=error。后两者必须分开：seed 里有 1002/1003 两个租户，把"这个部署不推它"混进 rejected，每轮都会冒假信号、真拒收反而被淹）、`xsl_push_items_total`（推出去的桶行数）、`xsl_push_seconds`（取数 + 投递耗时，M3-03 那个"明细聚合到底多贵"的实测就来自它，另有手动触发接口直接回 `query_millis`）；mock 宣发平台侧 `xsl_mock_batch_total{result=accepted|duplicated|rejected_checksum|rejected_batch_id|rejected_window|rejected_signature|rejected_tenant|rejected_json}`（对端拒收要能分开看是**哪一种**拒收——全挤在一个 rejected 里就失去了定位价值）；mock 订单侧 `xsl_mock_order_total{result=created|duplicated|rejected_validation}`（`duplicated` 就是「同一 `order_id` 重复提交被吸收」——对账分母可不可信看它；`rejected_validation` 是缺 `order_id`/缺 `click_id` 那种 400，单独一个值才能看出"有人在乱投"而不是"链路坏了"，M3-04）；管理面选域一侧 `xsl_domain_pool_total{result=pool|fallback|empty_pool|disabled}`（M3-10：**静默退回兜底域名会让"封禁切换"看起来生效了其实没有**，所以这一项必须可数；`empty_pool`（一个可用域都没有）与 `fallback`（读不到池子）还要分开，两者的处置动作完全不同），看板这一侧 `xsl_stats_query_total{endpoint,result}` 与 `xsl_stats_seconds{endpoint,window}`（v2.14.0，M3-05：四条只读接口各自一条，`result=ok|bad_request|backend_error`，`window` 打 `minute|hour|day` 标签）——6.4 那句"24h/7d 两个窗口到底多贵"的实测就从这里读（配 histogram 桶才有 P95 可谈，单个 Timer 只有均值和最大值）。**失败也要计数**：ClickHouse 挂了如果与"没人访问"在指标上呈现同一形态，那条 503 就只能靠日志定位；消费者 `xsl_consumer_ch_posts_total{result}`/`xsl_consumer_ch_rows_total`/`xsl_consumer_ch_post_seconds`。**照 M3-02 那条规矩：这里写下的每一个指标名都要被验收脚本读到过一次**，否则那行只是待办——按这条核对，下面这组在代码里有埋点、在验收脚本里一次都没被读到：`xsl_jump_access_counter_total`、`xsl_jump_wal_replayed_total`、`xsl_jump_wal_replay_failed_total`、`xsl_jump_wal_backlog_bytes`（只有 `bench/run-kafka-bench.sh` 读）、`xsl_jump_route_target_total`、`xsl_jump_route_rule_unusable_total`、`xsl_outbox_backlog_age_seconds`、`xsl_push_total`、`xsl_push_items_total`、`xsl_consumer_ch_rows_total`、`xsl_consumer_ch_post_seconds`；把它们接进断言与采集属第二波（与 F17 一起排）。降级形态的那几个标签现在由 `scripts/drill-8-3.sh` 读到（`xsl_jump_rate_limit_total{mode="local"}` 频控退化、`xsl_jump_route_lookup_total{level="db"}` 冷码回源、`xsl_jump_clickevent_total{result="wal"}` WAL 兜底、`xsl_consumer_ch_posts_total{result="fail"}` 写不进 ClickHouse 且不提交 offset）——这四个值平时在正常流量下永远是 0，只有把容器停下来才有人读它们。
> **M4 新增（v2.17.0，命名即验收口径）**：数据面 `xsl_jump_risk_score_total{reason}`（四类 `reason=rate_over|ua_headless|referer_absent|idc_cidr` 各命中多少次——**必须按 reason 分开**，四个数挤进一个计数器就看不出「哪条规则在误伤」，而那正是默认关掉两条规则所需要的证据）、`xsl_jump_is_bot_total{result=bot|clean}`、`xsl_jump_risk_snapshot_total{result=fresh|stale|empty|contended}`（jump 侧读到的规则快照是新/旧/一条都没启用；`contended` 由 M5-06 加：**刷新正被别的线程占着，这一击直接拿旧快照走人**——它和 `stale`（读库失败沿用上一份）必须分开计，前者是设计、后者是故障；少了它，"延迟没起来"与"根本没触发刷新"在指标上同形。这一位**在构造时就注册**——值通常为 0 也要在 `/actuator/prometheus` 上读得到，惰性注册会让"从没发生过"与"根本没埋点"同形；而它读到 0 恰好就是本轮的实测结论：短路发生在 `snapshot()` 的 TTL 判断处，能走到 tryLock 的窗口是微秒级，所以评审那句"其余请求整批排在监视器上"没有发生。由 `accept-m5-06.sh` 读到；口径承接 M3-10 那条 `xsl_domain_pool_total`：**静默退回默认值会掩盖规则未生效的事实**）；管理面 `xsl_risk_rule_total{result=applied|rejected|noop}`，数据面 `xsl_jump_risk_rule_unusable_total{type}`（认不出的 rule_type 被跳过的次数，与下面特征表那一族同一个来路）。
> **M4-05 特征表这一族（v2.18.0，与规则那一族同形，各自独立计数——两张表挤在同一组指标上就看不出「到底是字典读不到还是特征读不到」）**：数据面 `xsl_jump_ua_snapshot_total{result=fresh|stale|empty|invalid|contended}`（`contended` 与规则那一族同义（M5-06）；`stale`=读库失败沿用上一份；`empty`=某个维度一行都不剩、于是**整份沿用**旧的，这条是"半张表比旧表糟"那条决定的痕迹；`invalid`=编译不出合法分类器，理论上不该出现，出现就是库里有 yml 从未见过的那种行）；`xsl_jump_ua_feature_unusable_total{dim}`（认不出的 key 被跳过的次数——**跳过必须可数**，否则"这一类流量全变 unknown"与"运营就是没量"在指标上同形）；管理面 `xsl_ua_feature_total{result=applied|noop|rejected}`（`rejected` 是整批校验没过、库里一行未动；`noop` 是内容没变因此**没有**广播）。沿用 M3-02 那条「每个指标名都要被验收脚本读到过一次」的规矩（由 `accept-m4-08.sh` 负责）。
> **M5-00 补充一条事实：「被读到」不等于「被采集」。** Prometheus/Grafana 挂在 `profiles: ["observability"]` 后面，
> 而 `make up` 从不传 `--profile` ⇒ **默认运行时什么都不存**；上表这些指标今天只服务于「验收脚本当场 curl 一下」，
> 不服务于「故障发生三天后回看定责」。旧承诺里那句「告警用 cron 脚本查 PromQL 等价实现」也没有对应脚本存在。
> 把它变成真的属于 M5 第二波（F17）；本节列名与断言方式不变，只是不再将其描述为持续运行。
- Tracing：`trace_id` 随事件消息走（内部日志贯通用），**不落 ClickHouse**；对账用的对外键是 `click_id`（= URL 上的 `xy_click_id`），M3-01 起进明细表。刻意只落一列：`trace_id` 没有对外语义，落库等于多养一份没人查的口径。
- 日志：数据面采样日志（1%）+ 风控命中全量；跳转路径**不打印完整 origin_url 与明文 IP**（脱敏）。

---

## 九、安全设计（新增，初稿重大缺口）

### 9.1 威胁模型概览

| 威胁 | 面 | 缓解 |
|---|---|---|
| 开放重定向 / 钓鱼链接借势 | 生成 API | 域名白名单 + 人工审核队列（见 9.2） |
| 短码枚举遍历 | 跳转 | 不可预测短码（9.3）+ 频控风控（5.3） |
| 主办方账号被盗批量发恶意链 | 生成 API | Key 轮换、IP 绑定（可选）、发链速率限制、事后 audit_log 追溯 + 一键冻结域名 |
| 参数注入篡改目标 URL | 跳转拼接 | query 白名单 + URL-encode + 禁覆盖原有参数（5.2） |
| 刷量污染归因 | 数据 | 四层防刷 + 双指标看板（5.3） |
| **看板只读统计无需凭据即可访问**（v2.14.0，M3-05 定口径时写明） | 数据 | 承认这条边界而不是回避它：`/api/v1/stats/**` 不经网关 HMAC（7.2），任何能访问入口的人都能读到 `pv/uv/渠道` 这类**聚合数字**。收敛办法是让看板接口**只出聚合值、不出 `origin_url`/状态/过期这些管理面字段**，浏览器内不放任何密钥、也不做看板专用 token（理由见前文看板可达性与边界一节）。真正的租户隔离等 9.4 的 key/secret 分离一起做 |
| 域名被平台封禁 | 运营 | 域名池 + 监控切换（9.5） |

### 9.2 链接准入

- `origin_url` 强制 https（星演域内目标），或命中主办方备案域名白名单；白名单外进入人工审核（status=3）。
- 校验在**创建时**执行并绑定域名：跳转时不再动态解析 URL，杜绝跳转时 SSRF/重定向链漂移。
- 路由规则中的 target_url 同样受白名单约束。

### 9.3 短码安全

- 系统短码：池内码由 CSPRNG 生成（非顺序），杜绝雪花 ID 直接 Base62 的可预测性（修正初稿隐含问题）。
- 自定义短码：保留字表（`api/admin/s/health/...`）+ 敏感词过滤 + 唯一性 `SETNX`；长度 3–12。

### 9.4 认证与鉴权

- 管理 API：租户 API Key（HMAC 签名请求）或星演 SSO JWT；Gateway 统一验签后转发。
- 内部接口在生产用 mTLS / 网络 ACL；单机以「**只绑 127.0.0.1** + compose 内部网络」等价收敛——**这一句从 M5-04 起才成为事实**（此前它与实际不符：`3307/6380/9094/8123/9000/8020/8022/8030/8040/8050/8110` 全部发布在 0.0.0.0，Redis 还没有 `requirepass`，同网段读到 Redis 就等于读到 `sl:tenant:api`——HMAC key→租户的映射，也就是全部管理面身份。评审指出、逐条核实、本轮改掉，见 `docs/reviews/2026-10-20-m5-architecture-review.md`）。现在的形状：入口三兄弟（80/443/8081）保持对外，其余 11 个宿主端口只绑回环；Redis 起 `--requirepass`。验收是 `scripts/accept-m5-04.sh`（**13/13**，本项目**第一条安全类负向断言**）：从宿主非回环地址 `10.210.0.0/16` 那个 IP 连这 11 个端口必须**全部连不上**（C4：裸 socket 得到 ConnectionRefused），而同样的端口从 `127.0.0.1` 必须**全部可用**（B2——少了这条，"收窄"与"服务挂了"在断言上长得一样）；不带口令的 Redis 命令必须被拒（C1/C2，宿主裸 socket 发 `PING` 直接收到 `-NOAUTH`），带口令读 `sl:tenant:api` 照常（C3），建链 + 回源写回 + 经 nginx 跳转三条真实路径都还通（D1–D4）。**仍未消解的那一半也照实写**：组件之间**没有 TLS**（JDBC `useSSL=false`、Kafka PLAINTEXT、ClickHouse HTTP）——单机同宿主的回环链路上这条代价接近零，但"到不了"变成了"进得来也得有口令"，两者不是一回事；真要跨机部署，本节的前提（拓扑隔离）就整体失效，得先上 mTLS 再谈内部接口免鉴权。跳转接口无鉴权（公网属性），依赖限流风控。
- **Redis 口令为什么放在容器 env 而不是命令行**（M5-04 的落地口径）：redis-cli 自己会读 `REDISCLI_AUTH`，所以 `command: ["sh","-c",'exec redis-server --requirepass "$XSL_REDIS_PASSWORD"']` + 两个 env 就够了，仓库里 20 多处 `docker exec … redis-cli` 与 healthcheck **一行都不用改**，`ps` 里也不出现明文；反过来，把口令写进 `-a`/`--requirepass` 的字面值就等于把它放进 argv（`docker inspect` 与 `ps` 都能看到）。

### 9.5 域名治理（机制实现 + 本地多域名验证）

短链域名是宣发命脉，也是平台封禁首要目标。`domain_pool` 表与**最小可用的选域机制**实现，生产策略按推演保留：

> **v2.15.0 修正一处与实际不符的表述**：这一节从 v2.0 起就写着"domain_pool 表与切换机制**完整实现**"，而 M3-10 开工核对时发现真的只有表（`domain/status/weight/switch_time` + seed 三个域）——生效域名其实是 `XSL_LINK_BASE_DOMAIN` 一个环境变量（默认 `xy1.test`），**没有任何代码读 `domain_pool`**（admin 那行注释自己写着"同步任务的来源留 M2"）。所以本轮补的是选域这一半，同时把"告警自动检测"留在推演里。

- **选域规则（写死，不留随机性）**：`status=0` → `weight DESC` → `domain ASC`。平手必须按字典序排死，否则 seed 里三个域 `weight` 都是 100，"切到哪个域"就成了一次随机事件、演练没法断言。`XSL_LINK_BASE_DOMAIN` 显式指定的那个域是**兜底值**（池子读不到、或一个可用域都没有时用它）；应急时要**固定**域名不必改数据，把选域关掉即可——`XSL_DOMAIN_POOL=false`，此时生效域就固定为 `base-domain`。这条比"看环境变量是否等于默认值"更明确：后者需要猜测哪个值算默认，出问题时难以定位是谁覆盖的。只在**创建链接时**读（带 30s TTL 缓存），跳转路径一次数据库往返都不加——它读的是 `link_route`，与生效域无关。
  另有一条被实测逼出来的限制写在代码注释里：字典库的连接超时压到 **1.5s**（Hikari 默认 30s）——否则 xsl_base 一旦不可达，"创建链接"这个请求会被等连接拖住整 30 秒，那比退回兜底域名糟得多。
- **封禁的语义是"不再发新码"，不是"旧域下线"**：`status=2` 之后新建的链接换用别的域，**存量码在旧域必须仍然 302**——否则一次切换就把已经发出去的宣传物料全部作废，那比被封本身伤害更大。nginx 三个 `server_name` 都指向同一组 upstream，谁也不该因为"封禁"去删一个 server。
- **本地验证**：`xy1.test / xy2.test / xy3.test` 写入 hosts → Nginx 按 `server_name` 全部转发同一跳转服务，验证「code 与域名无绑定、跨域通用」与**一键切主域流程**（`scripts/drill-domain-switch.sh`：置 `status=2` → 新码 `short_url` 换域 → 存量码三域仍可跳 → `switch_time` 落库可查）。**告警来源本轮用一条 `UPDATE` 模拟**，真实的 Grafana webhook 与"点击率断崖 + 渠道侧巡检"的自动判定留在下面的推演里。
- **生产推演（不实施，文档保留）**：主域 + 2~3 备用域备案养域、按渠道分域投放分散爆炸半径、封禁自动检测（点击率断崖 + 渠道侧巡检）、新域名 2 周灰度养信；
- 可选：购一枚低价真实域名（个人备案），用 Let's Encrypt 证书跑通公网链路——非必需。

### 9.6 数据合规（PIPL，设计标准 + 本地模拟数据实践）

- 本项目全程使用**脚本生成的模拟流量数据**（伪造 UA/IP 段），不采集任何真实个人信息；下列机制按生产标准实现并文档化，作为合规设计能力的展示；
- 明文 IP 不落盘：入口处加盐 SHA-256。按生产标准是盐每日轮换、独立 KMS 保管；本机实现到"部署侧注入一把静态盐"这一步——盐由 compose 的 `${XSL_IP_SALT:?}` 强制提供（缺变量就起不来，值在 `deploy/compose/.env`，不入库），轮换与 KMS 未做，换盐会让 `ip_hash` 与历史数据不同源；地理解析在内存中完成仅存省/市；
- ClickHouse 明细保留 180 天，聚合数据永久；
- 用户侧无 Cookie 追踪新内容（短链跳转天然无状态），落地页隐私政策披露点击统计用途；
- 租户合同模板补充"主办方经本系统收集点击数据的，主办方为个人信息处理者"的责任条款（法务确认）。

---

## 十、里程碑与上线计划（新增）

| 阶段 | 范围 | 出口标准（个人 PC 可验证） |
|---|---|---|
| M1（2-3 周） | docker-compose 环境 + mock 购票页/宣发平台、短码生成（池方案）、302 跳转、ClickEvent→Kafka→ClickHouse 明细、基础统计接口 | 8.1-A 基线达标（压测输出存档 `bench/`）；缓存命中率 > 99.5%（Prometheus 出数） |
| M2（+2-3 周） | 动态路由引擎 + 中间页降级（mock UA 重放模拟微信/抖音容器）、频控与行为评分、多租户配额与看板 | UA 重放脚本证明三级路由与降级正确——**已达成**（M2-35，`accept-m2-35.sh` 87/87）；「bot 流量在双指标看板正确分类」这句**当时并未达成**（`is_bot` 恒 0、`bot_pv` 恒 0，M3-09 的备份清单实测 48,513,041 个 pv 里 `bot_pv = 0`）——**此项已由 M4 补齐**（M4-07 量到 `bot_pv=6`，且明细／聚合表／stats 接口／平台台账四处同一个数；M4-08 用已知形态样本把三档分类逐击验证为 0 容差，34/34）|
| M3（+3 周） | 归因回传 mock 宣发平台、outbox/对账、**Vue 主办方看板（链接列表 / 渠道漏斗 / 有效·疑似刷量双指标）**、8.3 降级演练全表过一遍、多域名切换演练 | 端到端归因对账误差 < 2%（**判定式见 6.4**：传输完整性与归因可 join 两条各自给数字，不合成总分）——**已达成**（M3-04，`accept-m3-04.sh` 78/78：① 0.00% / ② 100.00%，两组负向样本都被完整抓出）；看板三页面数据与 ClickHouse 直查一致——**已达成（M3-08，`accept-m3-05.sh` 55/55：69 个字段 0 容差，且"被频控拦下"那一档第一次以非零值被测到）**。判定式（v2.14.0 补，原来这句没有算式）：`accept-m3-05.sh` 里每条 stats 接口的每个字段，与脚本自己直查 CH 的**同一个左闭右开窗口**逐个相等、**0 容差**（同源同表才允许 0 容差，而"居然可以要求 0 容差"正是这件事真的在核对的证据），再用真实浏览器读页面上渲染的数字核对一遍（"接口对但页面错"是另一类失败，只有浏览器抓得到——本轮正是这么抓到两条的，见 DEVELOPMENT_PLAN「二-C」第 11 条）；每条降级预案有一次实测记录——**已达成（M3-09，`scripts/drill-8-3.sh` **36/36**，存档 `bench/reports/2026-10-15-1501-m3-drill-8-3.md`：8.3 六行逐行都留下停期间的行为断言、恢复秒数与完整性断言；多域名切换演练 `scripts/drill-domain-switch.sh` 13/13）**。M3 十格全部收口（v2.16.0）** |
| M4（+2-3 周） | **反作弊真的能数**：5.3 第 3 层行为评分规则表（`risk_rule` 行式真源 + 编译快照）、`risk_flags` 事实位与 `risk_score` 分离、UA 特征表热更新与 `feature_version`、第 4 层异步修正的落地或明确顺延、已知形态流量的样本生成器与验收 | 同一批**已知形态**的流量投进链路后，看板三档（有效／被频控拦下／疑似刷量）的分类与验收脚本**独立实现**的规则算式逐类相等、**0 容差**；且 M2 那句「bot 流量在双指标看板正确分类」第一次有非零真数可定位（任务表与七条落地口径见 DEVELOPMENT_PLAN 二-D，2026-10-15 开工）。**已达成（2026-10-20，M4-00…M4-11 全部收口）**：出口标准那句「独立实现、逐类相等、0 容差」由 `scripts/accept-m4-08.sh` 八段 A–H 量出来，**34/34**——A 段 `EVENTS 36 BAD 0`（位语义与 CIDR 匹配在验收脚本里各重写一遍，`bit0` 的依据是脚本自己收到的 429 而不是分数）；B 段把四条规则全关再投同一批形态 → 响应分布逐类不变且位只剩 bit0，这就是「只标记不处置」的可证伪版本；C/D 两组负向各自翻到位再翻回来（`bit1 6→0→6`、`bit3 0→6→0`，把 `ua_headless` 的分从 20 调到 40 让 `is_bot` 亮）；E 段 `XSL_RISK_IS_BOT_THRESHOLD=0` 重建两台 jump → 36/36 全 bot、复原 40 后 0；F 段用 raw SQL 注入越界字典行验「跳过并计数」；G 段把 8.5 那八族指标全部读到；H 段看板与宣发平台台账同一个数。非零真数那一半的凭证是 `bench/reports/2026-10-20-1333-m4-07-bit-based-outcomes.md` 与 `bench/reports/2026-10-20-1415-m4-08-acceptance.md`。第 1 层（Sentinel 网关限流）与模型化判定仍在 P2；第 4 层的形态在 M4-10 定为「手工触发的定向修正」，A/B 两条自动修正路径各带解除条件（见 5.3）|
| M5（+1 周，2026-10-20…10-21 已收口） | **评审驱动的静默丢数修复与文档不实表述纠正**：F1 归因回传窗口接缝、F11 热路径 MySQL 超时与降级、F15 状态容器重启策略、F6/F9 暴露面收窄 + Redis 认证、F3 outbox 死信可复活、F12 字典刷新不持锁做 IO | 每一格**先有一条把它测红的断言、再转绿**：`accept-m5-01` 11/11（修复前 6 个有点击的分钟只收到 3 个）、`drill-8-3` 的 M 段冷码 404／1.02s（此前 504）且全表 41/41、`accept-m5-03` 16/16（`RestartCount` 增加 + 人为停止不自愈的负向断言）、`accept-m5-04` 13/13（本项目第一条安全类负向断言）、`accept-m5-05` 17/17、`accept-m5-06` 7/7（顺带**证伪**评审给 F12 的幅度）；15 套旧验收 + 演练 + `make demo` 全绿、`make verify` 203 测 0 失败。修完之外的那些也照实留着：组件间无 TLS、Redis 无 maxmemory-policy、指标无采集器（CI 已有 `.github/workflows/ci.yml`：`mvn clean verify` + 前端构建，需要中间件的活体测试自行跳过，验收脚本与压测仍只在本机跑）、F2/F21–F26 全部进第二波并各带解除条件 |
| P2（后续） | 裂变短码批量签发、模型化反作弊实验、**第 4 层的自动修正链路**（M4-10 只落了手工触发那一条；解除条件——出现第一个真实修正来源时按写频选路：每分钟级 → 旁路标记表，一次性/大批 → 沿用那条 guarded mutation，并发修正者出现 → 才考虑带版本列重建）、开源化整理（README/Badge） | — |

节奏按业余时间（每周 10-15h）估算，总周期约 2.5 个月（v2.2 因看板 +1 周）。全程保留跳转服务「纯 302 无路由」回退开关；每个里程碑收口打 tag，压测与演练记录随 commit 存档——这些就是简历数字的可追溯来源。

---

## 十一、风险与开放问题

| # | 风险/开放问题 | 影响 | 应对 |
|---|---|---|---|
| 1 | 无真实购票页/宣发平台可配合 | 归因闭环只能自证 | **M1 自建 mock 购票页 + mock 宣发平台**（静态页回显 query + 假订单接口），严格按附录 B 契约实现，闭环演示即成立 |
| 2 | 个人无企业资质：无法备案域名、无微信开放平台能力 | 跳小程序链路无法真实验证 | 中间页降级逻辑用 mock UA + 个人真机微信手动验证 Scheme 路径；URL Link 生成留接口桩 + 文档推演调用与配额设计 |
| 3 | UA 容器特征演化（抖音内嵌页规则变更） | 一级路由误判 | default→H5 兜底 + 月度特征更新 |
| 4 | 企业级容量为纸面推演 | 面试被追问 5 万 QPS 实测 | 如实报告单机基线 + 展示 8.1-B 扩展路径与无状态设计；强调「推演」与「实测」口径分离 |
| 5 | ClickHouse UV 精度（uniq 近似） | 看板与财务口径差异 | 声明 ±0.81% 误差；精确 UV 走离线 T+1 |
| 6 | 短链跨域通用后旧域名流量归零速度 | 封禁切换后旧链仍在传播 | 旧域名保留 302 服务不回收 |

---

## 十二、扩展方向

- **短链 × AI 演出口碑**：追踪"看完口碑内容→点击购票"链路，量化口碑内容宣发价值。
- **短链 × VIP 运营**：VIP 人群专属短链，点击与复购转化归因。
- **短链 × 场馆阵地**：海报/取票机/电子屏二维码统一由短链管理跳转目标与效果统计。
- **短链 × 电子票入口**（从初稿场景四移入）：动态有效期、设备绑定访问；**前置条件**为完成核验链路强弱依赖分析与离线兜底设计，确保入场不依赖短链可用性。

---

## 附录 A：初稿审阅修正记录

| 初稿问题 | 本版处理 |
|---|---|
| `short_link` 按 tenant_id 分片但跳转按 short_code 查询（分片键与读路径冲突） | 4.1 读写拆表 + `code_tenant_index` 全局索引 |
| "唤起 App 失败降级"由服务端 302 完成（技术上不可行） | 6.2 两级路由：服务端一级决策 + 中间页客户端降级 / Universal Link |
| 场景四"电子票核验"与"不做主链路"定位冲突 | 移入扩展方向（12），设上线前置条件 |
| 布隆过滤器不支持删除、误判无兜底 | 改 Cuckoo Filter + 空值缓存兜底（5.2） |
| Kafka 发送失败即丢归因数据 | 本地 WAL 重试队列 + at-least-once + event_id 幂等（6.3/8.4） |
| 雪花 ID→Base62 短码可枚举 | CSPRNG 池生成 + 混淆（9.3） |
| origin_url 无准入校验（开放重定向/钓鱼风险） | 9.2 域名白名单 + 审核 + 创建时校验 |
| 301/302 取舍未论证 | 5.2 明确禁用 301 及理由 |
| access_limit 高并发原子性未说明 | Redis Lua 原子扣减 + 对账（5.2/8.4） |
| "面试亮点"数字以已达成口径混入设计文档 | 全部转为 1.3 SLO 目标 + 第十章出口标准，实测回填 |
| 缺接口设计/容量规划/高可用降级/可观测性/合规/域名治理/里程碑 | 新增第七、八、九、十章 |
| IP 明文哈希无轮换、地理采集合规未提 | 9.6 加盐轮换、明细保留期、责任条款 |
| （v2.1）企业组件与个人项目性质不匹配 | 多 AZ/Cluster/256 分片/跨团队契约/备案域名全部收敛为「单机实现 + 设计推演」；新增 3.3 Compose 资源预算、8.1-A 单机压测基线、8.1-C 极简模式、mock 购票页/宣发平台闭环（11 风险 #1） |
| （v2.1.1）v2.1 误把「单机」等同于「单实例」 | 3.3 明确实例数由资源预算决定与机器数无关：jump 数据面默认 ×2 + LB（无状态/滚动重启/Pub/Sub 跨实例失效均可单机实测）；中间件单实例的理由改为诚实口径（同宿主共享盘无容灾收益），复制与故障转移语义提供可选 redis-ha profile |
| （v2.2）看板形态与仓库组织未定 | 选定轻量 Vue 3 主办方看板（3.2/console-web，M3 交付三页面）；确立 monorepo + 细粒度部署形态（3.4），模块依赖方向由 Maven 约束防腐化 |

（从 v2.2.1 起本表加一列"原因"：这个项目里更值得留档的不是"改了什么"，而是"当时为什么会那样写"。）

| 修订点 | 为什么会写错／为什么会那样判 | 本版处理 |
|---|---|---|
| （v2.2.1，m1 收口）1.3 只有"目标"一列，实测值散落在验收脚本输出里 | 单列表格会诱导引用目标值，而 1.3 自己规定"不得以目标值冒充实测" | 1.3 增"实测（截至 m1）"+"凭证"两列：可复现项（零 5xx 滚动重启、0 丢失、看板 2s）回填并指向 `scripts/accept-m1-*.sh`；未测项（吞吐、P99、命中率百分比）如实写"未测"并给出前置条件。8.1-A 同步增加实测进度段，说明 `bench/reports/` 为空是 M1-11 顺延（本机 Docker VM 3.9G）而非遗漏 |
| （v2.2.2，M1-11 补跑）8.1-A 的六项基线在收口时全部"未跑"，1.3 的吞吐/延迟两行只能空着 | 前置条件（Docker VM 内存、压测工具）在收口当日才解除；空着比借用目标值诚实 | 六项全部补跑并加"实测"列：四项达标（跳转吞吐 16.5k–23.8k QPS、命中率 100.000%、Kafka 24.5k events/s 且丢失 0、CH 在 1659 万行真实明细上聚合 18–78ms），两项**未达标照实写**（200 连接饱和区 P99 68–74ms、签发 396–541 TPS），一项因功能属 M2 而未测（频控 Lua）。所有数字指向 `bench/reports/` 存档，未达标项附瓶颈分析与复测路径（见 ITER-M1 §6） |
| （v2.2.3，M2-00）1.3 与 8.1-A 把"200 连接 P99 52–74ms"记为**未达标** | 这条判定把两件事混成了同一件：DESIGN 1.3 的 `≥2000 QPS` 与 `P99<50ms` 是同一条 SLO，而 200 连接≈10× 目标负载，测的是容量上限 | 延迟行改为**在目标负载上判**：c=4/8/16 = 5,002／6,439／6,459 QPS 时 P99 = 21.08／23.76／37.74ms ⇒ 达标，饱和段（c≥32）单列为容量描述；8.1-A 的"跳转延迟"行同步改口径、限制说明由四条扩为五条（新增**容量上限归属**＝ClickHouse 写入/合并、**绝对值不跨天比较**）并修掉重复编号；GC 那条补上"mem_limit 512m→768m 是稳定性决定不是性能决定"。本轮自查发现的两个错数（`P50 5.62ms` 无出处、把越线的 c=32 算进达标段）在 commit 前改回，过程记入 ITER-M2 §4 倒数两行 |
| （v2.3.0，M2-10 防刷主线细化）初稿把频控写成"滑动窗口"、把它排在 `access_limit` 扣减**之后**、且默认接受 `X-Forwarded-For` 首元素 | 三处都会在实现时暴露成实际问题：① 多键 Lua 与 8.1-B「键设计无跨槽约束」的扩展承诺冲突，且 ×2 实例下上一槽计数走进程内会因轮询被劈半；② 按原序，攻击者可用高频请求在数秒内耗尽链接配额（限流反成 DoS 面）；③ XFF 首元素由客户端可控，频控可直接绕过 | 5.2 把频控提到有效性检查之前；5.3 第 2 层按实现改口径为**固定 60s 窗口**并写明两条不做滑动的理由与边界代价（最坏 2× 阈值），真滑动连同 hash tag 留作后续；IP 统一取 nginx 覆盖写入的 `X-Real-IP`（回落 XFF 末段→remoteAddr），4.2 的 `ip_hash` 同此口径；4.3 键表、8.4 对账落点（快照列在 `link_route`、回写任务在 sl-admin、jump 只在冷路径读）一并回写。5.3 增"实施进度"说明 `risk_score` 自本期起不再恒 0 |
| （v2.4.0，M2-01）8.1-A 第 4 条与 1.3 吞吐行写死了一个结论：**上限由 ClickHouse 写入/合并决定** | 那句话在当时是实测正确的（负载中 CH ≈1.9 核、停 consumer 后同一入口 24,525 QPS），但它没标明自己是**某个实现状态下的结论**——批量化做完之后就不再成立 | 按时间线改写而不是覆盖：6.3 补批量语义与两条不变量（`wait_for_async_insert=1` 保住"写成功才提交 offset"；producer 按 `short_code` 选分区所以码内有序不变）；1.3 延迟行与 8.1-A 吞吐/投递行同时给出改前改后两组数（12,185→18,193 QPS、追赶 29,578→41,223 events/s、事件链 CPU 2.17→0.92 核），第 4 条明确写出"上限归属已随本次改动改变，现在在数据面自身"；**目标 ≥20k 未达成（差 9%）照实记为未达**，不把阈值改成能过的样子 |
| （v2.5.0，M2-30 动态路由细化）6.2 只写"读 route_rule 按 priority 匹配、UA 库月度更新、微信 URL Link"，读起来像已具备的能力清单 | 三处会在实现时变得不明确：①"UA 解析库"没说自研还是引库、如何更新；② `geo_province`/时间窗依赖的离线地理库单机根本没有，条件却列在表里；③ `wx_urllink` 暗示已接微信。另有第十章的"纯 302 回退开关"在代码里从来只是注释（`JumpResolver` 只有一个实现、无条件装配） | 6.2 增"实现口径"六条：特征表自维护 + 配置加载（"月度更新"＝改配置不改代码）、未识别一律 default（代价：覆盖窄；收益：新容器不被误伤）、未知事实不匹配（geo 恒未知是**能力边界**不是缺陷）、`xsl.jump.mode` 必须做成真条件装配、`wx_urllink` 是 provider 接口 + 本地 mock（不接真实微信 API）、中间页由 jump 返 200 HTML（与禁用 301 同一取舍的两面）、mock 购票页用 nginx 静态回显不建 Java 模块。三处"文档承诺无实现"（mode 假开关、route_rule 零引用、outbox 无读方）记入 ITER-M2 §4 |
| （v2.6.0，M2-31 双轨落地）6.2 的规则示例写成 `{"when":{...},"then":{...}}` 嵌套形状，且"跳转服务读取 `route_rule`" | 实现出来的不是这个形状也不是这个读取源：一行只承载**一个**条件维度（`(type,op,value)` 三元组 + 目标三列），同条 AND 组合（示例里的"上海且大促期内"）没有；数据面读的是 `route_json.rules` 编译产物，jump 的 `sharding.yaml` 里根本没有 `route_rule`。留着原示例，M2-33 的实现者会照嵌套形状解不出快照 | 示例换成实际形状并把读取源改为快照；新增"双轨的落地口径"六条（单一写路径、单条件维度、算子按维度收窄且 `gt`/`http(s)` scheme 不受理、`PUT` 整体替换与 `"rules": null` 显式序列化、校验前置于短码分配 + PATCH 必带既有规则重编译、版本与缓存回写沿用 PATCH 那条现路径）。跨实例缓存失效仍标为 M3 那一格，本期靠 TTL/冷重建收口 |
| （v2.7.0，M2-32 UA 特征引擎）4.2 只写"device_type / os 来自 UA-Parser 库"，6.2 的容器维度初稿写成 `micromessenger`，而 CH 的 MV 字面量是 `'wechat'`/`'douyin'` | 三处共用一套词汇表却没有指定它是哪个串时，"规则命中微信"与"统计里的微信 PV"就会各用各的字符串，而 `countIf(device_type='wechat')` 在写成 `micromessenger` 之后会**静默恒为 0**（不报错、看板只是没数）；另外 UA 串本身不该当标识——它是会变的事实 | 4.2 补"取值词汇表"：`device_type`=容器 key（wechat/douyin/qq/weibo/alipay/unknown）、`os`=设备大类 key（ios/android/desktop/unknown），并把列名与语义的错位写明（改名要动 CH 迁移、历史行分类会失效，本轮不改名）；6.2 补特征表落地形状（表在 `application.yml`、代码不留默认、key 必须在枚举里否则启动即失败、顺序是语义）；UA 串（`micromessenger`/`aweme`）只作为 tokens 存在。`accept-m2-32.sh` 用 13 条真实 UA 把这三处贯通验一次 |
| （v2.8.0，M2-33 一级决策）6.2 里"中间页 HTML 本身可缓存 CDN"，以及"跳转服务读取 route_rule"两条与实现冲突 | 中间页带着**这一次点击**的 `xy_click_id` 与归因参数，可缓存就等于把 A 的 click_id 发给 B——归因静默作废；而数据面读的是编译产物快照，`route_rule` 它根本查不到。另外实现时发现"首条生效"如果按数组顺序判，快照乱序（M3 补偿、手工修数据、校验器上线前的旧行）会让某条规则永远轮不到，且不报错 | 缓存那条改为 **`Cache-Control: no-store`**（并把二级降级那句同步改掉）；新增"一级决策的落地口径"八条：匹配语义（含 geo 恒不匹配、time_window 含首尾、不认识的维度不匹配）、`unknown` 可被 `eq` 显式命中、四类 target → 响应形态映射、中间页 no-store 且每个值按落点语境转义两次、归因只拼一次且页内复用、开关落在 `JumpResolver` 层但两个实现共用抽象链、无规则时与 direct302 逐字节同形、`UrlLinkProvider` 只有 mock。数据面改为按 priority 排序后再取首条命中 |
| （v2.9.0，M2-34 mock 购票页）6.2 说"mock 购票页回显 query/fragment"，读者会以为 nginx 能把 fragment 也印出来；同时"302 终点变成可看点"这句话没有写清它依赖什么 | fragment（`#…`）只留在浏览器里，根本不发到服务端，服务端回显它是做不到的；而终点是 `https://mock.ticketsales.test/…`（9.2 强制 https），本栈只有 :80、`.test` 又不可解析 ⇒ 不加 443 与本地自签证书，那句"可看"就是空的 | 6.2 增"回显 mechanics 与可看点的前提"一条：页面用 JS 读 `location.search`/`location.hash`；`make tls` 幂等生成 `deploy/compose/tls/`（不入库）并挂成 `up` 的前置（目录缺失时 Docker 会建成空目录，nginx 只在容器日志里报 cannot load certificate）；未登记 Host 在 443 上同样按 9.5 的白名单语义断开。`make demo` 新增 4b 段，跟着 302 真打一次终点并把输出固化成演示的一部分 |
| （v2.10.0，M3-01 对账键）4.2 的 `click_event` 字段表里没有 `click_id`，而附录 B 早已把 `click_id` 定为订单落库字段之一 | 点击侧从来没把这个值发给过统计库（URL 上有、消息体里没有），所以"订单 ↔ 点击"在设计里成立、在数据里做不到——而 M3 的转化率与端到端对账都建立在它上面 | 4.2 补 `click_id` 一行并写清两个空串含义（历史行 / 被拦击，后者用 `risk_score` 区分）；6.4 与 8.5 从"缺口"改成"已补 + 边界"；`trace_id` 明确不落库（只留一列对外键）。排序键不动（它是 ReplacingMergeTree 的去重依据），跳数索引等实测点查耗时出来再决定；历史行不回填 |
| （v2.11.0，M3-02 outbox 同步器）8.4 从 v2.0 起就用完成态写着"事务内写主表 + outbox 表，**异步同步**路由表 + **失效缓存**"，代码里这三件事一件都没有：outbox 只有三处 INSERT、零读方，`xsl:route:evict` 这类广播通道不存在，"version 强校验通道"只有 jump 回源那半个 Lua | 创建/更新时管理面是**直写** `link_route` 与缓存的，直写成功时看不出缺口，所以 M1-06 收口的验收脚本全绿而补偿链路是空的；`LinkService` 的注释一直老实写着"待 M3 补偿重放"，但 8.4 没有对应的"待"字 | 把两句话拆成可实施的口径（8.4 两条各加一段落点细化）：同步器在 sl-admin（5s 一轮 / ≤500 行 / `0→1`，失败 `retry_count++` 超阈置 `2` 并停自动重试）；"同步路由表"= **两条条件写**（`WHERE version<?`，0 行受影响时分辨"缺行→补插（路由与归属索引成对补）"与"已被取代→置 1"，而缓存永远写当时最权威的那一份）——这一步顺带给出一个可测性质：**重放整张 outbox 安全**，不可能把路由表或缓存写回旧值；"失效缓存"= Pub/Sub 广播清 L1，且**明确它不进正确性链路**（丢消息由 L1 的 30s TTL 自愈，正确性靠条件写先把 `link_route` 与 L2 改对）。7.2 补 `/internal/**` 的拓扑可达性（不经 nginx、不经租户 HMAC，所以不需要再造一套凭据），8.5 补 `xsl_outbox_*` 与 `xsl_jump_route_evict_total` 并把"outbox 积压"这句话落到实处 |
| （v2.12.0，M3-03 归因回传细化）6.3-3 那句"每 5 分钟聚合推送宣发平台，回传带 `batch_id + 校验和`，平台侧幂等"和 7.3 那行 batch JSON 从 v2.0 起就在，而代码里发送端、接收端、`sl-mock` 模块三者都不存在（`sl-mock/` 是只有 README 的占位目录）；更要紧的是第十章的出口标准"端到端归因对账误差 < 2%"**只有阈值没有算式** | 三处都没落到具体形态就无法实现，也无法验收：`batch_id` 该由什么决定、幂等发生在哪一侧、`valid_pv` 是什么、以及"<2%"到底比什么。本项目已经因"目标没写判定条件"翻过两次（M1 的延迟 SLO 负载、M2 的频控连接数，见 ITER-M1/M2），这次在写代码之前先把算式定死 | 六处补齐：6.3-3 落点细化（发送端在 sl-consumer、事实源取明细 FINAL 而非聚合表的三条理由与"耗时实测决定改不改"的出口、`batch_id` 为什么必须含内容 hash、失败不重试也不推进水位、**迟到超过回看窗口就不进回传**这条边界）；7.3 契约五条（batch 以租户为边界且 `items` 不带 `tenant_id`、排序是 checksum 的一部分、不符 400 拒收、接收端只验签 + 时间戳窗口不做 nonce 表、同 id 幂等 / 新内容覆盖）；6.4 钉死四个对外量的算式并**如实写出 `bot_pv` 恒 0、`valid_pv` 现在等于放行数**（能力边界不是链路缺陷），同时补上 `<2%` 的两条判定式（传输完整性 + 归因可 join，各自给数字不合成总分，且聚合表与明细的差异不混进阈值）；3.3 与 3.4 把 `sl-mock` 从占位改成真模块（256M、端口 8050、不挂对外路由）；8.5 补 `xsl_push_*`；第十章那行出口标准改为指向 6.4 的算式 |
| （v2.13.0，M3-04 端到端对账落地）附录 B 写着"mock 订单接口落库、闭环即成立"，风险 #1 的应对也承诺了它，但订单侧一行代码都没有；同时 6.4 的判定式虽然算出来了，却没说**两侧怎么对齐**、也没说 ② 要怎么证明它不是自证 | 没有订单侧数据，② 就无从算起；而对齐方式一旦不明确，最先受害的是结论——"平台收到的 Σpv"与"明细 pv"如果都取"现在"，回传只推已关闭分钟这件事会稳定制造一个非零差，看着像丢数据；② 若两边都从同一个集合派生，"100% 命中"就是同义反复 | 附录 B 补实现落点（`POST /mock/orders` + `xsl_mock.mock_order`（表名带前缀：`order` 是保留字）；字段是那六个**加一个 `order_id`**，调用方生成、当主键做幂等，重复提交不虚高；这一跳**刻意不鉴权并写明理由**——它两端都在 mock 侧、不是我们系统的对外契约；下单者是脚本从 302 的 Location 抓真实 `xy_click_id`，静态购票页不加副作用）；6.4 补两条执行细节（① 两侧必须取同一个已关闭的 `[from,to)`；② 除主组外还要注入引用不存在 click_id 的坏订单，断言缺失条数恰好等于注入条数，否则 ② 是自证）与"核对工具 `recon-attribution.sh` 与验收 `accept-m3-04.sh` 分成两份"的理由；8.5 补 `xsl_mock_order_total{result}`；3.4 把 sl-mock 的定位写成"扮演外部世界" |
| （v2.13.1，M3-04 收口回填）落地时才撞上两处"算错了不会被发现"的口子，计划里都没有：① 只验了"能算出 0.00%"，没验"真丢数时它报什么"；② 的窗口该按哪个时钟切也没定 | 这两处都属于"结论看着对、口径其实没钉住"：① 如果没有负样本，回传整批挂掉时工具会报一个无害的 `n/a`；② 如果按 `create_time`（mock 服务器的 UTC 时钟）切，正确的订单会被整批算成找不到，报出一个纯假造的 100% 缺失 | 6.4 补三条收口口径：**① 也配负样本**（另起一批"只点击、不回传"的活动，必须报 **100.00% 而不是 `n/a`**——"两侧都没数"与"数丢光了"必须是两个能区分的值）、**② 按订单自带的 `first_click_time` 切窗口**（与 `click_time`/`minute` 同一个时钟；附录 B 与 `03-mock-schema.sql` 那条"两把时钟别互相比较"在这里咬人）、**核对工具的 `RESULT` 行一字段一值**（窗口写成 ISO 的 `T`，人类可读的说明行才保留空格形式）；8.5 的订单计数补 `rejected_validation`（缺键拒收要和"重复吸收"分开看，全挤在一个值里就失去了定位价值）。顺带修一条旧账：**文档头的版本号从 v2.11.0 起就没跟着附录 A 走**（写着 v2.10.0 而变更记录已到 v2.13.0，diff 核对确认是 M3-02 那轮起漏的），本次对齐成 v2.13.1，此后版本号与附录 A 同批更新 |
| （v2.14.0，M3-05 看板定口径）三处"文档写着、代码没有"与"计划里没有"的地方一次性摊开：① 7.1 那行 `GET /stats/links/{code}` 从 v2.2 起就写着 `from,to,granularity`，实际响应只有 `click_count` 一个数，而 `GET /stats/campaigns/{id}` 根本没实现；② 3.2/144 写的技术栈是 Vue3 + Vite + **Element Plus** + ECharts，而同一行自己又写着"不做管理后台全家桶"；③ 3.4/165 写着 console-web 占 128M 并"同源反代**管理面** API"，而管理面那条路要求 HMAC 签名、浏览器不能放密钥 | ① 是接口表从没被当作契约核对过（M3 之前没人真读过它）；② 是当初按"企业后台"的惯性选库，落到三页只读视图上就成了一个没人需要的重依赖；③ 是**把看板当成管理面的一个视图**来写的——而浏览器里放不进那把 key（key 本身就是 HMAC secret，放进去丢的是写权限），这条不通就整个页面出不来 | 7.1 把四条只读接口的参数与响应写实（并写明 `click_count` 必须保留，`make demo` 与 `accept-m1-09` 在读它）；7.2 新增一条"看板可达性与边界"：只读、不经 HMAC、聚合数字对入口开放这条**如实写进 9.1 风险表**，租户号放路径而不是放头（放头会被读成"有隔离"），不做看板专用 token；144 去掉 Element Plus（同理不引 TS/Pinia）；165 改成"不占独立容器、8081 静态托管 + 同源反代 consumer"；6.4 补看板取数口径五条（走明细 `FINAL` 及为何不能走聚合表、新增 `blocked_pv=countIf(risk_score>=25)` 与"当前 `pv = valid_pv + blocked_pv`、评分层交付后会破"这条诚实说明、本期 UV 是精确值所以 ±0.81% 那条不适用于页面、窗口左闭右开与粒度自动规则、**转化那一档留空并注明未接入**）；第十章那行"看板三页面数据与直查一致"补上判定式（`accept-m3-05.sh` 逐字段 **0 容差** + 真实浏览器读页面数字）；8.5 补 `xsl_stats_query_total`/`xsl_stats_seconds{endpoint,window}` 并照 M3-02 的规矩要求被读到过一次 |
| （v2.17.0，M4-01 定契约时发现的口径陷阱）`valid_pv` 与 `blocked_pv` 都用 `risk_score` 与 25 这个阈值当「被频控拦下」的代称，而这个等价关系只靠一个隐式前提成立：超频是 `risk_score` 唯一的非 0 来源 | 把**阈值**当**事实的代号**用：一旦评分层往同一个字段加第二种贡献（UA 异常 +20），`>= 25` 就不再等于「被拦下」。更麻烦的是这类漂移**测试抓不到**——`accept-m3-05.sh` 那条 0 容差断言比的是「接口值 == 脚本自己写的同一套算式」，两边引用同一个错口径时它必然绿 | 6.4 三条公式重定（`blocked_pv = countIf(bitAnd(risk_flags,1)=1)`、`valid_pv = countIf(is_bot = 0 AND bitAnd(risk_flags,1)=0)`、`bot_pv = countIf(is_bot=1)`），并写出四者关系（被拦且被判 bot 的那部分被数两次，所以三者之和只 `>= pv`）当验收断言；4.2 加 `risk_flags` / `feature_version` 两列，`click_id` 空串两类的区分依据同步从 `risk_score=25` 换成 bit0；5.3 第 2/3/4 层按实现重写（规则表双轨、默认只开两条及其依据、本期只标记不处置、第 4 层形态由实测数字定）；8.5 加五个新指标并沿用「每个指标名都要被脚本读到过一次」的规矩。**教训：隐式前提要么写进公式，要么换成显式事实位**——凡是「A 恰好等于 B 因为目前只有 B 会改 A」的口径，都要假设它会被第三件事打破 |
| （v2.14.1，M3-06/07 看板落地）接口清单写着四条，做完页面才发现**双指标页没有接口可用**；另有两处缺陷是**只有浏览器实测才抓得到**的：① 页面借了渠道接口取时间序列，那条响应里没有 `series`，于是页面显示「这个窗口里没有点击」——而同一条 SQL 直查同一窗口有 254 击；② 我自己改路由时把 `'#/dual'` 的 `#` 先切掉再查表，三页全部回落到第一页，而接口与构建产物全都是绿的 | ① 是"接口清单是从页面倒推出来的，但页面还没写过"——少写一条只有真做 UI 才暴露；症状既不报错也不失败，只是**给出一个假事实**，这类东西正是"只跑 `make verify` 与 curl"的盲区。② 是重构路由时同时改了键形态没复查；浏览器里表现为"导航是死的" | 7.1 补第五条 `GET /stats/tenants/{id}/timeseries`（写明它为什么不是渠道接口的一部分：`GROUP BY` 的轴不同），`StatsService.tenantTimeseries` + 活体断言（两个桶相加等于汇总）；两处缺陷与"截图面板不可用、改用渲染后 DOM 取值核对"的验证方式记进 ITER-M3 §4；另记一条自己的操作教训：**只改 hash 的导航不会重取文档**，验证前端改动前必须硬 reload，否则测的是上一版 bundle（我第一轮回查看到三个页面全是列表页，就是这个原因）|
| （v2.15.0，M3-09/M3-10 演练两格定口径）8.3 那张表最后一行的"验证方式"写着 `make restore-verify`，而**仓库里没有这个目标、也没有任何备份脚本**；9.5 第一句写着"`domain_pool` 表与切换机制**完整实现**"，实际只有表（生效域是一个环境变量，没有一行代码读那张表） | 两处都是"文档以完成态写了一个没做过的东西"，与 8.4 那句"异步同步路由表"（v2.11.0 才发现零读方）同族：**写的时候是设计意图，读的时候被当成既有事实**。这类话最贵的地方是它会挡住后面的排期判断——M3 列表里"降级演练"看着像收尾小事，实际欠着一个交付物 | 8.3 每行的"验证方式"改成真脚本 + 真断言（六行统一由 `scripts/drill-8-3.sh` 覆盖，先行版 `accept-m2-13`/`accept-m1-09`/`accept-m1-10` 标注为"先行版"而不是冒充已完成），第六行补 `make backup` 与 `make restore-verify` 两个目标并把"读回验证不碰现有数据"的做法写死（一次性容器 + `RESTORE … AS` 影子表）；9.5 把那句大话改写成"表 + 最小选域机制本轮补，告警自动检测留推演"，并补两条以前没有的口径：**选域平手规则**（`status=0 → weight DESC → domain ASC`，不定死就没法断言"切到了哪个域"）与**封禁语义**（`status=2` 只表示不再发新码，存量码在旧域必须仍能跳转）|
| （v2.16.0，M3-09 演练真跑之后）8.3 那张表逐行跑完 **36/36**，三条只在演练时才浮出来的事实暴露了文档原来的写法：**①「compose `restart: always` + healthcheck」被当成"容器停了会自己回来"；②「管理面熔断」根本没有熔断器；③ 我自己给聚合表设计的读回断言（比行数）是错的** | ① Docker 只对进程自己死掉的情形（崩溃、OOM）自愈，`docker stop`/`docker kill` 标为人为停止、策略不生效——演练里 `docker kill` 之后 20s 仍停在 `exited`，而容器内 PID 1 被 `kill -9` 之后 19s 自己回 healthy。② MySQL 挂时创建链接**一定失败得可见**（500 + `SL-5000`、不回 `short_code`），但快慢不稳：本轮 0s，上一次排练同一处耗满 30s 才由客户端放弃（Hikari 在排队等连接）。写成"熔断"会让人以为有一条短路在那儿护着。③ `SummingMergeTree` 合并时折叠同键行、指标相加，所以**行数不是稳定量**：第一次 `make restore-verify` 就报"清单 387 行、读回 384 行"——备份没错，是断言选错了量 | 8.3 的预案栏与验证栏按实测改写：崩溃那行拆成 **J-a 人为停止 / J-b 进程崩溃** 两条并各自给出秒数；MySQL 那行的"熔断"改成"**快速失败**"并写明这里没有熔断器（显式短路与超时预算归 P2）；数据丢失那行落上 `make backup` 19s / `make restore-verify` 27s 的实际数字，聚合表改比**六项指标**（`sum(pv)`/`sum(bot_pv)`/`sum(wx_pv)`/`sum(douyin_pv)`/`sum(browser_pv)`/`uniq(uv_state)`）且影子表落地后先 `SYSTEM STOP MERGES`。另外两条只有跑过才看得见的口径也写进 8.3：**热码被本地缓存全接住时 db 计数纹丝不动**（回源断言必须挂在冷码上，第一版挂在热码上量到 0→0），以及 **Redis 挂时掉的是延迟不是可用性**（每击 44ms → 560ms，因为要先等 Redis 调用失败）|
| （v2.19.0，M4 收口时才知道「验收要能红」才算测到）M4-01 把 6.4 的三条公式重写成读位之后，代码侧照改、断言侧照跑，`accept-m3-05.sh` 那条 0 容差断言一路全绿——但它比的是「接口值 == 脚本自己写的同一套算式」，两边引用同一个错口径时它必然绿 | 换公式这件事本身没有可观测的后果，除非**有一行数据能让新旧两种算法给出不同的数**。| 所以 M4-07 的取证为此刻意把 `rate_over` 分值调成 0、`ua_headless` 调过阈值（位不动），造出「被拦但 0 分」与「高分但没被拦」两类行，新旧公式才分别报出 blocked 4/6、valid 8/7；`StatsServiceLiveTest` 那 13 行里也埋了同样三行，并把旧公式代回去断言它给出不同的数（第一次只埋一行，两套公式基数相同、测试全绿却什么都没证明）。M4-08 把这条做成八段脚本：两组负向各自「翻到位再翻回来」、阈值压到 0 必须全 bot、raw SQL 注入越界字典行必须被计数——**能红、且能复原，才说明分类由表驱动而不是硬编码**。同一批脚本还暴露了三次「自己骗自己」（GET 的响应信封被当裸数组读、`$( … )` 里的变量出不了子 shell、「随便等 80 秒」把本次数据等出回传的回看窗口），全部记进 ITER-M4 §4 |
| （v2.20.0，M5-01 归因回传的接缝）6.3-3 从 v2.0 起就写着「每 5 分钟聚合推送宣发平台」，M3-03 落地时把回看窗口只当成「吸收迟到点击」的东西，从没问过它和推送间隔的关系 | `interval=5min` 配 `lookback=3` 意味着**每轮之间有 2 个分钟永远不进任何窗口**——平台侧看到的那几分钟长得和「没人点」一模一样，日志、指标、对账脚本三者都不报错，因为推出去的每一批都是对的，只是有些批次从来没被推过。更要紧的是 13 套验收里唯一碰回传的 `accept-m3-03.sh` 全程走手动触发接口，「跨轮」这件事一次都没被跑过；同一次复跑还撞出脚本自己拿 CH 的 `now()`（会话时区 UTC）定窗，而 `click_time` 存的是点击侧墙上时钟，两边差 8 小时——那条 `read_rows≥1` 判的其实是「几点跑的脚本」 | 三处：① 下限进代码（`effectiveLookback()` = 间隔分钟 + 1，配小了自动抬并留一行「回看下限」；小时级间隔撑不住 60 分钟上限这条残余风险钉在单测里）；② 默认值 compose 与 `application.yml` **同时**改到 6；③ 新增 `scripts/accept-m5-01.sh`（跨 ≥3 轮真定时推送，基准取 CH 里「有点击的分钟」而不是脚本记账；先跑红——6 个分钟只收到 3 个——再跑绿——6/6、8 次桶投递覆盖 6 个分钟、逐分钟 pv 全等），并把 `accept-m3-03.sh` 的取数代价段改由本轮种下的分钟定窗 + 补一条「窗口里必须有本轮 13 击」的前置断言 |
| （v2.21.0，M5-02 热路径的超时与降级）外部评审指出「分片主库那几个池子一个超时都没配，MySQL 挂时请求线程会各挂 30 秒再抛穿成 500」，而 8.3 那行一直写着「缓存未命中失败」就当这条已经成立 | 这条与 F1 同一族：**没被任何验收跑过**。`drill-8-3.sh` 的 M 段只断言「热码还跳得动 + 创建链接失败得可见」，冷码那一下当时量到 504／500 两种形态，都被「反正都是失败」解释掉了；而"失败"和"把 30 秒的挂起伪装成失败"是两件事——后者会占着 Tomcat 的请求线程，把一次数据库抖动放大成整台机器的排队 | 三层各给预算并**按侧区分**（数据面 1000/1000/2000+1500，管理面 3000/2000/10000，字典池维持 1500/2000/3000）；降级语义改成「按未命中处理 + 计 `{level="error"}` + 不写空值标记 + 不进 L1」，理由写在 `RouteRepository` 的类注释里；`drill-8-3.sh` 的 M 段加 4 条断言（404 而不是 500/504、2s 内给结果、空值标记保持为空、error 计数留痕）并保留 M5/M6 两条恢复断言——「快速失败」的新口径不许把恢复也弄坏；实测写回 8.3 那一行，冻结形态剩下的那条 10s 尾巴连同归因假设一起进 ITER-M5 §6 |
| （v2.22.0，M5-03 重启策略与一条假实测）8.3 那句「compose `restart: always` + healthcheck」被当成"容器停了会自己回来"已经改过一次（v2.16.0），但**状态面五个容器当时根本没写策略**；更要紧的是同一格里 J-b 的"崩溃注入"用的是 `kill -9 1` | 两件事都是"看起来在断言其实断了"：① 状态面无策略只在守护进程/宿主机重启时露出来，而没有任何脚本会重启守护进程，所以这条缺口在 13 套验收里永远不会开口；② SIGKILL 打不进 namespaced init，容器根本没死，而当时的断言是"最终回到 healthy"——一个没死过的容器当然满足它，于是把 19s 读成了自愈时间 | ① mysql/redis/kafka/clickhouse/nginx 与 observability 两个补 `restart: unless-stopped`（`always` 会把人为停掉的库在守护进程重启时强行唤醒，`unless-stopped` 尊重"我是有意停的"——演练与备份期间这半句很重要），新验收 `scripts/accept-m5-03.sh` 16/16：配置面读 `docker inspect`、崩溃注入断 `RestartCount` 增加、自愈前后 11 张表行数逐张相等、并**保留一条负向断言**（`docker stop` 的 Redis 25s 内不许自己回来）；② drill-8-3 的 J-b 改 SIGTERM 并新增 J5「崩溃确实发生了（RestartCount 增加）」，J 段 7/7；8.3 那一行与两条注记按实测重写，v2.16.0 那句"19s 自愈"作为**被更正的记录**留在附录 A |
| （v2.23.0，M5-04 暴露面与 Redis 认证）9.4 从 v2.0 起写着「单机以仅监听 localhost + compose 内部网络等价收敛」，而 compose 里 11 个宿主端口**一个都没绑回环**、Redis **免密**，同网段任何人可以直接 `redis-cli HGETALL sl:tenant:api` 拿走全部租户 api_key | 这句是"推理型文档"的典型失败：`/internal/**` 不经 nginx、不经网关 HMAC 这条**拓扑事实**是真的，于是写下"宿主上也到不了"——但从没 `docker ps` 看过映射形状。它也没被任何验收抓到：所有脚本都用 127.0.0.1，**从没有一条断言站在"攻击者"的位置上看这些端口**（正向断言永远测不出暴露面） | ① 11 个端口加 `127.0.0.1:` 前缀，入口 80/443/8081 明确保留并写明理由；② Redis 用 `sh -c 'exec redis-server --requirepass "$XSL_REDIS_PASSWORD"'` 起认证，口令只进容器 env（`REDISCLI_AUTH` 被 redis-cli 自动读取，所以既有脚本与 healthcheck 零改动、`ps` 里也不出现明文），`.env.example` / `make devenv` / `lib-devenv.sh` 三处同步；③ 三个应用的 `spring.data.redis.password` 与 9 个活体测试的连接工厂改走 `RedisTest.local()`（一处收口，防止有人漏设口令后把 NOAUTH 读成"Redis 挂了"）；④ 新验收 `scripts/accept-m5-04.sh` 用**负向 + 正向对照**两条腿写：LAN 地址连不上（必须）+ 回环可用（也必须，否则"收窄"与"服务挂了"不可区分）+ 无口令被拒 + 带口令能读 + 三条真实读写路径仍通；⑤ 没做的照实写：组件之间无 TLS（回环链路上代价近零，但跨机部署时本节前提整体失效），列为 P2 |
| （v2.24.0，M5-05/M5-06 死信复活与字典刷新）F3 与 F12 两条都写着"失败/慢的时候没人接手"，而 8.4 当时的状态机把 `status=2` 写成"要人看"的终态——**却没有任何一条路真的让人去看** | 这类缺口的共同形状是"失败路径的终点是一行日志 + 一个计数器"：relay 与定点补偿都只扫 `status=0`，`xsl_outbox_backlog{status="2"}` 有数没动作，运维只剩手工 `UPDATE link_route`，而那恰好绕过整套 version 条件写。F12 则相反——**它的结构是真的、幅度是假的**：`reload()` 确实在 `synchronized` 里查库，但 `doReload()` 在查询之前就把 `nextLoadAt` 置到未来，后到的请求在 `snapshot()` 就短路了，实测 20 并发只有 2 击受影响。照单全收就会把一次结构整理写成一次性能修复，那是给下一轮评审留新假话 | ① `syncOnce(code, includeDead)`，只有人点名（`?includeDead=true` / `make outbox-resurrect`）才捞死信，定时任务永远 false——自动捞会让坏 payload 重新吃满批次额度，那正是置 2 要防的事；捞成功置 1（WHERE 带原状态），失败原样退回 2；重放仍走 `WHERE version<?`，所以"旧死信不许把路由写回旧值"这条性质对死信同样成立，写进 8.4 并做成 `accept-m5-05.sh` 的 E 段。② 两份字典的刷新改成 `ReentrantLock.tryLock()` + `contended` 计数位，语义（读时刷新 + 广播加速）不变，`accept-m5-06.sh` 用"基线 / MySQL 冻住 / 解冻"三段并发测量把它钉住，并把评审那条的幅度按实测改写；③ 两处都补了活体测试（`aDeadEventIsInvisibleToRelayButResurrectableOnDemand`）|

## 附录 B：归因字段契约（与星演购票页/宣发平台对齐）

跳转追加参数：`xy_click_id, channel_id, campaign_id, promoter_id, utm_source, utm_medium, utm_campaign, utm_term, utm_content`。
订单落库归因字段：`click_id, channel_id, campaign_id, promoter_id, first_click_time, last_click_time`（首次/末次归因口径由宣发平台配置）。

实现落点（个人环境）：mock 购票页接收并回显归因参数、mock 订单接口落库，本地即可跑通"点击 → 订单 → 渠道漏斗"完整闭环，契约与生产形态保持一致。
v2.13.0 细化（M3-04）：订单接口是 `POST /mock/orders`，落 `xsl_mock.mock_order`（与宣发平台同库，同在 sl-mock；表名带前缀是因为 `order` 是 MySQL 保留字，裸用会到处逼着加反引号）。字段就是上面那六个归因字段 **+ 一个 `order_id`**——`order_id` 由调用方生成并当主键，重复提交返回已有记录、**不重复计入**（真实形态里订单号本来就是购票系统生成的，用它做幂等最自然；不做的话"用户双击"会把转化率算掉一半）。这一跳**刻意不鉴权**：它扮演的是"购票页后端 → 平台"，两端都在 mock 侧、不碰业务库，而 7.3 里我们系统的对外契约只有"归因回传"那一行；真实形态的鉴权由购票系统与平台另谈，现在套一层假 HMAC 只会多一个没人验证的东西。下单者是验收脚本扮演的用户：从 302 的 `Location` 里抓真实 `xy_click_id` 再去下单——**不把购票静态页改成自动下单**（它到"回显归因参数"为止，加副作用会牵动 6.2 的 UA 重放断言，换不到对账价值）。

> **这个对账键是怎么补上的（时间线）**：M2-35/36 收口时才发现明细表根本没有 `click_id` 列——订单回传闭环可以跑，对账脚本却无从 join。M3-01 按"先改契约、再动代码、必重跑旧验收"补成 4.2 里那一行（选 `click_id` 而不是 `trace_id`：前者才是订单侧带回的串）。历史行为空串且**不回填**（那个值从没进过消息体）。
