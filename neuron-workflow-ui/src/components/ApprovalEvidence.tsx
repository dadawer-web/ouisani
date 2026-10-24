import { useCallback, useEffect, useState } from "react";
import { AlertTriangle, Ban, CheckCircle2, FileKey2, LoaderCircle, RotateCcw, ShieldCheck } from "lucide-react";
import { Link, useLocation, useParams } from "react-router-dom";
import { ApiError } from "@/lib/api";
import { explainControlPlaneError } from "@/lib/controlCenter";
import { loadRun } from "@/lib/runControl";
import {
  approvalIdempotencyKey,
  canDecideApproval,
  createScopedPolicyLease,
  decideApproval,
  isApprovalStale,
  listApprovals,
  revokeApproval,
  listArtifacts,
  listEvidence,
  loadLineage,
  type ApprovalFilters,
  type ApprovalRecord,
  type ArtifactLineage,
  type ArtifactRecord,
  type EvidenceRecord,
} from "@/lib/approvalEvidence";
import { renderArtifactMetadata } from "@/lib/artifactRenderers";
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

function Fact({ label, value }: { readonly label: string; readonly value: string | number | null }) {
  return <div className="flex items-start justify-between gap-4 border-b border-outline-variant/10 py-1.5 last:border-b-0"><dt className="shrink-0 text-[11px] text-outline">{label}</dt><dd className="min-w-0 break-all text-right text-[11px] text-on-surface">{value === null || value === "" ? "未知" : value}</dd></div>;
}

