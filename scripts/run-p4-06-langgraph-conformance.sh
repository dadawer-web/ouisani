#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python_root="$repository_root/aios-sdk-python"

java_version="$(java -version 2>&1)"
grep -Eq 'version "21\.' <<<"$java_version" || {
  echo "Java 21 is required; adjust PATH/JAVA_HOME for this process only." >&2
  exit 1
}
mvn_version="$(mvn -version 2>&1)"
grep -Eq 'Java version: 21\.' <<<"$mvn_version" || {
  echo "Maven must run on Java 21." >&2
  exit 1
}
python_cmd="${PYTHON:-}"
if [[ -z "$python_cmd" ]]; then python_cmd="$(command -v python3 || command -v python)"; fi
"$python_cmd" --version | grep -Eq '^Python 3\.' || {
  echo "Python 3 is required for the optional LangGraph adapter conformance." >&2
  exit 1
}
PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}" "$python_cmd" -c 'import langgraph; print("LangGraph optional dependency is available")'

(cd "$python_root" && PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}" \
  "$python_cmd" -m unittest tests.test_langgraph_adapter -v)
(cd "$repository_root" && mvn -q -pl neuron-java -am \
  -Dtest=P4LangGraphAdapterConformanceTest -Dsurefire.failIfNoSpecifiedTests=false test)

echo "Report: neuron-java/target/conformance/p4-06/langgraph-process.json"
echo "PASS: LangGraph adapter reached the certified MANAGED level; GOVERNED and RECOVERABLE remain intentionally unclaimed."
