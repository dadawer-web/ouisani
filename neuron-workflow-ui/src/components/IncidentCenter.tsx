import { useCallback, useEffect, useState } from "react";
import { AlertCircle, CheckCircle2, CircleAlert, Loader2, RefreshCw, ShieldAlert } from "lucide-react";
import { Link } from "react-router-dom";
import { ApiError } from "@/lib/api";
import { acknowledgeIncident, explainIncidentError, listIncidents, listProviderCircuits, resolveIncident, type Incident, type ProviderCircuit } from "@/lib/incidents";
import { cn } from "@/lib/utils";

const STATUS_LABELS: Record<string, string> = { OPEN: "待处理", ACKNOWLEDGED: "已确认", RESOLVED: "已解决" };
const SEVERITY_LABELS: Record<string, string> = { INFO: "提示", WARNING: "警告", HIGH: "高", CRITICAL: "严重" };

function formatTime(value: string): string {
  if (!value) return "未提供";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "时间无效" : date.toLocaleString("zh-CN", { hour12: false });
}

function severityClass(value: string): string {
  return value === "CRITICAL" || value === "HIGH" ? "bg-error-container/25 text-error" : "bg-primary-container/25 text-primary";
}

function formatRetry(value: ProviderCircuit | null): string {
  if (!value) return "Retry-After 未知";
  if (value.retryAt) return `预计 ${formatTime(value.retryAt)}（约 ${Math.ceil(value.retryAfterMillis / 1000)} 秒）`;
  return "当前无重试时间";
}

function IncidentCard({ incident, circuit, busy, onAcknowledge, onResolve }: {
  readonly incident: Incident;
  readonly circuit: ProviderCircuit | null;
  readonly busy: boolean;
  readonly onAcknowledge: (incident: Incident) => void;
  readonly onResolve: (incident: Incident) => void;
}) {
  return (
    <article className="rounded-xl border border-outline-variant/15 bg-surface-container-lowest p-4 ambient-shadow-sm" data-testid={`incident-${incident.incidentId}`}>
      <div className="flex items-start gap-3">
        <div className={cn("mt-0.5 flex h-8 w-8 items-center justify-center rounded-lg", incident.status === "RESOLVED" ? "bg-tertiary-container/25" : "bg-error-container/20")}>
          {incident.status === "RESOLVED" ? <CheckCircle2 className="h-4 w-4 text-tertiary" /> : <ShieldAlert className="h-4 w-4 text-error" />}
        </div>
        <div className="min-w-0 flex-1"><div className="flex flex-wrap items-center gap-2"><h2 className="font-mono text-sm font-semibold text-on-surface">{incident.type}</h2><span className={cn("rounded-full px-2 py-1 text-[10px] font-semibold", severityClass(incident.severity))}>{SEVERITY_LABELS[incident.severity] ?? incident.severity}</span><span className="rounded-full bg-surface-container-high px-2 py-1 text-[10px] font-semibold text-outline">{STATUS_LABELS[incident.status] ?? incident.status}</span></div><p className="mt-1 break-all text-[10px] text-outline">key: {incident.incidentKey}</p></div>
        <span className="text-right text-[10px] text-outline">最近 {formatTime(incident.lastObservedAt)}</span>
      </div>
      <dl className="mt-4 grid gap-2 rounded-lg bg-surface-container-low px-3 py-3 text-xs sm:grid-cols-2">
        <div><dt className="text-[10px] uppercase tracking-wider text-outline">Organization</dt><dd className="mt-1 font-mono text-on-surface-variant">{incident.organizationId ?? "全局"}</dd></div>
        <div><dt className="text-[10px] uppercase tracking-wider text-outline">Run / Node</dt><dd className="mt-1 font-mono text-on-surface-variant">{incident.runId ?? "—"} / {incident.nodeId ?? "—"}</dd></div>
        <div><dt className="text-[10px] uppercase tracking-wider text-outline">Executor</dt><dd className="mt-1 font-mono text-on-surface-variant">{incident.executorId ?? "—"}</dd></div>
        <div><dt className="text-[10px] uppercase tracking-wider text-outline">当前 Action</dt><dd className="mt-1 break-all font-mono text-on-surface-variant">{incident.currentAction ?? "未知"}</dd></div>
        {incident.providerKey && <div><dt className="text-[10px] uppercase tracking-wider text-outline">Provider circuit</dt><dd className="mt-1 break-all font-mono text-on-surface-variant">{incident.providerKey}</dd></div>}
      </dl>
      {incident.providerKey && <div className="mt-3 rounded-lg border border-primary/25 bg-primary-container/10 px-3 py-3 text-xs text-on-surface-variant"><div className="font-semibold text-on-surface">Provider 级熔断：不会发送新的 LLM 请求，也不会启动自愈或工具重试。</div><div className="mt-1">状态：{circuit?.state ?? "OPEN（诊断读取中）"} · {formatRetry(circuit)}</div>{circuit?.lastFailureCategory && <div className="mt-1">分类：{circuit.lastFailureCategory} · Probe {circuit.probesInFlight}</div>}</div>}
      <p className="mt-3 text-xs leading-relaxed text-on-surface-variant"><span className="font-semibold text-on-surface">建议：</span>{incident.recommendedAction}</p>
      <p className="mt-1 text-[10px] text-outline">首次 {formatTime(incident.firstObservedAt)} · Evidence {incident.evidenceRefs.length > 0 ? `${incident.evidenceRefs.length} 条引用` : "待补齐"}</p>
      <div className="mt-3 flex flex-wrap gap-2">
        {incident.runId && <Link className="console-action" to={`/runs/${encodeURIComponent(incident.runId)}`}>打开 Run</Link>}
        {incident.providerKey && <Link className="console-action" to="/agent-network">人工切换 Provider / Executor</Link>}
        {incident.status === "OPEN" && <button className="console-action" onClick={() => onAcknowledge(incident)} disabled={busy}>确认</button>}
        {incident.status !== "RESOLVED" && <button className="inline-flex items-center gap-1.5 rounded-lg border border-error/25 px-3 py-2 text-[11px] font-semibold text-error hover:bg-error-container/15 disabled:opacity-50" onClick={() => onResolve(incident)} disabled={busy}>解决</button>}
        {busy && <Loader2 className="h-4 w-4 animate-spin self-center text-primary" />}
      </div>
    </article>
  );
}

