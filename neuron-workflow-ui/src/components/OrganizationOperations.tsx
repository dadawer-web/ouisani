import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Activity, AlertTriangle, BarChart3, CircleAlert, RefreshCw, ShieldCheck, WalletCards } from "lucide-react";
import { AIOS_WS_URL } from "@/config";
import { apiClient, getAuthSession } from "@/lib/api";
import {
  loadOrganizationOperations,
  OperationsEventRefreshGate,
  type OperationsCount,
  type OperationsFilters,
  type OperationsLoadState,
  type OperationsSnapshot,
} from "@/lib/operations";
import { RealtimeClient, type RealtimeStatus } from "@/lib/realtime";
import { cn } from "@/lib/utils";

function formatNumber(value: number | null | undefined): string {
  return value === null || value === undefined ? "未知" : value.toLocaleString("zh-CN");
}

function formatPercent(value: number | null): string {
  return value === null ? "未知" : `${value.toFixed(1)}%`;
}

function formatInstant(value: string | null | undefined): string {
  if (!value) return "未提供";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "未提供" : date.toLocaleString("zh-CN", { hour12: false });
}

function toIso(value: string): string | undefined {
  if (!value) return undefined;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? undefined : date.toISOString();
}

function countFor(items: readonly OperationsCount[], key: string): number {
  return items.find((item) => item.key === key)?.count ?? 0;
}

function stateMessage(state: OperationsLoadState): string {
  switch (state) {
    case "empty": return "当前筛选范围没有已持久化运行事实";
    case "forbidden": return "会话无权限查看此 Operations 数据";
    case "error": return "Operations 数据加载失败";
    default: return "正在读取后端聚合快照…";
  }
}

function MetricCard({ label, value, detail, icon: Icon }: {
  readonly label: string;
  readonly value: string;
  readonly detail: string;
  readonly icon: typeof Activity;
}) {
  return (
    <div className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm">
      <div className="flex items-center gap-2 text-[10px] uppercase tracking-wider text-outline">
        <Icon className="h-3.5 w-3.5 text-primary" />
        {label}
      </div>
      <div className="mt-2 font-mono text-2xl font-semibold text-on-surface">{value}</div>
      <div className="mt-1 text-[10px] text-outline">{detail}</div>
    </div>
  );
}

function CountBars({ items, emptyLabel = "暂无记录" }: {
  readonly items: readonly OperationsCount[];
  readonly emptyLabel?: string;
}) {
  const hasCount = items.some((item) => item.count > 0);
  if (!hasCount) return <div className="rounded-lg bg-surface-container-low px-3 py-4 text-center text-xs text-outline">{emptyLabel}</div>;
  const max = Math.max(...items.map((item) => item.count), 1);
  return (
    <div className="space-y-2">
      {items.filter((item) => item.count > 0).map((item) => (
        <div key={item.key} className="grid grid-cols-[7rem_1fr_3rem] items-center gap-2 text-xs">
          <span className="truncate text-outline">{item.key}</span>
          <span className="h-2 rounded-full bg-surface-container-high">
            <span className="block h-2 rounded-full bg-primary" style={{ width: `${(item.count / max) * 100}%` }} />
          </span>
          <span className="text-right font-mono text-on-surface">{formatNumber(item.count)}</span>
        </div>
      ))}
    </div>
  );
}

function GovernanceCard({ snapshot }: { readonly snapshot: OperationsSnapshot }) {
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="operations-governance">
      <div className="mb-3 flex items-center gap-2">
        <ShieldCheck className="h-4 w-4 text-primary" />
        <h2 id="operations-governance" className="font-headline text-sm font-bold text-on-surface">治理覆盖</h2>
      </div>
      <div className="mb-3 grid grid-cols-3 gap-2">
        <div className="rounded-lg bg-surface-container-low px-3 py-2"><div className="text-[10px] text-outline">声明范围</div><div className="mt-1 font-mono text-lg">{formatNumber(snapshot.governance.claimedScopeCount)}</div></div>
        <div className="rounded-lg bg-surface-container-low px-3 py-2"><div className="text-[10px] text-outline">受管范围</div><div className="mt-1 font-mono text-lg">{formatNumber(snapshot.governance.governedScopeCount)}</div></div>
        <div className="rounded-lg bg-surface-container-low px-3 py-2"><div className="text-[10px] text-outline">覆盖率</div><div className="mt-1 font-mono text-lg">{formatPercent(snapshot.governance.governedCoveragePercent)}</div></div>
      </div>
      <CountBars items={snapshot.governance.levels} />
      <p className="mt-3 text-[10px] leading-relaxed text-outline">{snapshot.governance.explanation}</p>
      <p className="mt-1 text-[10px] text-outline">等级：Connected / Observed / Managed / Governed / Recoverable；未将较低等级显示为完全受控。</p>
    </section>
  );
}

