# 技术方案 v0.2（草案，待确认）

定位：1–2 家主办方的免费试点　|　需求：10 张卡 / 67 条 AC　|　状态：draft

> v0.2 变更：ADR-004（先上线、后重构）被否决，改为 ADR-005（先收敛、后一次性上线）。迁移顺序与工期随之改写，选型与数据模型不变。

## 结论先行

**按现状直接接客户会踩三个坑**：看板匿名可读、备份与数据库同机、以及一条"99.9% / 5 万 QPS"的目标跟万级/日的试点差两个数量级。

按你的选择，方案走**单一上线点**：先把 10 个容器收敛成 **4-5 个**——nginx、`sl-app`（gateway+admin+consumer 合并）、jump×2、MySQL、Redis；去掉 Kafka、ClickHouse、ShardingSphere；`sl-mock` 只在 demo profile 里存在。收敛完成、六件阻断项补齐后，一次性上线。

## 与现状冲突的地方（不是风格问题）

| # | 现状 | 新口径 | 处置 |
|---|---|---|---|
| 1 | DESIGN 1.3：5 万 QPS、500 演出项目 | 万级/日、峰值几百 QPS | 改写 SLO，保留 2000 QPS 作为设计余量 |
| 2 | DESIGN 9.6：全程模拟数据 | 真实个人信息 | REQ-009 列为 must，补删除/导出/保留期 |
| 3 | 10 容器 + 双分片 + Kafka + CH | 单人 10-15h/周 | ADR-001/002 收敛，ADR-005 定顺序 |
| 4 | 看板匿名可读 | 客户经营数据 | ADR-003，一次性链接 + HttpOnly 会话 |

## 技术选型（每条都有依据，完整版见 `tech/stack.yaml`）

| 面 | 选择 | 依据 |
|---|---|---|
| 语言 | Java 17（JDK 21 构建） | 现有栈 |
| 框架 | Spring Boot 3.3，管理面合并为 `sl-app`，jump 独立 | 维护预算 + 故障隔离 |
| 存储 | MySQL 8 单库，明细月分区，聚合幂等 upsert | 万级/日，不需要列式库 |
| 队列 | Redis Stream（替代 Kafka） | 不新增组件 |
| 缓存 | Caffeine + Redis，30s TTL + version 守卫 | P99 / 命中率要求 |
| 鉴权 | HMAC（API）+ 一次性邮箱链接（看板） | 看板必须登录 |
| 部署 | 单台云主机 + compose + nginx 受信证书 | delivery=cloud |
| 观测 | Prometheus + cron 查 PromQL 推 IM | 告警 5 分钟到人 |
| 前端 | Vue 3 + Vite + ECharts，加登录页 | 现有栈 |
| 测试 | JUnit / jqwik / 活体 / bash 验收 | 现有约定 |

## 执行顺序（ADR-005）

| 阶段 | 内容 | 工期 | 关键判据 |
|---|---|---|---|
| 0 | 基线与两条实测：`click_id` 点查、7 天聚合、新栈 2000 QPS、备份读回 | 1 周 | 任一不过关就停在阶段 0 |
| 1 | 收敛：合并进程 → 事件双写 → 统计切 `sl-app` → 明细迁 MySQL → 停 Kafka/CH | 3-4 周 | 7 天双写逐桶相等；8.3 可复现 |
| 2 | 六件阻断项（域名/证书、看板鉴权、异地备份、告警、PIPL、归因闭环） | 1.5-2 周，部分并行 | 每项都有可点达的证据 |
| 3 | 一次性上线 | 1 周 | 全量验收 + 真实客户链路走通 |

**止损点**：阶段 1 第 4 周若双写对账仍有差异或查询指标不达标 → 停止迁移，回到 ADR-004 的顺序先上线，并记一条偏差。这条写在 ADR-005 里，不是可选项。

## 覆盖与缺口

- 67 条 AC 全部登记：65 covered、2 partial。
- partial：`AC-030`（小程序 URL Link 需开放平台资质，试点只做 Scheme + H5）、`AC-084`（分区删除的清理任务本身还没验收脚本）。
- 实现层缺口见 `.project/requirements/traceability.md`；设计层无 gap。

## 交付清单

```
.project/design/
  current.yaml                 方案索引（67 条 AC 覆盖）
  current.md                   本文
  tech/stack.yaml              10 条选型，每条带 basis
  tech/architecture.md         目标拓扑、分层边界、故障行为
  tech/data-model.yaml         15 个实体，字段级 basis
  tech/interfaces.yaml         25 条接口契约（http / event / cli / page / internal）
  tech/layout.md               模块职责与不可跨越的边界
  tech/migration.md            四阶段迁移、回退点与止损点
  decisions/ADR-001..003       合并运行时 / 去 Kafka+CH / 看板鉴权
  decisions/ADR-004            历史：先上线后重构（superseded）
  decisions/ADR-005            当前：先收敛、后一次性上线
  reviews/2026-10-19-v0.2.yaml 七项检查
```

## 已定事项

1. ~~先上线、后重构~~ → 否决，改为先收敛（ADR-005）。
2. Redis Stream 替代 Kafka → 接受（代价：失去 7 天回放窗口）。
3. 看板一次性邮箱链接登录 → 接受。
4. 交互原型 → 不需要。

## 仍待你确认

- 止损点触发时是否接受"回退到旧拓扑先上线"（Q1）。这是本方案唯一的兜底路径，需要你知情。
- 看板登录后是否需要多成员账号（当前只有管理员一种身份）。
