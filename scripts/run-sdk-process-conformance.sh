#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
java_root="$repository_root/neuron-java"
sdk_root="$java_root/executor-sdk"
python_root="$repository_root/aios-sdk-python"

java_version="$(java -version 2>&1 || true)"
if ! grep -Eq 'version "21\.' <<<"$java_version"; then
  echo "Java 21 is required; set PATH/JAVA_HOME for this process only." >&2
  exit 1
fi
maven_version="$(mvn -version 2>&1)"
if ! grep -Eq 'Java version: 21\.' <<<"$maven_version"; then
  echo "Maven must run on Java 21; review JAVA_HOME/PATH before retrying." >&2
  exit 1
fi
printf '%s\n' "$maven_version"

(cd "$repository_root" && mvn -q -pl neuron-java/executor-sdk -am -DskipTests test-compile)
(cd "$sdk_root" && mvn -q "-Dtest=HttpTransportContractTest,SdkArchitectureTest" test)
(cd "$python_root" && python -m unittest tests.process_conformance -v)

echo "SDK process conformance passed using loopback-only child processes"
