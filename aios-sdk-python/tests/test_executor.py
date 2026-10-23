"""Executor runtime lifecycle and governed-tool boundary tests."""

import unittest

from neuron_executor_v1 import (
    ActionRequest,
    ConflictError,
    ExecutionResult,
    ExecutorRuntime,
    ProtocolError,
    RequestContext,
    RunState,
    StructuredTextExecutor,
    UnsupportedCapabilityError,
    WireMessage,
)

from .helpers import EXPIRED, cancel_request, start_request


class _Gateway:
    def __init__(self):
        self.calls = []

    def request(self, action, *, context):
        self.calls.append((action, context))
        return WireMessage(
            "1.0", "action.response", context.request_id, context.trace_id,
            {"status": "ACCEPTED", "actionId": action.action_id},
        )


class ExecutorRuntimeTests(unittest.TestCase):
    def test_structured_text_lifecycle_returns_artifact_and_events(self):
        runtime = ExecutorRuntime(StructuredTextExecutor("executor-test"))
        request = start_request()
        accepted = runtime.start(request)
        self.assertEqual(accepted.payload["status"], "ACCEPTED")
        result = runtime.execute(request.run_id)
        self.assertEqual(result.payload["status"], "SUCCEEDED")
        self.assertEqual(result.payload["artifacts"][0]["mediaType"], "text/plain")
        events = runtime.events(
            organization_id="org-test", executor_id="executor-test", run_id=request.run_id)
        self.assertEqual([item["sequence"] for item in events.payload["events"]], [1, 2, 3])
        self.assertEqual(runtime.result(
            organization_id="org-test", executor_id="executor-test", run_id=request.run_id).to_dict(),
                         result.to_dict())

    def test_start_is_idempotent_and_conflicting_digest_is_rejected(self):
        runtime = ExecutorRuntime(StructuredTextExecutor("executor-test"))
        first = runtime.start(start_request())
        duplicate = runtime.start(start_request(request_id="request-start-retry"))
        self.assertEqual(first.to_dict(), duplicate.to_dict())
        with self.assertRaises(ConflictError) as failure:
            runtime.start(start_request(text="different"))
        self.assertEqual(failure.exception.code, "IDEMPOTENCY_CONFLICT")

    def test_expired_lease_and_scope_are_fail_closed(self):
        runtime = ExecutorRuntime(StructuredTextExecutor("executor-test"))
        rejected = runtime.start(start_request(request_id="request-expired",
                                                run_id="run-expired",
                                                idempotency_key="start-expired",
                                                requested_at=EXPIRED))
        self.assertEqual(rejected.payload["status"], "REJECTED")
        self.assertEqual(rejected.payload["error"]["code"], "LEASE_EXPIRED")
        with self.assertRaises(ProtocolError) as failure:
            runtime.events(organization_id="org-other", executor_id="executor-test",
                           run_id="run-expired")
        self.assertEqual(failure.exception.code, "RUN_NOT_FOUND")

        valid = start_request(run_id="run-scope", idempotency_key="start-scope")
        runtime.start(valid)
        with self.assertRaises(ProtocolError) as failure:
            runtime.events(organization_id="org-other", executor_id="executor-test",
                           run_id="run-scope")
        self.assertEqual(failure.exception.code, "EVENT_SCOPE_MISMATCH")

    def test_cancel_is_confirmed_and_completed_run_is_not_cancelled(self):
        runtime = ExecutorRuntime(StructuredTextExecutor("executor-test"))
        request = start_request(run_id="run-cancel", idempotency_key="start-cancel")
        runtime.start(request)
        cancelled = runtime.cancel(cancel_request(run_id=request.run_id))
        self.assertTrue(cancelled.payload["confirmed"])
        self.assertEqual(runtime.result(
            organization_id="org-test", executor_id="executor-test", run_id=request.run_id
        ).payload["status"], "CANCELLED")
        repeated = runtime.cancel(cancel_request(run_id=request.run_id,
                                                  request_id="request-cancel-retry",
                                                  idempotency_key="cancel-key-retry"))
        self.assertEqual(repeated.payload["status"], "ALREADY_DONE")

        completed_request = start_request(run_id="run-complete", idempotency_key="start-complete")
        runtime.start(completed_request)
        runtime.execute(completed_request.run_id)
        not_cancelled = runtime.cancel(cancel_request(run_id=completed_request.run_id,
                                                       idempotency_key="cancel-complete"))
        self.assertFalse(not_cancelled.payload["confirmed"])

    def test_tool_action_requires_injected_gateway_and_never_executes_locally(self):
        action = ActionRequest("action-test", "action-key", "text.process", "process",
                               "sha256:action", {"text": "hello"})
        context = RequestContext("request-action", "trace-action")
        runtime = ExecutorRuntime(StructuredTextExecutor("executor-test"))
        with self.assertRaises(UnsupportedCapabilityError) as failure:
            runtime.request_tool_action(action, context=context)
        self.assertEqual(failure.exception.code, "ACTION_GATEWAY_NOT_CONFIGURED")

        gateway = _Gateway()
        runtime = ExecutorRuntime(StructuredTextExecutor(), action_gateway=gateway)
        response = runtime.request_tool_action(action, context=context)
        self.assertEqual(response.payload["status"], "ACCEPTED")
        self.assertEqual(len(gateway.calls), 1)
        self.assertEqual(gateway.calls[0][0].action_id, "action-test")

    def test_capability_declaration_is_explicit_and_not_recoverable(self):
        description = StructuredTextExecutor().describe()
        self.assertEqual(description.governance.declared_level.value, "MANAGED")
        self.assertEqual(description.governance.verification_status.value, "UNVERIFIED")
        self.assertNotIn("CHECKPOINT", description.flags)
        self.assertNotIn("RESUME", description.flags)

    def test_result_evidence_and_summary_do_not_expose_credentials(self):
        result = ExecutionResult(
            status=RunState.SUCCEEDED,
            summary="Bearer super-secret-token",
            evidence=({"token": "super-secret-token", "source": "safe"},),
        )
        payload = result.to_payload("run-test")
        self.assertNotIn("super-secret-token", str(payload))
        self.assertEqual(payload["evidence"][0]["token"], "[REDACTED]")


if __name__ == "__main__":
    unittest.main()
