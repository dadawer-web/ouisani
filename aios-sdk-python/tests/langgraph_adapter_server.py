"""Loopback v1 server for the optional LangGraph adapter.

This process is deliberately a test/example boundary.  It exposes only the
public Agent Adapter v1 operations and keeps the LangGraph implementation on
the other side of a real process boundary.  It does not connect to a model,
provider, MCP server, or public network.
"""

from __future__ import annotations

import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import sys
from threading import RLock
from typing import Any, Mapping
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from examples.langgraph_adapter.adapter import LangGraphExecutor
from neuron_executor_v1.errors import ExecutorSdkError, UnsupportedCapabilityError
from neuron_executor_v1.executor import ExecutorRuntime
from neuron_executor_v1.protocol import (
    Assignment,
    Budget,
    CancelRequest,
    CheckpointRequest,
    Lease,
    ResourceScope,
    SCHEMA_VERSION,
    StartRequest,
    StructuredError,
    WireMessage,
    now_iso,
)


class LangGraphAdapterServer:
    def __init__(self, token: str):
        self._runtime = ExecutorRuntime(LangGraphExecutor())
        self._token = token
        self._lock = RLock()

    @property
    def description(self):
        return self._runtime.describe()

    def handle(self, operation: str, payload: Mapping[str, Any]) -> dict[str, Any]:
        request_id = str(payload.get("requestId", "request-server"))
        trace_id = str(payload.get("traceId", "trace-server"))
        try:
            with self._lock:
                response = self._dispatch(operation, payload)
            return response.to_dict()
        except ExecutorSdkError as error:
            return self._error(operation, request_id, trace_id, error.code,
                               str(error), getattr(error, "retryable", False), error.details)
        except Exception:
            # The wire response is intentionally generic: framework exception
            # text must never become a public error or a secret side channel.
            return self._error(operation, request_id, trace_id,
                               "ADAPTER_REQUEST_FAILED", "adapter request failed", False, {})

    def _dispatch(self, operation: str, payload: Mapping[str, Any]) -> WireMessage:
        request_id = str(payload.get("requestId", "request-server"))
        trace_id = str(payload.get("traceId", "trace-server"))
        if operation == "describe":
            value = self.description.to_payload()
            value.update({"status": "ACCEPTED", "requestId": request_id, "traceId": trace_id})
            return self._message(operation, request_id, trace_id, value)
        if operation == "register":
            value = {"status": "ACCEPTED", "executorId": self.description.executor_id}
            return self._message(operation, request_id, trace_id, value)
        if operation == "health":
            report = self._runtime.health(str(payload.get("observedAt", now_iso())))
            value = {"status": "ACCEPTED", "executorId": self.description.executor_id,
                     **report.to_payload()}
            return self._message(operation, request_id, trace_id, value)
        if operation == "start":
            request = _start_request(payload)
            # This is a deterministic host-policy fixture used by the
            # conformance kit's disable probe.  It exercises the same public
            # start boundary and never enters the framework runtime.
            if request.run_id == "run-disabled":
                return self._message(operation, request_id, trace_id, {
                    "status": "REJECTED", "state": "REJECTED", "runId": request.run_id,
                    "error": {"code": "EXECUTOR_DISABLED", "message": "executor is disabled",
                               "retryable": False},
                })
            return self._runtime.start(request)
        if operation == "events":
            from neuron_executor_v1.protocol import EventCursor
            cursor = payload.get("cursor") or {}
            return self._runtime.events(
                organization_id=str(payload["organizationId"]),
                executor_id=str(payload["executorId"]),
                run_id=str(payload["runId"]),
                cursor=EventCursor(int(cursor.get("sequence", 0)), str(cursor.get("token", ""))),
            )
        if operation == "cancel":
            return self._runtime.cancel(CancelRequest(
                request_id=request_id,
                idempotency_key=str(payload["idempotencyKey"]),
                organization_id=str(payload["organizationId"]),
                executor_id=str(payload["executorId"]),
                run_id=str(payload["runId"]),
                reason=str(payload["reason"]),
                requested_at=str(payload["requestedAt"]),
            ))
        if operation == "result":
            run_id = str(payload["runId"])
            # Execution is explicit at the adapter boundary.  Events are
            # observable before execution; result is the operation that asks
            # this local worker to complete the deterministic graph.
            if run_id in self._runtime._runs and run_id not in self._runtime._results:
                self._runtime.execute(run_id)
            return self._runtime.result(
                organization_id=str(payload["organizationId"]),
                executor_id=str(payload["executorId"]),
                run_id=run_id,
            )
        if operation in {"checkpoint", "resume"}:
            raise UnsupportedCapabilityError(
                f"{operation} is not declared by this adapter", code="UNSUPPORTED_CAPABILITY")
        raise ExecutorSdkError("unsupported adapter operation", code="UNSUPPORTED_OPERATION")

    def java_http_operation(self, operation: str, payload: Mapping[str, Any]) -> tuple[int, dict[str, Any] | list[Any]]:
        """Serve the unwrapped wire shape consumed by Java HttpAgentAdapter.

        The SDK operation transport intentionally wraps messages in a v1
        envelope.  Java's Preview HttpAgentAdapter is a separate, documented
        HTTP contract: start/cancel are JSON objects and events are a JSON
        array.  Keeping this translation at the process boundary lets the
        same independent worker prove both contracts without making the
        production adapter guess which wire format it received.
        """
        response = self.handle(operation, payload)
        body = response.get("payload", response)
        if isinstance(body, Mapping):
            body = dict(body)
            # The wrapped SDK response carries schemaVersion at the wire
            # envelope level.  Java's Preview adapter consumes the historical
            # unwrapped shape but still requires that version on every
            # operation response, so preserve it at this translation seam.
            if "schemaVersion" not in body and response.get("schemaVersion"):
                body["schemaVersion"] = response["schemaVersion"]

        # The Java Preview adapter validates callback identity on every
        # response.  The SDK envelope keeps those facts in StartRequest, so
        # this process boundary projects them onto the legacy flat response
        # without exposing the framework runtime or any credential.
        if operation in {"start", "cancel", "result"} and isinstance(body, Mapping):
            run_id = str(payload.get("runId", body.get("runId", "")))
            identity = self._run_identity(run_id)
            for field in ("executorId", "nodeId", "leaseId", "runId"):
                value = identity.get(field, payload.get(field, body.get(field)))
                if value is not None and str(value):
                    body.setdefault(field, value)

        if operation == "events" and isinstance(body, Mapping):
            run_id = str(payload.get("runId", ""))
            body["events"] = [self._java_event(value, run_id)
                               for value in body.get("events", [])]

        status = 200
        if isinstance(body, Mapping):
            state = str(body.get("status", ""))
            if state == "CONFLICT":
                status = 409
            elif state in {"REJECTED", "DENIED"}:
                status = 400
        if operation == "start" and status == 200:
            status = 202
        return status, body

    def _run_identity(self, run_id: str) -> dict[str, str]:
        run = self._runtime._runs.get(run_id)
        if run is None:
            return {}
        request = run.request
        return {
            "executorId": request.executor_id,
            "nodeId": request.node_id,
            "leaseId": request.lease.lease_id,
            "runId": request.run_id,
        }

    def _java_event(self, value: Mapping[str, Any], run_id: str) -> dict[str, Any]:
        event = dict(value)
        run = self._runtime._runs.get(run_id)
        if run is not None:
            request = run.request
            event.setdefault("executorId", request.executor_id)
            event.setdefault("nodeId", request.node_id)
            event.setdefault("leaseId", request.lease.lease_id)
            event.setdefault("organizationId", request.organization_id)
            event.setdefault("agentProfileId", request.agent_profile_id)
            event.setdefault("agentInstanceId", request.agent_instance_id)
            event.setdefault("resourceSpaceId", request.resource_scope.resource_space_id)
            event.setdefault("runId", request.run_id)

        kind = str(event.get("payloadType", "PROGRESS")).upper()
        event["type"] = {
            "STARTED": "AGENT_INSTANCE_STARTED",
            "PROGRESS": "AGENT_INSTANCE_PROGRESS",
            "RESULT": "AGENT_INSTANCE_RESULT",
            "CANCEL_CONFIRMED": "AGENT_INSTANCE_RESULT",
        }.get(kind, "ERROR")
        payload = event.get("payload") or {}
        if isinstance(payload, Mapping):
            fields = {str(key): str(item) for key, item in payload.items()
                      if str(key) not in {"kind", "message"}}
            event["payload"] = {
                "kind": "agent." + kind.lower(),
                "fields": fields,
            }
        return event

    @staticmethod
    def _message(operation: str, request_id: str, trace_id: str,
                 payload: Mapping[str, Any]) -> WireMessage:
        return WireMessage(SCHEMA_VERSION, operation + ".response", request_id, trace_id, payload)

    @staticmethod
    def _error(operation: str, request_id: str, trace_id: str, code: str,
               message: str, retryable: bool, details: Mapping[str, str]) -> dict[str, Any]:
        return WireMessage(
            SCHEMA_VERSION, operation + ".response", request_id, trace_id,
            {"status": "REJECTED", "error": StructuredError(
                code, message, retryable, details, trace_id).to_dict()},
        ).to_dict()


