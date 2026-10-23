"""Executor-side lifecycle helpers and a deterministic text fixture."""

from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
from threading import Event as ThreadEvent
from typing import Callable, Mapping, Protocol
from uuid import uuid4

from .errors import ConflictError, ProtocolError, UnsupportedCapabilityError
from .protocol import (
    ActionRequest,
    ArtifactRef,
    Assignment,
    Capability,
    CanonicalGovernanceContext,
    Event,
    EventCursor,
    ExecutorDescription,
    GovernanceDeclaration,
    GovernanceLevel,
    HealthReport,
    Lease,
    RequestContext,
    ResourceScope,
    RunState,
    SCHEMA_VERSION,
    StartRequest,
    WireMessage,
    canonical_digest,
    now_iso,
    redact_text,
)


class ExecutorHandler(Protocol):
    """Application-facing port implemented by a developer's Executor."""

    def describe(self) -> ExecutorDescription:
        ...

    def health(self, observed_at: str) -> HealthReport:
        ...

    def execute(self, request: StartRequest, emit: Callable[[str, str], None],
                cancelled: Callable[[], bool]) -> "ExecutionResult":
        ...

    def cancel(self, run_id: str) -> None:
        ...


class ToolActionGateway(Protocol):
    """Only port through which an Executor can request a governed tool action."""

    def request(self, action: ActionRequest, *, context: RequestContext) -> WireMessage:
        ...


class CanonicalToolActionGateway(Protocol):
    """Host gateway that can prove the complete canonical action context.

    A framework node must use this narrower port when it has a StartRequest
    with a tool action.  The SDK only carries references; the host resolves
    Action/Delegation/Policy/Approval facts and performs the Action Gate and
    durable Ledger claim.  No implementation of this protocol is allowed to
    treat the adapter's response as local authorization.
    """

    def request_canonical(self, action: ActionRequest, *, context: RequestContext,
                          governance_context: CanonicalGovernanceContext,
                          start_request: StartRequest) -> WireMessage:
        ...


@dataclass(frozen=True)
class ExecutionResult:
    status: RunState
    summary: str
    artifacts: tuple[ArtifactRef, ...] = ()
    evidence: tuple[dict[str, str], ...] = ()

    def to_payload(self, run_id: str) -> dict:
        return {
            "runId": run_id,
            "status": self.status.value,
            "summary": redact_text(self.summary),
            "artifacts": [artifact.to_dict() for artifact in self.artifacts],
            "evidence": [_safe_evidence(value) for value in self.evidence],
        }


@dataclass
class _Run:
    request: StartRequest
    state: RunState = RunState.STARTING
    sequence: int = 0
    events: list[Event] | None = None
    result: ExecutionResult | None = None
    cancelled: ThreadEvent | None = None

    def __post_init__(self) -> None:
        self.events = []
        self.cancelled = ThreadEvent()


