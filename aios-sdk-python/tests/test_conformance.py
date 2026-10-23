"""Cross-language fixture conformance against the Java v1 golden files."""

import json
from pathlib import Path
import unittest

from neuron_executor_v1 import SCHEMA_VERSION, WireMessage


class CrossLanguageConformanceTests(unittest.TestCase):
    def test_java_typescript_and_python_fixtures_are_identical(self):
        repository = Path(__file__).resolve().parents[2]
        java_dir = repository / "neuron-java" / "src" / "main" / "resources" / "contracts" / "agent-adapter" / "v1" / "golden"
        fixture_roots = (
            repository / "docs" / "contracts" / "fixtures" / "typescript" / "agent-adapter-v1",
            repository / "docs" / "contracts" / "fixtures" / "python" / "agent-adapter-v1",
        )
        java_files = sorted(java_dir.glob("*.json"))
        self.assertEqual(len(java_files), 6)
        for java_file in java_files:
            expected = json.loads(java_file.read_text(encoding="utf-8"))
            self.assertEqual(expected["schemaVersion"], SCHEMA_VERSION)
            for fixture_root in fixture_roots:
                fixture = fixture_root / java_file.name
                self.assertTrue(fixture.is_file(), str(fixture))
                self.assertEqual(expected, json.loads(fixture.read_text(encoding="utf-8")),
                                 str(fixture))

    def test_public_fixture_shape_has_no_credential_or_java_internal_name(self):
        repository = Path(__file__).resolve().parents[2]
        roots = [
            repository / "neuron-java" / "src" / "main" / "resources" / "contracts" / "agent-adapter" / "v1" / "golden",
            repository / "docs" / "contracts" / "fixtures" / "python" / "agent-adapter-v1",
        ]
        forbidden = ("AIOS-SUPER-SECRET-KEY", "?token=", "com.ouisani", "Throwable")
        for root in roots:
            for fixture in root.glob("*.json"):
                text = fixture.read_text(encoding="utf-8")
                for value in forbidden:
                    self.assertNotIn(value, text, str(fixture))

    def test_response_fixtures_round_trip_through_sdk_wire_model(self):
        repository = Path(__file__).resolve().parents[2]
        golden = repository / "neuron-java" / "src" / "main" / "resources" / "contracts" / "agent-adapter" / "v1" / "golden"
        for name in ("describe-response.json", "events-response.json",
                     "result-response.json", "unsupported-checkpoint-response.json"):
            expected = json.loads((golden / name).read_text(encoding="utf-8"))
            message = WireMessage.from_dict(expected, expected_type=expected["messageType"])
            self.assertEqual(message.to_dict(), expected, name)


if __name__ == "__main__":
    unittest.main()