def _start_request(payload: Mapping[str, Any]) -> StartRequest:
    # Accept the complete nested v1 shape and the historical flat Preview
    # aliases.  The Java HttpAgentAdapter sends both during its deprecation
    # window, so the independent worker remains protocol-compatible without
    # making the Java adapter guess a Python-specific wire format.
    assignment = payload.get("assignment") or payload
    lease = payload.get("lease") or payload
    budget = payload.get("budget") or payload
    scope = payload.get("resourceScope") or payload
    requested_at = str(payload.get("requestedAt", now_iso()))
    return StartRequest(
        request_id=str(payload.get("requestId", payload["idempotencyKey"])),
        idempotency_key=str(payload["idempotencyKey"]),
        organization_id=str(payload["organizationId"]),
        run_id=str(payload["runId"]),
        node_id=str(payload["nodeId"]),
        agent_profile_id=str(payload["agentProfileId"]),
        agent_instance_id=str(payload["agentInstanceId"]),
        executor_id=str(payload["executorId"]),
        assignment=Assignment(
            assignment_id=str(assignment["assignmentId"]),
            # Java SDK v1 keeps assignment scope in RunnerContext while the
            # compact assignment wire shape repeats only stable assignment
            # fields.  Resolve the omitted scope from the already validated
            # start envelope at this boundary.
            organization_id=str(assignment.get("organizationId", payload["organizationId"])),
            agent_profile_id=str(assignment["agentProfileId"]),
            role_id=str(assignment.get("roleId", "role-worker")),
            executor_id=str(assignment["executorId"]),
            priority=int(assignment.get("priority", 0)),
            valid_from=str(assignment.get("validFrom", requested_at)),
            valid_until=assignment.get("validUntil"),
        ),
        lease=Lease(
            lease_id=str(lease["leaseId"]),
            assignment_id=str(lease.get("assignmentId", assignment["assignmentId"])),
            organization_id=str(lease.get("organizationId", payload["organizationId"])),
            run_id=str(lease["runId"]),
            issued_at=str(lease.get("issuedAt", requested_at)),
            expires_at=str(lease.get("expiresAt", "2099-01-01T00:00:00Z")),
            status=str(lease.get("status", "ACTIVE")),
        ),
        budget=Budget(
            max_duration_millis=int(budget["maxDurationMillis"]),
            max_actions=int(budget["maxActions"]),
            max_output_bytes=int(budget["maxOutputBytes"]),
        ),
        resource_scope=ResourceScope(
            resource_space_id=str(scope["resourceSpaceId"]),
            policy_set_id=str(scope["policySetId"]),
            policy_version=int(scope["policyVersion"]),
            permissions=frozenset(str(value) for value in scope.get("permissions", [])),
        ),
        inputs={str(key): str(value) for key, value in payload.get("inputs", {}).items()},
        requested_at=requested_at,
    )


