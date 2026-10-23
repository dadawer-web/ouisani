"""P4-07 onboarding diagnostics for an Agent Adapter v1 endpoint.

Default mode is an in-process loopback Fake Control Plane.  Live mode uses an
operator-provided URL and an environment-backed credential; the credential is
never accepted as a command-line value, placed in a URL, or printed.
"""

from __future__ import annotations

import argparse
import json
import os
import secrets
import sys
from typing import Any, Callable
from urllib.request import Request, urlopen

from neuron_executor_v1 import (
    Assignment,
    Budget,
    CancelRequest,
    ExecutorClient,
    ExecutorDescription,
    HealthReport,
    HttpTransport,
    Lease,
    RequestContext,
    ResourceScope,
    SCHEMA_VERSION,
    SecretRef,
    StartRequest,
    StructuredTextExecutor,
    WireMessage,
)
from neuron_executor_v1.errors import AuthenticationError

from .fake_control_plane import FakeControlPlane


def _start_request(run_id: str, *, request_suffix: str = "start") -> StartRequest:
    assignment = Assignment(
        "assignment-quickstart", "org-quickstart", "profile-quickstart", "role-text",
        "python-quickstart-executor", 0, "2026-01-01T00:00:00Z", "2026-01-01T01:00:00Z",
    )
    return StartRequest(
        request_id=f"request-{request_suffix}-{run_id}", idempotency_key=f"key-{request_suffix}-{run_id}",
        organization_id="org-quickstart", run_id=run_id, node_id="node-text",
        agent_profile_id="profile-quickstart", agent_instance_id=f"instance-{run_id}",
        executor_id="python-quickstart-executor", assignment=assignment,
        lease=Lease(f"lease-{run_id}", assignment.assignment_id, "org-quickstart", run_id,
                    "2026-01-01T00:00:00Z", "2026-01-01T01:00:00Z"),
        budget=Budget(60_000, 1, 1_048_576),
        resource_scope=ResourceScope("space-quickstart", "policy-quickstart", 1,
                                     frozenset({"resource.read"})),
        inputs={"text": "hello   from   the   v1   quickstart"},
        requested_at="2026-01-01T00:00:01Z",
    )


def _check_schema(base_url: str, token: str) -> dict[str, Any]:
    request = Request(base_url.rsplit("/api/v1/adapter", 1)[0] + "/schema",
                      headers={"Accept": "application/json", "Authorization": "Bearer " + token})
    with urlopen(request, timeout=3) as response:
        value = json.loads(response.read().decode("utf-8"))
    if value.get("schemaVersion") != SCHEMA_VERSION:
        raise RuntimeError("schema version mismatch")
    if "start" not in value.get("operations", []):
        raise RuntimeError("start operation is missing from schema discovery")
    return {"schemaVersion": value["schemaVersion"], "operations": len(value["operations"])}


def _check_auth(base_url: str, description: ExecutorDescription) -> dict[str, Any]:
    wrong = secrets.token_urlsafe(18)
    transport = HttpTransport(base_url, secret_ref=SecretRef("diagnostic-auth"),
                              secret_resolver=lambda _: wrong, total_timeout=3)
    try:
        transport.request("describe", description.to_payload(), timeout=2,
                          context=RequestContext("request-auth-check", "trace-auth-check"))
    except AuthenticationError as error:
        return {"rejected": True, "code": error.code}
    finally:
        transport.close()
    raise RuntimeError("invalid credential was accepted")


