#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
UI_ROOT="$(cd "$PROJECT_ROOT/../neuron-workflow-ui" && pwd)"
OUTPUT_DIRECTORY="${1:-$PROJECT_ROOT/target/local-alpha-release}"

fail() {
  node -e 'console.log(JSON.stringify({status:"BLOCKED",code:process.argv[1],message:process.argv[2],remediation:process.argv[3]}))' "$1" "$2" "$3"
  exit 1
}
[[ ! -e "$OUTPUT_DIRECTORY" ]] || fail "RELEASE_TARGET_EXISTS" "发行目录已存在" "指定新的空路径；脚本不会覆盖既有目录。"
[[ -f "$PROJECT_ROOT/target/aios.jar" ]] || fail "JAR_NOT_BUILT" "找不到 target/aios.jar" "执行 mvn -DskipTests package 后重试。"
[[ -f "$UI_ROOT/dist/index.html" ]] || fail "FRONTEND_NOT_BUILT" "找不到 web dist/index.html" "执行 npm run build 后重试。"

mkdir -p "$OUTPUT_DIRECTORY"/{server,web,config,migrations,examples,notices}
cp "$PROJECT_ROOT/target/aios.jar" "$OUTPUT_DIRECTORY/server/aios.jar"
cp -R "$UI_ROOT/dist/." "$OUTPUT_DIRECTORY/web/"
cp "$PROJECT_ROOT/examples/config.template.properties" "$OUTPUT_DIRECTORY/config/config.template.properties"
cp "$PROJECT_ROOT/examples/README.md" "$OUTPUT_DIRECTORY/examples/README.md"
cp "$PROJECT_ROOT/scripts/local-http-adapter-stub.mjs" "$OUTPUT_DIRECTORY/examples/local-http-adapter-stub.mjs"
cp "$PROJECT_ROOT/migrations/README.md" "$OUTPUT_DIRECTORY/migrations/README.md"
cp "$PROJECT_ROOT/src/main/java/com/ouisani/aios/core/persistence/sqlite/"*Migrations.java "$OUTPUT_DIRECTORY/migrations/"
cp "$PROJECT_ROOT/notices/NOTICE.txt" "$OUTPUT_DIRECTORY/notices/NOTICE.txt"
cat > "$OUTPUT_DIRECTORY/README.md" <<'EOF'
# Neuron Local Alpha

This is a clean local release. The built-in fixed read-only path is GOVERNED;
the optional loopback HTTP reference adapter is MANAGED and is a local stub,
not a real provider. Checkpoint/Resume and automatic replacement are not part
of this release.

No database, runtime log, session, continuation, workspace, credential, paper,
research corpus, or user record is included.
EOF

if find "$OUTPUT_DIRECTORY" -type f | grep -E '(^|/)(\.env|\.aios|workspaces?|continuations?|.*\.(sqlite3?|db|log|wal|shm))$|paper|research' >/tmp/neuron-release-forbidden.$$; then
  rm -f /tmp/neuron-release-forbidden.$$
  fail "RELEASE_SCAN_FAILED" "发行物包含禁止路径" "生成新的空发行目录并修复来源；脚本不清理既有目录。"
fi
rm -f /tmp/neuron-release-forbidden.$$
if grep -R -nE 'AIOS-SUPER-SECRET-KEY|[?&]token=|Bearer[[:space:]]+[A-Za-z0-9._~-]{20,}|OPENAI_API_KEY[[:space:]]*=[[:space:]]*[^<[:space:]]' "$OUTPUT_DIRECTORY" >/tmp/neuron-release-secret.$$ 2>/dev/null; then
  rm -f /tmp/neuron-release-secret.$$
  fail "RELEASE_SECRET_SCAN_FAILED" "发行物包含疑似凭据或 URL token" "移除凭据后使用新的输出目录重试。"
fi
rm -f /tmp/neuron-release-secret.$$
find "$OUTPUT_DIRECTORY" -type f ! -name SHA256SUMS.txt -print0 | sort -z | xargs -0 sha256sum > "$OUTPUT_DIRECTORY/SHA256SUMS.txt"
COUNT="$(wc -l < "$OUTPUT_DIRECTORY/SHA256SUMS.txt" | tr -d ' ')"
node -e 'console.log(JSON.stringify({status:"PASS",code:"LOCAL_ALPHA_RELEASE_CREATED",directory:process.argv[1],files:Number(process.argv[2]),manifest:process.argv[1]+"/SHA256SUMS.txt"}))' "$OUTPUT_DIRECTORY" "$COUNT"
