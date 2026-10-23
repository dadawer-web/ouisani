#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python_root="$repository_root/aios-sdk-python"

java_version="$(java -version 2>&1)"
grep -Eq 'version "21\.' <<<"$java_version" || {
  echo "Java 21 is required; adjust PATH/JAVA_HOME for this process only." >&2
  exit 1
}
maven_version="$(mvn -version 2>&1)"
grep -Eq 'Java version: 21\.' <<<"$maven_version" || {
  echo "Maven must run on Java 21." >&2
  exit 1
}
python_cmd="${PYTHON:-}"
if [[ -z "$python_cmd" ]]; then
  python_cmd="$(command -v python3 || command -v python)"
fi
"$python_cmd" --version | grep -Eq '^Python 3\.' || {
  echo "Python 3 is required for independent process conformance." >&2
  exit 1
}

echo "Compiling the independent Java SDK worker"
(cd "$repository_root" && mvn -q -pl neuron-java/executor-sdk -am -DskipTests test-compile)

echo "Running Java production MCP client against an independent Python MCP process"
(cd "$repository_root" && mvn -q -pl neuron-java -am \
  -Dtest=McpPythonProcessConformanceTest -Dsurefire.failIfNoSpecifiedTests=false test)

echo "Packaging the real Neuron local control plane"
(cd "$repository_root" && mvn -q -pl neuron-java -am -DskipTests package)

echo "Running an independent Python Executor process against the real Neuron Jar"
(cd "$python_root" && JAVA="$(command -v java)" \
  PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}" \
  "$python_cmd" -m unittest tests.real_neuron_conformance -v)

echo "PASS: independent MCP and Python Executor processes completed against canonical v1 boundaries"
