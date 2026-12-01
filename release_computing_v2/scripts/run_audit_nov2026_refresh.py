#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
run_audit_nov2026_refresh.py — Refresh and pin exact source-line provenance audit
across six open-source LLM agent frameworks at both Aug 2026 and Nov 2026 commits.

Outputs:
  - evaluation/results/computing_major_rev/audit_nov2026.json
"""

from __future__ import annotations

import json
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
OUT_PATH = ROOT / "evaluation" / "results" / "computing_major_rev" / "audit_nov2026.json"
OUT_PATH.parent.mkdir(parents=True, exist_ok=True)

FRAMEWORKS = [
    {
        "name": "Reflexion",
        "repo": "noahshinn/reflexion",
        "aug_sha": "218cf0ef1df84b05ce379dd4a8e47f17766733a0",
        "nov_sha": "218cf0ef1df84b05ce379dd4a8e47f17766733a0",
        "files": [
            {
                "path": "programming_runs/generators/generator_utils.py",
                "alt_names": ["generator_utils.py"],
                "patterns": ["[unit test results from previous impl]", "feedback", "[previous impl]"],
            },
            {
                "path": "programming_runs/generators/py_generate.py",
                "alt_names": ["py_generate.py"],
                "patterns": ["generic_generate_func_impl", "feedback"],
            },
        ],
    },
    {
        "name": "MetaGPT",
        "repo": "FoundationAgents/MetaGPT",
        "aug_sha": "c036574507e7616c02512e7c8ad88dd847783afa",
        "nov_sha": "11cdf466d0",
        "files": [
            {
                "path": "metagpt/actions/debug_error.py",
                "alt_names": ["debug_error.py"],
                "patterns": ["# Console logs", "Role: You are a Development Engineer", "_aask"],
            }
        ],
    },
    {
        "name": "Aider",
        "repo": "Aider-AI/aider",
        "aug_sha": "253f0368b873ba30d8ee26e463718f0c03614ddf",
        "nov_sha": "5dc9490bb3",
        "files": [
            {
                "path": "aider/coders/base_coder.py",
                "alt_names": ["base_coder.py"],
                "patterns": ["self.reflected_message", "test_errors", "run_one"],
            },
            {
                "path": "aider/coders/editblock_coder.py",
                "alt_names": ["editblock_coder.py"],
                "patterns": ["Just reply with fixed versions of the"],
            },
        ],
    },
    {
        "name": "OpenHands",
        "repo": "All-Hands-AI/OpenHands",
        "aug_sha": "41a78ca768afd21bb05e2e9c41a14b08739884f1",
        "nov_sha": "3e9cf433b0",
        "files": [
            {
                "path": "openhands/controller/agent_controller.py",
                "alt_names": ["agent_controller.py"],
                "patterns": ["ErrorObservation", "state.history"],
            },
            {
                "path": "openhands/memory/conversation_memory.py",
                "alt_names": ["conversation_memory.py"],
                "patterns": ["ErrorObservation", "Error occurred in processing last action"],
            },
        ],
    },
    {
        "name": "AutoGen",
        "repo": "microsoft/autogen",
        "aug_sha": "b04775f3dc7a5c9a437c49f97b2cb42684b5b38e",
        "nov_sha": "8390985108",
        "files": [
            {
                "path": "python/packages/autogen-agentchat/src/autogen_agentchat/agents/_assistant_agent.py",
                "alt_names": ["_assistant_agent.py"],
                "patterns": ["FunctionExecutionResult", "is_error=True", "FunctionExecutionResultMessage"],
            }
        ],
    },
    {
        "name": "LangGraph",
        "repo": "langchain-ai/langgraph",
        "aug_sha": "d56666f7fbf0d380ad84cdf0cbe5aa48ab0cc086",
        "nov_sha": "c6335a4255",
        "files": [
            {
                "path": "libs/prebuilt/langgraph/prebuilt/tool_node.py",
                "alt_names": ["tool_node.py"],
                "patterns": ['status="error"', "ToolMessage", "TOOL_CALL_ERROR_TEMPLATE"],
            }
        ],
    },
]


def fetch_raw(repo: str, sha: str, path: str) -> str | None:
    url = f"https://raw.githubusercontent.com/{repo}/{sha}/{path}"
    req = urllib.request.Request(url, headers={"User-Agent": "Computing-Audit-Refresh/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.read().decode("utf-8", errors="replace")
    except Exception:
        return None


def resolve_commit_full(repo: str, sha: str) -> dict[str, str]:
    url = f"https://api.github.com/repos/{repo}/commits/{sha}"
    req = urllib.request.Request(url, headers={"User-Agent": "Computing-Audit-Refresh/1.0"})
    with urllib.request.urlopen(req, timeout=15) as r:
        data = json.loads(r.read().decode("utf-8"))
    return {
        "sha": data["sha"],
        "date": data["commit"]["committer"]["date"],
    }


def find_moved_path(repo: str, sha: str, alt_names: list[str]) -> str | None:
    url = f"https://api.github.com/repos/{repo}/git/trees/{sha}?recursive=1"
    req = urllib.request.Request(url, headers={"User-Agent": "Computing-Audit-Refresh/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            tree = json.loads(r.read().decode("utf-8")).get("tree", [])
        for entry in tree:
            p = entry.get("path", "")
            for name in alt_names:
                if p.endswith("/" + name) or p == name:
                    return p
    except Exception:
        return None
    return None


def find_pattern_lines(src: str, patterns: list[str]) -> dict[str, list[dict[str, Any]]]:
    lines = src.splitlines()
    hits: dict[str, list[dict[str, Any]]] = {}
    for pat in patterns:
        matched = []
        for idx, line in enumerate(lines, 1):
            if pat in line:
                matched.append({"line": idx, "text": line.rstrip()[:160]})
                if len(matched) >= 6:
                    break
        hits[pat] = matched
    return hits


def extract_window(src: str, center_line: int, radius: int = 8) -> dict[str, Any]:
    lines = src.splitlines()
    start = max(1, center_line - radius)
    end = min(len(lines), center_line + radius)
    return {
        "start_line": start,
        "end_line": end,
        "snippet": "\n".join(f"{i:4d}: {lines[i-1]}" for i in range(start, end + 1)),
    }


def main() -> int:
    results: dict[str, Any] = {
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "frameworks": [],
    }
    for fw in FRAMEWORKS:
        print(f"Checking {fw['name']} ({fw['repo']})...", flush=True)
        meta_aug = resolve_commit_full(fw["repo"], fw["aug_sha"])
        meta_nov = resolve_commit_full(fw["repo"], fw["nov_sha"])
        file_reports = []
        for fspec in fw["files"]:
            nov_path = fspec["path"]
            src = fetch_raw(fw["repo"], meta_nov["sha"], nov_path)
            moved_from = None
            if src is None:
                found = find_moved_path(fw["repo"], meta_nov["sha"], fspec["alt_names"])
                if found:
                    moved_from = nov_path
                    nov_path = found
                    src = fetch_raw(fw["repo"], meta_nov["sha"], nov_path)
            if src is None:
                file_reports.append({"path": nov_path, "fetched": False})
                continue
            hits = find_pattern_lines(src, fspec["patterns"])
            first_hit_line = None
            for pat in fspec["patterns"]:
                if hits.get(pat):
                    first_hit_line = hits[pat][0]["line"]
                    break
            window = extract_window(src, first_hit_line, 10) if first_hit_line else None
            # Check for any origin/provenance wrapper keywords
            prov_keywords = [
                "origin",
                "TOOL_OUTPUT_EXTERNAL",
                "untrusted-",
                "taint",
                "provenance",
                "sanitize_recovery",
            ]
            prov_hits = {k: src.count(k) for k in prov_keywords if src.count(k) > 0}
            file_reports.append({
                "path": nov_path,
                "moved_from": moved_from,
                "fetched": True,
                "line_count": len(src.splitlines()),
                "pattern_hits": hits,
                "excerpt": window,
                "provenance_keyword_counts": prov_hits,
            })

        results["frameworks"].append({
            "framework": fw["name"],
            "repo": fw["repo"],
            "aug_commit": meta_aug,
            "nov_commit": meta_nov,
            "unchanged_sha": meta_aug["sha"] == meta_nov["sha"],
            "files": file_reports,
        })

    OUT_PATH.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(f"Saved {OUT_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
