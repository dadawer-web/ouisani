"""Independent LangGraph worker for the real Neuron governed-action boundary.

This worker intentionally has no local Tool implementation.  Its graph emits
one canonical Action request to ``/api/v1/adapter/action`` and prints only a
redacted result summary.  The Java process owns authorization, the Action
Ledger and Evidence facts.
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from hashlib import sha256
import json
import os
import sys
from typing import Any

from examples.langgraph_adapter import (
    LangGraphExecutor,
    LangGraphToolBinding,
)
from neuron_executor_v1 import (
    Assignment,
    ActionRequest,
    Budget,
    CanonicalGovernanceContext,
    HttpCanonicalToolActionGateway,
    HttpTransport,
    Lease,
    RequestContext,
    ResourceScope,
    SecretRef,
    StartRequest,
)


ORG = "org-langgraph-process"
RUN = "run-langgraph-process"
NODE = "node-langgraph-process"
PROFILE = "profile-langgraph-process"
INSTANCE = "instance-langgraph-process-leaf"
PARENT = "instance-langgraph-process-parent"
DELEGATION = "delegation-langgraph-process"
POLICY = "decision-langgraph-process"
APPROVAL = "decision-langgraph-process"
ASSIGNMENT = "assignment-langgraph-process"
LEASE = "lease-langgraph-process"
SPACE = "space-langgraph-process"
POLICY_SET = "policy-langgraph-process"
WORKFLOW = "workflow-langgraph-process"
ACTION = "action-langgraph-process-read"
IDEMPOTENCY = "idem-langgraph-process-read"
TOOL = "langgraph.safe_action"
TARGET = "resource://langgraph-safe"
TRACE = "trace-action-" + RUN


class CapturingCanonicalGateway:
    """Test-process probe for the structured, non-sensitive host reason code."""

    def __init__(self, delegate: HttpCanonicalToolActionGateway):
        self._delegate = delegate
        self.last_payload: dict[str, Any] = {}

    def request_canonical(self, action, *, context, governance_context, start_request):
        response = self._delegate.request_canonical(
            action,
            context=context,
            governance_context=governance_context,
            start_request=start_request,
        )
        self.last_payload = dict(response.payload)
        return response


def _field(value: str) -> str:
    return f"{len(value)}:{value}"


def action_digest(trace_id: str, *, digest_override: str | None = None) -> str:
    canonical = "".join(_field(value) for value in (
        ORG, WORKFLOW, RUN, trace_id, INSTANCE, PARENT, DELEGATION, NODE,
        "1", TOOL, "read", TARGET, "{}",
    ))
    digest = "sha256:" + sha256(canonical.encode("utf-8")).hexdigest()
    return digest_override or digest


def _iso(value: datetime) -> str:
    return value.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def build_request(executor_id: str, requested_at: datetime) -> tuple[StartRequest, ActionRequest]:
    # LangGraph's governed node sends the action with the operation request
    # trace.  HttpTransport makes that RequestContext trace authoritative on
    # the wire, so the digest must bind to the same value.
    trace_id = TRACE
    expires_at = requested_at + timedelta(minutes=10)
    digest = action_digest(trace_id, digest_override=os.environ.get(
        "NEURON_LANGGRAPH_ACTION_DIGEST_OVERRIDE"))
    assignment = Assignment(
        ASSIGNMENT, ORG, PROFILE, "role-langgraph-process", executor_id, 1,
        _iso(requested_at - timedelta(minutes=1)), _iso(expires_at),
    )
    lease = Lease(
        LEASE, ASSIGNMENT, ORG, RUN, _iso(requested_at - timedelta(minutes=1)),
        _iso(expires_at), "ACTIVE",
    )
    capability = os.environ.get("NEURON_LANGGRAPH_CAPABILITY_OVERRIDE", TOOL)
    action = ActionRequest(ACTION, IDEMPOTENCY, capability, "read", digest, {})
    binding = LangGraphToolBinding.safe_action()
    binding_id = os.environ.get("NEURON_LANGGRAPH_BINDING_OVERRIDE", binding.binding_id)
    schema_digest = os.environ.get(
        "NEURON_LANGGRAPH_SCHEMA_DIGEST_OVERRIDE", binding.schema_digest)
    request = StartRequest(
        request_id="request-" + ACTION,
        idempotency_key="start-" + ACTION,
        organization_id=ORG,
        run_id=RUN,
        node_id=NODE,
        agent_profile_id=PROFILE,
        agent_instance_id=INSTANCE,
        executor_id=executor_id,
        assignment=assignment,
        lease=lease,
        budget=Budget(30_000, 2, 1_048_576),
        resource_scope=ResourceScope(SPACE, POLICY_SET, 1, frozenset({TOOL})),
        inputs={
            "taskType": "governed-tool",
            "toolAction": json.dumps(action.to_dict(), separators=(",", ":")),
            "parentAgentId": PARENT,
            "workflowId": WORKFLOW,
            "traceId": trace_id,
            "hostBindingId": binding_id,
            "toolSchemaDigest": schema_digest,
        },
        requested_at=_iso(requested_at),
        governance_context=CanonicalGovernanceContext(
            ACTION, digest, DELEGATION, POLICY, APPROVAL,
        ),
    )
    return request, action


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(json.dumps({"status": "ERROR", "code": "USAGE"}, sort_keys=True))
        return 2
    base_url, executor_id = argv[1], argv[2]
    secret = os.environ.get("NEURON_LOOPBACK_SECRET")
    requested_raw = os.environ.get("NEURON_LOOPBACK_REQUESTED_AT")
    if not secret or not requested_raw:
        print(json.dumps({"status": "ERROR", "code": "WORKER_CONTEXT_MISSING"}, sort_keys=True))
        return 2
    requested_at = datetime.fromisoformat(requested_raw.replace("Z", "+00:00"))
    transport = HttpTransport(
        base_url,
        secret_ref=SecretRef("loopback-session"),
        secret_resolver=lambda _ref: secret,
    )
    try:
        gateway = CapturingCanonicalGateway(HttpCanonicalToolActionGateway(transport))
        executor = LangGraphExecutor(
            executor_id, action_gateway=gateway,
            host_tool_binding=LangGraphToolBinding.safe_action(),
        )
        request, _action = build_request(executor_id, requested_at)
        result = executor.execute(request, lambda _kind, _message: None, lambda: False)
        output: dict[str, Any] = {
            "status": result.status.value,
            "summary": result.summary,
            "evidenceCount": len(result.evidence),
            "artifactCount": len(result.artifacts),
            "executor": executor_id,
        }
        reason_code = gateway.last_payload.get("reasonCode")
        if isinstance(reason_code, str) and reason_code:
            output["reasonCode"] = reason_code
        elif result.status.value == "REJECTED" and result.summary:
            # A fixed-binding validation can reject inside the adapter before
            # the HTTP gateway is called. Preserve only the stable reason code
            # for the conformance parent; never expose exception text.
            output["reasonCode"] = result.summary
        print(json.dumps(output, sort_keys=True, separators=(",", ":")))
        return 0
    except Exception:
        # Do not echo exception text: it may contain a transport credential or
        # request material.  The parent process has the server log for detail.
        print(json.dumps({"status": "ERROR", "code": "WORKER_FAILED"}, sort_keys=True))
        return 1
    finally:
        transport.close()


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
