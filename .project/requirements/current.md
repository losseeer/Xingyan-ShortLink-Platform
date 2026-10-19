# 需求集 2026-10-19

项目：星演宣发短链平台（重定位：1–2 家主办方免费试点）  
定位上下文：read（`.project/positioning/current.yaml` v0.1，只读 `summary` / `constraints` / `glossary`）

> 这是需求集索引。机器可读版见 `current.yaml`，每个需求本体见 `requirements/REQ-xxx.yaml`。

## 需求清单

| ID | 标题 | 版本 | 状态 | 优先级 | 门禁 | 来源 |
|---|---|---|---|---|---|---|
| REQ-001 | 客户接入与租户隔离 | v0.1 | draft | must | pass | 定位卡 do_now + DESIGN 6.1/9.4 |
| REQ-002 | 短链签发与域名治理 | v0.1 | draft | must | pass | 定位卡 do_now + DESIGN 5.1/9.2/9.5 |
| REQ-003 | 短链跳转与缓存降级 | v0.1 | draft | must | pass | 定位卡 criticality + DESIGN 5.2/8.3 |
| REQ-004 | 渠道动态路由与中间页 | v0.1 | draft | should | pass | DESIGN 2.1/6.2 |
| REQ-005 | 频控与疑似刷量标记 | v0.1 | draft | must | pass | 定位卡 do_not + DESIGN 5.3/6.4 |
| REQ-006 | 点击事件落库与分钟聚合 | v0.1 | draft | must | pass | 定位卡 data_loss + DESIGN 6.3/8.4 |
| REQ-007 | 归因回传与订单对账 | v0.1 | draft | should | pass | DESIGN 6.3/6.4 + README M3-03/04 |
| REQ-008 | 客户看板 | v0.1 | draft | must | pass | 定位卡 do_now + DESIGN 7.2 |
| REQ-009 | 数据合规与生命周期 | v0.1 | draft | must | pass | 定位卡 compliance + DESIGN 9.6 |
| REQ-010 | 可运维基线：备份、告警与降级演练 | v0.1 | draft | must | pass | 定位卡 constraints + DESIGN 8.3/8.5 |

## 统计

- 总数：10
- 按状态：draft 10
- 按优先级：must 8、should 2
- 通过门禁：10　待评审：0

## 开放问题

- 客户是否需要"同一长 URL + 同渠道复用同一条短码"，当前按每次新建处理（REQ-002）。
- 客户是否需要"链接到期自动 410"，当前只有手动停用（REQ-003）。
- 小程序 URL Link 依赖微信开放平台能力，个人主体无法申请，试点期先用 Scheme + H5 兜底（REQ-004）。
- 客户可接受的误拦比例尚未量化；当前按"宁可少放不可超放"处理（REQ-005）。
- 明细保留 180 天后是否需要归档到对象存储（REQ-006）。
- 客户的订单系统能否提供 `click_id`；若不能，只能退化为按时间窗与渠道粗对（REQ-007）。
- 客户是否需要把看板嵌入其内部系统（REQ-008）。
- 客户是否要求数据驻留在其指定地域（REQ-009）。
- 告警接收渠道选 IM 还是短信，取决于是否愿意为短信付费（REQ-010）。

## 定位候选（待项目定位 Skill 处理）

无。本轮的定位变更已由定位卡 v0.1 吸收；需求阶段没有再产生 `POS-CAND`。

## 警告

1. **三张卡压着 M4 未交付的能力**：REQ-005 的 `risk_flags`、REQ-008 的"疑似刷量"档、REQ-010 的告警，都依赖 M4-02/03/04。这些卡的验收无法在 M4 完成前跑绿——不是需求写错，是依赖没到位。
2. **REQ-009 是纯新增工作量**：仓库里只有 DESIGN 9.6 的设计文字，没有保留期清理、按租户删除/导出的任何实现。它被列为 must，意味着上线前必须补，而不是"已有能力补文档"。
3. **`linked` 只表示有实现可指**：追踪矩阵里的 `linked` 不代表脚本在当前分支上是绿的，也不代表覆盖了该卡的全部 AC。
