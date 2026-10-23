#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repository_root"

java_version="$(java -version 2>&1 || true)"
[[ "$java_version" == *'version "21.'* ]] || {
  echo "Java 21 is required; set PATH/JAVA_HOME for this process only." >&2
  exit 2
}
maven_version="$(mvn -version 2>&1)"
[[ "$maven_version" == *'Java version: 21.'* ]] || {
  echo "Maven must run on Java 21; review JAVA_HOME/PATH." >&2
  exit 2
}

mvn -q -pl neuron-java -am \
  '-Dtest=P4ConformanceKitIntegrationTest' \
  '-Dsurefire.failIfNoSpecifiedTests=false' test

report_root="$repository_root/neuron-java/target/conformance/p4-04"
for name in builtin-query-agent http-python-compatible java-reference-sdk; do
  test -f "$report_root/$name.json" || {
    echo "missing machine-readable report: $report_root/$name.json" >&2
    exit 1
  }
done
cat "$report_root/summary.md"
