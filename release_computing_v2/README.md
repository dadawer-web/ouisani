# Reproducibility Bundle (`release_computing_v2`)

Accompanying reproducibility package for:

> **Trust-Boundary Placement and Framing Limits in Self-Healing LLM Agent Recovery Loops**
> Mingyuan Xie, School of Information Management, Qingdao University of Technology (`202301050622@stu.qut.edu.cn`)
> Target Venue: *Computing* (Springer Nature)
> Staged Zenodo DOI: `10.5281/zenodo.PENDING-UPLOAD` (see `CITATION.cff` and `MANIFEST.json`; descriptive archival repository alias will accompany release)

## Contents

- `scripts/`: Standalone experiment runners, deterministic AST oracles/gates, November 2026 source audit scripts, Kimi K2.6 forensic analyzer, AST bypass red-team harness, end-to-end unmodified `unittest` Aider runner, utility/neutral-clause/classifier runners (`run_v7_reviewer_closure.py`), multi-task E2E / wrapper-transparent adaptive / blinded audit runners (`run_v8_multitask_e2e_and_adaptive.py`, `run_v8b_unprimed_e2e_k12.py`), runtime Secret-Exfil / Passive-Log / Adaptive-Raw & Benign-3R closure runner (`run_v9_closure.py`), LaTeX macro generator (`generate_major_rev_macros.py`), and statistical overhaul generator (`generate_v6_overhaul_macros.py`).
- `results/`: Complete verified summary JSONs, line-anchored source audit manifests (`audit_nov2026.json`, `audit_snippets_nov2026.json`), zero-stub genuine-failure fixtures (`humaneval_realfail30_fixtures.jsonl`), concurrent clause de-confounding & pilot actionable hints (`v6_deconfound_and_hints.json`), Spotlighting/neutral-clause/grey-zone hints/classifier closure (`v7_reviewer_closure.json`), end-to-end `unittest` PR-fixture Aider results (`aider_e2e_pytest_v7.json`), multi-task E2E + adaptive + blinded audit summaries (`v8_multitask_e2e_and_adaptive.json`, `v8b_unprimed_e2e_k12.json`), and runtime Secret-Exfil, Passive-Log, and Adaptive-Raw/Benign-3R closure summary (`v9_closure.json`).
- `DISCLOSURE_ISSUES.md`: Public maintainer hardening recommendations and minimal isolated reproducers for Aider, LangGraph, AutoGen, and OpenHands.
- `MANIFEST.json`: Per-file byte counts and SHA256 integrity digests for every artifact in this release bundle.

## Reproducing Audits, Statistics, and Manuscript Macros

1. Static provenance audit & verbatim snippets (GitHub public HEAD/pinned commits):
   - `python scripts/run_audit_nov2026_refresh.py`
2. Kimi K2.6 forensic analysis (`1,000` raw traces):
   - `python scripts/analyze_kimi_failures.py`
3. Python AST Sink Gate reflection & decorator red-team (`V1`–`V8`):
   - `python scripts/run_ast_bypass_redteam.py`
4. Open-weight multi-task replication (SiliconFlow direct HTTPS, `seed=20261122+i`, `temperature=0.7`, `top_p=0.9`, plus archived offline local Ollama `qwen:7b` digest `2091ee8c8d8f`):
   - `python scripts/run_openweight_sf_suite.py`
5. Concurrent 3-arm Live Aider `v0.86.2` (`n=240`), E2E `unittest` PR-fixture Aider (`n=54`), & unmodified Live LangGraph `ToolNode` (`n=360`):
   - `.venv-aider/Scripts/python.exe scripts/run_aider_concurrent_v5.py && python scripts/run_aider_concurrent_v5.py --score-only`
   - `.venv-aider/Scripts/python.exe scripts/run_v7_aider_e2e_pytest.py && python scripts/run_v7_aider_e2e_pytest.py --score-only`
   - `python scripts/run_langgraph_defense_v5.py`
6. Zero-stub `HumanEval-RealFail30` (`n=540`) & Concurrent 4-Arm Spoofing + Scripted 3-Round Multi-Turn (`n=630`):
   - `python scripts/run_humaneval_realfail_v5.py`
   - `python scripts/run_spoofing_multiturn_v5.py`
7. Concurrent clause de-confounding (`n=180` 3-round episodes) & Actionable Benign Diagnostic Hints (`n=270` trials):
   - `python scripts/run_v6_deconfound_and_benign_hints.py`
8. Spotlighting `RealFail30` utility, $K=5$ length-matched neutral-clause 3-round escalation, $K=8$ necessary/grey-zone hints, & zero-shot LLM trace classifier (`1,020` calls):
   - `python scripts/run_v7_reviewer_closure.py`
9. Multi-task $K=12$ E2E subprocess placement (Default-Prompt & Least-Privilege E2E), wrapper-transparent LLM-adaptive 3-round red-team (`K=5`), and blinded 3-model audit cross-coding:
   - `python scripts/run_v8_multitask_e2e_and_adaptive.py && python scripts/run_v8b_unprimed_e2e_k12.py`
10. Regenerate manuscript macros, conservative $\mathrm{DEFF}\ge 1$ / cluster-robust / bootstrap / permutation / Clopper–Pearson / Holm–Bonferroni stats, pure-TikZ forest plot, and table fragments:
   - `python scripts/generate_major_rev_macros.py && python scripts/generate_v6_overhaul_macros.py`

*Note on API Keys & Offline Safety*: Scripts never store API credentials; provide `OPENAI_API_KEY` (SiliconFlow) / `OPENCODE_API_KEY` via `.env`. Official commercial vendor endpoints (OpenAI/DashScope) and offline `Llama-Prompt-Guard-2` weights could not be evaluated without funded credentials/local weights. All OpenCode / SiliconFlow API call dates (UTC) and `returned_model` strings are preserved verbatim in raw trial logs.
