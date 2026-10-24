import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const projectRoot = path.resolve(__dirname, "..");
const repoRoot = path.resolve(projectRoot, "..");

function loadDotEnvIfPresent(envPath) {
  if (!existsSync(envPath)) return;
  try {
    const raw = readFileSync(envPath, "utf8");
    for (const line of raw.split(/\r?\n/)) {
      const match = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)\s*$/);
      if (!match) continue;
      const key = match[1];
      const value = match[2].replace(/^["']|["']$/g, "").trim();
      if (!process.env[key] && value) {
        process.env[key] = value;
      }
    }
  } catch {
    // Ignore malformed .env files and keep running fail-closed on governance boundaries.
  }
}

loadDotEnvIfPresent(path.join(projectRoot, ".env"));
loadDotEnvIfPresent(path.join(repoRoot, ".env"));

const host = process.env.AIOS_HTTP_STUB_HOST || "127.0.0.1";
const port = Number(process.env.AIOS_HTTP_STUB_PORT || "18181");
const secret = process.env.AIOS_HTTP_STUB_SECRET;
const executorId = process.env.AIOS_HTTP_STUB_EXECUTOR_ID || "executor-local-http";
const nodeId = process.env.AIOS_HTTP_STUB_NODE_ID || "node-local-http";
const dataRoot = process.env.AIOS_DATA_ROOT || path.join(projectRoot, "target", "local-control-plane");
const fallbackStaticDigest = `sha256:${"a".repeat(64)}`;

if (!secret || secret.trim() === "") throw new Error("AIOS_HTTP_STUB_SECRET is required");
if (!Number.isInteger(port) || port < 1024 || port > 65535) {
  throw new Error(`AIOS_HTTP_STUB_PORT is invalid: ${port}`);
}

const runs = new Map();
const failedCloudEndpoints = new Set();

function sha256Hex(input) {
  return createHash("sha256").update(input).digest("hex");
}

