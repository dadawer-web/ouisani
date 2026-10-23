"""Client, transport, cursor and authentication boundary tests."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading
import time
import unittest

from neuron_executor_v1 import (
    AuthenticationError,
    CheckpointRequest,
    ConflictError,
    ExecutorClient,
    FakeTransport,
    HealthReport,
    HttpTransport,
    LocalDevServer,
    ProtocolError,
    RequestContext,
    RetryExhaustedError,
    RetryPolicy,
    SecretRef,
    TransportError,
    UnsupportedCapabilityError,
)

from .helpers import NOW, cancel_request, description, event_dict, start_request


def _response(operation, payload, context, events=None):
    if operation != "events":
        return FakeTransport._default_response(operation, payload, context)
    return {
        "schemaVersion": "1.0",
        "messageType": "events.response",
        "payload": {
            "requestId": context.request_id,
            "traceId": context.trace_id,
            "executorId": payload["executorId"],
            "organizationId": payload["organizationId"],
            "runId": payload["runId"],
            "events": events or [],
            "nextCursor": {"sequence": max((item["sequence"] for item in (events or [])), default=0),
                            "token": "cursor-test"},
        },
    }


class _StatusServer:
    """A loopback-only HTTP status fixture for transport error mapping."""

    def __init__(self, status: int, delay: float = 0.0):
        self.status = status
        self.delay = delay
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):  # noqa: N802 - stdlib handler API
                if owner.delay:
                    time.sleep(owner.delay)
                body = b'{"error":{"code":"AUTH_FAILED","message":"safe","retryable":false}}'
                self.send_response(owner.status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except OSError:
                    pass

            def log_message(self, format, *args):  # noqa: A002 - stdlib handler API
                return

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever,
                                       name="neuron-sdk-status-fixture", daemon=True)

    @property
    def url(self):
        return f"http://127.0.0.1:{self.server.server_port}"

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)


class ClientTests(unittest.TestCase):
    def test_start_and_cancel_idempotency_is_bounded_to_key_and_run(self):
        transport = FakeTransport()
        with ExecutorClient(transport) as client:
            client.register(description())
            request = start_request()
            first = client.start(request)
            second = client.start(start_request(request_id="request-start-retry"))
            self.assertEqual(first.to_dict(), second.to_dict())
            self.assertEqual([call.operation for call in transport.calls], ["register", "start"])

            with self.assertRaises(ConflictError) as conflict:
                client.start(start_request(text="different"))
            self.assertEqual(conflict.exception.code, "IDEMPOTENCY_CONFLICT")

            client.cancel(cancel_request())
            client.cancel(cancel_request(request_id="request-cancel-retry"))
            self.assertEqual([call.operation for call in transport.calls],
                             ["register", "start", "cancel"])

    def test_events_are_scope_checked_deduplicated_and_cursor_resumable(self):
        event = event_dict()
        transport = FakeTransport(lambda operation, payload, context:
                                   _response(operation, payload, context, [event]))
        with ExecutorClient(transport) as client:
            client.register(description())
            first = client.events(organization_id="org-test", executor_id="executor-test",
                                  run_id="run-test")
            self.assertEqual(len(first.events), 1)
            self.assertEqual(first.next_cursor.sequence, 1)
            second = client.events(organization_id="org-test", executor_id="executor-test",
                                   run_id="run-test", cursor=first.next_cursor)
            self.assertEqual(second.events, ())

    def test_events_reject_scope_and_sequence_regression(self):
        wrong_scope = event_dict(organization_id="org-other")
        transport = FakeTransport(lambda operation, payload, context:
                                   _response(operation, payload, context, [wrong_scope]))
        with ExecutorClient(transport) as client:
            client.register(description())
            with self.assertRaises(ProtocolError) as failure:
                client.events(organization_id="org-test", executor_id="executor-test",
                              run_id="run-test")
            self.assertEqual(failure.exception.code, "EVENT_SCOPE_MISMATCH")

        out_of_order = [event_dict(sequence=2, event_id="event-test-2"),
                        event_dict(sequence=1, event_id="event-test-1")]
        transport = FakeTransport(lambda operation, payload, context:
                                   _response(operation, payload, context, out_of_order))
        with ExecutorClient(transport) as client:
            client.register(description())
            with self.assertRaises(ProtocolError) as failure:
                client.events(organization_id="org-test", executor_id="executor-test",
                              run_id="run-test")
            self.assertEqual(failure.exception.code, "EVENT_SEQUENCE_REGRESSION")

    def test_transport_retries_are_finite_and_context_manager_closes(self):
        transport = FakeTransport()
        transport.fail_next("health", TransportError("temporary", code="TEMPORARY", retryable=True))
        with ExecutorClient(transport, retry_policy=RetryPolicy(2, 0, 0)) as client:
            client.register(description())
            response = client.heartbeat(HealthReport("AVAILABLE", 0.0, NOW, "ready"))
            self.assertEqual(response.payload["executorId"], "executor-test")
            self.assertEqual([call.operation for call in transport.calls],
                             ["register", "health", "health"])

        with self.assertRaises(TransportError):
            transport.request("health", {}, timeout=1, context=RequestContext("request-after", "trace-after"))

        exhausted_transport = FakeTransport()
        exhausted_transport.fail_next("health", TransportError("one", code="TEMPORARY", retryable=True))
        exhausted_transport.fail_next("health", TransportError("two", code="TEMPORARY", retryable=True))
        with ExecutorClient(exhausted_transport,
                             retry_policy=RetryPolicy(2, 0, 0)) as client:
            client.register(description())
            with self.assertRaises(RetryExhaustedError):
                client.heartbeat(HealthReport("AVAILABLE", 0.0, NOW, "ready"))

    def test_loopback_http_uses_secret_ref_without_url_or_log_leak(self):
        observed = []

        def handler(operation, payload, headers):
            observed.append((operation, dict(payload), dict(headers)))
            context = RequestContext(payload["requestId"], payload["traceId"])
            return FakeTransport._default_response(operation, payload, context)

        secret = "super-secret-token"
        with LocalDevServer(handler) as server:
            transport = HttpTransport(
                server.url,
                secret_ref=SecretRef("local-session"),
                secret_resolver=lambda _: secret,
                connect_timeout=1,
                read_timeout=1,
                total_timeout=1,
            )
            self.assertNotIn(secret, repr(transport))
            with ExecutorClient(transport) as client:
                client.register(description())
            serialized = json.dumps(observed, sort_keys=True)
            self.assertNotIn(secret, serialized)
            self.assertTrue(all("authorization" not in {key.lower() for key in headers}
                                for _, _, headers in observed))
            with self.assertRaises(ValueError):
                HttpTransport(server.url + "?token=" + secret)

    def test_http_401_is_structured_and_does_not_echo_credential(self):
        secret = "super-secret-token"
        with _StatusServer(401) as server:
            transport = HttpTransport(server.url,
                                      secret_ref=SecretRef("local-session"),
                                      secret_resolver=lambda _: secret)
            with self.assertRaises(AuthenticationError) as failure:
                transport.request("health", {}, timeout=1,
                                  context=RequestContext("request-auth", "trace-auth"))
            self.assertEqual(failure.exception.code, "AUTH_FAILED")
            self.assertNotIn(secret, str(failure.exception))

    def test_checkpoint_is_an_explicit_optional_capability(self):
        from .helpers import LATER
        transport = FakeTransport()
        with ExecutorClient(transport) as client:
            client.register(description())
            request = CheckpointRequest(
                "request-checkpoint", "checkpoint-key", "executor-test", "org-test",
                "run-test", "checkpoint-test", LATER,
            )
            with self.assertRaises(UnsupportedCapabilityError) as failure:
                client.checkpoint(request)
            self.assertEqual(failure.exception.code, "UNSUPPORTED_CAPABILITY")


if __name__ == "__main__":
    unittest.main()
