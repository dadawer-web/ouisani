"""Deterministic protocol fixtures shared by the SDK tests."""

from neuron_executor_v1 import (
    Assignment,
    Budget,
    Capability,
    CancelRequest,
    ExecutorDescription,
    GovernanceDeclaration,
    GovernanceLevel,
    Lease,
    ResourceScope,
    SCHEMA_VERSION,
    StartRequest,
)


NOW = "2026-08-29T00:00:00Z"
LATER = "2026-08-29T00:00:01Z"
EXPIRED = "2026-08-29T02:00:00Z"


def description(executor_id: str = "executor-test") -> ExecutorDescription:
    return ExecutorDescription(
        executor_id=executor_id,
        adapter_type="python-test",
        protocol_version=SCHEMA_VERSION,
        capabilities=(Capability(
            "text.process", "structured text", SCHEMA_VERSION,
            frozenset({"process"}), GovernanceLevel.MANAGED),),
        flags=frozenset({"EVENTS", "CANCEL"}),
        governance=GovernanceDeclaration(GovernanceLevel.MANAGED),
    )


def start_request(
    *,
    run_id: str = "run-test",
    request_id: str = "request-start",
    idempotency_key: str = "start-key",
    executor_id: str = "executor-test",
    requested_at: str = NOW,
    expires_at: str = "2026-08-29T01:00:00Z",
    text: str = "hello   world",
) -> StartRequest:
    assignment = Assignment(
        "assignment-test", "org-test", "profile-test", "role-test", executor_id,
        1, "2026-08-29T00:00:00Z",
    )
    lease = Lease(
        "lease-test", assignment.assignment_id, "org-test", run_id,
        "2026-08-29T00:00:00Z", expires_at,
    )
    return StartRequest(
        request_id=request_id,
        idempotency_key=idempotency_key,
        organization_id="org-test",
        run_id=run_id,
        node_id="node-test",
        agent_profile_id="profile-test",
        agent_instance_id="instance-test-" + run_id,
        executor_id=executor_id,
        assignment=assignment,
        lease=lease,
        budget=Budget(30_000, 1, 1_048_576),
        resource_scope=ResourceScope(
            "space-test", "policy-test", 1, frozenset({"resource.read"})),
        inputs={"text": text},
        requested_at=requested_at,
    )


def cancel_request(
    *,
    run_id: str = "run-test",
    request_id: str = "request-cancel",
    idempotency_key: str = "cancel-key",
    executor_id: str = "executor-test",
) -> CancelRequest:
    return CancelRequest(
        request_id=request_id,
        idempotency_key=idempotency_key,
        organization_id="org-test",
        executor_id=executor_id,
        run_id=run_id,
        reason="operator_requested",
        requested_at=LATER,
    )


def event_dict(
    *,
    sequence: int = 1,
    event_id: str = "event-test-1",
    organization_id: str = "org-test",
    executor_id: str = "executor-test",
    run_id: str = "run-test",
) -> dict:
    return {
        "schemaVersion": SCHEMA_VERSION,
        "eventId": event_id,
        "type": "agent.adapter.event",
        "sequence": sequence,
        "timestamp": NOW,
        "traceId": "trace-test",
        "organizationId": organization_id,
        "executorId": executor_id,
        "agentProfileId": "profile-test",
        "agentInstanceId": "instance-test-" + run_id,
        "resourceSpaceId": "space-test",
        "runId": run_id,
        "nodeId": "node-test",
        "payload": {
            "kind": "PROGRESS",
            "state": "RUNNING",
            "message": "progress",
        },
    }
