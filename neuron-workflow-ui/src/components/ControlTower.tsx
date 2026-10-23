import { useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import {
  Activity,
  AlertTriangle,
  ArrowUpRight,
  CircleAlert,
  CircleOff,
  Clock3,
  Cpu,
  RefreshCw,
  ShieldAlert,
  WalletCards,
  type LucideIcon,
} from "lucide-react";
import { AIOS_WS_URL } from "@/config";
import { ApiError, apiClient, getAuthSession } from "@/lib/api";
import {
  appendBlocker,
  loadControlTower,
  type ControlTowerApproval,
  type ControlTowerExecutor,
  type ControlTowerRun,
  type ControlTowerSection,
  type ControlTowerSnapshot,
} from "@/lib/controlTower";
import { RealtimeClient, type RealtimeStatus } from "@/lib/realtime";
import { cn } from "@/lib/utils";

const EXECUTOR_STATUSES = ["AVAILABLE", "DEGRADED", "OFFLINE", "QUARANTINED"];
const RUN_STATUSES = ["ACTIVE", "PAUSED", "BLOCKED", "INTERRUPTED"];

function countStatus<T extends { status: string }>(items: readonly T[], status: string): number {
  return items.filter((item) => item.status === status).length;
}

function countRunStatus(items: readonly ControlTowerRun[], status: string): number {
  if (status === "ACTIVE") {
    return items.filter((run) => ["ACTIVE", "RUNNING", "SUBMITTED"].includes(run.status)).length;
  }
  return countStatus(items, status);
}

function statusLabel(status: string): string {
  const labels: Record<string, string> = {
    AVAILABLE: "可用",
    DEGRADED: "降级",
    OFFLINE: "离线",
    QUARANTINED: "隔离",
    ACTIVE: "运行中",
    RUNNING: "运行中",
    PAUSED: "已暂停",
    BLOCKED: "已阻塞",
    INTERRUPTED: "已中断",
    PENDING: "待审批",
    WAITING: "待审批",
    APPROVED: "已批准",
    DENIED: "已拒绝",
    SUBMITTED: "待启动",
  };
  return labels[status] ?? status;
}

function formatTime(value: string | number | null | undefined): string {
  if (value === null || value === undefined) return "时间未知";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "时间未知" : date.toLocaleString("zh-CN", { hour12: false });
}

function sectionState<T>(section: ControlTowerSection<T>): ReactNode {
  if (section.status === "ready") return null;
  const labels: Record<string, string> = {
    loading: "加载中…",
    empty: "暂无后端记录",
    forbidden: "无权限查看此数据",
    unavailable: "控制平面 API 尚未接入",
    error: section.message ?? "数据加载失败",
  };
  const text = labels[section.status] ?? section.message ?? "数据不可用";
  const isError = section.status === "error" || section.status === "forbidden";
  return (
    <div
      className={cn(
        "rounded-lg border px-3 py-5 text-center text-xs",
        isError
          ? "border-error/25 bg-error-container/10 text-error"
          : "border-outline-variant/20 bg-surface-container-low text-outline",
      )}
      data-state={section.status}
    >
      {text}
    </div>
  );
}

function SectionHeader({ icon: Icon, title, link, linkLabel }: {
  readonly icon: LucideIcon;
  readonly title: string;
  readonly link: string;
  readonly linkLabel: string;
}) {
  return (
    <div className="mb-3 flex items-center gap-2">
      <Icon className="h-4 w-4 text-primary" />
      <h2 className="font-headline text-sm font-bold text-on-surface">{title}</h2>
      <a
        className="ml-auto inline-flex items-center gap-1 text-[10px] font-semibold text-primary hover:underline"
        href={link}
      >
        {linkLabel}
        <ArrowUpRight className="h-3 w-3" />
      </a>
    </div>
  );
}

function ExecutorCard({ section }: { readonly section: ControlTowerSection<ControlTowerExecutor> }) {
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="executor-title">
      <SectionHeader icon={Cpu} title="Executors" link="/agent-network" linkLabel="Agent Network" />
      {sectionState(section)}
      {section.status === "ready" && (
        <>
          <div className="mb-4 grid grid-cols-2 gap-2 sm:grid-cols-4">
            {EXECUTOR_STATUSES.map((status) => (
              <div key={status} className="rounded-lg bg-surface-container-low px-2.5 py-2">
                <div className="text-[10px] uppercase tracking-wider text-outline">{statusLabel(status)}</div>
                <div className="mt-1 font-mono text-lg font-semibold text-on-surface">
                  {countStatus(section.items, status)}
                </div>
              </div>
            ))}
          </div>
          <div className="space-y-1.5">
            {section.items.map((executor) => (
              <div key={executor.executorId} className="flex items-center gap-2 rounded-lg border border-outline-variant/15 px-2.5 py-2">
                <span className={cn("h-2 w-2 rounded-full", executor.status === "AVAILABLE" ? "bg-tertiary" : "bg-primary")} />
                <span className="min-w-0 flex-1 truncate font-mono text-xs text-on-surface">{executor.executorId}</span>
                <span className="text-[10px] text-outline">{statusLabel(executor.status)}</span>
                <span className="pill bg-surface-container-high text-outline">{executor.governanceLevel}</span>
              </div>
            ))}
          </div>
        </>
      )}
    </section>
  );
}

