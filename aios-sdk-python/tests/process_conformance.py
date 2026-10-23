"""Cross-process Java/Python SDK transport conformance against a loopback peer."""

from __future__ import annotations

import json
from pathlib import Path
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.request import Request, urlopen

from neuron_executor_v1 import AuthenticationError, HttpTransport, RequestContext, SecretRef


class ProcessConformanceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.repository = Path(__file__).resolve().parents[2]
        cls.python_root = cls.repository / "aios-sdk-python"
        cls.sdk_root = cls.repository / "neuron-java" / "executor-sdk"
        cls.java_worker = cls.sdk_root / "target" / "test-classes" / "com" / "ouisani" / "aios" / "sdk" / "v1" / "transport" / "JavaSdkLoopbackWorker.class"
        if not cls.java_worker.is_file():
            raise unittest.SkipTest("build the independent executor-sdk test worker before process conformance")
        cls.secret = "loopback-" + secrets.token_hex(16)
        cls.temp = tempfile.TemporaryDirectory(prefix="neuron-loopback-")
        cls.ready_file = Path(cls.temp.name) / "ready.json"
        server_script = cls.python_root / "tests" / "loopback_control_plane.py"
        environment = os.environ.copy()
        environment["NEURON_LOOPBACK_SECRET"] = cls.secret
        cls.server = subprocess.Popen(
            [sys.executable, str(server_script), "--port", "0", "--ready-file", str(cls.ready_file)],
            cwd=cls.python_root,
            env=environment,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline and not cls.ready_file.exists():
            if cls.server.poll() is not None:
                stdout, stderr = cls.server.communicate(timeout=2)
                raise RuntimeError(f"loopback server failed: {stdout} {stderr}")
            time.sleep(0.05)
        if not cls.ready_file.exists():
            cls._stop_process(cls.server)
            raise RuntimeError("loopback server did not become ready")
        ready = json.loads(cls.ready_file.read_text(encoding="utf-8"))
        if ready.get("host") != "127.0.0.1":
            cls._stop_process(cls.server)
            raise RuntimeError("conformance peer was not bound to loopback")
        cls.base_url = f"http://127.0.0.1:{int(ready['port'])}/"

    @classmethod
    def tearDownClass(cls):
        server = getattr(cls, "server", None)
        if server is not None:
            cls._stop_process(server)
        temp = getattr(cls, "temp", None)
        if temp is not None:
            temp.cleanup()

    def test_java_and_python_workers_complete_the_same_v1_lifecycle(self):
        python_worker = self.python_root / "tests" / "process_worker.py"
        environment = os.environ.copy()
        environment["NEURON_LOOPBACK_SECRET"] = self.secret
        environment["PYTHONPATH"] = str(self.python_root) + os.pathsep + environment.get("PYTHONPATH", "")
        python_result = self._run_process(
            [sys.executable, str(python_worker), self.base_url, "python-loopback"],
            cwd=self.python_root,
            env=environment,
        )
        java_command = os.environ.get("JAVA") or shutil.which("java")
        self.assertIsNotNone(java_command, "Java 21 executable is required")
        classpath = str(self.sdk_root / "target" / "test-classes") + os.pathsep + str(self.sdk_root / "target" / "classes")
        java_result = self._run_process(
            [java_command, "-cp", classpath,
             "com.ouisani.aios.sdk.v1.transport.JavaSdkLoopbackWorker", self.base_url],
            cwd=self.sdk_root,
            env=environment,
        )
        self.assertEqual(python_result.returncode, 0,
                         python_result.stdout + python_result.stderr)
        self.assertEqual(java_result.returncode, 0,
                         java_result.stdout + java_result.stderr)
        self._assert_summary(python_result.stdout, "python-loopback")
        self._assert_summary(java_result.stdout, "java-loopback")
        self.assertNotIn(self.secret, python_result.stdout + python_result.stderr)
        self.assertNotIn(self.secret, java_result.stdout + java_result.stderr)

        metrics = self._get_metrics()
        self.assertEqual(metrics["boundHost"], "127.0.0.1")
        self.assertIn("java-loopback", metrics["registered"])
        self.assertIn("python-loopback", metrics["registered"])
        for operation in ("describe", "register", "health", "start", "events", "cancel", "result"):
            self.assertGreaterEqual(metrics["operations"].get(operation, 0), 2, operation)

    def test_authentication_and_unknown_optional_fields_stay_inside_v1_boundary(self):
        wrong = HttpTransport(
            self.base_url,
            secret_ref=SecretRef("loopback-session"),
            secret_resolver=lambda _ref: "wrong-session-secret",
        )
        with self.assertRaises(AuthenticationError):
            wrong.request("health", {"executorId": "unknown"}, timeout=2,
                           context=RequestContext("request-auth", "trace-auth"))
        wrong.close()

        # Register a small public descriptor for this test independently of
        # test ordering; the optional-field assertion must reach the protocol
        # reader rather than fail at the application scope check.
        register_body = {
            "schemaVersion": "1.0",
            "messageType": "register.request",
            "payload": {
                "requestId": "request-register-fixture",
                "traceId": "trace-register-fixture",
                "executorId": "python-auth-fixture",
                "adapterType": "python-auth-fixture",
                "protocolVersion": "1.0",
                "capabilities": [{"capabilityId": "text.process", "name": "structured text",
                                   "schemaVersion": "1.0", "operations": ["process"],
                                   "minimumGovernance": "MANAGED"}],
                "flags": ["EVENTS", "CANCEL"],
                "governance": {"declaredLevel": "MANAGED", "verificationStatus": "UNVERIFIED",
                                "verificationMethod": "NONE", "evidenceCodes": [], "evidenceRefs": []},
                "limits": {"maxConcurrentRuns": 4, "maxEventBatch": 64, "maxBudgetMillis": 300000},
            },
        }
        self._post_wire("register", register_body)

        body = {
            "schemaVersion": "1.0",
            "messageType": "health.request",
            "payload": {
                "requestId": "request-unknown",
                "traceId": "trace-unknown",
                "executorId": "python-auth-fixture",
                "observedAt": "2026-08-29T00:00:00Z",
                "state": "AVAILABLE",
                "load": 0.0,
                "futureOptionalField": "accepted-by-v1-reader",
            },
        }
        request = Request(
            self.base_url + "health",
            data=json.dumps(body, separators=(",", ":")).encode("utf-8"),
            method="POST",
            headers={
                "Accept": "application/json",
                "Content-Type": "application/json",
                "Authorization": "Bearer " + self.secret,
                "X-Request-Id": "request-unknown",
                "X-Trace-Id": "trace-unknown",
            },
        )
        with urlopen(request, timeout=3) as response:
            decoded = json.loads(response.read().decode("utf-8"))
        self.assertEqual(decoded["schemaVersion"], "1.0")
        self.assertEqual(decoded["messageType"], "health.response")
        self.assertEqual(decoded["payload"]["requestId"], "request-unknown")

    def _post_wire(self, operation, body):
        request = Request(
            self.base_url + operation,
            data=json.dumps(body, separators=(",", ":")).encode("utf-8"),
            method="POST",
            headers={
                "Accept": "application/json",
                "Content-Type": "application/json",
                "Authorization": "Bearer " + self.secret,
                "X-Request-Id": body["payload"]["requestId"],
                "X-Trace-Id": body["payload"]["traceId"],
            },
        )
        with urlopen(request, timeout=3) as response:
            return json.loads(response.read().decode("utf-8"))

    def _get_metrics(self):
        request = Request(self.base_url + "__metrics", headers={"Authorization": "Bearer " + self.secret})
        with urlopen(request, timeout=3) as response:
            return json.loads(response.read().decode("utf-8"))

    @staticmethod
    def _run_process(command, *, cwd, env):
        try:
            return subprocess.run(command, cwd=cwd, env=env, capture_output=True,
                                  text=True, timeout=30, check=False)
        except subprocess.TimeoutExpired as error:
            raise AssertionError(f"process timed out: {command}") from error

    def _assert_summary(self, output: str, executor: str):
        self.assertTrue(output.strip(), executor)
        line = output.strip().splitlines()[-1]
        try:
            summary = json.loads(line)
        except json.JSONDecodeError as error:
            self.fail(f"{executor} worker did not emit JSON summary: {output!r}")
        self.assertEqual(summary["executor"], executor)
        self.assertTrue(summary["described"])
        self.assertTrue(summary["registered"])
        self.assertEqual(summary["health"], "AVAILABLE")
        self.assertTrue(summary["checkpointUnsupported"])
        self.assertTrue(summary["startReplayStable"])
        self.assertEqual(summary["successEvents"], 3)
        self.assertEqual(summary["replayEvents"], 0)
        self.assertEqual(summary["result"], "SUCCEEDED")
        self.assertEqual(summary["cancel"], "CONFIRMED")
        self.assertTrue(summary["cancelReplayStable"])
        self.assertEqual(summary["cancelEvents"], 3)
        self.assertEqual(summary["cancelResult"], "CANCELLED")

    @staticmethod
    def _stop_process(process):
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)


if __name__ == "__main__":
    unittest.main()
