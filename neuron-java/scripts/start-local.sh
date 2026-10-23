#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
UI_ROOT="$(cd "$PROJECT_ROOT/../neuron-workflow-ui" && pwd)"
JAR_PATH="$PROJECT_ROOT/target/aios.jar"
PORT="${PORT:-8080}"
HTTP_STUB_PORT="${HTTP_STUB_PORT:-18181}"
DATA_ROOT="${AIOS_DATA_ROOT:-${XDG_DATA_HOME:-$HOME/.local/share}/neuron/data}"
FRONTEND_URL="${FRONTEND_URL:-http://localhost:5173/}"
NO_HTTP_STUB="${NO_HTTP_STUB:-false}"
NO_FRONTEND_CHECK="${NO_FRONTEND_CHECK:-false}"
RUNTIME_ROOT="$DATA_ROOT/.neuron-local"
PID_FILE="$RUNTIME_ROOT/pids.json"

emit() {
  node -e 'console.log(JSON.stringify(JSON.parse(process.argv[1])))' "$1"
}

fail() {
  local code="$1" message="$2" remediation="$3"
  if [[ -n "${STUB_PID:-}" ]] && kill -0 "$STUB_PID" 2>/dev/null; then kill "$STUB_PID" 2>/dev/null || true; fi
  if [[ -n "${SERVER_PID:-}" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then kill "$SERVER_PID" 2>/dev/null || true; fi
  emit "$(node -e 'console.log(JSON.stringify({status:"BLOCKED",code:process.argv[1],message:process.argv[2],remediation:process.argv[3]}))' "$code" "$message" "$remediation")"
  exit 1
}

if [[ "${1:-}" == "--stop" ]]; then
  if [[ ! -f "$PID_FILE" ]]; then
    emit '{"status":"NOT_FOUND","code":"LOCAL_PID_FILE_NOT_FOUND"}'
    exit 0
  fi
  while read -r pid; do
    [[ "$pid" =~ ^[0-9]+$ ]] || continue
    if kill -0 "$pid" 2>/dev/null; then kill "$pid"; fi
  done < <(node -e 'const x=require(process.argv[1]); for (const p of x.processes||[]) console.log(p.pid)' "$PID_FILE")
  emit "$(node -e 'console.log(JSON.stringify({status:"PASS",code:"LOCAL_PROCESSES_STOPPED",dataRoot:process.argv[1]}))' "$DATA_ROOT")"
  exit 0
fi

[[ "$PORT" =~ ^[0-9]+$ ]] && (( PORT >= 1024 && PORT <= 65535 )) || fail "INVALID_PORT" "后端端口无效" "设置 PORT 为 1024-65535 之间的未占用端口。"
if [[ "$NO_HTTP_STUB" != "true" ]]; then
  [[ "$HTTP_STUB_PORT" =~ ^[0-9]+$ ]] && (( HTTP_STUB_PORT >= 1024 && HTTP_STUB_PORT <= 65535 )) || fail "INVALID_HTTP_STUB_PORT" "HTTP stub 端口无效" "设置 HTTP_STUB_PORT 为 1024-65535 之间的未占用端口。"
fi

JAVA_PATH="$(command -v -a java 2>/dev/null | head -n 1 || true)"
MVN_PATH="$(command -v -a mvn 2>/dev/null | head -n 1 || true)"
NODE_PATH="$(command -v -a node 2>/dev/null | head -n 1 || true)"
NPM_PATH="$(command -v -a npm 2>/dev/null | head -n 1 || true)"
[[ -n "$JAVA_PATH" ]] || fail "JAVA_NOT_FOUND" "PATH 中没有 java" "将 Java 21 的 bin 目录置于 PATH 首位后重试。"
[[ -n "$MVN_PATH" ]] || fail "MAVEN_NOT_FOUND" "PATH 中没有 Maven" "安装 Maven 3.9+ 或将其加入 PATH。"
[[ -n "$NODE_PATH" && -n "$NPM_PATH" ]] || fail "NODE_TOOLCHAIN_NOT_FOUND" "PATH 中缺少 node 或 npm" "使用 Node 20.19+、22.13+ 或 24+。"

JAVA_VERSION_TEXT="$($JAVA_PATH -version 2>&1)"
JAVA_MAJOR="$(printf '%s\n' "$JAVA_VERSION_TEXT" | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -n1)"
[[ "$JAVA_MAJOR" == "21" ]] || fail "JAVA_VERSION_UNSUPPORTED" "直接 java 不是 Java 21" "调整 PATH 首项到 Java 21。"
MVN_JAVA_MAJOR="$("$MVN_PATH" -version 2>&1 | sed -nE 's/.*Java version: ([0-9]+).*/\1/p' | head -n1)"
[[ "$MVN_JAVA_MAJOR" == "21" ]] || fail "MAVEN_JVM_UNSUPPORTED" "Maven 未使用 Java 21" "在当前进程设置 JAVA_HOME/PATH 到 Java 21；不要修改全局环境。"
NODE_VERSION="$($NODE_PATH --version)"
NPM_VERSION="$($NPM_PATH --version)"
NODE_OK="$($NODE_PATH -e 'const [major,minor]=process.versions.node.split(".").map(Number); process.stdout.write(String((major===20&&minor>=19)||(major===22&&minor>=13)||major>=24))')"
[[ "$NODE_OK" == "true" ]] || fail "NODE_VERSION_UNSUPPORTED" "Node $NODE_VERSION 不满足 lockfile engine" "使用 Node 20.19+、22.13+ 或 24+；禁止 --force/--ignore-engines。"
NPM_MAJOR="${NPM_VERSION%%.*}"
(( NPM_MAJOR >= 10 )) || fail "NPM_VERSION_UNSUPPORTED" "npm $NPM_VERSION 低于 10" "使用 npm 10+。"

[[ -f "$JAR_PATH" ]] || fail "JAR_NOT_BUILT" "找不到 $JAR_PATH" "执行 mvn -DskipTests package 后重试。"
if [[ "$NO_FRONTEND_CHECK" != "true" && ! -f "$UI_ROOT/dist/index.html" ]]; then
  fail "FRONTEND_NOT_BUILT" "找不到前端 dist/index.html" "执行 npm run build，或设置 NO_FRONTEND_CHECK=true。"
fi

mkdir -p "$RUNTIME_ROOT"
if [[ "$NO_HTTP_STUB" != "true" ]]; then
  if (exec 3<>"/dev/tcp/127.0.0.1/$HTTP_STUB_PORT") 2>/dev/null; then exec 3>&-; fail "HTTP_STUB_PORT_IN_USE" "HTTP stub 端口已被占用" "设置 HTTP_STUB_PORT 为其他端口。"; fi
fi
if (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; then exec 3>&-; fail "PORT_IN_USE" "后端端口已被占用" "设置 PORT 为其他端口。"; fi

SECRET=""
if [[ "$NO_HTTP_STUB" != "true" ]]; then
  SECRET="$($NODE_PATH -e 'const c=require("node:crypto"); process.stdout.write(c.randomBytes(32).toString("hex"))')"
  AIOS_HTTP_STUB_SECRET="$SECRET" AIOS_HTTP_STUB_PORT="$HTTP_STUB_PORT" \
    AIOS_HTTP_STUB_EXECUTOR_ID="executor-local-http" AIOS_HTTP_STUB_NODE_ID="node-local-http" \
    "$NODE_PATH" "$PROJECT_ROOT/scripts/local-http-adapter-stub.mjs" \
    >"$RUNTIME_ROOT/http-stub.stdout.log" 2>"$RUNTIME_ROOT/http-stub.stderr.log" &
  STUB_PID=$!
fi

JAVA_ARGS=("-jar" "$JAR_PATH" "--profile=local" "--port=$PORT" "--bind-address=127.0.0.1" "--data-root=$DATA_ROOT")
if [[ "$NO_HTTP_STUB" != "true" ]]; then
  JAVA_ARGS+=("--local-http-adapter-endpoint=http://127.0.0.1:$HTTP_STUB_PORT/" "--local-http-adapter-secret-ref=AIOS_HTTP_STUB_SECRET" "--local-http-adapter-node-id=node-local-http")
fi
if [[ "$NO_HTTP_STUB" != "true" ]]; then
  AIOS_HTTP_STUB_SECRET="$SECRET" "$JAVA_PATH" "${JAVA_ARGS[@]}" \
    >"$RUNTIME_ROOT/server.stdout.log" 2>"$RUNTIME_ROOT/server.stderr.log" &
else
  "$JAVA_PATH" "${JAVA_ARGS[@]}" >"$RUNTIME_ROOT/server.stdout.log" 2>"$RUNTIME_ROOT/server.stderr.log" &
fi
SERVER_PID=$!

COOKIE_JAR="$RUNTIME_ROOT/session.cookies"
chmod 600 "$COOKIE_JAR" 2>/dev/null || true
BASE_URL="http://127.0.0.1:$PORT"
HEALTH_FILE="$RUNTIME_ROOT/health.json"
HANDSHAKE_FILE="$RUNTIME_ROOT/adapter-handshake.json"
for attempt in $(seq 1 60); do
  if ! kill -0 "$SERVER_PID" 2>/dev/null; then fail "SERVER_EXITED" "后端在健康检查前退出" "查看 $RUNTIME_ROOT/server.stderr.log；未删除数据。"; fi
  if curl --silent --show-error --fail --max-time 3 -c "$COOKIE_JAR" -X POST "$BASE_URL/api/auth/session" > /dev/null 2>&1 \
    && curl --silent --show-error --fail --max-time 3 -b "$COOKIE_JAR" "$BASE_URL/api/health" > "$HEALTH_FILE" \
    && curl --silent --show-error --fail --max-time 3 -b "$COOKIE_JAR" "$BASE_URL/api/v1/system/adapter-handshake" > "$HANDSHAKE_FILE"; then break; fi
  [[ "$attempt" == "60" ]] && fail "HEALTHCHECK_TIMEOUT" "后端健康或 Adapter handshake 超时" "查看 $RUNTIME_ROOT/server.stderr.log。"
  sleep 0.5
done

HEALTH_OK="$($NODE_PATH -e 'const x=require(process.argv[1]); process.stdout.write(String(x.status==="ok"))' "$HEALTH_FILE")"
[[ "$HEALTH_OK" == "true" ]] || fail "HEALTHCHECK_FAILED" "后端健康检查失败" "查看运行日志。"
EXPECTED=2; [[ "$NO_HTTP_STUB" == "true" ]] && EXPECTED=1
ADAPTER_COUNT="$($NODE_PATH -e 'const x=require(process.argv[1]); process.stdout.write(String(Object.keys(x.adapters||{}).length))' "$HANDSHAKE_FILE")"
[[ "$ADAPTER_COUNT" == "$EXPECTED" ]] || fail "ADAPTER_HANDSHAKE_FAILED" "Adapter 数量不符合预期" "检查显式组合和本地 HTTP stub。"

FRONTEND_STATUS="NOT_CHECKED"
if [[ "$NO_FRONTEND_CHECK" != "true" ]]; then
  if curl --silent --show-error --fail --max-time 5 "$FRONTEND_URL" > /dev/null; then FRONTEND_STATUS="PASS"; else FRONTEND_STATUS="NOT_PROVEN"; fi
fi

cat > "$PID_FILE" <<EOF
{"startedAt":"$(date -u +%Y-%m-%dT%H:%M:%SZ)","dataRoot":"$DATA_ROOT","port":$PORT,"processes":[{"name":"http-stub","pid":${STUB_PID:-null}},{"name":"server","pid":$SERVER_PID}]}
EOF
chmod 600 "$PID_FILE" 2>/dev/null || true
emit "$(node -e 'const h=require(process.argv[1]),a=require(process.argv[2]); console.log(JSON.stringify({status:"PASS",code:"LOCAL_ALPHA_STARTED",profile:h.profile,port:Number(process.argv[3]),dataRoot:process.argv[4],databaseSchemaVersion:h.databaseSchemaVersion,javaMajorVersion:h.javaMajorVersion,adapters:a.adapters,frontend:process.argv[5],pids:[process.argv[6],process.argv[7]]}))' "$HEALTH_FILE" "$HANDSHAKE_FILE" "$PORT" "$DATA_ROOT" "$FRONTEND_STATUS" "${STUB_PID:-}" "$SERVER_PID")"