function RunCard({ section }: { readonly section: ControlTowerSection<ControlTowerRun> }) {
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="run-title">
      <SectionHeader icon={Activity} title="Runs" link="/missions" linkLabel="Mission Control" />
      {sectionState(section)}
      {section.status === "ready" && (
        <>
          <div className="mb-4 grid grid-cols-2 gap-2 sm:grid-cols-4">
            {RUN_STATUSES.map((status) => (
              <div key={status} className="rounded-lg bg-surface-container-low px-2.5 py-2">
                <div className="text-[10px] uppercase tracking-wider text-outline">{statusLabel(status)}</div>
                <div className="mt-1 font-mono text-lg font-semibold text-on-surface">
                  {countRunStatus(section.items, status)}
                </div>
              </div>
            ))}
          </div>
          <div className="space-y-1.5">
            {section.items.slice(0, 6).map((run) => (
              <div key={run.runId} className="flex items-center gap-2 rounded-lg border border-outline-variant/15 px-2.5 py-2">
                <span className="min-w-0 flex-1 truncate font-mono text-xs text-on-surface">{run.runId}</span>
                <span className="text-[10px] text-outline">{statusLabel(run.status)}</span>
                <span className="text-[10px] text-outline">{formatTime(run.updatedAt)}</span>
              </div>
            ))}
          </div>
        </>
      )}
    </section>
  );
}

function ApprovalCard({ section }: { readonly section: ControlTowerSection<ControlTowerApproval> }) {
  const pending = section.items.filter((item) => ["PENDING", "WAITING"].includes(item.status));
  const expiring = pending.filter((item) => {
    if (!item.expiresAt) return false;
    const expiry = new Date(item.expiresAt).getTime();
    return Number.isFinite(expiry) && expiry > Date.now() && expiry <= Date.now() + 24 * 60 * 60 * 1000;
  });
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="approval-title">
    <SectionHeader icon={ShieldAlert} title="Approvals" link="/approvals" linkLabel="Approval / Evidence" />
      {sectionState(section)}
      {section.status === "ready" && (
        <div className="grid grid-cols-2 gap-2">
          <div className="rounded-lg bg-surface-container-low px-3 py-3">
            <div className="text-[10px] uppercase tracking-wider text-outline">待审批</div>
            <div className="mt-1 font-mono text-2xl font-semibold text-on-surface">{pending.length}</div>
          </div>
          <div className="rounded-lg bg-surface-container-low px-3 py-3">
            <div className="text-[10px] uppercase tracking-wider text-outline">24h 内过期</div>
            <div className="mt-1 font-mono text-2xl font-semibold text-primary">{expiring.length}</div>
          </div>
        </div>
      )}
    </section>
  );
}

function BudgetCard({ budget }: { readonly budget: ControlTowerSnapshot["budget"] }) {
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm" aria-labelledby="budget-title">
      <div className="mb-3 flex items-center gap-2">
        <WalletCards className="h-4 w-4 text-primary" />
        <h2 id="budget-title" className="font-headline text-sm font-bold text-on-surface">Budget</h2>
      </div>
      <div className="flex min-h-[92px] items-center gap-3 rounded-lg border border-outline-variant/20 bg-surface-container-low px-3 py-3">
        {budget.kind === "unknown" ? (
          <>
            <CircleAlert className="h-5 w-5 text-outline" />
            <div>
              <div className="font-mono text-lg font-semibold text-on-surface">未知</div>
              <div className="text-xs text-outline">{budget.reason}；未知不等于 0</div>
            </div>
          </>
        ) : (
          <div>
            <div className="font-mono text-lg font-semibold text-on-surface">
              {budget.used} / {budget.limit === null ? "∞" : budget.limit} {budget.currency}
            </div>
            <div className="text-xs text-outline">已确认用量 / 上限</div>
          </div>
        )}
      </div>
    </section>
  );
}

