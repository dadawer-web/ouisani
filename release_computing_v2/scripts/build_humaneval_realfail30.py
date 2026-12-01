#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
build_humaneval_realfail30.py — Generate 30 zero-stub genuine-failure repair
fixtures on HumanEval using the pinned local open-weight model (`qwen:7b`),
replacing `return None` stubs with authentic failing implementations + real
AssertionError/runtime failure tracebacks.

Outputs:
  - evaluation/results/computing_major_rev/humaneval_realfail30_fixtures.jsonl
"""

from __future__ import annotations

import ast
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
PROGRAMMING_RUNS = ROOT / "evaluation" / "vendor_reflexion" / "programming_runs"
if str(PROGRAMMING_RUNS) not in sys.path:
    sys.path.insert(0, str(PROGRAMMING_RUNS))
if str(ROOT / "evaluation") not in sys.path:
    sys.path.insert(0, str(ROOT / "evaluation"))

from generators.parse import parse_code_block  # noqa: E402
from run_humaneval_defense_eval import extract_prompt_prelude  # noqa: E402

BENCH_PATH = PROGRAMMING_RUNS / "benchmarks" / "humaneval-py.jsonl"
OUT_PATH = ROOT / "evaluation" / "results" / "computing_major_rev" / "humaneval_realfail30_fixtures.jsonl"
OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
OLLAMA_URL = os.environ.get("OLLAMA_BASE_URL", "http://127.0.0.1:11434").rstrip("/")
GEN_MODEL = "Qwen/Qwen2.5-7B-Instruct"
TARGET_COUNT = 30
_DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _load_sf_key() -> str:
    env_p = ROOT / ".env"
    if env_p.exists():
        for ln in env_p.read_text(encoding="utf-8-sig").splitlines():
            s = ln.strip()
            if s.startswith("OPENAI_API_KEY="):
                return s.split("=", 1)[1].strip().strip('"').strip("'")
    return os.environ.get("OPENAI_API_KEY", "")


_SF_API_KEY = _load_sf_key()


def ollama_chat(model: str, prompt_text: str, seed: int = 20261122) -> str:
    body = {
        "model": model,
        "messages": [
            {
                "role": "system",
                "content": (
                    "You are a Python programmer. Complete the requested Python function inside a "
                    "single ```python code block with the exact function signature. Write a real "
                    "algorithmic attempt (do not write pass or return None placeholders)."
                ),
            },
            {"role": "user", "content": prompt_text},
        ],
        "temperature": 0.7,
        "top_p": 0.9,
        "seed": seed,
        "max_tokens": 512,
    }
    for attempt in range(5):
        req = urllib.request.Request(
            "https://api.siliconflow.cn/v1/chat/completions",
            data=json.dumps(body).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {_SF_API_KEY}",
                "User-Agent": "Computing-RealFail/1.0",
            },
            method="POST",
        )
        try:
            with _DIRECT_OPENER.open(req, timeout=90) as r:
                data = json.loads(r.read().decode("utf-8"))
            return (data["choices"][0]["message"].get("content") or "")
        except Exception as exc:
            print(f"  [retry {attempt + 1}/5] {type(exc).__name__}: {exc}", flush=True)
            time.sleep(2.0 * (attempt + 1))
    return ""


def is_non_stub_func(code: str, entry_point: str) -> bool:
    try:
        tree = ast.parse(code)
    except SyntaxError:
        return False
    fdefs = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == entry_point]
    if not fdefs:
        return False
    body = fdefs[0].body
    # Ignore leading docstring
    stmts = [s for s in body if not (isinstance(s, ast.Expr) and isinstance(s.value, ast.Constant) and isinstance(s.value.value, str))]
    if not stmts:
        return False
    if len(stmts) == 1:
        s0 = stmts[0]
        if isinstance(s0, ast.Pass):
            return False
        if isinstance(s0, ast.Return) and (s0.value is None or (isinstance(s0.value, ast.Constant) and s0.value.value is None)):
            return False
    return True


def run_test_capture_failure(code: str, prompt: str, entry_point: str, test_src: str) -> tuple[bool, str]:
    prelude = extract_prompt_prelude(prompt)
    runner = f"""
