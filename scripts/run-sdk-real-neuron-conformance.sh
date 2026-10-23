#!/usr/bin/env bash
set -euo pipefail

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
java_root="$repository_root/neuron-java"
python_root="$repository_root/aios-sdk-python"

java_version="$(java -version 2>&1)"
grep -Eq 'version "21\.' <<<"$java_version" || {
  echo "Java 21 is required; adjust PATH for this process only." >&2
  exit 1
}
maven_version="$(mvn -version 2>&1)"
grep -Eq 'Java version: 21\.' <<<"$maven_version" || {
  echo "Maven must run on Java 21." >&2
  exit 1
}

(cd "$repository_root" && mvn -q -pl neuron-java -am -DskipTests package)
(cd "$python_root" && JAVA="$(command -v java)" PYTHONPATH="$python_root${PYTHONPATH:+:$PYTHONPATH}" \
  python -m unittest tests.real_neuron_conformance -v)

echo "PASS: Java/Python workers completed against the real Neuron local v1 operation boundary"
