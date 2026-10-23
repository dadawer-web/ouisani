"""A loopback-only Fake Control Plane for the P4-07 onboarding path.

This server is deliberately small and in-memory.  It implements the public
Agent Adapter v1 operation boundary needed by the quickstart and diagnostics;
it does not persist data, call an LLM, access a tool, or contact the network.
The action endpoint is fail-closed and always returns a structured denial.
"""

from __future__ import annotations

from dataclasses import dataclass
import hmac
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import secrets
from threading import Thread
from typing import Any, Mapping
from urllib.parse import urlparse

from neuron_executor_v1 import (
    Assignment,
    Budget,
    CancelRequest,
    ExecutorRuntime,
    EventCursor,
    Lease,
    ResourceScope,
    SCHEMA_VERSION,
    StartRequest,
    StructuredTextExecutor,
    WireMessage,
)


_OPERATIONS = ("describe", "register", "health", "start", "events", "result", "cancel", "action")


@dataclass(frozen=True)
class FakeControlPlaneInfo:
    url: str
    protocol_version: str
    executor_id: str


class FakeControlPlane:
    """In-process HTTP server used by the P4-07 cold-start and diagnostics."""

    def __init__(self, *, token: str | None = None, executor_id: str = "python-quickstart-executor"):
        # The credential is generated per process or injected by the caller;
        # no credential value is present in source, logs, URLs, or responses.
        self.token = token or secrets.token_urlsafe(24)
        self.runtime = ExecutorRuntime(StructuredTextExecutor(executor_id))
        self.executor_id = executor_id
        self._run_organizations: dict[str, str] = {}
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):  # noqa: N802 - stdlib handler API
                path = urlparse(self.path).path
                if path == "/ready":
                    owner._write(self, 200, {
                        "schemaVersion": SCHEMA_VERSION,
                        "status": "READY",
                        "network": "loopback-only",
                    })
                    return
                if path == "/schema":
                    if not owner._authorized(self):
                        owner._write(self, 401, owner._error("AUTH_FAILED", "session rejected"))
                        return
                    owner._write(self, 200, {
                        "schemaVersion": SCHEMA_VERSION,
                        "operations": list(_OPERATIONS),
                        "unknownOptionalFields": "ignored",
                        "authentication": "Authorization header only",
                    })
                    return
                owner._write(self, 404, owner._error("NOT_FOUND", "endpoint not found"))

            def do_POST(self):  # noqa: N802 - stdlib handler API
                if not owner._authorized(self):
                    owner._write(self, 401, owner._error("AUTH_FAILED", "session rejected"))
                    return
                path = urlparse(self.path).path.strip("/").split("/")
                operation = path[-1] if path else ""
                if operation not in _OPERATIONS:
                    owner._write(self, 404, owner._error("NOT_FOUND", "operation not found"))
                    return
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                    raw = self.rfile.read(length)
                    message = json.loads(raw.decode("utf-8"))
                    payload = message.get("payload", {})
                    if not isinstance(payload, Mapping):
                        raise ValueError("payload must be an object")
                    response = owner.handle(operation, payload)
                    owner._write(self, 200, response)
                except Exception:
                    owner._write(self, 400, owner._error("INVALID_REQUEST", "request could not be handled"))

            def log_message(self, format, *args):  # noqa: A002 - stdlib handler API
                # Never write Authorization headers or payloads to a log.
                return

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._thread: Thread | None = None

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}/api/v1/adapter"

    @property
    def info(self) -> FakeControlPlaneInfo:
        return FakeControlPlaneInfo(self.url, SCHEMA_VERSION, self.executor_id)

    def start(self) -> "FakeControlPlane":
        if self._thread is None:
            self._thread = Thread(target=self._server.serve_forever,
                                  name="neuron-p4-07-fake-control-plane", daemon=True)
            self._thread.start()
        return self

    def stop(self) -> None:
        if self._thread is not None:
            self._server.shutdown()
            self._server.server_close()
            self._thread.join(timeout=2)
            self._thread = None

    def __enter__(self) -> "FakeControlPlane":
        return self.start()

    def __exit__(self, exc_type, exc_value, traceback) -> None:
        self.stop()

    def handle(self, operation: str, payload: Mapping[str, Any]) -> Mapping[str, Any]:
        request_id = str(payload.get("requestId", "request-fake"))
        trace_id = str(payload.get("traceId", "trace-fake"))
        if operation == "describe":
            description = self.runtime.describe().to_payload()
            description.update({"status": "ACCEPTED", "requestId": request_id, "traceId": trace_id})
            return self._message("describe.response", request_id, trace_id, description)
        if operation == "register":
            return self._message("register.response", request_id, trace_id, {
                "status": "ACCEPTED", "executorId": self.executor_id,
            })
        if operation == "health":
            if str(payload.get("executorId")) != self.executor_id:
                raise ValueError("executor scope mismatch")
            report = self.runtime.health(str(payload.get("observedAt", "2026-01-01T00:00:00Z")))
            return self._message("health.response", request_id, trace_id, {
                "status": "ACCEPTED", "executorId": self.executor_id, **report.to_payload(),
            })
        if operation == "start":
            request = self._start_request(payload)
            response = self.runtime.start(request)
            if response.payload.get("status") == "ACCEPTED":
                self._run_organizations[request.run_id] = request.organization_id
            return self._correlate(response.to_dict(), request_id, trace_id)
        if operation == "result":
            organization_id = str(payload["organizationId"])
            self._validate_run_scope(organization_id, str(payload["executorId"]), str(payload["runId"]))
            run_id = str(payload["runId"])
            self.runtime.execute(run_id)
            result = self.runtime.result(organization_id=organization_id,
                                         executor_id=str(payload["executorId"]), run_id=run_id)
            return self._correlate(result.to_dict(), request_id, trace_id)
        if operation == "events":
            self._validate_run_scope(str(payload["organizationId"]), str(payload["executorId"]),
                                     str(payload["runId"]))
            cursor_value = payload.get("cursor", {})
            cursor = EventCursor(int(cursor_value.get("sequence", 0)),
                                 str(cursor_value.get("token", "")))
            page = self.runtime.events(
                organization_id=str(payload["organizationId"]),
                executor_id=str(payload["executorId"]),
                run_id=str(payload["runId"]),
                cursor=cursor,
            )
            return self._correlate(page.to_dict(), request_id, trace_id)
        if operation == "cancel":
            request = CancelRequest(
                request_id=str(payload["requestId"]),
                idempotency_key=str(payload["idempotencyKey"]),
                organization_id=str(payload["organizationId"]),
                executor_id=str(payload["executorId"]),
                run_id=str(payload["runId"]),
                reason=str(payload.get("reason", "operator requested cancellation")),
                requested_at=str(payload.get("requestedAt", "2026-01-01T00:00:00Z")),
            )
            return self._correlate(self.runtime.cancel(request).to_dict(), request.request_id, trace_id)
        if operation == "action":
            # The fake never performs a side effect and never trusts a caller's
            # authorization flag.  This is the action-gate negative proof.
            return self._message("action.response", request_id, trace_id, {
                "status": "REJECTED",
                "sideEffect": "NOT_EXECUTED",
                "error": {
                    "code": "ACTION_GATE_REQUIRED",
                    "message": "the host must authorize an action through the canonical gate",
                    "retryable": False,
                },
            })
        raise ValueError("unsupported operation")

    def _start_request(self, payload: Mapping[str, Any]) -> StartRequest:
        assignment_value = payload["assignment"]
        lease_value = payload["lease"]
        scope_value = payload["resourceScope"]
        assignment = Assignment(
            str(assignment_value["assignmentId"]), str(assignment_value["organizationId"]),
            str(assignment_value["agentProfileId"]), str(assignment_value["roleId"]),
            str(assignment_value["executorId"]), int(assignment_value.get("priority", 0)),
            str(assignment_value["validFrom"]), assignment_value.get("validUntil"),
        )
        lease = Lease(
            str(lease_value["leaseId"]), str(lease_value["assignmentId"]),
            str(lease_value["organizationId"]), str(lease_value["runId"]),
            str(lease_value["issuedAt"]), str(lease_value["expiresAt"]),
            str(lease_value.get("status", "ACTIVE")),
        )
        return StartRequest(
            request_id=str(payload["requestId"]), idempotency_key=str(payload["idempotencyKey"]),
            organization_id=str(payload["organizationId"]), run_id=str(payload["runId"]),
            node_id=str(payload["nodeId"]), agent_profile_id=str(payload["agentProfileId"]),
            agent_instance_id=str(payload["agentInstanceId"]), executor_id=str(payload["executorId"]),
            assignment=assignment, lease=lease,
            budget=Budget(**{
                "max_duration_millis": int(payload["budget"]["maxDurationMillis"]),
                "max_actions": int(payload["budget"]["maxActions"]),
                "max_output_bytes": int(payload["budget"]["maxOutputBytes"]),
            }),
            resource_scope=ResourceScope(
                str(scope_value["resourceSpaceId"]), str(scope_value["policySetId"]),
                int(scope_value["policyVersion"]), frozenset(scope_value.get("permissions", [])),
            ),
            inputs=payload.get("inputs", {}),
            requested_at=str(payload["requestedAt"]),
        )

    def _validate_run_scope(self, organization_id: str, executor_id: str, run_id: str) -> None:
        if executor_id != self.executor_id:
            raise ValueError("executor scope mismatch")
        if self._run_organizations.get(run_id) != organization_id:
            raise ValueError("run scope mismatch")

    @staticmethod
    def _message(message_type: str, request_id: str, trace_id: str,
                 payload: Mapping[str, Any]) -> Mapping[str, Any]:
        return WireMessage(SCHEMA_VERSION, message_type, request_id, trace_id,
                           {**dict(payload), "requestId": request_id, "traceId": trace_id}).to_dict()

    @staticmethod
    def _correlate(value: Mapping[str, Any], request_id: str, trace_id: str) -> Mapping[str, Any]:
        result = dict(value)
        payload = dict(result.get("payload", {}))
        payload["requestId"] = request_id
        payload["traceId"] = trace_id
        result["payload"] = payload
        return result

    @staticmethod
    def _error(code: str, message: str) -> Mapping[str, Any]:
        return {"error": {"code": code, "message": message, "retryable": False}}

    def _authorized(self, request: BaseHTTPRequestHandler) -> bool:
        supplied = request.headers.get("Authorization", "")
        expected = "Bearer " + self.token
        return hmac.compare_digest(supplied, expected)

    @staticmethod
    def _write(request: BaseHTTPRequestHandler, status: int, value: Mapping[str, Any]) -> None:
        body = json.dumps(value, ensure_ascii=False, sort_keys=True).encode("utf-8")
        request.send_response(status)
        request.send_header("Content-Type", "application/json")
        request.send_header("Content-Length", str(len(body)))
        request.end_headers()
        request.wfile.write(body)