function DimensionsTable({ snapshot }: { readonly snapshot: OperationsSnapshot }) {
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm lg:col-span-2" aria-labelledby="operations-dimensions">
      <div className="mb-3 flex items-center gap-2">
        <BarChart3 className="h-4 w-4 text-primary" />
        <h2 id="operations-dimensions" className="font-headline text-sm font-bold text-on-surface">组织 / Mission / Role / Executor</h2>
      </div>
      {snapshot.dimensions.length === 0 ? (
        <div className="rounded-lg bg-surface-container-low px-3 py-5 text-center text-xs text-outline">没有已记录 Action 调用</div>
      ) : (
        <div className="custom-scrollbar overflow-x-auto">
          <table className="w-full min-w-[720px] text-left text-xs">
            <thead className="text-[10px] uppercase tracking-wider text-outline">
              <tr><th className="px-2 py-2">维度</th><th className="px-2 py-2">组织</th><th className="px-2 py-2">Mission</th><th className="px-2 py-2">Role</th><th className="px-2 py-2">Executor</th><th className="px-2 py-2 text-right">已记录 Action</th><th className="px-2 py-2 text-right">成本</th></tr>
            </thead>
            <tbody>
              {snapshot.dimensions.map((row) => (
                <tr key={`${row.dimension}:${row.organizationId}:${row.missionId ?? ""}:${row.roleId ?? ""}:${row.executorId ?? ""}`} className="border-t border-outline-variant/15">
                  <td className="px-2 py-2 font-semibold text-on-surface">{row.dimension}</td>
                  <td className="px-2 py-2 font-mono text-outline">{row.organizationId}</td>
                  <td className="px-2 py-2 font-mono text-outline">{row.missionId ?? "—"}</td>
                  <td className="px-2 py-2 font-mono text-outline">{row.roleId ?? "—"}</td>
                  <td className="px-2 py-2 font-mono text-outline">{row.executorId ?? "—"}</td>
                  <td className="px-2 py-2 text-right font-mono text-on-surface">{formatNumber(row.recordedActionCount)}</td>
                  <td className="px-2 py-2 text-right text-outline">{row.usage.costKnown ? `${formatNumber(row.usage.cost)} ${row.usage.currency ?? ""}` : "unknown"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

export default function OrganizationOperations() {
  const [form, setForm] = useState({ organizationId: "", runId: "", from: "", to: "" });
  const [filters, setFilters] = useState<OperationsFilters>({});
  const [snapshot, setSnapshot] = useState<OperationsSnapshot | null>(null);
  const [state, setState] = useState<OperationsLoadState>("error");
  const [errorCode, setErrorCode] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadedAt, setLoadedAt] = useState<number | null>(null);
  const [realtimeStatus, setRealtimeStatus] = useState<RealtimeStatus>("idle");
  const refreshTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    const result = await loadOrganizationOperations(filters);
    setSnapshot(result.snapshot);
    setState(result.state);
    setErrorCode(result.errorCode ?? null);
    setLoadedAt(result.loadedAt);
    setLoading(false);
  }, [filters]);

  useEffect(() => {
    let active = true;
    const gate = new OperationsEventRefreshGate();
    void refresh();
    const realtime = new RealtimeClient({
      baseUrl: AIOS_WS_URL,
      path: "/api/system/stream",
      getSession: getAuthSession,
      beforeConnect: () => apiClient.ensureSession(),
      reconnect: { initialDelayMs: 1_000, maxDelayMs: 15_000, maxAttempts: 10 },
      onStateChange: setRealtimeStatus,
      onAuthFailure: () => { if (active) setState("forbidden"); },
    });
    const unsubscribe = realtime.subscribe({
      ...(filters.organizationId ? { organizationId: filters.organizationId } : {}),
      ...(filters.runId ? { runId: filters.runId } : {}),
    }, (event) => {
      if (!gate.accept(event) || !active || refreshTimer.current) return;
      refreshTimer.current = setTimeout(() => {
        refreshTimer.current = null;
        if (active) void refresh();
      }, 250);
    });
    realtime.connect();
    return () => {
      active = false;
      unsubscribe();
      realtime.dispose();
      if (refreshTimer.current) {
        clearTimeout(refreshTimer.current);
        refreshTimer.current = null;
      }
    };
  }, [filters, refresh]);

  const summary = useMemo(() => {
    const actionCount = snapshot?.dimensions
      .filter((row) => row.dimension === "ORGANIZATION")
      .reduce((sum, row) => sum + row.recordedActionCount, 0) ?? 0;
    return { actionCount, riskHigh: countFor(snapshot?.actionRisk ?? [], "HIGH") };
  }, [snapshot]);

  const submitFilters = () => {
    setFilters({
      ...(form.organizationId.trim() ? { organizationId: form.organizationId.trim() } : {}),
      ...(form.runId.trim() ? { runId: form.runId.trim() } : {}),
      ...(toIso(form.from) ? { from: toIso(form.from) } : {}),
      ...(toIso(form.to) ? { to: toIso(form.to) } : {}),
    });
  };

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="organization-operations">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Center / Read only</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Organization Operations</h1>
            <p className="mt-1 max-w-3xl text-xs leading-relaxed text-outline">只聚合已持久化的运行事实；Provider 未报告的 token、调用成本和预算保持 unknown。</p>
          </div>
          <div className="flex items-center gap-2">
            <span className={cn("pill", realtimeStatus === "open" ? "bg-tertiary-container/20 text-tertiary" : "bg-surface-container-high text-outline")} data-testid="operations-realtime">
              <span className={cn("h-1.5 w-1.5 rounded-full", realtimeStatus === "open" ? "bg-tertiary animate-soft-pulse" : "bg-outline")} />
              {realtimeStatus === "open" ? "实时连接" : "实时断线"}
            </span>
            {loadedAt && <span className="hidden text-[10px] text-outline sm:inline">更新于 {formatInstant(new Date(loadedAt).toISOString())}</span>}
            <button className="console-action" onClick={() => void refresh()} disabled={loading}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新</button>
          </div>
        </header>

        <form className="mb-5 grid gap-3 rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm sm:grid-cols-2 lg:grid-cols-5" onSubmit={(event) => { event.preventDefault(); submitFilters(); }}>
          <label className="text-[10px] text-outline">Organization<input className="field mt-1 w-full" value={form.organizationId} onChange={(event) => setForm((current) => ({ ...current, organizationId: event.target.value }))} placeholder="全部组织" /></label>
          <label className="text-[10px] text-outline">Run<input className="field mt-1 w-full" value={form.runId} onChange={(event) => setForm((current) => ({ ...current, runId: event.target.value }))} placeholder="全部 Run" /></label>
          <label className="text-[10px] text-outline">From<input className="field mt-1 w-full" type="datetime-local" value={form.from} onChange={(event) => setForm((current) => ({ ...current, from: event.target.value }))} /></label>
          <label className="text-[10px] text-outline">To<input className="field mt-1 w-full" type="datetime-local" value={form.to} onChange={(event) => setForm((current) => ({ ...current, to: event.target.value }))} /></label>
          <button className="console-action self-end justify-center" type="submit">应用筛选</button>
        </form>

        {loading && !snapshot && <div className="mb-4 rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-3 text-xs text-outline" data-state="loading">正在读取后端 Operations 快照…</div>}
        {(state === "forbidden" || state === "error") && !snapshot && <div className="mb-4 flex items-center gap-2 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-error" role="alert"><CircleAlert className="h-4 w-4" />{stateMessage(state)}{errorCode && <span className="font-mono">({errorCode})</span>}</div>}
        {state === "empty" && snapshot && <div className="mb-4 rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-3 text-xs text-outline" data-state="empty">{stateMessage(state)}</div>}

        {snapshot && (
          <>
            <div className="mb-5 grid grid-cols-2 gap-3 lg:grid-cols-5">
              <MetricCard label="已记录 Action" value={formatNumber(summary.actionCount)} detail="来自 execution_action_facts" icon={Activity} />
              <MetricCard label="高风险 Action" value={formatNumber(summary.riskHigh)} detail="由 Approval risk 事实聚合" icon={AlertTriangle} />
              <MetricCard label="待审批" value={formatNumber(snapshot.approvals.waiting)} detail="当前筛选范围" icon={CircleAlert} />
              <MetricCard label="路由失败" value={formatNumber(snapshot.routes.failureCount)} detail="只计明确 route rejection 事件" icon={BarChart3} />
              <MetricCard label="预算" value={snapshot.budget.known ? formatNumber(snapshot.budget.used) : "unknown"} detail={snapshot.budget.reason} icon={WalletCards} />
            </div>
            <div className="mb-5 grid gap-4 lg:grid-cols-2">
              <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="operations-risks"><div className="mb-3 flex items-center gap-2"><AlertTriangle className="h-4 w-4 text-primary" /><h2 id="operations-risks" className="font-headline text-sm font-bold text-on-surface">Action 风险分布</h2></div><CountBars items={snapshot.actionRisk} /></section>
              <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="operations-approvals"><div className="mb-3 flex items-center gap-2"><CircleAlert className="h-4 w-4 text-primary" /><h2 id="operations-approvals" className="font-headline text-sm font-bold text-on-surface">Approval / 拒绝 / 撤销</h2></div><CountBars items={snapshot.approvals.statuses} /><div className="mt-3 grid grid-cols-3 gap-2 text-[10px] text-outline"><span>待审批 {snapshot.approvals.waiting}</span><span>拒绝 {snapshot.approvals.denied}</span><span>撤销 {snapshot.approvals.revoked}</span></div></section>
              <GovernanceCard snapshot={snapshot} />
              <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="operations-quality"><div className="mb-3 flex items-center gap-2"><WalletCards className="h-4 w-4 text-primary" /><h2 id="operations-quality" className="font-headline text-sm font-bold text-on-surface">成本、预算与数据质量</h2></div><div className="rounded-lg bg-surface-container-low px-3 py-3 text-xs text-outline"><div>Token：<span className="font-semibold text-on-surface">{snapshot.usage.tokensKnown ? "reported" : "unknown"}</span></div><div className="mt-1">Cost：<span className="font-semibold text-on-surface">{snapshot.usage.costKnown ? "reported" : "unknown"}</span></div><div className="mt-1">预算：<span className="font-semibold text-on-surface">{snapshot.budget.known ? "reported" : "unknown"}</span></div><div className="mt-1">{snapshot.dataQuality.partial ? "部分数据：" : "数据完整"}{snapshot.dataQuality.unknownFields.join("、") || "无"}</div></div><p className="mt-3 text-[10px] leading-relaxed text-outline">成本不是由 Action 数量估算；Provider 只报告 token 时保留 token、将 cost 显示为 unknown；报告 0 也不会被改写成 unknown。</p></section>
            </div>
            <DimensionsTable snapshot={snapshot} />
            <div className="mt-4 rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-3 text-[10px] leading-relaxed text-outline"><span className="font-semibold text-on-surface">查询范围：</span>{snapshot.organizationId ?? "全部组织"} / {snapshot.runId ?? "全部 Run"} / {formatInstant(snapshot.fromInclusive)} — {formatInstant(snapshot.toExclusive)}。<span className="ml-2">路由数据源：{snapshot.routes.source}。</span></div>
          </>
        )}
      </div>
    </div>
  );
}
