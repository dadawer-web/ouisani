"""Standard-library transports for the independent Executor SDK."""

from __future__ import annotations

from dataclasses import dataclass
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from typing import Any, Callable, Mapping, Protocol
from urllib.error import HTTPError, URLError
from urllib.parse import urlparse
from urllib.request import Request, urlopen
import socket

from .errors import AuthenticationError, ProtocolError, SdkTimeoutError, TransportError
from .protocol import (
    ActionRequest,
    CanonicalGovernanceContext,
    RequestContext,
    SCHEMA_VERSION,
    StartRequest,
    WireMessage,
)


class Transport(Protocol):
    """Minimal request/close port used by :class:`ExecutorClient`."""

    def request(self, operation: str, payload: Mapping[str, Any], *, timeout: float,
                context: RequestContext) -> Mapping[str, Any]:
        ...

    def close(self) -> None:
        ...


@dataclass(frozen=True)
class TransportCall:
    operation: str
    payload: Mapping[str, Any]
    context: RequestContext


class FakeTransport:
    """Deterministic in-memory transport for tests and local examples.

    It never opens a socket.  A handler may return a response mapping or raise
    a bounded transport error to exercise retry behavior.
    """

    def __init__(self, handler: Callable[[str, Mapping[str, Any], RequestContext], Mapping[str, Any]] | None = None):
        self._handler = handler
        self.calls: list[TransportCall] = []
        self._failures: dict[str, list[TransportError]] = {}
        self.closed = False

    def fail_next(self, operation: str, error: TransportError) -> None:
        self._failures.setdefault(operation, []).append(error)

    def request(self, operation: str, payload: Mapping[str, Any], *, timeout: float,
                context: RequestContext) -> Mapping[str, Any]:
        if self.closed:
            raise TransportError("transport is closed", code="TRANSPORT_CLOSED")
        if timeout <= 0:
            raise SdkTimeoutError("request timeout must be positive", code="TIMEOUT", retryable=False)
        self.calls.append(TransportCall(operation, dict(payload), context))
        pending = self._failures.get(operation, [])
        if pending:
            failure = pending.pop(0)
            raise failure
        if self._handler is not None:
            return dict(self._handler(operation, dict(payload), context))
        return self._default_response(operation, payload, context)

    def close(self) -> None:
        self.closed = True

    @staticmethod
    def _default_response(operation: str, payload: Mapping[str, Any],
                          context: RequestContext) -> Mapping[str, Any]:
        response_type = operation + ".response"
        base: dict[str, Any] = {
            "schemaVersion": SCHEMA_VERSION,
            "messageType": response_type,
            "payload": {"requestId": context.request_id, "traceId": context.trace_id},
        }
        if operation == "register":
            base["payload"] = {"status": "ACCEPTED", "executorId": payload.get("executorId", "executor")}
        elif operation == "describe":
            base["payload"] = {
                "status": "ACCEPTED",
                "executorId": payload.get("executorId", "executor"),
                "adapterType": payload.get("adapterType", "python-fake"),
                "protocolVersion": payload.get("protocolVersion", SCHEMA_VERSION),
                "capabilities": payload.get("capabilities", []),
                "flags": payload.get("flags", []),
                "governance": payload.get("governance", {}),
                "limits": payload.get("limits", {}),
            }
        elif operation == "health":
            base["payload"] = {"status": "ACCEPTED", "executorId": payload.get("executorId"),
                                 "state": "AVAILABLE", "load": 0.0,
                                 "observedAt": payload.get("observedAt")}
        elif operation == "start":
            base["payload"] = {"status": "ACCEPTED", "state": "RUNNING", "runId": payload.get("runId")}
        elif operation == "events":
            cursor = payload.get("cursor") or {"sequence": 0, "token": ""}
            base["payload"] = {"events": [], "nextCursor": cursor,
                                 "executorId": payload.get("executorId"),
                                 "organizationId": payload.get("organizationId"),
                                 "runId": payload.get("runId")}
        elif operation == "cancel":
            base["payload"] = {"status": "CONFIRMED", "confirmed": True, "runId": payload.get("runId")}
        elif operation in {"checkpoint", "resume"}:
            base["payload"] = {"status": "REJECTED", "capabilitySupported": False,
                                 "runId": payload.get("runId"),
                                 "error": {"code": "UNSUPPORTED_CAPABILITY",
                                            "message": "adapter did not declare this capability",
                                            "retryable": False}}
        elif operation == "result":
            base["payload"] = {"status": "RUNNING", "runId": payload.get("runId"),
                                 "summary": "", "artifacts": [], "evidence": []}
        base["payload"]["requestId"] = context.request_id
        base["payload"]["traceId"] = context.trace_id
        return base


