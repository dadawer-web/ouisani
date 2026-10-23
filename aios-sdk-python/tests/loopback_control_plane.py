"""Stateful, local-only Agent Adapter Protocol v1 conformance peer.

This process is a deterministic test fixture, not a production server.  It
binds only to 127.0.0.1, keeps all state in memory, and implements the public
describe/register/health/start/events/cancel/result wire boundary.  It never
contacts a provider or an external network.
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import threading
from typing import Any, Mapping
from urllib.parse import urlparse


SCHEMA_VERSION = "1.0"
ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
OPERATIONS = {"describe", "register", "health", "start", "events", "cancel", "result"}


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def canonical(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def digest(value: Any) -> str:
    return "sha256:" + hashlib.sha256(canonical(value).encode("utf-8")).hexdigest()


def require_id(value: Any, field: str) -> str:
    if not isinstance(value, str) or not ID.fullmatch(value):
        raise ValueError(f"{field} is invalid")
    return value


def require_text(value: Any, field: str) -> str:
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise ValueError(f"{field} is invalid")
    return value


def require_time(value: Any, field: str) -> datetime:
    try:
        parsed = datetime.fromisoformat(require_text(value, field).replace("Z", "+00:00"))
    except (TypeError, ValueError) as error:
        raise ValueError(f"{field} is invalid") from error
    if parsed.tzinfo is None:
        raise ValueError(f"{field} must include timezone")
    return parsed.astimezone(timezone.utc)


def as_map(value: Any, field: str) -> dict[str, Any]:
    if not isinstance(value, Mapping):
        raise ValueError(f"{field} must be an object")
    return dict(value)


class ProtocolFailure(Exception):
    def __init__(self, code: str, message: str, status: int = 400,
                 retryable: bool = False):
        super().__init__(message)
        self.code = code
        self.message = message
        self.status = status
        self.retryable = retryable


class State:
    def __init__(self, secret: str):
        if not secret:
            raise ValueError("NEURON_LOOPBACK_SECRET is required")
        self.secret = secret
        self.lock = threading.RLock()
        self.executors: dict[str, dict[str, Any]] = {}
        self.runs: dict[tuple[str, str], dict[str, Any]] = {}
        self.commands: dict[tuple[str, str, str, str], tuple[str, dict[str, Any]]] = {}
        self.operation_counts: dict[str, int] = {}

    def count(self, operation: str) -> None:
        with self.lock:
            self.operation_counts[operation] = self.operation_counts.get(operation, 0) + 1


class LoopbackServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, address, handler, state: State):
        super().__init__(address, handler)
        self.state = state


class Handler(BaseHTTPRequestHandler):
    server_version = "NeuronLoopbackV1/1"

    @property
    def state(self) -> State:
        return self.server.state  # type: ignore[attr-defined]

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - stdlib API
        # Credentials and request bodies must never reach process logs.
        return

    def do_GET(self) -> None:  # noqa: N802 - stdlib handler API
        parsed = urlparse(self.path)
        if parsed.query or parsed.fragment:
            self._write_json(400, {"error": self._error("QUERY_NOT_ALLOWED", "query is not allowed", None)})
            return
        if parsed.path != "/__metrics":
            self._write_json(404, {"error": self._error("NOT_FOUND", "resource was not found", None)})
            return
        if not self._authorized():
            self._write_json(401, {"error": self._error("AUTH_FAILED", "session rejected", None)})
            return
        with self.state.lock:
            payload = {
                "registered": sorted(self.state.executors),
                "operations": dict(sorted(self.state.operation_counts.items())),
                "boundHost": "127.0.0.1",
            }
        self._write_json(200, payload)

    def do_POST(self) -> None:  # noqa: N802 - stdlib handler API
        parsed = urlparse(self.path)
        operation = parsed.path.strip("/")
        if parsed.query or parsed.fragment:
            self._write_json(400, {"error": self._error("QUERY_NOT_ALLOWED", "query is not allowed", None)})
            return
        if operation not in OPERATIONS:
            self._write_json(404, {"error": self._error("NOT_FOUND", "operation was not found", None)})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length < 1 or length > 2_000_000:
                raise ProtocolFailure("INVALID_BODY", "request body is invalid")
            raw = self.rfile.read(length)
            message = json.loads(raw.decode("utf-8"))
            message = as_map(message, "message")
            payload = as_map(message.get("payload"), "payload")
            request_id = require_id(payload.get("requestId"), "requestId")
            trace_id = require_id(payload.get("traceId"), "traceId")
            if message.get("schemaVersion") != SCHEMA_VERSION:
                raise ProtocolFailure("UNSUPPORTED_SCHEMA_VERSION", "only v1.0 is supported", 400)
            if message.get("messageType") != operation + ".request":
                raise ProtocolFailure("MESSAGE_TYPE_MISMATCH", "message type does not match operation", 400)
            if self.headers.get("X-Request-Id") != request_id or self.headers.get("X-Trace-Id") != trace_id:
                raise ProtocolFailure("CORRELATION_MISMATCH", "request correlation does not match headers", 400)
            if not self._authorized():
                self._write_json(401, {"error": self._error("AUTH_FAILED", "session rejected", self._safe_trace())})
                return
            self.state.count(operation)
            response_payload = self._dispatch(operation, payload, request_id, trace_id)
            self._write_envelope(200, operation + ".response", response_payload)
        except ProtocolFailure as failure:
            self._write_error(failure.status, failure.code, failure.message, self._safe_trace())
        except (UnicodeDecodeError, json.JSONDecodeError, ValueError, TypeError):
            self._write_error(400, "INVALID_REQUEST", "request violates the v1 contract", self._safe_trace())
        except Exception:
            # Do not expose implementation names, tracebacks, or request data.
            self._write_error(500, "LOOPBACK_FAILURE", "local conformance peer failed", self._safe_trace())

    def _dispatch(self, operation: str, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        if operation == "describe":
            return self._describe(payload, request_id, trace_id)
        if operation == "register":
            return self._register(payload, request_id, trace_id)
        if operation == "health":
            return self._health(payload, request_id, trace_id)
        if operation == "start":
            return self._start(payload, request_id, trace_id)
        if operation == "events":
            return self._events(payload, request_id, trace_id)
        if operation == "cancel":
            return self._cancel(payload, request_id, trace_id)
        if operation == "result":
            return self._result(payload, request_id, trace_id)
        raise ProtocolFailure("NOT_FOUND", "operation was not found", 404)

    def _describe(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        executor_id = require_id(payload.get("executorId"), "executorId")
        supported = payload.get("supportedVersions")
        if not isinstance(supported, list) or SCHEMA_VERSION not in supported:
            raise ProtocolFailure("UNSUPPORTED_SCHEMA_VERSION", "peer did not request v1.0", 400)
        descriptor = {key: value for key, value in payload.items()
                      if key not in {"requestId", "traceId", "requestedAt", "supportedVersions"}}
        descriptor["executorId"] = executor_id
        return {"requestId": request_id, "traceId": trace_id, "status": "ACCEPTED", **descriptor}

    def _register(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        executor_id = require_id(payload.get("executorId"), "executorId")
        require_text(payload.get("adapterType"), "adapterType")
        if payload.get("protocolVersion") != SCHEMA_VERSION:
            raise ProtocolFailure("UNSUPPORTED_SCHEMA_VERSION", "executor protocol is not v1.0", 409)
        capabilities = payload.get("capabilities")
        if not isinstance(capabilities, list):
            raise ProtocolFailure("INVALID_CAPABILITIES", "capability manifest is invalid", 400)
        with self.state.lock:
            previous = self.state.executors.get(executor_id)
            incoming = dict(payload)
            incoming.pop("requestId", None)
            incoming.pop("traceId", None)
            if previous is not None and previous["descriptorDigest"] != digest(incoming):
                raise ProtocolFailure("REGISTRATION_CONFLICT", "executor registration conflicts", 409)
            if previous is None:
                self.state.executors[executor_id] = {"descriptorDigest": digest(incoming), "descriptor": incoming}
        return {"requestId": request_id, "traceId": trace_id, "status": "ACCEPTED",
                "executorId": executor_id, "protocolVersion": SCHEMA_VERSION}

    def _health(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        executor_id = require_id(payload.get("executorId"), "executorId")
        self._registered(executor_id)
        observed = require_time(payload.get("observedAt"), "observedAt")
        state = require_text(payload.get("state"), "state")
        if state not in {"STARTING", "AVAILABLE", "DEGRADED", "OFFLINE", "QUARANTINED"}:
            raise ProtocolFailure("INVALID_HEALTH", "health state is invalid", 400)
        load = payload.get("load")
        if not isinstance(load, (int, float)) or not 0 <= float(load) <= 1:
            raise ProtocolFailure("INVALID_HEALTH", "health load is invalid", 400)
        return {"requestId": request_id, "traceId": trace_id, "status": "ACCEPTED",
                "executorId": executor_id, "state": state, "load": float(load),
                "observedAt": observed.isoformat().replace("+00:00", "Z")}

    def _start(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        organization_id = require_id(payload.get("organizationId"), "organizationId")
        executor_id = require_id(payload.get("executorId"), "executorId")
        run_id = require_id(payload.get("runId"), "runId")
        node_id = require_id(payload.get("nodeId"), "nodeId")
        idempotency_key = require_id(payload.get("idempotencyKey"), "idempotencyKey")
        self._registered(executor_id)
        self._validate_start_scope(payload, organization_id, executor_id, run_id, node_id)
        semantic = dict(payload)
        semantic.pop("requestId", None)
        semantic.pop("traceId", None)
        request_digest = digest(semantic)
        command_key = (organization_id, run_id, "start", idempotency_key)
        with self.state.lock:
            previous = self.state.commands.get(command_key)
            if previous is not None:
                if previous[0] != request_digest:
                    raise ProtocolFailure("IDEMPOTENCY_CONFLICT", "start key was reused with different content", 409)
                return self._contextualize(previous[1], request_id, trace_id)
            if (organization_id, run_id) in self.state.runs:
                raise ProtocolFailure("RUN_ALREADY_BOUND", "run is already bound to another start", 409)
            cancel_mode = run_id.endswith("-cancel") or payload.get("mode") == "cancel"
            run = {
                "organizationId": organization_id,
                "executorId": executor_id,
                "runId": run_id,
                "nodeId": node_id,
                "payload": dict(payload),
                "events": [],
                "status": "RUNNING" if cancel_mode else "SUCCEEDED",
                "result": None,
            }
            run["events"].append(self._event(run, 1, "STARTED", "RUNNING", "run started"))
            if not cancel_mode:
                run["events"].append(self._event(run, 2, "PROGRESS", "RUNNING", "deterministic progress"))
                run["events"].append(self._event(run, 3, "RESULT", "SUCCEEDED", "run completed"))
            run["result"] = self._result_payload(run, trace_id)
            self.state.runs[(organization_id, run_id)] = run
            response = {"requestId": request_id, "traceId": trace_id,
                        "idempotencyKey": idempotency_key, "runId": run_id,
                        "status": "ACCEPTED", "state": run["status"]}
            self.state.commands[command_key] = (request_digest, response)
            return response

    def _events(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        organization_id, executor_id, run_id = self._scope(payload)
        self._registered(executor_id)
        cursor = as_map(payload.get("cursor"), "cursor")
        sequence = cursor.get("sequence", 0)
        if not isinstance(sequence, int) or sequence < 0:
            raise ProtocolFailure("INVALID_CURSOR", "cursor sequence is invalid", 400)
        with self.state.lock:
            run = self.state.runs.get((organization_id, run_id))
            if run is None or run["executorId"] != executor_id:
                raise ProtocolFailure("NOT_FOUND", "run was not found", 404)
            fresh = [event for event in run["events"] if event["sequence"] > sequence]
            # Deliberate duplicate on the initial page; SDK eventId deduplication
            # must make the accepted page contain each event only once.
            visible = ([fresh[0]] + fresh) if sequence == 0 and fresh else fresh
            last = run["events"][-1]["sequence"] if run["events"] else sequence
        return {"requestId": request_id, "traceId": trace_id,
                "organizationId": organization_id, "executorId": executor_id,
                "runId": run_id, "events": visible,
                "nextCursor": {"sequence": last, "token": f"{run_id}:{last}"}}

    def _cancel(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        organization_id, executor_id, run_id = self._scope(payload)
        idempotency_key = require_id(payload.get("idempotencyKey"), "idempotencyKey")
        self._registered(executor_id)
        require_text(payload.get("reason"), "reason")
        require_time(payload.get("requestedAt"), "requestedAt")
        semantic = dict(payload)
        semantic.pop("requestId", None)
        semantic.pop("traceId", None)
        request_digest = digest(semantic)
        command_key = (organization_id, run_id, "cancel", idempotency_key)
        with self.state.lock:
            previous = self.state.commands.get(command_key)
            if previous is not None:
                if previous[0] != request_digest:
                    raise ProtocolFailure("IDEMPOTENCY_CONFLICT", "cancel key was reused with different content", 409)
                return self._contextualize(previous[1], request_id, trace_id)
            run = self.state.runs.get((organization_id, run_id))
            if run is None or run["executorId"] != executor_id:
                raise ProtocolFailure("NOT_FOUND", "run was not found", 404)
            if run["status"] == "RUNNING":
                run["events"].append(self._event(run, len(run["events"]) + 1, "CANCEL_REQUESTED", "CANCELLING", "cancel requested"))
                run["events"].append(self._event(run, len(run["events"]) + 1, "CANCEL_CONFIRMED", "CANCELLED", "cancel confirmed"))
                run["status"] = "CANCELLED"
                run["result"] = self._result_payload(run, trace_id)
                status = "CONFIRMED"
                confirmed = True
            else:
                status = "ALREADY_DONE"
                confirmed = False
            response = {"requestId": request_id, "traceId": trace_id, "idempotencyKey": idempotency_key,
                        "runId": run_id, "status": status, "confirmed": confirmed}
            self.state.commands[command_key] = (request_digest, response)
            return response

    def _result(self, payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        organization_id, executor_id, run_id = self._scope(payload)
        self._registered(executor_id)
        with self.state.lock:
            run = self.state.runs.get((organization_id, run_id))
            if run is None or run["executorId"] != executor_id:
                raise ProtocolFailure("NOT_FOUND", "run was not found", 404)
            result = dict(run["result"])
        result["requestId"] = request_id
        result["traceId"] = trace_id
        return result

    def _validate_start_scope(self, payload: Mapping[str, Any], organization_id: str,
                              executor_id: str, run_id: str, node_id: str) -> None:
        assignment = as_map(payload.get("assignment"), "assignment")
        lease = as_map(payload.get("lease"), "lease")
        resource = as_map(payload.get("resourceScope"), "resourceScope")
        if assignment.get("executorId") != executor_id:
            raise ProtocolFailure("SCOPE_MISMATCH", "assignment executor does not match", 403)
        if assignment.get("organizationId") not in {None, organization_id}:
            raise ProtocolFailure("SCOPE_MISMATCH", "assignment organization does not match", 403)
        if lease.get("runId") != run_id or lease.get("organizationId") not in {None, organization_id}:
            raise ProtocolFailure("SCOPE_MISMATCH", "lease scope does not match", 403)
        if lease.get("status") not in {None, "ACTIVE"}:
            raise ProtocolFailure("LEASE_INVALID", "lease is not active", 403)
        require_id(lease.get("leaseId"), "leaseId")
        if require_time(lease.get("expiresAt"), "expiresAt") <= datetime.now(timezone.utc):
            raise ProtocolFailure("LEASE_EXPIRED", "lease has expired", 403)
        if not resource.get("resourceSpaceId") or not resource.get("policySetId"):
            raise ProtocolFailure("RESOURCE_SCOPE_INVALID", "resource scope is incomplete", 403)
        agent_instance_id = require_id(payload.get("agentInstanceId"), "agentInstanceId")
        profile_id = require_id(payload.get("agentProfileId"), "agentProfileId")
        if not agent_instance_id or not profile_id or not node_id:
            raise ProtocolFailure("SCOPE_MISMATCH", "start identity is incomplete", 403)

    def _scope(self, payload: Mapping[str, Any]) -> tuple[str, str, str]:
        return (require_id(payload.get("organizationId"), "organizationId"),
                require_id(payload.get("executorId"), "executorId"),
                require_id(payload.get("runId"), "runId"))

    def _registered(self, executor_id: str) -> None:
        with self.state.lock:
            if executor_id not in self.state.executors:
                raise ProtocolFailure("EXECUTOR_NOT_REGISTERED", "executor is not registered", 403)

    def _event(self, run: Mapping[str, Any], sequence: int, kind: str, state: str, message: str) -> dict[str, Any]:
        event_id = "event-" + hashlib.sha256(
            f"{run['organizationId']}|{run['executorId']}|{run['runId']}|{sequence}".encode("utf-8")
        ).hexdigest()[:24]
        payload = {"kind": kind, "state": state, "message": message}
        return {
            "schemaVersion": SCHEMA_VERSION,
            "eventId": event_id,
            "type": "agent.adapter.event",
            "sequence": sequence,
            "timestamp": now_iso(),
            "traceId": "trace-event-" + event_id[6:18],
            "organizationId": run["organizationId"],
            "executorId": run["executorId"],
            "agentProfileId": run["payload"].get("agentProfileId"),
            "agentInstanceId": run["payload"].get("agentInstanceId"),
            "resourceSpaceId": run["payload"].get("resourceScope", {}).get("resourceSpaceId"),
            "runId": run["runId"],
            "nodeId": run["nodeId"],
            "state": state,
            "payload": payload,
        }

    def _result_payload(self, run: Mapping[str, Any], trace_id: str) -> dict[str, Any]:
        status = run["status"]
        seed = f"{run['organizationId']}|{run['executorId']}|{run['runId']}"
        artifact_id = "artifact-" + hashlib.sha256((seed + "|artifact").encode("utf-8")).hexdigest()[:24]
        evidence_id = "evidence-" + hashlib.sha256((seed + "|evidence").encode("utf-8")).hexdigest()[:24]
        content_digest = digest({"runId": run["runId"], "status": status})
        artifacts = [] if status == "CANCELLED" else [{
            "artifactId": artifact_id,
            "mediaType": "text/plain",
            "locationRef": "loopback://" + artifact_id,
            "contentDigest": content_digest,
            "size": 23,
        }]
        evidence = [] if status == "CANCELLED" else [{
            "evidenceId": evidence_id,
            "kind": "loopback-result",
            "digest": content_digest,
        }]
        return {
            "organizationId": run["organizationId"],
            "executorId": run["executorId"],
            "runId": run["runId"],
            "status": status,
            "summary": "deterministic loopback result" if status == "SUCCEEDED" else "cancelled by operator",
            "artifacts": artifacts,
            "evidence": evidence,
            "traceId": trace_id,
        }

    @staticmethod
    def _contextualize(payload: Mapping[str, Any], request_id: str, trace_id: str) -> dict[str, Any]:
        result = dict(payload)
        result["requestId"] = request_id
        result["traceId"] = trace_id
        return result

    def _authorized(self) -> bool:
        return self.headers.get("Authorization") == "Bearer " + self.state.secret

    def _safe_trace(self) -> str | None:
        value = self.headers.get("X-Trace-Id")
        if (isinstance(value, str) and ID.fullmatch(value)
                and value != self.state.secret and self.state.secret not in value):
            return value
        return None

    @staticmethod
    def _error(code: str, message: str, trace_id: str | None) -> dict[str, Any]:
        return {"code": code, "message": message, "retryable": False,
                "traceId": trace_id or "trace-loopback-error"}

    def _write_error(self, status: int, code: str, message: str, trace_id: str | None) -> None:
        self._write_json(status, {"error": self._error(code, message, trace_id)})

    def _write_envelope(self, status: int, message_type: str, payload: Mapping[str, Any]) -> None:
        self._write_json(status, {"schemaVersion": SCHEMA_VERSION, "messageType": message_type,
                                  "payload": dict(payload)})

    def _write_json(self, status: int, value: Mapping[str, Any]) -> None:
        encoded = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(encoded)
        except BrokenPipeError:
            return


def main() -> None:
    parser = argparse.ArgumentParser(description="loopback-only v1 conformance control plane")
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--ready-file", type=Path)
    args = parser.parse_args()
    server = LoopbackServer(("127.0.0.1", args.port), Handler,
                            State(__import__("os").environ.get("NEURON_LOOPBACK_SECRET", "")))
    port = server.server_address[1]
    ready = {"status": "READY", "host": "127.0.0.1", "port": port}
    if args.ready_file:
        args.ready_file.parent.mkdir(parents=True, exist_ok=True)
        args.ready_file.write_text(json.dumps(ready, sort_keys=True), encoding="utf-8")
    print(json.dumps(ready, sort_keys=True), flush=True)
    try:
        server.serve_forever(poll_interval=0.05)
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
