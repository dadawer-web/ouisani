"""Deterministic non-code-generation Executor example."""

from __future__ import annotations

import json

from neuron_executor_v1 import (
    Assignment,
    Budget,
    CancelRequest,
    ExecutorClient,
    ExecutorRuntime,
    FakeTransport,
    Lease,
    ResourceScope,
    SCHEMA_VERSION,
    StartRequest,
    StructuredTextExecutor,
)


def start_request(run_id: str, text: str) -> StartRequest:
    assignment = Assignment(
        "assignment-example", "org-example", "profile-example", "role-example",
        "example-text-executor", 1, "2026-01-01T00:00:00Z",
    )
    return StartRequest(
        request_id="request-start-" + run_id,
        idempotency_key="start-" + run_id,
        organization_id="org-example",
        run_id=run_id,
        node_id="node-example",
        agent_profile_id="profile-example",
        agent_instance_id="instance-" + run_id,
        executor_id="example-text-executor",
        assignment=assignment,
        lease=Lease("lease-" + run_id, assignment.assignment_id, "org-example", run_id,
                    "2026-01-01T00:00:00Z", "2026-01-01T01:00:00Z"),
        budget=Budget(30_000, 1, 1_048_576),
        resource_scope=ResourceScope("space-example", "policy-example", 1,
                                     frozenset({"resource.read"})),
        inputs={"text": text},
        requested_at="2026-01-01T00:00:01Z",
    )


def main() -> None:
    executor = StructuredTextExecutor("example-text-executor")
    runtime = ExecutorRuntime(executor)
    transport = FakeTransport()
    with ExecutorClient(transport) as client:
        print(json.dumps(client.register(executor.describe()).to_dict(), sort_keys=True))
        print(json.dumps(client.heartbeat(executor.health("2026-01-01T00:00:00Z")).to_dict(), sort_keys=True))

        successful = start_request("run-example", "hello   structured   world")
        runtime.start(successful)
        result = runtime.execute(successful.run_id)
        print(json.dumps(result.to_dict(), sort_keys=True))
        print("artifact:", result.payload["artifacts"][0]["artifactId"])

        cancelled = start_request("run-cancelled", "this run is cancelled")
        runtime.start(cancelled)
        cancel = CancelRequest(
            "request-cancel-run-cancelled", "cancel-run-cancelled", "org-example",
            "example-text-executor", cancelled.run_id, "operator_requested",
            "2026-01-01T00:00:02Z",
        )
        print(json.dumps(runtime.cancel(cancel).to_dict(), sort_keys=True))
        print("protocol:", SCHEMA_VERSION)


if __name__ == "__main__":
    main()