class ExecutorRuntime:
    """Thread-free local runtime for an Executor implementation.

    The runtime is intentionally explicit: ``start`` accepts an assignment,
    and the host calls ``execute`` when it is ready.  It never creates a global
    registry, starts a worker thread, executes a Tool Action, or claims that a
    local result is governed without a control-plane response.
    """

    def __init__(self, handler: ExecutorHandler, *, action_gateway: ToolActionGateway | None = None):
        self.handler = handler
        self.action_gateway = action_gateway
        self._runs: dict[str, _Run] = {}
        self._starts: dict[tuple[str, str, str], tuple[str, WireMessage]] = {}
        self._cancels: dict[tuple[str, str, str], tuple[str, WireMessage]] = {}
        self._results: dict[str, WireMessage] = {}

    def describe(self) -> ExecutorDescription:
        return self.handler.describe()

    def health(self, observed_at: str | None = None) -> HealthReport:
        return self.handler.health(observed_at or now_iso())

    def register(self, client) -> WireMessage:
        return client.register(self.describe())

    def heartbeat(self, client, observed_at: str | None = None) -> WireMessage:
        return client.heartbeat(self.health(observed_at))

    def start(self, request: StartRequest) -> WireMessage:
        if request.executor_id != self.describe().executor_id:
            return self._rejected(request.request_id, "EXECUTOR_MISMATCH", request.run_id)
        if not request.assignment.is_valid_at(request.requested_at):
            return self._rejected(request.request_id, "ASSIGNMENT_NOT_VALID", request.run_id)
        if not request.lease.is_valid_at(request.requested_at):
            return self._rejected(request.request_id, "LEASE_EXPIRED", request.run_id)
        key = (request.organization_id, request.idempotency_key, request.run_id)
        digest = request.semantic_digest()
        previous = self._starts.get(key)
        if previous is not None:
            if previous[0] != digest:
                raise ConflictError("start key was reused with a different request",
                                    code="IDEMPOTENCY_CONFLICT")
            return previous[1]
        if request.run_id in self._runs:
            response = self._rejected(request.request_id, "RUN_ALREADY_EXISTS", request.run_id)
            self._starts[key] = (digest, response)
            return response
        run = _Run(request)
        self._runs[request.run_id] = run
        run.state = RunState.RUNNING
        self._emit(run, "STARTED", "assignment accepted")
        response = self._message("start.response", request.request_id, {
            "status": "ACCEPTED", "state": RunState.RUNNING.value, "runId": request.run_id,
        })
        self._starts[key] = (digest, response)
        return response

    def execute(self, run_id: str) -> WireMessage:
        run = self._get_run(run_id)
        if run.result is not None:
            return self._results[run_id]
        if run.state.terminal():
            return self._result_message(run)
        try:
            result = self.handler.execute(run.request,
                                          lambda kind, message: self._emit(run, kind, message),
                                          lambda: run.cancelled.is_set())
        except Exception:
            result = ExecutionResult(RunState.FAILED, "executor failed")
        if run.cancelled.is_set() and not result.status.terminal():
            result = ExecutionResult(RunState.CANCELLED, "cancelled")
        run.result = result
        run.state = result.status
        self._emit(run, "RESULT" if result.status is not RunState.CANCELLED else "CANCEL_CONFIRMED",
                   result.summary)
        response = self._result_message(run)
        self._results[run_id] = response
        return response

    def cancel(self, request) -> WireMessage:
        if request.executor_id != self.describe().executor_id:
            return self._cancel_rejected(request.request_id, "EXECUTOR_MISMATCH", request.run_id)
        run = self._get_run(request.run_id)
        if run.request.organization_id != request.organization_id:
            return self._cancel_rejected(request.request_id, "ORGANIZATION_MISMATCH", request.run_id)
        key = (request.organization_id, request.idempotency_key, request.run_id)
        semantic = request.to_payload()
        semantic.pop("requestId", None)
        digest = canonical_digest(semantic)
        previous = self._cancels.get(key)
        if previous is not None:
            if previous[0] != digest:
                raise ConflictError("cancel key was reused with a different request",
                                    code="IDEMPOTENCY_CONFLICT")
            return previous[1]
        if run.state is RunState.CANCELLED:
            response = self._message("cancel.response", request.request_id,
                                     {"status": "ALREADY_DONE", "confirmed": True, "runId": request.run_id})
            self._cancels[key] = (digest, response)
            return response
        if run.state.terminal():
            response = self._message("cancel.response", request.request_id,
                                     {"status": "ALREADY_DONE", "confirmed": False, "runId": request.run_id})
            self._cancels[key] = (digest, response)
            return response
        run.cancelled.set()
        run.state = RunState.CANCELLING
        self._emit(run, "CANCEL_REQUESTED", request.reason)
        self.handler.cancel(request.run_id)
        run.state = RunState.CANCELLED
        self._emit(run, "CANCEL_CONFIRMED", "cancel confirmed")
        result = ExecutionResult(RunState.CANCELLED, "cancelled")
        run.result = result
        response = self._message("cancel.response", request.request_id,
                                 {"status": "CONFIRMED", "confirmed": True, "runId": request.run_id})
        self._results[request.run_id] = self._result_message(run)
        self._cancels[key] = (digest, response)
        return response

    def events(self, *, organization_id: str, executor_id: str, run_id: str,
               cursor: EventCursor | None = None) -> WireMessage:
        run = self._get_run(run_id)
        if run.request.organization_id != organization_id or executor_id != self.describe().executor_id:
            raise ProtocolError("event scope does not match runtime", code="EVENT_SCOPE_MISMATCH")
        effective = cursor or EventCursor()
        values = [event.to_dict() for event in run.events if event.sequence > effective.sequence]
        sequence = run.events[-1].sequence if run.events else effective.sequence
        return self._message("events.response", "request-" + uuid4().hex, {
            "executorId": executor_id, "organizationId": organization_id, "runId": run_id,
            "events": values, "nextCursor": {"sequence": sequence, "token": ""},
        })

    def result(self, *, organization_id: str, executor_id: str, run_id: str) -> WireMessage:
        run = self._get_run(run_id)
        if run.request.organization_id != organization_id or executor_id != self.describe().executor_id:
            raise ProtocolError("result scope does not match runtime", code="RESULT_SCOPE_MISMATCH")
        return self._results.get(run_id, self._result_message(run))

    def request_tool_action(self, action: ActionRequest, *, context: RequestContext) -> WireMessage:
        if self.action_gateway is None:
            raise UnsupportedCapabilityError(
                "Tool Actions require an injected control-plane gateway",
                code="ACTION_GATEWAY_NOT_CONFIGURED")
        return self.action_gateway.request(action, context=context)

    def _emit(self, run: _Run, kind: str, message: str) -> None:
        run.sequence += 1
        event = Event(
            event_id="event-" + uuid4().hex,
            event_type="agent.adapter.event",
            sequence=run.sequence,
            timestamp=now_iso(),
            trace_id="trace-" + run.request.run_id,
            organization_id=run.request.organization_id,
            executor_id=run.request.executor_id,
            run_id=run.request.run_id,
            payload_type=kind,
            payload={"kind": kind, "state": run.state.value, "message": message},
            agent_profile_id=run.request.agent_profile_id,
            agent_instance_id=run.request.agent_instance_id,
            resource_space_id=run.request.resource_scope.resource_space_id,
            node_id=run.request.node_id,
            state=run.state.value,
            message=message,
        )
        run.events.append(event)

    @staticmethod
    def _message(message_type: str, request_id: str, payload: Mapping) -> WireMessage:
        return WireMessage(SCHEMA_VERSION, message_type, request_id,
                           "trace-" + request_id, payload)

    @staticmethod
    def _rejected(request_id: str, code: str, run_id: str) -> WireMessage:
        return ExecutorRuntime._message("start.response", request_id, {
            "status": "REJECTED", "state": RunState.REJECTED.value, "runId": run_id,
            "error": {"code": code, "message": code.lower().replace("_", " "), "retryable": False},
        })

    @staticmethod
    def _cancel_rejected(request_id: str, code: str, run_id: str) -> WireMessage:
        return ExecutorRuntime._message("cancel.response", request_id, {
            "status": "REJECTED", "confirmed": False, "runId": run_id,
            "error": {"code": code, "message": code.lower().replace("_", " "), "retryable": False},
        })

    def _result_message(self, run: _Run) -> WireMessage:
        result = run.result or ExecutionResult(run.state, "not executed")
        return self._message("result.response", run.request.request_id,
                             result.to_payload(run.request.run_id))

    def _get_run(self, run_id: str) -> _Run:
        if run_id not in self._runs:
            raise ProtocolError("run does not exist", code="RUN_NOT_FOUND")
        return self._runs[run_id]


