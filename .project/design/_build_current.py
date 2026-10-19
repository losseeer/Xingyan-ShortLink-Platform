#!/usr/bin/env python3
"""Build .project/design/current.yaml (index + AC coverage) and the review record."""
from __future__ import annotations

from pathlib import Path

import yaml

ROOT = Path("/Users/dedsecczk/Dev/Xingyan-ShortLink-Platform")
REQ = ROOT / ".project/requirements/requirements"
OUT = ROOT / ".project/design"
AS_OF = "2026-10-19"

COVERED_BY = {
    "REQ-001": {"interfaces": ["IF-001", "IF-002", "IF-003", "IF-004"],
                "entities": ["Tenant", "ApiCredential", "OperatorAuditLog"]},
    "REQ-002": {"interfaces": ["IF-005", "IF-006"],
                "entities": ["ShortLink", "DomainPool", "CodePool", "Outbox"]},
    "REQ-003": {"interfaces": ["IF-007", "IF-008"],
                "entities": ["LinkRoute", "ClickEvent"]},
    "REQ-004": {"interfaces": ["IF-009"],
                "entities": ["RouteRule", "LinkRoute"]},
    "REQ-005": {"interfaces": ["IF-007"],
                "entities": ["RiskRule", "ClickEvent"]},
    "REQ-006": {"interfaces": ["IF-010"],
                "entities": ["ClickEvent", "ClickStatMinute"]},
    "REQ-007": {"interfaces": ["IF-011", "IF-012", "IF-013"],
                "entities": ["PushBatch", "OrderRecord", "ClickStatMinute"]},
    "REQ-008": {"interfaces": ["IF-014", "IF-015", "IF-016", "IF-017", "IF-018", "IF-019"],
                "entities": ["ClickStatMinute", "ShortLink"], "pages": ["dashboard"]},
    "REQ-009": {"interfaces": ["IF-020", "IF-021"],
                "entities": ["RetentionJob", "ClickEvent"]},
    "REQ-010": {"interfaces": ["IF-022", "IF-023", "IF-024", "IF-025"],
                "entities": []},
}

PARTIAL = {
    "AC-030": "wx_urllink 依赖微信开放平台资质，试点期只交付 app_scheme + H5 兜底",
    "AC-084": "分区删除实现后，清理任务本身仍需一条独立验收；设计上已给出，脚本未写",
}


