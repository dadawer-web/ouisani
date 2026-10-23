# LangGraph Adapter (optional P4-06 example)

This directory is deliberately outside the core SDK dependency set.  Install
the pinned optional dependency in a separate virtual environment when the
example is needed:

```powershell
python -m venv .venv-p4-06
.\.venv-p4-06\Scripts\python -m pip install -r requirements.txt
```

`LangGraphExecutor` uses a deterministic `StateGraph` for two input modes:

- `data-processing`: normalize structured text records and return a JSON Artifact;
- `software-verification`: validate a software manifest and return a JSON Artifact.

It does not instantiate an LLM, register arbitrary LangChain tools, access a
provider, or execute a side effect locally.  An optional `governed-tool`
graph node is available only when the host injects the canonical
`CanonicalToolActionGateway`, the fixed `LangGraphToolBinding.safe_action()`
and the StartRequest carries a complete
`governanceContext`.  The node sends an ActionRequest back to the host; it
never treats the response as local authorization and requires an Evidence
reference in a terminal result.  The adapter remains `MANAGED` for arbitrary
framework tools; only the fixed `langgraph.safe_action` binding can be
certified `GOVERNED` by the real host conformance.  It does not declare
`CHECKPOINT` or `RESUME`.