class StructuredTextExecutor:
    """Example Executor that normalizes text and returns one ArtifactRef.

    It has no code-generation branch and requests no tool action.  The
    Artifact location is a caller-owned reference; storing content is outside
    this SDK's protocol responsibility.
    """

    def __init__(self, executor_id: str = "python-text-executor"):
        self.executor_id = executor_id
        self._cancelled: set[str] = set()

    def describe(self) -> ExecutorDescription:
        return ExecutorDescription(
            executor_id=self.executor_id,
            adapter_type="python-structured-text",
            protocol_version=SCHEMA_VERSION,
            capabilities=(Capability("text.process", "structured text processing", SCHEMA_VERSION,
                                     frozenset({"process"}), GovernanceLevel.MANAGED),),
            flags=frozenset({"EVENTS", "CANCEL"}),
            governance=GovernanceDeclaration(GovernanceLevel.MANAGED),
            max_concurrent_runs=1,
            max_event_batch=64,
            max_budget_millis=60_000,
        )

    def health(self, observed_at: str) -> HealthReport:
        return HealthReport("AVAILABLE", 0.0, observed_at, "ready")

    def execute(self, request: StartRequest, emit: Callable[[str, str], None],
                cancelled: Callable[[], bool]) -> ExecutionResult:
        if cancelled() or request.run_id in self._cancelled:
            return ExecutionResult(RunState.CANCELLED, "cancelled")
        text = str(request.inputs.get("text", ""))
        normalized = " ".join(text.split())
        emit("PROGRESS", "text normalized")
        if cancelled() or request.run_id in self._cancelled:
            return ExecutionResult(RunState.CANCELLED, "cancelled")
        digest = "sha256:" + sha256(normalized.encode("utf-8")).hexdigest()
        artifact_id = "artifact-" + digest.removeprefix("sha256:")[:16]
        artifact = ArtifactRef(artifact_id, "text/plain", "memory://" + artifact_id,
                               digest, len(normalized.encode("utf-8")))
        return ExecutionResult(RunState.SUCCEEDED, normalized, (artifact,), ())

    def cancel(self, run_id: str) -> None:
        self._cancelled.add(run_id)


def _safe_evidence(value: Mapping[str, str]) -> dict[str, str]:
    result: dict[str, str] = {}
    for key, item in value.items():
        key_text = str(key)
        if any(part in key_text.lower() for part in ("token", "secret", "password", "credential", "api_key")):
            result[key_text] = "[REDACTED]"
        else:
            result[key_text] = redact_text(str(item)) or ""
    return result
