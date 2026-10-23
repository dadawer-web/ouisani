"""Control-plane client for Agent Adapter Protocol v1."""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import time
from typing import Any, Mapping
from uuid import uuid4

from .errors import ConflictError, ProtocolError, RetryExhaustedError, TransportError, UnsupportedCapabilityError
from .protocol import (
    CancelRequest,
    CheckpointRequest,
    Event,
    EventCursor,
    ExecutorDescription,
    HealthReport,
    RequestContext,
    RetryPolicy,
    ResumeRequest,
    SCHEMA_VERSION,
    StartRequest,
    WireMessage,
    canonical_digest,
    now_iso,
    require_id,
    validate_timestamp,
)
from .transport import Transport


@dataclass(frozen=True)
class EventsPage:
    response: WireMessage
    events: tuple[Event, ...]
    next_cursor: EventCursor


class ExecutorClient:
    """Bounded, context-managed client for a Neuron control-plane endpoint."""

    def __init__(self, transport: Transport, *, retry_policy: RetryPolicy | None = None,
                 default_timeout: float = 10.0):
        if default_timeout <= 0:
            raise ValueError("default_timeout must be positive")
        self._transport = transport
        self._retry_policy = retry_policy or RetryPolicy()
        self._default_timeout = float(default_timeout)
        self._closed = False
        self._description: ExecutorDescription | None = None
        self._command_results: dict[tuple[str, str, str], tuple[str, WireMessage]] = {}
        self._seen_event_digests: dict[str, str] = {}
        self._last_event_sequence: dict[tuple[str, str], int] = {}

    def register(self, description: ExecutorDescription, *, timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        if not isinstance(description, ExecutorDescription):
            raise TypeError("description must be an ExecutorDescription")
        response = self._call("register", description.to_payload(), timeout=timeout)
        response_executor = response.payload.get("executorId")
        if response_executor is not None and response_executor != description.executor_id:
            raise ProtocolError("registration response has a different executor", code="EXECUTOR_MISMATCH")
        self._description = description
        return response

    def describe(self, description: ExecutorDescription, *, timeout: float | None = None) -> WireMessage:
        """Exchange the public v1 descriptor before registration.

        The descriptor is sent as a stable DTO; the control plane may ignore
        unknown optional fields, but must return the same executor identity.
        """
        self._ensure_open()
        if not isinstance(description, ExecutorDescription):
            raise TypeError("description must be an ExecutorDescription")
        payload = {
            **description.to_payload(),
            "requestedAt": now_iso(),
            "supportedVersions": [SCHEMA_VERSION],
        }
        response = self._call("describe", payload, timeout=timeout)
        response_executor = response.payload.get("executorId")
        if response_executor != description.executor_id:
            raise ProtocolError("describe response has a different executor", code="EXECUTOR_MISMATCH")
        return response

    def heartbeat(self, report: HealthReport, *, executor_id: str | None = None,
                  timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        target = require_id(executor_id or self._require_description().executor_id, "executorId")
        if target != self._require_description().executor_id:
            raise ProtocolError("heartbeat executor does not match registration", code="EXECUTOR_MISMATCH")
        response = self._call("health", {"executorId": target, **report.to_payload()}, timeout=timeout)
        if response.payload.get("executorId") != target:
            raise ProtocolError("health response has a different executor", code="EXECUTOR_MISMATCH")
        return response

    def start(self, request: StartRequest, *, timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        if request.executor_id != self._require_description().executor_id:
            raise ProtocolError("start executor does not match registration", code="EXECUTOR_MISMATCH")
        key = ("start", request.organization_id, request.idempotency_key, request.run_id)
        digest = request.semantic_digest()
        cached = self._command_results.get(key)
        if cached is not None:
            if cached[0] != digest:
                raise ConflictError("idempotency key was reused with a different start request",
                                    code="IDEMPOTENCY_CONFLICT")
            return cached[1]
        response = self._call("start", request.to_payload(), timeout=timeout)
        if response.payload.get("runId") != request.run_id:
            raise ProtocolError("start response has a different run", code="RUN_SCOPE_MISMATCH")
        self._command_results[key] = (digest, response)
        return response

    def events(self, *, organization_id: str, executor_id: str, run_id: str,
               cursor: EventCursor | None = None, timeout: float | None = None) -> EventsPage:
        self._ensure_open()
        organization = require_id(organization_id, "organizationId")
        executor = require_id(executor_id, "executorId")
        run = require_id(run_id, "runId")
        if executor != self._require_description().executor_id:
            raise ProtocolError("events executor does not match registration", code="EXECUTOR_MISMATCH")
        effective = cursor or EventCursor()
        response = self._call("events", {
            "organizationId": organization,
            "executorId": executor,
            "runId": run,
            "cursor": effective.to_dict(),
        }, timeout=timeout)
        if (response.payload.get("executorId") != executor
                or response.payload.get("organizationId") != organization
                or response.payload.get("runId") != run):
            raise ProtocolError("events response scope does not match request", code="EVENT_SCOPE_MISMATCH")
        raw_events = response.payload.get("events", [])
        if not isinstance(raw_events, list):
            raise ProtocolError("events response must contain an array", code="INVALID_EVENTS")
        events: list[Event] = []
        last_sequence = self._last_event_sequence.get((organization, run), effective.sequence)
        for raw in raw_events:
            if not isinstance(raw, Mapping):
                raise ProtocolError("event entry must be an object", code="INVALID_EVENT")
            event = Event.from_dict(raw)
            if event.organization_id != organization or event.executor_id != executor or event.run_id != run:
                raise ProtocolError("event scope does not match request", code="EVENT_SCOPE_MISMATCH")
            digest = canonical_digest(event.to_dict())
            previous_digest = self._seen_event_digests.get(event.event_id)
            if previous_digest is not None:
                if previous_digest != digest:
                    raise ProtocolError("eventId was reused with different content", code="EVENT_ID_CONFLICT")
                continue
            if event.sequence <= last_sequence:
                raise ProtocolError("events are out of order", code="EVENT_SEQUENCE_REGRESSION")
            self._seen_event_digests[event.event_id] = digest
            last_sequence = event.sequence
            events.append(event)
        self._last_event_sequence[(organization, run)] = last_sequence
        next_cursor = _cursor(response.payload.get("nextCursor"), last_sequence)
        return EventsPage(response, tuple(events), next_cursor)

    def cancel(self, request: CancelRequest, *, timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        if request.executor_id != self._require_description().executor_id:
            raise ProtocolError("cancel executor does not match registration", code="EXECUTOR_MISMATCH")
        key = ("cancel", request.organization_id, request.idempotency_key, request.run_id)
        semantic_request = request.to_payload()
        semantic_request.pop("requestId", None)
        digest = canonical_digest(semantic_request)
        cached = self._command_results.get(key)
        if cached is not None:
            if cached[0] != digest:
                raise ConflictError("idempotency key was reused with a different cancel request",
                                    code="IDEMPOTENCY_CONFLICT")
            return cached[1]
        response = self._call("cancel", request.to_payload(), timeout=timeout)
        if response.payload.get("runId") != request.run_id:
            raise ProtocolError("cancel response has a different run", code="RUN_SCOPE_MISMATCH")
        self._command_results[key] = (digest, response)
        return response

    def checkpoint(self, request: CheckpointRequest | Mapping[str, Any], *, timeout: float | None = None) -> WireMessage:
        self._ensure_capability("CHECKPOINT")
        payload = self._operation_payload(request)
        key = ("checkpoint", payload["organizationId"], payload["idempotencyKey"], payload["runId"])
        return self._idempotent_operation("checkpoint", payload, key, timeout)

    def resume(self, request: ResumeRequest | Mapping[str, Any], *, timeout: float | None = None) -> WireMessage:
        self._ensure_capability("RESUME")
        payload = self._operation_payload(request)
        key = ("resume", payload["organizationId"], payload["idempotencyKey"],
               payload["runId"], payload["checkpointId"])
        return self._idempotent_operation("resume", payload, key, timeout)

    def result(self, *, organization_id: str, executor_id: str, run_id: str,
               timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        if executor_id != self._require_description().executor_id:
            raise ProtocolError("result executor does not match registration", code="EXECUTOR_MISMATCH")
        response = self._call("result", {
            "organizationId": require_id(organization_id, "organizationId"),
            "executorId": require_id(executor_id, "executorId"),
            "runId": require_id(run_id, "runId"),
        }, timeout=timeout)
        if response.payload.get("runId") != run_id:
            raise ProtocolError("result response has a different run", code="RESULT_SCOPE_MISMATCH")
        return response

    @property
    def description(self) -> ExecutorDescription | None:
        return self._description

    def close(self) -> None:
        if not self._closed:
            self._closed = True
            self._transport.close()

    def __enter__(self) -> "ExecutorClient":
        self._ensure_open()
        return self

    def __exit__(self, exc_type, exc_value, traceback) -> None:
        self.close()

    def _call(self, operation: str, payload: Mapping[str, Any], *,
              timeout: float | None = None) -> WireMessage:
        self._ensure_open()
        effective_timeout = self._default_timeout if timeout is None else float(timeout)
        if effective_timeout <= 0:
            raise ValueError("timeout must be positive")
        request_id = payload.get("requestId")
        if not isinstance(request_id, str) or not request_id:
            request_id = "request-" + uuid4().hex
        trace_id = payload.get("traceId")
        if not isinstance(trace_id, str) or not trace_id:
            trace_id = "trace-" + uuid4().hex
        context = RequestContext(request_id, trace_id)
        last_failure: TransportError | None = None
        for attempt in range(self._retry_policy.max_attempts):
            try:
                raw = self._transport.request(operation, dict(payload), timeout=effective_timeout,
                                              context=context)
                response = WireMessage.from_dict(raw, expected_type=operation + ".response")
                if response.request_id != context.request_id or response.trace_id != context.trace_id:
                    raise ProtocolError("response request or trace id does not match",
                                         code="CORRELATION_MISMATCH")
                return response
            except TransportError as failure:
                if not failure.retryable:
                    raise
                last_failure = failure
                if attempt + 1 >= self._retry_policy.max_attempts:
                    break
                delay = min(self._retry_policy.max_backoff_seconds,
                            self._retry_policy.backoff_seconds * (2 ** attempt))
                if delay:
                    time.sleep(delay)
        code = last_failure.code if last_failure is not None else "TRANSPORT_ERROR"
        raise RetryExhaustedError("bounded transport retries exhausted", code="RETRY_EXHAUSTED",
                                  details={"operation": operation, "lastCode": code},
                                  retryable=False) from last_failure

    def _ensure_capability(self, flag: str) -> None:
        self._ensure_open()
        description = self._require_description()
        if flag not in description.flags:
            raise UnsupportedCapabilityError(
                f"adapter did not declare {flag}", code="UNSUPPORTED_CAPABILITY")

    def _operation_payload(self, request: CheckpointRequest | ResumeRequest | Mapping[str, Any]) -> dict[str, Any]:
        if isinstance(request, (CheckpointRequest, ResumeRequest)):
            payload = request.to_payload()
        elif isinstance(request, Mapping):
            payload = dict(request)
        else:
            raise TypeError("checkpoint/resume request must be a typed request or mapping")
        required = ("requestId", "idempotencyKey", "executorId", "organizationId",
                    "runId", "checkpointId", "requestedAt")
        for field_name in required:
            if field_name in {"requestedAt"}:
                validate_timestamp(str(payload.get(field_name, "")), field_name)
            else:
                require_id(str(payload.get(field_name, "")), field_name)
        if payload["executorId"] != self._require_description().executor_id:
            raise ProtocolError("operation executor does not match registration", code="EXECUTOR_MISMATCH")
        return payload

    def _idempotent_operation(self, operation: str, payload: Mapping[str, Any], key: tuple,
                              timeout: float | None) -> WireMessage:
        semantic = dict(payload)
        semantic.pop("requestId", None)
        digest = canonical_digest(semantic)
        cached = self._command_results.get(key)
        if cached is not None:
            if cached[0] != digest:
                raise ConflictError("idempotency key was reused with a different operation",
                                    code="IDEMPOTENCY_CONFLICT")
            return cached[1]
        response = self._call(operation, payload, timeout=timeout)
        if response.payload.get("runId") != payload["runId"]:
            raise ProtocolError("operation response has a different run", code="RUN_SCOPE_MISMATCH")
        self._command_results[key] = (digest, response)
        return response

    def _require_description(self) -> ExecutorDescription:
        if self._description is None:
            raise ProtocolError("register an executor before this operation", code="NOT_REGISTERED")
        return self._description

    def _ensure_open(self) -> None:
        if self._closed:
            raise TransportError("client is closed", code="TRANSPORT_CLOSED")


def _cursor(value: Any, fallback_sequence: int) -> EventCursor:
    if value is None:
        return EventCursor(fallback_sequence, "")
    if not isinstance(value, Mapping):
        raise ProtocolError("nextCursor must be an object", code="INVALID_CURSOR")
    return EventCursor(int(value.get("sequence", fallback_sequence)), str(value.get("token", "")))
