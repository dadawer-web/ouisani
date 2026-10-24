import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent, type ReactNode } from "react";
import { AlertTriangle, Ban, CheckCircle2, Clock3, FileText, LoaderCircle, Pause, Play, RefreshCw, ShieldAlert } from "lucide-react";
import { Link, useLocation, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { ApiError } from "@/lib/api";
import { explainControlPlaneError } from "@/lib/controlCenter";
import EvidenceReplayPanel from "@/components/EvidenceReplayPanel";
import {
  controlIdempotencyKey,
  controlRun,
  createRootDelegation,
  executeNode,
  listRunEvents,
  listResumeCheckpoints,
  listRuns,
  loadRun,
  loadRunControlState,
  mergeRunEvents,
  nextCursor,
  replaceExecutor,
  resumeIdempotencyKey,
  resumeRun,
  startRun,
  type ReplacementEligibility,
  type NodeExecutionResult,
  type RunNode,
  type RunControlAction,
  type RunDetail,
  type RunEvent,
} from "@/lib/runControl";
import { cn } from "@/lib/utils";

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return explainControlPlaneError(error);
  return "控制面离线或网络不可达；未使用本地示例数据替代。";
}

function formatDate(value: string | null): string {
  if (!value) return "时间未知";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "时间未知" : date.toLocaleString("zh-CN", { hour12: false });
}

function panelClass(tone: "neutral" | "error" | "warning" | "success" = "neutral"): string {
  return cn(
    "rounded-xl border px-4 py-4 text-sm",
    tone === "neutral" && "border-outline-variant/20 bg-surface-container-low text-outline",
    tone === "error" && "border-error/30 bg-error-container/10 text-error",
    tone === "warning" && "border-primary/30 bg-primary-container/10 text-on-surface",
    tone === "success" && "border-tertiary/30 bg-tertiary-container/10 text-tertiary",
  );
}

function Fact({ label, value }: { readonly label: string; readonly value: ReactNode }) {
  return (
    <div className="flex min-w-0 items-start justify-between gap-4 border-b border-outline-variant/10 py-2 last:border-b-0">
      <dt className="shrink-0 text-xs text-outline">{label}</dt>
      <dd className="min-w-0 truncate text-right text-xs text-on-surface">{value}</dd>
    </div>
  );
}

function StatusBadge({ status }: { readonly status: string }) {
  const normalized = status.toUpperCase();
  const tone = normalized.includes("BLOCK") || normalized.includes("INTERRUPT") || normalized === "FAILED"
    ? "bg-error-container/20 text-error"
    : normalized === "PAUSED" || normalized === "PAUSING" || normalized === "CANCELLING"
      || normalized === "WAITING_PROVIDER"
      ? "bg-primary-container/20 text-primary"
      : normalized === "SUCCEEDED" || normalized === "CANCELLED"
        ? "bg-tertiary-container/20 text-tertiary"
        : "bg-surface-container-high text-outline";
  return <span className={cn("pill", tone)}>{normalized === "WAITING_PROVIDER" ? "等待 Provider" : normalized}</span>;
}

function RunList() {
  const [runs, setRuns] = useState<readonly RunDetail[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const refresh = useCallback(() => {
    setLoading(true);
    setError(null);
    void listRuns().then((page) => setRuns(page.items)).catch((reason: unknown) => setError(errorMessage(reason))).finally(() => setLoading(false));
  }, []);

  useEffect(() => refresh(), [refresh]);

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="run-list">
      <div className="mx-auto max-w-6xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / Run Control</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Runs</h1>
            <p className="mt-1 text-xs text-outline">只展示服务器 Run 事实；启动、暂停和取消都带显式作用域与幂等键。</p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Link className="console-action" to="/missions"><Play className="h-3.5 w-3.5" />Mission Control</Link>
            <button className="console-action" onClick={refresh} disabled={loading}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新</button>
          </div>
        </header>
        {loading && <div className={panelClass()} role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取 Run…</div>}
        {error && <div className={panelClass("error")} role="alert"><ShieldAlert className="mr-2 inline h-4 w-4" />{error}<button className="console-action ml-3" onClick={refresh}>重试</button></div>}
        {!loading && !error && runs.length === 0 && <div className={panelClass("warning")} data-testid="run-list-empty">当前没有 Run 事实；请从已确认 Plan 启动。</div>}
        <div className="mt-4 grid gap-3 md:grid-cols-2">
          {runs.map((run) => (
            <Link key={run.runId} to={`/runs/${encodeURIComponent(run.runId)}`} className="rounded-xl bg-surface-container-lowest p-4 text-left ambient-shadow-sm transition hover:bg-surface-container-low">
              <div className="flex items-start justify-between gap-3"><span className="font-mono text-sm text-on-surface">{run.runId}</span><StatusBadge status={run.status} /></div>
              <dl className="mt-3"><Fact label="Mission" value={run.missionId} /><Fact label="Organization" value={run.organizationId} /><Fact label="Plan" value={`v${run.planVersion}`} /><Fact label="更新时间" value={formatDate(run.updatedAt)} /></dl>
            </Link>
          ))}
        </div>
      </div>
    </div>
  );
}