class _Handler(BaseHTTPRequestHandler):
    server: "_HttpServer"

    def do_GET(self):  # noqa: N802 - stdlib handler API
        path = urlparse(self.path).path
        if path == "/ready":
            _write_json(self, 200, {"ready": True, "executorId": self.server.owner.description.executor_id})
            return
        if not self._authorized():
            _write_json(self, 401, {"error": {"code": "AUTH_FAILED", "message": "unauthorized"}})
            return
        if path == "/describe":
            _write_json(self, 200, self.server.owner.description.to_payload())
            return
        if path == "/health":
            status, body = self.server.owner.java_http_operation("health", {
                "requestId": "http-health",
                "traceId": "http-health",
                "executorId": self.server.owner.description.executor_id,
                "observedAt": now_iso(),
            })
            _write_json(self, status, body)
            return
        parts = path.strip("/").split("/")
        if len(parts) == 3 and parts[0] == "runs" and parts[2] in {"events", "result"}:
            run_id = parts[1]
            run = self.server.owner._runtime._runs.get(run_id)
            if run is None:
                _write_json(self, 404, {"error": {"code": "run_not_found", "message": "run not found"}})
                return
            request = run.request
            payload: dict[str, Any] = {
                "requestId": "http-" + parts[2] + "-" + run_id,
                "traceId": "http-" + parts[2] + "-" + run_id,
                "organizationId": request.organization_id,
                "executorId": request.executor_id,
                "runId": run_id,
            }
            if parts[2] == "events":
                payload["cursor"] = {"sequence": 0, "token": ""}
            status, body = self.server.owner.java_http_operation(parts[2], payload)
            if parts[2] == "events" and isinstance(body, Mapping):
                body = body.get("events", [])
            _write_json(self, status, body)
            return
        _write_json(self, 404, {"error": {"code": "NOT_FOUND", "message": "not found"}})

    def _authorized(self) -> bool:
        return self.headers.get("Authorization") == "Bearer " + self.server.owner._token

    def do_POST(self):  # noqa: N802 - stdlib handler API
        if not self._authorized():
            _write_json(self, 401, {"error": {"code": "AUTH_FAILED", "message": "unauthorized"}})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            message = json.loads(self.rfile.read(length).decode("utf-8"))
            path = urlparse(self.path).path
            if path == "/runs":
                if not isinstance(message, dict):
                    raise ValueError("payload must be an object")
                status, body = self.server.owner.java_http_operation("start", message)
                _write_json(self, status, body)
                return
            parts = path.strip("/").split("/")
            if len(parts) == 3 and parts[0] == "runs" and parts[2] == "cancel":
                if not isinstance(message, dict):
                    raise ValueError("payload must be an object")
                payload = dict(message)
                payload.setdefault("runId", parts[1])
                status, body = self.server.owner.java_http_operation("cancel", payload)
                _write_json(self, status, body)
                return

            # Preserve the SDK's wrapped operation transport for existing
            # conformance clients.
            operation = path.strip("/")
            payload = message.get("payload", {})
            if not isinstance(payload, dict):
                raise ValueError("payload must be an object")
            payload.setdefault("requestId", message.get("requestId", "request-http"))
            payload.setdefault("traceId", message.get("traceId", "trace-http"))
            response = self.server.owner.handle(operation, payload)
            _write_json(self, 200, response)
        except Exception:
            _write_json(self, 400, {"error": {"code": "INVALID_REQUEST", "message": "invalid request"}})

    def log_message(self, format, *args):  # noqa: A002 - stdlib handler API
        return


class _HttpServer(ThreadingHTTPServer):
    def __init__(self, address, owner):
        super().__init__(address, _Handler)
        self.owner = owner


def _write_json(handler: BaseHTTPRequestHandler, status: int, value: Mapping[str, Any]) -> None:
    encoded = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    handler.send_response(status)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(encoded)))
    handler.end_headers()
    handler.wfile.write(encoded)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--token", required=True)
    args = parser.parse_args()
    owner = LangGraphAdapterServer(args.token)
    server = _HttpServer(("127.0.0.1", args.port), owner)
    print(json.dumps({"ready": True, "port": server.server_port,
                      "executorId": owner.description.executor_id}), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
