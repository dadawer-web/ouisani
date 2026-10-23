"""Independent Python SDK v1 worker for the loopback conformance test."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
import json
import os
import sys

from neuron_executor_v1 import (
    Assignment,
    Budget,
    Capability,
    CancelRequest,
    ExecutorClient,
    ExecutorDescription,
    GovernanceDeclaration,
    GovernanceLevel,
    HealthReport,
    HealthState,
    HttpTransport,
    Lease,
    ResourceScope,
    SCHEMA_VERSION,
    SecretRef,
    StartRequest,
    UnsupportedCapabilityError,
)


def iso(point: datetime) -> str:
    return point.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def worker_time() -> datetime:
    """Use a caller-supplied instant when a test needs a replay-identical request."""
    supplied = os.environ.get("NEURON_LOOPBACK_REQUESTED_AT")
    if supplied:
        point = datetime.fromisoformat(supplied.replace("Z", "+00:00"))
        if point.tzinfo is None:
            point = point.replace(tzinfo=timezone.utc)
        return point.astimezone(timezone.utc)
    return datetime.now(timezone.utc)


def make_start(run_id: str, executor_id: str, now: datetime, *, cancel_mode: bool) -> StartRequest:
    assignment = Assignment(
        assignment_id="assignment-python-" + ("cancel" if cancel_mode else "success"),
        organization_id="org-loopback",
        agent_profile_id="profile-python",
        role_id="role-text",
        executor_id=executor_id,
        priority=1,
        valid_from=iso(now - timedelta(seconds=60)),
        valid_until=iso(now + timedelta(minutes=10)),
    )
    lease = Lease(
        lease_id="lease-python-" + ("cancel" if cancel_mode else "success"),
        assignment_id=assignment.assignment_id,
        organization_id="org-loopback",
        run_id=run_id,
        issued_at=iso(now - timedelta(seconds=30)),
        expires_at=iso(now + timedelta(minutes=10)),
    )
    return StartRequest(
        request_id="request-start-python-" + ("cancel" if cancel_mode else "success"),
        idempotency_key="start-key-python-" + ("cancel" if cancel_mode else "success"),
        organization_id="org-loopback",
        run_id=run_id,
        node_id="node-python",
        agent_profile_id="profile-python",
        agent_instance_id="instance-python-" + ("cancel" if cancel_mode else "success"),
        executor_id=executor_id,
        assignment=assignment,
        lease=lease,
        budget=Budget(30_000, 2, 1_048_576),
        resource_scope=ResourceScope("space-loopback", "policy-loopback", 1, frozenset({"resource.read"})),
        inputs={"text": "cancel me" if cancel_mode else "hello"},
        requested_at=iso(now),
    )


def main() -> None:
    if len(sys.argv) != 3:
        raise SystemExit("usage: process_worker.py <base-url> <executor-id>")
    base_url, executor_id = sys.argv[1:]
    secret = os.environ.get("NEURON_LOOPBACK_SECRET")
    if not secret:
        raise SystemExit("NEURON_LOOPBACK_SECRET is required")
    transport = HttpTransport(
        base_url,
        secret_ref=SecretRef("loopback-session"),
        secret_resolver=lambda _ref: secret,
        connect_timeout=2.0,
        read_timeout=5.0,
        total_timeout=8.0,
    )
    description = ExecutorDescription(
        executor_id=executor_id,
        adapter_type="python-loopback",
        protocol_version=SCHEMA_VERSION,
        capabilities=(Capability("text.process", "structured text", SCHEMA_VERSION,
                                  frozenset({"process"}), GovernanceLevel.MANAGED),),
        flags=frozenset({"EVENTS", "CANCEL"}),
        governance=GovernanceDeclaration(GovernanceLevel.MANAGED),
        max_concurrent_runs=4,
        max_event_batch=64,
        max_budget_millis=300_000,
    )
    with ExecutorClient(transport) as client:
        client.describe(description)
        client.register(description)
        client.heartbeat(HealthReport(HealthState.AVAILABLE, 0.0, iso(datetime.now(timezone.utc)), "loopback ready"))
        checkpoint_unsupported = False
        try:
            client.checkpoint({})
        except UnsupportedCapabilityError as error:
            checkpoint_unsupported = error.code == "UNSUPPORTED_CAPABILITY"
        if not checkpoint_unsupported:
            raise RuntimeError("checkpoint must be capability-gated")

        now = worker_time()
        success = make_start("run-python-success", executor_id, now, cancel_mode=False)
        first_start = client.start(success)
        replayed_start = client.start(success)
        first_events = client.events(organization_id=success.organization_id, executor_id=executor_id,
                                     run_id=success.run_id)
        replayed_events = client.events(organization_id=success.organization_id, executor_id=executor_id,
                                        run_id=success.run_id, cursor=first_events.next_cursor)
        success_result = client.result(organization_id=success.organization_id, executor_id=executor_id,
                                       run_id=success.run_id)

        cancel_context = make_start("run-python-cancel", executor_id, now, cancel_mode=True)
        client.start(cancel_context)
        cancellation = CancelRequest(
            request_id="request-cancel-python",
            idempotency_key="cancel-key-python",
            organization_id=cancel_context.organization_id,
            executor_id=executor_id,
            run_id=cancel_context.run_id,
            reason="operator_requested",
            requested_at=iso(now),
        )
        cancel = client.cancel(cancellation)
        cancel_replay = client.cancel(cancellation)
        cancel_events = client.events(organization_id=cancel_context.organization_id, executor_id=executor_id,
                                      run_id=cancel_context.run_id)
        cancel_result = client.result(organization_id=cancel_context.organization_id, executor_id=executor_id,
                                      run_id=cancel_context.run_id)

        print(json.dumps({
            "executor": executor_id,
            "described": True,
            "registered": True,
            "health": "AVAILABLE",
            "checkpointUnsupported": checkpoint_unsupported,
            "startReplayStable": first_start.to_dict() == replayed_start.to_dict(),
            "successEvents": len(first_events.events),
            "replayEvents": len(replayed_events.events),
            "result": success_result.payload.get("status"),
            "cancel": cancel.payload.get("status"),
            "cancelReplayStable": cancel.to_dict() == cancel_replay.to_dict(),
            "cancelEvents": len(cancel_events.events),
            "cancelResult": cancel_result.payload.get("status"),
        }, sort_keys=True), flush=True)


if __name__ == "__main__":
    main()