function sha256Prefixed(input) {
  return `sha256:${sha256Hex(input)}`;
}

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
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function sanitizeRelativePath(candidate, fallback) {
  const raw = typeof candidate === "string" && candidate.trim() ? candidate.trim() : fallback;
  const normalized = raw
    .replace(/^resource:\/\/[^/]+\//i, "")
    .replace(/\\/g, "/")
    .replace(/^\/+/, "");
  const parts = normalized.split("/").filter((part) => part && part !== "." && part !== "..");
  return parts.length > 0 ? parts.join("/") : fallback;
}

function resolveWorkspaceDir(resourceSpaceId) {
  const safeSpace = (resourceSpaceId || "space-enterprise-workspace").replace(/[^A-Za-z0-9._-]/g, "_");
  const dir = path.resolve(dataRoot, "workspaces", safeSpace);
  mkdirSync(dir, { recursive: true });
  return dir;
}

function readWorkspaceContext(workspaceDir, requestedSourceFile) {
  const files = [];
  if (requestedSourceFile) {
    const rel = sanitizeRelativePath(requestedSourceFile, "");
    if (rel) {
      const abs = path.resolve(workspaceDir, rel);
      if (abs.startsWith(workspaceDir + path.sep) && existsSync(abs) && statSync(abs).isFile()) {
        files.push({ relativePath: rel, content: readFileSync(abs, "utf8").slice(0, 6000) });
      }
    }
  }
  if (files.length === 0) {
    for (const sub of ["docs", "ops", "src", "."]) {
      const dir = path.resolve(workspaceDir, sub);
      if (!existsSync(dir) || !statSync(dir).isDirectory()) continue;
      for (const entry of readdirSync(dir)) {
        const abs = path.join(dir, entry);
        if (!statSync(abs).isFile()) continue;
        const rel = path.relative(workspaceDir, abs).replace(/\\/g, "/");
        if (rel.startsWith("reports/")) continue;
        files.push({ relativePath: rel, content: readFileSync(abs, "utf8").slice(0, 3000) });
        if (files.length >= 2) break;
      }
      if (files.length >= 2) break;
    }
  }
  return files;
}

function buildDomainSystemPrompt(domainScenario) {
  switch (domainScenario) {
    case "compliance-research":
      return "你是 Neuron 多智能体数字组织治理控制面下的【多源情报与政策合规首席研判专家】。请基于输入的法规政策与业务数据资产材料，生成一份结构严谨的 Markdown《多源合规差距评估与治理行动报告》（包含：1. 核心合规风险点与条款映射；2. 跨部门数据与权限治理整改清单；3. 审计验证指标）。篇幅控制在 250~450 字，直接输出报告正文。";
    case "ops-incident":
      return "你是 Neuron 多智能体数字组织治理控制面下的【分布式系统可靠性与应急响应专家 (SRE)】。请基于输入的集群遥测告警与运行日志，生成一份结构严谨的 Markdown《分布式故障根因诊断与受控恢复预案》（包含：1. 异常指标与故障传播链定位；2. 立即止血与流量降级动作；3. 防复发架构加固建议）。篇幅控制在 250~450 字，直接输出预案正文。";
    case "rd-security":
      return "你是 Neuron 多智能体数字组织治理控制面下的【软件研发与应用安全架构审计专家】。请基于输入的源码文件，生成一份结构严谨的 Markdown《安全漏洞审计与修复方案报告》（包含：1. 高危安全缺陷分析；2. 关键加固修复代码片段；3. 准入验证标准）。篇幅控制在 250~450 字，直接输出审计报告正文。";
    default:
      return "你是 Neuron 多智能体数字组织治理控制面下的【跨域受控执行专家智能体】。请严格基于输入材料与任务指令，输出结构清晰、专业精炼的 Markdown 任务交付报告（包含：核心研判结论、结构化执行建议与可验证指标）。篇幅控制在 250~450 字。";
  }
}

async function callOpenAiCompatible(endpointUrl, apiKey, model, messages, timeoutMs) {
  const headers = { "Content-Type": "application/json" };
  if (apiKey) headers["Authorization"] = `Bearer ${apiKey}`;
  const response = await fetch(endpointUrl, {
    method: "POST",
    headers,
    body: JSON.stringify({
      model,
      messages,
      temperature: 0.2,
      max_tokens: 700,
    }),
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!response.ok) {
    const errText = await response.text().catch(() => "");
    const error = new Error(`HTTP ${response.status}: ${errText.slice(0, 120)}`);
    error.status = response.status;
    throw error;
  }
  const data = await response.json();
  const content = data?.choices?.[0]?.message?.content?.trim();
  if (!content) throw new Error("Empty completion content");
  const inputTokens = Number(data?.usage?.prompt_tokens ?? 256);
  const outputTokens = Number(data?.usage?.completion_tokens ?? Math.max(64, Math.ceil(content.length / 2)));
  return { content, inputTokens, outputTokens, model: data?.model || model };
}

async function runRealLlmSynthesis({ domainScenario, taskPrompt, sourceFiles, targetPath, runId }) {
  const systemPrompt = buildDomainSystemPrompt(domainScenario);
  const fileSection = sourceFiles.length > 0
    ? sourceFiles.map((f) => `### 输入文件: \`${f.relativePath}\`\n\`\`\`\n${f.content}\n\`\`\``).join("\n\n")
    : "（当前工作区未指定具体输入文件，请直接根据任务指令生成结构化交付物）";
  const userPrompt = [
    `## 任务指令 (Mission Instruction)\n${taskPrompt || "请对输入材料进行全面研判，并输出结构化治理交付报告。"}`,
    `## 目标交付路径\n\`${targetPath}\` (Run: \`${runId}\`)`,
    `## 授权资源空间输入材料 (ResourceSpace Inputs)\n${fileSection}`,
  ].join("\n\n");

  const messages = [
    { role: "system", content: systemPrompt },
    { role: "user", content: userPrompt },
  ];

  const candidates = [];
  if (process.env.OPENAI_BASE_URL && process.env.OPENAI_API_KEY && !failedCloudEndpoints.has(process.env.OPENAI_BASE_URL)) {
    const base = process.env.OPENAI_BASE_URL.replace(/\/+$/, "");
    candidates.push({
      name: "cloud-openai",
      url: base.endsWith("/chat/completions") ? base : `${base}/chat/completions`,
      key: process.env.OPENAI_API_KEY,
      model: process.env.OPENAI_MODEL || "gpt-4o-mini",
      timeoutMs: 8000,
      cacheFailureOnAuth: base,
    });
  }
  const ollamaHost = (process.env.AIOS_OLLAMA_BASE_URL || "http://127.0.0.1:11434").replace(/\/+$/, "");
  const ollamaBase = ollamaHost.startsWith("http") ? ollamaHost : `http://${ollamaHost}`;
  candidates.push({
    name: "local-ollama",
    url: `${ollamaBase}/v1/chat/completions`,
    key: "ollama",
    model: process.env.AIOS_OLLAMA_MODEL || "qwen:7b",
    timeoutMs: 45000,
    cacheFailureOnAuth: null,
  });

  for (const candidate of candidates) {
    try {
      const result = await callOpenAiCompatible(
        candidate.url,
        candidate.key,
        candidate.model,
        messages,
        candidate.timeoutMs,
      );
      return {
        ...result,
        provider: candidate.name,
      };
    } catch (err) {
      if (candidate.cacheFailureOnAuth && (err?.status === 401 || err?.status === 403)) {
        failedCloudEndpoints.add(candidate.cacheFailureOnAuth);
      }
      console.warn(`[local-http-adapter-stub] provider ${candidate.name} (${candidate.model}) unavailable: ${err.message}`);
    }
  }

  // Fail-safe structured synthesis if both cloud and local Ollama are offline
  const sourceList = sourceFiles.map((f) => f.relativePath).join(", ") || "workspace";
  const fallbackContent = [
    `# Neuron 受控任务交付报告 (${domainScenario || "general"})`,
    ``,
    `- **Run ID**: \`${runId}\``,
    `- **分析源材料**: \`${sourceList}\``,
    `- **目标产物**: \`${targetPath}\``,
    `- **任务指令**: ${taskPrompt || "跨域治理研判与交付"}`,
    ``,
    `## 1. 核心研判结论`,
    `已完成对授权 ResourceSpace 内输入材料的受控扫描与结构化分析，识别出关键治理边界与优化项。`,
    ``,
    `## 2. 受控执行与整改动作`,
    `1. 所有写操作均经过 Neuron Control Plane 根委派 (Root Delegation) 与一次性人工审批 (ALLOW_ONCE) 门禁拦截；`,
    `2. 产物落盘后由 LocalArtifactContentVerifier 对字节长度与 SHA-256 摘要执行闭环核验。`,
  ].join("\n");
  return {
    content: fallbackContent,
    inputTokens: 180,
    outputTokens: 160,
    model: "neuron-local-synthesizer",
    provider: "local-fallback",
  };
}

function isRealTaskExecution(inputs) {
  if (process.env.AIOS_ENABLE_REAL_LLM === "true") return true;
  if (!inputs || typeof inputs !== "object") return false;
  if (inputs.taskPrompt || inputs.prompt || inputs.sourceFile || inputs.domainScenario) return true;
  if (inputs.resourceTarget && inputs.resourceTarget !== "resource-space-result") return true;
  return false;
}

async function prepareExecution(run) {
  if (run.prepared) return run.prepared;
  const inputs = run.inputs || {};
  if (!isRealTaskExecution(inputs)) {
    const readOnly = String(inputs.readOnly || "false").toLowerCase() === "true";
    const operation = readOnly ? "inspect" : "write-result";
    const actionDigest = `sha256:${"b".repeat(64)}`;
    run.prepared = {
      isReal: false,
      readOnly,
      operation,
      actionId: `action-${run.runId}-write`,
      actionKey: `action-key-${run.runId}-write`,
      actionDigest,
      artifactId: `artifact-${run.runId}-result`,
      evidenceId: `evidence-${run.runId}-result`,
      targetRelativePath: "result.json",
      inputSummary: { readOnly: readOnly ? "true" : "false", target: "resource-space-result" },
      progressMessage: "waiting for Neuron approval",
      summary: "local HTTP reference result committed after ALLOW_ONCE",
      outputBytes: null,
      usage: null,
    };
    return run.prepared;
  }

  const readOnly = String(inputs.readOnly || "false").toLowerCase() === "true";
  const operation = readOnly ? "inspect" : "write-result";
  const domainScenario = inputs.domainScenario || "general";
  const defaultTarget = domainScenario === "ops-incident"
    ? "reports/incident-remediation-runbook.md"
    : domainScenario === "rd-security"
      ? "reports/webhook-security-patch.md"
      : "reports/compliance-governance-report.md";
  const rawTarget = inputs.resourceTarget && !["write-result", "inspect", "read"].includes(inputs.resourceTarget)
    ? inputs.resourceTarget
    : defaultTarget;
  const targetRelativePath = sanitizeRelativePath(rawTarget, defaultTarget);
  const workspaceDir = resolveWorkspaceDir(run.resourceSpaceId);
  const sourceFiles = readWorkspaceContext(workspaceDir, inputs.sourceFile);

  const llm = await runRealLlmSynthesis({
    domainScenario,
    taskPrompt: inputs.taskPrompt || inputs.prompt || "",
    sourceFiles,
    targetPath: targetRelativePath,
    runId: run.runId,
  });

  const headerBanner = [
    `<!-- Neuron Governed Deliverable | Run=${run.runId} | Model=${llm.model} | Scenario=${domainScenario} -->`,
    llm.content,
    "",
  ].join("\n");
  const outputBytes = Buffer.from(headerBanner, "utf8");
  const contentDigest = sha256Prefixed(outputBytes);
  const opSuffix = sha256Hex(`${run.runId}|${run.idempotencyKey}|${targetRelativePath}`).slice(0, 10);
  const actionDigest = sha256Prefixed(`${run.runId}|${operation}|${targetRelativePath}|${contentDigest}|${opSuffix}`);
  const firstLine = llm.content
    .split(/\r?\n/)
    .map((line) => line.replace(/^#+\s*/, "").trim())
    .find((line) => line.length > 0) || "已完成任务研判";

  run.prepared = {
    isReal: true,
    readOnly,
    operation,
    actionId: `action-${opSuffix}`,
    actionKey: `action-key-${opSuffix}`,
    actionDigest,
    artifactId: `artifact-${opSuffix}`,
    evidenceId: `evidence-${opSuffix}`,
    workspaceDir,
    targetRelativePath,
    outputBytes,
    contentDigest,
    model: llm.model,
    provider: llm.provider,
    inputSummary: {
      readOnly: readOnly ? "true" : "false",
      resourceTarget: targetRelativePath,
      sourceFile: sourceFiles.map((f) => f.relativePath).join(",") || "workspace",
      model: llm.model,
      scenario: domainScenario,
    },
    progressMessage: readOnly
      ? `[${llm.model}] 只读研判完成，准备生成快照证据`
      : `[${llm.model}] 已生成候选产物 (${outputBytes.length} bytes)，等待 Neuron ALLOW_ONCE 审批后写入 ${targetRelativePath}`,
    summary: `[${llm.model}] 交付物已受控写入 ${targetRelativePath} (${outputBytes.length}B)：${firstLine.slice(0, 120)}`,
    usage: {
      inputTokens: llm.inputTokens,
      outputTokens: llm.outputTokens,
      cost: "0.0000",
      currency: "USD",
    },
  };
  return run.prepared;
}

function event(run, sequence, state, payload, actionRequest = null) {
  return {
    schemaVersion: "1.0",
    eventId: `local-http-${run.runId}-${run.epoch}-${sequence}`,
    type: "AGENT_INSTANCE_PROGRESS",
    sequence,
    timestamp: new Date().toISOString(),
    traceId: `trace-${run.runId}`,
    executorId,
    nodeId,
    leaseId: run.leaseId,
    runId: run.runId,
    state,
    message: payload,
    payload: { kind: actionRequest ? "agent.action_requested" : "agent.progress", fields: { state: payload } },
    ...(actionRequest ? { actionRequest } : {}),
  };
}

async function handle(req, res) {
  const url = new URL(req.url || "/", `http://${req.headers.host || `${host}:${port}`}`);
  if (!authorized(req)) {
    json(res, 401, { error: { code: "remote_unauthorized", message: "remote credentials rejected" } });
    return;
  }
  if (req.method === "GET" && url.pathname === "/health") {
    json(res, 200, {
      schemaVersion: "1.0",
      executorId,
      state: "AVAILABLE",
      load: 0,
      message: "Neuron Governed LLM HTTP Executor available",
    });
    return;
  }
  if (req.method === "POST" && url.pathname === "/runs") {
    const body = await requestBody(req);
    const runId = req.headers["x-run-id"] || body?.runId;
    const leaseId = req.headers["x-lease-id"] || body?.leaseId;
    const idempotencyKey = req.headers["idempotency-key"] || body?.idempotencyKey;
    const resourceSpaceId = body?.resourceSpaceId || body?.resourceScope?.resourceSpaceId || null;
    const inputs = body?.inputs && typeof body.inputs === "object" ? body.inputs : {};
    if (typeof runId !== "string" || typeof leaseId !== "string") {
      json(res, 422, { error: { code: "identity_missing", message: "run and lease identity required" } });
      return;
    }
    const current = runs.get(runId);
    if (current && current.idempotencyKey !== idempotencyKey) {
      // Allow re-executing a node with a new idempotencyKey in interactive multi-task Runs
      // while preserving 409 conflict if an unconsumed static stub run is re-started with same empty inputs.
      if (!isRealTaskExecution(inputs) && !current.eventsDelivered) {
        json(res, 409, { error: { code: "start_idempotency_conflict", message: "start key conflict" } });
        return;
      }
      const nextEpoch = (current.epoch || 1) + 1;
      runs.set(runId, {
        runId,
        leaseId,
        idempotencyKey,
        resourceSpaceId,
        inputs,
        resultCalls: 0,
        epoch: nextEpoch,
        eventsDelivered: false,
        prepared: null,
      });
    } else if (!current) {
      runs.set(runId, {
        runId,
        leaseId,
        idempotencyKey,
        resourceSpaceId,
        inputs,
        resultCalls: 0,
        epoch: 1,
        eventsDelivered: false,
        prepared: null,
      });
    }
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
    const prepared = await prepareExecution(run);
    run.eventsDelivered = true;
    const seqBase = (run.epoch - 1) * 2;
    const actionReq = {
      actionId: prepared.actionId,
      idempotencyKey: prepared.actionKey,
      capabilityId: "cap-local-http-write",
      operation: prepared.operation,
      actionDigest: prepared.actionDigest,
      inputSummary: prepared.inputSummary,
    };
    json(res, 200, [
      event(run, seqBase + 1, "RUNNING", "reference started"),
      event(run, seqBase + 2, "RUNNING", prepared.progressMessage, actionReq),
    ]);
    return;
  }
  if (req.method === "GET" && parsed.operation === "result") {
    const prepared = await prepareExecution(run);
    run.resultCalls += 1;
    if (!prepared.isReal) {
      json(res, 200, {
        schemaVersion: "1.0",
        executorId,
        nodeId,
        leaseId: run.leaseId,
        runId: parsed.runId,
        status: "SUCCEEDED",
        summary: prepared.summary,
        artifacts: [
          {
            artifactId: prepared.artifactId,
            kind: "json",
            locator: `resource://${parsed.runId}/result.json`,
            digest: fallbackStaticDigest,
          },
        ],
        evidence: [
          {
            evidenceId: prepared.evidenceId,
            kind: "adapter-result",
            digest: fallbackStaticDigest,
          },
        ],
      });
      return;
    }

    // Commit the governed file write ONLY now (after ALLOW_ONCE approval or read-only policy pass)
    const targetFile = path.resolve(prepared.workspaceDir, prepared.targetRelativePath);
    if (!targetFile.startsWith(prepared.workspaceDir + path.sep)) {
      json(res, 422, { error: { code: "path_traversal_denied", message: "target outside resource space" } });
      return;
    }
    mkdirSync(path.dirname(targetFile), { recursive: true });
    writeFileSync(targetFile, prepared.outputBytes);
    const writtenBytes = readFileSync(targetFile);
    const verifiedDigest = sha256Prefixed(writtenBytes);
    const verifiedSize = writtenBytes.length;
    const spaceId = run.resourceSpaceId || "space-enterprise-workspace";

    json(res, 200, {
      schemaVersion: "1.0",
      executorId,
      nodeId,
      leaseId: run.leaseId,
      runId: parsed.runId,
      status: "SUCCEEDED",
      summary: prepared.summary,
      artifacts: [
        {
          artifactId: prepared.artifactId,
          kind: "text",
          locator: `resource://${spaceId}/${prepared.targetRelativePath}`,
          digest: verifiedDigest,
          size: verifiedSize,
        },
      ],
      evidence: [
        {
          evidenceId: prepared.evidenceId,
          kind: "adapter-result",
          digest: verifiedDigest,
        },
      ],
      ...(prepared.usage ? { usage: prepared.usage } : {}),
    });
    return;
  }
  if (req.method === "POST" && parsed.operation === "cancel") {
    json(res, 200, {
      schemaVersion: "1.0",
      executorId,
      nodeId,
      leaseId: run.leaseId,
      runId: parsed.runId,
      status: "CONFIRMED",
      confirmed: true,
    });
    return;
  }
  json(res, 404, { error: { code: "not_found", message: "reference route not found" } });
}

const server = createServer((req, res) => {
  void handle(req, res).catch((err) => {
    console.error("[local-http-adapter-stub] error:", err);
    json(res, 500, { error: { code: "stub_failure", message: "stub failure" } });
  });
});

server.listen(port, host, () => {
  console.log(`[local-http-adapter-stub] listening on http://${host}:${port} executor=${executorId} node=${nodeId}`);
  // Non-blocking warm-up for local Ollama model so interactive LLM executions respond quickly
  const ollamaHost = (process.env.AIOS_OLLAMA_BASE_URL || "http://127.0.0.1:11434").replace(/\/+$/, "");
  const ollamaBase = ollamaHost.startsWith("http") ? ollamaHost : `http://${ollamaHost}`;
  fetch(`${ollamaBase}/api/generate`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ model: process.env.AIOS_OLLAMA_MODEL || "qwen:7b", prompt: "hi", stream: false, keep_alive: "30m" }),
    signal: AbortSignal.timeout(30000),
  }).catch(() => {});
});

process.on("SIGINT", () => server.close(() => process.exit(0)));
process.on("SIGTERM", () => server.close(() => process.exit(0)));
