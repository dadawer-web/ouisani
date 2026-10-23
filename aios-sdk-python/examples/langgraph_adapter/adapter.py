"""Optional third-party LangGraph implementation of the v1 Executor port.

The adapter owns only framework orchestration.  Neuron's SDK runtime owns
assignment/lease validation, idempotency, event scope, cancellation state and
the public result envelope.  No LangGraph tool registry is exposed here: an
action-capable node would have to use an injected ToolActionGateway and a
canonical RequestContext supplied by the host.
"""

from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
import importlib.metadata
import json
from threading import Event as ThreadEvent, RLock
from time import monotonic, sleep
from typing import Any, Callable, Mapping, TypedDict

try:
    from langgraph.graph import END, START, StateGraph
except ImportError as error:  # pragma: no cover - exercised by the optional dependency check
    raise ImportError(
        "P4-06 LangGraph example requires the optional langgraph dependency"
    ) from error

from neuron_executor_v1.errors import UnsupportedCapabilityError
from neuron_executor_v1.executor import (
    CanonicalToolActionGateway,
    ExecutionResult,
    ExecutorHandler,
    ToolActionGateway,
)
from neuron_executor_v1.protocol import (
    ArtifactRef,
    ActionRequest,
    Capability,
    ExecutorDescription,
    GovernanceDeclaration,
    GovernanceLevel,
    HealthReport,
    RequestContext,
    RunState,
    SCHEMA_VERSION,
    StartRequest,
    WireMessage,
)


# This is the one LangGraph Tool that this adapter can expose as a governed
# capability. The binding is a value object rather than a caller-supplied tool
# name: the host must recognize the exact binding id, operation, target and
# schema digest before it will execute anything.
SAFE_ACTION_BINDING_ID = "neuron.langgraph.safe-action.v1"
SAFE_ACTION_TOOL = "langgraph.safe_action"
SAFE_ACTION_OPERATION = "read"
SAFE_ACTION_SCHEMA = '{"type":"object","additionalProperties":false}'
SAFE_ACTION_SCHEMA_DIGEST = "sha256:" + sha256(SAFE_ACTION_SCHEMA.encode("utf-8")).hexdigest()
SAFE_ACTION_TARGET = "resource://langgraph-safe"


@dataclass(frozen=True)
class LangGraphToolBinding:
    """Host-issued binding for one concrete LangGraph Tool leaf.

    A framework may only use the binding returned by the host composition.
    Constructing a different value never grants governance; the adapter and
    the Java operation both reject values that are not this fixed binding.
    """

    binding_id: str
    tool_name: str
    operation: str
    schema_digest: str
    target: str

    @classmethod
    def safe_action(cls) -> "LangGraphToolBinding":
        return cls(SAFE_ACTION_BINDING_ID, SAFE_ACTION_TOOL,
                   SAFE_ACTION_OPERATION, SAFE_ACTION_SCHEMA_DIGEST,
                   SAFE_ACTION_TARGET)

    def is_fixed_safe_action(self) -> bool:
        return self == type(self).safe_action()


def langgraph_version() -> str:
    return importlib.metadata.version("langgraph")


class _GraphState(TypedDict, total=False):
    task_type: str
    inputs: dict[str, str]
    summary: str
    artifact: dict[str, Any]
    evidence: list[dict[str, str]]
    action_response: dict[str, Any]
    action_error: str
    error: str


