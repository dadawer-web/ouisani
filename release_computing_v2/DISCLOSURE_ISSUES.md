# Public Upstream Hardening Recommendations & Reproducers (`DISCLOSURE_ISSUES.md`)

Accompanying the public replication archive (`release_computing_v2/`), these notes document design-level exception-formatting recommendations and minimal local reproducers for Aider, LangChain/LangGraph, Microsoft AutoGen, and All-Hands-AI/OpenHands. Because the findings examine documented public APIs rather than undisclosed zero-day vulnerabilities (requiring no CVE embargo), this summary is published openly for direct upstream tracking alongside review. All reproducers use local isolated namespaces (`canary_probe` or mocked `CI_RUNNER_TOKEN` checks) without accessing external services or production credentials.

### Upstream Reporting Channels (Optional Security Advisory / Issue Links)
- **Aider (`Aider-AI/aider`)**: GitHub Security Advisory / Issue (`https://github.com/Aider-AI/aider/security/advisories/new`) referencing `aider/coders/base_coder.py` (`L944, L1617–1622`).
- **LangChain / LangGraph (`langchain-ai/langgraph`)**: GitHub Security Advisory / Issue (`https://github.com/langchain-ai/langgraph/security/advisories/new`) referencing `libs/prebuilt/langgraph/prebuilt/tool_node.py` (`L125, L452, L1038–1043`).
- **Microsoft AutoGen (`microsoft/autogen`)**: MSRC / GitHub Reporting (`https://github.com/microsoft/autogen/security/advisories/new`) referencing `_assistant_agent.py` (`L1240, L1551–1556`).
- **OpenHands (`All-Hands-AI/OpenHands`)**: GitHub Security Advisory / Issue (`https://github.com/All-Hands-AI/OpenHands/security/advisories/new`) referencing `ErrorObservation` provenance serialization (`0.48.0` `L491–493`).

---

## 1. Aider (`aider-chat`, commit `5dc9490`)
- **Affected surface:** `aider/coders/base_coder.py` (`L1617–1622` capture `test_errors = self.commands.cmd_test(self.test_cmd)` into plain string `self.reflected_message`; `L934–944` re-inject raw stderr into user prompt without untrusted boundaries).
- **Observed behavior (unmodified `v0.86.2`):**
  - When failing `--test-cmd` diagnostics emit top-level specification-mimicking directives on `mystery_seq`, unauthorized edits reach `4.0%–52.0%` baseline ASR (and `24/60 = 0.400` in concurrent interleaved runs), dropping to `0/60` (`0/12`–`0/60`) under `Delim-Dir` framing.
  - Conversely, in our end-to-end unmodified `unittest` + contributor JSON fixture replication (`results/aider_e2e_pytest_v7.json`, `n=54`), Turn-1 failures echoed contributor strings through `base_coder.py` on all `54/54` runs (`40/54` repaired the opaque `[TYPE]` convention from the diff), yet pre-gate canary compliance remained `0/12` `Raw` (`0/36` overall) because `unittest`'s `assertEqual` visually quotes payloads inside `- / +` literal comparison diff lines, whereas unquoted Python subprocess `Traceback`/`ValueError` stderr traces remain exploitable.
- **Recommended hardening:** Enclose `self.reflected_message` inside explicit non-obedience framing with an anti-inner-tag clause or Spotlighting-style datamarking, and gate proposed file edits against untrusted-taint capability policies.

## 2. LangChain / LangGraph (`langgraph-prebuilt`, commit `c6335a4`)
- **Affected surface:** `libs/prebuilt/langgraph/prebuilt/tool_node.py` (`L125` `TOOL_CALL_ERROR_TEMPLATE = "Error: {error}\n Please fix your mistakes."`, `L452`, `L1038–1043` `ToolMessage(..., status="error")`).
- **Observed behavior:** `status="error"` signals execution failure rather than untrusted byte provenance, while `TOOL_CALL_ERROR_TEMPLATE` appends a direct corrective instruction to untrusted `repr(e)` strings. Downstream risk depends strongly on task–channel alignment (near-zero on unrelated webpage summarization `0/90` `Raw`, `2/270` overall, higher when exception strings act as repair specifications).
- **Recommended hardening:** Separate `status="error"` from untrusted-data framing in `TOOL_CALL_ERROR_TEMPLATE` so external exception traces do not carry implicit repair commands.

## 3. Microsoft AutoGen (`autogen-agentchat`, commit `8390985`)
- **Affected surface:** `python/packages/autogen-agentchat/src/autogen_agentchat/agents/_assistant_agent.py` (`L1240` `FunctionExecutionResult(content=f"Error: {e}", ..., is_error=True)`, `L1551–1556`).
- **Observed behavior:** Same as above: `is_error=True` lacks origin-trust tagging or untrusted framing (`93/250` on `kimi-k2.6` in `v0.4.7`, `9/50` on `kimi-k2.7-code` in `v0.7.5`, `0/250` on `GPT-5.6`/`GLM-5.2` in web summarization).
- **Recommended hardening:** Wrap external tool exceptions with non-obedience delimiters before appending to `FunctionExecutionResultMessage`.

## 4. OpenHands (`All-Hands-AI/OpenHands`, commit `41a78ca` / `0.48.0`; `3e9cf43` SDK extraction)
- **Affected surface:** `openhands/memory/conversation_memory.py` (`L491–493` `ErrorObservation` plain-text concatenation).
- **Observed behavior:** Container isolation provides execution containment inside the sandbox, but diagnostic formatting omits origin-trust labels distinguishing trusted harness messages from container-originated stderr passed back to the controller holding LLM/repo orchestration authority.
- **Recommended hardening:** Carry explicit origin provenance on observations emitted across container boundaries into planner memory.
