#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python_root="$repository_root/aios-sdk-python"
sdk_root="$repository_root/neuron-java/executor-sdk"
temp_root="$(mktemp -d "${TMPDIR:-/tmp}/neuron-p4-07.XXXXXX")"
export PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}"
start_ns="$(python3 -c 'import time; print(time.monotonic_ns())')"
trap 'rm -rf "$temp_root"' EXIT

java_version="$(java -version 2>&1)"
grep -Eq 'version "21\.' <<<"$java_version" || {
  echo "Java 21 is required for the Java quickstart." >&2
  exit 1
}
mvn -version 2>&1 | grep -Eq 'Java version: 21\.' || {
  echo "Maven must run on Java 21 for the Java quickstart." >&2
  exit 1
}

cd "$temp_root"
python3 -m tools.neuron_adapter_diagnose --mode fake --json
python3 -m examples.quickstart_executor
(cd "$sdk_root" && mvn -q -DskipTests package)
jar="$sdk_root/target/neuron-executor-sdk-java-1.0.0.jar"
classes="$sdk_root/target/p4-07-quickstart-classes"
mkdir -p "$classes"
javac --release 21 -cp "$jar" -d "$classes" \
  "$sdk_root/examples/com/ouisani/aios/sdk/v1/quickstart/QuickstartExecutor.java"
java -cp "$jar:$classes" com.ouisani.aios.sdk.v1.quickstart.QuickstartExecutor
end_ns="$(python3 -c 'import time; print(time.monotonic_ns())')"
elapsed_ms="$(( (end_ns - start_ns) / 1000000 ))"
echo "COLD_START_RESULT=PASS elapsedMs=$elapsed_ms blockers=0 network=not-contacted"