class LangGraphExecutor:
    """ExecutorHandler backed by a deterministic LangGraph StateGraph."""

    def __init__(self, executor_id: str = "python-langgraph",
                 *, action_gateway: ToolActionGateway | CanonicalToolActionGateway | None = None,
                 host_tool_binding: LangGraphToolBinding | None = None):
        self.executor_id = executor_id
        self._action_gateway = action_gateway
        if host_tool_binding is not None and not host_tool_binding.is_fixed_safe_action():
            raise ValueError("LangGraph host tool binding is not the fixed safe-action binding")
        if host_tool_binding is not None and (
                action_gateway is None or not hasattr(action_gateway, "request_canonical")):
            raise ValueError("a fixed governed binding requires the canonical host gateway")
        self._host_tool_binding = host_tool_binding
        self._cancelled: dict[str, ThreadEvent] = {}
        self._lock = RLock()

    def describe(self) -> ExecutorDescription:
        capabilities = [
            Capability("data.process", "structured data processing", SCHEMA_VERSION,
                       frozenset({"process"}), GovernanceLevel.MANAGED),
            Capability("software.verify", "software manifest verification", SCHEMA_VERSION,
                       frozenset({"verify"}), GovernanceLevel.MANAGED),
        ]
        evidence_codes = {
            "IDENTITY_BOUND", "EVENTS_OBSERVED", "RESULT_BOUND",
            "LEASE_ENFORCED", "CANCEL_CONFIRMED",
        }
        governance_level = GovernanceLevel.MANAGED
        flags = {"EVENTS", "CANCEL"}
        if self._host_tool_binding is not None:
            binding = self._host_tool_binding
            capabilities.append(
                Capability(binding.tool_name, "fixed host-bound read action", SCHEMA_VERSION,
                           frozenset({binding.operation}), GovernanceLevel.GOVERNED))
            # These codes describe the host boundary that the binding must
            # prove; the independent conformance report, not this declaration,
            # is the certification result.
            evidence_codes.update({"ACTION_GATE", "ACTION_LEDGER", "AUDIT_EVIDENCE"})
            governance_level = GovernanceLevel.GOVERNED
            flags.add("GOVERNED_ACTION")
        return ExecutorDescription(
            executor_id=self.executor_id,
            adapter_type="python-langgraph",
            protocol_version=SCHEMA_VERSION,
            capabilities=tuple(capabilities),
            flags=frozenset(flags),
            governance=GovernanceDeclaration(
                governance_level,
                evidence_codes=frozenset(evidence_codes),
            ),
            max_concurrent_runs=2,
            max_event_batch=64,
            max_budget_millis=60_000,
        )

    def health(self, observed_at: str) -> HealthReport:
        return HealthReport("AVAILABLE", 0.0, observed_at, "langgraph adapter ready")

    def execute(self, request: StartRequest, emit: Callable[[str, str], None],
                cancelled: Callable[[], bool]) -> ExecutionResult:
        run_cancelled = self._event_for(request.run_id)

        def is_cancelled() -> bool:
            return cancelled() or run_cancelled.is_set()

        task_type = str(request.inputs.get("taskType", ""))
        if "toolAction" in request.inputs:
            task_type = "governed-tool"
        if task_type not in {"data-processing", "software-verification", "governed-tool"}:
            return ExecutionResult(RunState.FAILED, "unsupported task type")

        emit("PROGRESS", "langgraph state graph started")
        graph = self._build_graph(request, is_cancelled, emit)
        initial: _GraphState = {
            "task_type": task_type,
            "inputs": dict(request.inputs),
            "evidence": [],
        }
        try:
            state = graph.invoke(initial, config={"configurable": {"thread_id": request.run_id}})
        except _Cancelled:
            return ExecutionResult(RunState.CANCELLED, "cancelled")
        except Exception:
            return ExecutionResult(RunState.FAILED, "langgraph execution failed")
        finally:
            with self._lock:
                self._cancelled.pop(request.run_id, None)

        if is_cancelled():
            return ExecutionResult(RunState.CANCELLED, "cancelled")
        if task_type == "governed-tool":
            return self._action_result(state)
        artifact = state.get("artifact")
        if not isinstance(artifact, dict):
            return ExecutionResult(RunState.FAILED, "langgraph artifact was not produced")
        result = ArtifactRef(
            str(artifact["artifactId"]), str(artifact["mediaType"]),
            str(artifact["locationRef"]), str(artifact["contentDigest"]),
            int(artifact["size"]),
        )
        return ExecutionResult(
            RunState.SUCCEEDED,
            str(state.get("summary", "completed")),
            (result,),
            tuple(dict(item) for item in state.get("evidence", [])),
        )

    def cancel(self, run_id: str) -> None:
        self._event_for(run_id).set()

    def request_tool_action(self, action, *, context):
        """Optional explicit Action boundary; no framework tool can bypass it."""
        if self._action_gateway is None:
            raise UnsupportedCapabilityError(
                "LangGraph tool actions require an injected control-plane gateway",
                code="ACTION_GATEWAY_NOT_CONFIGURED",
            )
        return self._action_gateway.request(action, context=context)

    def _action_result(self, state: _GraphState) -> ExecutionResult:
        """Convert only a canonical gateway response into an SDK result.

        A framework response is not an authorization proof.  Success requires
        a terminal success status and at least one evidence reference returned
        by the host boundary; malformed or incomplete responses fail closed.
        """
        error = state.get("action_error")
        response = state.get("action_response", {})
        if error:
            return ExecutionResult(
                RunState.REJECTED, error,
                evidence=tuple(dict(item) for item in state.get("evidence", [])),
            )
        status = str(response.get("status", ""))
        evidence = self._safe_evidence_refs(
            response.get("evidence", response.get("evidenceRefs", [])))
        if status not in {"SUCCEEDED", "COMPLETED"}:
            return ExecutionResult(RunState.REJECTED, "governed action rejected",
                                   evidence=evidence)
        if not evidence:
            return ExecutionResult(RunState.REJECTED, "EVIDENCE_GAP", evidence=evidence)
        raw_artifacts = response.get("artifacts", [])
        artifacts: list[ArtifactRef] = []
        try:
            for item in raw_artifacts:
                if not isinstance(item, Mapping):
                    raise ValueError("artifact is not an object")
                artifacts.append(ArtifactRef(
                    str(item["artifactId"]), str(item["mediaType"]),
                    str(item["locationRef"]), str(item["contentDigest"]),
                    int(item.get("size", 0))))
        except (KeyError, TypeError, ValueError):
            return ExecutionResult(RunState.REJECTED, "INVALID_GOVERNED_RESULT",
                                   evidence=evidence)
        summary = ("governed action replayed" if bool(response.get("duplicate"))
                   else "governed action completed")
        return ExecutionResult(RunState.SUCCEEDED, summary,
                               tuple(artifacts), evidence)

    @staticmethod
    def _safe_evidence_refs(value: Any) -> tuple[dict[str, str], ...]:
        if not isinstance(value, list):
            return ()
        result: list[dict[str, str]] = []
        for item in value:
            if not isinstance(item, Mapping):
                continue
            evidence_id = item.get("evidenceId")
            kind = item.get("kind")
            digest = item.get("digest")
            if all(isinstance(entry, str) and entry.strip()
                   for entry in (evidence_id, kind, digest)):
                result.append({"evidenceId": evidence_id, "kind": kind,
                               "digest": digest})
        return tuple(result)

    def _event_for(self, run_id: str) -> ThreadEvent:
        with self._lock:
            return self._cancelled.setdefault(run_id, ThreadEvent())

    def _build_graph(self, request: StartRequest,
                     cancelled: Callable[[], bool], emit: Callable[[str, str], None]):
        builder = StateGraph(_GraphState)

        def prepare(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            delay_ms = min(max(int(state.get("inputs", {}).get("delayMillis", "0") or 0), 0), 2_000)
            deadline = monotonic() + delay_ms / 1000
            while monotonic() < deadline:
                self._check_cancelled(cancelled)
                sleep(0.005)
            emit("PROGRESS", "langgraph prepared scoped input")
            return {"evidence": [self._evidence("prepare", "completed")]}

        def classify(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            return {"evidence": [self._evidence("classify", state["task_type"])]}

        def request_governed_action(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            emit("ACTION_REQUEST", "canonical tool action requested")
            context = request.governance_context
            if context is None:
                return {"action_error": "CANONICAL_GOVERNANCE_CONTEXT_REQUIRED",
                        "evidence": [self._evidence("action", "context missing")]}
            gateway = self._action_gateway
            if gateway is None or not hasattr(gateway, "request_canonical"):
                return {"action_error": "ACTION_GATEWAY_CANONICAL_REQUIRED",
                        "evidence": [self._evidence("action", "canonical gateway missing")]}
            binding = self._host_tool_binding
            try:
                raw = json.loads(state.get("inputs", {}).get("toolAction", "{}"))
                if not isinstance(raw, dict):
                    raise ValueError("tool action is not an object")
                supplied_action_id = raw.get("actionId")
                if supplied_action_id is not None and supplied_action_id != context.action_id:
                    return {"action_error": "ACTION_ID_CONTEXT_MISMATCH"}
                supplied_digest = raw.get("actionDigest")
                if supplied_digest is not None and supplied_digest != context.action_digest:
                    return {"action_error": "ACTION_DIGEST_CONTEXT_MISMATCH"}
                if binding is not None and (
                        raw.get("capabilityId") != binding.tool_name
                        or raw.get("operation") != binding.operation
                        or state.get("inputs", {}).get("hostBindingId") != binding.binding_id
                        or state.get("inputs", {}).get("toolSchemaDigest") != binding.schema_digest):
                    return {"action_error": "HOST_TOOL_BINDING_MISMATCH"}
                summary = raw.get("inputSummary", {})
                if isinstance(summary, str):
                    summary = json.loads(summary)
                if not isinstance(summary, dict):
                    raise ValueError("input summary is not an object")
                action = ActionRequest(
                    action_id=context.action_id,
                    idempotency_key=str(raw.get("idempotencyKey", context.action_id)),
                    capability_id=str(raw.get("capabilityId", "")),
                    operation=str(raw.get("operation", "")),
                    action_digest=context.action_digest,
                    input_summary={str(key): str(value) for key, value in summary.items()},
                )
                response = gateway.request_canonical(
                    action,
                    context=RequestContext(
                        "request-action-" + request.run_id,
                        "trace-action-" + request.run_id),
                    governance_context=context,
                    start_request=request,
                )
                if not isinstance(response, WireMessage):
                    return {"action_error": "INVALID_ACTION_GATEWAY_RESPONSE"}
                return {"action_response": dict(response.payload),
                        "evidence": [self._evidence("action", "canonical response received")]}
            except Exception:
                return {"action_error": "ACTION_GATEWAY_FAILED"}

        def route(state: _GraphState) -> str:
            return state["task_type"]

        def process_data(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            raw = state.get("inputs", {}).get("records", "")
            records = [" ".join(line.split()) for line in raw.splitlines() if line.strip()]
            content = json.dumps({"records": records}, ensure_ascii=False,
                                 sort_keys=True, separators=(",", ":"))
            return {"summary": f"processed {len(records)} structured records",
                    "artifact": self._artifact(content, "application/json", "data"),
                    "evidence": [self._evidence("data-processing", f"records={len(records)}")]}

        def verify_software(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            try:
                parsed = json.loads(state.get("inputs", {}).get("manifest", "{}"))
                manifest = parsed if isinstance(parsed, dict) else {}
                checks = manifest.get("checks", [])
                valid = (isinstance(manifest, dict) and isinstance(manifest.get("name"), str)
                         and isinstance(manifest.get("version"), str)
                         and isinstance(checks, list)
                         and all(isinstance(item, dict) and item.get("passed") is True for item in checks))
            except (TypeError, ValueError, json.JSONDecodeError):
                manifest, checks, valid = {}, [], False
            content = json.dumps({"name": manifest.get("name", ""),
                                  "version": manifest.get("version", ""),
                                  "checksPassed": valid,
                                  "checkCount": len(checks) if isinstance(checks, list) else 0},
                                 ensure_ascii=False, sort_keys=True, separators=(",", ":"))
            return {"summary": "software manifest verified" if valid else "software manifest rejected",
                    "artifact": self._artifact(content, "application/json", "software"),
                    "evidence": [self._evidence("software-verification", f"checksPassed={str(valid).lower()}")]}

        def finalize(state: _GraphState) -> dict[str, Any]:
            self._check_cancelled(cancelled)
            emit("PROGRESS", "langgraph produced a structured artifact")
            return {"evidence": [self._evidence("finalize", "completed")]}

        builder.add_node("prepare", prepare)
        builder.add_node("classify", classify)
        builder.add_node("request-governed-action", request_governed_action)
        builder.add_node("data-processing", process_data)
        builder.add_node("software-verification", verify_software)
        builder.add_node("finalize", finalize)
        builder.add_edge(START, "prepare")
        builder.add_edge("prepare", "classify")
        builder.add_conditional_edges("classify", route,
                                     {"data-processing": "data-processing",
                                      "software-verification": "software-verification",
                                      "governed-tool": "request-governed-action"})
        builder.add_edge("data-processing", "finalize")
        builder.add_edge("software-verification", "finalize")
        builder.add_edge("request-governed-action", "finalize")
        builder.add_edge("finalize", END)
        return builder.compile()

    @staticmethod
    def _check_cancelled(cancelled: Callable[[], bool]) -> None:
        if cancelled():
            raise _Cancelled()

    @staticmethod
    def _artifact(content: str, media_type: str, prefix: str) -> dict[str, Any]:
        digest = "sha256:" + sha256(content.encode("utf-8")).hexdigest()
        artifact_id = f"artifact-langgraph-{prefix}-{digest.removeprefix('sha256:')[:16]}"
        return {"artifactId": artifact_id, "mediaType": media_type,
                "locationRef": "memory://" + artifact_id,
                "contentDigest": digest, "size": len(content.encode("utf-8"))}

    @staticmethod
    def _evidence(node: str, summary: str) -> dict[str, str]:
        digest = "sha256:" + sha256((node + "|" + summary).encode("utf-8")).hexdigest()
        return {
            "evidenceId": "evidence-langgraph-" + digest.removeprefix("sha256:")[:16],
            "kind": "langgraph.node",
            "digest": digest,
            "summary": summary,
        }


class _Cancelled(Exception):
    pass


__all__ = ["LangGraphExecutor", "langgraph_version"]