function StartRunForm() {
  const [search] = useSearchParams();
  const navigate = useNavigate();
  const [missionId, setMissionId] = useState(search.get("missionId") ?? "");
  const [planVersion, setPlanVersion] = useState(search.get("planVersion") ?? "1");
  const [organizationId, setOrganizationId] = useState(search.get("organizationId") ?? "");
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const key = useRef<string | null>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!missionId.trim() || !/^\d+$/.test(planVersion) || Number(planVersion) < 1) {
      setError("Mission ID 和有效的 PlanVersion 为必填项。");
      return;
    }
    key.current ??= `run-start-${missionId.trim()}-${Date.now()}-${Math.random().toString(36).slice(2)}`;
    setSubmitting(true);
    setError(null);
    try {
      const run = await startRun({ missionId: missionId.trim(), planVersion: Number(planVersion), idempotencyKey: key.current, organizationId: organizationId.trim() || undefined });
      navigate(`/runs/${encodeURIComponent(run.runId)}`);
    } catch (reason) {
      setError(errorMessage(reason));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="run-start">
      <div className="mx-auto max-w-3xl">
        <header className="mb-5"><div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / Run Control</div><h1 className="font-headline text-2xl font-bold text-on-surface">启动 Run</h1><p className="mt-1 text-xs text-outline">仅从服务器已确认 PlanVersion 创建 Run；不会打开 ChatSurface。</p></header>
        {error && <div className={panelClass("error")} role="alert">{error}</div>}
        <form className="space-y-4 rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" onSubmit={(event) => void submit(event)}>
          <label className="block text-xs font-semibold text-on-surface" htmlFor="run-start-mission">Mission ID<input id="run-start-mission" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface-container-low px-3 py-2 text-sm font-mono" value={missionId} onChange={(event) => setMissionId(event.target.value)} /></label>
          <label className="block text-xs font-semibold text-on-surface" htmlFor="run-start-plan">PlanVersion<input id="run-start-plan" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface-container-low px-3 py-2 text-sm font-mono" inputMode="numeric" value={planVersion} onChange={(event) => setPlanVersion(event.target.value)} /></label>
          <label className="block text-xs font-semibold text-on-surface" htmlFor="run-start-org">Organization（可选作用域）<input id="run-start-org" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface-container-low px-3 py-2 text-sm font-mono" value={organizationId} onChange={(event) => setOrganizationId(event.target.value)} /></label>
          <div className="flex flex-wrap justify-between gap-2 border-t border-outline-variant/15 pt-4"><Link className="console-action" to="/runs">返回 Runs</Link><button className="console-action bg-primary text-on-primary" type="submit" disabled={submitting}>{submitting ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Play className="h-3.5 w-3.5" />}启动 Run</button></div>
        </form>
      </div>
    </div>
  );
}

