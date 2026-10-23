from __future__ import annotations

import json
from urllib.request import Request, urlopen
import unittest
from unittest.mock import patch

from tools.fake_control_plane import FakeControlPlane
from tools.neuron_adapter_diagnose import run_diagnostics


class P4SevenToolsTest(unittest.TestCase):
    def test_fake_control_plane_ready_and_schema_do_not_expose_credential(self):
        with FakeControlPlane() as server:
            with urlopen(server.url.rsplit("/api/v1/adapter", 1)[0] + "/ready", timeout=2) as response:
                ready = json.loads(response.read().decode("utf-8"))
            self.assertEqual("READY", ready["status"])
            request = Request(server.url.rsplit("/api/v1/adapter", 1)[0] + "/schema",
                              headers={"Authorization": "Bearer " + server.token})
            with urlopen(request, timeout=2) as response:
                raw = response.read().decode("utf-8")
            self.assertNotIn(server.token, raw)
            self.assertIn("Authorization header only", raw)

    def test_diagnostics_run_all_required_checks(self):
        with patch("sys.stdout"):
            with FakeControlPlane() as server:
                self.assertEqual(0, run_diagnostics(server.url, server.token, json_output=True))


if __name__ == "__main__":
    unittest.main()