def run_diagnostics(base_url: str, token: str, *, json_output: bool = False) -> int:
    description = StructuredTextExecutor("python-quickstart-executor").describe()
    checks: list[dict[str, Any]] = []

    def run(name: str, operation: Callable[[], Any]) -> None:
        try:
            details = operation()
            checks.append({"name": name, "status": "PASS", "details": details or {}})
        except Exception as error:  # diagnostics must report the check, not a secret
            checks.append({"name": name, "status": "FAIL", "code": getattr(error, "code", "CHECK_FAILED"),
                           "message": str(error)[:240]})

    transport = HttpTransport(base_url, secret_ref=SecretRef("diagnostic-auth"),
                              secret_resolver=lambda _: token, total_timeout=5)
    try:
        with ExecutorClient(transport) as client:
            run("handshake", lambda: {
                "describe": client.describe(description).payload.get("protocolVersion"),
                "register": client.register(description).payload.get("status"),
            })
            run("schema", lambda: _check_schema(base_url, token))
            run("auth", lambda: _check_auth(base_url, description))
            run("heartbeat", lambda: {
                "state": client.heartbeat(description_health()).payload.get("state"),
            })

            completed = _start_request("run-diagnostic-complete")
            run("cursor", lambda: _cursor_check(client, completed))

            cancelled = _start_request("run-diagnostic-cancel", request_suffix="cancel")
            run("cancel", lambda: _cancel_check(client, cancelled))

            run("action-gate", lambda: _action_gate_check(transport))
    finally:
        # ExecutorClient.close also closes the transport; this is safe for a
        # failed handshake where __enter__ was not reached.
        transport.close()

    result = {"protocolVersion": SCHEMA_VERSION, "baseUrl": base_url, "checks": checks,
              "status": "PASS" if all(item["status"] == "PASS" for item in checks) else "FAIL"}
    if json_output:
        print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    else:
        print(f"Agent Adapter v{SCHEMA_VERSION} diagnostics: {result['status']}")
        for item in checks:
            suffix = "" if item["status"] == "PASS" else f" ({item.get('code')}: {item.get('message')})"
            print(f"  {item['status']:<4} {item['name']}{suffix}")
        print("  credential: header-only, value omitted")
    return 0 if result["status"] == "PASS" else 1


def description_health() -> HealthReport:
    """Return a deterministic heartbeat for the offline sandbox."""
    return HealthReport("AVAILABLE", 0.0, "2026-01-01T00:00:02Z", "diagnostic heartbeat")


def _cursor_check(client: ExecutorClient, request: StartRequest) -> dict[str, Any]:
    client.start(request)
    result = client.result(organization_id=request.organization_id,
                           executor_id=request.executor_id, run_id=request.run_id)
    artifact_count = len(result.payload.get("artifacts", []))
    page = client.events(organization_id=request.organization_id, executor_id=request.executor_id,
                         run_id=request.run_id)
    resumed = client.events(organization_id=request.organization_id, executor_id=request.executor_id,
                            run_id=request.run_id, cursor=page.next_cursor)
    if artifact_count != 1 or not page.events or resumed.events:
        raise RuntimeError("cursor or Artifact result did not round-trip")
    return {"events": len(page.events), "nextSequence": page.next_cursor.sequence,
            "artifactCount": artifact_count, "resumedEvents": len(resumed.events)}


def _cancel_check(client: ExecutorClient, request: StartRequest) -> dict[str, Any]:
    client.start(request)
    value = CancelRequest(
        f"request-cancel-{request.run_id}", f"key-cancel-{request.run_id}", request.organization_id,
        request.executor_id, request.run_id, "operator requested cancellation", "2026-01-01T00:00:02Z",
    )
    response = client.cancel(value)
    if response.payload.get("status") != "CONFIRMED":
        raise RuntimeError("cancel was not confirmed")
    return {"status": response.payload.get("status"), "confirmed": response.payload.get("confirmed")}


def _action_gate_check(transport: HttpTransport) -> dict[str, Any]:
    response = transport.request("action", {"runId": "run-action-gate"}, timeout=2,
                                 context=RequestContext("request-action-gate", "trace-action-gate"))
    message = WireMessage.from_dict(response, expected_type="action.response")
    if message.payload.get("status") != "REJECTED" or message.payload.get("sideEffect") != "NOT_EXECUTED":
        raise RuntimeError("fake action boundary did not fail closed")
    return {"status": message.payload["status"], "sideEffect": message.payload["sideEffect"],
            "code": message.payload["error"]["code"]}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Diagnose a Neuron Agent Adapter v1 endpoint")
    parser.add_argument("--mode", choices=("fake", "live"), default="fake")
    parser.add_argument("--base-url", help="live adapter operation base URL; never include a query")
    parser.add_argument("--token-env", default="NEURON_ADAPTER_TOKEN",
                        help="environment variable containing the live session credential")
    parser.add_argument("--json", action="store_true", help="emit a machine-readable report")
    args = parser.parse_args(argv)

    if args.mode == "fake":
        with FakeControlPlane() as server:
            return run_diagnostics(server.url, server.token, json_output=args.json)
    if not args.base_url:
        parser.error("--base-url is required in live mode")
    token = os.environ.get(args.token_env)
    if not token:
        parser.error(f"live mode requires a non-empty credential in ${args.token_env}")
    return run_diagnostics(args.base_url.rstrip("/"), token, json_output=args.json)


if __name__ == "__main__":
    sys.exit(main())
