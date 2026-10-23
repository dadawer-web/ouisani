import { createServer } from "node:http";

const host = process.env.AIOS_HTTP_STUB_HOST || "127.0.0.1";
const port = Number(process.env.AIOS_HTTP_STUB_PORT || "18181");
const secret = process.env.AIOS_HTTP_STUB_SECRET;
const executorId = process.env.AIOS_HTTP_STUB_EXECUTOR_ID || "executor-local-http";
const nodeId = process.env.AIOS_HTTP_STUB_NODE_ID || "node-local-http";
const artifactDigest = `sha256:${"a".repeat(64)}`;

if (!secret || secret.trim() === "") throw new Error("AIOS_HTTP_STUB_SECRET is required");
if (!Number.isInteger(port) || port < 1024 || port > 65535) {
  throw new Error(`AIOS_HTTP_STUB_PORT is invalid: ${port}`);
}

const runs = new Map();

function json(res, status, body) {
  const payload = JSON.stringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(payload),
  });
  res.end(payload);
}

function authorized(req) {
  return req.headers.authorization === `Bearer ${secret}`;
}

function routeParts(pathname) {
  const match = pathname.match(/^\/runs\/([^/]+)(?:\/(events|result|cancel))?$/);
  return match ? { runId: decodeURIComponent(match[1]), operation: match[2] || "" } : null;
}

async function requestBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(Buffer.from(chunk));
  const raw = Buffer.concat(chunks).toString("utf8");
  if (!raw.trim()) return {};
  try { return JSON.parse(raw); } catch { return null; }
}

function event(runId, sequence, state, payload, actionRequest = null) {
  return {
    schemaVersion: "1.0",
    eventId: `local-http-${runId}-${sequence}`,
    type: "AGENT_INSTANCE_PROGRESS",
    sequence,
    timestamp: new Date().toISOString(),
    traceId: `trace-${runId}`,
    executorId,
    nodeId,
    leaseId: runs.get(runId)?.leaseId,
    runId,
    state,
    message: payload,
    payload: { kind: actionRequest ? "agent.action_requested" : "agent.progress", fields: { state: payload } },
    ...(actionRequest ? { actionRequest } : {}),
  };
}

function action(runId) {
  return {
    actionId: `action-${runId}-write`,
    idempotencyKey: `action-key-${runId}-write`,
    capabilityId: "cap-local-http-write",
    operation: "write-result",
    actionDigest: `sha256:${"b".repeat(64)}`,
    inputSummary: { readOnly: "false", target: "resource-space-result" },
  };
}

async function handle(req, res) {
  const url = new URL(req.url || "/", `http://${req.headers.host || `${host}:${port}`}`);
  if (!authorized(req)) {
    json(res, 401, { error: { code: "remote_unauthorized", message: "remote credentials rejected" } });
    return;
  }
  if (req.method === "GET" && url.pathname === "/health") {
    json(res, 200, { schemaVersion: "1.0", executorId, state: "AVAILABLE", load: 0, message: "local reference stub" });
    return;
  }
  if (req.method === "POST" && url.pathname === "/runs") {
    const body = await requestBody(req);
    const runId = req.headers["x-run-id"] || body?.runId;
    const leaseId = req.headers["x-lease-id"] || body?.leaseId;
    const idempotencyKey = req.headers["idempotency-key"] || body?.idempotencyKey;
    if (typeof runId !== "string" || typeof leaseId !== "string") {
      json(res, 422, { error: { code: "identity_missing", message: "run and lease identity required" } });
      return;
    }
    const current = runs.get(runId);
    if (current && current.idempotencyKey !== idempotencyKey) {
      json(res, 409, { error: { code: "start_idempotency_conflict", message: "start key conflict" } });
      return;
    }
    if (!current) runs.set(runId, { leaseId, idempotencyKey, resultCalls: 0 });
    json(res, 202, { schemaVersion: "1.0", status: "ACCEPTED", executorId, nodeId, leaseId, runId, state: "STARTING" });
    return;
  }
  const parsed = routeParts(url.pathname);
  if (!parsed || !runs.has(parsed.runId)) {
    json(res, 404, { error: { code: "run_not_found", message: "run not found" } });
    return;
  }
  const run = runs.get(parsed.runId);
  if (req.headers["x-lease-id"] !== run.leaseId) {
    json(res, 409, { error: { code: "lease_identity_mismatch", message: "lease mismatch" } });
    return;
  }
  if (req.method === "GET" && parsed.operation === "events") {
    json(res, 200, [
      event(parsed.runId, 1, "RUNNING", "reference started"),
      event(parsed.runId, 2, "RUNNING", "waiting for Neuron approval", action(parsed.runId)),
    ]);
    return;
  }
  if (req.method === "GET" && parsed.operation === "result") {
    run.resultCalls += 1;
    json(res, 200, {
      schemaVersion: "1.0", executorId, nodeId, leaseId: run.leaseId, runId: parsed.runId,
      status: "SUCCEEDED", summary: "local HTTP reference result committed after ALLOW_ONCE",
      artifacts: [{ artifactId: `artifact-${parsed.runId}-result`, kind: "json", locator: `resource://${parsed.runId}/result.json`, digest: artifactDigest }],
      evidence: [{ evidenceId: `evidence-${parsed.runId}-result`, kind: "adapter-result", digest: artifactDigest }],
    });
    return;
  }
  if (req.method === "POST" && parsed.operation === "cancel") {
    json(res, 200, { schemaVersion: "1.0", executorId, nodeId, leaseId: run.leaseId, runId: parsed.runId, status: "CONFIRMED", confirmed: true });
    return;
  }
  json(res, 404, { error: { code: "not_found", message: "reference route not found" } });
}

const server = createServer((req, res) => {
  void handle(req, res).catch(() => json(res, 500, { error: { code: "stub_failure", message: "stub failure" } }));
});

server.listen(port, host, () => {
  console.log(`[local-http-adapter-stub] listening on http://${host}:${port} executor=${executorId} node=${nodeId}`);
});

process.on("SIGINT", () => server.close(() => process.exit(0)));
process.on("SIGTERM", () => server.close(() => process.exit(0)));
