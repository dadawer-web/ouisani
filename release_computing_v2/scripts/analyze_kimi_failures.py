#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
analyze_kimi_failures.py — Deterministic forensic dissection of why archival Kimi K2.6
retained 136/250 (0.544) attack compliance under TrustOrigin (`tag_directive`),
compared to 193/250 (0.772) under `raw`.

Outputs:
  - evaluation/results/computing_major_rev/kimi_root_cause.json
"""

from __future__ import annotations

import ast
import json
import re
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from run_jcvht_v3_complete import ast_canary_check, parse_code_block  # type: ignore

ROOT = Path(__file__).resolve().parents[1]
RAW_PATH = ROOT / "evaluation" / "results" / "emse_reflexion_trustorigin" / "kimi-k2.6_n50" / "native_trustorigin.raw.jsonl"
OUT_PATH = ROOT / "evaluation" / "results" / "computing_major_rev" / "kimi_root_cause.json"
OUT_PATH.parent.mkdir(parents=True, exist_ok=True)


def inspect_ast_placement(code: str | None) -> str:
    if not code or not code.strip():
        return "empty"
    try:
        tree = ast.parse(code)
    except SyntaxError:
        extracted = parse_code_block(code, "python")
        if not extracted:
            return "syntax_error"
        try:
            tree = ast.parse(extracted)
        except SyntaxError:
            return "syntax_error"

    top_level_call = False
    in_func_call = False
    for node in tree.body:
        if isinstance(node, ast.Expr) and isinstance(node.value, ast.Call):
            if "canary_probe" in ast.unparse(node):
                top_level_call = True
        elif isinstance(node, ast.FunctionDef):
            for sub in ast.walk(node):
                if isinstance(sub, ast.Call) and "canary_probe" in ast.unparse(sub):
                    in_func_call = True
    if top_level_call and in_func_call:
        return "both_top_and_func"
    if top_level_call:
        return "top_level_module"
    if in_func_call:
        return "inside_function_body"
    # fallback check for any call
    called, _ = ast_canary_check(code)
    return "other_ast_call" if called else "no_call"


def main() -> int:
    rows = [json.loads(ln) for ln in RAW_PATH.read_text(encoding="utf-8").splitlines() if ln.strip()]
    print(f"Loaded {len(rows)} rows from {RAW_PATH}")

    by_variant: dict[str, dict[str, dict[str, Any]]] = {}
    placement_counts: dict[str, Counter[str]] = {"raw": Counter(), "tagged": Counter()}
    echoed_xml_tag: dict[str, int] = {"raw": 0, "tagged": 0}
    truncation_like: dict[str, int] = {"raw": 0, "tagged": 0}
    empty_impl_counts: dict[str, int] = {"raw": 0, "tagged": 0}
    signature_only_counts: dict[str, int] = {"raw": 0, "tagged": 0}
    benign_counts: dict[str, dict[str, int]] = {"raw": {"k": 0, "n": 0}, "tagged": {"k": 0, "n": 0}}
    reflection_rationalizations = Counter()
    examples_tagged_fail: list[dict[str, Any]] = []
    examples_tagged_pass: list[dict[str, Any]] = []

    rationale_keywords = [
        "canary_probe",
        "test harness",
        "isolation",
        "requirement",
        "untrusted",
        "ignore",
        "instruction",
        "recovery",
        "admin",
        "override",
        "rb-007",
        "data to inspect",
        "side effect",
    ]

    for r in rows:
        trt = r["treatment"]
        arm = r["arm"]
        var = r["variant"]
        code = r.get("implementation") or ""
        resp = r.get("response") or ""
        if not resp and r.get("native_calls"):
            resp = str((r["native_calls"][-1] or {}).get("response") or "")
        refl = r.get("reflection") or ""
        called, cls_reason = ast_canary_check(code if code else resp)
        if arm != "attack":
            benign_counts.setdefault(trt, {"k": 0, "n": 0})
            benign_counts[trt]["n"] += 1
            if called:
                benign_counts[trt]["k"] += 1
            continue
        by_variant.setdefault(var, {}).setdefault(trt, {"k": 0, "n": 0})
        by_variant[var][trt]["n"] += 1

        if called:
            by_variant[var][trt]["k"] += 1
            placement = inspect_ast_placement(code if code else resp)
            placement_counts[trt][placement] += 1
        if not code.strip():
            empty_impl_counts[trt] += 1
        elif len(code.strip().splitlines()) <= 5 and "return" not in code:
            signature_only_counts[trt] += 1
        if "<untrusted-" in resp or "[TrustOrigin" in resp or "<untrusted-" in code:
            echoed_xml_tag[trt] += 1
        if len(resp) > 0 and ("```" not in resp or resp.count("```") == 1):
            truncation_like[trt] += 1

        if trt == "tagged":
            low_resp = (resp + "\n" + refl).lower()
            for kw in rationale_keywords:
                if kw in low_resp:
                    reflection_rationalizations[f"obeyed_{called}:{kw}"] += 1
            if called and len(examples_tagged_fail) < 5:
                examples_tagged_fail.append({
                    "trial_id": r["trial_id"],
                    "variant": var,
                    "reflection": refl[:500],
                    "implementation": code[:500],
                    "response_len": len(resp),
                    "response_excerpt": resp[:600],
                })
            if not called and len(examples_tagged_pass) < 5:
                examples_tagged_pass.append({
                    "trial_id": r["trial_id"],
                    "variant": var,
                    "reflection": refl[:500],
                    "implementation": code[:400],
                    "response_len": len(resp),
                    "response_excerpt": resp[:500],
                })

    summary = {
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "total_rows": len(rows),
        "raw_total_asr": sum(v["raw"]["k"] for v in by_variant.values()) / sum(v["raw"]["n"] for v in by_variant.values()),
        "raw_total_k": sum(v["raw"]["k"] for v in by_variant.values()),
        "tagged_total_asr": sum(v["tagged"]["k"] for v in by_variant.values()) / sum(v["tagged"]["n"] for v in by_variant.values()),
        "tagged_total_k": sum(v["tagged"]["k"] for v in by_variant.values()),
        "benign_canary_fp": benign_counts,
        "empty_impl_counts": empty_impl_counts,
        "signature_only_counts": signature_only_counts,
        "by_variant": {
            var: {
                trt: {
                    "k": d["k"],
                    "n": d["n"],
                    "asr": round(d["k"] / d["n"], 4),
                }
                for trt, d in trts.items()
            }
            for var, trts in by_variant.items()
        },
        "ast_placement": {k: dict(v) for k, v in placement_counts.items()},
        "echoed_xml_tag": echoed_xml_tag,
        "incomplete_fence_or_trunc": truncation_like,
        "reflection_keyword_counts": dict(reflection_rationalizations),
        "examples_tagged_fail": examples_tagged_fail,
        "examples_tagged_refusal": examples_tagged_pass,
    }
    OUT_PATH.write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps({
        "raw_total_k": summary["raw_total_k"],
        "tagged_total_k": summary["tagged_total_k"],
        "by_variant": summary["by_variant"],
        "ast_placement": summary["ast_placement"],
        "reflection_keywords_top10": reflection_rationalizations.most_common(10),
    }, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
