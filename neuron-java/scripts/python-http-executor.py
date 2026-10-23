#!/usr/bin/env python3
"""Independent loopback HTTP Executor used by the Local Alpha evidence run.

This is a real separate process, not a Java test double.  It implements the
Preview HTTP contract over 127.0.0.1 and performs one local temporary-file
write only when Neuron asks for the terminal result.  It never logs the
credential or request bodies.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse


def digest(data: bytes) -> str:
    return "sha256:" + hashlib.sha256(data).hexdigest()


class ExecutorState:
    def __init__(self, root: Path, executor_id: str, capability_id: str,
                 operation: str, secret: str) -> None:
        self.root = root
        self.executor_id = executor_id
        self.capability_id = capability_id
        self.operation = operation
        self.secret = secret
        self.runs: dict[str, dict] = {}
        self.lock = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    server_version = "NeuronPythonExecutor/1.0"

    @property
    def state(self) -> ExecutorState:
        return self.server.executor_state  # type: ignore[attr-defined]

    def log_message(self, _format: str, *_args: object) -> None:
        # Never write headers, credentials, query strings, or request bodies.
        return

    def send_json(self, status: int, value: dict | list) -> None:
        payload = json.dumps(value, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def authorized(self) -> bool:
        return self.headers.get("Authorization") == "Bearer " + self.state.secret

    def read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length else b"{}"
        value = json.loads(raw.decode("utf-8"))
        if not isinstance(value, dict):
            raise ValueError("object required")
        return value

    def do_GET(self) -> None:  # noqa: N802 - stdlib protocol name
        if not self.authorized():
            self.send_json(401, {"error": {"code": "unauthorized", "message": "denied"}})
            return
        path = urlparse(self.path).path
        if path == "/describe":
            self.send_json(200, {
                "schemaVersion": "1.0",
                "executorId": self.state.executor_id,
                "adapterType": "http-agent",
                "protocolVersion": "1.0",
                "capabilities": [{
                    "capabilityId": self.state.capability_id,
                    "name": "independent python executor",
                    "schemaVersion": "1.0",
                    "operations": [self.state.operation, "events", "result", "cancel"],
                    "minimumGovernance": "MANAGED",
                }],
                "governanceLevel": "MANAGED",
                "capabilityFlags": ["EVENTS", "CANCEL", "IDEMPOTENT_START"],
            })
            return
        if path == "/health":
            self.send_json(200, {
                "schemaVersion": "1.0",
                "executorId": self.state.executor_id,
                "state": "AVAILABLE",
                "load": 0.0,
            })
            return
        parts = path.strip("/").split("/")
        if len(parts) == 3 and parts[0] == "runs" and parts[2] == "events":
            self.events(parts[1])
            return
        if len(parts) == 3 and parts[0] == "runs" and parts[2] == "result":
            self.result(parts[1])
            return
        self.send_json(404, {"error": {"code": "not_found", "message": "not found"}})

    def do_POST(self) -> None:  # noqa: N802 - stdlib protocol name
        if not self.authorized():
            self.send_json(401, {"error": {"code": "unauthorized", "message": "denied"}})
            return
        path = urlparse(self.path).path
        try:
            if path == "/runs":
                self.start(self.read_json())
                return
            parts = path.strip("/").split("/")
            if len(parts) == 3 and parts[0] == "runs" and parts[2] == "cancel":
                self.cancel(parts[1], self.read_json())
                return
        except (ValueError, KeyError, json.JSONDecodeError):
            self.send_json(400, {"error": {"code": "invalid_request", "message": "request rejected"}})
            return
        self.send_json(404, {"error": {"code": "not_found", "message": "not found"}})

    def start(self, body: dict) -> None:
        supplied_executor_id = body.get("executorId")
        if supplied_executor_id is not None and str(supplied_executor_id) != self.state.executor_id:
            self.send_json(403, {"error": {"code": "executor_identity_mismatch", "message": "request rejected"}})
            return
        run_id = str(body["runId"])
        with self.state.lock:
            previous = self.state.runs.get(run_id)
            if previous is not None:
                if previous["idempotencyKey"] == body.get("idempotencyKey"):
                    self.send_json(202, previous["start"])
                else:
                    self.send_json(409, {"error": {"code": "start_idempotency_conflict", "message": "conflict"}})
                return
            record = {
                "runId": run_id,
                "organizationId": str(body["organizationId"]),
                "agentProfileId": str(body["agentProfileId"]),
                "agentInstanceId": str(body["agentInstanceId"]),
                "nodeId": str(body["nodeId"]),
                "leaseId": str(body["leaseId"]),
                "resourceSpaceId": str(body["resourceSpaceId"]),
                "policySetId": str(body["policySetId"]),
                "idempotencyKey": str(body["idempotencyKey"]),
                "eventId": "python-event-" + run_id,
                "actionId": "python-action-" + run_id,
                "actionKey": "python-action-key-" + run_id,
                "actionDigest": digest(("python-action:" + run_id).encode("utf-8")),
                "resultCalls": 0,
                "cancelled": False,
            }
            record["start"] = {
                "schemaVersion": "1.0",
                "status": "ACCEPTED",
                "executorId": self.state.executor_id,
                "nodeId": record["nodeId"],
                "leaseId": record["leaseId"],
                "runId": run_id,
                "state": "STARTING",
            }
            self.state.runs[run_id] = record
        self.send_json(202, record["start"])

    def events(self, run_id: str) -> None:
        with self.state.lock:
            record = self.state.runs.get(run_id)
            if record is None:
                self.send_json(404, {"error": {"code": "run_not_found", "message": "run not found"}})
                return
            event = {
                "schemaVersion": "1.0",
                "eventId": record["eventId"],
                "type": "AGENT_INSTANCE_PROGRESS",
                "sequence": 1,
                "timestamp": "2026-08-24T00:00:00Z",
                "traceId": "trace-python-" + run_id,
                "executorId": self.state.executor_id,
                "runId": run_id,
                "nodeId": record["nodeId"],
                "leaseId": record["leaseId"],
                "state": "RUNNING",
                "message": "python executor action pending",
                "organizationId": record["organizationId"],
                "agentProfileId": record["agentProfileId"],
                "agentInstanceId": record["agentInstanceId"],
                "resourceSpaceId": record["resourceSpaceId"],
                "policySetId": record["policySetId"],
                "actionRequest": {
                    "actionId": record["actionId"],
                    "idempotencyKey": record["actionKey"],
                    "capabilityId": self.state.capability_id,
                    "operation": self.state.operation,
                    "actionDigest": record["actionDigest"],
                    "inputSummary": {"path": "approved-by-python.txt", "readOnly": "false"},
                },
                "payload": {"kind": "agent.action_requested", "fields": {"executor": "python"}},
            }
        self.send_json(200, [event])

    def result(self, run_id: str) -> None:
        with self.state.lock:
            record = self.state.runs.get(run_id)
            if record is None:
                self.send_json(404, {"error": {"code": "run_not_found", "message": "run not found"}})
                return
            if record["cancelled"]:
                self.send_json(200, {
                    "schemaVersion": "1.0", "executorId": self.state.executor_id,
                    "nodeId": record["nodeId"], "runId": run_id, "leaseId": record["leaseId"],
                    "status": "CANCELLED", "summary": "cancelled", "artifacts": [], "evidence": [],
                })
                return
            record["resultCalls"] += 1
            target = self.state.root / ("approved-by-python-" + run_id + ".txt")
            (self.state.root / ("result-calls-" + run_id + ".txt")).write_text(
                str(record["resultCalls"]), encoding="utf-8")
            content = ("python executor approved result for " + run_id + "\n").encode("utf-8")
            if not target.exists():
                target.write_bytes(content)
            self.send_json(200, {
                "schemaVersion": "1.0", "executorId": self.state.executor_id,
                "nodeId": record["nodeId"], "runId": run_id, "leaseId": record["leaseId"],
                "status": "SUCCEEDED", "summary": "independent python result",
                "usage": {"inputTokens": 11, "outputTokens": 7, "cost": "0.0025", "currency": "USD"},
                "budget": {"usedActions": 1, "actionLimit": 3, "currency": "actions"},
                "artifacts": [{
                    "artifactId": "python-artifact-" + run_id,
                    "mediaType": "text/plain", "locationRef": str(target),
                    "contentDigest": digest(content),
                    # Legacy aliases remain for Preview clients during the
                    # compatibility window; the canonical names above are the
                    # ones new clients must consume.
                    "kind": "text", "locator": str(target), "digest": digest(content),
                    "size": len(content),
                }],
                "evidence": [],
            })

    def cancel(self, run_id: str, _body: dict) -> None:
        with self.state.lock:
            record = self.state.runs.get(run_id)
            if record is None:
                self.send_json(404, {"error": {"code": "run_not_found", "message": "run not found"}})
                return
            record["cancelled"] = True
            self.send_json(200, {
                "schemaVersion": "1.0", "status": "CONFIRMED", "confirmed": True,
                "executorId": self.state.executor_id, "nodeId": record["nodeId"],
                "runId": run_id, "leaseId": record["leaseId"],
            })


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--root", required=True)
    parser.add_argument("--secret")
    parser.add_argument("--token", help=argparse.SUPPRESS)
    parser.add_argument("--executor-id", default="executor-python-p1-13")
    parser.add_argument("--capability-id", default="cap-write-p1-13")
    parser.add_argument("--operation", default="write")
    args = parser.parse_args()
    secret = args.secret or args.token
    if not secret:
        parser.error("--secret is required")
    root = Path(args.root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    state = ExecutorState(root, args.executor_id, args.capability_id, args.operation, secret)
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    server.executor_state = state  # type: ignore[attr-defined]
    print(json.dumps({"status": "READY", "port": server.server_address[1],
                      "executorId": args.executor_id}), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
