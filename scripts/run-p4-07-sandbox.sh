#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python_root="$repository_root/aios-sdk-python"
export PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}"

cd "$python_root"
python3 --version
python3 -m tools.neuron_adapter_diagnose --mode fake --json
python3 -m examples.quickstart_executor
echo "PASS: loopback-only P4-07 sandbox and Python quickstart"