class HttpTransport:
    """Loopback-or-remote HTTP transport with header-only authentication.

    The client never places a token in a URL or request payload.  A resolver
    is called only when a ``SecretRef`` is configured, and the value is used
    transiently for the Authorization header and never included in errors.
    """

    def __init__(self, base_url: str, *, secret_ref=None,
                 secret_resolver: Callable[[Any], str] | None = None,
                 connect_timeout: float = 2.0, read_timeout: float = 10.0,
                 total_timeout: float = 15.0):
        parsed = urlparse(base_url)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            raise ValueError("base_url must be an absolute HTTP(S) URL")
        if parsed.query or parsed.fragment:
            raise ValueError("base_url must not contain a query or fragment")
        self.base_url = base_url.rstrip("/")
        self._secret_ref = secret_ref
        self._secret_resolver = secret_resolver
        self.connect_timeout = _positive(connect_timeout, "connect_timeout")
        self.read_timeout = _positive(read_timeout, "read_timeout")
        self.total_timeout = _positive(total_timeout, "total_timeout")
        self.closed = False

    def request(self, operation: str, payload: Mapping[str, Any], *, timeout: float,
                context: RequestContext) -> Mapping[str, Any]:
        if self.closed:
            raise TransportError("transport is closed", code="TRANSPORT_CLOSED")
        effective_timeout = min(_positive(timeout, "timeout"), self.total_timeout,
                                self.connect_timeout, self.read_timeout)
        body = {
            "schemaVersion": SCHEMA_VERSION,
            "messageType": operation + ".request",
            "payload": {**dict(payload), "requestId": context.request_id, "traceId": context.trace_id},
        }
        request = Request(
            self.base_url + "/" + operation,
            data=json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
            method="POST",
            headers={
                "Accept": "application/json",
                "Content-Type": "application/json",
                "X-Request-Id": context.request_id,
                "X-Trace-Id": context.trace_id,
            },
        )
        token = self._resolve_secret()
        if token:
            request.add_header("Authorization", "Bearer " + token)
        try:
            with urlopen(request, timeout=effective_timeout) as response:
                raw = response.read()
        except HTTPError as failure:
            if failure.code in {401, 403}:
                raise AuthenticationError("control plane rejected the session",
                                          code="AUTH_FAILED", retryable=False) from None
            retryable = failure.code in {408, 425, 429, 500, 502, 503, 504}
            raise TransportError("control plane returned an HTTP error",
                                 code=f"HTTP_{failure.code}", retryable=retryable) from None
        except (TimeoutError, socket.timeout) as failure:
            raise SdkTimeoutError("control plane request timed out", code="TIMEOUT",
                                  retryable=True) from failure
        except URLError as failure:
            reason = getattr(failure, "reason", None)
            if isinstance(reason, (TimeoutError, socket.timeout)):
                raise SdkTimeoutError("control plane request timed out", code="TIMEOUT",
                                      retryable=True) from failure
            raise TransportError("control plane is unreachable", code="NETWORK_ERROR",
                                 retryable=True) from None
        except OSError as failure:
            raise TransportError("control plane connection failed", code="NETWORK_ERROR",
                                 retryable=True) from failure
        finally:
            token = None
        try:
            value = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as failure:
            raise ProtocolError("control plane returned invalid JSON", code="INVALID_JSON") from failure
        if not isinstance(value, Mapping):
            raise ProtocolError("control plane response is not an object", code="INVALID_RESPONSE")
        return value

    def close(self) -> None:
        self.closed = True

    def _resolve_secret(self) -> str | None:
        if self._secret_ref is None:
            return None
        if self._secret_resolver is None:
            raise AuthenticationError("SecretRef has no resolver", code="AUTH_CONFIG_MISSING")
        try:
            value = self._secret_resolver(self._secret_ref)
        except Exception as failure:
            raise AuthenticationError("SecretRef could not be resolved",
                                      code="AUTH_CONFIG_MISSING") from failure
        if not isinstance(value, str) or not value:
            raise AuthenticationError("SecretRef resolver returned no credential",
                                      code="AUTH_CONFIG_MISSING")
        return value

    def __repr__(self) -> str:
        return (f"HttpTransport(base_url={self.base_url!r}, secret_ref={self._secret_ref!r}, "
                f"connect_timeout={self.connect_timeout!r}, read_timeout={self.read_timeout!r}, "
                f"total_timeout={self.total_timeout!r})")


