#!/usr/bin/env python3
"""Cross-artifact checks for this project's design bundle.

The skill's validate_bundle.py only validates its own examples, so the project
needs its own equivalent: AC registration, interface claims, decision files,
stack decision refs, and assumption follow-through.
"""
from __future__ import annotations

import sys
from pathlib import Path

import yaml

ROOT = Path("/Users/dedsecczk/Dev/Xingyan-ShortLink-Platform")
REQ = ROOT / ".project/requirements/requirements"
DESIGN = ROOT / ".project/design"


def main() -> int:
    current = yaml.safe_load((DESIGN / "current.yaml").read_text())
    stack = yaml.safe_load((DESIGN / "tech/stack.yaml").read_text())
    ifaces = yaml.safe_load((DESIGN / "tech/interfaces.yaml").read_text())
    model = yaml.safe_load((DESIGN / "tech/data-model.yaml").read_text())

    cards = [yaml.safe_load(p.read_text()) for p in sorted(REQ.glob("REQ-*.yaml"))]
    all_ac = {a["id"] for c in cards for a in c["acceptance_criteria"]}
    registered = {i["acceptance_ref"] for i in current["coverage"]}
    failures: list[str] = []

    missing = sorted(all_ac - registered)
    if missing:
        failures.append(f"AC not registered in coverage: {missing}")
    extra = sorted(registered - all_ac)
    if extra:
        failures.append(f"coverage references unknown AC: {extra}")

    claimed_by_iface = {r for i in ifaces["interfaces"] for r in i["acceptance_refs"]}
    unknown = sorted(claimed_by_iface - registered)
    if unknown:
        failures.append(f"interface claims AC not in coverage: {unknown}")

    for item in current["coverage"]:
        if item["status"] in ("covered", "partial"):
            substance = any(item["covered_by"].get(k) for k in ("interfaces", "entities", "pages"))
            if not substance and item["acceptance_ref"] not in claimed_by_iface:
                failures.append(f"{item['acceptance_ref']} marked {item['status']} but unclaimed")

    adr_files = {p.name.split("-")[0] + "-" + p.name.split("-")[1]
                 for p in (DESIGN / "decisions").glob("ADR-*.md")}
    for ref in current["decisions"]:
        if ref not in adr_files:
            failures.append(f"current.decisions references missing {ref}")
    for sel in stack["selections"]:
        if sel.get("decision_ref") and sel["decision_ref"] not in adr_files:
            failures.append(f"{sel['id']} references missing {sel['decision_ref']}")
        if sel["basis"] != "assumption" and not sel.get("source_ref"):
            failures.append(f"{sel['id']} has basis={sel['basis']} but no source_ref")
        if sel["basis"] == "assumption" and not sel.get("why_assumed"):
            failures.append(f"{sel['id']} assumption without why_assumed")

    for asm in current["assumptions"]:
        if not asm.get("mitigation"):
            failures.append(f"{asm['id']} has no mitigation")

    # interface contract sanity: http needs method+path
    for i in ifaces["interfaces"]:
        if i["kind"] == "http" and not (i.get("method") and i.get("path")):
            failures.append(f"{i['id']} http interface without method/path")
        if i["kind"] == "page" and not i.get("page_ref"):
            failures.append(f"{i['id']} page interface without page_ref")

    print(f"AC total={len(all_ac)} registered={len(registered)} "
          f"interfaces={len(ifaces['interfaces'])} entities={len(model['entities'])}")
    if failures:
        print("CROSS-CHECK FAILED")
        for f in failures:
            print(" -", f)
        return 1
    print("CROSS-CHECK PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