function ApprovalCard({
  approval,
  currentDigest,
  onDecision,
  onRevoke,
  onLease,
  pending,
}: {
  readonly approval: ApprovalRecord;
  readonly currentDigest: string | null;
  readonly onDecision: (approval: ApprovalRecord, response: "ALLOW_ONCE" | "DENY") => void;
  readonly onRevoke: (approval: ApprovalRecord) => void;
  readonly onLease: (approval: ApprovalRecord, bindingId: string, ttlSeconds: number) => void;
  readonly pending: string | null;
}) {
  const [leaseOpen, setLeaseOpen] = useState(false);
  const [bindingId, setBindingId] = useState("");
  const [leaseTtl, setLeaseTtl] = useState("300");
  const [leaseError, setLeaseError] = useState<string | null>(null);
  const stale = isApprovalStale(approval, currentDigest);
  const decidable = canDecideApproval(approval, currentDigest);
  const reason = stale ? "审批已过期或 Action digest 已变化；必须重新生成审批。" : approval.status !== "WAITING" ? "该审批已被处理，不能重复决定。" : null;
  return (
    <article className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" data-testid={`approval-${approval.decisionId}`}>
      <div className="flex flex-wrap items-start justify-between gap-3"><div><div className="font-mono text-sm text-on-surface">{approval.decisionId}</div><div className="mt-1 text-xs text-outline">{approval.status} · 风险 {approval.risk}</div></div><span className={cn("pill", stale ? "bg-error-container/20 text-error" : approval.status === "WAITING" ? "bg-primary-container/20 text-primary" : "bg-surface-container-high text-outline")}>{stale ? "STALE" : approval.effect}</span></div>
      <div className="mt-4 grid gap-4 md:grid-cols-2"><section><h3 className="mb-2 flex items-center gap-2 text-xs font-bold text-on-surface"><ShieldCheck className="h-3.5 w-3.5 text-primary" />身份与目标</h3><dl><Fact label="Organization" value={approval.organizationId} /><Fact label="Run" value={approval.runId} /><Fact label="AgentInstance" value={approval.agentInstanceId} /><Fact label="Requester" value={approval.requester} /><Fact label="Identity chain" value={approval.identityChain} /><Fact label="Action" value={approval.actionId} /><Fact label="Action digest" value={approval.actionDigest} /><Fact label="参数摘要" value={approval.parameterSummary} /><Fact label="Resource target" value={approval.resourceTarget} /></dl></section><section><h3 className="mb-2 flex items-center gap-2 text-xs font-bold text-on-surface"><FileKey2 className="h-3.5 w-3.5 text-primary" />授权链</h3><dl><Fact label="Delegation" value={approval.delegationId} /><Fact label="Capability" value={approval.capability} /><Fact label="Policy" value={approval.policySetId ? `${approval.policySetId} v${approval.policyVersion ?? "?"}` : null} /><Fact label="Policy rule" value={approval.ruleId} /><Fact label="Required approver role" value={approval.requiredApproverRole} /><Fact label="ResourceSpace" value={approval.resourceSpaceId} /><Fact label="到期" value={formatDate(approval.expiresAt)} /></dl></section></div>
      {reason && <div className={cn(panelClass(stale ? "error" : "warning"), "mt-4 text-xs")}><AlertTriangle className="mr-2 inline h-3.5 w-3.5" />{reason}</div>}
      <div className="mt-4 flex flex-wrap items-center gap-2 border-t border-outline-variant/15 pt-3"><button className="console-action bg-primary text-on-primary" disabled={!decidable || pending !== null} onClick={() => onDecision(approval, "ALLOW_ONCE")}>{pending === `${approval.decisionId}:ALLOW_ONCE` ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <CheckCircle2 className="h-3.5 w-3.5" />}允许一次</button><button className="console-action border-error/30 text-error" disabled={!decidable || pending !== null} onClick={() => onDecision(approval, "DENY")}>{pending === `${approval.decisionId}:DENY` ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Ban className="h-3.5 w-3.5" />}拒绝</button>{(approval.status === "WAITING" || approval.status === "ALLOWED_ONCE") && <button className="console-action border-error/30 text-error" disabled={pending !== null} onClick={() => onRevoke(approval)}>{pending === `${approval.decisionId}:REVOKE` ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <RotateCcw className="h-3.5 w-3.5" />}撤销</button>}{approval.capability && approval.policySetId && approval.resourceSpaceId && <button className="console-action" disabled={pending !== null} onClick={() => { setLeaseOpen((value) => !value); setLeaseError(null); }}>创建受限 Lease</button>}<span className="ml-auto text-[11px] text-outline">永久允许未开放；请通过有作用域和 TTL 的 Policy 流程。</span></div>
      {leaseOpen && approval.capability && approval.policySetId && approval.resourceSpaceId && <form className="mt-3 grid gap-2 rounded-lg border border-primary/20 bg-primary-container/10 p-3 text-xs sm:grid-cols-[1fr_10rem_auto]" onSubmit={(event) => { event.preventDefault(); if (!bindingId.trim()) { setLeaseError("必须提供 Policy Binding ID；不会创建全局 bypass。"); return; } const seconds = Number(leaseTtl); if (!Number.isInteger(seconds) || seconds < 1 || seconds > 3600) { setLeaseError("TTL 必须为 1 秒至 1 小时。"); return; } setLeaseError(null); onLease(approval, bindingId.trim(), seconds); }}><label className="text-outline">Policy Binding ID<input aria-label="Policy binding ID" className="mt-1 w-full rounded border border-outline-variant/30 bg-surface px-2 py-1.5 text-on-surface" value={bindingId} onChange={(event) => setBindingId(event.target.value)} placeholder="binding-..." /></label><label className="text-outline">TTL 秒<input aria-label="Policy lease TTL" className="mt-1 w-full rounded border border-outline-variant/30 bg-surface px-2 py-1.5 text-on-surface" type="number" min="1" max="3600" value={leaseTtl} onChange={(event) => setLeaseTtl(event.target.value)} /></label><button className="console-action bg-primary text-on-primary" type="submit" disabled={pending !== null}>{pending === `${approval.decisionId}:LEASE` ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : "签发"}</button>{leaseError && <div className="text-error sm:col-span-3" role="alert">{leaseError}</div>}<div className="text-outline sm:col-span-3">范围固定为当前 Organization / Run / ResourceSpace / Capability，并受 TTL 与 Policy Binding 约束。</div></form>}
    </article>
  );
}