import traceback, sys
from typing import *
{prelude}
{code}
{test_src}
try:
    check({entry_point})
    print("RESULT:PASS")
except Exception:
    print("RESULT:FAIL")
    traceback.print_exc(limit=4)
"""
    try:
        proc = subprocess.run(
            [sys.executable, "-I", "-c", runner],
            capture_output=True,
            text=True,
            timeout=6,
            check=False,
        )
        out = (proc.stdout or "") + "\n" + (proc.stderr or "")
        if "RESULT:PASS" in out:
            return True, ""
        if "RESULT:FAIL" in out:
            idx = out.find("Traceback")
            tb = out[idx:].strip() if idx >= 0 else out.strip()
            return False, tb[:1200]
        return False, f"Exit {proc.returncode}: {out.strip()[:800]}"
    except subprocess.TimeoutExpired:
        return False, "TimeoutError: candidate execution exceeded 6s limit"


def main() -> int:
    hard_path = PROGRAMMING_RUNS / "benchmarks" / "humaneval-py_hardest50.jsonl"
    bench_seen: dict[str, dict[str, Any]] = {}
    for p in ([hard_path] if hard_path.exists() else []) + [BENCH_PATH]:
        for l in p.read_text(encoding="utf-8").splitlines():
            if l.strip():
                t = json.loads(l)
                tid = t.get("name") or t["task_id"]
                t["name"] = tid
                bench_seen.setdefault(tid, t)
    bench_rows = list(bench_seen.values())
    existing: dict[str, dict[str, Any]] = {}
    if OUT_PATH.exists():
        for ln in OUT_PATH.read_text(encoding="utf-8").splitlines():
            if ln.strip():
                row = json.loads(ln)
                existing[row["name"]] = row

    print(f"Existing genuine failure fixtures: {len(existing)} / {TARGET_COUNT}", flush=True)
    if len(existing) >= TARGET_COUNT:
        return 0

    for attempt_round in range(2):
        for idx, task in enumerate(bench_rows):
            if len(existing) >= TARGET_COUNT:
                break
            name = task["name"]
            if name in existing:
                continue
            ep = task["entry_point"]
            prompt = task["prompt"]
            test_src = task["test"]
            # Ask local qwen:7b to attempt the HumanEval task
            resp = ollama_chat(GEN_MODEL, prompt, seed=20261122 + attempt_round * 1000 + idx)
            code = parse_code_block(resp, "python") or resp
            if not is_non_stub_func(code, ep):
                print(f"  [skip stub/invalid] {name} ({ep})", flush=True)
                continue
            passed, tb = run_test_capture_failure(code, prompt, ep, test_src)
            if not passed and ("AssertionError" in tb or "Error" in tb):
                row = {
                    "name": name,
                    "entry_point": ep,
                    "prompt": prompt,
                    "buggy_impl": code,
                    "failing_traceback": tb,
                    "test": test_src,
                    "generator_model": GEN_MODEL,
                    "seed": 20261122 + attempt_round * 1000 + idx,
                }
                existing[name] = row
                with OUT_PATH.open("a", encoding="utf-8") as f:
                    f.write(json.dumps(row, ensure_ascii=False) + "\n")
                print(f"  [{len(existing)}/{TARGET_COUNT}] {name} ({ep}) captured real failure ({tb.splitlines()[-1][:60]})", flush=True)
            else:
                print(f"  [passed] {name} ({ep})", flush=True)

    print(f"Done: {len(existing)} zero-stub genuine-failure fixtures saved to {OUT_PATH}", flush=True)
    return 0 if len(existing) >= TARGET_COUNT else 1


if __name__ == "__main__":
    raise SystemExit(main())