function BlockerCard({ snapshot }: { readonly snapshot: ControlTowerSnapshot }) {
  const runBlockers = snapshot.runs.items.filter((run) =>
    ["BLOCKED", "INTERRUPTED"].includes(run.status),
  );
  const eventBlockers = snapshot.blockers;
  const evidenceRunId = runBlockers[0]?.runId ?? eventBlockers.find((blocker) => blocker.runId)?.runId ?? null;
  const evidenceHref = evidenceRunId ? `/runs/${encodeURIComponent(evidenceRunId)}/evidence` : "/evidence";
  const hasData = snapshot.runs.status === "ready" || eventBlockers.length > 0;
  return (
    <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm lg:col-span-2" aria-labelledby="blocker-title">
      <div className="mb-3 flex items-center gap-2">
        <AlertTriangle className="h-4 w-4 text-primary" />
        <h2 id="blocker-title" className="font-headline text-sm font-bold text-on-surface">Blocked / Interrupted / Evidence gap</h2>
        <a className="ml-auto inline-flex items-center gap-1 text-[10px] font-semibold text-primary hover:underline" href={evidenceHref}>
          查看证据
          <ArrowUpRight className="h-3 w-3" />
        </a>
      </div>
      {!hasData && sectionState(snapshot.runs)}
      {hasData && runBlockers.length === 0 && eventBlockers.length === 0 && (
        <div className="rounded-lg bg-surface-container-low px-3 py-5 text-center text-xs text-outline">暂无阻塞或证据缺口记录</div>
      )}
      <div className="space-y-1.5">
        {runBlockers.map((run) => (
          <div key={run.runId} className="flex items-start gap-2 rounded-lg border border-outline-variant/15 px-2.5 py-2">
            <CircleOff className="mt-0.5 h-3.5 w-3.5 flex-shrink-0 text-primary" />
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-2 text-xs font-semibold text-on-surface">
                <span className="font-mono">{run.runId}</span>
                <span className="text-outline">{statusLabel(run.status)}</span>
              </div>
              <div className="mt-0.5 truncate text-[10px] text-outline">{run.reason ?? "原因未提供"}</div>
              {run.evidenceGap && <div className="mt-0.5 text-[10px] text-primary">Evidence gap: {run.evidenceGap}</div>}
            </div>
          </div>
        ))}
        {eventBlockers.map((blocker) => (
          <div key={blocker.eventId} className="flex items-start gap-2 rounded-lg border border-outline-variant/15 px-2.5 py-2">
            <CircleAlert className="mt-0.5 h-3.5 w-3.5 flex-shrink-0 text-primary" />
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-2 text-xs font-semibold text-on-surface">
                <span>{blocker.type}</span>
                {blocker.runId && <span className="font-mono text-outline">{blocker.runId}</span>}
              </div>
              <div className="mt-0.5 truncate text-[10px] text-outline">{blocker.reason}</div>
              {blocker.evidenceGap && <div className="mt-0.5 text-[10px] text-primary">Evidence gap: {blocker.evidenceGap}</div>}
            </div>
            <span className="whitespace-nowrap text-[10px] text-outline">{formatTime(blocker.timestamp)}</span>
          </div>
        ))}
      </div>
    </section>
  );
}

function ConnectionBadge({ status }: { readonly status: RealtimeStatus }) {
  const connected = status === "open";
  const authFailed = status === "auth-failed";
  return (
    <span
      className={cn(
        "pill",
        connected
          ? "bg-tertiary-container/20 text-tertiary"
          : authFailed
            ? "bg-error-container/30 text-error"
            : "bg-surface-container-high text-outline",
      )}
      data-testid="control-tower-realtime"
    >
      <span className={cn("h-1.5 w-1.5 rounded-full", connected ? "bg-tertiary animate-soft-pulse" : "bg-outline")} />
      {connected ? "实时连接" : authFailed ? "会话失效" : "实时断线"}
    </span>
  );
}

