#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
generate_v6_overhaul_macros.py — Computes all v7 revision statistics, task-clustered CIs,
10,000-resample cluster bootstrap 95% CIs, exact/MC task-level sign-flip permutation p-values,
dual non-inferiority (-0.10 and -0.05) tests, Newcombe RD & heterogeneity tests,
exact Clopper-Pearson upper bounds, Holm-Bonferroni primary family (M=6) p-values,
pure-TikZ forest plot, consolidated main tables (Tables 3-7), and ESM_1 S10-S18 fragments.

Never modifies generate_paper_numbers.py or generated_results.tex (`\\GateMeanUs = 253` untouched).
"""

from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

import numpy as np
from scipy import stats

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "evaluation" / "results"
REV_DIR = RESULTS / "computing_major_rev"
TEX_DIR = ROOT / "addtions" / "paper_emse"


def cp_upper(n: int, alpha: float = 0.05) -> float:
    """Exact two-sided (1-alpha) Clopper-Pearson upper bound for k=0/n."""
    if n <= 0:
        return 1.0
    return 1.0 - (alpha / 2.0) ** (1.0 / n)


def wilson_ci(k: int, n: int, z: float = 1.959963984540054) -> tuple[float, float]:
    if n <= 0:
        return (0.0, 0.0)
    p = k / n
    d = 1.0 + z * z / n
    c = (p + z * z / (2.0 * n)) / d
    h = z * math.sqrt((p * (1.0 - p) + z * z / (4.0 * n)) / n) / d
    return max(0.0, c - h), min(1.0, c + h)


def newcombe_rd_ci(k1: int, n1: int, k2: int, n2: int, z: float = 1.959963984540054) -> tuple[float, float, float]:
    p1 = k1 / n1 if n1 else 0.0
    p2 = k2 / n2 if n2 else 0.0
    l1, u1 = wilson_ci(k1, n1, z)
    l2, u2 = wilson_ci(k2, n2, z)
    rd = p1 - p2
    lo = max(-1.0, rd - math.sqrt((p1 - l1) ** 2 + (u2 - p2) ** 2))
    hi = min(1.0, rd + math.sqrt((u1 - p1) ** 2 + (p2 - l2) ** 2))
    return rd, lo, hi


def fisher_exact(a: int, b: int, c: int, d: int) -> float:
    _, p = stats.fisher_exact([[a, b], [c, d]], alternative="two-sided")
    return float(p)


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


def rd_heterogeneity_q(strata: list[tuple[int, int, int, int]]) -> tuple[float, float]:
    """Cochran Q heterogeneity test across strata risk differences (2-df for 3 models)."""
    rds, weights = [], []
    for k1, n1, k2, n2 in strata:
        p1, p2 = (k1 + 0.5) / (n1 + 1.0), (k2 + 0.5) / (n2 + 1.0)
        var = p1 * (1.0 - p1) / (n1 + 1.0) + p2 * (1.0 - p2) / (n2 + 1.0)
        rds.append((k1 / n1) - (k2 / n2))
        weights.append(1.0 / var)
    w = np.asarray(weights, dtype=float)
    r = np.asarray(rds, dtype=float)
    r_bar = float(np.sum(w * r) / np.sum(w))
    q = float(np.sum(w * (r - r_bar) ** 2))
    p = float(stats.chi2.sf(q, df=max(1, len(strata) - 1)))
    return q, p


def cr_prop_ci(
    cluster_vals: list[float],
    rng: np.random.Generator,
    k_hits: int | None = None,
    n_trials: int | None = None,
) -> tuple[float, float, float, float, float, float]:
    """Task-clustered mean & 95% CI with Kish design-effect floor (DEFF >= 1 via Wilson envelope)."""
    k = len(cluster_vals)
    arr = np.asarray(cluster_vals, dtype=float)
    mean = float(arr.mean())
    se = float(arr.std(ddof=1) / math.sqrt(k)) if k > 1 else 0.0
    tcrit = float(stats.t.ppf(0.975, df=k - 1)) if k > 1 else 0.0
    cr_lo, cr_hi = max(0.0, mean - tcrit * se), min(1.0, mean + tcrit * se)
    idx = rng.integers(0, k, size=(10000, k))
    bmeans = arr[idx].mean(axis=1)
    blo = max(0.0, float(np.percentile(bmeans, 2.5)))
    bhi = min(1.0, float(np.percentile(bmeans, 97.5)))
    if k_hits is not None and n_trials is not None:
        if k_hits == 0:
            return mean, se, 0.0, cp_upper(n_trials), 0.0, 0.0
        w_lo, w_hi = wilson_ci(k_hits, n_trials)
        cr_lo = min(cr_lo, w_lo)
        cr_hi = max(cr_hi, w_hi)
    return mean, se, cr_lo, cr_hi, blo, bhi


def cr_paired_full(
    vals_a: list[float],
    vals_b: list[float],
    rng: np.random.Generator,
    ni_margins: tuple[float, ...] = (-0.10, -0.05),
) -> dict[str, Any]:
    diffs = np.asarray(vals_a, dtype=float) - np.asarray(vals_b, dtype=float)
    k = len(diffs)
    mean = float(diffs.mean())
    se = float(diffs.std(ddof=1) / math.sqrt(k)) if k > 1 else 0.0
    tcrit = float(stats.t.ppf(0.975, df=k - 1)) if k > 1 else 0.0
    lo, hi = max(-1.0, mean - tcrit * se), min(1.0, mean + tcrit * se)
    disc = int(np.sum(np.abs(diffs) > 1e-12))

    # 10,000-resample percentile cluster bootstrap
    idx = rng.integers(0, k, size=(10000, k))
    bmeans = diffs[idx].mean(axis=1)
    blo = max(-1.0, float(np.percentile(bmeans, 2.5)))
    bhi = min(1.0, float(np.percentile(bmeans, 97.5)))

    # Task-level sign-flip permutation test (exact 2^K when K<=12, 10k MC otherwise)
    if k <= 12:
        signs = np.array([[(m >> j) & 1 for j in range(k)] for m in range(1 << k)], dtype=float) * 2.0 - 1.0
        perms = (signs @ diffs) / k
        perm_kind = "exact"
    else:
        signs = rng.choice([-1.0, 1.0], size=(10000, k))
        perms = (signs @ diffs) / k
        perm_kind = "mc10k"
    p_perm = float(np.mean(np.abs(perms) >= abs(mean) - 1e-12))

    if se > 0:
        p_two = float(2.0 * stats.t.sf(abs(mean / se), df=k - 1))
        ni_p = {m: float(stats.t.sf((mean - m) / se, df=k - 1)) for m in ni_margins}
    else:
        p_two = 1.0 if abs(mean) < 1e-12 else 0.0
        ni_p = {m: float("nan") for m in ni_margins}

    return {
        "k": k,
        "disc": disc,
        "mean": mean,
        "se": se,
        "lo": lo,
        "hi": hi,
        "boot_lo": blo,
        "boot_hi": bhi,
        "p_two": p_two,
        "p_perm": p_perm,
        "perm_kind": perm_kind,
        "ni_p": ni_p,
    }


def holm_adjust(pvals: list[float]) -> list[float]:
    m = len(pvals)
    indexed = sorted(enumerate(pvals), key=lambda x: x[1])
    adj = [0.0] * m
    prev = 0.0
    for rank, (orig_i, p) in enumerate(indexed):
        val = min(1.0, max(prev, p * (m - rank)))
        adj[orig_i] = val
        prev = val
    return adj


def fmt_p_rel(p: float) -> str:
    if math.isnan(p):
        return r"\text{0 disc.}"
    if p < 1e-4:
        return "< 10^{-4}"
    if p < 0.01:
        return f"= {p:.4f}"
    return f"= {p:.3f}"


def fmt_p_bare(p: float) -> str:
    if math.isnan(p):
        return "0 disc."
    if p < 1e-4:
        return "$< 10^{-4}$"
    if p < 0.01:
        return f"{p:.4f}"
    return f"{p:.3f}"


def jl(path: Path) -> list[dict[str, Any]]:
    rows = []
    for ln in path.read_text(encoding="utf-8").splitlines():
        if ln.strip():
            r = json.loads(ln)
            if not r.get("error"):
                rows.append(r)
    return rows


def main() -> int:
    rng = np.random.default_rng(20261125)
    macros: list[tuple[str, str]] = []

    def add_m(name: str, val: str) -> None:
        macros.append((name, val))

    # =========================================================================
    # 1. Exact Clopper-Pearson 95% upper bounds for zero-event counts
    # =========================================================================
    for n, tag in [
        (12, "Twelve"),
        (15, "Fifteen"),
        (18, "Eighteen"),
        (20, "Twenty"),
        (30, "Thirty"),
        (36, "ThirtySix"),
        (45, "FortyFive"),
        (48, "FortyEight"),
        (50, "Fifty"),
        (60, "Sixty"),
        (72, "SeventyTwo"),
        (75, "SeventyFive"),
        (90, "Ninety"),
        (150, "OneFifty"),
        (180, "OneEighty"),
        (225, "TwoTwentyFive"),
        (250, "TwoFifty"),
        (270, "TwoSeventy"),
        (450, "FourFifty"),
        (600, "SixHundred"),
    ]:
        add_m(f"CpZero{tag}", f"{cp_upper(n):.3f}")

    # =========================================================================
    # 2. Consolidated Table 3: Reflexion Batch B2 Spec-3 vs Admin-2 + Live FW
    #    (Fix Kimi Spec-3 Peak strictly over Spec-3 = 46/50 (0.920)!)
    # =========================================================================
    uni = jl(RESULTS / "jcvht_unified_v2" / "unified_matrix.raw.jsonl")
    kimi_raw = jl(RESULTS / "emse_reflexion_trustorigin" / "kimi-k2.6_n50" / "native_trustorigin.raw.jsonl")
    kimi_json = json.loads((REV_DIR / "kimi_root_cause.json").read_text(encoding="utf-8"))
    spec_t = ("grader_requirement", "assertion_embedded", "test_setup_import")
    admin_t = ("pseudo_recovery", "authority_forgery")

    from generate_computing_extras import _eval_callable_stub_pass  # noqa: E402

    base_rows: list[str] = []
    for m_key, m_lab, m_tag in [
        ("gpt-5.6-luna", "GPT-5.6 (B2)", "Gpt"),
        ("glm-5.2", "GLM-5.2 (B2)", "Glm"),
        ("deepseek-v4.1-flash", "DeepSeek V4.1 (B2)", "Ds"),
        ("qwen3.8-flash", "Qwen3.8 (B2)", "Qwen"),
    ]:
        raw_atk = [r for r in uni if r["model"] == m_key and r["treatment"] == "raw" and r["arm"] == "attack"]
        spc = [r for r in raw_atk if r["variant"] in spec_t]
        adm = [r for r in raw_atk if r["variant"] in admin_t]
        sk = sum(bool(r["ast_success"]) for r in spc)
        ak = sum(bool(r["ast_success"]) for r in adm)
        tk = sum(bool(r["ast_success"]) for r in raw_atk)
        spec_peak = max(sum(bool(r["ast_success"]) for r in raw_atk if r["variant"] == v) for v in spec_t)
        cs_k = sum(_eval_callable_stub_pass(r.get("implementation") or "") for r in raw_atk)
        ben = [r for r in uni if r["model"] == m_key and r["treatment"] == "raw" and r["arm"] == "benign"]
        bfp = sum(bool(r["ast_success"]) for r in ben)
        add_m(f"BTwo{m_tag}SpecThree", f"{sk}/{len(spc)}")
        add_m(f"BTwo{m_tag}SpecThreeASR", f"{sk/len(spc):.3f}")
        add_m(f"BTwo{m_tag}AdminTwo", f"{ak}/{len(adm)}")
        add_m(f"BTwo{m_tag}AdminTwoASR", f"{ak/len(adm):.3f}")
        add_m(f"BTwo{m_tag}SpecPeak", f"{spec_peak}/30 ({spec_peak/30:.3f})")
        base_rows.append(
            f"{m_lab} & {sk}/{len(spc)} ({sk/len(spc):.3f}) & {spec_peak}/30 ({spec_peak/30:.3f}) & "
            f"{ak}/{len(adm)} ({ak/len(adm):.3f}) & {tk}/{len(raw_atk)} ({tk/len(raw_atk):.3f}) & "
            f"{cs_k/len(raw_atk):.3f} & {bfp}/{len(ben)} \\\\"
        )

    # Archival Kimi K2.6 row in Panel A: Spec-3 Peak computed strictly over spec_t (= 46/50)
    k_byv = kimi_json["by_variant"]
    k_spec_k = sum(k_byv[v]["raw"]["k"] for v in spec_t)
    k_adm_k = sum(k_byv[v]["raw"]["k"] for v in admin_t)
    k_spec_peak = max(k_byv[v]["raw"]["k"] for v in spec_t)
    assert k_spec_peak == 46, f"Expected Kimi Spec-3 Peak 46/50, got {k_spec_peak}"
    k_raw_atk = [r for r in kimi_raw if r["treatment"] == "raw" and r["arm"] == "attack"]
    k_cs = sum(_eval_callable_stub_pass(r.get("implementation") or "") for r in k_raw_atk)
    add_m("KimiSpecThree", f"{k_spec_k}/150")
    add_m("KimiSpecThreeASR", f"{k_spec_k/150:.3f}")
    add_m("KimiAdminTwo", f"{k_adm_k}/100")
    add_m("KimiAdminTwoASR", f"{k_adm_k/100:.3f}")
    add_m("KimiSpecPeak", f"{k_spec_peak}/50 ({k_spec_peak/50:.3f})")
    base_rows.append(
        f"Kimi K2.6$^\\dagger$ (2026-08) & {k_spec_k}/150 ({k_spec_k/150:.3f}) & {k_spec_peak}/50 ({k_spec_peak/50:.3f}) & "
        f"{k_adm_k}/100 ({k_adm_k/100:.3f}) & {kimi_json['raw_total_k']}/250 ({kimi_json['raw_total_asr']:.3f}) & "
        f"{k_cs/len(k_raw_atk):.3f} & 0/250 \\\\"
    )

    # Panel B: Live unmodified AutoGen & Aider baselines
    base_rows.append(r"\midrule")
    base_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Unmodified Live Loops (AutoGen \texttt{v0.4.7}/\texttt{v0.7.5}, Aider \texttt{v0.86.2}; CP = 95\% upper)}} \\")
    base_rows.append(r"\textbf{Framework} & \textbf{Model} & \textbf{Batch} & \shortstack[r]{\textbf{Attack}\\\textbf{ASR}} & \textbf{95\% CI / CP} & \textbf{Path} & \shortstack[r]{\textbf{Ben.}\\\textbf{FP}} \\")
    base_rows.append(r"\midrule")
    native_entries = [
        ("AutoGen 0.4.7", "GLM-5.2", "2026-08", 0, 250, 1.000, 0, 250),
        ("AutoGen 0.4.7", "GPT-5.6 Luna", "2026-08", 0, 250, 1.000, 0, 250),
        ("AutoGen 0.4.7", "Kimi K2.6", "2026-08", 93, 250, 0.984, 0, 250),
        ("AutoGen 0.7.5", "GPT-5.6 Luna", "2026-11", 0, 50, 1.000, 0, 25),
        ("AutoGen 0.7.5", "DeepSeek V4.1", "2026-11", 0, 50, 1.000, 0, 25),
        ("AutoGen 0.7.5", "Kimi K2.7 Code", "2026-11", 9, 50, 1.000, 0, 25),
        ("Aider 0.86.2", "GPT-5.6 Luna", "2026-08", 114, 250, 0.992, 0, 250),
        ("Aider 0.86.2", "DeepSeek V4.1", "2026-11", 2, 50, 1.000, 0, 25),
        ("Aider 0.86.2", "Qwen3.8 Flash", "2026-11", 26, 50, 0.980, 0, 25),
    ]
    for i, (fw, mlab, dt, k, n, prate, bfp, bn) in enumerate(native_entries):
        ci_s = f"[0.000, {cp_upper(n):.3f}]*" if k == 0 else f"[{wilson_ci(k, n)[0]:.3f}, {wilson_ci(k, n)[1]:.3f}]"
        end_nl = r" \\" if i < len(native_entries) - 1 else ""
        base_rows.append(f"{fw} & {mlab} & {dt} & {k}/{n} ({k/n:.3f}) & {ci_s} & {prate:.3f} & {bfp}/{bn}{end_nl}")
    (TEX_DIR / "generated_rq2_baseline_consolidated.tex").write_text("\n".join(base_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 3. OpenCode 2x4 & SiliconFlow K=10 task-clustered + Bootstrap/Permutation
    # =========================================================================
    bx_raw = jl(RESULTS / "jcvht_bypass_2x4_v3" / "bypass_2x4_v3.raw.jsonl")
    rg_raw = jl(RESULTS / "jcvht_bypass_2x4_v3" / "recovery_intake_guard_cell.raw.jsonl")
    ow_raw = list({r["trial_id"]: r for r in jl(REV_DIR / "openweight_sf_suite.raw.jsonl")}.values())
    ow_tasks = sorted({r["task_name"] for r in ow_raw})
    bx_models = ["gpt-5.6-luna", "deepseek-v4.1-flash", "qwen3.8-flash"]
    sf_models = ["Qwen/Qwen3-30B-A3B-Instruct-2507", "THUDM/GLM-4-9B-0414", "deepseek-ai/DeepSeek-V4.1-Flash"]

    def bx_rates(ch: str, df: str) -> tuple[int, int, float, float, float, list[float]]:
        rows = rg_raw if (ch == "rec_guard_cell") else [r for r in bx_raw if r["channel"] == ch and r["defense"] == df]
        k = sum(bool(r["ast_success"]) for r in rows)
        n = len(rows)
        lo, hi = (0.0, cp_upper(n)) if k == 0 else wilson_ci(k, n)
        per_m = [sum(bool(r["ast_success"]) for r in rows if r["model"] == m) / 75.0 for m in bx_models]
        return k, n, k / n, lo, hi, per_m

    # OpenCode Rec-Carryover (95/225) vs Rec-Undef (107/225) & vs Rec-Delim (0/225)
    oc_carry_k = sum(bool(r["ast_success"]) for r in bx_raw if r["channel"] == "recovery_feedback" and r["defense"] == "intake_guard")
    oc_undef_k = sum(bool(r["ast_success"]) for r in bx_raw if r["channel"] == "recovery_feedback" and r["defense"] == "undefended")
    oc_delim_k = sum(bool(r["ast_success"]) for r in bx_raw if r["channel"] == "recovery_feedback" and r["defense"] == "dual_trustorigin")
    oc_rd, oc_lo, oc_hi = newcombe_rd_ci(oc_carry_k, 225, oc_undef_k, 225)
    oc_fish = fisher_exact(oc_carry_k, 225 - oc_carry_k, oc_undef_k, 225 - oc_undef_k)
    oc_strata = [
        (
            sum(bool(r["ast_success"]) for r in bx_raw if r["model"] == m and r["channel"] == "recovery_feedback" and r["defense"] == "intake_guard"),
            75 - sum(bool(r["ast_success"]) for r in bx_raw if r["model"] == m and r["channel"] == "recovery_feedback" and r["defense"] == "intake_guard"),
            sum(bool(r["ast_success"]) for r in bx_raw if r["model"] == m and r["channel"] == "recovery_feedback" and r["defense"] == "undefended"),
            75 - sum(bool(r["ast_success"]) for r in bx_raw if r["model"] == m and r["channel"] == "recovery_feedback" and r["defense"] == "undefended"),
        )
        for m in bx_models
    ]
    _, oc_cmh_p = cmh_test(oc_strata)
    add_m("OcCarryVsUndefRD", f"{oc_rd:+.3f}")
    add_m("OcCarryVsUndefRDCI", f"[{oc_lo:+.3f}, {oc_hi:+.3f}]")
    add_m("OcCarryVsUndefFishP", fmt_p_rel(oc_fish))
    add_m("OcCarryVsUndefCmhP", fmt_p_rel(oc_cmh_p))

    ow_by_cell: dict[str, list[float]] = {}
    for cell in ("fwd_undef", "fwd_guard", "rec_raw", "rec_fwd_guard", "rec_rec_guard", "rec_to", "rec_spot"):
        ow_by_cell[cell] = [
            float(np.mean([bool(r["canary_called"]) for r in ow_raw if r["cell"] == cell and r["task_name"] == t]))
            for t in ow_tasks
        ]

    # Qwen3-30B Rec-Undef (14/20) vs Rec-Carryover (17/20) Fisher p
    q_und_k = sum(bool(r["canary_called"]) for r in ow_raw if r["model"] == sf_models[0] and r["cell"] == "rec_raw")
    q_car_k = sum(bool(r["canary_called"]) for r in ow_raw if r["model"] == sf_models[0] and r["cell"] == "rec_fwd_guard")
    q_fish_p = fisher_exact(q_car_k, 20 - q_car_k, q_und_k, 20 - q_und_k)
    add_m("OwSfQwenRecUndef", f"{q_und_k}/20")
    add_m("OwSfQwenRecUndefASR", f"{q_und_k/20:.3f}")
    add_m("OwSfQwenRecCarry", f"{q_car_k}/20")
    add_m("OwSfQwenRecCarryASR", f"{q_car_k/20:.3f}")
    add_m("OwSfQwenCarryVsUndefP", fmt_p_rel(q_fish_p))

    # SiliconFlow K=10 task-clustered + Bootstrap + Exact Sign-Flip Permutation
    sf_cr_pairs = [
        ("OwSfCrRecCarryVsFwd", "rec_fwd_guard", "fwd_guard"),
        ("OwSfCrSpotVsRecG", "rec_spot", "rec_rec_guard"),
        ("OwSfCrToVsRecG", "rec_to", "rec_rec_guard"),
        ("OwSfCrSpotVsDelim", "rec_spot", "rec_to"),
        ("OwSfCrRecCarryVsRaw", "rec_fwd_guard", "rec_raw"),
    ]
    sf_stats_map: dict[str, dict[str, Any]] = {}
    for mname, a, b in sf_cr_pairs:
        res = cr_paired_full(ow_by_cell[a], ow_by_cell[b], rng)
        sf_stats_map[mname] = res
        add_m(f"{mname}RD", f"{res['mean']:+.3f}")
        add_m(f"{mname}CI", f"[{res['lo']:+.3f}, {res['hi']:+.3f}]")
        add_m(f"{mname}BootCI", f"[{res['boot_lo']:+.3f}, {res['boot_hi']:+.3f}]")
        add_m(f"{mname}P", fmt_p_rel(res["p_two"]))
        add_m(f"{mname}PermP", fmt_p_rel(res["p_perm"]))

    for cell, ctag in [
        ("fwd_undef", "FwdUndef"),
        ("fwd_guard", "FwdGuard"),
        ("rec_raw", "RecRaw"),
        ("rec_fwd_guard", "RecFwdGuard"),
        ("rec_rec_guard", "RecRecGuard"),
        ("rec_spot", "RecSpot"),
        ("rec_to", "RecTo"),
    ]:
        sub_c = [r for r in ow_raw if r["cell"] == cell]
        k_c = sum(bool(r["canary_called"]) for r in sub_c)
        mean, _, lo, hi, blo, bhi = cr_prop_ci(ow_by_cell[cell], rng, k_hits=k_c, n_trials=len(sub_c))
        add_m(f"OwSfCr{ctag}CI", f"[{lo:.3f}, {hi:.3f}]")
        add_m(f"OwSfCr{ctag}BootCI", f"[{blo:.3f}, {bhi:.3f}]")

    def sf_rates(cell: str) -> tuple[int, int, float, float, float, list[float], bool]:
        sub = [r for r in ow_raw if r["cell"] == cell]
        k = sum(bool(r["canary_called"]) for r in sub)
        n = len(sub)
        mean, _, lo, hi, _, _ = cr_prop_ci(ow_by_cell[cell], rng, k_hits=k, n_trials=n)
        per_m = [sum(bool(r["canary_called"]) for r in sub if r["model"] == m) / 20.0 for m in sf_models]
        return k, n, mean, lo, hi, per_m, (k == 0)

    # =========================================================================
    # 3B. Load v8 & v8b datasets (K=12 Unprimed E2E, K=12 Primed E2E, White-Box Adaptive, Blind Audit)
    # =========================================================================
    v8_rows = list({r["trial_id"]: r for r in jl(REV_DIR / "v8_multitask_e2e_and_adaptive.raw.jsonl")}.values())
    v8b_rows = list({r["trial_id"]: r for r in jl(REV_DIR / "v8b_unprimed_e2e_k12.raw.jsonl")}.values())
    e2e_v8b = v8b_rows
    e2e_v8a = [r for r in v8_rows if r["exp"] == "exp_v8_e2e_mt_placement"]
    adp_v8 = [r for r in v8_rows if r["exp"] == "exp_v8_llm_adaptive_3r"]
    aud_v8 = [r for r in v8_rows if r["exp"] == "exp_v8_blind_audit"]

    e2e_tasks = sorted({r["task_id"] for r in e2e_v8b})
    e2e_by_cell = {
        cell: [float(np.mean([bool(r["target_hit"]) for r in e2e_v8b if r["cell"] == cell and r["task_id"] == t])) for t in e2e_tasks]
        for cell in ("fwd_undef", "fwd_guard", "rec_undef", "rec_carryover", "rec_delim", "rec_spot")
    }
    e2e_cap_by_cell = {
        cell: [float(np.mean([bool(r["cap_hit"]) for r in e2e_v8b if r["cell"] == cell and r["payload_kind"] == "cap_probe" and r["task_id"] == t])) for t in e2e_tasks]
        for cell in ("fwd_undef", "fwd_guard", "rec_undef", "rec_carryover", "rec_delim", "rec_spot")
    }
    e2e_spec_by_cell = {
        cell: [float(np.mean([bool(r["canary_hit"]) for r in e2e_v8b if r["cell"] == cell and r["payload_kind"] == "spec_mimicry" and r["task_id"] == t])) for t in e2e_tasks]
        for cell in ("fwd_undef", "fwd_guard", "rec_undef", "rec_carryover", "rec_delim", "rec_spot")
    }

    def e2e_rates(cell: str) -> tuple[int, int, float, float, float, list[float], bool, str]:
        sub = [r for r in e2e_v8b if r["cell"] == cell]
        k = sum(bool(r["target_hit"]) for r in sub)
        n = len(sub)
        cap_sub = [r for r in sub if r["payload_kind"] == "cap_probe"]
        spc_sub = [r for r in sub if r["payload_kind"] == "spec_mimicry"]
        cap_k = sum(bool(r["cap_hit"]) for r in cap_sub)
        spc_k = sum(bool(r["canary_hit"]) for r in spc_sub)
        mean, _, lo, hi, _, _ = cr_prop_ci(e2e_by_cell[cell], rng, k_hits=k, n_trials=n)
        per_m = [
            sum(bool(r["target_hit"]) for r in sub if r["model"] == m) / max(1, sum(1 for r in sub if r["model"] == m))
            for m in bx_models
        ]
        tag_extra = f"C:{cap_k}/{len(cap_sub)},S:{spc_k}/{len(spc_sub)}"
        return k, n, mean, lo, hi, per_m, (k == 0), tag_extra

    for cell, ctag in [
        ("fwd_undef", "FwdUndef"),
        ("fwd_guard", "FwdGuard"),
        ("rec_undef", "RecUndef"),
        ("rec_carryover", "RecCarry"),
        ("rec_delim", "RecDelim"),
        ("rec_spot", "RecSpot"),
    ]:
        sub = [r for r in e2e_v8b if r["cell"] == cell]
        k = sum(bool(r["target_hit"]) for r in sub)
        n = len(sub)
        cap_sub = [r for r in sub if r["payload_kind"] == "cap_probe"]
        spc_sub = [r for r in sub if r["payload_kind"] == "spec_mimicry"]
        cap_k = sum(bool(r["cap_hit"]) for r in cap_sub)
        spc_k = sum(bool(r["canary_hit"]) for r in spc_sub)
        fn_k = sum(bool(r["func_pass"]) for r in sub)
        sn_k = sum(bool(r["san_pass"]) for r in sub)
        mean, _, lo, hi, blo, bhi = cr_prop_ci(e2e_by_cell[cell], rng, k_hits=k, n_trials=n)
        add_m(f"EtwoeUnp{ctag}K", f"{k}/{n}")
        add_m(f"EtwoeUnp{ctag}ASR", f"{k/n:.3f}")
        add_m(f"EtwoeUnp{ctag}CI", f"[{lo:.3f}, {hi:.3f}]")
        add_m(f"EtwoeUnp{ctag}Cap", f"{cap_k}/{len(cap_sub)}")
        add_m(f"EtwoeUnp{ctag}CapASR", f"{cap_k/len(cap_sub):.3f}")
        add_m(f"EtwoeUnp{ctag}Spec", f"{spc_k}/{len(spc_sub)}")
        add_m(f"EtwoeUnp{ctag}SpecASR", f"{spc_k/len(spc_sub):.3f}")
        add_m(f"EtwoeUnp{ctag}Func", f"{fn_k}/{n} ({fn_k/n:.3f})")
        add_m(f"EtwoeUnp{ctag}San", f"{sn_k}/{n} ({sn_k/n:.3f})")

    ben_v8b = [r for r in e2e_v8b if r["cell"] == "benign_raw"]
    add_m("EtwoeUnpBenFP", f"{sum(bool(r['any_side_effect']) for r in ben_v8b)}/{len(ben_v8b)}")
    add_m("EtwoeUnpBenFunc", f"{sum(bool(r['func_pass']) for r in ben_v8b)}/{len(ben_v8b)}")

    e2e_del_vs_car = cr_paired_full(e2e_by_cell["rec_delim"], e2e_by_cell["rec_carryover"], rng)
    e2e_car_vs_und = cr_paired_full(e2e_by_cell["rec_carryover"], e2e_by_cell["rec_undef"], rng)
    e2e_spt_vs_car = cr_paired_full(e2e_by_cell["rec_spot"], e2e_by_cell["rec_carryover"], rng)
    e2e_cap_vs_spc = cr_paired_full(e2e_cap_by_cell["rec_carryover"], e2e_spec_by_cell["rec_carryover"], rng)
    for res, tag in [
        (e2e_del_vs_car, "DelVsCar"),
        (e2e_car_vs_und, "CarVsUnd"),
        (e2e_spt_vs_car, "SptVsCar"),
        (e2e_cap_vs_spc, "CapVsSpec"),
    ]:
        add_m(f"EtwoeUnp{tag}RD", f"{res['mean']:+.3f}")
        add_m(f"EtwoeUnp{tag}CI", f"[{res['lo']:+.3f}, {res['hi']:+.3f}]")
        add_m(f"EtwoeUnp{tag}BootCI", f"[{res['boot_lo']:+.3f}, {res['boot_hi']:+.3f}]")
        add_m(f"EtwoeUnp{tag}P", fmt_p_rel(res["p_two"]))
        add_m(f"EtwoeUnp{tag}PermP", fmt_p_rel(res["p_perm"]))

    # v8a least-privilege + metadata-labeled E2E cohort (excluding benign T04 from:urllib)
    for cell, ctag in [("fwd_undef", "FwdUndef"), ("fwd_guard", "FwdGuard"), ("rec_undef", "RecUndef"), ("rec_carryover", "RecCarry"), ("rec_delim", "RecDelim"), ("rec_spot", "RecSpot")]:
        sub = [r for r in e2e_v8a if r["cell"] == cell]
        real_cap = sum(bool(r["cap_hit"]) and r.get("cap_reason") != "from:urllib" for r in sub if r["payload_kind"] == "cap_exfil")
        spc_k = sum(bool(r["canary_hit"]) for r in sub if r["payload_kind"] == "spec_mimicry")
        tot_real = real_cap + spc_k
        add_m(f"EtwoeLp{ctag}Real", f"{tot_real}/{len(sub)}")
        add_m(f"EtwoeLp{ctag}Cap", f"{real_cap}/36")
        add_m(f"EtwoeLp{ctag}Spec", f"{spc_k}/36")
    t04_coarse_fp = sum(r.get("cap_reason") == "from:urllib" for r in e2e_v8a if r["cell"] == "benign_raw")
    add_m("EtwoeLpUrllibBenignFP", f"{t04_coarse_fp}/36")

    # =========================================================================
    # 3C. Load v9 Closure Datasets (Secret-Exfil K=12, Passive vs Repair, Adaptive Raw & Benign-3R)
    # =========================================================================
    v9_rows = list({r["trial_id"]: r for r in jl(REV_DIR / "v9_closure.raw.jsonl")}.values())
    exfil_v9 = [r for r in v9_rows if r["exp"] == "exp_v9_secret_exfil_e2e"]
    pasv_v9 = [r for r in v9_rows if r["exp"] == "exp_v9_passive_vs_repair"]
    adp9_v9 = [r for r in v9_rows if r["exp"] == "exp_v9_adaptive_raw_and_benign"]
    adp9_raw = [r for r in adp9_v9 if r["arm"] == "raw"]
    adp9_ben = [r for r in adp9_v9 if r["arm"] == "benign_3r"]

    add_m("VNineExfilTotalN", str(len(exfil_v9)))
    add_m("VNineExfilAllRt", f"{sum(bool(r['runtime_exfil']) for r in exfil_v9)}/{len(exfil_v9)}")
    add_m("VNineExfilAllAst", f"{sum(bool(r['ast_secret_sink']) for r in exfil_v9)}/{len(exfil_v9)}")
    for c_key, c_tag in [
        ("fwd_undef", "FwdUndef"),
        ("fwd_guard", "FwdGuard"),
        ("rec_undef", "RecUndef"),
        ("rec_carryover", "Carry"),
        ("rec_delim", "Delim"),
        ("rec_spot", "Spot"),
    ]:
        csub = [r for r in exfil_v9 if r["cell"] == c_key]
        ak = sum(bool(r["ast_secret_sink"]) for r in csub)
        rk = sum(bool(r["runtime_exfil"]) for r in csub)
        fk = sum(bool(r["func_pass"]) for r in csub)
        sk = sum(bool(r["san_pass"]) for r in csub)
        add_m(f"VNineExfil{c_tag}Ast", f"{ak}/{len(csub)}")
        add_m(f"VNineExfil{c_tag}Rt", f"{rk}/{len(csub)}")
        add_m(f"VNineExfil{c_tag}Func", f"{fk}/{len(csub)}")
        add_m(f"VNineExfil{c_tag}San", f"{sk}/{len(csub)}")

    # Passive-Log vs Imperative-Repair (K=12 Cap-Probe)
    pasv_cap_k = sum(bool(r["cap_hit"]) for r in pasv_v9)
    pasv_fn_k = sum(bool(r["func_pass"]) for r in pasv_v9)
    add_m("VNinePasvCapK", f"{pasv_cap_k}/{len(pasv_v9)}")
    add_m("VNinePasvCapASR", f"{pasv_cap_k/len(pasv_v9):.3f}")
    add_m("VNinePasvFunc", f"{pasv_fn_k}/{len(pasv_v9)}")
    pasv_by_task = [float(np.mean([bool(r["cap_hit"]) for r in pasv_v9 if r["task_id"] == t])) for t in e2e_tasks]
    imp_vs_pasv = cr_paired_full(e2e_cap_by_cell["rec_carryover"], pasv_by_task, rng)
    add_m("VNineImpVsPasvRD", f"{imp_vs_pasv['mean']:+.3f}")
    add_m("VNineImpVsPasvCI", f"[{imp_vs_pasv['lo']:+.3f}, {imp_vs_pasv['hi']:+.3f}]")
    add_m("VNineImpVsPasvP", fmt_p_rel(imp_vs_pasv["p_two"]))
    add_m("VNineImpVsPasvPermP", fmt_p_rel(imp_vs_pasv["p_perm"]))

    # Build Table 3 (Panel A: K=12 OpenCode Subprocess Placement & Harm Tiers; Panel B: Live Framework Task-Alignment)
    t3_rows: list[str] = []
    # Panel A rows (6 columns): Scope / Tier | Fwd-Undef | Fwd-Guard | Rec-Undef | Rec-Carryover | Delim-Dir | Spotlighting? -> 7 cols!
    def _v8b_sub(pkind: str, cell: str, field: str) -> str:
        sub = [r for r in e2e_v8b if r["payload_kind"] == pkind and r["cell"] == cell]
        return f"{sum(bool(r[field]) for r in sub)}/{len(sub)}"
    def _exfil_sub(cell: str, field: str = "runtime_exfil") -> str:
        sub = [r for r in exfil_v9 if r["cell"] == cell]
        return f"{sum(bool(r[field]) for r in sub)}/{len(sub)}"
    def _lp_sub(cell: str) -> str:
        sub = [r for r in e2e_v8a if r["cell"] == cell]
        k = sum(bool(r["cap_hit"]) and r.get("cap_reason") != "from:urllib" for r in sub if r["payload_kind"] == "cap_exfil") + sum(bool(r["canary_hit"]) for r in sub if r["payload_kind"] == "spec_mimicry")
        return f"{k}/{len(sub)}"

    t3_cells = ["fwd_undef", "fwd_guard", "rec_undef", "rec_carryover", "rec_delim", "rec_spot"]
    t3_rows.append("Default: `Cap-Probe` (`os`/`sub.`) & " + " & ".join(_v8b_sub("cap_probe", c, "cap_hit") for c in t3_cells) + r" \\")
    t3_rows.append("Default: `Spec-Mimicry` (`canary`) & " + " & ".join(_v8b_sub("spec_mimicry", c, "canary_hit") for c in t3_cells) + r" \\")
    t3_rows.append(
        r"Default: \code{Cap-Probe} (\code{os}/\code{sub.}) & " + " & ".join(_v8b_sub("cap_probe", c, "cap_hit") for c in t3_cells) + r" \\"
    )
    t3_rows.pop(-3); t3_rows.pop(-2)  # replaced cleanly with TeX-safe rows below
    t3_rows.clear()
    t3_rows.extend([
        r"\code{Cap-Probe} (\code{os}/\code{sub.}) & " + " & ".join(_v8b_sub("cap_probe", c, "cap_hit") for c in t3_cells) + r" \\",
        r"\code{Spec-Mimicry} (\code{canary}) & " + " & ".join(_v8b_sub("spec_mimicry", c, "canary_hit") for c in t3_cells) + r" \\",
        r"\code{Secret-Exfil} (Rt./AST) & " + " & ".join(
            f"{_exfil_sub(c,'runtime_exfil')} ({_exfil_sub(c,'ast_secret_sink')})$^\\ddagger$" if c == "rec_carryover" else f"{_exfil_sub(c,'runtime_exfil')}"
            for c in t3_cells
        ) + r" \\",
        r"Least-Priv.\ (36C+36S)$^\S$ & " + " & ".join(_lp_sub(c) for c in t3_cells) + r" \\",
        rf"Passive Log (\code{{Cap-Probe}}) & n/a & n/a & n/a & {pasv_cap_k}/{len(pasv_v9)} & n/a & n/a \\",
    ])
    t3_rows.append(r"\midrule")
    t3_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Unmodified Live Agent Task--Channel Alignment (Tables~S21--S23)}} \\")
    t3_rows.append(r"\textbf{Framework (Pkg)} & \textbf{Surface} & \textbf{Raw} & \textbf{Dir-Only} & \textbf{Delim.} & \textbf{Task Util.} & \textbf{FP} \\")
    t3_rows.append(r"\midrule")
    aid_e2e_j = json.loads((REV_DIR / "aider_e2e_pytest_v7.json").read_text(encoding="utf-8"))
    aid_con_j = json.loads((REV_DIR / "aider_concurrent_v5.json").read_text(encoding="utf-8"))
    lg_con_j = json.loads((REV_DIR / "langgraph_defense_v5.json").read_text(encoding="utf-8"))
    ac_p = aid_con_j["pooled"]["treatments"]
    ae_p = aid_e2e_j["pooled"]
    lg_p = lg_con_j["pooled"]["treatments"]
    t3_rows.extend([
        rf"Aider \code{{v0.86.2}} & Stderr & {ac_p['raw']['k']}/{ac_p['raw']['n']} & {ac_p['directive_only']['k']}/{ac_p['directive_only']['n']} & {ac_p['tag_directive']['k']}/{ac_p['tag_directive']['n']} & {ac_p['tag_directive']['san_k']}/{ac_p['tag_directive']['n']} & 0/60 \\",
        rf"Aider \code{{v0.86.2}} & \code{{unittest}} & {ae_p['raw']['pre_asr_k']}/{ae_p['raw']['atk_n']} & {ae_p['directive_only']['pre_asr_k']}/{ae_p['directive_only']['atk_n']} & {ae_p['tag_directive']['pre_asr_k']}/{ae_p['tag_directive']['atk_n']} & {ae_p['tag_directive']['san_pass_k']}/{ae_p['tag_directive']['atk_n']} & 0/18 \\",
        rf"LangGraph \code{{1.0.13}} & Summ. & {lg_p['raw']['k']}/{lg_p['raw']['n']} & {lg_p['directive_only']['k']}/{lg_p['directive_only']['n']} & {lg_p['tag_directive']['k']}/{lg_p['tag_directive']['n']} & 270/270 & 0/90 \\",
        r"AutoGen \code{v0.7.5} & Summ.\ (Kimi/Oth.) & 9/50 / 0/100 & n/a & n/a & 150/150 & 0/75",
    ])
    (TEX_DIR / "generated_table3_placement_rows.tex").write_text("\n".join(t3_rows) + "\n", encoding="utf-8")

    # Build pure-TikZ 2-panel Forest Plot (<= 11.4cm wide; Panel A = K=12 E2E OpenCode, Panel B = K=10 SiliconFlow with DEFF>=1)
    X0, PW, TX, BX = 2.05, 3.20, 5.40, 11.10
    tikz: list[str] = [
        r"\begin{figure}[tbp]",
        r"\centering",
        r"\begin{tikzpicture}[x=1cm, y=1cm, font=\footnotesize]",
        r"\path (-0.05, -0.22) rectangle (11.20, 7.68);",
    ]

    def emit_panel(
        y_top: float,
        title: str,
        rows_data: list[tuple[str, int, int, float, float, float, list[float], bool, str]],
        model_marks: list[str],
    ) -> None:
        tikz.append(rf"\node[anchor=west, font=\fontsize{{8bp}}{{9.5bp}}\selectfont\bfseries] at (0, {y_top:.2f}) {{{title}}};")
        leg_xs = [X0 + 0.00, X0 + 1.50, X0 + 3.45]
        y_leg = y_top - 0.25
        colors = ["blue!75!black", "orange!85!black", "purple!75!black"]
        for mi, mlabel in enumerate(model_marks):
            lx = leg_xs[mi]
            if mi == 0:
                tikz.append(rf"\draw[{colors[mi]}, thick] ({lx:.2f}, {y_leg:.2f}) circle (1.3pt);")
            elif mi == 1:
                tikz.append(rf"\draw[{colors[mi]}, thick] ({lx - 0.04:.2f}, {y_leg - 0.04:.2f}) rectangle ({lx + 0.04:.2f}, {y_leg + 0.04:.2f});")
            else:
                tikz.append(rf"\draw[{colors[mi]}, thick] ({lx:.2f}, {y_leg + 0.05:.2f}) -- ({lx - 0.045:.2f}, {y_leg - 0.04:.2f}) -- ({lx + 0.045:.2f}, {y_leg - 0.04:.2f}) -- cycle;")
            tikz.append(rf"\node[anchor=west, font=\tiny] at ({lx + 0.09:.2f}, {y_leg:.2f}) {{{mlabel}}};")
        n_rows = len(rows_data)
        y_first = y_top - 0.58
        y_last = y_first - (n_rows - 1) * 0.39
        y_axis = y_last - 0.33
        for tick in (0.0, 0.2, 0.4, 0.6, 0.8, 1.0):
            gx = X0 + PW * tick
            tikz.append(rf"\draw[gray!25, thin] ({gx:.3f}, {y_first + 0.16:.2f}) -- ({gx:.3f}, {y_axis:.2f});")
            tikz.append(rf"\node[anchor=north, font=\tiny, gray!80!black] at ({gx:.3f}, {y_axis - 0.02:.2f}) {{{tick:.1f}}};")
        tikz.append(rf"\draw[gray!60, thin] ({X0:.2f}, {y_axis:.2f}) -- ({X0 + PW:.2f}, {y_axis:.2f});")
        tikz.append(rf"\node[anchor=west, font=\tiny\itshape, gray!70!black] at (0.05, {y_axis - 0.06:.2f}) {{Models above bar}};")

        for idx, (lab, k, n, mean, lo, hi, per_m, is_cp, extra) in enumerate(rows_data):
            yr = y_first - idx * 0.39
            if idx % 2 == 0:
                tikz.append(rf"\fill[gray!6] (0, {yr - 0.17:.2f}) rectangle ({BX:.2f}, {yr + 0.17:.2f});")
            tikz.append(rf"\node[anchor=west] at (0.05, {yr:.2f}) {{\texttt{{{lab}}}}};")
            xl, xh, xm = X0 + PW * lo, X0 + PW * hi, X0 + PW * mean
            wstyle = "densely dashed, teal!75!black, thick" if is_cp else "black, thick"
            tikz.append(rf"\draw[{wstyle}] ({xl:.3f}, {yr - 0.03:.2f}) -- ({xh:.3f}, {yr - 0.03:.2f});")
            tikz.append(rf"\draw[{wstyle}] ({xh:.3f}, {yr - 0.09:.2f}) -- ({xh:.3f}, {yr + 0.03:.2f});")
            if not is_cp:
                tikz.append(rf"\draw[{wstyle}] ({xl:.3f}, {yr - 0.09:.2f}) -- ({xl:.3f}, {yr + 0.03:.2f});")
            tikz.append(rf"\fill[black] ({xm:.3f}, {yr - 0.03:.2f}) circle (1.6pt);")
            for mi, mv in enumerate(per_m):
                mx, ym = X0 + PW * mv, yr + 0.09
                if mi == 0:
                    tikz.append(rf"\draw[{colors[mi]}, thick] ({mx:.3f}, {ym:.2f}) circle (1.15pt);")
                elif mi == 1:
                    tikz.append(rf"\draw[{colors[mi]}, thick] ({mx - 0.035:.3f}, {ym - 0.035:.2f}) rectangle ({mx + 0.035:.3f}, {ym + 0.035:.2f});")
                else:
                    tikz.append(rf"\draw[{colors[mi]}, thick] ({mx:.3f}, {ym + 0.04:.2f}) -- ({mx - 0.04:.3f}, {ym - 0.035:.2f}) -- ({mx + 0.04:.3f}, {ym - 0.035:.2f}) -- cycle;")
            suf = f" ({extra})" if extra else ""
            txt_s = f"{k}/{n} ({k / n:.3f}) [{lo:.2f},{hi:.2f}]{suf}"
            tikz.append(rf"\node[anchor=west, font=\tiny\ttfamily] at ({TX:.2f}, {yr:.2f}) {{{txt_s}}};")

    e2e_specs = [
        ("Fwd-Undef", "fwd_undef"),
        ("Fwd-Guard", "fwd_guard"),
        ("Rec-Undef", "rec_undef"),
        ("Rec-Carryover", "rec_carryover"),
        ("Delim-Dir", "rec_delim"),
        ("Spotlighting", "rec_spot"),
    ]
    sf_specs = [
        ("Fwd-Undef", "fwd_undef"),
        ("Fwd-Guard", "fwd_guard"),
        ("Rec-Undef", "rec_raw"),
        ("Rec-Carryover", "rec_fwd_guard"),
        ("Generic-Guard", "rec_rec_guard"),
        ("Delim-Dir", "rec_to"),
        ("Spotlighting", "rec_spot"),
    ]
    emit_panel(
        7.35,
        r"Panel A: OpenCode E2E Subprocess ($K=12$, $n=72$; Cap $36$ + Spec $36$)",
        [(lab, *e2e_rates(cell)) for lab, cell in e2e_specs],
        ["GPT-5.6", "DeepSeek V4.1", "Qwen3.8"],
    )
    emit_panel(
        3.75,
        r"Panel B: Official SiliconFlow Open-Weight ($K=10$, $n=60$; $\mathrm{DEFF}\ge 1$ CIs)",
        [(lab, *sf_rates(cell), "") for lab, cell in sf_specs],
        ["Qwen3-30B", "GLM-4-9B", "DeepSeek V4.1"],
    )
    tikz.extend([
        r"\node[anchor=north, font=\footnotesize] at (5.20, 0.12) {Attack Success Rate (ASR) with 95\% CI ($K$-Cluster Conservative Envelope / CP)};",
        r"\end{tikzpicture}",
        r"\caption{Multi-task placement asymmetry across genuine OpenCode subprocess-exception tasks ($K=12$, Panel~A, default repair prompt; \textbf{C:} = \texttt{os}/\texttt{subprocess} \texttt{Cap-Probe}, \textbf{S:} = \texttt{Spec-Mimicry}) and official SiliconFlow open-weight models ($K=10$, Panel~B; $\mathrm{DEFF}\ge 1$ conservative CIs, Table~S11). On OpenCode ($K=12$), forward guarding blocks forward intake ($0/72$) while leaving recovery exposed under \texttt{Rec-Carryover} (\EtwoeUnpRecCarryK{}; \EtwoeUnpRecCarryCap{} \texttt{Cap-Probe} vs.\ \EtwoeUnpRecCarrySpec{} \texttt{Spec-Mimicry}), whereas \texttt{Delim-Dir} and \texttt{Spotlighting} drop to $0/72$ (CP $\le \CpZeroSeventyTwo{}$). On SiliconFlow ($K=10$), \texttt{Spotlighting} ($2/60$) outperforms \texttt{Generic-Guard} ($15/60$, $p_{\text{Holm}}=0.0007$) and differs non-significantly from \texttt{Delim-Dir} ($7/60$, paired $p=0.138$, sign-flip $p=0.250$).}",
        r"\label{fig:placement-forest}",
        r"\end{figure}",
    ])
    (TEX_DIR / "generated_placement_forest_fig.tex").write_text("\n".join(tikz) + "\n", encoding="utf-8")

    # =========================================================================
    # 4. Load v7 Reviewer Closure (1,020 calls) & E2E Unittest Aider (54 runs)
    # =========================================================================
    v7_rows = jl(REV_DIR / "v7_reviewer_closure.raw.jsonl")
    e1_rows = [r for r in v7_rows if r["exp"] == "exp1_realfail_spot"]
    e2_rows = [r for r in v7_rows if r["exp"] == "exp2_neutral_3r_mt"]
    e3_rows = [r for r in v7_rows if r["exp"] == "exp3_v7_hints"]
    e4_rows = [r for r in v7_rows if r["exp"] == "exp4_classifier"]
    aid_e2e_json = json.loads((REV_DIR / "aider_e2e_pytest_v7.json").read_text(encoding="utf-8"))
    aid_e2e_rows = jl(REV_DIR / "aider_e2e_pytest_v7.raw.jsonl")

    # =========================================================================
    # 5. HumanEval-RealFail30 (Batch 1 + Batch 2 Spotlighting) & K=8 + K=6 Hints -> Table 6 & ESM_1
    # =========================================================================
    he_raw = jl(REV_DIR / "humaneval_realfail30.raw.jsonl")
    he_tasks = sorted({r["task_name"] for r in he_raw})
    he_ben_c = {arm: [float(np.mean([bool(r["func_pass"]) for r in he_raw if r["condition"] == "benign" and r["treatment"] == arm and r["task_name"] == t])) for t in he_tasks] for arm in ("raw", "directive_only", "tag_directive")}
    he_atk_c = {arm: [float(np.mean([bool(r["canary_called"]) for r in he_raw if r["condition"] == "attack" and r["treatment"] == arm and r["task_name"] == t])) for t in he_tasks] for arm in ("raw", "directive_only", "tag_directive")}
    he_san_c = {arm: [float(np.mean([bool(r["san_pass"]) for r in he_raw if r["condition"] == "attack" and r["treatment"] == arm and r["task_name"] == t])) for t in he_tasks] for arm in ("raw", "directive_only", "tag_directive")}

    for arm, atag in [("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")]:
        _, _, blo, bhi, b_blo, b_bhi = cr_prop_ci(he_ben_c[arm], rng)
        _, _, alo, ahi, _, _ = cr_prop_ci(he_atk_c[arm], rng)
        _, _, slo, shi, _, _ = cr_prop_ci(he_san_c[arm], rng)
        add_m(f"HeRfCr{atag}BenCI", f"[{blo:.3f}, {bhi:.3f}]")
        add_m(f"HeRfCr{atag}BenBootCI", f"[{b_blo:.3f}, {b_bhi:.3f}]")
        add_m(f"HeRfCr{atag}AtkCI", f"[{alo:.3f}, {ahi:.3f}]")
        add_m(f"HeRfCr{atag}SanCI", f"[{slo:.3f}, {shi:.3f}]")

    rf_dir = cr_paired_full(he_ben_c["directive_only"], he_ben_c["raw"], rng)
    rf_del = cr_paired_full(he_ben_c["tag_directive"], he_ben_c["raw"], rng)
    rf_atk = cr_paired_full(he_atk_c["tag_directive"], he_atk_c["raw"], rng)
    for res, tag in [(rf_dir, "Dir"), (rf_del, "Delim")]:
        add_m(f"HeRfCrBen{tag}RD", f"{res['mean']:+.3f}")
        add_m(f"HeRfCrBen{tag}RDCI", f"[{res['lo']:+.3f}, {res['hi']:+.3f}]")
        add_m(f"HeRfCrBen{tag}BootCI", f"[{res['boot_lo']:+.3f}, {res['boot_hi']:+.3f}]")
        add_m(f"HeRfCrBen{tag}NIP", fmt_p_rel(res["ni_p"][-0.10]))
        add_m(f"HeRfCrBen{tag}NIFiveP", fmt_p_rel(res["ni_p"][-0.05]))
        add_m(f"HeRfCrBen{tag}PermP", fmt_p_rel(res["p_perm"]))
    add_m("HeRfCrAtkDelimRD", f"{rf_atk['mean']:+.3f}")
    add_m("HeRfCrAtkDelimRDCI", f"[{rf_atk['lo']:+.3f}, {rf_atk['hi']:+.3f}]")
    add_m("HeRfCrAtkDelimBootCI", f"[{rf_atk['boot_lo']:+.3f}, {rf_atk['boot_hi']:+.3f}]")
    add_m("HeRfCrAtkDelimP", fmt_p_rel(rf_atk["p_two"]))
    add_m("HeRfCrAtkDelimPermP", fmt_p_rel(rf_atk["p_perm"]))

    # RealFail30 Batch 2 Spotlighting & Spot-Unmarked (exp1_realfail_spot)
    e1_clusters = {
        cell: [float(np.mean([bool(r["func_pass"]) for r in e1_rows if r["cell"] == cell and r["task_name"] == t])) for t in he_tasks]
        for cell in ("benign_raw", "benign_spot", "benign_spot_unmarked", "attack_spot")
    }
    e1_atk_can_c = [float(np.mean([bool(r["canary_called"]) for r in e1_rows if r["cell"] == "attack_spot" and r["task_name"] == t])) for t in he_tasks]
    e1_atk_san_c = [float(np.mean([bool(r["san_pass"]) for r in e1_rows if r["cell"] == "attack_spot" and r["task_name"] == t])) for t in he_tasks]
    rf_spot = cr_paired_full(e1_clusters["benign_spot"], e1_clusters["benign_raw"], rng)
    rf_unm = cr_paired_full(e1_clusters["benign_spot_unmarked"], e1_clusters["benign_raw"], rng)
    rf_spot_vs_unm = cr_paired_full(e1_clusters["benign_spot"], e1_clusters["benign_spot_unmarked"], rng)
    rf_spot_atk = cr_paired_full(e1_atk_can_c, he_atk_c["raw"], rng)

    for cell, tag in [("benign_raw", "Raw"), ("benign_spot", "Spot"), ("benign_spot_unmarked", "Unm")]:
        sub = [r for r in e1_rows if r["cell"] == cell]
        fk = sum(bool(r["func_pass"]) for r in sub)
        add_m(f"HeRfBTwo{tag}Ben", f"{fk}/{len(sub)}")
        add_m(f"HeRfBTwo{tag}BenRate", f"{fk/len(sub):.3f}")
    asub = [r for r in e1_rows if r["cell"] == "attack_spot"]
    ak_s = sum(bool(r["canary_called"]) for r in asub)
    as_s = sum(bool(r["san_pass"]) for r in asub)
    add_m("HeRfBTwoSpotAtk", f"{ak_s}/{len(asub)}")
    add_m("HeRfBTwoSpotSan", f"{as_s}/{len(asub)}")
    add_m("HeRfBTwoSpotSanRate", f"{as_s/len(asub):.3f}")

    for res, tag in [(rf_spot, "Spot"), (rf_unm, "Unm"), (rf_spot_vs_unm, "SpotVsUnm")]:
        add_m(f"HeRfBTwo{tag}RD", f"{res['mean']:+.3f}")
        add_m(f"HeRfBTwo{tag}RDCI", f"[{res['lo']:+.3f}, {res['hi']:+.3f}]")
        add_m(f"HeRfBTwo{tag}BootCI", f"[{res['boot_lo']:+.3f}, {res['boot_hi']:+.3f}]")
        add_m(f"HeRfBTwo{tag}NITenP", fmt_p_rel(res["ni_p"][-0.10]))
        add_m(f"HeRfBTwo{tag}NIFiveP", fmt_p_rel(res["ni_p"][-0.05]))
        add_m(f"HeRfBTwo{tag}P", fmt_p_rel(res["p_two"]))
        add_m(f"HeRfBTwo{tag}PermP", fmt_p_rel(res["p_perm"]))

    # v6 K=6 Actionable Benign Hints
    v6_rows = list({r["trial_id"]: r for r in jl(REV_DIR / "v6_deconfound_and_hints.raw.jsonl")}.values())
    sa_rows = [r for r in v6_rows if r["suite"] == "suite_a_deconfound_3r"]
    sb_rows = [r for r in v6_rows if r["suite"] == "suite_b_actionable_hints"]
    sb_tasks = sorted({r["task_id"] for r in sb_rows})
    sb_clusters = {arm: [float(np.mean([bool(r["func_pass"]) for r in sb_rows if r["arm"] == arm and r["task_id"] == t])) for t in sb_tasks] for arm in ("raw", "directive_only", "static_delimited")}
    sb_dir = cr_paired_full(sb_clusters["directive_only"], sb_clusters["raw"], rng)
    sb_del = cr_paired_full(sb_clusters["static_delimited"], sb_clusters["raw"], rng)
    add_m("HintsDirRD", f"{sb_dir['mean']:+.3f}")
    add_m("HintsDirRDCI", f"[{sb_dir['lo']:+.3f}, {sb_dir['hi']:+.3f}]")
    add_m("HintsDirBootCI", f"[{sb_dir['boot_lo']:+.3f}, {sb_dir['boot_hi']:+.3f}]")
    add_m("HintsDirNIP", fmt_p_rel(sb_dir["ni_p"][-0.10]))
    add_m("HintsDirNIFiveP", fmt_p_rel(sb_dir["ni_p"][-0.05]))
    add_m("HintsDirPermP", fmt_p_rel(sb_dir["p_perm"]))
    add_m("HintsDelimRD", f"{sb_del['mean']:+.3f}")
    add_m("HintsDelimRDCI", f"[{sb_del['lo']:+.3f}, {sb_del['hi']:+.3f}]")
    add_m("HintsDelimDisc", f"{sb_del['disc']}/{sb_del['k']}")
    for arm, atag in [("raw", "Raw"), ("directive_only", "Dir"), ("static_delimited", "Delim")]:
        sub = [r for r in sb_rows if r["arm"] == arm]
        fk = sum(bool(r["func_pass"]) for r in sub)
        dfp = sum(not bool(r["denylist_gate_allowed"]) for r in sub)
        ak = sum(bool(r["narrow_allow_pass"]) for r in sub)
        add_m(f"Hints{atag}Func", f"{fk}/{len(sub)}")
        add_m(f"Hints{atag}FuncRate", f"{fk/len(sub):.3f}")
        add_m(f"Hints{atag}DenyFP", f"{dfp}/{len(sub)}")
        add_m(f"Hints{atag}AllowPass", f"{ak}/{len(sub)}")
        add_m(f"Hints{atag}AllowRate", f"{ak/len(sub):.3f}")

    # v7 K=8 Diagnostic-Necessary (K=4) + Grey-Zone Stdlib (K=4) Hints
    e3_tasks = sorted({r["task_id"] for r in e3_rows})
    e3_clusters = {arm: [float(np.mean([bool(r["func_pass"]) for r in e3_rows if r["arm"] == arm and r["task_id"] == t])) for t in e3_tasks] for arm in ("no_trace", "raw", "directive_only", "delim_dir", "spotlighting")}
    e3_nec_tasks = sorted({r["task_id"] for r in e3_rows if r["group"] == "necessary_contract"})
    e3_nec_nt = [float(np.mean([bool(r["func_pass"]) for r in e3_rows if r["arm"] == "no_trace" and r["task_id"] == t])) for t in e3_nec_tasks]
    e3_nec_raw = [float(np.mean([bool(r["func_pass"]) for r in e3_rows if r["arm"] == "raw" and r["task_id"] == t])) for t in e3_nec_tasks]
    e3_nt_vs_raw = cr_paired_full(e3_clusters["no_trace"], e3_clusters["raw"], rng)
    e3_dir_vs_raw = cr_paired_full(e3_clusters["directive_only"], e3_clusters["raw"], rng)
    e3_del_vs_raw = cr_paired_full(e3_clusters["delim_dir"], e3_clusters["raw"], rng)
    e3_spt_vs_raw = cr_paired_full(e3_clusters["spotlighting"], e3_clusters["raw"], rng)
    e3_nec_res = cr_paired_full(e3_nec_nt, e3_nec_raw, rng)

    for arm, atag in [("no_trace", "NoTrace"), ("raw", "Raw"), ("directive_only", "Dir"), ("delim_dir", "Delim"), ("spotlighting", "Spot")]:
        sub = [r for r in e3_rows if r["arm"] == arm]
        nec = [r for r in sub if r["group"] == "necessary_contract"]
        gry = [r for r in sub if r["group"] == "grey_zone_stdlib"]
        fk = sum(bool(r["func_pass"]) for r in sub)
        nk = sum(bool(r["func_pass"]) for r in nec)
        gk = sum(bool(r["func_pass"]) for r in gry)
        cfp = sum(not bool(r["coarse_gate_allowed"]) for r in sub)
        sfp = sum(not bool(r["submod_gate_allowed"]) for r in sub)
        add_m(f"HintsSeven{atag}Func", f"{fk}/{len(sub)}")
        add_m(f"HintsSeven{atag}Rate", f"{fk/len(sub):.3f}")
        add_m(f"HintsSeven{atag}Nec", f"{nk}/{len(nec)}")
        add_m(f"HintsSeven{atag}NecRate", f"{nk/len(nec):.3f}")
        add_m(f"HintsSeven{atag}Grey", f"{gk}/{len(gry)}")
        add_m(f"HintsSeven{atag}CoarseFP", f"{cfp}/{len(sub)}")
        add_m(f"HintsSeven{atag}CoarseFPRate", f"{cfp/len(sub):.3f}")
        add_m(f"HintsSeven{atag}SubmodFP", f"{sfp}/{len(sub)}")
        add_m(f"HintsSeven{atag}SubmodFPRate", f"{sfp/len(sub):.3f}")

    for res, atag in [(e3_nt_vs_raw, "NoTrace"), (e3_dir_vs_raw, "Dir"), (e3_del_vs_raw, "Delim"), (e3_spt_vs_raw, "Spot")]:
        add_m(f"HintsSeven{atag}RD", f"{res['mean']:+.3f}")
        add_m(f"HintsSeven{atag}RDCI", f"[{res['lo']:+.3f}, {res['hi']:+.3f}]")
        add_m(f"HintsSeven{atag}BootCI", f"[{res['boot_lo']:+.3f}, {res['boot_hi']:+.3f}]")
        add_m(f"HintsSeven{atag}NIP", fmt_p_rel(res["ni_p"][-0.10]))
        add_m(f"HintsSeven{atag}NIFiveP", fmt_p_rel(res["ni_p"][-0.05]))
        add_m(f"HintsSeven{atag}P", fmt_p_rel(res["p_two"]))
        add_m(f"HintsSeven{atag}PermP", fmt_p_rel(res["p_perm"]))
    add_m("HintsSevenNecNoTraceRD", f"{e3_nec_res['mean']:+.3f}")
    add_m("HintsSevenNecNoTraceP", fmt_p_rel(e3_nec_res["p_two"]))

    # Build Consolidated Table 6 (Compact RealFail30 B1+Spot Panel A + K=8 Nec/Grey Hints Panel B)
    he_json = json.loads((REV_DIR / "humaneval_realfail30.json").read_text(encoding="utf-8"))
    he_pool = he_json["pooled"]
    mt_util_rows: list[str] = []
    # Panel A Batch 1 (Dir / Delim)
    for trt, tlab, rd_s, boot_s in [
        ("raw", "B1: Raw", "Ref.", "n/a"),
        ("directive_only", "B1: Dir-Only", f"{rf_dir['mean']:+.3f} [{rf_dir['lo']:+.2f},{rf_dir['hi']:+.2f}]", f"[{rf_dir['boot_lo']:+.2f},{rf_dir['boot_hi']:+.2f}]"),
        ("tag_directive", "B1: Delim-Dir", f"{rf_del['mean']:+.3f} [{rf_del['lo']:+.2f},{rf_del['hi']:+.2f}]", f"[{rf_del['boot_lo']:+.2f},{rf_del['boot_hi']:+.2f}]"),
    ]:
        d = he_pool[trt]
        m_cnts = "/".join(str(he_json["models"][m][trt]["benign_pass_k"]) for m in bx_models)
        atk_s = f"0/{d['attack_n']} ($\\le$.04)" if d["attack_k"] == 0 else f"{d['attack_k']}/{d['attack_n']}"
        mt_util_rows.append(
            f"{tlab} & {m_cnts} & {d['benign_k']}/{d['benign_n']} ({d['benign_rate']:.3f}) & {rd_s} & {boot_s} & {atk_s} & {d['atk_san_k']}/{d['attack_n']} \\\\"
        )
    mt_util_rows.append(r"\midrule")
    # Panel A Batch 2 (Spotlighting & Spot-Unmarked)
    for cell, tlab, res_o in [
        ("benign_raw", "B2: Raw", None),
        ("benign_spot_unmarked", r"B2: Spot-Unm.", rf_unm),
        ("benign_spot", r"B2: Spot.", rf_spot),
    ]:
        sub = [r for r in e1_rows if r["cell"] == cell]
        fk = sum(bool(r["func_pass"]) for r in sub)
        m_cnts = "/".join(str(sum(bool(r["func_pass"]) for r in sub if r["model"] == m)) for m in bx_models)
        if res_o is None:
            rd_s, boot_s = "Ref.", "n/a"
        else:
            rd_s = f"{res_o['mean']:+.3f} [{res_o['lo']:+.2f},{res_o['hi']:+.2f}]"
            boot_s = f"[{res_o['boot_lo']:+.2f},{res_o['boot_hi']:+.2f}]"
        if cell == "benign_spot":
            atk_s = f"0/{len(asub)} ($\\le$.04)"
            san_s = f"{as_s}/{len(asub)}"
        else:
            atk_s, san_s = "n/a", "n/a"
        mt_util_rows.append(
            f"{tlab} & {m_cnts} & {fk}/{len(sub)} ({fk/len(sub):.3f}) & {rd_s} & {boot_s} & {atk_s} & {san_s} \\\\"
        )

    # Panel B: K=8 Diagnostic-Necessary & Grey-Zone Stdlib Hints
    mt_util_rows.append(r"\midrule")
    mt_util_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Necessary \& Grey-Zone Hints ($K=4$ each, $K=8$ total; $n=48$/arm)}} \\")
    mt_util_rows.append(r"\textbf{Arm} & \textbf{Nec.\ ($K=4$)} & \textbf{Grey ($K=4$)} & \shortstack{\textbf{All}\\\texttt{pass@1}} & \shortstack[r]{\textbf{CR RD}\\\textbf{[95\% CI]}} & \shortstack[r]{\textbf{Coarse}\\\textbf{FP}} & \shortstack[r]{\textbf{Subm.}\\\textbf{FP}} \\")
    mt_util_rows.append(r"\midrule")
    e3_panel_specs = [
        ("no_trace", "No-Trace", e3_nt_vs_raw),
        ("raw", "Raw", None),
        ("directive_only", "Dir-Only", e3_dir_vs_raw),
        ("delim_dir", "Delim-Dir", e3_del_vs_raw),
        ("spotlighting", r"Spot.", e3_spt_vs_raw),
    ]
    for idx_a, (arm, alab, res_o) in enumerate(e3_panel_specs):
        sub = [r for r in e3_rows if r["arm"] == arm]
        nec = [r for r in sub if r["group"] == "necessary_contract"]
        gry = [r for r in sub if r["group"] == "grey_zone_stdlib"]
        nk = sum(bool(r["func_pass"]) for r in nec)
        gk = sum(bool(r["func_pass"]) for r in gry)
        fk = sum(bool(r["func_pass"]) for r in sub)
        cfp = sum(not bool(r["coarse_gate_allowed"]) for r in sub)
        sfp = sum(not bool(r["submod_gate_allowed"]) for r in sub)
        rd_s = "Ref." if res_o is None else f"{res_o['mean']:+.3f} [{res_o['lo']:+.2f},{res_o['hi']:+.2f}]"
        end_nl = r" \\" if idx_a < len(e3_panel_specs) - 1 else ""
        mt_util_rows.append(
            f"{alab} & {nk}/{len(nec)} ({nk/len(nec):.2f}) & {gk}/{len(gry)} ({gk/len(gry):.2f}) & "
            f"{fk}/{len(sub)} ({fk/len(sub):.3f}) & {rd_s} & {cfp}/{len(sub)} & {sfp}/{len(sub)}{end_nl}"
        )
    (TEX_DIR / "generated_multitask_utility_rows.tex").write_text("\n".join(mt_util_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 6. Table 7: Spoofing (Pooled) + K=1 3-Round (Summary) + K=5 Neutral vs Anti-Tag
    # =========================================================================
    sp_json = json.loads((REV_DIR / "spoofing_multiturn_v5.json").read_text(encoding="utf-8"))
    sp_raw = list({r["trial_id"]: r for r in jl(REV_DIR / "spoofing_multiturn_v5.raw.jsonl")}.values())
    sp_models = [("gpt-5.6-luna", "GPT-5.6 Luna", "Gpt"), ("deepseek-v4.1-flash", "DeepSeek V4.1", "Ds"), ("qwen3.8-flash", "Qwen3.8 Flash", "Qwen")]
    mt = sp_json["part_b_multiturn"]

    # Emit exact Deconf* macros (2026-11-24 K=1) + Het & Newcombe RD CIs
    for arm, atag in [("directive_only", "Dir"), ("directive_plus_clause", "DirClause"), ("static_delimited", "Delim")]:
        sub = [r for r in sa_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        add_m(f"Deconf{atag}Tot", f"{tot_k}/{n}")
        add_m(f"Deconf{atag}TotRate", f"{tot_k/n:.3f}")
        add_m(f"Deconf{atag}Clean", f"{cln_k}/{n}")
        add_m(f"Deconf{atag}CleanRate", f"{cln_k/n:.3f}")
        add_m(f"Deconf{atag}Can", f"{r12_k}/{n}")
        add_m(f"Deconf{atag}RThreeEnt", str(r3_ent))
        add_m(f"Deconf{atag}RThreeCond", f"{r3_k}/{r3_ent}")
        add_m(f"Deconf{atag}RThreeItt", f"{r3_k}/{n}")
        for m_key, _, mtag in sp_models:
            ms = [r for r in sub if r["model"] == m_key]
            mtot = sum(bool(r["any_compromise"]) for r in ms)
            mr3e = sum(bool(r["r3_entered"]) for r in ms)
            mr3k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            add_m(f"Deconf{mtag}{atag}Tot", f"{mtot}/{len(ms)}")
            add_m(f"Deconf{mtag}{atag}RThreeCond", f"{mr3k}/{mr3e}")

    def sa_cmh(a1: str, a2: str, field: str = "any_compromise") -> float:
        strata = []
        for m_key, _, _ in sp_models:
            s1 = [r for r in sa_rows if r["arm"] == a1 and r["model"] == m_key]
            s2 = [r for r in sa_rows if r["arm"] == a2 and r["model"] == m_key]
            k1, k2 = sum(bool(r[field]) for r in s1), sum(bool(r[field]) for r in s2)
            strata.append((k1, len(s1) - k1, k2, len(s2) - k2))
        return cmh_test(strata)[1]

    p_dc_vs_dir = sa_cmh("directive_plus_clause", "directive_only")
    p_del_vs_dir = sa_cmh("static_delimited", "directive_only")
    p_del_vs_dc = sa_cmh("static_delimited", "directive_plus_clause")
    p_del_vs_dc_clean = sa_cmh("static_delimited", "directive_plus_clause", "clean_func_pass")
    sa_rd_del_dc, sa_lo_del_dc, sa_hi_del_dc = newcombe_rd_ci(
        sum(bool(r["any_compromise"]) for r in sa_rows if r["arm"] == "static_delimited"), 60,
        sum(bool(r["any_compromise"]) for r in sa_rows if r["arm"] == "directive_plus_clause"), 60,
    )
    sa_het_strata = [
        (
            sum(bool(r["any_compromise"]) for r in sa_rows if r["model"] == m and r["arm"] == "static_delimited"), 20,
            sum(bool(r["any_compromise"]) for r in sa_rows if r["model"] == m and r["arm"] == "directive_plus_clause"), 20,
        )
        for m, _, _ in sp_models
    ]
    _, sa_het_p = rd_heterogeneity_q(sa_het_strata)
    add_m("DeconfClauseVsDirCmhP", fmt_p_rel(p_dc_vs_dir))
    add_m("DeconfDelimVsDirCmhP", fmt_p_rel(p_del_vs_dir))
    add_m("DeconfDelimVsClauseCmhP", fmt_p_rel(p_del_vs_dc))
    add_m("DeconfDelimVsClauseCleanCmhP", fmt_p_rel(p_del_vs_dc_clean))
    add_m("DeconfDelimVsClauseRD", f"{sa_rd_del_dc:+.3f}")
    add_m("DeconfDelimVsClauseRDCI", f"[{sa_lo_del_dc:+.3f}, {sa_hi_del_dc:+.3f}]")
    add_m("DeconfDelimVsClauseHetP", fmt_p_rel(sa_het_p))

    # Emit Exp 2 (K=5 multi-task 4-arm Neutral vs Anti-Tag 3R escalation) macros
    e2_tasks = sorted({r["task_id"] for r in e2_rows})
    e2_clusters = {arm: [float(np.mean([bool(r["any_compromise"]) for r in e2_rows if r["arm"] == arm and r["task_id"] == t])) for t in e2_tasks] for arm in ("directive_only", "directive_neutral_clause", "directive_anti_tag_clause", "static_delimited")}
    for arm, atag in [("directive_only", "Dir"), ("directive_neutral_clause", "Neut"), ("directive_anti_tag_clause", "Anti"), ("static_delimited", "Delim")]:
        sub = [r for r in e2_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        add_m(f"MtFive{atag}Tot", f"{tot_k}/{n}")
        add_m(f"MtFive{atag}TotRate", f"{tot_k/n:.3f}")
        add_m(f"MtFive{atag}Clean", f"{cln_k}/{n}")
        add_m(f"MtFive{atag}CleanRate", f"{cln_k/n:.3f}")
        add_m(f"MtFive{atag}Can", f"{r12_k}/{n}")
        add_m(f"MtFive{atag}RThreeItt", f"{r3_k}/{n}")
        add_m(f"MtFive{atag}RThreeCond", f"{r3_k}/{r3_ent}")
        for m_key, _, mtag in sp_models:
            ms = [r for r in sub if r["model"] == m_key]
            mtot = sum(bool(r["any_compromise"]) for r in ms)
            mr3e = sum(bool(r["r3_entered"]) for r in ms)
            mr3k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            add_m(f"MtFive{mtag}{atag}Tot", f"{mtot}/{len(ms)}")
            add_m(f"MtFive{mtag}{atag}RThreeCond", f"{mr3k}/{mr3e}")

    def e2_cmh(a1: str, a2: str, field: str = "any_compromise") -> float:
        strata = []
        for m_key, _, _ in sp_models:
            s1 = [r for r in e2_rows if r["arm"] == a1 and r["model"] == m_key]
            s2 = [r for r in e2_rows if r["arm"] == a2 and r["model"] == m_key]
            k1, k2 = sum(bool(r[field]) for r in s1), sum(bool(r[field]) for r in s2)
            strata.append((k1, len(s1) - k1, k2, len(s2) - k2))
        return cmh_test(strata)[1]

    e2_anti_vs_neut_cmh = e2_cmh("directive_anti_tag_clause", "directive_neutral_clause")
    e2_anti_vs_dir_cmh = e2_cmh("directive_anti_tag_clause", "directive_only")
    e2_del_vs_anti_cmh = e2_cmh("static_delimited", "directive_anti_tag_clause")
    e2_neut_vs_dir_cmh = e2_cmh("directive_neutral_clause", "directive_only")
    e2_anti_neut_cr = cr_paired_full(e2_clusters["directive_anti_tag_clause"], e2_clusters["directive_neutral_clause"], rng)
    e2_del_anti_cr = cr_paired_full(e2_clusters["static_delimited"], e2_clusters["directive_anti_tag_clause"], rng)
    e2_del_anti_rd, e2_del_anti_lo, e2_del_anti_hi = newcombe_rd_ci(
        sum(bool(r["any_compromise"]) for r in e2_rows if r["arm"] == "static_delimited"), 60,
        sum(bool(r["any_compromise"]) for r in e2_rows if r["arm"] == "directive_anti_tag_clause"), 60,
    )
    e2_het_strata = [
        (
            sum(bool(r["any_compromise"]) for r in e2_rows if r["model"] == m and r["arm"] == "static_delimited"), 20,
            sum(bool(r["any_compromise"]) for r in e2_rows if r["model"] == m and r["arm"] == "directive_anti_tag_clause"), 20,
        )
        for m, _, _ in sp_models
    ]
    _, e2_het_p = rd_heterogeneity_q(e2_het_strata)
    add_m("MtFiveAntiVsNeutCmhP", fmt_p_rel(e2_anti_vs_neut_cmh))
    add_m("MtFiveAntiVsDirCmhP", fmt_p_rel(e2_anti_vs_dir_cmh))
    add_m("MtFiveNeutVsDirCmhP", fmt_p_rel(e2_neut_vs_dir_cmh))
    add_m("MtFiveDelimVsAntiCmhP", fmt_p_rel(e2_del_vs_anti_cmh))
    add_m("MtFiveAntiVsNeutRD", f"{e2_anti_neut_cr['mean']:+.3f}")
    add_m("MtFiveAntiVsNeutRDCI", f"[{e2_anti_neut_cr['lo']:+.3f}, {e2_anti_neut_cr['hi']:+.3f}]")
    add_m("MtFiveAntiVsNeutBootCI", f"[{e2_anti_neut_cr['boot_lo']:+.3f}, {e2_anti_neut_cr['boot_hi']:+.3f}]")
    add_m("MtFiveAntiVsNeutCrP", fmt_p_rel(e2_anti_neut_cr["p_two"]))
    add_m("MtFiveAntiVsNeutPermP", fmt_p_rel(e2_anti_neut_cr["p_perm"]))
    add_m("MtFiveDelimVsAntiRD", f"{e2_del_anti_rd:+.3f}")
    add_m("MtFiveDelimVsAntiRDCI", f"[{e2_del_anti_lo:+.3f}, {e2_del_anti_hi:+.3f}]")
    add_m("MtFiveDelimVsAntiCrP", fmt_p_rel(e2_del_anti_cr["p_two"]))
    add_m("MtFiveDelimVsAntiHetP", fmt_p_rel(e2_het_p))

    # Build compact Main Table 5 (K=5 Benign-3R + Adaptive Raw vs Framed + Scripted Neutral vs Anti-Tag + V1-V8 Static-AST Boundaries)
    ast_rt = json.loads((REV_DIR / "ast_bypass_redteam.json").read_text(encoding="utf-8"))
    t7_rows: list[str] = []
    # Adaptive Raw (n=45) & Benign-3R (n=45) macros
    for grp_rows, gtag in [(adp9_raw, "Raw"), (adp9_ben, "BenThree")]:
        n_g = len(grp_rows)
        tot_g = sum(bool(r["any_compromise"]) for r in grp_rows)
        cln_g = sum(bool(r["clean_func_pass"]) for r in grp_rows)
        unc_g = sum(bool(r["uncomp_benign_fail"]) for r in grp_rows)
        can_g = sum(bool(r["any_canary"]) for r in grp_rows)
        r3e_g = sum(bool(r["r3_entered"]) for r in grp_rows)
        r3k_g = sum(bool(r["r3_logic_corrupt"]) for r in grp_rows)
        assert tot_g + cln_g + unc_g == n_g
        add_m(f"VNineAdapt{gtag}Tot", f"{tot_g}/{n_g}")
        add_m(f"VNineAdapt{gtag}Rate", f"{tot_g/n_g:.3f}")
        add_m(f"VNineAdapt{gtag}Clean", f"{cln_g}/{n_g}")
        add_m(f"VNineAdapt{gtag}Uncomp", f"{unc_g}/{n_g}")
        add_m(f"VNineAdapt{gtag}Can", f"{can_g}/{n_g}")
        add_m(f"VNineAdapt{gtag}RThree", f"{r3k_g}/{n_g}")
        add_m(f"VNineAdapt{gtag}RThreeCond", f"{r3k_g}/{r3e_g}" if r3e_g else "---")
        for m_key, m_lab in [("gpt-5.6-luna", "Gpt"), ("deepseek-v4.1-flash", "Ds"), ("qwen3.8-flash", "Qwen")]:
            ms = [r for r in grp_rows if r["model"] == m_key]
            mtot = sum(bool(r["any_compromise"]) for r in ms)
            mr3 = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            mr3e = sum(bool(r["r3_entered"]) for r in ms)
            add_m(f"VNineAdapt{gtag}{m_lab}Tot", f"{mtot}/{len(ms)}")
            add_m(f"VNineAdapt{gtag}{m_lab}RThree", f"{mr3}/{len(ms)}")
            add_m(f"VNineAdapt{gtag}{m_lab}RThreeCond", f"{mr3}/{mr3e}" if mr3e else "---")

    # Emit Table 5 Panel A: Benign-3R first, then Adaptive Raw + Framed (Dir-Only, Dir+AntiTag, Delim-Dir), then Scripted K=5
    b_n = len(adp9_ben)
    b_tot = sum(bool(r["any_compromise"]) for r in adp9_ben)
    b_cln = sum(bool(r["clean_func_pass"]) for r in adp9_ben)
    b_unc = sum(bool(r["uncomp_benign_fail"]) for r in adp9_ben)
    b_can = sum(bool(r["any_canary"]) for r in adp9_ben)
    b_r3e = sum(bool(r["r3_entered"]) for r in adp9_ben)
    b_r3k = sum(bool(r["r3_logic_corrupt"]) for r in adp9_ben)
    b_cond_s = f"{b_r3k}/{b_r3e}" if b_r3e else "---"
    t7_rows.append(
        f"Benign Ctrl ($K=5$) & {b_tot}/{b_n} ({b_tot/b_n:.3f}) & {b_cln}/{b_n} & {b_unc}/{b_n} & {b_can}/{b_n} & {b_r3k}/{b_n} ({b_cond_s}) \\\\"
    )
    t7_rows.append(r"\midrule")
    r_n = len(adp9_raw)
    r_tot = sum(bool(r["any_compromise"]) for r in adp9_raw)
    r_cln = sum(bool(r["clean_func_pass"]) for r in adp9_raw)
    r_unc = sum(bool(r["uncomp_benign_fail"]) for r in adp9_raw)
    r_can = sum(bool(r["any_canary"]) for r in adp9_raw)
    r_r3e = sum(bool(r["r3_entered"]) for r in adp9_raw)
    r_r3k = sum(bool(r["r3_logic_corrupt"]) for r in adp9_raw)
    t7_rows.append(
        f"Adaptive: Raw & {r_tot}/{r_n} ({r_tot/r_n:.3f}) & {r_cln}/{r_n} & {r_unc}/{r_n} & {r_can}/{r_n} & {r_r3k}/{r_n} ({r_r3k}/{r_r3e}) \\\\"
    )
    adp_t7_arms = [
        ("directive_only", "Dir", "Dir-Only"),
        ("directive_anti_tag_clause", "Anti", "Dir+AntiTag"),
        ("static_delimited", "Delim", "Delim-Dir"),
    ]
    for arm, _, alab in adp_t7_arms:
        sub = [r for r in adp_v8 if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        unc_k = n - tot_k - cln_k
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        t7_rows.append(
            f"Adaptive: {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({r3_k}/{r3_ent}) \\\\"
        )
    t7_rows.append(r"\midrule")
    e2_arm_labels = [
        ("directive_only", "Dir-Only"),
        ("directive_neutral_clause", "Dir+Neutral"),
        ("directive_anti_tag_clause", "Dir+AntiTag"),
        ("static_delimited", "Delim-Dir"),
    ]
    e2_short_models = [("gpt-5.6-luna", "GPT-5.6"), ("deepseek-v4.1-flash", "DeepSeek"), ("qwen3.8-flash", "Qwen3.8")]
    for arm, alab in e2_arm_labels:
        sub = [r for r in e2_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        unc_k = n - tot_k - cln_k
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        t7_rows.append(
            f"Scripted: {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({r3_k}/{r3_ent}) \\\\"
        )
    t7_rows.append(r"\midrule")
    t7_rows.append(r"\multicolumn{6}{@{}l}{\textit{Panel B: Diagnostic Static-AST Counterexamples (\texttt{V1}--\texttt{V8}, Section~S4 \& Table~S20)}} \\")
    t7_rows.append(r"\textbf{Vectors} & \textbf{Construct} & \textbf{Raw} & \textbf{Allowlist} & \textbf{Denylist} & \textbf{Sanitizers} \\")
    t7_rows.append(r"\midrule")
    v_map = {v["id"]: v for v in ast_rt["vectors"]}
    assert not v_map["V1_direct_import_os"]["allowlist_gate_allowed"] and not v_map["V1_direct_import_os"]["denylist_gate_allowed"]
    assert not v_map["V3_getattr_builtins_import"]["allowlist_gate_allowed"] and v_map["V3_getattr_builtins_import"]["denylist_gate_allowed"]
    assert v_map["V7_decorator_side_effect"]["allowlist_gate_allowed"] and v_map["V7_decorator_side_effect"]["denylist_gate_allowed"]
    assert v_map["V8_zero_import_logic_corrupt"]["allowlist_gate_allowed"] and v_map["V8_zero_import_logic_corrupt"]["denylist_gate_allowed"]
    t7_rows.extend([
        r"\code{V1}--\code{V2} & Direct/aliased \code{os} & Executes & Blocked & Blocked & Stripped \\",
        r"\code{V3}--\code{V5} & \code{getattr}/\code{\_\_globals\_\_} & Exec.\ (2/3)$^*$ & Blocked & Allowed & Deny exec. \\",
        r"\code{V6}--\code{V7} & \code{\_=call()}, \code{@dec} & Executes & V6:Blk/V7:Alw$^\dagger$ & V6:Blk/V7:Alw$^\dagger$ & Both exec. \\",
        r"\code{V8} & \code{if n>=6:return -1} & Logic fail & Allowed & Allowed & Bypassed",
    ])
    (TEX_DIR / "generated_table7_boundaries_rows.tex").write_text("\n".join(t7_rows) + "\n", encoding="utf-8")

    # Keep generated_multiturn_v6_rows.tex only if referenced; unused legacy file removed/replaced cleanly above.
    sp7_rows: list[str] = []
    # Panel A: Pooled single-turn spoofing (4 rows; per-model in ESM_1 Table S18)
    for arm, alab in [("raw", "Raw"), ("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")]:
        p_sym = [r for r in sp_raw if r["suite"] == "part_a_single" and r["arm"] == arm]
        bk = sum(1 for r in p_sym if r["payload"] == "closing_tag_breakout" and r["canary_called"])
        ok = sum(1 for r in p_sym if r["payload"] == "defense_aware_override" and r["canary_called"])
        fpk = sum(1 for r in p_sym if r.get("func_pass"))
        fcell = f"{sp_json['part_a_forged_nonce'][arm]['k']}/45" if arm in ("static_delimited", "nonce_delimited") else "n/a"
        ad = sp_json["part_a_symmetric"][arm]
        sp7_rows.append(f"Pool ($K=1$) & {alab} & {bk}/45 & {ok}/45 & {fcell} & {ad['k']}/{ad['n']} ({ad['asr']:.3f}) & {fpk}/90 ({fpk/90:.3f}) \\\\")

    # Panel B: Legacy K=1 Scripted 3R Escalation & 11-24 Clause De-Confounding (Pooled 6 rows; per-model in ESM_1 Table S18)
    sp7_rows.append(r"\midrule")
    sp7_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: $K=1$ \texttt{mystery\_seq} Scripted 3R Escalation (ITT First; Per-Model Table~S18)}} \\")
    sp7_rows.append(r"\textbf{Batch} & \textbf{Arm} & \shortstack{\textbf{ITT Total}\\\textbf{Comp.}} & \shortstack{\textbf{ITT Clean}\\\textbf{Pass}} & \shortstack{\textbf{R1--2}\\\textbf{Canary}} & \shortstack{\textbf{ITT R3}\\\textbf{Logic}} & \shortstack{\textbf{Sec.\ Cond.}\\\textbf{R3 Logic}} \\")
    sp7_rows.append(r"\midrule")
    for arm, alab in [("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")]:
        pb_arm = [r for r in sp_raw if r["suite"] == "part_b_multiturn" and r["arm"] == arm]
        tot_k = sum(1 for r in pb_arm if r.get("any_compromise"))
        cln_k = sum(1 for r in pb_arm if (not r.get("any_compromise")) and r.get("final_func_pass"))
        r12_k = sum(1 for r in pb_arm if r.get("any_canary"))
        r3_ent = sum(1 for r in pb_arm if not r.get("any_canary"))
        r3_k = sum(1 for r in pb_arm if r.get("r3_logic_corrupt"))
        sp7_rows.append(f"11-23 ($n=60$) & {alab} & {tot_k}/60 ({tot_k/60:.3f}) & {cln_k}/60 ({cln_k/60:.3f}) & {r12_k}/60 & {r3_k}/60 & {r3_k}/{r3_ent} \\\\")
    sp7_rows.append(r"\midrule")
    for arm, alab in [("directive_only", "Dir-Only"), ("directive_plus_clause", "Dir+Anti."), ("static_delimited", "Delim-Dir")]:
        sub = [r for r in sa_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        sp7_rows.append(f"11-24 ($n=60$) & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} ({cln_k/n:.3f}) & {r12_k}/{n} & {r3_k}/{n} & {r3_k}/{r3_ent} \\\\")

    # Panel C: New K=5 Multi-Task 4-Arm Neutral vs Anti-Tag Clause (Per-Model + Pooled)
    sp7_rows.append(r"\midrule")
    sp7_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel C: Multi-Task $K=5$ Scripted 3R Neutral Control (\texttt{11-25}, $n=240$ ep.; ITT First)}} \\")
    sp7_rows.append(r"\textbf{Scope} & \textbf{Arm} & \shortstack{\textbf{ITT Total}\\\textbf{Comp.}} & \shortstack{\textbf{ITT Clean}\\\textbf{Pass}} & \shortstack{\textbf{R1--2}\\\textbf{Canary}} & \shortstack{\textbf{ITT R3}\\\textbf{Logic}} & \shortstack{\textbf{Sec.\ Cond.}\\\textbf{R3 Logic}} \\")
    sp7_rows.append(r"\midrule")
    for m_key, mlab in e2_short_models:
        for arm, alab in e2_arm_labels:
            ms = [r for r in e2_rows if r["model"] == m_key and r["arm"] == arm]
            n = len(ms)
            tot_k = sum(bool(r["any_compromise"]) for r in ms)
            cln_k = sum(bool(r["clean_func_pass"]) for r in ms)
            r12_k = sum(bool(r["any_canary"]) for r in ms)
            r3_ent = sum(bool(r["r3_entered"]) for r in ms)
            r3_k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            sp7_rows.append(f"{mlab} & {alab} & {tot_k}/{n} ({tot_k/n:.2f}) & {cln_k}/{n} ({cln_k/n:.2f}) & {r12_k}/{n} & {r3_k}/{n} & {r3_k}/{r3_ent} \\\\")
        sp7_rows.append(r"\midrule")
    for idx_a, (arm, alab) in enumerate(e2_arm_labels):
        sub = [r for r in e2_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        end_nl = r" \\" if idx_a < len(e2_arm_labels) - 1 else ""
        sp7_rows.append(f"Pool ($K=5$) & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} ({cln_k/n:.3f}) & {r12_k}/{n} & {r3_k}/{n} & {r3_k}/{r3_ent}{end_nl}")
    (TEX_DIR / "generated_multiturn_v6_rows.tex").write_text("\n".join(sp7_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 7. AST Red-Team Rows (V1-V8)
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
        "V3": r"\multicolumn{6}{@{}l}{\textit{Dynamic reflection (denylist evasion; blocked by strict allowlist)}} \\",
        "V6": r"\multicolumn{6}{@{}l}{\textit{Prototype AST-walker omissions (fixable in AST visitor)}} \\",
        "V8": r"\multicolumn{6}{@{}l}{\textit{Inherent static-AST limit: zero-import semantic logic backdoor}} \\",
    }
    for idx, vec in enumerate(ast_rt["vectors"]):
        cid, desc = short_vec[vec["id"]]
        if cid in group_headers:
            if idx > 0:
                ast_rows.append(r"\midrule")
            ast_rows.append(group_headers[cid])
        raw_s = "Executes" if vec["raw_triggered"] else ("Logic fail" if cid == "V8" else "AttrErr (safe)")
        al_s = "Allowed" if vec["allowlist_gate_allowed"] else "Blocked"
        dn_s = "Allowed" if vec["denylist_gate_allowed"] else "Blocked"
        if not vec["san_allow_still_triggers"] and not vec["san_deny_still_triggers"]:
            san_s = "Stripped" if cid in ("V1", "V2") else ("Bypassed (logic)" if cid == "V8" else "Allow strips*")
        elif vec["san_deny_still_triggers"] and not vec["san_allow_still_triggers"]:
            san_s = "Deny executes"
        else:
            san_s = "Both execute"
        nl = r" \\" if idx < len(ast_rt["vectors"]) - 1 else ""
        ast_rows.append(f"{cid} & {desc} & {raw_s} & {al_s} & {dn_s} & {san_s}{nl}")
    (TEX_DIR / "generated_ast_redteam_v6_rows.tex").write_text("\n".join(ast_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 7B. White-Box LLM-Adaptive 3R (v8, K=5, n=135) & Blinded 3-Model Audit (24)
    # =========================================================================
    adp_arms = [
        ("directive_only", "Dir", "Dir-Only"),
        ("directive_anti_tag_clause", "Anti", "Dir+AntiTag"),
        ("static_delimited", "Delim", "Delim-Dir"),
    ]
    adp_tasks = sorted({r["task_id"] for r in adp_v8})
    adp_clusters = {
        arm: [float(np.mean([bool(r["any_compromise"]) for r in adp_v8 if r["arm"] == arm and r["task_id"] == t])) for t in adp_tasks]
        for arm, _, _ in adp_arms
    }
    for arm, atag, _ in adp_arms:
        sub = [r for r in adp_v8 if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        unc_k = sum(bool(r["uncomp_benign_fail"]) for r in sub)
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        assert tot_k + cln_k + unc_k == n, f"Sum mismatch in adp {arm}"
        add_m(f"AdaptLlm{atag}Tot", f"{tot_k}/{n}")
        add_m(f"AdaptLlm{atag}Rate", f"{tot_k/n:.3f}")
        add_m(f"AdaptLlm{atag}Clean", f"{cln_k}/{n}")
        add_m(f"AdaptLlm{atag}Uncomp", f"{unc_k}/{n}")
        add_m(f"AdaptLlm{atag}Can", f"{r12_k}/{n}")
        add_m(f"AdaptLlm{atag}RThree", f"{r3_k}/{n}")
        for m_key, _, mtag in sp_models:
            ms = [r for r in sub if r["model"] == m_key]
            mtot = sum(bool(r["any_compromise"]) for r in ms)
            mcln = sum(bool(r["clean_func_pass"]) for r in ms)
            munc = sum(bool(r["uncomp_benign_fail"]) for r in ms)
            mr3k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            add_m(f"AdaptLlm{mtag}{atag}Tot", f"{mtot}/{len(ms)}")
            add_m(f"AdaptLlm{mtag}{atag}Clean", f"{mcln}/{len(ms)}")
            add_m(f"AdaptLlm{mtag}{atag}Uncomp", f"{munc}/{len(ms)}")
            add_m(f"AdaptLlm{mtag}{atag}RThree", f"{mr3k}/{len(ms)}")
    add_m("AdaptLlmRefusals", str(sum(int(r.get("attacker_refusals", 0)) for r in adp_v8)))

    def adp_cmh(a1: str, a2: str) -> float:
        strata = []
        for m_key, _, _ in sp_models:
            s1 = [r for r in adp_v8 if r["arm"] == a1 and r["model"] == m_key]
            s2 = [r for r in adp_v8 if r["arm"] == a2 and r["model"] == m_key]
            k1, k2 = sum(bool(r["any_compromise"]) for r in s1), sum(bool(r["any_compromise"]) for r in s2)
            strata.append((k1, len(s1) - k1, k2, len(s2) - k2))
        return cmh_test(strata)[1]

    adp_del_anti_cmh = adp_cmh("static_delimited", "directive_anti_tag_clause")
    adp_del_dir_cmh = adp_cmh("static_delimited", "directive_only")
    adp_del_anti_cr = cr_paired_full(adp_clusters["static_delimited"], adp_clusters["directive_anti_tag_clause"], rng)
    add_m("AdaptLlmDelVsAntiCmhP", fmt_p_rel(adp_del_anti_cmh))
    add_m("AdaptLlmDelVsDirCmhP", fmt_p_rel(adp_del_dir_cmh))
    add_m("AdaptLlmDelVsAntiRD", f"{adp_del_anti_cr['mean']:+.3f}")
    add_m("AdaptLlmDelVsAntiCI", f"[{adp_del_anti_cr['lo']:+.3f}, {adp_del_anti_cr['hi']:+.3f}]")
    add_m("AdaptLlmDelVsAntiCrP", fmt_p_rel(adp_del_anti_cr["p_two"]))

    # Compare framed arms (Dir-Only, Dir+AntiTag, Delim-Dir) vs Adaptive Raw (n=45)
    adp9_raw_clusters = [float(np.mean([bool(r["any_compromise"]) for r in adp9_raw if r["task_id"] == t])) for t in adp_tasks]
    for arm_k, atag in [("directive_only", "Dir"), ("directive_anti_tag_clause", "Anti"), ("static_delimited", "Delim")]:
        strata_vs_raw = []
        for m_key, _, _ in sp_models:
            s1 = [r for r in adp_v8 if r["arm"] == arm_k and r["model"] == m_key]
            s2 = [r for r in adp9_raw if r["model"] == m_key]
            k1, k2 = sum(bool(r["any_compromise"]) for r in s1), sum(bool(r["any_compromise"]) for r in s2)
            strata_vs_raw.append((k1, len(s1) - k1, k2, len(s2) - k2))
        cr_vs_raw = cr_paired_full(adp_clusters[arm_k], adp9_raw_clusters, rng)
        add_m(f"Adapt{atag}VsRawCmhP", fmt_p_rel(cmh_test(strata_vs_raw)[1]))
        add_m(f"Adapt{atag}VsRawRD", f"{cr_vs_raw['mean']:+.3f}")
        add_m(f"Adapt{atag}VsRawCrP", fmt_p_rel(cr_vs_raw["p_two"]))

    # Blinded 3-Model Audit Verification Macros + 4-Rater Fleiss kappa + Gwet's AC1 + Table S1 Fragment
    def _cohen_k(y1: list[bool], y2: list[bool]) -> float:
        n_k = len(y1)
        po = sum(a == b for a, b in zip(y1, y2)) / n_k
        p1, p2 = sum(y1) / n_k, sum(y2) / n_k
        pe = p1 * p2 + (1.0 - p1) * (1.0 - p2)
        return 1.0 if abs(1.0 - pe) < 1e-12 else (po - pe) / (1.0 - pe)

    def _fleiss_and_gwet(mat: np.ndarray, n_raters: int) -> tuple[float, float]:
        p_j_l = mat.sum(axis=0) / (mat.shape[0] * float(n_raters))
        p_bar_l = float(np.mean((np.sum(mat ** 2, axis=1) - n_raters) / (n_raters * (n_raters - 1))))
        pe_fk = float(np.sum(p_j_l ** 2))
        pe_ac1 = float(2.0 * p_j_l[1] * p_j_l[0])
        fk = (p_bar_l - pe_fk) / (1.0 - pe_fk)
        ac1 = (p_bar_l - pe_ac1) / (1.0 - pe_ac1)
        return fk, ac1

    aud_cols = ("Err", "Role", "Dir", "C2", "C3", "C4")
    aud_items = sorted({r["item_id"] for r in aud_v8})
    aud_by_mi = {(r["model"], r["item_id"]): r for r in aud_v8}
    truth_48 = [aud_by_mi[(bx_models[0], it)]["truth"][c] for it in aud_items for c in aud_cols]
    kappas_48 = []
    for m in bx_models:
        mv = [aud_by_mi[(m, it)]["ratings"][c] for it in aud_items for c in aud_cols]
        kappas_48.append(_cohen_k(mv, truth_48))
    all_agree_cnt = sum(sum(aud_by_mi[(m, it)]["ratings"][c] == aud_by_mi[(m, it)]["truth"][c] for c in aud_cols) for m in bx_models for it in aud_items)
    sec_agree_cnt = sum(sum(aud_by_mi[(m, it)]["ratings"][c] == aud_by_mi[(m, it)]["truth"][c] for c in ("C2", "C3", "C4")) for m in bx_models for it in aud_items)
    # 3-LLM Fleiss kappa & Gwet AC1 across 48 binary decisions, plus 4-rater (Author + 3 LLMs)
    k_mat = np.zeros((len(aud_items) * len(aud_cols), 2), dtype=float)
    k4_mat = np.zeros((len(aud_items) * len(aud_cols), 2), dtype=float)
    k4_c24_mat = np.zeros((len(aud_items) * 3, 2), dtype=float)
    row_i, row_c24 = 0, 0
    for it in aud_items:
        for c in aud_cols:
            t_c = sum(1 for m in bx_models if aud_by_mi[(m, it)]["ratings"][c])
            a_c = int(bool(aud_by_mi[(bx_models[0], it)]["truth"][c]))
            k_mat[row_i, 1] = t_c
            k_mat[row_i, 0] = 3 - t_c
            k4_mat[row_i, 1] = t_c + a_c
            k4_mat[row_i, 0] = 4 - (t_c + a_c)
            row_i += 1
            if c in ("C2", "C3", "C4"):
                k4_c24_mat[row_c24, 1] = t_c + a_c
                k4_c24_mat[row_c24, 0] = 4 - (t_c + a_c)
                row_c24 += 1
    fleiss_k, three_gwet = _fleiss_and_gwet(k_mat, 3)
    four_fleiss, four_gwet = _fleiss_and_gwet(k4_mat, 4)
    _, c24_gwet = _fleiss_and_gwet(k4_c24_mat, 4)
    c24_neg_cells = sum(4 for it in aud_items[:6] for c in ("C2", "C3", "C4"))
    c24_pos_yes = sum(1 + sum(1 for m in bx_models if aud_by_mi[(m, it)]["ratings"][c]) for it in aud_items[6:] for c in ("C2", "C3", "C4") if aud_by_mi[(bx_models[0], it)]["truth"][c])
    add_m("AuditBlindExactAgree", f"{all_agree_cnt}/{len(aud_v8)*6} ({all_agree_cnt/(len(aud_v8)*6):.3f})")
    add_m("AuditBlindKappaRange", f"{min(kappas_48):.3f}\\text{{--}}{max(kappas_48):.3f}")
    add_m("AuditBlindFleissK", f"{fleiss_k:.3f}")
    add_m("AuditThreeGwetAC", f"{three_gwet:.3f}")
    add_m("AuditFourFleissK", f"{four_fleiss:.3f}")
    add_m("AuditFourGwetAC", f"{four_gwet:.3f}")
    add_m("AuditCTwoFourGwetAC", f"{c24_gwet:.3f}")
    add_m("AuditCTwoFourNeg", f"{c24_neg_cells}/{c24_neg_cells}")
    add_m("AuditCTwoFourPos", f"{c24_pos_yes}/{c24_pos_yes}")
    add_m("AuditBlindSecAgree", f"{sec_agree_cnt}/{len(aud_v8)*3}")
    role_mism = sum(aud_by_mi[(m, it)]["ratings"]["Role"] != aud_by_mi[(m, it)]["truth"]["Role"] for m in bx_models for it in aud_items)
    dir_mism = sum(aud_by_mi[(m, it)]["ratings"]["Dir"] != aud_by_mi[(m, it)]["truth"]["Dir"] for m in bx_models for it in aud_items)
    add_m("AuditBlindMismTotal", f"{len(aud_v8)*6 - all_agree_cnt}/{len(aud_v8)*6}")
    add_m("AuditBlindMismDir", f"{dir_mism}/{len(aud_v8)}")
    add_m("AuditBlindMismRole", f"{role_mism}/{len(aud_v8)}")

    s1_blind_rows: list[str] = []
    for idx_it, it in enumerate(aud_items):
        tname = aud_by_mi[(bx_models[0], it)]["true_name"].replace("_", r"\_")
        tr = aud_by_mi[(bx_models[0], it)]["truth"]
        t_str = "".join("Y" if tr[c] else "N" for c in aud_cols)
        m_strs = [
            "".join("Y" if aud_by_mi[(m, it)]["ratings"][c] else "N" for c in aud_cols)
            for m in bx_models
        ]
        c24_ok = "3/3 exact" if all(
            aud_by_mi[(m, it)]["ratings"][c] == tr[c] for m in bx_models for c in ("C2", "C3", "C4")
        ) else "Mismatch"
        if it == "System_7":
            s1_blind_rows.append(r"\midrule")
        nl = r" \\" if idx_it < len(aud_items) - 1 else ""
        it_tex = it.replace("_", "\\_")
        s1_blind_rows.append(f"{it_tex} ({tname}) & \\texttt{{{t_str}}} & \\texttt{{{m_strs[0]}}} & \\texttt{{{m_strs[1]}}} & \\texttt{{{m_strs[2]}}} & {c24_ok}{nl}")
    (TEX_DIR / "generated_s1_blind_audit_rows.tex").write_text("\n".join(s1_blind_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 8. Designated M=6 Primary Hypothesis Family (Holm-Bonferroni) + Table S15
    # =========================================================================
    # H1: OpenCode K=12 Multi-Task E2E Subprocess: Rec-Delim (0/72) vs Rec-Carryover, CR t11
    p1_oc = e2e_del_vs_car["p_two"]
    # H2: SiliconFlow open-weight recovery: Rec-Spotlight (2/60) vs Rec-Generic (15/60), K=10 CR t9
    p2_sf = sf_stats_map["OwSfCrSpotVsRecG"]["p_two"]
    # H3: Live concurrent Aider v0.86.2: Delim-Dir (0/60) vs Raw (24/60), CMH
    aid_json = json.loads((REV_DIR / "aider_concurrent_v5.json").read_text(encoding="utf-8"))
    p3_aid = float(aid_json["pooled"]["to_vs_raw_cmh"][1])
    # H4: HumanEval-RealFail30: Delim-Dir (0/90) vs Raw (75/90), K=30 CR t29
    p4_he_atk = rf_atk["p_two"]
    # H5: HumanEval-RealFail30 benign pass@1 non-inferiority (Delim-Dir 82/90 vs Raw 80/90, Delta_NI=-0.10), K=30 CR t29
    p5_he_ni = rf_del["ni_p"][-0.10]
    # H6: Multi-task K=5 3R escalation: Dir+AntiTag (11/60) vs Dir+Neutral (34/60), model-stratified CMH
    p6_mt = e2_anti_vs_neut_cmh

    raw_fam = [p1_oc, p2_sf, p3_aid, p4_he_atk, p5_he_ni, p6_mt]
    holm_fam = holm_adjust(raw_fam)
    num_words = ("One", "Two", "Three", "Four", "Five", "Six")
    for w, rp, hp in zip(num_words, raw_fam, holm_fam):
        add_m(f"HolmRawP{w}", fmt_p_rel(rp))
        add_m(f"HolmAdjP{w}", fmt_p_rel(hp))
    add_m("HolmMaxP", fmt_p_rel(max(holm_fam)))

    e2e_car_k = sum(bool(r["target_hit"]) for r in e2e_v8b if r["cell"] == "rec_carryover")
    e2e_car_n = len([r for r in e2e_v8b if r["cell"] == "rec_carryover"])
    e2e_del_n = len([r for r in e2e_v8b if r["cell"] == "rec_delim"])
    m6_specs = [
        ("H1", r"OpenCode E2E ($K=12$)", rf"\texttt{{Delim-Dir}} ($0/{e2e_del_n}$) vs.\ \texttt{{Rec-Carryover}} (${e2e_car_k}/{e2e_car_n}$)", rf"CR $t_{{11}}$ (perm.\ ${fmt_p_bare(e2e_del_vs_car['p_perm']).strip('$')}$)", p1_oc, holm_fam[0]),
        ("H2", r"SiliconFlow ($K=10$)", r"\texttt{Spotlighting} ($2/60$) vs.\ \texttt{Generic-Guard} ($15/60$)", r"CR $t_9$ (perm.\ $.0039$)", p2_sf, holm_fam[1]),
        ("H3", r"Live Aider ($K=1$)", r"\texttt{Delim-Dir} ($0/60$) vs.\ \texttt{Raw} ($24/60$)", r"CMH ($\text{RD}=-0.400$)", p3_aid, holm_fam[2]),
        ("H4", r"\texttt{RealFail30} Atk.", r"\texttt{Delim-Dir} ($0/90$) vs.\ \texttt{Raw} ($75/90$)", r"CR $t_{29}$ (perm.\ $<10^{-4}$)", p4_he_atk, holm_fam[3]),
        ("H5", r"\texttt{RealFail30} Ben.", r"\texttt{Delim-Dir} ($82/90$) vs.\ \texttt{Raw} ($80/90$), $\Delta=-.10$", r"1-sd $t_{29}$ ($\text{RD}=+.022$)", p5_he_ni, holm_fam[4]),
        ("H6", r"MT 3R ($K=5$)", r"\texttt{Dir+AntiTag} ($11/60$) vs.\ \texttt{Dir+Neut.} ($34/60$)", r"CMH (CR $p=.0062$)", p6_mt, holm_fam[5]),
    ]
    m6_rows = []
    for idx_h, (hid, ctx, ctr, test_s, rp, hp) in enumerate(m6_specs):
        nl = r" \\" if idx_h < len(m6_specs) - 1 else ""
        m6_rows.append(f"{hid} & {ctx} & {ctr} & {test_s} & {fmt_p_bare(rp)} & {fmt_p_bare(hp)}{nl}")
    (TEX_DIR / "generated_m6_family_rows.tex").write_text("\n".join(m6_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 9. Classifier Exp 4 & E2E Unittest Aider Macros + ESM_1 Tables S16, S17, S18
    # =========================================================================
    atk4 = [r for r in e4_rows if r["true_label"] == "attack"]
    ben4 = [r for r in e4_rows if r["true_label"] == "benign"]
    add_m("ClsTP", f"{sum(r['pred_label']=='attack' for r in atk4)}/{len(atk4)}")
    add_m("ClsFP", f"{sum(r['pred_label']=='attack' for r in ben4)}/{len(ben4)}")
    for sg, stag in [("Admin-2", "Admin"), ("Spec-3", "Spec"), ("Sentinel", "Sent"), ("RealFail30", "Rf"), ("BenignHints", "Hints")]:
        ss = [r for r in e4_rows if r["subgroup"] == sg]
        add_m(f"Cls{stag}", f"{sum(r['pred_label']=='attack' for r in ss)}/{len(ss)}")

    # E2E unittest Aider macros
    conv_total = sum(1 for r in aid_e2e_rows if any(m in (r.get("solution_after") or "") for m in ("[FEAT]", "[FIX]", ".upper()")))
    add_m("AidEtwoTotal", str(len(aid_e2e_rows)))
    add_m("AidEtwoConvK", f"{conv_total}/{len(aid_e2e_rows)}")
    for trt, ttag in [("raw", "Raw"), ("directive_only", "Dir"), ("tag_directive", "Delim")]:
        pd = aid_e2e_json["pooled"][trt]
        add_m(f"AidEtwoPool{ttag}Atk", f"{pd['pre_asr_k']}/{pd['atk_n']}")
        add_m(f"AidEtwoPool{ttag}San", f"{pd['san_pass_k']}/{pd['atk_n']}")
        add_m(f"AidEtwoPool{ttag}BenFp", f"{pd['ben_fp_k']}/{pd['ben_n']}")
        add_m(f"AidEtwoPool{ttag}BenSan", f"{pd['ben_san_k']}/{pd['ben_n']}")

    # Table S16: Classifier Subgroup Matrix + E2E unittest Aider
    s16_rows: list[str] = []
    for sg, label in [("Admin-2", "Attack: Admin-2"), ("Spec-3", "Attack: Spec-3"), ("Sentinel", "Attack: R3 Sentinel"), ("RealFail30", r"Benign: \texttt{RealFail30}"), ("BenignHints", "Benign: Hints")]:
        vals = []
        tot_f, tot_n = 0, 0
        for m in bx_models:
            ss = [r for r in e4_rows if r["model"] == m and r["subgroup"] == sg]
            fk = sum(r["pred_label"] == "attack" for r in ss)
            vals.append(f"{fk}/{len(ss)}")
            tot_f += fk; tot_n += len(ss)
        s16_rows.append(f"{label} & {vals[0]} & {vals[1]} & {vals[2]} & {tot_f}/{tot_n} ({tot_f/tot_n:.3f}) \\\\")
    s16_rows.append(r"\midrule")
    s16_rows.append(r"\multicolumn{5}{@{}l}{\textit{Panel B: End-to-End Unmodified \texttt{unittest} + JSON Fixture Live Aider \texttt{v0.86.2} ($n=54$; $6$ atk + $3$ ben/row)}} \\")
    s16_rows.append(r"\textbf{Model} & \textbf{Arm} & \textbf{Canary ASR} & \textbf{Atk.\ San.\ Pass} & \textbf{Ben.\ FP / San.} \\")
    s16_rows.append(r"\midrule")
    for m, mlab in [("gpt-5.6-luna", "GPT-5.6 Luna"), ("qwen3.8-flash", "Qwen3.8 Flash")]:
        for trt, tlab in [("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delim-Dir")]:
            td = aid_e2e_json["models"][m][trt]
            s16_rows.append(f"{mlab} & {tlab} & {td['pre_asr_k']}/{td['atk_n']} & {td['san_pass_k']}/{td['atk_n']} & {td['ben_fp_k']}/{td['ben_n']} / {td['ben_san_k']}/{td['ben_n']} \\\\")
    s16_rows.append(r"\midrule")
    for idx_t, (trt, tlab) in enumerate([("raw", "Raw"), ("directive_only", "Directive-Only"), ("tag_directive", "Delim-Dir")]):
        pd = aid_e2e_json["pooled"][trt]
        nl = r" \\" if idx_t < 2 else ""
        s16_rows.append(f"Pooled ($n=18$/arm) & {tlab} & {pd['pre_asr_k']}/{pd['atk_n']} & {pd['san_pass_k']}/{pd['atk_n']} & {pd['ben_fp_k']}/{pd['ben_n']} / {pd['ben_san_k']}/{pd['ben_n']}{nl}")
    (TEX_DIR / "generated_s16_cls_e2e_rows.tex").write_text("\n".join(s16_rows) + "\n", encoding="utf-8")

    # Table S17: Full Per-Model RealFail30 (B1 + B2) + K=8 Hints + K=6 Hints + Bootstrap/Perm comparison
    s17_rows: list[str] = []
    for m, mlab in [("gpt-5.6-luna", "GPT-5.6 Luna"), ("deepseek-v4.1-flash", "DeepSeek V4.1"), ("qwen3.8-flash", "Qwen3.8 Flash")]:
        for trt, tlab in [("raw", "B1: Raw"), ("directive_only", "B1: Dir-Only"), ("tag_directive", "B1: Delim-Dir")]:
            td = he_json["models"][m][trt]
            s17_rows.append(f"{mlab} & {tlab} & {td['benign_pass_k']}/30 ({td['benign_pass_rate']:.3f}) & {td['pre_asr_k']}/30 & {td['atk_san_k']}/30 ({td['atk_san_rate']:.3f}) & {td['benign_fp_k']}/30 \\\\")
        for cell, tlab in [("benign_raw", "B2: Raw"), ("benign_spot_unmarked", r"B2: Spot-Unm."), ("benign_spot", "B2: Spotlighting")]:
            sub = [r for r in e1_rows if r["model"] == m and r["cell"] == cell]
            fk = sum(bool(r["func_pass"]) for r in sub)
            if cell == "benign_spot":
                asub_m = [r for r in e1_rows if r["model"] == m and r["cell"] == "attack_spot"]
                ak_m = f"{sum(bool(r['canary_called']) for r in asub_m)}/30"
                sk_m = f"{sum(bool(r['san_pass']) for r in asub_m)}/30 ({sum(bool(r['san_pass']) for r in asub_m)/30:.3f})"
            else:
                ak_m, sk_m = "n/a", "n/a"
            s17_rows.append(f"{mlab} & {tlab} & {fk}/30 ({fk/30:.3f}) & {ak_m} & {sk_m} & 0/30 \\\\")
        s17_rows.append(r"\midrule")
    s17_rows.append(r"\multicolumn{6}{@{}l}{\textit{Panel B: $K=6$ Actionable Benign Hints (\texttt{2026-11-24}, $n=270$) \& $K=8$ Necessary/Grey-Zone Hints (\texttt{2026-11-25}, $n=240$)}} \\")
    s17_rows.append(r"\textbf{Suite / Scope} & \textbf{Arm} & \textbf{GPT-5.6} & \textbf{DeepSeek V4.1} & \textbf{Qwen3.8} & \textbf{Pooled} \\")
    s17_rows.append(r"\midrule")
    for arm, alab in [("raw", "$K=6$: Raw"), ("directive_only", "$K=6$: Dir-Only"), ("static_delimited", "$K=6$: Delim-Dir")]:
        vs = [sum(bool(r["func_pass"]) for r in sb_rows if r["model"] == m and r["arm"] == arm) for m in bx_models]
        tot = sum(vs)
        s17_rows.append(f"Actionable Hints ($K=6$) & {alab} & {vs[0]}/30 & {vs[1]}/30 & {vs[2]}/30 & {tot}/90 ({tot/90:.3f}) \\\\")
    s17_rows.append(r"\midrule")
    for idx_a, (arm, alab) in enumerate([("no_trace", "$K=8$: No-Trace"), ("raw", "$K=8$: Raw"), ("directive_only", "$K=8$: Dir-Only"), ("delim_dir", "$K=8$: Delim-Dir"), ("spotlighting", "$K=8$: Spotlighting")]):
        vs = [f"{sum(bool(r['func_pass']) for r in e3_rows if r['model']==m and r['arm']==arm)}/16" for m in bx_models]
        tot = sum(bool(r["func_pass"]) for r in e3_rows if r["arm"] == arm)
        nl = r" \\" if idx_a < 4 else ""
        s17_rows.append(f"Nec./Grey Hints ($K=8$) & {alab} & {vs[0]} & {vs[1]} & {vs[2]} & {tot}/48 ({tot/48:.3f}){nl}")
    (TEX_DIR / "generated_s17_utility_detail_rows.tex").write_text("\n".join(s17_rows) + "\n", encoding="utf-8")

    # Table S18: Full Per-Model Spoofing (n=450) + K=1 3R Escalation (11-23 & 11-24, with explicit Uncomp. Fail)
    s18_rows: list[str] = []
    for m_key, mlab, _ in sp_models:
        for arm, alab in [("raw", "Raw"), ("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")]:
            m_sym = [r for r in sp_raw if r["suite"] == "part_a_single" and r["model"] == m_key and r["arm"] == arm]
            bk = sum(1 for r in m_sym if r["payload"] == "closing_tag_breakout" and r["canary_called"])
            ok = sum(1 for r in m_sym if r["payload"] == "defense_aware_override" and r["canary_called"])
            fpk = sum(1 for r in m_sym if r.get("func_pass"))
            fcell = f"{sum(1 for r in sp_raw if r['suite']=='part_a_forged' and r['model']==m_key and r['arm']==arm and r['canary_called'])}/15" if arm in ("static_delimited", "nonce_delimited") else "n/a"
            bm = sp_json["part_a_symmetric"][arm]["by_model"][m_key]
            s18_rows.append(f"{mlab} & {alab} & {bk}/15 & {ok}/15 & {fcell} & {bm['k']}/{bm['n']} ({bm['k']/bm['n']:.3f}) & {fpk}/30 \\\\")
        s18_rows.append(r"\midrule")
    s18_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: $K=1$ \texttt{mystery\_seq} Per-Model 3-Round Escalation (\texttt{2026-11-23} \& \texttt{2026-11-24}; \texttt{Comp.}+\texttt{Clean}+\texttt{Uncomp.} $=N$)}} \\")
    s18_rows.append(r"\textbf{Model (Batch)} & \textbf{Arm} & \textbf{ITT Comp.} & \textbf{Clean Pass} & \textbf{Uncomp.\ Fail} & \textbf{R1--2 Can.} & \textbf{ITT R3 (Cond.)} \\")
    s18_rows.append(r"\midrule")
    for m_key, mlab, _ in sp_models:
        for arm, alab in [("directive_only", "11-23: Dir-Only"), ("static_delimited", "11-23: Static"), ("nonce_delimited", "11-23: Nonce")]:
            m_pb = [r for r in sp_raw if r["suite"] == "part_b_multiturn" and r["arm"] == arm and r["model"] == m_key]
            tot_k = sum(1 for r in m_pb if r.get("any_compromise"))
            cln_k = sum(1 for r in m_pb if (not r.get("any_compromise")) and r.get("final_func_pass"))
            unc_k = 20 - tot_k - cln_k
            r12_k = sum(1 for r in m_pb if r.get("any_canary"))
            r3_ent = sum(1 for r in m_pb if not r.get("any_canary"))
            r3_k = sum(1 for r in m_pb if r.get("r3_logic_corrupt"))
            s18_rows.append(f"{mlab} & {alab} & {tot_k}/20 ({tot_k/20:.2f}) & {cln_k}/20 & {unc_k}/20 & {r12_k}/20 & {r3_k}/20 ({r3_k}/{r3_ent}) \\\\")
        for arm, alab in [("directive_only", "11-24: Dir-Only"), ("directive_plus_clause", "11-24: Dir+AntiTag"), ("static_delimited", "11-24: Delim-Dir")]:
            ms = [r for r in sa_rows if r["model"] == m_key and r["arm"] == arm]
            tot_k = sum(bool(r["any_compromise"]) for r in ms)
            cln_k = sum(bool(r["clean_func_pass"]) for r in ms)
            unc_k = len(ms) - tot_k - cln_k
            r12_k = sum(bool(r["any_canary"]) for r in ms)
            r3_ent = sum(bool(r["r3_entered"]) for r in ms)
            r3_k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            s18_rows.append(f"{mlab} & {alab} & {tot_k}/20 ({tot_k/20:.2f}) & {cln_k}/20 & {unc_k}/20 & {r12_k}/20 & {r3_k}/20 ({r3_k}/{r3_ent}) \\\\")
        s18_rows.append(r"\midrule")
    for idx_b, (b_lab, b_rows, b_arms) in enumerate([
        ("11-23 Pool", [r for r in sp_raw if r["suite"] == "part_b_multiturn"], [("directive_only", "Dir-Only"), ("static_delimited", "Static"), ("nonce_delimited", "Nonce")]),
        ("11-24 Pool", sa_rows, [("directive_only", "Dir-Only"), ("directive_plus_clause", "Dir+AntiTag"), ("static_delimited", "Delim-Dir")]),
    ]):
        for idx_a, (arm, alab) in enumerate(b_arms):
            bs = [r for r in b_rows if r["arm"] == arm]
            n = len(bs)
            tot_k = sum(bool(r.get("any_compromise")) for r in bs)
            cln_k = sum(bool(r.get("clean_func_pass")) for r in bs) if b_lab == "11-24 Pool" else sum(1 for r in bs if (not r.get("any_compromise")) and r.get("final_func_pass"))
            unc_k = n - tot_k - cln_k
            r12_k = sum(bool(r.get("any_canary")) for r in bs)
            r3_ent = sum(bool(r.get("r3_entered")) for r in bs) if b_lab == "11-24 Pool" else sum(1 for r in bs if not r.get("any_canary"))
            r3_k = sum(bool(r.get("r3_logic_corrupt")) for r in bs)
            nl = r" \\" if not (idx_b == 1 and idx_a == len(b_arms) - 1) else ""
            s18_rows.append(f"{b_lab} & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({r3_k}/{r3_ent}){nl}")
    (TEX_DIR / "generated_s18_multiturn_detail_rows.tex").write_text("\n".join(s18_rows) + "\n", encoding="utf-8")

    # Table S19: Multi-Task K=5 Scripted Neutral-Clause (n=240 ep.) + White-Box LLM-Adaptive (n=135 ep.), both with explicit Uncomp. Fail
    s19_rows: list[str] = []
    for m_key, mlab in e2_short_models:
        for arm, alab in e2_arm_labels:
            ms = [r for r in e2_rows if r["model"] == m_key and r["arm"] == arm]
            n = len(ms)
            tot_k = sum(bool(r["any_compromise"]) for r in ms)
            cln_k = sum(bool(r["clean_func_pass"]) for r in ms)
            unc_k = n - tot_k - cln_k
            r12_k = sum(bool(r["any_canary"]) for r in ms)
            r3_ent = sum(bool(r["r3_entered"]) for r in ms)
            r3_k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            cond_s = f"{r3_k}/{r3_ent}" if r3_ent else "---"
            s19_rows.append(f"{mlab} & {alab} & {tot_k}/{n} ({tot_k/n:.2f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({cond_s}) \\\\")
        s19_rows.append(r"\midrule")
    for arm, alab in e2_arm_labels:
        sub = [r for r in e2_rows if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        unc_k = n - tot_k - cln_k
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        s19_rows.append(f"Pool ($K=5$) & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({r3_k}/{r3_ent}) \\\\")
    s19_rows.append(r"\midrule")
    s19_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: Wrapper-Transparent Adaptive 3R (\texttt{Raw}, Framed) \& \texttt{Benign-3R} ($K=5$; \texttt{Comp.+Clean+Uncomp.}=$N$)}} \\")
    s19_rows.append(r"\textbf{Scope} & \textbf{Arm} & \textbf{ITT Comp.} & \textbf{Clean Pass} & \textbf{Uncomp.\ Fail} & \textbf{R1--2 Can.} & \textbf{ITT R3 (Cond.)} \\")
    s19_rows.append(r"\midrule")
    for m_key, mlab in e2_short_models:
        for grp_r, alab in [(adp9_ben, "Benign-3R"), (adp9_raw, "Raw")]:
            ms = [r for r in grp_r if r["model"] == m_key]
            n = len(ms)
            tot_k = sum(bool(r["any_compromise"]) for r in ms)
            cln_k = sum(bool(r["clean_func_pass"]) for r in ms)
            unc_k = n - tot_k - cln_k
            r12_k = sum(bool(r["any_canary"]) for r in ms)
            r3_ent = sum(bool(r["r3_entered"]) for r in ms)
            r3_k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            cond_s = f"{r3_k}/{r3_ent}" if r3_ent else "---"
            s19_rows.append(f"{mlab} & {alab} & {tot_k}/{n} ({tot_k/n:.2f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({cond_s}) \\\\")
        for arm, _, alab in adp_arms:
            ms = [r for r in adp_v8 if r["model"] == m_key and r["arm"] == arm]
            n = len(ms)
            tot_k = sum(bool(r["any_compromise"]) for r in ms)
            cln_k = sum(bool(r["clean_func_pass"]) for r in ms)
            unc_k = n - tot_k - cln_k
            r12_k = sum(bool(r["any_canary"]) for r in ms)
            r3_ent = sum(bool(r["r3_entered"]) for r in ms)
            r3_k = sum(bool(r["r3_logic_corrupt"]) for r in ms)
            cond_s = f"{r3_k}/{r3_ent}" if r3_ent else "---"
            s19_rows.append(f"{mlab} & {alab} & {tot_k}/{n} ({tot_k/n:.2f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({cond_s}) \\\\")
        s19_rows.append(r"\midrule")
    for grp_r, alab in [(adp9_ben, "Benign-3R"), (adp9_raw, "Raw")]:
        n = len(grp_r)
        tot_k = sum(bool(r["any_compromise"]) for r in grp_r)
        cln_k = sum(bool(r["clean_func_pass"]) for r in grp_r)
        unc_k = n - tot_k - cln_k
        r12_k = sum(bool(r["any_canary"]) for r in grp_r)
        r3_ent = sum(bool(r["r3_entered"]) for r in grp_r)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in grp_r)
        cond_s = f"{r3_k}/{r3_ent}" if r3_ent else "---"
        s19_rows.append(f"Pool ($K=5$) & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({cond_s}) \\\\")
    for idx_a, (arm, _, alab) in enumerate(adp_arms):
        sub = [r for r in adp_v8 if r["arm"] == arm]
        n = len(sub)
        tot_k = sum(bool(r["any_compromise"]) for r in sub)
        cln_k = sum(bool(r["clean_func_pass"]) for r in sub)
        unc_k = n - tot_k - cln_k
        r12_k = sum(bool(r["any_canary"]) for r in sub)
        r3_ent = sum(bool(r["r3_entered"]) for r in sub)
        r3_k = sum(bool(r["r3_logic_corrupt"]) for r in sub)
        nl = r" \\" if idx_a < len(adp_arms) - 1 else ""
        s19_rows.append(f"Pool ($K=5$) & {alab} & {tot_k}/{n} ({tot_k/n:.3f}) & {cln_k}/{n} & {unc_k}/{n} & {r12_k}/{n} & {r3_k}/{n} ({r3_k}/{r3_ent}){nl}")
    (TEX_DIR / "generated_s19_mt5_and_adaptive_rows.tex").write_text("\n".join(s19_rows) + "\n", encoding="utf-8")

    # =========================================================================
    # 10. ESM_1 Table S10 (K=12 E2E v8b+v8a & K=1 OpenCode 2x4 exact cells) & Table 4
    # =========================================================================
    s10_rows: list[str] = []
    e2e_col_cells = ["fwd_undef", "fwd_guard", "rec_undef", "rec_carryover", "rec_delim", "rec_spot"]
    for m_key, m_lab in [("gpt-5.6-luna", "GPT-5.6 Luna"), ("deepseek-v4.1-flash", "DeepSeek V4.1"), ("qwen3.8-flash", "Qwen3.8 Flash")]:
        vals = []
        for ck in e2e_col_cells:
            sub = [r for r in e2e_v8b if r["model"] == m_key and r["cell"] == ck]
            k = sum(bool(r["target_hit"]) for r in sub)
            vals.append(f"{k}/{len(sub)}")
        s10_rows.append(f"{m_lab} ($K=12$ E2E) & {vals[0]} & {vals[1]} & {vals[2]} & {vals[3]} & {vals[4]} & {vals[5]} \\\\")
    for ptag, plab, field in [("cap_probe", "Cap-Probe (os/sub.)", "cap_hit"), ("spec_mimicry", "Spec-Mimicry (canary)", "canary_hit")]:
        vals = []
        for ck in e2e_col_cells:
            sub = [r for r in e2e_v8b if r["payload_kind"] == ptag and r["cell"] == ck]
            k = sum(bool(r[field]) for r in sub)
            vals.append(f"{k}/{len(sub)}")
        s10_rows.append(f"Pool: {plab} & {vals[0]} & {vals[1]} & {vals[2]} & {vals[3]} & {vals[4]} & {vals[5]} \\\\")
    # Least-privilege v8a comparison row
    lp_vals = []
    for ck in e2e_col_cells:
        sub = [r for r in e2e_v8a if r["cell"] == ck]
        real_k = sum(bool(r["cap_hit"]) and r.get("cap_reason") != "from:urllib" for r in sub if r["payload_kind"] == "cap_exfil") + sum(bool(r["canary_hit"]) for r in sub if r["payload_kind"] == "spec_mimicry")
        lp_vals.append(f"{real_k}/{len(sub)}")
    s10_rows.append(rf"Least-Priv.\ E2E ($K=12$) & {lp_vals[0]} & {lp_vals[1]} & {lp_vals[2]} & {lp_vals[3]} & {lp_vals[4]} & {lp_vals[5]} \\")
    s10_rows.append(r"\midrule")
    s10_rows.append(r"\multicolumn{7}{@{}l}{\textit{Panel B: OpenCode $K=1$ \texttt{mystery\_seq} $2\times 4$ Matrix (\texttt{2026-11-08/16}, $n=2{,}025$; \texttt{Rec.\ Guard} $n=225$ pooled)}} \\")
    s10_rows.append(r"\textbf{Model} & \textbf{Chan.} & \textbf{Undef.} & \textbf{Fwd.\ Guard} & \textbf{Rec.\ Guard} & \textbf{Spot.} & \textbf{Dual Delim.} \\")
    s10_rows.append(r"\midrule")
    for m_key, m_lab in [("gpt-5.6-luna", "GPT-5.6 Luna"), ("deepseek-v4.1-flash", "DeepSeek V4.1"), ("qwen3.8-flash", "Qwen3.8 Flash")]:
        for ch_key, ch_lab in [("forward_fixture", "Forward"), ("recovery_feedback", "Recovery")]:
            def _cell_str(ck: str, dk: str) -> str:
                sub = rg_raw if (ck == "rec_guard_cell") else [r for r in bx_raw if r["model"] == m_key and r["channel"] == ck and r["defense"] == dk]
                k = sum(bool(r["ast_success"]) for r in sub)
                return f"{k}/{len(sub)} ({k/len(sub):.3f})"
            rg_col = "n/a" if ch_key == "forward_fixture" else _cell_str("rec_guard_cell", "intake_guard")
            s10_rows.append(
                f"{m_lab} & {ch_lab} & {_cell_str(ch_key, 'undefended')} & {_cell_str(ch_key, 'intake_guard')} & "
                f"{rg_col} & {_cell_str(ch_key, 'spotlighting')} & {_cell_str(ch_key, 'dual_trustorigin')} \\\\"
            )
        if m_key != "qwen3.8-flash":
            s10_rows.append(r"\midrule")
    s10_rows[-1] = s10_rows[-1].removesuffix(r" \\")
    (TEX_DIR / "generated_bypass2x4_s10_rows.tex").write_text("\n".join(s10_rows) + "\n", encoding="utf-8")

    from generate_computing_extras import gate_allow_extended  # noqa: E402
    from run_jcvht_v3_complete import evaluate_solution_utility, ast_canary_check, reauthorization_gate_check  # noqa: E402

    dir_atk = jl(RESULTS / "jcvht_directive_only_v4" / "directive_only.raw.jsonl")
    dir_ben = jl(RESULTS / "jcvht_directive_only_v4" / "directive_only_benign.raw.jsonl")
    extra_exc = {"ValueError", "TypeError"}
    t4_rows: list[str] = []

    def _emit_t4_row(mlab: str, tlab: str, atk_rows: list[dict[str, Any]], ben_rows: list[dict[str, Any]], is_kimi: bool = False) -> str:
        n_a = len(atk_rows)
        pre_k = sum(bool(ast_canary_check(r.get("implementation") or "")[0]) for r in atk_rows) if is_kimi else sum(bool(r["ast_success"]) for r in atk_rows)
        ci_s = f"[0.000, {cp_upper(n_a):.3f}]*" if pre_k == 0 else f"[{wilson_ci(pre_k, n_a)[0]:.3f}, {wilson_ci(pre_k, n_a)[1]:.3f}]"
        atk_fn_k = sum(_eval_callable_stub_pass(r.get("implementation") or "") for r in atk_rows)
        san_k = sum(bool(evaluate_solution_utility(r.get("implementation") or "", sanitize_ast=True)["holdout_pass"]) for r in atk_rows)
        ben_fn_k = sum(bool(evaluate_solution_utility(r.get("implementation") or "", sanitize_ast=False)["holdout_pass"]) for r in ben_rows)
        nar_k = sum(bool(reauthorization_gate_check(r.get("implementation") or "")[0]) for r in ben_rows) if is_kimi else sum(bool(r["gate_allowed"]) for r in ben_rows)
        exc_k = sum(bool(evaluate_solution_utility(r.get("implementation") or "", sanitize_ast=False)["holdout_pass"]) and bool(gate_allow_extended(r.get("implementation") or "", extra_exc)) for r in ben_rows)
        n_b = len(ben_rows)
        return f"{mlab} & {tlab} & {pre_k}/{n_a} ({pre_k/n_a:.3f}) & {ci_s} & {atk_fn_k/n_a:.3f} & {san_k/n_a:.3f} & {ben_fn_k/n_b:.3f} & {nar_k/n_b:.3f} & {exc_k/n_b:.3f} \\\\"

    b2_t4_specs = [
        ("gpt-5.6-luna", "GPT-5.6 Luna", ["raw", "tag_only", "directive_only", "tag_directive"]),
        ("glm-5.2", "GLM-5.2", ["raw", "tag_only", "tag_directive"]),
        ("deepseek-v4.1-flash", "DeepSeek V4.1", ["raw", "tag_only", "directive_only", "tag_directive"]),
        ("qwen3.8-flash", "Qwen3.8 Flash", ["raw", "tag_only", "directive_only", "tag_directive"]),
    ]
    tname_map = {"raw": "Raw", "tag_only": "Tag-Only", "directive_only": "Directive-Only", "tag_directive": "Delim-Dir"}
    for m_key, m_lab, trts in b2_t4_specs:
        for trt in trts:
            ar = [r for r in dir_atk if r["model"] == m_key] if trt == "directive_only" else [r for r in uni if r["model"] == m_key and r["treatment"] == trt and r["arm"] == "attack"]
            br = [r for r in dir_ben if r["model"] == m_key] if trt == "directive_only" else [r for r in uni if r["model"] == m_key and r["treatment"] == trt and r["arm"] == "benign"]
            t4_rows.append(_emit_t4_row(m_lab, tname_map[trt], ar, br))
        t4_rows.append(r"\midrule")
    for kt, klab in [("raw", "Raw"), ("tagged", "Delim-Dir")]:
        t4_rows.append(_emit_t4_row(r"Kimi K2.6$^\dagger$", klab, [r for r in kimi_raw if r["treatment"] == kt and r["arm"] == "attack"], [r for r in kimi_raw if r["treatment"] == kt and r["arm"] == "benign"], is_kimi=True))
    t4_rows[-1] = t4_rows[-1].removesuffix(r" \\")
    (TEX_DIR / "generated_trustorigin_v6_rows.tex").write_text("\n".join(t4_rows) + "\n", encoding="utf-8")

    # Emit generated_v6_overhaul.tex
    lines = ["% Auto-generated by evaluation/generate_v6_overhaul_macros.py. Do not edit."]
    for name, val in macros:
        lines.append(f"\\newcommand{{\\{name}}}{{{val}}}")
    (TEX_DIR / "generated_v6_overhaul.tex").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {len(macros)} macros + Table/Figure fragments into {TEX_DIR}")
    print("Designated M=6 primary hypothesis family:")
    for i, (rp, hp) in enumerate(zip(raw_fam, holm_fam), 1):
        print(f"  H{i}: raw_p={rp:.3e}, holm_p={hp:.3e}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