class HttpCanonicalToolActionGateway:
    """Process-safe bridge for the canonical governed-tool operation.

    The worker sends references to the host-owned Action, Delegation, Policy
    Decision and Approval facts.  It never executes a framework Tool locally
    and it never treats a caller-provided ``allowed`` flag as authorization.
    ``HttpTransport`` keeps the session credential in the Authorization header
    only; this class deliberately does not add a token to the payload or URL.
    """

    def __init__(self, transport: HttpTransport, *, timeout: float | None = None):
        self._transport = transport
        self._timeout = timeout or transport.total_timeout
        if self._timeout <= 0:
            raise ValueError("timeout must be positive")

    def request_canonical(self, action: ActionRequest, *, context: RequestContext,
                          governance_context: CanonicalGovernanceContext,
                          start_request: StartRequest) -> WireMessage:
        if not isinstance(action, ActionRequest):
            raise TypeError("action must be an ActionRequest")
        if not isinstance(governance_context, CanonicalGovernanceContext):
            raise TypeError("governance_context must be canonical")
        if governance_context.action_id != action.action_id:
            raise ValueError("action id does not match canonical context")
        if governance_context.action_digest != action.action_digest:
            raise ValueError("action digest does not match canonical context")
        payload = start_request.to_payload()
        # These two fields are host routing metadata, not authorization.  The
        # Java operation validates them against its durable AgentInstance row.
        payload["parentAgentId"] = str(start_request.inputs.get(
            "parentAgentId", "agent-parent-" + start_request.run_id))
        payload["workflowId"] = str(start_request.inputs.get(
            "workflowId", "workflow-" + start_request.run_id))
        payload["traceId"] = str(start_request.inputs.get("traceId", context.trace_id))
        # Host binding metadata is deliberately copied only as an opaque
        # routing assertion. The Neuron operation compares it with its fixed
        # binding; it is never treated as authorization by this SDK.
        if "hostBindingId" in start_request.inputs:
            payload["hostBindingId"] = str(start_request.inputs["hostBindingId"])
        if "toolSchemaDigest" in start_request.inputs:
            payload["toolSchemaDigest"] = str(start_request.inputs["toolSchemaDigest"])
        payload["action"] = action.to_dict()
        payload["governanceContext"] = governance_context.to_dict()
        response = self._transport.request("action", payload,
                                           timeout=self._timeout, context=context)
        return WireMessage.from_dict(response, expected_type="action.response")


class LocalDevServer:
    """Small loopback HTTP server for SDK development and deterministic tests."""

    def __init__(self, handler: Callable[[str, Mapping[str, Any], Mapping[str, str]], Mapping[str, Any]] | None = None):
        self._handler = handler or (lambda operation, payload, headers: FakeTransport._default_response(
            operation, payload, RequestContext(str(headers.get("X-Request-Id", "request")),
                                               str(headers.get("X-Trace-Id", "trace")))))
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):  # noqa: N802 - stdlib handler API
                operation = urlparse(self.path).path.strip("/")
                length = int(self.headers.get("Content-Length", "0"))
                try:
                    raw = self.rfile.read(length)
                    message = json.loads(raw.decode("utf-8"))
                    payload = message.get("payload", {})
                    headers = {key: value for key, value in self.headers.items()
                               if key.lower() != "authorization"}
                    response = owner._handler(operation, payload, headers)
                    encoded = json.dumps(response, ensure_ascii=False).encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(encoded)))
                    self.end_headers()
                    self.wfile.write(encoded)
                except Exception:
                    self.send_response(500)
                    self.send_header("Content-Type", "application/json")
                    body = json.dumps({"error": {"code": "LOCAL_HANDLER_FAILED",
                                                   "message": "local development handler failed",
                                                   "retryable": False}}).encode("utf-8")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)

            def log_message(self, format, *args):  # noqa: A002 - stdlib handler API
                return

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._thread: Thread | None = None

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}"

    def start(self) -> "LocalDevServer":
        if self._thread is None:
            self._thread = Thread(target=self._server.serve_forever,
                                   name="neuron-sdk-local-dev", daemon=True)
            self._thread.start()
        return self

    def stop(self) -> None:
        if self._thread is not None:
            self._server.shutdown()
            self._server.server_close()
            self._thread.join(timeout=2)
            self._thread = None

    def __enter__(self) -> "LocalDevServer":
        return self.start()

    def __exit__(self, exc_type, exc_value, traceback) -> None:
        self.stop()


def _positive(value: float, field_name: str) -> float:
    if value <= 0:
        raise ValueError(f"{field_name} must be positive")
    return float(value)