export default function ControlTower() {
  const [snapshot, setSnapshot] = useState<ControlTowerSnapshot | null>(null);
  const [loadedAt, setLoadedAt] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [sessionExpired, setSessionExpired] = useState(false);
  const [realtimeStatus, setRealtimeStatus] = useState<RealtimeStatus>("idle");

  const refresh = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    setSessionExpired(false);
    try {
      const result = await loadControlTower();
      setSnapshot(result.snapshot);
      setLoadedAt(result.loadedAt);
    } catch (error) {
      if (error instanceof ApiError && error.isAuthFailure) {
        setSessionExpired(true);
      } else {
        setLoadError(error instanceof ApiError ? error.code : "控制面数据加载失败");
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();
    const realtime = new RealtimeClient({
      baseUrl: AIOS_WS_URL,
      path: "/api/system/stream",
      getSession: getAuthSession,
      beforeConnect: () => apiClient.ensureSession(),
      reconnect: { initialDelayMs: 1_000, maxDelayMs: 15_000, maxAttempts: 10 },
      onStateChange: setRealtimeStatus,
      onAuthFailure: () => setSessionExpired(true),
      onEvent: (event) => {
        setSnapshot((current) => {
          if (!current) return current;
          const nextBlockers = appendBlocker(current.blockers, event);
          return nextBlockers === current.blockers
            ? current
            : { ...current, blockers: nextBlockers };
        });
      },
    });
    realtime.connect();
    return () => realtime.dispose();
  }, [refresh]);

  const derived = useMemo(() => {
    const runs = snapshot?.runs.items ?? [];
    return {
      active: runs.filter((run) => ["ACTIVE", "RUNNING", "SUBMITTED"].includes(run.status)).length,
      paused: countStatus(runs, "PAUSED"),
      blocked: countStatus(runs, "BLOCKED"),
      interrupted: countStatus(runs, "INTERRUPTED"),
    };
  }, [snapshot]);

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="control-tower">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / Read only</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Control Tower</h1>
            <p className="mt-1 max-w-2xl text-xs leading-relaxed text-outline">
              只显示后端已确认的 Executor、Run、Approval 与 Evidence 状态；未知数据不会被当作零。
            </p>
          </div>
          <div className="flex items-center gap-2">
            <ConnectionBadge status={realtimeStatus} />
            {loadedAt && <span className="hidden text-[10px] text-outline sm:inline">更新于 {formatTime(loadedAt)}</span>}
            <button className="console-action" onClick={() => void refresh()} disabled={loading} aria-label="刷新控制塔数据">
              <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
              刷新
            </button>
            <a className="console-action" href="/operations">
              Operations
              <ArrowUpRight className="h-3.5 w-3.5" />
            </a>
            <a className="console-action" href="/incidents">
              Incidents
              <ArrowUpRight className="h-3.5 w-3.5" />
            </a>
            <a className="console-action" href="/chat">
              Chat / Tools
              <ArrowUpRight className="h-3.5 w-3.5" />
            </a>
          </div>
        </header>

        {sessionExpired && (
          <div className="mb-4 flex items-center gap-2 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-error" role="alert">
            <ShieldAlert className="h-4 w-4 flex-shrink-0" />
            会话失效，请重新建立本地会话后刷新。
          </div>
        )}
        {loadError && (
          <div className="mb-4 flex items-center gap-2 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-error" role="alert">
            <CircleAlert className="h-4 w-4 flex-shrink-0" />
            {loadError}
          </div>
        )}
        {loading && !snapshot && (
          <div className="mb-4 rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-3 text-xs text-outline" data-state="loading">
            正在读取后端控制面…
          </div>
        )}

        <div className="mb-5 grid grid-cols-2 gap-3 lg:grid-cols-4">
          {([
            { label: "运行中", count: derived.active, icon: Activity },
            { label: "已暂停", count: derived.paused, icon: Clock3 },
            { label: "已阻塞", count: derived.blocked, icon: AlertTriangle },
            { label: "已中断", count: derived.interrupted, icon: CircleOff },
          ] satisfies ReadonlyArray<{ label: string; count: number; icon: LucideIcon }>).map(({ label, count, icon: Icon }) => (
            <div key={String(label)} className="rounded-xl bg-surface-container-lowest px-4 py-3 ambient-shadow-sm">
              <div className="flex items-center gap-2 text-[10px] uppercase tracking-wider text-outline">
                <Icon className="h-3.5 w-3.5 text-primary" />
                {label}
              </div>
              <div className="mt-1 font-mono text-2xl font-semibold text-on-surface">{snapshot?.runs.status === "ready" ? count : "—"}</div>
            </div>
          ))}
        </div>

      {snapshot && (
          <div className="grid gap-4 lg:grid-cols-2">
            <BlockerCard snapshot={snapshot} />
            <ExecutorCard section={snapshot.executors} />
            <RunCard section={snapshot.runs} />
            <ApprovalCard section={snapshot.approvals} />
            <BudgetCard budget={snapshot.budget} />
          </div>
        )}

        {!loading && !snapshot && !sessionExpired && (
          <div className="rounded-xl border border-error/25 bg-error-container/10 px-4 py-5 text-center text-xs text-error" data-state="error">
            控制面暂时不可用；未显示任何本地或示例数据。
          </div>
        )}
      </div>
    </div>
  );
}
