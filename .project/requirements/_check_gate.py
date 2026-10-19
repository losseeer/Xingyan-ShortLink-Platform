#!/usr/bin/env python3
"""Mechanical checks for the requirement quality gate (QC-001..QC-007).

Only the checks that can be judged from the card text are automated. `consistent`
and `feasible` still need a human read; this script reports the evidence those
two checks depend on.
"""
from __future__ import annotations

import json
import re
from pathlib import Path

import yaml

ROOT = Path("/Users/dedsecczk/Dev/Xingyan-ShortLink-Platform/.project/requirements/requirements")
FORBIDDEN = ["友好", "快速", "稳定", "安全", "合理", "尽量", "等等", "大约", "差不多",
             "比较好", "相关", "适当", "及时", "高效", "简单", "尽快"]
MANDATORY = ["happy_path", "empty_data", "duplicate", "permission_denied",
             "unauthenticated", "network_failure", "boundary"]
SCENARIO_WORDS = {
    "happy_path": ["正常", "主流程", "成功"],
    "empty_data": ["空数据", "零数据", "零点击", "空状态"],
    "duplicate": ["重复", "幂等", "重放", "重投"],
    "permission_denied": ["越权", "无权限", "权限不足", "跨租户"],
    "unauthenticated": ["未登录", "未认证", "无签名", "签名"],
    "network_failure": ["网络", "不可达", "停机", "停止", "失败", "超时"],
    "boundary": ["边界", "上限", "阈值", "越界", "最长", "最短"],
}


def texts(ac: dict) -> list[str]:
    out = [ac.get("given", ""), ac.get("when", "")]
    then = ac.get("then")
    out.extend(then if isinstance(then, list) else [then or ""])
    return out


def check_card(card: dict) -> dict:
    acs = card.get("acceptance_criteria") or []
    notes = " ".join(card.get("test_notes") or [])
    scenarios = {a.get("scenario") for a in acs}

    vague = []
    for ac in acs:
        for field in texts(ac):
            for w in FORBIDDEN:
                if w in field:
                    vague.append({"ac": ac["id"], "word": w, "text": field})

    missing_triplet = [a["id"] for a in acs if not all(
        [a.get("given"), a.get("when"), a.get("then")])]

    uncovered = []
    for sc in MANDATORY:
        if sc in scenarios:
            continue
        if any(w in notes for w in SCENARIO_WORDS[sc]):
            continue
        uncovered.append(sc)

    ac_ids = [a["id"] for a in acs]
    dup_ac = sorted({x for x in ac_ids if ac_ids.count(x) > 1})

    no_probe = [r["description"] for r in card.get("risks", []) if not r.get("probe")]

    return {
        "id": card["id"],
        "priority": card["priority"],
        "ac_count": len(acs),
        "unambiguous": "fail" if vague else "pass",
        "vague": vague,
        "testable": "fail" if missing_triplet else "pass",
        "missing_triplet": missing_triplet,
        "complete": "fail" if uncovered else "pass",
        "uncovered_scenarios": uncovered,
        "consistent": "pass" if not dup_ac else "fail",
        "dup_ac": dup_ac,
        "feasible": "pass" if not no_probe else "fail",
        "no_probe": no_probe,
        "traceable": "pass" if card.get("source") else "fail",
        "prioritized": "pass" if card.get("priority") and (card["priority"] != "must" or len(acs) >= 2) else "fail",
    }


def main() -> None:
    results = []
    for p in sorted(ROOT.glob("REQ-*.yaml")):
        results.append(check_card(yaml.safe_load(p.read_text())))
    print(json.dumps(results, ensure_ascii=False, indent=2))
    failed = [r["id"] for r in results
              if any(r[k] == "fail" for k in
                     ["unambiguous", "testable", "complete", "consistent", "feasible",
                      "traceable", "prioritized"])]
    print("\nFAILED:", failed or "none")


if __name__ == "__main__":
    main()