export default function IncidentCenter() {
  const [incidents, setIncidents] = useState<readonly Incident[]>([]);
  const [status, setStatus] = useState("");
  const [severity, setSeverity] = useState("");
  const [organizationId, setOrganizationId] = useState("");
  const [organizationFilter, setOrganizationFilter] = useState("");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [circuits, setCircuits] = useState<readonly ProviderCircuit[]>([]);
  const [circuitError, setCircuitError] = useState(false);

  const refresh = useCallback(async () => {
    setLoading(true); setError(null);
    try {
      const next = (await listIncidents({
        organizationId: organizationFilter || undefined,
        status: status || undefined,
        severity: severity || undefined,
      })).items;
      setIncidents(next);
      setCircuitError(false);
      if (next.some((item) => item.providerKey || item.type === "PROVIDER_CIRCUIT_OPEN")) {
        try { setCircuits((await listProviderCircuits()).items); }
        catch { setCircuits([]); setCircuitError(true); }
      } else {
        setCircuits([]);
      }
    }
    catch (failure) { setIncidents([]); setError(failure); }
    finally { setLoading(false); }
  }, [organizationFilter, severity, status]);
  useEffect(() => { void refresh(); }, [refresh]);

  const mutate = async (incident: Incident, action: "acknowledge" | "resolve") => {
    setBusyId(incident.incidentId); setNotice(null);
    try {
      if (action === "acknowledge") {
        await acknowledgeIncident(incident.incidentId, "local-session", incident.organizationId);
      } else {
        await resolveIncident(incident.incidentId, incident.organizationId);
      }
      setNotice(action === "acknowledge" ? "Incident 已确认。" : "Incident 已解决。");
      await refresh();
    }
    catch (failure) { setError(failure); }
    finally { setBusyId(null); }
  };

  const authFailure = error instanceof ApiError && error.isAuthFailure;
  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="incident-center">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4"><div className="min-w-0 flex-1"><div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Center / Operations</div><h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Incident Center</h1><p className="mt-1 max-w-2xl text-xs leading-relaxed text-outline">只显示持久化健康与运行影响事实；恢复心跳不会自动解决 Incident 或复用旧 Lease。</p></div><div className="flex flex-wrap gap-2"><Link className="console-action" to="/">Control Tower</Link><Link className="console-action" to="/agent-network">Agent Network</Link><button className="console-action" onClick={() => void refresh()} disabled={loading}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新</button></div></header>
        <div className="mb-4 flex flex-wrap items-center gap-2 rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-3"><label className="text-[10px] font-semibold uppercase tracking-wider text-outline">组织<input aria-label="组织作用域" className="field ml-2 py-1 font-mono" placeholder="可选 organizationId" value={organizationId} onChange={(event) => setOrganizationId(event.target.value)} /></label><button className="console-action" onClick={() => setOrganizationFilter(organizationId.trim())}>应用作用域</button>{organizationFilter && <button className="console-action" onClick={() => { setOrganizationId(""); setOrganizationFilter(""); }}>全局 Incident</button>}<label className="text-[10px] font-semibold uppercase tracking-wider text-outline">状态<select className="field ml-2 py-1" value={status} onChange={(event) => setStatus(event.target.value)}><option value="">全部</option><option value="OPEN">待处理</option><option value="ACKNOWLEDGED">已确认</option><option value="RESOLVED">已解决</option></select></label><label className="text-[10px] font-semibold uppercase tracking-wider text-outline">严重度<select className="field ml-2 py-1" value={severity} onChange={(event) => setSeverity(event.target.value)}><option value="">全部</option><option value="CRITICAL">严重</option><option value="HIGH">高</option><option value="WARNING">警告</option><option value="INFO">提示</option></select></label></div>
        {notice && <div className="mb-4 rounded-xl border border-tertiary/25 bg-tertiary-container/10 px-4 py-3 text-xs text-tertiary" role="status">{notice}</div>}
        {loading && <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-8 text-center text-xs text-outline" data-state="loading"><Loader2 className="mx-auto mb-2 h-4 w-4 animate-spin" />正在读取持久化 Incident…</div>}
        {!loading && error && <div className="rounded-xl border border-error/25 bg-error-container/10 px-4 py-6 text-center" data-state="error"><AlertCircle className="mx-auto mb-2 h-5 w-5 text-error" /><div className="text-sm font-semibold text-error">{authFailure ? "会话失效" : "Incident API 不可用"}</div><div className="mt-1 text-xs text-outline">{explainIncidentError(error)}</div></div>}
        {!loading && !error && incidents.length === 0 && <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-10 text-center" data-state="empty"><CircleAlert className="mx-auto mb-2 h-6 w-6 text-outline" /><div className="text-sm font-semibold text-on-surface">当前没有匹配 Incident</div><div className="mt-1 text-xs text-outline">空状态来自后端持久事实，不代表未知状态等于正常。</div></div>}
        {!loading && !error && circuitError && <div className="mb-4 rounded-xl border border-primary/30 bg-primary-container/10 px-4 py-3 text-xs text-on-surface-variant">Provider 熔断仍以 Incident 持久事实为准；详细 Retry-After 当前不可用，请稍后刷新。</div>}
        {!loading && !error && incidents.length > 0 && <div className="grid gap-4 lg:grid-cols-2">{incidents.map((incident) => <IncidentCard key={incident.incidentId} incident={incident} circuit={circuits.find((value) => value.providerKey === incident.providerKey) ?? null} busy={busyId === incident.incidentId} onAcknowledge={(value) => void mutate(value, "acknowledge")} onResolve={(value) => void mutate(value, "resolve")} />)}</div>}
      </div>
    </div>
  );
}