def main() -> None:
    cards = [yaml.safe_load(p.read_text()) for p in sorted(REQ.glob("REQ-*.yaml"))]
    coverage = []
    for c in cards:
        ref = c["id"]
        for ac in c["acceptance_criteria"]:
            item = {
                "acceptance_ref": ac["id"],
                "requirement_ref": ref,
                "status": "partial" if ac["id"] in PARTIAL else "covered",
                "covered_by": COVERED_BY[ref],
            }
            if ac["id"] in PARTIAL:
                item["note"] = PARTIAL[ac["id"]]
            coverage.append(item)

    current = {
        "version": 1,
        "as_of": AS_OF,
        "project": "星演宣发短链平台（重定位：1–2 家主办方免费试点）",
        "upstream": {
            "positioning": {
                "status": "found",
                "ref": ".project/positioning/current.yaml",
                "fields_read": ["constraints", "non_functional_priority", "summary"],
            },
            "requirements": {
                "status": "found",
                "ref": ".project/requirements/current.yaml",
                "fields_read": ["10 张需求卡 + 67 条 AC + 质量门禁结论"],
            },
        },
        "summary": (
            "把 10 个容器的演示栈先收敛成 4-5 个容器（Redis Stream + MySQL，管理面合并），"
            "补齐六件上线阻断项后一次性上线；跳转面保持独立，验收基线在新栈上重跑存档。"
        ),
        "stack_ref": "tech/stack.yaml",
        "constraint_conflicts": [
            {
                "id": "CONF-001",
                "severity": "major",
                "source_constraint": "positioning.do_not[0]：不做 5 万 QPS / 多分片 / 多副本的容量承诺",
                "conflicting_selection": "DESIGN 1.3 / 8.1-B 的 5 万 QPS 与 500 演出项目目标",
                "description": "上游 SLO 是按企业级峰值写的，与试点口径（万级/日）差两个数量级",
                "disposition": "resolved",
                "note": "SLO 改写为试点口径：P99 < 50ms @ 2000 QPS 保留作为设计余量，不再承诺 5 万 QPS",
            },
            {
                "id": "CONF-002",
                "severity": "major",
                "source_constraint": "positioning.data_sensitivity = personal + compliance = medium",
                "conflicting_selection": "DESIGN 9.6：全程模拟数据、不采集真实个人信息",
                "description": "文档假设真实客户不存在，因此隐私声明与删除义务都没有落地",
                "disposition": "resolved",
                "note": "REQ-009 把 PIPL 基线列为 must，并新增删除/导出接口与保留期任务",
            },
            {
                "id": "CONF-003",
                "severity": "major",
                "source_constraint": "positioning.constraints.maintenance_budget = 10-15h/week",
                "conflicting_selection": "现有 10 个容器 + ShardingSphere 双分片 + Kafka + ClickHouse",
                "description": "拓扑的运维面按企业级设计，与单人维护预算不匹配",
                "disposition": "resolved",
                "note": "ADR-001/002 给出收敛方案；ADR-005 决定上线前完成收敛，只保留一次上线切换",
            },
            {
                "id": "CONF-004",
                "severity": "minor",
                "source_constraint": "positioning.scale = 1-2 家客户 / 日点击 ≤ 1 万",
                "conflicting_selection": "ClickHouse 明细表现有 4,836 万行，来自压测而非真实流量",
                "description": "容量数字容易被误读为真实负载，进而支撑不必要的复杂度",
                "disposition": "accepted_risk",
                "note": "在文档与看板注明数据来源；试点期保留 CH，迁移后删除",
            },
        ],
        "coverage": coverage,
        "decisions": ["ADR-001", "ADR-002", "ADR-003", "ADR-004", "ADR-005"],
        "prototype": {
            "needed": False,
            "stack": "none",
            "rationale": "三页看板已实现，本轮只新增登录门；登录页沿用现有 Vue 结构与样式变量，不需要另建原型",
        },
        "open_questions": [
            {
                "id": "Q1",
                "question": "收敛段第 4 周止损点触发时，是否接受回退到旧拓扑先上线？",
                "recommendation": "接受。ADR-005 的止损条款写的就是这条路；触发时记一条偏差并重新走 ADR 复审，不静默延期",
                "blocks": ["ADR-005", "REQ-010"],
            },
            {
                "id": "Q2",
                "question": "客户订单系统能否稳定提供 click_id？",
                "recommendation": "按能提供设计；若不能，对账退化为时间窗 + 渠道粗对，并把命中率标为 n/a 而不是 0",
                "blocks": ["REQ-007"],
            },
            {
                "id": "Q3",
                "question": "告警接收渠道用 IM 还是短信？",
                "recommendation": "先用 IM webhook（零成本），并把'投递失败回退到邮件'作为兜底",
                "blocks": ["REQ-010"],
            },
            {
                "id": "Q4",
                "question": "是否需要看板登录的可交互原型？",
                "recommendation": "不需要。登录页只有一个输入框 + 一个按钮，直接在现有 Vue 工程里加",
                "blocks": ["REQ-008"],
            },
        ],
        "assumptions": [
            {
                "id": "ASM-001",
                "statement": "试点期合计日点击 ≤ 1 万，峰值 < 300 QPS",
                "why_assumed": "用户给出的量级是'万级/日'，没有逐客户拆分",
                "impact_if_wrong": "超过 50 万/日时 MySQL 聚合与 Redis Stream 缓冲都需要重估（RT-002）",
                "mitigation": "上线后第一周按真实分布复核；超过阈值触发重定位",
                "revisit_when": "单客户日点击 > 50 万或峰值 > 2000 QPS 连续 3 天",
            },
            {
                "id": "ASM-002",
                "statement": "客户愿意按附录 B 的字段契约接一次回传与订单接口",
                "why_assumed": "1-2 家试点客户，谈判成本低于做字段映射平台",
                "impact_if_wrong": "每家客户都要定制适配层，维护预算会被吃穿",
                "mitigation": "把契约写成一份可复制文档，接之前先做一次联调",
                "revisit_when": "出现第三家客户或客户要求自定义字段",
            },
            {
                "id": "ASM-003",
                "statement": "单台 8C/16G 云主机足以承载试点与第二段迁移的双写期",
                "why_assumed": "现有 16G 开发机已跑通全部栈与压测",
                "impact_if_wrong": "双写期资源打满会导致跳转延迟上升与事件积压",
                "mitigation": "迁移前在同一主机上跑一次双写压测，按结果决定是否临时升配",
                "revisit_when": "主机 CPU 连续 10 分钟 > 80% 或事件积压 > 10 万条",
            },
            {
                "id": "ASM-004",
                "statement": "客户接受明细保留 180 天、聚合永久的默认保留期",
                "why_assumed": "PIPL 最小必要原则下的常见做法，且客户目前没有长周期分析需求",
                "impact_if_wrong": "客户要求更长保留期时需要改分区策略与存储成本",
                "mitigation": "在数据处理协议里写明保留期与延期申请方式",
                "revisit_when": "客户书面要求不同的保留期",
            },
        ],
        "review_ref": "reviews/2026-10-19-v0.1.yaml",
        "status": "draft",
    }

    (OUT / "current.yaml").write_text(
        yaml.safe_dump(current, allow_unicode=True, sort_keys=False, width=120))
    print(f"coverage entries: {len(coverage)}")


if __name__ == "__main__":
    main()