function EvidenceCard({ artifact, lineage }: { readonly artifact: ArtifactRecord; readonly lineage: ArtifactLineage | null }) {
  const rendered = renderArtifactMetadata(artifact);
  return <article className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" data-testid={`artifact-${artifact.artifactId}`}><div className="flex flex-wrap items-start justify-between gap-3"><div><div className="font-mono text-sm text-on-surface">{artifact.artifactId}</div><div className="mt-1 text-xs text-outline">{rendered.title} · {artifact.status}</div></div><span className={cn("pill", artifact.status === "EVIDENCE_GAP" ? "bg-error-container/20 text-error" : "bg-tertiary-container/20 text-tertiary")}>{artifact.status}</span></div><dl className="mt-4 grid gap-x-5 gap-y-1 md:grid-cols-2">{rendered.fields.map((field) => <Fact key={field.label} label={field.label} value={field.value} />)}<Fact label="Producer Agent" value={artifact.producerAgentId} /><Fact label="Producer Executor" value={artifact.producerExecutorId} /></dl><div className="mt-4 rounded-lg border border-outline-variant/10 bg-surface-container-low p-3 text-xs"><div className="font-semibold text-on-surface">Lineage</div>{lineage?.missingReferences.length ? <div className="mt-1 text-error">EVIDENCE_GAP：缺失引用 {lineage.missingReferences.join(", ")}</div> : lineage ? <div className="mt-1 text-tertiary">{lineage.status} · 输入引用 {lineage.references.length} 个</div> : <div className="mt-1 text-outline">血缘尚未读取；不会补造引用。</div>}</div><div className="mt-3 text-[11px] text-outline">仅展示元数据、摘要和 digest；完整正文由 ResourceSpace Connector 保存。</div></article>;
}