const SCENARIO_PRESETS = [
  {
    id: "compliance-research",
    label: "📊 政策合规与多源研究合成",
    sourceFile: "docs/ai-governance-compliance-2026.md",
    resourceTarget: "reports/compliance-governance-report.md",
    taskPrompt: "读取 2026 AI 治理合规条例与企业数据资产清单，识别跨境数据流转与未授权智能体调用风险，输出合规差距评估与跨部门整改报告。",
  },
  {
    id: "ops-incident",
    label: "🚨 分布式运维故障诊断与预案",
    sourceFile: "ops/cluster-incident-telemetry.log",
    resourceTarget: "reports/incident-remediation-runbook.md",
    taskPrompt: "读取核心集群 P99 延迟飙升与连接池耗尽遥测告警日志，定位级联超时传播链，输出应急止血降级指令与韧性加固预案。",
  },
  {
    id: "rd-security",
    label: "🛡️ 软件研发与安全漏洞修复",
    sourceFile: "src/WebhookSignatureVerifier.java",
    resourceTarget: "reports/webhook-security-patch.md",
    taskPrompt: "审计支付回调签名校验器的时序侧信道与重放攻击漏洞，输出安全漏洞评估、恒定时间比较修复代码与回归准则。",
  },
] as const;

function GovernedActionPanel({
  run,
  node,
  onSubmitted,
}: {
  readonly run: RunDetail;
  readonly node: RunNode;
  readonly onSubmitted: () => void;
}) {
  const peerAgentInstanceId = useMemo(
    () => run.nodes.find((candidate) => candidate.agentInstanceId && candidate.agentInstanceId !== node.agentInstanceId)?.agentInstanceId ?? "",
    [run.nodes, node.agentInstanceId],
  );
  const defaultCapability = node.executorId === "executor-local-builtin"
    ? "cap-local-builtin-read"
    : "cap-local-http-write";

  const [domainScenario, setDomainScenario] = useState<string>(SCENARIO_PRESETS[0].id);
  const [delegatorAgentInstanceId, setDelegatorAgentInstanceId] = useState(peerAgentInstanceId);
  const [capability, setCapability] = useState(defaultCapability);
  const [sourceFile, setSourceFile] = useState<string>(SCENARIO_PRESETS[0].sourceFile);
  const [resourceGrant, setResourceGrant] = useState<string>(SCENARIO_PRESETS[0].resourceTarget);
  const [taskPrompt, setTaskPrompt] = useState<string>(SCENARIO_PRESETS[0].taskPrompt);
  const [readOnlyMode, setReadOnlyMode] = useState<"false" | "true">("false");
  const [ttlSeconds, setTtlSeconds] = useState("600");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<NodeExecutionResult | null>(null);

  useEffect(() => {
    if (!delegatorAgentInstanceId && peerAgentInstanceId) {
      setDelegatorAgentInstanceId(peerAgentInstanceId);
    }
  }, [delegatorAgentInstanceId, peerAgentInstanceId]);

  function applyScenarioPreset(presetId: string) {
    const preset = SCENARIO_PRESETS.find((item) => item.id === presetId);
    setDomainScenario(presetId);
    if (preset) {
      setSourceFile(preset.sourceFile);
      setResourceGrant(preset.resourceTarget);
      setTaskPrompt(preset.taskPrompt);
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!node.agentInstanceId || !run.resourceSpaceId) {
      setError("当前节点缺少 AgentInstance 或 ResourceSpace，已拒绝执行。");
      return;
    }
    const delegator = delegatorAgentInstanceId.trim();
    const requestedCapability = capability.trim();
    const grant = resourceGrant.trim();
    const ttl = Number(ttlSeconds);
    if (!delegator || !requestedCapability || !grant) {
      setError("必须明确 Delegator AgentInstance、Capability 和 Resource grant；不会推断根委派。");
      return;
    }
    if (!Number.isInteger(ttl) || ttl < 1 || ttl > 3_600) {
      setError("Delegation TTL 必须为 1 秒至 1 小时。");
      return;
    }
    setSubmitting(true);
    setError(null);
    setResult(null);
    const suffix = typeof crypto !== "undefined" && "randomUUID" in crypto
      ? crypto.randomUUID() : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
    const delegationId = `delegation-${run.runId}-${node.nodeId}-${suffix}`;
    try {
      const resourceGrants = Array.from(new Set([grant, "write-result", "inspect", "read", "file_read"]));
      await createRootDelegation({
        runId: run.runId,
        organizationId: run.organizationId,
        delegationId,
        delegatorAgentInstanceId: delegator,
        delegateeAgentInstanceId: node.agentInstanceId,
        resourceSpaceId: run.resourceSpaceId,
        capabilities: [requestedCapability],
        resourceGrants,
        maxActions: 2,
        ttlSeconds: ttl,
        reason: "CONTROL_CENTER_EXPLICIT_ROOT_DELEGATION",
      });
      const execution = await executeNode({
        runId: run.runId,
        organizationId: run.organizationId,
        nodeId: node.nodeId,
        agentInstanceId: node.agentInstanceId,
        delegationId,
        inputs: {
          readOnly: readOnlyMode,
          resourceTarget: grant,
          sourceFile: sourceFile.trim(),
          taskPrompt: taskPrompt.trim(),
          domainScenario,
        },
        permissions: [requestedCapability],
        maxDurationSeconds: Math.min(ttl, 3_600),
        maxActions: 2,
        maxOutputBytes: 1_000_000,
        approvalTtlSeconds: ttl,
      }, `node-execute-${run.runId}-${node.nodeId}-${suffix}`);
      setResult(execution);
      onSubmitted();
    } catch (reason) {
      setError(errorMessage(reason));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <form className="mt-3 rounded-lg border border-primary/25 bg-primary-container/10 p-3" onSubmit={(event) => void submit(event)} data-testid={`governed-action-panel-${node.nodeId}`}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="text-xs font-semibold text-on-surface">受治理多场景任务执行 (Real LLM + ResourceSpace + ActionGate)</div>
        <div className="flex flex-wrap gap-1.5">
          {SCENARIO_PRESETS.map((preset) => (
            <button
              key={preset.id}
              type="button"
              onClick={() => applyScenarioPreset(preset.id)}
              className={cn(
                "rounded-md border px-2 py-1 text-[11px] transition-colors",
                domainScenario === preset.id
                  ? "border-primary bg-primary text-on-primary font-semibold"
                  : "border-outline-variant/30 bg-surface text-on-surface hover:bg-surface-container-high",
              )}
            >
              {preset.label}
            </button>
          ))}
        </div>
      </div>
      <div className="mt-1 text-[11px] leading-relaxed text-outline">支持政策合规研究合成、分布式运维故障研判、软件安全审查及自定义指令。执行器将读取 ResourceSpace 真实文件并调用大模型生成产物；写操作默认进入 ALLOW_ONCE 审批门禁，批准后落盘并执行 SHA-256 证据核验。</div>
      <div className="mt-3 grid gap-2 sm:grid-cols-3">
        <label className="text-[11px] text-outline">Delegator AgentInstance（根委派方）<input className="field mt-1 w-full font-mono" value={delegatorAgentInstanceId} onChange={(event) => setDelegatorAgentInstanceId(event.target.value)} placeholder="instance-..." required /></label>
        <label className="text-[11px] text-outline">Capability<input className="field mt-1 w-full font-mono" value={capability} onChange={(event) => setCapability(event.target.value)} placeholder="cap-local-http-write" required /></label>
        <label className="text-[11px] text-outline">治理模式<select className="field mt-1 w-full" value={readOnlyMode} onChange={(event) => setReadOnlyMode(event.target.value as "false" | "true")}><option value="false">受控写入 (write-result · 需 ALLOW_ONCE 审批)</option><option value="true">只读研判 (inspect · 自动策略放行)</option></select></label>
      </div>
      <div className="mt-2 grid gap-2 sm:grid-cols-2">
        <label className="text-[11px] text-outline">ResourceSpace 输入源文件<input className="field mt-1 w-full font-mono" value={sourceFile} onChange={(event) => setSourceFile(event.target.value)} placeholder="docs/ai-governance-compliance-2026.md" /></label>
        <label className="text-[11px] text-outline">Resource grant / 目标输出产物路径<input className="field mt-1 w-full font-mono" value={resourceGrant} onChange={(event) => setResourceGrant(event.target.value)} placeholder="reports/compliance-governance-report.md" required /></label>
      </div>
      <label className="mt-2 block text-[11px] text-outline">大模型任务指令 (Mission Prompt)<textarea className="field mt-1 w-full font-sans text-xs" rows={2} value={taskPrompt} onChange={(event) => setTaskPrompt(event.target.value)} placeholder="输入任意领域研判、规划、合规审查或代码修复任务指令…" /></label>
      <div className="mt-2 flex flex-wrap items-end gap-2">
        <label className="text-[11px] text-outline">TTL 秒<input className="field mt-1 w-28" type="number" min="1" max="3600" value={ttlSeconds} onChange={(event) => setTtlSeconds(event.target.value)} /></label>
        <button className="console-action bg-primary text-on-primary" type="submit" disabled={submitting}>{submitting ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <ShieldAlert className="h-3.5 w-3.5" />}{submitting ? "正在调用大模型研判并生成受控 Action…" : "签发根委派并执行真实大模型任务"}</button>
      </div>
      {error && <div className="mt-2 text-xs text-error" role="alert">{error}</div>}
      {result && (
        <div className={cn("mt-3 rounded-lg border p-3 text-xs", result.status === "COMPLETED" ? "border-tertiary/30 bg-tertiary-container/10 text-tertiary" : "border-primary/30 bg-surface text-on-surface")} role="status">
          <div className="font-semibold">执行状态：{result.status} · {result.code}{result.resultId ? ` · Result ${result.resultId}` : ""}{result.decisionId ? ` · Approval ${result.decisionId}` : ""}</div>
          {result.summary && <div className="mt-1 text-on-surface">{result.summary}</div>}
          {result.status === "WAITING_APPROVAL" && (
            <div className="mt-2 flex flex-wrap items-center gap-2">
              <span className="text-[11px] text-outline">大模型已完成输入文件研判并锁定候选产物摘要 (actionDigest)，写盘动作已被 ActionGate 拦截挂起。</span>
              <Link className="console-action bg-primary text-on-primary" to={`/runs/${encodeURIComponent(run.runId)}/approvals`}>前往审批门禁放行 (ALLOW_ONCE)</Link>
            </div>
          )}
          {result.status === "COMPLETED" && (
            <div className="mt-2 flex flex-wrap items-center gap-2">
              <Link className="console-action bg-tertiary text-on-Primary" to={`/runs/${encodeURIComponent(run.runId)}/evidence`}>查看 SHA-256 验证证据 (Evidence)</Link>
            </div>
          )}
        </div>
      )}
    </form>
  );
}

function RunDetailView() {
  const { runId } = useParams<{ runId: string }>();
  const [run, setRun] = useState<RunDetail | null>(null);
  const [events, setEvents] = useState<readonly RunEvent[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [reason, setReason] = useState("CONTROL_CENTER_REQUEST");
  const [submitting, setSubmitting] = useState<RunControlAction | null>(null);
  const [resuming, setResuming] = useState(false);
  const [resumeCheckpointId, setResumeCheckpointId] = useState<string | null>(null);
  const [replacementNode, setReplacementNode] = useState<RunNode | null>(null);
  const [replacementExecutorId, setReplacementExecutorId] = useState("");
  const [replacementEligibility, setReplacementEligibility] = useState<ReplacementEligibility>("NOT_STARTED");
  const [replacementEvidenceId, setReplacementEvidenceId] = useState("");
  const [replacementActionId, setReplacementActionId] = useState("");
  const [replacementSubmitting, setReplacementSubmitting] = useState(false);

  const refresh = useCallback(async () => {
    if (!runId) return;
    setLoading(true);
    setError(null);
    try {
      const [persisted, state, page, checkpoints] = await Promise.all([
        loadRun(runId),
        loadRunControlState(runId),
        listRunEvents(runId),
        listResumeCheckpoints(runId),
      ]);
      setRun(state.runId === persisted.runId ? state : persisted);
      setEvents(mergeRunEvents([], page.items));
      setCursor(nextCursor(page));
      const resumable = checkpoints.find((item) => item.checksumVerified && item.schemaSupported
        && item.replayability === "READ_ONLY_REUSABLE");
      setResumeCheckpointId(resumable?.checkpointId ?? null);
    } catch (loadError) {
      setError(errorMessage(loadError));
    } finally {
      setLoading(false);
    }
  }, [runId]);

  useEffect(() => { void refresh(); }, [refresh]);

  async function issue(action: RunControlAction) {
    if (!run || !runId || submitting) return;
    setSubmitting(action);
    setActionError(null);
    setNotice(null);
    try {
      const result = await controlRun(runId, run.organizationId, action, reason.trim() || "CONTROL_CENTER_REQUEST", controlIdempotencyKey(runId, action));
      setRun(result.run);
      setNotice(result.message || result.reasonCode);
      const page = await listRunEvents(runId);
      setEvents((current) => mergeRunEvents(current, page.items));
      setCursor(nextCursor(page, cursor));
    } catch (controlError) {
      setActionError(errorMessage(controlError));
    } finally {
      setSubmitting(null);
    }
  }

  async function resume() {
    if (!run || !runId || !resumeCheckpointId || resuming) return;
    setResuming(true);
    setActionError(null);
    setNotice(null);
    try {
      const result = await resumeRun(
        runId,
        run.organizationId,
        resumeCheckpointId,
        resumeIdempotencyKey(runId, resumeCheckpointId),
      );
      setNotice(`Resume ${result.outcome} · ${result.reasonCode}`);
      await refresh();
    } catch (resumeError) {
      setActionError(errorMessage(resumeError));
    } finally {
      setResuming(false);
    }
  }

  async function replaceNode() {
    if (!run || !runId || !replacementNode?.agentInstanceId || !replacementNode.assignmentLeaseId
      || replacementSubmitting) return;
    setReplacementSubmitting(true);
    setActionError(null);
    setNotice(null);
    try {
      const result = await replaceExecutor(
        runId,
        run.organizationId,
        replacementNode.nodeId,
        replacementNode.agentInstanceId,
        replacementNode.assignmentLeaseId,
        {
          preferredExecutorId: replacementExecutorId.trim() || undefined,
          eligibility: replacementEligibility,
          safeRetryEvidenceId: replacementEvidenceId.trim() || undefined,
          actionId: replacementActionId.trim() || undefined,
          checkpointId: resumeCheckpointId ?? undefined,
          reason: reason.trim() || "OPERATOR_REQUESTED_REPLACEMENT",
        },
        `run-replace-${runId}-${replacementNode.nodeId}-${Date.now()}`,
      );
      setNotice(`Executor replacement ${result.outcome} · ${result.reasonCode}`);
      setReplacementNode(null);
      await refresh();
    } catch (replacementError) {
      setActionError(errorMessage(replacementError));
    } finally {
      setReplacementSubmitting(false);
    }
  }

  const canPause = run?.status === "RUNNING" || run?.status === "SUBMITTED";
  const canCancel = run && !["CANCELLED", "SUCCEEDED", "FAILED", "IN_DOUBT"].includes(run.status);
  const canResume = (run?.status === "PAUSED" || run?.status === "INTERRUPTED") && resumeCheckpointId !== null;
  const eventRows = useMemo(() => [...events].reverse(), [events]);

  if (loading && !run) return <div className="h-full bg-surface px-4 py-6" data-testid="run-detail-loading"><div className={panelClass()} role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取 Run 事实…</div></div>;
  if (error && !run) return <div className="h-full bg-surface px-4 py-6" data-testid="run-detail-error"><div className={panelClass("error")} role="alert">{error}<button className="console-action ml-3" onClick={() => void refresh()}>重试</button></div></div>;
  if (!run) return null;

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="run-detail">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4"><div className="min-w-0 flex-1"><div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / Run Control</div><h1 className="break-all font-headline text-2xl font-bold text-on-surface">{run.runId}</h1><p className="mt-1 text-xs text-outline">服务器事实 · Mission {run.missionId} · PlanVersion {run.planVersion}</p></div><div className="flex flex-wrap gap-2"><Link className="console-action" to="/runs">全部 Runs</Link><button className="console-action" onClick={() => void refresh()} disabled={loading}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新</button></div></header>
        {notice && <div className={panelClass("success")} role="status"><CheckCircle2 className="mr-2 inline h-4 w-4" />{notice}</div>}
        {actionError && <div className={cn(panelClass("error"), "mt-3")} role="alert"><Ban className="mr-2 inline h-4 w-4" />{actionError}</div>}
        <div className="mt-4 grid gap-5 lg:grid-cols-[minmax(0,1fr)_360px]">
          <main className="space-y-5">
            <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm"><div className="flex flex-wrap items-center justify-between gap-3"><div className="flex items-center gap-3"><StatusBadge status={run.status} />{run.reasonCode && <span className="text-xs text-outline">{run.reasonCode}</span>}</div><div className="flex flex-wrap gap-2"><button className="console-action" onClick={() => void issue("PAUSE")} disabled={!canPause || submitting !== null || resuming} title={!canPause ? "只有 RUNNING Run 可暂停" : undefined}>{submitting === "PAUSE" ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Pause className="h-3.5 w-3.5" />}暂停</button><button className="console-action" onClick={() => void resume()} disabled={!canResume || submitting !== null || resuming} title={!resumeCheckpointId ? "没有可重新鉴权的 Checkpoint" : undefined}>{resuming ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Play className="h-3.5 w-3.5" />}Resume</button><button className="console-action border-error/30 text-error" onClick={() => void issue("CANCEL")} disabled={!canCancel || submitting !== null || resuming}>{submitting === "CANCEL" ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Ban className="h-3.5 w-3.5" />}取消</button></div></div><label className="mt-4 block text-xs text-outline" htmlFor="run-control-reason">命令原因<input id="run-control-reason" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface-container-low px-3 py-2 text-xs text-on-surface" value={reason} onChange={(event) => setReason(event.target.value)} /></label><div className="mt-3 text-[11px] text-outline">{resumeCheckpointId ? `可重新验证 Checkpoint：${resumeCheckpointId}` : "没有可重新验证的 Checkpoint；不会使用旧 Lease/Approval 强行续跑。"}</div></section>
            <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm">
              <div className="mb-3 flex items-center gap-2"><Play className="h-4 w-4 text-primary" /><h2 className="text-sm font-bold text-on-surface">节点与 Lease</h2></div>
              {run.nodes.length === 0 ? <div className={panelClass("warning")} data-testid="run-nodes-empty">暂无已分配节点；Run 尚未进入 Executor 调度。不会从对话文本推断状态。</div> : <div className="space-y-3">
                {run.nodes.map((node) => <article key={node.nodeId} className="rounded-lg border border-outline-variant/15 bg-surface-container-low p-3">
                  <div className="flex flex-wrap items-center justify-between gap-2"><span className="font-mono text-xs text-on-surface">{node.nodeId}</span><div className="flex items-center gap-2"><StatusBadge status={node.status} />{node.agentInstanceId && node.assignmentLeaseId && <button className="console-action" onClick={() => { setReplacementNode(node); setReplacementExecutorId(""); setReplacementEvidenceId(""); setReplacementActionId(""); }} disabled={replacementSubmitting}>重新分配</button>}</div></div>
                  <dl className="mt-2"><Fact label="AgentProfile" value={node.agentProfileId ?? "未知"} /><Fact label="Executor" value={node.executorId ?? "未知"} /><Fact label="AgentInstance" value={node.agentInstanceId ?? "未知"} /><Fact label="Lease" value={node.assignmentLeaseId ?? "未知"} /><Fact label="Lease expiry" value={formatDate(node.leaseExpiresAt)} /><Fact label="Action digest" value={node.actionDigest ?? "未知"} /><Fact label="风险" value={node.risk} /></dl>
                  {node.agentInstanceId && run.resourceSpaceId && <GovernedActionPanel run={run} node={node} onSubmitted={() => void refresh()} />}
                  {replacementNode?.nodeId === node.nodeId && <div className="mt-3 rounded-lg border border-primary/25 bg-primary-container/10 p-3"><div className="text-xs font-semibold text-on-surface">人工选择兼容备用 Executor</div><div className="mt-1 text-[11px] leading-relaxed text-outline">服务器会从 OrganizationVersion、PolicyVersion、Delegation 和 Action Ledger 重建完整上下文；缺失或不安全的事实会拒绝替换，不会重跑副作用。</div><div className="mt-3 grid gap-2 sm:grid-cols-2"><label className="text-[11px] text-outline">Preferred Executor<input className="field mt-1 w-full font-mono" value={replacementExecutorId} onChange={(event) => setReplacementExecutorId(event.target.value)} placeholder="可选" /></label><label className="text-[11px] text-outline">Eligibility<select className="field mt-1 w-full" value={replacementEligibility} onChange={(event) => setReplacementEligibility(event.target.value as ReplacementEligibility)}><option value="NOT_STARTED">未开始</option><option value="SAFE_TO_RETRY">已有安全重试证据</option><option value="RECONCILED_SAFE_TO_RETRY">已人工 reconcile</option></select></label>{replacementEligibility !== "NOT_STARTED" && <label className="text-[11px] text-outline">Safe-retry Evidence ID<input className="field mt-1 w-full font-mono" value={replacementEvidenceId} onChange={(event) => setReplacementEvidenceId(event.target.value)} required /></label>}<label className="text-[11px] text-outline">Action ID（多 Action 时必填）<input className="field mt-1 w-full font-mono" value={replacementActionId} onChange={(event) => setReplacementActionId(event.target.value)} /></label></div><div className="mt-3 flex flex-wrap justify-end gap-2"><button className="console-action" onClick={() => setReplacementNode(null)} disabled={replacementSubmitting}>取消</button><button className="console-action bg-primary text-on-primary" onClick={() => void replaceNode()} disabled={replacementSubmitting}>{replacementSubmitting ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}提交替换</button></div></div>}
                </article>)}
              </div>}
            </section>
            <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm"><div className="mb-3 flex items-center gap-2"><Clock3 className="h-4 w-4 text-primary" /><h2 className="text-sm font-bold text-on-surface">Timeline</h2><span className="ml-auto text-[11px] text-outline">cursor: {cursor ?? "起始"}</span></div>{eventRows.length === 0 ? <div className="text-xs text-outline" data-testid="run-events-empty">暂无结构化事件。</div> : <div className="space-y-2">{eventRows.map((event) => <div key={event.eventId} className="rounded-lg border border-outline-variant/10 bg-surface-container-low px-3 py-2"><div className="flex flex-wrap items-center gap-2 text-xs"><span className="font-mono text-on-surface">{event.type}</span><span className="text-outline">#{event.sequence}</span><span className="ml-auto text-[11px] text-outline">{formatDate(new Date(event.timestamp).toISOString())}</span></div><div className="mt-1 text-[11px] text-outline">eventId {event.eventId} · trace {event.traceId ?? "未知"}</div></div>)}</div>}</section>
            <EvidenceReplayPanel runId={run.runId} organizationId={run.organizationId} />
          </main>
          <aside className="space-y-4"><section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm"><h2 className="mb-3 text-sm font-bold text-on-surface">Run 事实</h2><dl><Fact label="Organization" value={run.organizationId} /><Fact label="Mission" value={run.missionId} /><Fact label="PlanVersion" value={`v${run.planVersion}`} /><Fact label="ResourceSpace" value={run.resourceSpaceId ?? "未知"} /><Fact label="Policy" value={run.policySetId ? `${run.policySetId} v${run.policyVersion ?? "?"}` : "未知"} /><Fact label="预算" value={run.budgetStatus === "UNKNOWN" ? "未知（不等于 0）" : run.budgetStatus} /><Fact label="当前 Action digest" value={run.currentActionDigest ?? "未知"} /><Fact label="提交时间" value={formatDate(run.submittedAt)} /><Fact label="更新时间" value={formatDate(run.updatedAt)} /></dl></section><section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm"><div className="mb-3 flex items-center gap-2"><FileText className="h-4 w-4 text-primary" /><h2 className="text-sm font-bold text-on-surface">Artifact 引用</h2></div>{run.artifactRefs.length === 0 ? <div className="text-xs text-outline">暂无 Artifact 引用；正文不会进入 Run DTO。</div> : <ul className="space-y-1 text-xs text-on-surface">{run.artifactRefs.map((artifact) => <li key={artifact} className="break-all font-mono">{artifact}</li>)}</ul>}<div className="mt-4 flex flex-wrap gap-2"><Link className="console-action" to={`/runs/${encodeURIComponent(run.runId)}/approvals`}>审批</Link><Link className="console-action" to={`/runs/${encodeURIComponent(run.runId)}/evidence`}>Evidence</Link></div></section><div className={panelClass("warning")}><AlertTriangle className="mr-2 inline h-4 w-4" />重启后的非终态 Run 不会自动继续；旧 Lease/Approval 必须重新验证。</div></aside>
        </div>
      </div>
    </div>
  );
}

export default function RunControl() {
  const { runId } = useParams<{ runId?: string }>();
  const location = useLocation();
  if (runId) return <RunDetailView />;
  if (location.pathname.endsWith("/new")) return <StartRunForm />;
  return <RunList />;
}
