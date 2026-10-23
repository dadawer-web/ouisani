import { useCallback, useEffect, useRef, useState } from "react";
import { AlertTriangle, Download, FileText, Fingerprint, GitBranch, LoaderCircle, RefreshCw, ShieldAlert, ShieldCheck } from "lucide-react";
import { ApiError } from "@/lib/api";
import { exportEvidence, loadEvidenceReplay, type EvidenceBundle, type ReplayArtifactEntry } from "@/lib/evidenceReplay";
import { renderArtifactMetadata } from "@/lib/artifactRenderers";
import { cn } from "@/lib/utils";

interface EvidenceReplayPanelProps {
  readonly runId: string;
  readonly organizationId: string;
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

function date(value: string | null): string {
  if (!value) return "时间未知";
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? "时间未知" : parsed.toLocaleString("zh-CN", { hour12: false });
}

function errorMessage(value: unknown): string {
  if (value instanceof ApiError && value.isAuthFailure) return "会话失效；请重新登录后再读取 Evidence。";
  if (value instanceof ApiError) return value.message;
  return "Evidence 服务不可用；没有使用本地示例数据替代。";
}

function Count({ label, value }: { readonly label: string; readonly value: number }) {
  return <div className="rounded-lg border border-outline-variant/15 bg-surface-container-low px-3 py-2"><div className="text-[10px] uppercase tracking-[0.12em] text-outline">{label}</div><div className="mt-1 text-lg font-semibold text-on-surface">{value}</div></div>;
}

function ArtifactCard({ artifact }: { readonly artifact: ReplayArtifactEntry }) {
  const rendered = renderArtifactMetadata({
    artifactId: artifact.artifactId,
    organizationId: artifact.organizationId,
    runId: artifact.runId,
    producerAgentId: artifact.producerAgentId,
    producerExecutorId: artifact.producerExecutorId,
    mediaType: artifact.mediaType,
    schemaVersion: artifact.schemaVersion,
    locationRef: artifact.locationRef,
    contentDigest: artifact.contentDigest,
    size: artifact.size,
    createdAt: artifact.createdAt,
    inputRefs: artifact.inputRefs,
    status: artifact.status,
    verificationCode: artifact.verificationCode,
  });
  return (
    <article className="rounded-lg border border-outline-variant/15 bg-surface-container-low p-3" data-testid={`replay-artifact-${artifact.artifactId}`}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2"><FileText className="h-4 w-4 shrink-0 text-primary" /><span className="break-all font-mono text-xs text-on-surface">{artifact.artifactId}</span></div>
        <span className="pill bg-surface-container-high text-outline">{rendered.kind === "patch" ? "patch renderer" : "metadata renderer"}</span>
      </div>
      <dl className="mt-2 grid gap-x-4 sm:grid-cols-2">
        <div className="py-1 text-xs"><dt className="text-outline">Media type</dt><dd className="break-all text-on-surface">{artifact.mediaType}</dd></div>
        <div className="py-1 text-xs"><dt className="text-outline">Digest</dt><dd className="break-all font-mono text-on-surface">{artifact.contentDigest}</dd></div>
        <div className="py-1 text-xs"><dt className="text-outline">ResourceSpace</dt><dd className="text-on-surface">{artifact.resourceSpaceId ?? "未知（旧记录）"}</dd></div>
        <div className="py-1 text-xs"><dt className="text-outline">Retention</dt><dd className="text-on-surface">{artifact.retentionPolicy ?? "未知（EVIDENCE_GAP）"}</dd></div>
        <div className="py-1 text-xs"><dt className="text-outline">Producer</dt><dd className="break-all text-on-surface">{artifact.producerAgentId ?? "未知"} / {artifact.producerExecutorId ?? "未知"}</dd></div>
        <div className="py-1 text-xs"><dt className="text-outline">Digest 校验</dt><dd className={artifact.digestVerified ? "text-tertiary" : "text-error"}>{artifact.digestVerified ? "已验证" : artifact.contentStatus}</dd></div>
      </dl>
      <div className="mt-2 text-[11px] text-outline">正文未在 Replay 页面加载；导出默认只提供脱敏内容或引用文件。{artifact.inputRefs.length > 0 ? ` 输入引用：${artifact.inputRefs.join(", ")}` : ""}</div>
    </article>
  );
}

function Verification({ bundle }: { readonly bundle: EvidenceBundle }) {
  const safe = bundle.verification.noGaps && bundle.verification.timelineComplete
    && bundle.verification.referencesComplete && bundle.verification.artifactDigestsVerified;
  return <div className={panelClass(safe ? "success" : "warning")} data-testid="replay-verification">
    {safe ? <ShieldCheck className="mr-2 inline h-4 w-4" /> : <ShieldAlert className="mr-2 inline h-4 w-4" />}
    {safe ? "Replay 完整且摘要已验证。" : "Replay 包含显式证据缺口或未验证摘要；未自动补造事实。"}
    <div className="mt-2 grid gap-1 text-xs sm:grid-cols-2">
      <span>只读：{bundle.verification.readOnly ? "是" : "否"}</span>
      <span>Timeline：{bundle.verification.timelineComplete ? "连续" : "有缺口"}</span>
      <span>引用：{bundle.verification.referencesComplete ? "完整" : "有缺口"}</span>
      <span>Artifact digest：{bundle.verification.artifactDigestsVerified ? "已验证" : "未完全验证"}</span>
      <span>重复 eventId：{bundle.verification.duplicateEventCount}</span>
      <span className="break-all">Bundle checksum：{bundle.bundleChecksum}</span>
    </div>
  </div>;
}

export default function EvidenceReplayPanel({ runId, organizationId }: EvidenceReplayPanelProps) {
  const [bundle, setBundle] = useState<EvidenceBundle | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [exportStatus, setExportStatus] = useState<string | null>(null);
  const [exporting, setExporting] = useState(false);
  const exportKey = useRef<string | null>(null);

  const refresh = useCallback(() => {
    setLoading(true);
    setError(null);
    void loadEvidenceReplay(runId, organizationId)
      .then(setBundle)
      .catch((reason: unknown) => setError(errorMessage(reason)))
      .finally(() => setLoading(false));
  }, [organizationId, runId]);

  useEffect(() => {
    exportKey.current = null;
    setBundle(null);
    setExportStatus(null);
    refresh();
  }, [refresh]);

  async function createExport() {
    if (exporting) return;
    exportKey.current ??= `evidence-export-${runId}`;
    setExporting(true);
    setExportStatus(null);
    try {
      const result = await exportEvidence({
        runId,
        organizationId,
        idempotencyKey: exportKey.current,
        scope: "RUN_DEFAULT",
        includeContent: false,
      });
      setExportStatus(`已生成脱敏导出 ${result.exportId} · ${result.manifestDigest}`);
    } catch (reason: unknown) {
      setExportStatus(errorMessage(reason));
    } finally {
      setExporting(false);
    }
  }

  if (loading && !bundle) return <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" data-testid="evidence-replay-loading"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取只读 Evidence Replay…</section>;
  if (error && !bundle) return <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" data-testid="evidence-replay-error"><div className={panelClass("error")} role="alert"><AlertTriangle className="mr-2 inline h-4 w-4" />{error}<button className="console-action ml-3" onClick={refresh}>重试</button></div></section>;
  if (!bundle) return null;

  return (
    <section className="rounded-xl bg-surface-container-lowest p-5 ambient-shadow-sm" data-testid="evidence-replay">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div><div className="flex items-center gap-2"><GitBranch className="h-4 w-4 text-primary" /><h2 className="text-sm font-bold text-on-surface">Evidence Replay</h2></div><p className="mt-1 text-xs text-outline">按 eventId + sequence 重放 {bundle.runId} 的持久事实；不重新执行 LLM、Tool 或外部服务。</p></div>
        <div className="flex flex-wrap gap-2"><button className="console-action" onClick={refresh} disabled={loading}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新</button><button className="console-action" onClick={() => void createExport()} disabled={exporting}><Download className="h-3.5 w-3.5" />{exporting ? "生成中" : "脱敏导出"}</button></div>
      </header>
      {exportStatus && <div className={cn(panelClass(exportStatus.startsWith("已生成") ? "success" : "error"), "mt-3")} role="status">{exportStatus}</div>}
      <div className="mt-4 grid gap-2 grid-cols-2 sm:grid-cols-4 lg:grid-cols-8">
        <Count label="Timeline" value={bundle.timeline.length} /><Count label="身份链" value={bundle.identityChain.length} /><Count label="Routes" value={bundle.routes.length} /><Count label="Delegations" value={bundle.delegations.length} /><Count label="Policy" value={bundle.policyDecisions.length} /><Count label="Actions" value={bundle.actions.length + bundle.executionActions.length} /><Count label="Messages" value={bundle.messages.length} /><Count label="Evidence" value={bundle.evidence.length} />
      </div>
      <div className="mt-4"><Verification bundle={bundle} /></div>
      <div className="mt-4 grid gap-5 lg:grid-cols-2">
        <div>
          <div className="mb-2 flex items-center gap-2"><Fingerprint className="h-4 w-4 text-primary" /><h3 className="text-xs font-bold text-on-surface">身份与版本</h3></div>
          <div className="rounded-lg border border-outline-variant/15 bg-surface-container-low p-3 text-xs"><div>Mission {bundle.versions.missionId} · Plan v{bundle.versions.planVersion}</div><div className="mt-1 text-outline">OrganizationVersion {bundle.versions.organizationVersionId ?? "未知"} · Policy {bundle.versions.policySetId ?? "未知"} v{bundle.versions.policyVersion ?? "?"}</div></div>
          {bundle.identityChain.length === 0 ? <div className="mt-2 text-xs text-outline">暂无可反查身份事实。</div> : <div className="mt-2 space-y-2">{bundle.identityChain.map((identity) => <div className="rounded-lg border border-outline-variant/10 bg-surface-container-low px-3 py-2 text-xs" key={identity.sourceId}><div className="font-mono text-on-surface">{identity.sourceId}</div><div className="mt-1 text-outline">Profile {identity.agentProfileId ?? "未知"} · AgentInstance {identity.agentInstanceId ?? "未知"} · Executor {identity.executorId ?? "未知"}</div><div className="mt-1 break-all text-outline">Delegation {identity.delegationId ?? "未知"} · PolicyDecision {identity.policyDecisionId ?? "未知"} · Approval {identity.approvalId ?? "未知"}</div></div>)}</div>}
        </div>
        <div>
          <div className="mb-2 flex items-center gap-2"><GitBranch className="h-4 w-4 text-primary" /><h3 className="text-xs font-bold text-on-surface">因果 Timeline</h3></div>
          {bundle.timeline.length === 0 ? <div className="text-xs text-outline" data-testid="replay-timeline-empty">暂无结构化事件；缺失不会由 Replay 补造。</div> : <div className="max-h-72 space-y-2 overflow-y-auto pr-1">{bundle.timeline.map((event) => <div className="rounded-lg border border-outline-variant/10 bg-surface-container-low px-3 py-2" key={event.eventId}><div className="flex flex-wrap gap-2 text-xs"><span className="font-mono text-on-surface">#{event.sequence} {event.type}</span><span className="text-outline">{date(event.timestamp)}</span></div><div className="mt-1 break-all text-[11px] text-outline">eventId {event.eventId} · {event.payloadKind}</div></div>)}</div>}
        </div>
      </div>
      <div className="mt-5"><div className="mb-2 flex items-center gap-2"><FileText className="h-4 w-4 text-primary" /><h3 className="text-xs font-bold text-on-surface">Artifact lineage</h3></div>{bundle.artifacts.length === 0 ? <div className="text-xs text-outline" data-testid="replay-artifacts-empty">暂无 Artifact 元数据。</div> : <div className="space-y-2">{bundle.artifacts.map((artifact) => <ArtifactCard artifact={artifact} key={artifact.artifactId} />)}</div>}</div>
      <div className="mt-5"><div className="mb-2 flex items-center gap-2"><AlertTriangle className="h-4 w-4 text-primary" /><h3 className="text-xs font-bold text-on-surface">Evidence gaps</h3></div>{bundle.gaps.length === 0 ? <div className={panelClass("success")} data-testid="replay-gaps-none">没有证据缺口。</div> : <div className="space-y-2" data-testid="replay-gaps">{bundle.gaps.map((gap, index) => <div className={panelClass("warning")} key={`${gap.code}-${gap.subject}-${index}`}><div className="font-mono text-xs">{gap.code} · {gap.subject}</div><div className="mt-1 text-xs text-outline">{gap.detail}</div></div>)}</div>}</div>
    </section>
  );
}
