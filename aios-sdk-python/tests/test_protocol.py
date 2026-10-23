"""Protocol validation, immutability and wire-shape tests."""

from dataclasses import FrozenInstanceError, replace
import json
import unittest

from neuron_executor_v1 import (
    CanonicalGovernanceContext,
    GovernanceDeclaration,
    GovernanceLevel,
    Event,
    Lease,
    ProtocolError,
    SCHEMA_VERSION,
    StructuredError,
    WireMessage,
)

from .helpers import NOW, description, start_request


class ProtocolTests(unittest.TestCase):
    def test_dtos_are_immutable_and_sensitive_values_are_redacted(self):
        request = start_request()
        with self.assertRaises(FrozenInstanceError):
            request.run_id = "other-run"
        with self.assertRaises(TypeError):
            request.inputs["text"] = "changed"

        secret = "super-secret-token"
        wire = WireMessage(
            SCHEMA_VERSION,
            "result.response",
            "request-result",
            "trace-result",
            {"runId": "run-test", "status": "FAILED"},
            StructuredError("AUTH_FAILED", "Bearer " + secret,
                            details={"token": secret}),
        )
        encoded = json.dumps(wire.to_dict(), sort_keys=True)
        self.assertNotIn(secret, encoded)
        self.assertEqual(set(wire.to_dict()), {"schemaVersion", "messageType", "payload"})
        self.assertEqual(wire.to_dict()["payload"]["error"]["traceId"], "trace-result")

    def test_invalid_ids_lease_and_verified_governance_are_rejected(self):
        with self.assertRaises(ProtocolError):
            Lease("bad id", "assignment", "org", "run", NOW,
                  "2026-08-29T01:00:00Z")
        with self.assertRaises(ProtocolError):
            Lease("lease", "assignment", "org", "run", NOW, NOW)
        with self.assertRaises(ProtocolError):
            GovernanceDeclaration(GovernanceLevel.GOVERNED,
                                   verification_status="VERIFIED")
        with self.assertRaises(ProtocolError) as failure:
            replace(description(), protocol_version="2.0")
        self.assertEqual(failure.exception.code, "UNSUPPORTED_SCHEMA_VERSION")
        with self.assertRaises(ProtocolError) as failure:
            Event("event-test", "private.event", 1, NOW, "trace-test", "org-test",
                  "executor-test", "run-test", "PROGRESS", {})
        self.assertEqual(failure.exception.code, "INVALID_EVENT_TYPE")

    def test_path_like_ids_are_rejected_by_the_shared_v1_boundary(self):
        with self.assertRaises(ProtocolError):
            Lease("lease/path", "assignment", "org", "run", NOW,
                  "2026-08-29T01:00:00Z")

    def test_wire_v1_keeps_request_and_trace_inside_payload_and_allows_unknown_fields(self):
        raw = {
            "schemaVersion": "1.0",
            "messageType": "result.response",
            "payload": {
                "requestId": "request-result",
                "traceId": "trace-result",
                "runId": "run-test",
                "status": "SUCCEEDED",
                "futureOptionalField": "preserved",
            },
        }
        message = WireMessage.from_dict(raw, expected_type="result.response")
        self.assertEqual(message.request_id, "request-result")
        self.assertEqual(message.trace_id, "trace-result")
        self.assertEqual(message.payload["futureOptionalField"], "preserved")
        self.assertNotIn("requestId", message.to_dict())
        self.assertNotIn("traceId", message.to_dict())

    def test_start_request_scope_and_schema_are_validated(self):
        request = start_request()
        self.assertEqual(request.assignment.executor_id, "executor-test")
        self.assertTrue(request.lease.is_valid_at(NOW))
        self.assertEqual(description().protocol_version, SCHEMA_VERSION)

    def test_start_request_carries_only_reference_based_canonical_governance_context(self):
        context = CanonicalGovernanceContext(
            "action-test", "sha256:" + ("a" * 64), "delegation-test",
            "policy-decision-test", "approval-test")
        request = replace(start_request(), governance_context=context)
        payload = request.to_payload()
        self.assertEqual(payload["governanceContext"], {
            "schemaVersion": SCHEMA_VERSION,
            "actionId": "action-test",
            "actionDigest": "sha256:" + ("a" * 64),
            "delegationId": "delegation-test",
            "policyDecisionId": "policy-decision-test",
            "approvalId": "approval-test",
        })
        self.assertEqual(context.digest(),
                         "sha256:" + "035ca80ed6d9c3e9119e74f27f4bfee4703fa0d1054051f2e16a306b04784a6a")
        with self.assertRaises(FrozenInstanceError):
            context.action_id = "other-action"

    def test_canonical_governance_context_rejects_non_digest_action_reference(self):
        with self.assertRaises(ProtocolError) as failure:
            CanonicalGovernanceContext("action-test", "not-a-digest", "delegation-test",
                                       "policy-decision-test", "approval-test")
        self.assertEqual(failure.exception.code, "INVALID_GOVERNANCE_CONTEXT")


if __name__ == "__main__":
    unittest.main()
