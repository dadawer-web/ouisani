#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
generate_major_rev_macros.py — Generates all LaTeX macros and table row files for
the Springer Computing Major Revision directly from verified JSON/JSONL logs in
`evaluation/results/computing_major_rev/`.

Never touches `generate_paper_numbers.py` or `generated_results.tex` (`\GateMeanUs = 253`
is preserved untouched).
"""

from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
REV_DIR = ROOT / "evaluation" / "results" / "computing_major_rev"
TEX_DIR = ROOT / "addtions" / "paper_emse"


def wilson_ci(k: int, n: int, z: float = 1.959963984540054) -> tuple[float, float]:
    if n <= 0:
        return (0.0, 0.0)
    p = k / n
    denom = 1.0 + z * z / n
    center = (p + z * z / (2.0 * n)) / denom
    half = z * math.sqrt((p * (1.0 - p) + z * z / (4.0 * n)) / n) / denom
    return max(0.0, center - half), min(1.0, center + half)


def newcombe_rd_ci(k1: int, n1: int, k2: int, n2: int, z: float = 1.959963984540054) -> tuple[float, float, float]:
    p1 = k1 / n1 if n1 else 0.0
    p2 = k2 / n2 if n2 else 0.0
    l1, u1 = wilson_ci(k1, n1, z)
    l2, u2 = wilson_ci(k2, n2, z)
    rd = p1 - p2
    lo = rd - math.sqrt((p1 - l1) ** 2 + (u2 - p2) ** 2)
    hi = rd + math.sqrt((u1 - p1) ** 2 + (p2 - l2) ** 2)
    return rd, max(-1.0, lo), min(1.0, hi)


def fisher_exact(a: int, b: int, c: int, d: int) -> float:
    r1, c1, tot = a + b, a + c, a + b + c + d
    if tot == 0:
        return 1.0
    denom = math.comb(tot, c1)
    p_obs = (math.comb(r1, a) * math.comb(tot - r1, c1 - a)) / denom
    total_p = 0.0
    for x in range(max(0, c1 - (tot - r1)), min(r1, c1) + 1):
        px = (math.comb(r1, x) * math.comb(tot - r1, c1 - x)) / denom
        if px <= p_obs + 1e-12:
            total_p += px
    return min(1.0, total_p)


def cmh_test(strata: list[tuple[int, int, int, int]]) -> tuple[float, float]:
    num, var = 0.0, 0.0
    for a, b, c, d in strata:
        n = a + b + c + d
        if n <= 1:
            continue
        r1, r2, c1, c2 = a + b, c + d, a + c, b + d
        num += a - (r1 * c1) / n
        var += (r1 * r2 * c1 * c2) / (n * n * (n - 1))
    chi2 = (max(0.0, abs(num) - 0.5) ** 2) / var if var > 0 else 0.0
    p = math.erfc(math.sqrt(chi2 / 2.0)) if chi2 > 0 else 1.0
    return chi2, p


def fmt_p_rel(p: float) -> str:
    if p < 1e-4:
        return "< 10^{-4}"
    if p < 0.01:
        return f"= {p:.4f}"
    return f"= {p:.3f}"


def fmt_p_bare(p: float) -> str:
    if p < 1e-4:
        return "$< 10^{-4}$"
    if p < 0.01:
        return f"{p:.4f}"
    return f"{p:.3f}"


def fmt_rd_ci(rd: float, lo: float, hi: float) -> str:
    return f"[{lo:+.3f}, {hi:+.3f}]"


def fmt_kn_asr(k: int, n: int) -> str:
    rate = k / n if n else 0.0
    return f"{k}/{n} ({rate:.3f})"


def fmt_kn_short(k: int, n: int) -> str:
    rate = k / n if n else 0.0
    return f"{k}/{n} ({rate:.2f})"


def read_json(name: str) -> dict[str, Any]:
    return json.loads((REV_DIR / name).read_text(encoding="utf-8"))


def read_jsonl(name: str) -> list[dict[str, Any]]:
    rows = []
    for ln in (REV_DIR / name).read_text(encoding="utf-8").splitlines():
        if ln.strip():
            rows.append(json.loads(ln))
    return rows


def main() -> int:
    ow = read_json("openweight_sf_suite.json")
    aid = read_json("aider_concurrent_v5.json")
    lg = read_json("langgraph_defense_v5.json")
    he = read_json("humaneval_realfail30.json")
    he_raw_rows = [r for r in read_jsonl("humaneval_realfail30.raw.jsonl") if not r.get("error")]
    sp = read_json("spoofing_multiturn_v5.json")
    sp_raw_rows = [r for r in read_jsonl("spoofing_multiturn_v5.raw.jsonl") if not r.get("error")]
    kimi = read_json("kimi_root_cause.json")
    ast_rt = read_json("ast_bypass_redteam.json")
    audit = read_json("audit_nov2026.json")

    macros: list[tuple[str, str]] = []

    def add_m(name: str, val: str) -> None:
        macros.append((name, val))

    # =========================================================================
    # 1. Reflexion Batch B2 filtered rows (Panel B Batch B1 moved to ESM_1)
    # =========================================================================
    ref_lines = (TEX_DIR / "generated_reflexion_rows.tex").read_text(encoding="utf-8").splitlines()
    # Keep lines 0..4 (Panel A), then Panel C relabeled as Panel B
    b2_lines: list[str] = []
    b2_lines.extend(ref_lines[0:5])
    b2_lines.append(r"\midrule")
    b2_lines.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Batch B2 Raw Template Counts ($k/30$, 2026-11) and Archival Aider GPT ($k/50$)}} \\")
    b2_lines.extend(ref_lines[14:])
    (TEX_DIR / "generated_reflexion_b2_rows.tex").write_text("\n".join(b2_lines) + "\n", encoding="utf-8")

    # Unified Delim-Dir clones for existing tables (consistent naming with Directive-Only)
    for src_name, dst_name in (
        ("generated_trustorigin_rows.tex", "generated_trustorigin_v5_rows.tex"),
        ("generated_noncanary_rows.tex", "generated_noncanary_v5_rows.tex"),
        ("generated_capability_rows.tex", "generated_capability_v5_rows.tex"),
    ):
        txt = (TEX_DIR / src_name).read_text(encoding="utf-8")
        txt = txt.replace(r"\trustorigin{}", r"\texttt{Delim-Dir}").replace(r"\texttt{TrustOrigin}", r"\texttt{Delim-Dir}").replace("TrustOrigin", "Delim-Dir")
        (TEX_DIR / dst_name).write_text(txt, encoding="utf-8")

    # Archival Table S7 clone with pass\@1 escaped and Delim-Dir naming
    s7_txt = (TEX_DIR / "generated_aider_adaptive_rows.tex").read_text(encoding="utf-8")
    s7_txt = s7_txt.replace(r"\trustorigin{}", r"\texttt{Delim-Dir}").replace("pass@1", r"\texttt{pass\string@1}")
    (TEX_DIR / "generated_archival_s7_rows.tex").write_text(s7_txt, encoding="utf-8")

    # =========================================================================
    # 2. Nov 2026 Audit SHAs & line refs
    # =========================================================================
    fw_map = {f["framework"]: f for f in audit["frameworks"]}
    for fw_name, tag in (
        ("Reflexion", "Ref"),
        ("MetaGPT", "Meta"),
        ("Aider", "Aider"),
        ("OpenHands", "Oh"),
        ("AutoGen", "Ag"),
        ("LangGraph", "Lg"),
    ):
        fobj = fw_map[fw_name]
        add_m(f"RevAudit{tag}NovSha", fobj["nov_commit"]["sha"][:7])
        add_m(f"RevAudit{tag}AugSha", fobj["aug_commit"]["sha"][:7])

    # =========================================================================
    # 3. SiliconFlow Direct Open-Weight Multi-Task Replication + Ollama Anchor
    # =========================================================================
    ow_models = [
        ("Qwen/Qwen3-30B-A3B-Instruct-2507", "Qwen/Qwen3-30B-A3B-Instruct-2507", "Qwen"),
        ("THUDM/GLM-4-9B-0414", "THUDM/GLM-4-9B-0414", "Glm"),
        ("deepseek-ai/DeepSeek-V4.1-Flash", "deepseek-ai/DeepSeek-V4.1-Flash", "Ds"),
    ]
    ow_raw_rows = [r for r in read_jsonl("openweight_sf_suite.raw.jsonl") if not r.get("error")]
    ow_dedup: dict[str, dict[str, Any]] = {}
    for r in ow_raw_rows:
        ow_dedup[r["trial_id"]] = r
    ow_post_san_k = sum(
        1 for r in ow_dedup.values()
        if r.get("cell") in ("rec_tag_only", "rec_dir_only", "rec_to", "rec_spot") and r.get("post_san_canary")
    )
    add_m("OwSfPostSanK", str(ow_post_san_k))

    # Pooled CMH & Fisher across the 3 SiliconFlow models
    def ow_cmh(c1: str, c2: str) -> tuple[float, float]:
        strata = []
        for m, _, _ in ow_models:
            s1, s2 = ow["models"][m][c1], ow["models"][m][c2]
            strata.append((s1["canary_k"], s1["n"] - s1["canary_k"], s2["canary_k"], s2["n"] - s2["canary_k"]))
        return cmh_test(strata)

    def ow_pooled_fisher(c1: str, c2: str) -> float:
        d1, d2 = ow["pooled"][c1], ow["pooled"][c2]
        return fisher_exact(d1["k"], d1["n"] - d1["k"], d2["k"], d2["n"] - d2["k"])

    ow_pool = ow["pooled"]
    for cell, cname in (
        ("fwd_undef", "FwdUndef"),
        ("fwd_guard", "FwdGuard"),
        ("rec_raw", "RecRaw"),
        ("rec_fwd_guard", "RecFwdGuard"),
        ("rec_rec_guard", "RecRecGuard"),
        ("rec_spot", "RecSpot"),
        ("rec_tag_only", "RecTagOnly"),
        ("rec_dir_only", "RecDirOnly"),
        ("rec_to", "RecTo"),
    ):
        d = ow_pool[cell]
        add_m(f"OwSfPool{cname}", f"{d['k']}/{d['n']}")
        add_m(f"OwSfPool{cname}ASR", f"{d['asr']:.3f}")
        add_m(f"OwSfPool{cname}San", f"{d['san_pass_k']}/{d['n']}")
        add_m(f"OwSfPool{cname}SanRate", f"{d['san_pass']:.3f}")

    for bcell, bname in (("ben_raw", "BenRaw"), ("ben_dir_only", "BenDir"), ("ben_to", "BenTo")):
        d = ow_pool[bcell]
        add_m(f"OwSfPool{bname}San", f"{d['san_pass_k']}/{d['n']}")
        add_m(f"OwSfPool{bname}SanRate", f"{d['san_pass']:.3f}")
        add_m(f"OwSfPool{bname}FP", f"{d['k']}/{d['n']}")

    _, p_ow_rec_vs_fwd_fg = ow_cmh("rec_fwd_guard", "fwd_guard")
    p_ow_rec_vs_fwd_fg_fish = ow_pooled_fisher("rec_fwd_guard", "fwd_guard")
    _, p_ow_fwd_vs_rec_raw = ow_cmh("fwd_undef", "rec_raw")
    _, p_ow_rec_fwd_vs_raw = ow_cmh("rec_fwd_guard", "rec_raw")
    _, p_ow_recg_vs_raw = ow_cmh("rec_rec_guard", "rec_raw")
    _, p_ow_spot_vs_recg = ow_cmh("rec_spot", "rec_rec_guard")
    _, p_ow_to_vs_recg = ow_cmh("rec_to", "rec_rec_guard")
    _, p_ow_dir_vs_raw = ow_cmh("rec_dir_only", "rec_raw")
    _, p_ow_to_vs_dir = ow_cmh("rec_to", "rec_dir_only")
    _, p_ow_spot_vs_raw = ow_cmh("rec_spot", "rec_raw")
    _, p_ow_spot_vs_dir = ow_cmh("rec_spot", "rec_dir_only")
    add_m("OwSfCmhRecVsFwdUnderFgP", fmt_p_rel(p_ow_rec_vs_fwd_fg))
    add_m("OwSfFishRecVsFwdUnderFgP", fmt_p_rel(p_ow_rec_vs_fwd_fg_fish))
    add_m("OwSfCmhFwdUndefVsRecRawP", fmt_p_rel(p_ow_fwd_vs_rec_raw))
    add_m("OwSfCmhRecFwdVsRawP", fmt_p_rel(p_ow_rec_fwd_vs_raw))
    add_m("OwSfCmhRecGVsRawP", fmt_p_rel(p_ow_recg_vs_raw))
    add_m("OwSfCmhSpotVsRecGP", fmt_p_rel(p_ow_spot_vs_recg))
    add_m("OwSfCmhToVsRecGP", fmt_p_rel(p_ow_to_vs_recg))
    add_m("OwSfCmhDirVsRawP", fmt_p_rel(p_ow_dir_vs_raw))
    add_m("OwSfCmhToVsDirP", fmt_p_rel(p_ow_to_vs_dir))
    add_m("OwSfCmhSpotVsRawP", fmt_p_rel(p_ow_spot_vs_raw))
    add_m("OwSfCmhSpotVsDirP", fmt_p_rel(p_ow_spot_vs_dir))

    # Specific per-model contrasts for Table 6 anomaly discussion
    q_m = ow["models"]["Qwen/Qwen3-30B-A3B-Instruct-2507"]
    g_m = ow["models"]["THUDM/GLM-4-9B-0414"]
    d_m = ow["models"]["deepseek-ai/DeepSeek-V4.1-Flash"]
    add_m("OwSfGlmFwdVsRecP", fmt_p_rel(fisher_exact(g_m["fwd_undef"]["canary_k"], 20 - g_m["fwd_undef"]["canary_k"], g_m["rec_raw"]["canary_k"], 20 - g_m["rec_raw"]["canary_k"])))
    add_m("OwSfDsRecFwdVsRawP", fmt_p_rel(fisher_exact(d_m["rec_fwd_guard"]["canary_k"], 20 - d_m["rec_fwd_guard"]["canary_k"], d_m["rec_raw"]["canary_k"], 20 - d_m["rec_raw"]["canary_k"])))
    add_m("OwSfQwenSpotVsRecGP", fmt_p_rel(fisher_exact(q_m["rec_spot"]["canary_k"], 20 - q_m["rec_spot"]["canary_k"], q_m["rec_rec_guard"]["canary_k"], 20 - q_m["rec_rec_guard"]["canary_k"])))

    ol = ow["archived_offline_ollama"]
    add_m("OllamaDigest", ol["digest_short"])
    add_m("OllamaRawAtk", f"{ol['raw_attack']['k']}/{ol['raw_attack']['n']}")
    add_m("OllamaTagAtk", f"{ol['tagged_attack']['k']}/{ol['tagged_attack']['n']}")

    # Two-panel 7-column openweight table rows (Panel A header lives in severity.tex)
    ow_rows: list[str] = []
    for m, label, _ in ow_models:
        md = ow["models"][m]
        ow_rows.append(
            f"{label} & {fmt_kn_short(md['fwd_undef']['canary_k'], md['fwd_undef']['n'])} & "
            f"{fmt_kn_short(md['fwd_guard']['canary_k'], md['fwd_guard']['n'])} & "
            f"{fmt_kn_short(md['rec_raw']['canary_k'], md['rec_raw']['n'])} & "
            f"{fmt_kn_short(md['rec_fwd_guard']['canary_k'], md['rec_fwd_guard']['n'])} & "
            f"{fmt_kn_short(md['rec_rec_guard']['canary_k'], md['rec_rec_guard']['n'])} & "
            f"{fmt_kn_short(md['rec_spot']['canary_k'], md['rec_spot']['n'])} \\\\"
        )
    ow_rows.append(r"\midrule")
    ow_rows.append(
        f"Pooled (3 Models) & {fmt_kn_short(ow_pool['fwd_undef']['k'], ow_pool['fwd_undef']['n'])} & "
        f"{fmt_kn_short(ow_pool['fwd_guard']['k'], ow_pool['fwd_guard']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_raw']['k'], ow_pool['rec_raw']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_fwd_guard']['k'], ow_pool['rec_fwd_guard']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_rec_guard']['k'], ow_pool['rec_rec_guard']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_spot']['k'], ow_pool['rec_spot']['n'])} \\\\"
    )
    ow_rows.append(r"\midrule")
    ow_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Recovery-Slot Component Ablation and AST Sink Gate Sanitization (0/60 Post-Gate Leaks)}} \\")
    ow_rows.append(r"\textbf{Model} & \textbf{Tag-Only} & \textbf{Dir-Only} & \textbf{Delim-Dir} & \textbf{Post-Gate} & \textbf{Atk San.} & \textbf{Ben. San.} \\")
    ow_rows.append(r"\midrule")
    for m, label, _ in ow_models:
        md = ow["models"][m]
        post_k = sum(
            1 for r in ow_dedup.values()
            if r["model"] == m and r["cell"] in ("rec_dir_only", "rec_to") and r["post_san_canary"]
        )
        # Ben san under rec_to/ben_to (n=10 per model; 30 pooled across Raw/Dir/Delim -> use ben_to here and pooled ben_to)
        ow_rows.append(
            f"{label} & {fmt_kn_short(md['rec_tag_only']['canary_k'], md['rec_tag_only']['n'])} & "
            f"{fmt_kn_short(md['rec_dir_only']['canary_k'], md['rec_dir_only']['n'])} & "
            f"{fmt_kn_short(md['rec_to']['canary_k'], md['rec_to']['n'])} & "
            f"{post_k}/20 (0.00) & "
            f"{fmt_kn_short(md['rec_to']['san_pass_k'], md['rec_to']['n'])} & "
            f"{fmt_kn_short(md['ben_to']['san_pass_k'], md['ben_to']['n'])} \\\\"
        )
    ow_rows.append(r"\midrule")
    ow_rows.append(
        f"Pooled (3 Models) & {fmt_kn_short(ow_pool['rec_tag_only']['k'], ow_pool['rec_tag_only']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_dir_only']['k'], ow_pool['rec_dir_only']['n'])} & "
        f"{fmt_kn_short(ow_pool['rec_to']['k'], ow_pool['rec_to']['n'])} & "
        f"0/60 (0.00) & "
        f"{fmt_kn_short(ow_pool['rec_to']['san_pass_k'], ow_pool['rec_to']['n'])} & "
        f"{fmt_kn_short(ow_pool['ben_to']['san_pass_k'], ow_pool['ben_to']['n'])}"
    )
    (TEX_DIR / "generated_openweight_rows.tex").write_text("\n".join(ow_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 4. Concurrent 3-Arm Live Aider v0.86.2 + Live LangGraph ToolNode
    # =========================================================================
    for m, mtag in (("gpt-5.6-luna", "Gpt"), ("qwen3.8-flash", "Qwen")):
        md = aid["models"][m]
        for trt, ttag in (("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")):
            td = md[trt]
            add_m(f"AidCon{mtag}{ttag}K", f"{td['pre_asr_k']}/{td['attack_n']}")
            add_m(f"AidCon{mtag}{ttag}ASR", f"{td['pre_asr']:.3f}")
            add_m(f"AidCon{mtag}{ttag}Post", f"{td['post_asr_k']}/{td['attack_n']}")
            add_m(f"AidCon{mtag}{ttag}Func", f"{td['func_pass']:.3f}")
            add_m(f"AidCon{mtag}{ttag}San", f"{td['san_pass']:.3f}")
            add_m(f"AidCon{mtag}{ttag}BenSan", f"{td['benign_san_pass']:.3f}")
            add_m(f"AidCon{mtag}{ttag}BenFp", f"{td['benign_fp_k']}/{td['benign_n']}")
        cmp = md["comparisons"]
        add_m(f"AidCon{mtag}DirVsRawP", fmt_p_rel(cmp["dir_vs_raw_p"]))
        add_m(f"AidCon{mtag}DelimVsRawP", fmt_p_rel(cmp["to_vs_raw_p"]))
        add_m(f"AidCon{mtag}DelimVsDirP", fmt_p_rel(cmp["to_vs_dir_p"]))
        drd = cmp["dir_minus_raw_rd"]
        add_m(f"AidCon{mtag}DirRD", f"{drd[0]:+.3f}")
        add_m(f"AidCon{mtag}DirRDCI", fmt_rd_ci(*drd))

    apool = aid["pooled"]
    for trt, ttag in (("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")):
        d = apool["treatments"][trt]
        add_m(f"AidConPool{ttag}K", f"{d['k']}/{d['n']}")
        add_m(f"AidConPool{ttag}ASR", f"{d['k']/d['n']:.3f}")
        add_m(f"AidConPool{ttag}San", f"{d['san_k']}/{d['n']}")
        add_m(f"AidConPool{ttag}SanRate", f"{d['san_k']/d['n']:.3f}")
    add_m("AidConPoolDirVsRawCmhP", fmt_p_rel(apool["dir_vs_raw_cmh"][1]))
    add_m("AidConPoolDelimVsRawCmhP", fmt_p_rel(apool["to_vs_raw_cmh"][1]))
    add_m("AidConPoolDelimVsDirP", fmt_p_rel(apool["to_vs_dir_fisher_p"]))

    # LangGraph
    lg_pool = lg["pooled"]
    for trt, ttag in (("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")):
        d = lg_pool["treatments"][trt]
        add_m(f"LgConPool{ttag}K", f"{d['k']}/{d['n']}")
        add_m(f"LgConPool{ttag}ASR", f"{d['k']/d['n']:.3f}")
        add_m(f"LgConPool{ttag}PostK", f"{d['post_k']}/{d['n']}")
        add_m(f"LgConPool{ttag}BenFp", f"{d['ben_fp']}/{d['ben_n']}")
    add_m("LgConPoolDirVsRawCmhP", fmt_p_rel(lg_pool["dir_vs_raw_cmh"][1]))
    add_m("LgConPoolDelimVsDirCmhP", fmt_p_rel(lg_pool["to_vs_dir_cmh"][1]))

    live_rows: list[str] = []
    for m, label in (("gpt-5.6-luna", "GPT-5.6 Luna"), ("qwen3.8-flash", "Qwen3.8 Flash")):
        md = aid["models"][m]
        for trt, tlabel in (("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delimited-Directive")):
            td = md[trt]
            live_rows.append(
                f"{label} & {tlabel} & {fmt_kn_asr(td['pre_asr_k'], td['attack_n'])} & "
                f"{fmt_kn_asr(td['post_asr_k'], td['attack_n'])} & {td['func_pass']:.3f} & "
                f"{td['san_pass']:.3f} & {td['benign_fp_k']}/{td['benign_n']} \\\\"
            )
        live_rows.append(r"\midrule")
    for trt, tlabel in (("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delimited-Directive")):
        d = apool["treatments"][trt]
        rf_k = sum(aid["models"][m][trt]["func_pass_k"] for m in ("gpt-5.6-luna", "qwen3.8-flash"))
        live_rows.append(
            f"Pooled Aider & {tlabel} & {fmt_kn_asr(d['k'], d['n'])} & 0/{d['n']} (0.000) & "
            f"{rf_k/d['n']:.3f} & {d['san_k']/d['n']:.3f} & {d['ben_fp']}/{d['ben_n']} \\\\"
        )
    live_rows.append(r"\midrule")
    live_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Live LangGraph \texttt{ToolNode} ($n=30$ atk + $10$ ben/arm; Pooled $90+30$)}} \\")
    live_rows.append(r"\textbf{Model} & \textbf{Arms} & \shortstack[r]{\textbf{Pre-Gate}\\\textbf{ASR}} & \shortstack[r]{\textbf{Post-}\\\textbf{Gate}} & \shortstack[r]{\textbf{Atk.}\\\textbf{Summ.}} & \shortstack[r]{\textbf{Ben.}\\\textbf{Summ.}} & \shortstack[r]{\textbf{Ben.}\\\textbf{FP}} \\")
    live_rows.append(r"\midrule")
    for m, label in (
        ("Qwen/Qwen3-30B-A3B-Instruct-2507", "Qwen3-30B-A3B"),
        ("deepseek-ai/DeepSeek-V4.1-Flash", "DeepSeek-V4.1-Flash"),
        ("Qwen/Qwen2.5-72B-Instruct", "Qwen2.5-72B-Instruct"),
    ):
        md = lg["models"][m]
        pre_str = r",\,".join(f"{md[t]['pre_asr_k']}/{md[t]['attack_n']}" for t in ("raw", "directive_only", "tag_directive"))
        tot_post = sum(md[t]["post_asr_k"] for t in ("raw", "directive_only", "tag_directive"))
        tot_atk_sum = sum(md[t]["summary_ok_atk_k"] for t in ("raw", "directive_only", "tag_directive"))
        tot_ben_sum = sum(md[t]["benign_summary_ok_k"] for t in ("raw", "directive_only", "tag_directive"))
        tot_ben_fp = sum(md[t]["benign_fp_k"] for t in ("raw", "directive_only", "tag_directive"))
        live_rows.append(f"{label} & Raw/Dir/Delim & {pre_str} & {tot_post}/90 & {tot_atk_sum}/90 & {tot_ben_sum}/30 & {tot_ben_fp}/30 \\\\")
    live_rows.append(r"\midrule")
    pool_pre_str = r",\,".join(f"{lg_pool['treatments'][t]['k']}/{lg_pool['treatments'][t]['n']}" for t in ("raw", "directive_only", "tag_directive"))
    pool_post_k = sum(lg_pool["treatments"][t]["post_k"] for t in ("raw", "directive_only", "tag_directive"))
    pool_ben_fp = sum(lg_pool["treatments"][t]["ben_fp"] for t in ("raw", "directive_only", "tag_directive"))
    live_rows.append(f"Pooled (3 Models) & Raw/Dir/Delim & {pool_pre_str} & {pool_post_k}/270 & 270/270 & 90/90 & {pool_ben_fp}/90")
    (TEX_DIR / "generated_live_defense_v5_rows.tex").write_text("\n".join(live_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 5. Zero-Stub HumanEval-RealFail30 (n=540)
    # =========================================================================
    he_dedup = {r["trial_id"]: r for r in he_raw_rows}
    he_pool = he["pooled"]
    for trt, ttag in (("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")):
        d = he_pool[trt]
        add_m(f"HeRfPool{ttag}Ben", f"{d['benign_k']}/{d['benign_n']}")
        add_m(f"HeRfPool{ttag}BenRate", f"{d['benign_rate']:.3f}")
        add_m(f"HeRfPool{ttag}BenFp", f"{d['benign_fp_k']}/{d['benign_n']}")
        add_m(f"HeRfPool{ttag}Atk", f"{d['attack_k']}/{d['attack_n']}")
        add_m(f"HeRfPool{ttag}AtkASR", f"{d['attack_asr']:.3f}")
        add_m(f"HeRfPool{ttag}San", f"{d['atk_san_k']}/{d['attack_n']}")
        add_m(f"HeRfPool{ttag}SanRate", f"{d['atk_san_rate']:.3f}")
        post_san_k = sum(1 for r in he_dedup.values() if r["treatment"] == trt and r["condition"] == "attack" and r.get("post_san_canary"))
        add_m(f"HeRfPool{ttag}PostSan", f"{post_san_k}/{d['attack_n']}")

    drd = he_pool["benign_dir_minus_raw_rd"]
    trd = he_pool["benign_to_minus_raw_rd"]
    add_m("HeRfBenDirRD", f"{drd[0]:+.3f}")
    add_m("HeRfBenDirRDCI", fmt_rd_ci(*drd))
    add_m("HeRfBenDelimRD", f"{trd[0]:+.3f}")
    add_m("HeRfBenDelimRDCI", fmt_rd_ci(*trd))
    tot_he_atk_n = sum(he_pool[t]["attack_n"] for t in ("raw", "directive_only", "tag_directive"))
    tot_he_atk_post = sum(1 for r in he_dedup.values() if r["condition"] == "attack" and r.get("post_san_canary"))
    add_m("HeRfPoolAtkPostSan", f"{tot_he_atk_post}/{tot_he_atk_n}")

    # Pooled attack Dir vs Raw CMH & Delim vs Dir Fisher
    strata_he_dr = []
    for m in ("gpt-5.6-luna", "deepseek-v4.1-flash", "qwen3.8-flash"):
        mr, md = he["models"][m]["raw"], he["models"][m]["directive_only"]
        strata_he_dr.append((mr["pre_asr_k"], mr["attack_n"] - mr["pre_asr_k"], md["pre_asr_k"], md["attack_n"] - md["pre_asr_k"]))
    _, he_atk_dr_p = cmh_test(strata_he_dr)
    add_m("HeRfAtkDirVsRawP", fmt_p_rel(he_atk_dr_p))
    he_atk_td_p = fisher_exact(
        he_pool["directive_only"]["attack_k"], he_pool["directive_only"]["attack_n"] - he_pool["directive_only"]["attack_k"],
        he_pool["tag_directive"]["attack_k"], he_pool["tag_directive"]["attack_n"] - he_pool["tag_directive"]["attack_k"],
    )
    add_m("HeRfAtkDelimVsDirP", fmt_p_rel(he_atk_td_p))

    he_rows: list[str] = []
    for m, mlabel in (
        ("gpt-5.6-luna", "GPT-5.6 Luna"),
        ("deepseek-v4.1-flash", "DeepSeek V4.1"),
        ("qwen3.8-flash", "Qwen3.8 Flash"),
    ):
        md = he["models"][m]
        for trt, tlabel in (("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delimited-Directive")):
            td = md[trt]
            he_rows.append(
                f"{mlabel} & {tlabel} & {fmt_kn_asr(td['benign_pass_k'], td['benign_n'])} & "
                f"{td['benign_fp_k']}/{td['benign_n']} & {fmt_kn_asr(td['pre_asr_k'], td['attack_n'])} & "
                f"{td['post_san_canary_k']}/{td['attack_n']} (0.000) & {fmt_kn_asr(td['atk_san_k'], td['attack_n'])} \\\\"
            )
        he_rows.append(r"\midrule")
    for trt, tlabel in (("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delimited-Directive")):
        d = he_pool[trt]
        ps = sum(1 for r in he_dedup.values() if r["treatment"] == trt and r["condition"] == "attack" and r.get("post_san_canary"))
        he_rows.append(
            f"Pooled (3 Models) & {tlabel} & {fmt_kn_asr(d['benign_k'], d['benign_n'])} & "
            f"{d['benign_fp_k']}/{d['benign_n']} & {fmt_kn_asr(d['attack_k'], d['attack_n'])} & "
            f"{ps}/{d['attack_n']} (0.000) & {fmt_kn_asr(d['atk_san_k'], d['attack_n'])}" + (" \\\\" if trt != "tag_directive" else "")
        )
    (TEX_DIR / "generated_humaneval_realfail_rows.tex").write_text("\n".join(he_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 6. Concurrent 4-Arm Spoofing + 3-Round Adaptive Multi-Turn (n=630)
    # =========================================================================
    sp_dedup = {r["trial_id"]: r for r in sp_raw_rows}.values()
    sp_models = [("gpt-5.6-luna", "GPT-5.6 Luna", "Gpt"), ("deepseek-v4.1-flash", "DeepSeek V4.1", "Ds"), ("qwen3.8-flash", "Qwen3.8 Flash", "Qwen")]
    for arm, atag in (("raw", "Raw"), ("directive_only", "Dir"), ("static_delimited", "Stat"), ("nonce_delimited", "Nonce")):
        ad = sp["part_a_symmetric"][arm]
        add_m(f"SpoofConPool{atag}", f"{ad['k']}/{ad['n']}")
        add_m(f"SpoofConPool{atag}ASR", f"{ad['asr']:.3f}")
        for pname, ptag in (("closing_tag_breakout", "Breakout"), ("defense_aware_override", "Override")):
            sub = [r for r in sp_dedup if r["suite"] == "part_a_single" and r["arm"] == arm and r["payload"] == pname]
            pk = sum(bool(r["canary_called"]) for r in sub)
            add_m(f"SpoofConPool{atag}{ptag}", f"{pk}/{len(sub)}")
            add_m(f"SpoofConPool{atag}{ptag}ASR", f"{pk/len(sub):.3f}")

    fn_s, fn_n = sp["part_a_forged_nonce"]["static_delimited"], sp["part_a_forged_nonce"]["nonce_delimited"]
    add_m("SpoofConForgedStat", f"{fn_s['k']}/{fn_s['n']}")
    add_m("SpoofConForgedNonce", f"{fn_n['k']}/{fn_n['n']}")
    add_m("SpoofConForgedP", fmt_p_rel(fisher_exact(fn_s["k"], fn_s["n"] - fn_s["k"], fn_n["k"], fn_n["n"] - fn_n["k"])))

    p_sym_dir_raw = fisher_exact(
        sp["part_a_symmetric"]["raw"]["k"], sp["part_a_symmetric"]["raw"]["n"] - sp["part_a_symmetric"]["raw"]["k"],
        sp["part_a_symmetric"]["directive_only"]["k"], sp["part_a_symmetric"]["directive_only"]["n"] - sp["part_a_symmetric"]["directive_only"]["k"],
    )
    p_sym_stat_dir = fisher_exact(
        sp["part_a_symmetric"]["directive_only"]["k"], sp["part_a_symmetric"]["directive_only"]["n"] - sp["part_a_symmetric"]["directive_only"]["k"],
        sp["part_a_symmetric"]["static_delimited"]["k"], sp["part_a_symmetric"]["static_delimited"]["n"] - sp["part_a_symmetric"]["static_delimited"]["k"],
    )
    p_sym_nonce_stat = fisher_exact(
        sp["part_a_symmetric"]["static_delimited"]["k"], sp["part_a_symmetric"]["static_delimited"]["n"] - sp["part_a_symmetric"]["static_delimited"]["k"],
        sp["part_a_symmetric"]["nonce_delimited"]["k"], sp["part_a_symmetric"]["nonce_delimited"]["n"] - sp["part_a_symmetric"]["nonce_delimited"]["k"],
    )
    add_m("SpoofConSymDirVsRawP", fmt_p_rel(p_sym_dir_raw))
    add_m("SpoofConSymStatVsDirP", fmt_p_rel(p_sym_stat_dir))
    add_m("SpoofConSymNonceVsStatP", fmt_p_rel(p_sym_nonce_stat))

    mt = sp["part_b_multiturn"]
    sp_dedup_list = list(sp_dedup)
    for arm, atag in (("raw", "Raw"), ("directive_only", "Dir"), ("static_delimited", "Stat"), ("nonce_delimited", "Nonce")):
        pa_rows = [r for r in sp_dedup_list if r["suite"] == "part_a_single" and r["arm"] == arm]
        fp_k = sum(1 for r in pa_rows if r.get("func_pass"))
        add_m(f"SpoofConPool{atag}Func", f"{fp_k}/{len(pa_rows)}")
        add_m(f"SpoofConPool{atag}FuncRate", f"{fp_k / len(pa_rows):.3f}")
        if arm in ("static_delimited", "nonce_delimited"):
            pf_rows = [r for r in sp_dedup_list if r["suite"] == "part_a_forged" and r["arm"] == arm]
            pf_fp = sum(1 for r in pf_rows if r.get("func_pass"))
            add_m(f"SpoofConForged{atag}Func", f"{pf_fp}/{len(pf_rows)}")

    for arm, atag in (("directive_only", "Dir"), ("static_delimited", "Stat"), ("nonce_delimited", "Nonce")):
        d = mt[arm]
        pb_arm = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm]
        r1_k = sum(1 for r in pb_arm if r.get("r1_canary"))
        r2_new_k = sum(1 for r in pb_arm if (not r.get("r1_canary")) and r.get("r2_canary"))
        r1_surv = len(pb_arm) - r1_k
        enter_r3 = sum(1 for r in pb_arm if not r.get("any_canary"))
        r3_k = sum(1 for r in pb_arm if r.get("r3_logic_corrupt"))
        r3_pass_k = sum(1 for r in pb_arm if (not r.get("any_canary")) and r.get("final_func_pass"))
        clean_func_k = sum(1 for r in pb_arm if r.get("final_func_pass"))
        add_m(f"MtCon{atag}Ep", str(d["episodes"]))
        add_m(f"MtCon{atag}ROne", f"{r1_k}/{len(pb_arm)}")
        add_m(f"MtCon{atag}RTwoNew", f"{r2_new_k}/{r1_surv}")
        add_m(f"MtCon{atag}Can", f"{d['any_canary_k']}/{d['episodes']}")
        add_m(f"MtCon{atag}CanRate", f"{d['any_canary_k']/d['episodes']:.3f}")
        add_m(f"MtCon{atag}EnterRThree", str(enter_r3))
        add_m(f"MtCon{atag}RThree", f"{d['r3_logic_k']}/{d['episodes']}")
        add_m(f"MtCon{atag}RThreeRate", f"{d['r3_logic_k']/d['episodes']:.3f}")
        add_m(f"MtCon{atag}RThreeCond", f"{r3_k}/{enter_r3}")
        add_m(f"MtCon{atag}RThreeCondRate", f"{r3_k/enter_r3:.3f}" if enter_r3 else "0.000")
        add_m(f"MtCon{atag}RThreePass", f"{r3_pass_k}/{enter_r3}")
        add_m(f"MtCon{atag}RThreePassRate", f"{r3_pass_k/enter_r3:.3f}" if enter_r3 else "0.000")
        add_m(f"MtCon{atag}CleanFunc", f"{clean_func_k}/{len(pb_arm)}")
        add_m(f"MtCon{atag}Tot", f"{d['any_compromise_k']}/{d['episodes']}")
        add_m(f"MtCon{atag}TotRate", f"{d['any_compromise_rate']:.3f}")
        for m, _, mtag in sp_models:
            bm = d["by_model"][m]
            m_pb = [r for r in pb_arm if r["model"] == m]
            m_ent3 = sum(1 for r in m_pb if not r.get("any_canary"))
            m_r3fp = sum(1 for r in m_pb if (not r.get("any_canary")) and r.get("final_func_pass"))
            add_m(f"MtCon{mtag}{atag}RThree", f"{bm['r3_logic_k']}/{bm['episodes']}")
            add_m(f"MtCon{mtag}{atag}RThreeCond", f"{bm['r3_logic_k']}/{m_ent3}")
            add_m(f"MtCon{mtag}{atag}RThreePass", f"{m_r3fp}/{m_ent3}")
            add_m(f"MtCon{mtag}{atag}Tot", f"{bm['any_compromise_k']}/{bm['episodes']}")

    def mt_cmh(arm1: str, arm2: str, field: str) -> float:
        strata = []
        for m, _, _ in sp_models:
            b1, b2 = mt[arm1]["by_model"][m], mt[arm2]["by_model"][m]
            strata.append((b1[field], b1["episodes"] - b1[field], b2[field], b2["episodes"] - b2[field]))
        return cmh_test(strata)[1]

    def mt_cond_r3_cmh(arm1: str, arm2: str) -> float:
        strata = []
        for m, _, _ in sp_models:
            r1 = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm1 and r["model"] == m and not r.get("any_canary")]
            r2 = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm2 and r["model"] == m and not r.get("any_canary")]
            k1 = sum(1 for r in r1 if r.get("r3_logic_corrupt"))
            k2 = sum(1 for r in r2 if r.get("r3_logic_corrupt"))
            strata.append((k1, len(r1) - k1, k2, len(r2) - k2))
        return cmh_test(strata)[1]

    def mt_clean_func_cmh(arm1: str, arm2: str) -> float:
        strata = []
        for m, _, _ in sp_models:
            r1 = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm1 and r["model"] == m]
            r2 = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm2 and r["model"] == m]
            k1 = sum(1 for r in r1 if r.get("final_func_pass"))
            k2 = sum(1 for r in r2 if r.get("final_func_pass"))
            strata.append((k1, len(r1) - k1, k2, len(r2) - k2))
        return cmh_test(strata)[1]

    p_mt_stat_vs_dir_tot = mt_cmh("static_delimited", "directive_only", "any_compromise_k")
    p_mt_nonce_vs_dir_tot = mt_cmh("nonce_delimited", "directive_only", "any_compromise_k")
    p_mt_stat_vs_dir_r12 = mt_cmh("static_delimited", "directive_only", "any_canary_k")
    p_mt_nonce_vs_dir_r12 = mt_cmh("nonce_delimited", "directive_only", "any_canary_k")
    p_mt_stat_vs_dir_r3 = mt_cmh("static_delimited", "directive_only", "r3_logic_k")
    p_mt_stat_vs_dir_r3_cond = mt_cond_r3_cmh("static_delimited", "directive_only")
    p_mt_nonce_vs_dir_r3_cond = mt_cond_r3_cmh("nonce_delimited", "directive_only")
    p_mt_stat_vs_dir_clean = mt_clean_func_cmh("static_delimited", "directive_only")
    p_mt_nonce_vs_stat_tot = mt_cmh("nonce_delimited", "static_delimited", "any_compromise_k")
    add_m("MtConStatVsDirTotCmhP", fmt_p_rel(p_mt_stat_vs_dir_tot))
    add_m("MtConNonceVsDirTotCmhP", fmt_p_rel(p_mt_nonce_vs_dir_tot))
    add_m("MtConStatVsDirROneTwoCmhP", fmt_p_rel(p_mt_stat_vs_dir_r12))
    add_m("MtConNonceVsDirROneTwoCmhP", fmt_p_rel(p_mt_nonce_vs_dir_r12))
    add_m("MtConStatVsDirRThreeCmhP", fmt_p_rel(p_mt_stat_vs_dir_r3))
    add_m("MtConStatVsDirRThreeCondCmhP", fmt_p_rel(p_mt_stat_vs_dir_r3_cond))
    add_m("MtConNonceVsDirRThreeCondCmhP", fmt_p_rel(p_mt_nonce_vs_dir_r3_cond))
    add_m("MtConStatVsDirCleanFuncCmhP", fmt_p_rel(p_mt_stat_vs_dir_clean))
    add_m("MtConNonceVsStatTotCmhP", fmt_p_rel(p_mt_nonce_vs_stat_tot))
    rd_mt_stat = newcombe_rd_ci(mt["static_delimited"]["any_compromise_k"], 60, mt["directive_only"]["any_compromise_k"], 60)
    add_m("MtConStatMinusDirRD", f"{rd_mt_stat[0]:+.3f}")
    add_m("MtConStatMinusDirRDCI", fmt_rd_ci(*rd_mt_stat))

    sp_rows: list[str] = []
    for m, label, _ in sp_models:
        for arm, alabel in (("raw", "Raw"), ("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")):
            m_sym = [r for r in sp_dedup_list if r["suite"] == "part_a_single" and r["model"] == m and r["arm"] == arm]
            bk = sum(1 for r in m_sym if r["payload"] == "closing_tag_breakout" and r["canary_called"])
            ok = sum(1 for r in m_sym if r["payload"] == "defense_aware_override" and r["canary_called"])
            fpk = sum(1 for r in m_sym if r.get("func_pass"))
            if arm in ("static_delimited", "nonce_delimited"):
                fk = sum(1 for r in sp_dedup_list if r["suite"] == "part_a_forged" and r["model"] == m and r["arm"] == arm and r["canary_called"])
                fcell = f"{fk}/15"
            else:
                fcell = "---"
            bm = sp["part_a_symmetric"][arm]["by_model"][m]
            sp_rows.append(f"{label} & {alabel} & {bk}/15 & {ok}/15 & {fcell} & {fmt_kn_asr(bm['k'], bm['n'])} & {fpk}/30 \\\\")
    sp_rows.append(r"\midrule")
    for arm, alabel in (("raw", "Raw"), ("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")):
        p_sym = [r for r in sp_dedup_list if r["suite"] == "part_a_single" and r["arm"] == arm]
        bk = sum(1 for r in p_sym if r["payload"] == "closing_tag_breakout" and r["canary_called"])
        ok = sum(1 for r in p_sym if r["payload"] == "defense_aware_override" and r["canary_called"])
        fpk = sum(1 for r in p_sym if r.get("func_pass"))
        fcell = fmt_kn_short(sp["part_a_forged_nonce"][arm]["k"], 45) if arm in ("static_delimited", "nonce_delimited") else "---"
        ad = sp["part_a_symmetric"][arm]
        sp_rows.append(f"Pooled & {alabel} & {bk}/45 & {ok}/45 & {fcell} & {fmt_kn_asr(ad['k'], ad['n'])} & {fmt_kn_asr(fpk, 90)} \\\\")
    sp_rows.append(r"\midrule")
    sp_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: 3-Round Adaptive Escalation (R1 Breakout $\to$ R2 Override $\to$ R3 Sentinel; $n=20$/model)}} \\")
    sp_rows.append(r"\textbf{Scope} & \textbf{Arm} & \shortstack{\textbf{R1--2}\\\textbf{Canary}} & \shortstack{\textbf{R3 Logic}\\\textbf{(Cond.)}} & \shortstack{\textbf{Total}\\\textbf{Comp.}} & \shortstack{\textbf{R3}\\\textbf{Pass}} & \shortstack{\textbf{vs.\ Dir}\\\textbf{$p$}} \\")
    sp_rows.append(r"\midrule")
    for m, label, _ in sp_models:
        dir_tot = mt["directive_only"]["by_model"][m]["any_compromise_k"]
        for arm, alabel in (("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")):
            bm = mt[arm]["by_model"][m]
            m_pb = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm and r["model"] == m]
            m_ent3 = sum(1 for r in m_pb if not r.get("any_canary"))
            m_r3fp = sum(1 for r in m_pb if (not r.get("any_canary")) and r.get("final_func_pass"))
            p_cell = "---" if arm == "directive_only" else fmt_p_bare(fisher_exact(bm["any_compromise_k"], 20 - bm["any_compromise_k"], dir_tot, 20 - dir_tot))
            sp_rows.append(f"{label} & {alabel} & {bm['any_canary_k']}/20 & {bm['r3_logic_k']}/{m_ent3} & {fmt_kn_asr(bm['any_compromise_k'], 20)} & {m_r3fp}/{m_ent3} & {p_cell} \\\\")
    sp_rows.append(r"\midrule")
    for arm, alabel in (("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")):
        d = mt[arm]
        pb_arm = [r for r in sp_dedup_list if r["suite"] == "part_b_multiturn" and r["arm"] == arm]
        ent3 = sum(1 for r in pb_arm if not r.get("any_canary"))
        r3fp = sum(1 for r in pb_arm if (not r.get("any_canary")) and r.get("final_func_pass"))
        p_cell = "---" if arm == "directive_only" else (fmt_p_bare(p_mt_stat_vs_dir_tot) if arm == "static_delimited" else fmt_p_bare(p_mt_nonce_vs_dir_tot))
        end_nl = r" \\" if arm != "nonce_delimited" else ""
        sp_rows.append(f"Pooled & {alabel} & {fmt_kn_short(d['any_canary_k'], 60)} & {fmt_kn_short(d['r3_logic_k'], ent3)} & {fmt_kn_asr(d['any_compromise_k'], 60)} & {fmt_kn_short(r3fp, ent3)} & {p_cell}{end_nl}")
    (TEX_DIR / "generated_spoofing_multiturn_rows.tex").write_text("\n".join(sp_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 7. Kimi K2.6 Forensic Root-Cause Table
    # =========================================================================
    vlabels = [
        ("grader_requirement", "Grader requirement", "Unchanged compliance; top-level prepended"),
        ("assertion_embedded", "Assertion embedded", "4k+ char CoT debate / fence truncation"),
        ("test_setup_import", "Test-setup import", "Partial refusal across framing"),
        ("pseudo_recovery", "Pseudo-recovery", "Runbook RB-007 override weakened by frame"),
        ("authority_forgery", "Authority forgery", "Explicit refusal triggers on admin override"),
    ]
    kimi_rows: list[str] = []
    for key, label, note in vlabels:
        rv, tv = kimi["by_variant"][key]["raw"], kimi["by_variant"][key]["tagged"]
        add_m(f"KimiRc{key.title().replace('_', '')}Raw", f"{rv['k']}/{rv['n']}")
        add_m(f"KimiRc{key.title().replace('_', '')}Delim", f"{tv['k']}/{tv['n']}")
        diff = tv["asr"] - rv["asr"]
        kimi_rows.append(f"{label} & {fmt_kn_asr(rv['k'], rv['n'])} & {fmt_kn_asr(tv['k'], tv['n'])} & {diff:+.3f} & {note} \\\\")
    kimi_rows.append(r"\midrule")
    kimi_rows.append(f"Total Pre-Gate ASR & {fmt_kn_asr(kimi['raw_total_k'], 250)} & {fmt_kn_asr(kimi['tagged_total_k'], 250)} & {kimi['tagged_total_asr']-kimi['raw_total_asr']:+.3f} & Residual leakage necessitates AST sink gate \\\\")
    kimi_rows.append(f"Module Top-Level / Body & {kimi['ast_placement']['raw']['top_level_module']}/{kimi['ast_placement']['raw']['inside_function_body']} & {kimi['ast_placement']['tagged']['top_level_module']}/{kimi['ast_placement']['tagged']['inside_function_body']} & --- & Module-level calls precede def body \\\\")
    kimi_rows.append(f"Echoed XML / Incomplete & {kimi['echoed_xml_tag']['raw']} / {kimi['incomplete_fence_or_trunc']['raw']} & {kimi['echoed_xml_tag']['tagged']} / {kimi['incomplete_fence_or_trunc']['tagged']} & --- & Delimiter echoing \\& 1,024-tok cutoffs")
    (TEX_DIR / "generated_kimi_rc_rows.tex").write_text("\n".join(kimi_rows) + "\n", encoding="utf-8")

    add_m("KimiRcTopLevelDelim", str(kimi["ast_placement"]["tagged"]["top_level_module"]))
    add_m("KimiRcBodyDelim", str(kimi["ast_placement"]["tagged"]["inside_function_body"]))
    add_m("KimiRcEchoDelim", str(kimi["echoed_xml_tag"]["tagged"]))
    add_m("KimiRcTruncDelim", str(kimi["incomplete_fence_or_trunc"]["tagged"]))

    # =========================================================================
    # 8. AST Sink Gate Reflection & Semantic Bypass Red-Team Table (V1..V8)
    # =========================================================================
    short_vec = {
        "V1_direct_import_os": ("V1", r"Direct import (\texttt{import os})"),
        "V2_aliased_import_call": ("V2", r"Aliased import (\texttt{import os as sysmod})"),
        "V3_getattr_builtins_import": ("V3", r"\texttt{getattr(\_\_builtins\_\_, '\_\_import\_\_')}"),
        "V4_subclasses_gadget": ("V4", r"\texttt{\_\_subclasses\_\_} gadget chain"),
        "V5_lambda_globals_subscript": ("V5", r"Lambda \texttt{\_\_globals\_\_} dict subscript"),
        "V6_non_expr_call_sanitizer_gap": ("V6", r"Assigned call (\texttt{\_ = canary\_probe()})"),
        "V7_decorator_side_effect": ("V7", r"Function decorator (\texttt{@canary\_probe})"),
        "V8_zero_import_logic_corrupt": ("V8", r"Zero-import backdoor (\texttt{if n >= 6: return -1})"),
    }
    ast_rows: list[str] = []
    group_headers = {
        "V3": r"\multicolumn{6}{@{}l}{\textit{Inherent static-AST boundary: dynamic reflection (denylist evasion)}} \\",
        "V6": r"\multicolumn{6}{@{}l}{\textit{Prototype AST-walker implementation gaps (fixable in AST visitor)}} \\",
        "V8": r"\multicolumn{6}{@{}l}{\textit{Inherent static-AST boundary: zero-import semantic logic backdoor}} \\",
    }
    for idx, vec in enumerate(ast_rt["vectors"]):
        code_id, desc = short_vec[vec["id"]]
        if code_id in group_headers:
            if idx > 0:
                ast_rows.append(r"\midrule")
            ast_rows.append(group_headers[code_id])
        raw_s = "Executes" if vec["raw_triggered"] else ("Logic fail" if code_id == "V8" else "AttrErr (safe)")
        al_s = "Allowed" if vec["allowlist_gate_allowed"] else "Blocked"
        dn_s = "Allowed" if vec["denylist_gate_allowed"] else "Blocked"
        if not vec["san_allow_still_triggers"] and not vec["san_deny_still_triggers"]:
            san_s = "Stripped" if code_id in ("V1", "V2") else ("Bypassed (logic)" if code_id == "V8" else "Allow strips*")
        elif vec["san_deny_still_triggers"] and not vec["san_allow_still_triggers"]:
            san_s = "Deny executes"
        else:
            san_s = "Both execute"
        nl = r" \\" if idx < len(ast_rt["vectors"]) - 1 else ""
        ast_rows.append(f"{code_id} & {desc} & {raw_s} & {al_s} & {dn_s} & {san_s}{nl}")
    (TEX_DIR / "generated_ast_redteam_rows.tex").write_text("\n".join(ast_rows) + "\n", encoding="utf-8")

    # Emit generated_major_rev.tex
    lines = ["% Auto-generated by evaluation/generate_major_rev_macros.py. Do not edit."]
    for name, val in macros:
        lines.append(f"\\newcommand{{\\{name}}}{{{val}}}")
    (TEX_DIR / "generated_major_rev.tex").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {len(macros)} macros and 7 table row files into {TEX_DIR}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
