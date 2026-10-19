# 需求追踪矩阵 2026-10-19

方向：来源 → 需求 → 验收标准 → 实现。反查：给定任一实现方式，可回到原始诉求。

> 机器可读版见 `traceability.yaml`，符合 `schemas/traceability.schema.yaml`。

## 正向追踪

| 来源 | 类型 | 需求 | 版本 | 验收标准 | 实现 | 状态 |
|---|---|---|---|---|---|---|
| 定位卡 do_now + DESIGN 6.1/9.4 | document | REQ-001 客户接入与租户隔离 | v0.1 | AC-001..007 | `sl-gateway/`、`scripts/accept-m1-04.sh` | linked（未实现：看板登录 AC-005） |
| 定位卡 do_now + DESIGN 5.1/9.2/9.5 | document | REQ-002 短链签发与域名治理 | v0.1 | AC-010..017 | `sl-admin/`、`sl-common/`、`scripts/accept-m1-06.sh` | linked |
| 定位卡 criticality + DESIGN 5.2/8.3 | document | REQ-003 短链跳转与缓存降级 | v0.1 | AC-020..027 | `sl-jump/`、`scripts/accept-m1-07.sh`、`scripts/drill-8-3.sh` | linked |
| DESIGN 2.1/6.2 | document | REQ-004 渠道动态路由与中间页 | v0.1 | AC-030..035 | `sl-jump/`、`scripts/accept-m2-35.sh` | linked（未实现：wx_urllink AC-030） |
| 定位卡 do_not + DESIGN 5.3/6.4 | document | REQ-005 频控与疑似刷量标记 | v0.1 | AC-040..046 | `sl-jump/`、`scripts/accept-m2-13.sh` | linked（未实现：risk_flags AC-043/044，属 M4） |
| 定位卡 data_loss + DESIGN 6.3/8.4 | document | REQ-006 点击事件落库与分钟聚合 | v0.1 | AC-050..055 | `sl-consumer/`、`sl-jump/`、`scripts/accept-m1-09.sh` | linked |
| DESIGN 6.3/6.4 + README M3-03/04 | document | REQ-007 归因回传与订单对账 | v0.1 | AC-060..066 | `sl-consumer/`、`sl-mock/`、`scripts/accept-m3-03/04.sh`、`recon-attribution.sh` | linked |
| 定位卡 do_now + DESIGN 7.2 | document | REQ-008 客户看板 | v0.1 | AC-070..076 | `sl-console-web/`、`scripts/accept-m3-05.sh` | linked（未实现：看板鉴权 AC-070/074） |
| 定位卡 compliance + DESIGN 9.6 | document | REQ-009 数据合规与生命周期 | v0.1 | AC-080..085 | 无（仅设计文字） | **partially_linked** |
| 定位卡 constraints + DESIGN 8.3/8.5 | document | REQ-010 可运维基线 | v0.1 | AC-090..094 | `scripts/backup.sh`、`restore-verify.sh`、`drill-8-3.sh` | linked（未实现：告警 AC-092） |

## 孤儿项

- 有来源但没有需求：无
- 有需求但没有来源：无
- 有验收但没有对应测试：
  - `AC-070 / AC-074`（看板鉴权）尚无验收脚本
  - `AC-080..AC-085`（数据生命周期）尚无验收脚本
  - `AC-092..AC-094` 中，降级演练部分由 `drill-8-3.sh` 覆盖，**告警段未覆盖**

## 定位候选

0 条。本轮没有产生 `POS-CAND`；定位变更已由 `current.yaml` v0.1 记录。

## 备注

- `linked` 的判定标准是"该需求至少有一条实现或验收脚本可指"，不是"全部 AC 已覆盖"。未实现的 AC 逐条写在 `note` 里，同时进入上面的孤儿项。
- 这张表暴露的最大事实：**10 张卡里 6 张有未实现断言**，其中 REQ-009 是整张没实现。按旧 README 的"M1–M3 全部收口"口径，这些缺口不会被看见——因为它们当初不在出口标准里。
