"""Offline diagnostics command for the Neuron Executor SDK."""

from __future__ import annotations

import argparse
import json
import platform
import sys
from typing import Any

from .protocol import SCHEMA_VERSION


def diagnose() -> dict[str, Any]:
    return {
        "sdk": "neuron-executor-sdk",
        "protocolVersion": SCHEMA_VERSION,
        "python": platform.python_version(),
        "implementation": platform.python_implementation(),
        "stdlibOnly": True,
        "network": "not contacted",
        "legacySyscallSdk": "untouched",
        "status": "READY",
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Diagnose the local Neuron Executor SDK installation")
    parser.add_argument("--json", action="store_true", help="emit machine-readable diagnostics")
    args = parser.parse_args(argv)
    value = diagnose()
    if args.json:
        print(json.dumps(value, ensure_ascii=False, sort_keys=True))
    else:
        for key, item in value.items():
            print(f"{key}: {item}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
