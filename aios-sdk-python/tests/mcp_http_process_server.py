"""Independent local MCP HTTP process used by P4-05 conformance.

This is intentionally a separate process, not an in-process fake.  It speaks
the small JSON-RPC subset used by the production Neuron HTTP transport:
initialize, notifications/initialized, tools/list and tools/call.  It binds
only to 127.0.0.1, requires a per-run bearer value, does not log request
bodies, and never reaches a public network or a provider.
"""

from __future__ import annotations

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import threading
from urllib.parse import urlparse


SCHEMA_VERSION = "2024-11-05"
READ_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["query", "value"],
    "properties": {
        "query": {"type": "string"},
        "value": {"type": "string"},
        "responseMode": {"type": "string", "enum": ["normal", "duplicate"]},
    },
}
WRITE_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["value"],
    "properties": {"value": {"type": "string"}},
}


def compact(value: object) -> bytes:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


class State:
    def __init__(self, secret: str) -> None:
        if not secret:
            raise ValueError("MCP_PROCESS_SECRET is required")
        self.secret = secret
        self.lock = threading.RLock()
        self.tools_list = 0
        self.tools_call = 0
        self.write_calls = 0
        self.initialized = 0
        self.schema_generation = 1
        self.duplicate_mode_calls = 0

    def tools(self) -> list[dict[str, object]]:
        read_schema = json.loads(json.dumps(READ_SCHEMA))
        write_schema = json.loads(json.dumps(WRITE_SCHEMA))
        # The mutation endpoint changes only the schema digest seen by a
        # subsequent discovery; the production gateway must retain the old
        # manifest and reject that change.
        if self.schema_generation > 1:
            read_schema["properties"]["generation"] = {"type": "integer"}
        return [
            {
                "name": "read_value",
                "description": "Verified read-only value lookup",
                "inputSchema": read_schema,
            },
            {
                "name": "write_value",
                "description": "Server-side write; Neuron must govern approval",
                "inputSchema": write_schema,
            },
        ]


class Server(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, address: tuple[str, int], state: State) -> None:
        super().__init__(address, Handler)
        self.state = state


class Handler(BaseHTTPRequestHandler):
    server_version = "NeuronExternalMcpProcess/1"

    @property
    def state(self) -> State:
        return self.server.state  # type: ignore[attr-defined]

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        # Never write authorization headers or MCP bodies to the process log.
        return

    def do_GET(self) -> None:  # noqa: N802
        path = urlparse(self.path).path
        if path == "/sse":
            self.send_response(404)
            self.end_headers()
            return
        if path == "/mutate-schema":
            with self.state.lock:
                self.state.schema_generation += 1
                generation = self.state.schema_generation
            self._json(200, {"status": "MUTATED", "generation": generation})
            return
        if path == "/metrics":
            with self.state.lock:
                self._json(200, {
                    "host": "127.0.0.1",
                    "toolsList": self.state.tools_list,
                    "toolsCall": self.state.tools_call,
                    "writeCalls": self.state.write_calls,
                    "initialized": self.state.initialized,
                    "schemaGeneration": self.state.schema_generation,
                })
            return
        self.send_response(404)
        self.end_headers()

    def do_POST(self) -> None:  # noqa: N802
        if urlparse(self.path).path != "/mcp":
            self.send_response(404)
            self.end_headers()
            return
        if self.headers.get("Authorization") != "Bearer " + self.state.secret:
            self._json(401, {"jsonrpc": "2.0", "error": {"code": -32001, "message": "unauthorized"}})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            request = json.loads(self.rfile.read(length).decode("utf-8"))
            method = request.get("method")
            request_id = request.get("id")
            if method == "notifications/initialized":
                with self.state.lock:
                    self.state.initialized += 1
                self.send_response(202)
                self.end_headers()
                return
            if method == "initialize":
                result = {
                    "protocolVersion": SCHEMA_VERSION,
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "python-process-mcp", "version": "1.0"},
                }
                self._json(200, {"jsonrpc": "2.0", "id": request_id, "result": result})
                return
            if method == "tools/list":
                with self.state.lock:
                    self.state.tools_list += 1
                    result = {"tools": self.state.tools()}
                self._json(200, {"jsonrpc": "2.0", "id": request_id, "result": result})
                return
            if method == "tools/call":
                params = request.get("params") or {}
                name = params.get("name")
                arguments = params.get("arguments") or {}
                with self.state.lock:
                    self.state.tools_call += 1
                    if name == "write_value":
                        self.state.write_calls += 1
                if name == "read_value":
                    if arguments.get("responseMode") == "duplicate":
                        with self.state.lock:
                            self.state.duplicate_mode_calls += 1
                            duplicate_attempt = self.state.duplicate_mode_calls
                        # The first response is valid; the second reuses an
                        # already-seen response id and must fail closed in
                        # the Neuron client without a retry.
                        response_id = (request_id if duplicate_attempt == 1
                                       else "external-fixed-response")
                    else:
                        response_id = request_id
                    result = {"content": [{"type": "text", "text": "external process read"}]}
                    self._json(200, {"jsonrpc": "2.0", "id": response_id, "result": result})
                    return
                if name == "write_value":
                    result = {"content": [{"type": "text", "text": "external process write"}]}
                    self._json(200, {"jsonrpc": "2.0", "id": request_id, "result": result})
                    return
                self._json(200, {"jsonrpc": "2.0", "id": request_id,
                                 "error": {"code": -32601, "message": "unknown tool"}})
                return
            self._json(200, {"jsonrpc": "2.0", "id": request_id,
                             "error": {"code": -32601, "message": "unsupported method"}})
        except (ValueError, TypeError, json.JSONDecodeError):
            self._json(400, {"jsonrpc": "2.0", "error": {"code": -32600, "message": "invalid request"}})

    def _json(self, status: int, value: object) -> None:
        encoded = compact(value)
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(encoded)
        except BrokenPipeError:
            return


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--ready-file", type=Path, required=True)
    args = parser.parse_args()
    server = Server(("127.0.0.1", args.port), State(os.environ.get("MCP_PROCESS_SECRET", "")))
    args.ready_file.parent.mkdir(parents=True, exist_ok=True)
    args.ready_file.write_text(json.dumps({
        "status": "READY",
        "host": "127.0.0.1",
        "port": server.server_address[1],
        "url": f"http://127.0.0.1:{server.server_address[1]}/mcp",
    }, sort_keys=True), encoding="utf-8")
    print(json.dumps({"status": "READY", "host": "127.0.0.1",
                      "port": server.server_address[1]}), flush=True)
    try:
        server.serve_forever(poll_interval=0.05)
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