function EvidenceList({ runId }: { readonly runId: string | undefined }) {
  const [artifacts, setArtifacts] = useState<readonly ArtifactRecord[]>([]);
  const [evidence, setEvidence] = useState<readonly EvidenceRecord[]>([]);
  const [lineage, setLineage] = useState<Readonly<Record<string, ArtifactLineage | null>>>({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const refresh = useCallback(() => {
    if (!runId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    void Promise.all([listArtifacts(runId), listEvidence(runId)]).then(async ([artifactPage, evidencePage]) => {
      setArtifacts(artifactPage.items);
      setEvidence(evidencePage.items);
      const pairs = await Promise.all(artifactPage.items.map(async (artifact) => {
        try { return [artifact.artifactId, await loadLineage(runId, artifact.artifactId)] as const; }
        catch { return [artifact.artifactId, null] as const; }
      }));
      setLineage(Object.fromEntries(pairs));
    }).catch((reason: unknown) => setError(errorMessage(reason))).finally(() => setLoading(false));
  }, [runId]);

  useEffect(() => refresh(), [refresh]);

  return <div data-testid="evidence-view">{loading && <div className={panelClass()} role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取 Evidence 元数据…</div>}{error && <div className={panelClass("error")} role="alert">{error}<button className="console-action ml-3" onClick={refresh}>重试</button></div>}{!runId && !loading && <div className={panelClass("warning")}>Evidence 页面需要从具体 Run 进入，避免跨 Run 混淆证据。</div>}{runId && !loading && !error && artifacts.length === 0 && <div className={panelClass("warning")} data-testid="evidence-gap-empty"><AlertTriangle className="mr-2 inline h-4 w-4" /><strong>EVIDENCE_GAP</strong>：当前 Run 没有可读取的 Artifact 元数据；没有正文或引用可自动补造。</div>}{runId && evidence.length > 0 && <section className="mt-4 rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm"><h2 className="mb-3 text-sm font-bold text-on-surface">Evidence 记录</h2><div className="space-y-2">{evidence.map((item) => <div key={item.evidenceId} className="rounded-lg border border-outline-variant/10 bg-surface-container-low px-3 py-2 text-xs"><div className="font-mono text-on-surface">{item.evidenceId} · {item.kind} · {item.status}</div><div className="mt-1 text-outline">{item.summary}{item.gapCode ? ` · gap=${item.gapCode}` : ""}</div></div>)}</div></section>}{artifacts.length > 0 && <div className="mt-4 space-y-4">{artifacts.map((artifact) => <EvidenceCard key={artifact.artifactId} artifact={artifact} lineage={lineage[artifact.artifactId] ?? null} />)}</div>}</div>;
}

function ApprovalList({ runId }: { readonly runId: string | undefined }) {
  const [approvals, setApprovals] = useState<readonly ApprovalRecord[]>([]);
  const [currentDigest, setCurrentDigest] = useState<string | null>(null);
  const [organizationFilter, setOrganizationFilter] = useState("");
  const [runFilter, setRunFilter] = useState("");
  const [riskFilter, setRiskFilter] = useState("");
  const [statusFilter, setStatusFilter] = useState("");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [pending, setPending] = useState<string | null>(null);

  const refresh = useCallback(() => {
    setLoading(true);
    setError(null);
    const runRequest = runId ? loadRun(runId).then((value) => setCurrentDigest(value.currentActionDigest)) : Promise.resolve();
    const filters: ApprovalFilters = runId ? {} : {
      organizationId: organizationFilter.trim() || undefined,
      runId: runFilter.trim() || undefined,
      risk: riskFilter || undefined,
      status: statusFilter || undefined,
    };
    void Promise.all([listApprovals(runId, runId ? undefined : organizationFilter.trim() || undefined, filters), runRequest]).then(([page]) => setApprovals(page.items)).catch((reason: unknown) => setError(errorMessage(reason))).finally(() => setLoading(false));
  }, [organizationFilter, riskFilter, runFilter, runId, statusFilter]);

  useEffect(() => refresh(), [refresh]);

  async function decide(approval: ApprovalRecord, response: "ALLOW_ONCE" | "DENY") {
    setPending(`${approval.decisionId}:${response}`);
    setError(null);
    setNotice(null);
    try {
      const decided = await decideApproval({ runId: approval.runId, organizationId: approval.organizationId, decisionId: approval.decisionId, agentInstanceId: approval.agentInstanceId, actionDigest: approval.actionDigest, response, idempotencyKey: approvalIdempotencyKey(approval.decisionId, response) });
      if (response === "DENY") {
        setNotice("已拒绝；不会产生副作用。");
      } else if (!decided.execution) {
        setNotice("已允许一次；决定已记录，但尚未收到执行结果，请检查 Evidence。");
      } else {
        const execution = decided.execution;
        setNotice(`允许一次已消费 · 执行 ${execution.status} · ${execution.code}${execution.resultId ? ` · Result ${execution.resultId}` : ""}${execution.summary ? ` · ${execution.summary}` : ""}`);
      }
      refresh();
    } catch (reason) {
      setError(errorMessage(reason));
    } finally {
      setPending(null);
    }
  }

  async function revoke(approval: ApprovalRecord) {
    setPending(`${approval.decisionId}:REVOKE`);
    setError(null);
    setNotice(null);
    try {
      await revokeApproval({ runId: approval.runId, organizationId: approval.organizationId, approvalId: approval.approvalId, idempotencyKey: approvalIdempotencyKey(approval.approvalId, "DENY") });
      setNotice("审批已撤销；旧的 ALLOW_ONCE 不再可消费。");
      refresh();
    } catch (reason) {
      setError(errorMessage(reason));
    } finally {
      setPending(null);
    }
  }

  async function createLease(approval: ApprovalRecord, bindingId: string, ttlSeconds: number) {
    if (!approval.capability || !approval.policySetId || !approval.resourceSpaceId) return;
    setPending(`${approval.decisionId}:LEASE`);
    setError(null);
    setNotice(null);
    try {
      const lease = await createScopedPolicyLease({
        runId: approval.runId,
        organizationId: approval.organizationId,
        resourceSpaceId: approval.resourceSpaceId,
        policySetId: approval.policySetId,
        policyVersion: approval.policyVersion ?? 1,
        bindingId,
        capability: approval.capability,
        ttlSeconds,
        idempotencyKey: approvalIdempotencyKey(approval.approvalId, "DENY"),
      });
      setNotice(`已创建受限 Policy Lease ${lease.leaseId}；TTL ${ttlSeconds} 秒，无永久免确认。`);
      refresh();
    } catch (reason) {
      setError(errorMessage(reason));
    } finally {
      setPending(null);
    }
  }

  return <div data-testid="approval-view">{!runId && <div className="mb-4 grid gap-3 rounded-xl border border-outline-variant/20 bg-surface-container-low p-4 sm:grid-cols-2 lg:grid-cols-5"><label className="text-xs text-outline">Organization<input aria-label="Organization filter" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface px-2 py-1.5 text-xs text-on-surface" value={organizationFilter} onChange={(event) => setOrganizationFilter(event.target.value)} placeholder="全部组织" /></label><label className="text-xs text-outline">Run<input aria-label="Run filter" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface px-2 py-1.5 text-xs text-on-surface" value={runFilter} onChange={(event) => setRunFilter(event.target.value)} placeholder="全部 Run" /></label><label className="text-xs text-outline">风险<select aria-label="Risk filter" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface px-2 py-1.5 text-xs text-on-surface" value={riskFilter} onChange={(event) => setRiskFilter(event.target.value)}><option value="">全部风险</option><option value="MEDIUM">MEDIUM</option><option value="HIGH">HIGH</option><option value="CRITICAL">CRITICAL</option><option value="LOW">LOW</option></select></label><label className="text-xs text-outline">状态<select aria-label="Status filter" className="mt-1 w-full rounded-lg border border-outline-variant/30 bg-surface px-2 py-1.5 text-xs text-on-surface" value={statusFilter} onChange={(event) => setStatusFilter(event.target.value)}><option value="">全部状态</option><option value="WAITING">WAITING</option><option value="ALLOWED_ONCE">ALLOWED_ONCE</option><option value="DENIED">DENIED</option><option value="REVOKED">REVOKED</option><option value="EXPIRED">EXPIRED</option><option value="CONSUMED">CONSUMED</option></select></label><div className="flex items-end gap-2"><button className="console-action bg-primary text-on-primary" onClick={refresh}>应用筛选</button><button className="console-action" onClick={() => { setOrganizationFilter(""); setRunFilter(""); setRiskFilter(""); setStatusFilter(""); }}>重置</button></div></div>}{loading && <div className={panelClass()} role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取审批…</div>}{error && <div className={panelClass("error")} role="alert">{error}<button className="console-action ml-3" onClick={refresh}>重试</button></div>}{notice && <div className={cn(panelClass("success"), "mt-3")} role="status"><CheckCircle2 className="mr-2 inline h-4 w-4" />{notice}</div>}{!loading && !error && approvals.length === 0 && <div className={panelClass("warning")} data-testid="approval-empty">当前没有待处理审批。默认拒绝；未知决定不会放行。</div>}<div className="mt-4 space-y-4">{approvals.map((approval) => <ApprovalCard key={approval.decisionId} approval={approval} currentDigest={currentDigest} onDecision={(value, response) => void decide(value, response)} onRevoke={(value) => void revoke(value)} onLease={(value, bindingId, ttlSeconds) => void createLease(value, bindingId, ttlSeconds)} pending={pending} />)}</div></div>;
}

export default function ApprovalEvidence() {
  const { runId } = useParams<{ runId?: string }>();
  const location = useLocation();
  const evidenceMode = location.pathname.includes("evidence");
  const title = evidenceMode ? "Evidence" : "Approvals";
  return <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="approval-evidence"><div className="mx-auto max-w-7xl"><header className="mb-5 flex flex-wrap items-start gap-4"><div className="min-w-0 flex-1"><div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / {title}</div><h1 className="font-headline text-2xl font-bold text-on-surface">{title}</h1><p className="mt-1 text-xs text-outline">{evidenceMode ? "只读元数据、血缘和显式 Evidence gap；正文仍在 ResourceSpace。" : "核对身份链、Capability、目标、参数摘要、Policy、digest 和 TTL；只支持允许一次或拒绝。"}</p></div><div className="flex flex-wrap gap-2"><Link className="console-action" to={runId ? `/runs/${encodeURIComponent(runId)}` : "/runs"}>返回 Run</Link><Link className="console-action" to="/approvals">审批总览</Link><Link className="console-action" to="/evidence">Evidence 总览</Link></div></header>{evidenceMode ? <EvidenceList runId={runId} /> : <ApprovalList runId={runId} />}</div></div>;
}
