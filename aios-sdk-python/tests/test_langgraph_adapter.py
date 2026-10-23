"""Offline tests for the optional third-party LangGraph Adapter."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
import json
from threading import Thread
from time import sleep
import unittest

from examples.langgraph_adapter import (
    LangGraphExecutor,
    LangGraphToolBinding,
    langgraph_version,
)
from neuron_executor_v1 import (
    Assignment,
    Budget,
    CanonicalGovernanceContext,
    ExecutorRuntime,
    Lease,
    ResourceScope,
    RunState,
    StartRequest,
    WireMessage,
)
from neuron_executor_v1.errors import UnsupportedCapabilityError


NOW = datetime(2026, 9, 5, 12, 0, tzinfo=timezone.utc)


def iso(value: datetime) -> str:
    return value.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def start_request(run_id: str, *, task_type: str, inputs: dict[str, str],
                  executor_id: str = "executor-langgraph",
                  requested_at: datetime = NOW,
                  expires_at: datetime | None = None) -> StartRequest:
    assignment = Assignment(
        "assignment-" + run_id, "org-langgraph", "profile-langgraph", "role-worker",
        executor_id, 1, iso(requested_at - timedelta(minutes=1)),
        iso(requested_at + timedelta(minutes=10)),
    )
    lease = Lease(
        "lease-" + run_id, assignment.assignment_id, "org-langgraph", run_id,
        iso(requested_at - timedelta(minutes=1)),
        iso(expires_at or requested_at + timedelta(minutes=10)),
    )
    return StartRequest(
        request_id="request-" + run_id,
        idempotency_key="start-" + run_id,
        organization_id="org-langgraph",
        run_id=run_id,
        node_id="node-" + run_id,
        agent_profile_id="profile-langgraph",
        agent_instance_id="instance-" + run_id,
        executor_id=executor_id,
        assignment=assignment,
        lease=lease,
        budget=Budget(30_000, 4, 1_048_576),
        resource_scope=ResourceScope("space-langgraph", "policy-langgraph", 1,
                                     frozenset({"resource.read"})),
        inputs={"taskType": task_type, **inputs},
        requested_at=iso(requested_at),
    )


class LangGraphAdapterTests(unittest.TestCase):
    def test_optional_framework_is_present_and_declares_honest_capabilities(self):
        self.assertRegex(langgraph_version(), r"^1\.")
        description = LangGraphExecutor().describe()
        self.assertEqual(description.adapter_type, "python-langgraph")
        self.assertEqual(description.governance.declared_level.value, "MANAGED")
        self.assertEqual({cap.capability_id for cap in description.capabilities},
                         {"data.process", "software.verify"})
        self.assertEqual(description.flags, frozenset({"EVENTS", "CANCEL"}))
        self.assertNotIn("CHECKPOINT", description.flags)
        self.assertNotIn("RESUME", description.flags)

    def test_fixed_host_binding_declares_only_the_bound_governed_capability(self):
        class Gateway:
            def request_canonical(self, **_kwargs):
                raise AssertionError("describe must not execute an action")

        adapter = LangGraphExecutor(
            action_gateway=Gateway(),
            host_tool_binding=LangGraphToolBinding.safe_action(),
        )
        description = adapter.describe()
        self.assertEqual(description.governance.declared_level.value, "GOVERNED")
        self.assertIn("GOVERNED_ACTION", description.flags)
        self.assertIn("langgraph.safe_action",
                      {cap.capability_id for cap in description.capabilities})
        bound = next(cap for cap in description.capabilities
                     if cap.capability_id == "langgraph.safe_action")
        self.assertEqual(bound.minimum_governance.value, "GOVERNED")
        self.assertTrue({"ACTION_GATE", "ACTION_LEDGER", "AUDIT_EVIDENCE"}
                        <= description.governance.evidence_codes)

    def test_fixed_host_binding_cannot_be_declared_without_canonical_gateway(self):
        with self.assertRaises(ValueError):
            LangGraphExecutor(host_tool_binding=LangGraphToolBinding.safe_action())

    def test_non_fixed_host_binding_is_rejected(self):
        class Gateway:
            def request_canonical(self, **_kwargs):
                return None

        with self.assertRaises(ValueError):
            LangGraphExecutor(
                action_gateway=Gateway(),
                host_tool_binding=LangGraphToolBinding(
                    "neuron.langgraph.other.v1", "other.tool", "read",
                    "sha256:" + ("a" * 64), "resource://other"),
            )

    def test_two_mission_types_use_the_same_graph_boundary_and_artifact_contract(self):
        runtime = ExecutorRuntime(LangGraphExecutor("executor-langgraph"))
        data = start_request("run-data", task_type="data-processing",
                             inputs={"records": "  alpha   one  \n beta two "})
        software = start_request(
            "run-software", task_type="software-verification",
            inputs={"manifest": json.dumps({
                "name": "neuron-worker", "version": "1.0.0",
                "checks": [{"name": "schema", "passed": True},
                            {"name": "lease", "passed": True}],
            }, sort_keys=True)},
        )
        for request in (data, software):
            self.assertEqual(runtime.start(request).payload["status"], "ACCEPTED")
            result = runtime.execute(request.run_id)
            self.assertEqual(result.payload["status"], RunState.SUCCEEDED.value)
            self.assertEqual(len(result.payload["artifacts"]), 1)
            artifact = result.payload["artifacts"][0]
            self.assertTrue(artifact["contentDigest"].startswith("sha256:"))
            self.assertTrue(artifact["locationRef"].startswith("memory://"))
            self.assertNotIn("langgraph", result.payload["summary"].lower())

    def test_start_is_idempotent_and_expired_lease_is_rejected(self):
        runtime = ExecutorRuntime(LangGraphExecutor("executor-langgraph"))
        request = start_request("run-idempotent", task_type="data-processing",
                                inputs={"records": "one"})
        first = runtime.start(request).to_dict()
        replay = runtime.start(request).to_dict()
        self.assertEqual(first, replay)

        expired = start_request(
            "run-expired", task_type="data-processing", inputs={"records": "one"},
            expires_at=NOW - timedelta(seconds=1),
        )
        rejected = runtime.start(expired).payload
        self.assertEqual(rejected["status"], "REJECTED")
        self.assertEqual(rejected["error"]["code"], "LEASE_EXPIRED")

    def test_cancellation_is_observed_inside_graph_nodes(self):
        runtime = ExecutorRuntime(LangGraphExecutor("executor-langgraph"))
        request = start_request("run-cancel", task_type="data-processing",
                                inputs={"records": "one", "delayMillis": "500"})
        runtime.start(request)
        result_holder: list = []
        worker = Thread(target=lambda: result_holder.append(runtime.execute(request.run_id)))
        worker.start()
        sleep(0.03)
        runtime.cancel(type("Cancel", (), {
            "executor_id": request.executor_id,
            "organization_id": request.organization_id,
            "run_id": request.run_id,
            "idempotency_key": "cancel-run-cancel",
            "reason": "test cancellation",
            "request_id": "request-cancel-run-cancel",
            "to_payload": lambda self: {
                "requestId": self.request_id, "idempotencyKey": self.idempotency_key,
                "organizationId": self.organization_id, "executorId": self.executor_id,
                "runId": self.run_id, "reason": self.reason, "requestedAt": iso(NOW),
            },
        })())
        worker.join(timeout=3)
        self.assertFalse(worker.is_alive())
        self.assertEqual(result_holder[0].payload["status"], RunState.CANCELLED.value)

    def test_arbitrary_framework_tools_are_not_available_without_gateway(self):
        adapter = LangGraphExecutor()
        with self.assertRaises(UnsupportedCapabilityError) as failure:
            adapter.request_tool_action(object(), context=object())
        self.assertEqual(failure.exception.code, "ACTION_GATEWAY_NOT_CONFIGURED")

    def test_tool_node_requires_canonical_context_and_gateway(self):
        runtime = ExecutorRuntime(LangGraphExecutor("executor-langgraph"))
        request = start_request(
            "run-tool-missing-context", task_type="governed-tool",
            inputs={"toolAction": json.dumps({
                "capabilityId": "file.read", "operation": "read",
                "inputSummary": {"resourceTarget": "resource://safe"},
            }, sort_keys=True)},
        )
        self.assertEqual(runtime.start(request).payload["status"], "ACCEPTED")
        result = runtime.execute(request.run_id)
        self.assertEqual(result.payload["status"], RunState.REJECTED.value)
        self.assertEqual(result.payload["summary"],
                         "CANONICAL_GOVERNANCE_CONTEXT_REQUIRED")

    def test_tool_node_uses_canonical_gateway_and_returns_evidence(self):
        action_digest = "sha256:" + ("a" * 64)
        governance = CanonicalGovernanceContext(
            "action-langgraph-tool", action_digest, "delegation-langgraph-tool",
            "policy-langgraph-tool", "approval-langgraph-tool")

        class Gateway:
            def __init__(self):
                self.calls = []

            def request_canonical(self, action, *, context, governance_context,
                                  start_request):
                self.calls.append((action, context, governance_context, start_request))
                return WireMessage(
                    "1.0", "action.response", context.request_id, context.trace_id,
                    {"status": "SUCCEEDED", "evidence": [{
                        "evidenceId": "evidence-langgraph-tool",
                        "kind": "ACTION_RESULT", "digest": "sha256:" + ("b" * 64),
                    }]},
                )

        gateway = Gateway()
        adapter = LangGraphExecutor("executor-langgraph", action_gateway=gateway)
        runtime = ExecutorRuntime(adapter)
        request = start_request(
            "run-tool-success", task_type="governed-tool",
            inputs={"toolAction": json.dumps({
                "actionId": governance.action_id,
                "idempotencyKey": "action-key-langgraph-tool",
                "capabilityId": "file.read",
                "operation": "read",
                "actionDigest": action_digest,
                "inputSummary": {"resourceTarget": "resource://safe"},
            }, sort_keys=True),
            },
        )
        request = StartRequest(
            request_id=request.request_id,
            idempotency_key=request.idempotency_key,
            organization_id=request.organization_id,
            run_id=request.run_id,
            node_id=request.node_id,
            agent_profile_id=request.agent_profile_id,
            agent_instance_id=request.agent_instance_id,
            executor_id=request.executor_id,
            assignment=request.assignment,
            lease=request.lease,
            budget=request.budget,
            resource_scope=request.resource_scope,
            inputs=request.inputs,
            requested_at=request.requested_at,
            governance_context=governance,
        )
        self.assertEqual(runtime.start(request).payload["status"], "ACCEPTED")
        result = runtime.execute(request.run_id)
        self.assertEqual(result.payload["status"], RunState.SUCCEEDED.value)
        self.assertEqual(len(gateway.calls), 1)
        self.assertEqual(gateway.calls[0][0].action_id, governance.action_id)
        self.assertEqual(result.payload["evidence"][0]["evidenceId"],
                         "evidence-langgraph-tool")

    def test_tool_node_rejects_action_digest_claim_different_from_context(self):
        governance = CanonicalGovernanceContext(
            "action-langgraph-digest", "sha256:" + ("c" * 64),
            "delegation-langgraph-digest", "policy-langgraph-digest",
            "approval-langgraph-digest")

        class Gateway:
            def __init__(self):
                self.calls = 0

            def request_canonical(self, **kwargs):
                self.calls += 1
                raise AssertionError("digest mismatch must not reach gateway")

        gateway = Gateway()
        adapter = LangGraphExecutor("executor-langgraph", action_gateway=gateway)
        runtime = ExecutorRuntime(adapter)
        base = start_request(
            "run-tool-digest", task_type="governed-tool",
            inputs={"toolAction": json.dumps({
                "actionId": governance.action_id,
                "capabilityId": "file.read", "operation": "read",
                "actionDigest": "sha256:" + ("d" * 64),
                "inputSummary": {},
            }, sort_keys=True)},
        )
        request = StartRequest(
            request_id=base.request_id, idempotency_key=base.idempotency_key,
            organization_id=base.organization_id, run_id=base.run_id,
            node_id=base.node_id, agent_profile_id=base.agent_profile_id,
            agent_instance_id=base.agent_instance_id, executor_id=base.executor_id,
            assignment=base.assignment, lease=base.lease, budget=base.budget,
            resource_scope=base.resource_scope, inputs=base.inputs,
            requested_at=base.requested_at, governance_context=governance,
        )
        self.assertEqual(runtime.start(request).payload["status"], "ACCEPTED")
        result = runtime.execute(request.run_id)
        self.assertEqual(result.payload["status"], RunState.REJECTED.value)
        self.assertEqual(result.payload["summary"], "ACTION_DIGEST_CONTEXT_MISMATCH")
        self.assertEqual(gateway.calls, 0)


if __name__ == "__main__":
    unittest.main()
