"""Run the Java and Python SDK workers against a real Neuron local process.

This is deliberately separate from ``process_conformance``: that test uses a
standard-library peer as a deterministic transport fixture, while this module
starts the shaded Neuron application and reaches its Javalin v1 adapter route.
The server is confined to 127.0.0.1 and a temporary data root.  No provider,
MCP endpoint or user workspace is used.
"""

from __future__ import annotations

from datetime import datetime, timezone
import json
from pathlib import Path
import os
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


class RealNeuronProcessConformanceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.repository = Path(__file__).resolve().parents[2]
        cls.python_root = cls.repository / "aios-sdk-python"
        cls.java_root = cls.repository / "neuron-java"
        cls.sdk_root = cls.java_root / "executor-sdk"
        cls.jar = cls.java_root / "target" / "aios.jar"
        cls.java_worker_class = (cls.sdk_root / "target" / "test-classes" / "com" / "ouisani"
                                 / "aios" / "sdk" / "v1" / "transport" / "JavaSdkLoopbackWorker.class")
        if not cls.jar.is_file() or not cls.java_worker_class.is_file():
            raise unittest.SkipTest("build the workspace reactor package and executor-sdk test worker before real conformance")

        cls.java = os.environ.get("JAVA") or shutil.which("java")
        if not cls.java:
            raise unittest.SkipTest("Java 21 executable is required")
        version = subprocess.run([cls.java, "-version"], capture_output=True, text=True, check=False)
        if 'version "21.' not in (version.stdout + version.stderr):
            raise unittest.SkipTest("real Neuron conformance requires Java 21")

        cls.temp = tempfile.TemporaryDirectory(prefix="neuron-real-v1-")
        cls.data_root = Path(cls.temp.name) / "data"
        cls.log_path = Path(cls.temp.name) / "neuron.log"
        cls.secret = "process-" + secrets.token_hex(24)
        # The worker's start/cancel payload contains lease timestamps.  Keep
        # that semantic request stable across the deliberate process restart;
        # a changed lease is correctly a different idempotency digest.
        cls.loopback_requested_at = datetime.now(timezone.utc).replace(microsecond=0)
        cls.port = cls._free_port()
        cls.base_url = f"http://127.0.0.1:{cls.port}/api/v1/adapter/"
        cls.server_log = cls.log_path.open("w", encoding="utf-8")
        try:
            cls._start_server()
        except Exception:
            cls._stop_server()
            raise

    @classmethod
    def tearDownClass(cls) -> None:
        if hasattr(cls, "server"):
            cls._stop_server()
        log = getattr(cls, "server_log", None)
        if log is not None:
            log.close()
        temp = getattr(cls, "temp", None)
        if temp is not None:
            temp.cleanup()

    def test_existing_workers_use_the_real_neuron_operation_boundary(self) -> None:
        python_result, java_result = self._run_workers()

        self.assertEqual(python_result.returncode, 0,
                         python_result.stdout + python_result.stderr + "\nSERVER:\n" + self._log_tail())
        self.assertEqual(java_result.returncode, 0,
                         java_result.stdout + java_result.stderr + "\nSERVER:\n" + self._log_tail())
        self._assert_summary(python_result.stdout, "python-real")
        self._assert_summary(java_result.stdout, "java-loopback")
        self.assertNotIn(self.secret, python_result.stdout + python_result.stderr)
        self.assertNotIn(self.secret, java_result.stdout + java_result.stderr)

        executors = self._get_json("/api/v1/executors", adapter=False)
        listed = {item["executorId"] for item in executors["items"]}
        self.assertTrue({"python-real", "java-loopback"}.issubset(listed), listed)
        self.assertTrue(all(item["status"] == "AVAILABLE" for item in executors["items"]
                            if item["executorId"] in {"python-real", "java-loopback"}))

        handshake = self._get_json("/api/v1/system/adapter-handshake", adapter=False)
        self.assertEqual(handshake["schemaVersion"], "1.0")
        self.assertIn("executor-local-builtin", handshake["adapters"])

        metrics = self._get_json("/api/v1/adapter/__metrics", adapter=False)
        self.assertEqual(metrics["boundHost"], "127.0.0.1")
        self.assertIn("python-real", metrics["registered"])
        self.assertIn("java-loopback", metrics["registered"])
        for operation in ("describe", "register", "health", "start", "events", "cancel", "result"):
            self.assertGreaterEqual(metrics["operations"].get(operation, 0), 2, operation)

    def test_durable_operation_and_run_facts_survive_real_server_restart(self) -> None:
        # Run one round even when this test is selected in isolation.  The
        # second round after restart must replay the same durable facts rather
        # than relying on the old process' operation map.
        before_python, before_java = self._run_workers()
        self.assertEqual(before_python.returncode, 0,
                         before_python.stdout + before_python.stderr + "\nSERVER:\n" + self._log_tail())
        self.assertEqual(before_java.returncode, 0,
                         before_java.stdout + before_java.stderr + "\nSERVER:\n" + self._log_tail())
        self._assert_summary(before_python.stdout, "python-real")
        self._assert_summary(before_java.stdout, "java-loopback")

        self._restart_server()
        after_python, after_java = self._run_workers()
        self.assertEqual(after_python.returncode, 0,
                         after_python.stdout + after_python.stderr + "\nSERVER:\n" + self._log_tail())
        self.assertEqual(after_java.returncode, 0,
                         after_java.stdout + after_java.stderr + "\nSERVER:\n" + self._log_tail())
        self._assert_summary(after_python.stdout, "python-real")
        self._assert_summary(after_java.stdout, "java-loopback")

        metrics = self._get_json("/api/v1/adapter/__metrics", adapter=False)
        self.assertTrue(metrics["durableLedger"])
        self.assertEqual(metrics["canonicalBridge"], "LINKED_WHEN_RUN_EXISTS")
        self.assertGreaterEqual(metrics["knownRuns"], 4)
        for operation in ("describe", "register", "health", "start", "events", "cancel", "result"):
            self.assertGreaterEqual(metrics["operations"].get(operation, 0), 2, operation)

    def test_real_boundary_rejects_bad_auth_and_accepts_unknown_optional_fields(self) -> None:
        wrong_request = Request(
            f"http://127.0.0.1:{self.port}/api/v1/adapter/describe",
            data=b"{}",
            method="POST",
            headers={"Content-Type": "application/json", "Authorization": "Bearer wrong-session"},
        )
        with self.assertRaises(HTTPError) as failure:
            urlopen(wrong_request, timeout=4)
        self.assertEqual(failure.exception.code, 401)
        body = json.loads(failure.exception.read().decode("utf-8"))
        self.assertEqual(body["payload"]["error"]["code"], "SESSION_INVALID")
        self.assertNotIn("wrong-session", json.dumps(body))

        request_id = "request-real-optional"
        trace_id = "trace-real-optional"
        descriptor = {
            "executorId": "optional-fixture",
            "adapterType": "python-optional",
            "protocolVersion": "1.0",
            "capabilities": [{
                "capabilityId": "cap-optional",
                "name": "optional fields",
                "schemaVersion": "1.0",
                "operations": ["process"],
                "minimumGovernance": "MANAGED",
                "futureCapabilityField": "ignored",
            }],
            "flags": ["CANCEL", "EVENTS"],
            "limits": {"maxConcurrentRuns": 1, "maxEventBatch": 8, "maxBudgetMillis": 30_000},
            "governance": {
                "declaredLevel": "MANAGED",
                "verificationStatus": "UNVERIFIED",
                "verificationMethod": "NONE",
                "evidenceCodes": [],
                "evidenceRefs": [],
            },
            "futureOptionalField": {"reader": "must ignore"},
        }
        wire = {"schemaVersion": "1.0", "messageType": "describe.request",
                "payload": {"requestId": request_id, "traceId": trace_id, **descriptor}}
        request = Request(
            f"http://127.0.0.1:{self.port}/api/v1/adapter/describe",
            data=json.dumps(wire, separators=(",", ":")).encode("utf-8"),
            method="POST",
            headers={"Accept": "application/json", "Content-Type": "application/json",
                     "Authorization": "Bearer " + self.secret,
                     "X-Request-Id": request_id, "X-Trace-Id": trace_id},
        )
        with urlopen(request, timeout=4) as response:
            decoded = json.loads(response.read().decode("utf-8"))
        self.assertEqual(decoded["messageType"], "describe.response")
        self.assertEqual(decoded["payload"]["executorId"], "optional-fixture")
        self.assertTrue(decoded["payload"]["accepted"])

    @staticmethod
    def _free_port() -> int:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
            listener.bind(("127.0.0.1", 0))
            return int(listener.getsockname()[1])

    @classmethod
    def _start_server(cls) -> None:
        environment = os.environ.copy()
        environment["AIOS_GATEWAY_SECRET"] = cls.secret
        environment["OPENAI_API_KEY"] = ""
        environment["MULTIMODAL_API_KEY"] = ""
        environment["SERPER_API_KEY"] = ""
        environment["PYTHONPATH"] = str(cls.python_root) + os.pathsep + environment.get("PYTHONPATH", "")
        cls.server = subprocess.Popen(
            [cls.java, "-jar", str(cls.jar), "--profile=local", "--auth-mode=token",
             "--bind-address=127.0.0.1", "--port", str(cls.port), "--data-root", str(cls.data_root)],
            cwd=cls.java_root,
            env=environment,
            stdin=subprocess.PIPE,
            stdout=cls.server_log,
            stderr=subprocess.STDOUT,
            text=True,
        )
        cls._wait_for_health()

    @classmethod
    def _restart_server(cls) -> None:
        cls._stop_server()
        log = getattr(cls, "server_log", None)
        if log is not None:
            log.close()
        cls.server_log = cls.log_path.open("a", encoding="utf-8")
        cls._start_server()

    def _run_workers(self) -> tuple[subprocess.CompletedProcess[str], subprocess.CompletedProcess[str]]:
        environment = os.environ.copy()
        environment["NEURON_LOOPBACK_SECRET"] = self.secret
        environment["NEURON_LOOPBACK_REQUESTED_AT"] = (
            self.loopback_requested_at.isoformat().replace("+00:00", "Z"))
        environment["PYTHONPATH"] = str(self.python_root) + os.pathsep + environment.get("PYTHONPATH", "")
        python_worker = self.python_root / "tests" / "process_worker.py"
        python_result = self._run_worker(
            [sys.executable, str(python_worker), self.base_url, "python-real"],
            self.python_root, environment)

        classpath = str(self.sdk_root / "target" / "test-classes") + os.pathsep + str(self.sdk_root / "target" / "classes")
        java_result = self._run_worker(
            [self.java, "-cp", classpath,
             "com.ouisani.aios.sdk.v1.transport.JavaSdkLoopbackWorker", self.base_url],
            self.sdk_root, environment)
        return python_result, java_result

    @classmethod
    def _wait_for_health(cls) -> None:
        deadline = time.monotonic() + 45
        last_error = "server did not start"
        while time.monotonic() < deadline:
            if cls.server.poll() is not None:
                raise RuntimeError(f"real Neuron exited before health check: {cls._log_tail()}")
            try:
                status, body = cls._request("/api/health", adapter=False)
                if status == 200 and body.get("status") == "ok":
                    return
                last_error = f"health returned HTTP {status}"
            except (HTTPError, URLError, OSError, ValueError) as error:
                last_error = type(error).__name__
            time.sleep(0.2)
        raise RuntimeError(f"{last_error}: {cls._log_tail()}")

    @classmethod
    def _get_json(cls, path: str, *, adapter: bool = True) -> dict:
        status, body = cls._request(path, adapter=adapter)
        if status != 200:
            raise AssertionError(f"GET {path} returned HTTP {status}: {body}")
        return body

    @classmethod
    def _request(cls, path: str, *, adapter: bool) -> tuple[int, dict]:
        url = (cls.base_url + path.removeprefix("/")) if adapter else (
            f"http://127.0.0.1:{cls.port}{path}")
        request = Request(url, headers={"Accept": "application/json",
                                        "Authorization": "Bearer " + cls.secret})
        try:
            with urlopen(request, timeout=4) as response:
                return int(response.status), json.loads(response.read().decode("utf-8"))
        except HTTPError as error:
            body = error.read().decode("utf-8", errors="replace")
            try:
                decoded = json.loads(body)
            except json.JSONDecodeError:
                decoded = {"body": "<non-json>"}
            return int(error.code), decoded

    @classmethod
    def _run_worker(cls, command: list[str], cwd: Path, environment: dict[str, str]) -> subprocess.CompletedProcess[str]:
        return subprocess.run(command, cwd=cwd, env=environment, capture_output=True,
                              text=True, timeout=60, check=False)

    @staticmethod
    def _assert_summary(output: str, executor: str) -> None:
        line = output.strip().splitlines()[-1] if output.strip() else ""
        summary = json.loads(line)
        if summary["executor"] != executor:
            raise AssertionError(summary)
        for key in ("described", "registered", "checkpointUnsupported", "startReplayStable",
                    "cancelReplayStable"):
            if not summary[key]:
                raise AssertionError(summary)
        if (summary["health"], summary["successEvents"], summary["replayEvents"],
                summary["result"], summary["cancel"], summary["cancelEvents"],
                summary["cancelResult"]) != (
                    "AVAILABLE", 3, 0, "SUCCEEDED", "CONFIRMED", 3, "CANCELLED"):
            raise AssertionError(summary)

    @classmethod
    def _stop_server(cls) -> None:
        server = getattr(cls, "server", None)
        if server is None or server.poll() is not None:
            return
        if server.stdin is not None:
            stdin = server.stdin
            try:
                stdin.write("exit\n")
                stdin.flush()
                server.wait(timeout=12)
            except (BrokenPipeError, OSError, subprocess.TimeoutExpired):
                pass
            finally:
                stdin.close()
        if server.poll() is None:
            server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait(timeout=5)

    @classmethod
    def _log_tail(cls) -> str:
        try:
            text = cls.log_path.read_text(encoding="utf-8", errors="replace")
            return "\n".join(text.splitlines()[-12:])
        except OSError:
            return "<log unavailable>"


if __name__ == "__main__":
    unittest.main()
