import { useCallback, useEffect, useState, type FormEvent } from "react";
import { AlertCircle, CheckCircle2, CircleOff, Cpu, Link2, Loader2, Plus, RefreshCw, ShieldCheck } from "lucide-react";
import { Link } from "react-router-dom";
import { ApiError } from "@/lib/api";
import {
  explainControlPlaneError,
  explainGovernance,
  listExecutors,
  registerExecutor,
  setExecutorStatus,
  type ControlPlaneExecutor,
  type RegisterExecutorInput,
} from "@/lib/controlCenter";
import { cn } from "@/lib/utils";

const INPUT_CLASS = "field w-full";
const LABEL_CLASS = "mb-1 block text-[10px] font-semibold uppercase tracking-wider text-outline";

const INITIAL_FORM: RegisterExecutorInput = {
  executorId: "",
  adapterType: "http",
  protocolVersion: "1.0",
  governanceLevel: "MANAGED",
  capabilityId: "",
  capabilityName: "",
  capabilitySchemaVersion: "1.0",
  capabilityOperations: "observe",
  capabilityGovernanceLevel: "MANAGED",
};

const STATUS_LABELS: Record<string, string> = {
  REGISTERING: "注册中",
  AVAILABLE: "可用",
  DEGRADED: "降级",
  OFFLINE: "离线",
  QUARANTINED: "已隔离",
  DISABLED: "已禁用",
};

function statusLabel(value: string): string {
  return STATUS_LABELS[value] ?? value;
}

function formatTime(value: string | null): string {
  if (!value) return "未观测";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "时间无效" : date.toLocaleString("zh-CN", { hour12: false });
}

function statusClass(status: string): string {
  if (status === "AVAILABLE") return "bg-tertiary-container/25 text-tertiary";
  if (["DISABLED", "QUARANTINED", "OFFLINE"].includes(status)) return "bg-error-container/25 text-error";
  return "bg-primary-container/25 text-primary";
}

function loadErrorState(error: unknown): { readonly title: string; readonly detail: string } {
  if (error instanceof ApiError && error.isAuthFailure) {
    return { title: "会话失效", detail: "请重新建立本地会话后刷新；页面没有显示示例 Executor。" };
  }
  return { title: "控制平面不可用", detail: explainControlPlaneError(error) };
}

function Field({ label, name, value, onChange, required = true, placeholder, type = "text" }: {
  readonly label: string;
  readonly name: string;
  readonly value: string;
  readonly onChange: (value: string) => void;
  readonly required?: boolean;
  readonly placeholder?: string;
  readonly type?: string;
}) {
  return (
    <label className="block">
      <span className={LABEL_CLASS}>{label}</span>
      <input
        className={INPUT_CLASS}
        name={name}
        type={type}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        placeholder={placeholder}
        required={required}
      />
    </label>
  );
}

function GovernancePill({ level }: { readonly level: string }) {
  return (
    <span className="inline-flex items-center gap-1 rounded-full bg-surface-container-high px-2 py-1 text-[10px] font-semibold text-outline" title={explainGovernance(level)}>
      <ShieldCheck className="h-3 w-3 text-primary" />
      {level}
    </span>
  );
}

function ExecutorCard({
  executor,
  pendingAction,
  onRequestStatus,
}: {
  readonly executor: ControlPlaneExecutor;
  readonly pendingAction: string | null;
  readonly onRequestStatus: (executor: ControlPlaneExecutor, status: "AVAILABLE" | "DISABLED") => void;
}) {
  const status = executor.status;
  const canMarkAvailable = status === "REGISTERING" || status === "OFFLINE";
  const canDisable = !["DISABLED", "QUARANTINED"].includes(status);
  return (
    <article className="rounded-xl border border-outline-variant/15 bg-surface-container-lowest p-4 ambient-shadow-sm" data-testid={`executor-${executor.executorId}`}>
      <div className="flex items-start gap-3">
        <div className={cn("mt-0.5 flex h-8 w-8 items-center justify-center rounded-lg", status === "AVAILABLE" ? "bg-tertiary-container/25" : "bg-surface-container-high")}>
          <Cpu className={cn("h-4 w-4", status === "AVAILABLE" ? "text-tertiary" : "text-primary")} />
        </div>
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="truncate font-mono text-sm font-semibold text-on-surface">{executor.executorId}</h2>
            <span className={cn("rounded-full px-2 py-1 text-[10px] font-semibold", statusClass(status))}>{statusLabel(status)}</span>
            <GovernancePill level={executor.governanceLevel} />
          </div>
          <div className="mt-1 text-xs text-outline">
            adapter <span className="font-mono text-on-surface-variant">{executor.adapterType}</span>
            <span className="mx-1.5">·</span>
            protocol <span className="font-mono text-on-surface-variant">{executor.protocolVersion}</span>
          </div>
          <p className="mt-2 text-[11px] leading-relaxed text-outline">{explainGovernance(executor.governanceLevel)}</p>
        </div>
        <div className="hidden text-right text-[10px] text-outline sm:block">
          <div>最后心跳</div>
          <div className="mt-1 font-mono text-on-surface-variant">{formatTime(executor.observedAt)}</div>
        </div>
      </div>

      <div className="mt-4 rounded-lg bg-surface-container-low px-3 py-2">
        <div className="mb-2 text-[10px] font-semibold uppercase tracking-wider text-outline">Capability Manifest</div>
        {executor.capabilities.length === 0 ? (
          <div className="text-xs text-outline">未声明 Capability；不能通过兼容性检查。</div>
        ) : (
          <div className="flex flex-wrap gap-2">
            {executor.capabilities.map((capability) => (
              <span key={`${capability.capabilityId}-${capability.schemaVersion}`} className="rounded-md border border-outline-variant/20 px-2 py-1 text-[10px] text-on-surface-variant">
                <span className="font-mono">{capability.capabilityId}@{capability.schemaVersion}</span>
                <span className="mx-1 text-outline">·</span>
                {capability.operations.length > 0 ? capability.operations.join(", ") : "无操作"}
              </span>
            ))}
          </div>
        )}
      </div>

      <div className="mt-3 flex flex-wrap items-center gap-2">
        {canMarkAvailable && (
          <button
            className="console-action"
            onClick={() => onRequestStatus(executor, "AVAILABLE")}
            disabled={pendingAction !== null}
          >
            {pendingAction === `${executor.executorId}:AVAILABLE` && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            标记可用（测试心跳）
          </button>
        )}
        {canDisable && (
          <button
            className="inline-flex items-center gap-1.5 rounded-lg border border-error/25 px-3 py-2 text-[11px] font-semibold text-error hover:bg-error-container/15 disabled:opacity-50"
            onClick={() => onRequestStatus(executor, "DISABLED")}
            disabled={pendingAction !== null}
          >
            {pendingAction === `${executor.executorId}:DISABLED` && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <CircleOff className="h-3.5 w-3.5" />
            禁用测试 Executor
          </button>
        )}
        {status === "DISABLED" && <span className="text-[10px] text-error">已禁用；Router 不会为新 Run 选择它。</span>}
      </div>
    </article>
  );
}

export default function AgentNetwork() {
  const [executors, setExecutors] = useState<readonly ControlPlaneExecutor[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [form, setForm] = useState<RegisterExecutorInput>(INITIAL_FORM);
  const [formOpen, setFormOpen] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [pendingAction, setPendingAction] = useState<string | null>(null);
  const [confirmation, setConfirmation] = useState<ControlPlaneExecutor | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      setExecutors(await listExecutors());
    } catch (loadFailure) {
      setExecutors([]);
      setError(loadFailure);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const updateForm = (key: keyof RegisterExecutorInput, value: string) => {
    setForm((current) => ({ ...current, [key]: value }));
  };

  const handleRegister = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setSubmitting(true);
    setActionError(null);
    setNotice(null);
    try {
      await registerExecutor(form);
      setForm(INITIAL_FORM);
      setFormOpen(false);
      setNotice("Executor 已注册；请先发送测试心跳使其进入 AVAILABLE。重复提交使用新的命令幂等键。 ");
      await refresh();
    } catch (submitFailure) {
      setActionError(explainControlPlaneError(submitFailure));
    } finally {
      setSubmitting(false);
    }
  };

  const requestStatus = (executor: ControlPlaneExecutor, status: "AVAILABLE" | "DISABLED") => {
    setActionError(null);
    setNotice(null);
    if (status === "DISABLED") {
      setConfirmation(executor);
      return;
    }
    void applyStatus(executor, status);
  };

  const applyStatus = async (executor: ControlPlaneExecutor, status: "AVAILABLE" | "DISABLED") => {
    setPendingAction(`${executor.executorId}:${status}`);
    setActionError(null);
    setConfirmation(null);
    try {
      await setExecutorStatus(executor.executorId, status);
      setNotice(status === "DISABLED" ? `${executor.executorId} 已禁用；后续 Assignment 会被拒绝。` : `${executor.executorId} 已收到测试心跳，状态为 AVAILABLE。`);
      await refresh();
    } catch (statusFailure) {
      setActionError(explainControlPlaneError(statusFailure));
    } finally {
      setPendingAction(null);
    }
  };

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="agent-network">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Center / Agent Network</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Agent Network</h1>
            <p className="mt-1 max-w-2xl text-xs leading-relaxed text-outline">Executor 是可替换执行实现；本页只显示后端注册、Capability 和健康事实。</p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <a className="console-action" href="/">Control Tower</a>
            <Link className="console-action" to="/organizations">Organization</Link>
            <a className="console-action" href="/tools?surface=capabilities">Legacy Chat / Tools</a>
            <button className="console-action" onClick={() => void refresh()} disabled={loading} aria-label="刷新 Executor">
              <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
              刷新
            </button>
          </div>
        </header>

        <div className="mb-5 flex flex-wrap items-center gap-2 rounded-xl border border-primary/20 bg-primary-container/10 px-4 py-3 text-xs text-on-surface-variant">
          <Link2 className="h-4 w-4 flex-shrink-0 text-primary" />
          <span>可深链：</span>
          <span className="font-mono text-primary">/agent-network</span>
          <span className="text-outline">刷新页面会重新从 `/api/v1/executors` 读取。</span>
        </div>

        {notice && (
          <div className="mb-4 flex items-start gap-2 rounded-xl border border-tertiary/25 bg-tertiary-container/10 px-4 py-3 text-xs text-on-surface-variant" role="status">
            <CheckCircle2 className="mt-0.5 h-4 w-4 flex-shrink-0 text-tertiary" />
            <span>{notice}</span>
          </div>
        )}
        {actionError && (
          <div className="mb-4 flex items-start gap-2 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-error" role="alert">
            <AlertCircle className="mt-0.5 h-4 w-4 flex-shrink-0" />
            <span>{actionError}</span>
          </div>
        )}

        {confirmation && (
          <div className="mb-4 flex flex-wrap items-center gap-3 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-on-surface-variant" role="alertdialog" aria-label="确认禁用 Executor">
            <CircleOff className="h-4 w-4 flex-shrink-0 text-error" />
            <span className="flex-1">确认禁用 <span className="font-mono font-semibold">{confirmation.executorId}</span>？新 Run 不会再获得它；已有 Run 不会被自动迁移。</span>
            <button className="rounded-lg bg-error px-3 py-2 text-[11px] font-semibold text-on-error" onClick={() => void applyStatus(confirmation, "DISABLED")}>确认禁用</button>
            <button className="console-action" onClick={() => setConfirmation(null)}>取消</button>
          </div>
        )}

        <div className="mb-4 flex items-center gap-2">
          <Cpu className="h-4 w-4 text-primary" />
          <h2 className="font-headline text-sm font-bold text-on-surface">已注册 Executors</h2>
          <span className="pill bg-surface-container-high text-outline">{executors.length}</span>
          <button className="console-action ml-auto" onClick={() => setFormOpen((open) => !open)}>
            <Plus className="h-3.5 w-3.5" />
            注册测试 Executor
          </button>
        </div>

        {loading && <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-8 text-center text-xs text-outline" data-state="loading"><Loader2 className="mx-auto mb-2 h-4 w-4 animate-spin" />正在读取控制面…</div>}
        {!loading && error && (
          <div className="rounded-xl border border-error/25 bg-error-container/10 px-4 py-6 text-center" data-state="error">
            <AlertCircle className="mx-auto mb-2 h-5 w-5 text-error" />
            <div className="text-sm font-semibold text-error">{loadErrorState(error).title}</div>
            <div className="mt-1 text-xs text-outline">{loadErrorState(error).detail}</div>
          </div>
        )}
        {!loading && !error && executors.length === 0 && (
          <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-10 text-center" data-state="empty">
            <Cpu className="mx-auto mb-2 h-6 w-6 text-outline" />
            <div className="text-sm font-semibold text-on-surface">暂无注册 Executor</div>
            <div className="mt-1 text-xs text-outline">空状态来自后端；没有使用默认或示例数据。</div>
          </div>
        )}
        {!loading && !error && executors.length > 0 && (
          <div className="grid gap-4 lg:grid-cols-2">
            {executors.map((executor) => (
              <ExecutorCard key={executor.executorId} executor={executor} pendingAction={pendingAction} onRequestStatus={requestStatus} />
            ))}
          </div>
        )}

        {formOpen && (
          <form className="mt-5 rounded-xl border border-primary/20 bg-surface-container-lowest p-4 ambient-shadow-sm" onSubmit={(event) => void handleRegister(event)}>
            <div className="mb-4 flex items-start gap-2">
              <Plus className="mt-0.5 h-4 w-4 text-primary" />
              <div>
                <h2 className="font-headline text-sm font-bold text-on-surface">注册测试 Executor</h2>
                <p className="mt-1 text-xs text-outline">写入真实本地控制面；不会写入长期凭据。注册后需要显式测试心跳才可分配。</p>
              </div>
            </div>
            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
              <Field label="Executor ID" name="executorId" value={form.executorId} onChange={(value) => updateForm("executorId", value)} placeholder="executor-local" />
              <Field label="Adapter type" name="adapterType" value={form.adapterType} onChange={(value) => updateForm("adapterType", value)} />
              <Field label="Protocol version" name="protocolVersion" value={form.protocolVersion} onChange={(value) => updateForm("protocolVersion", value)} />
              <label className="block"><span className={LABEL_CLASS}>治理等级</span><select className={INPUT_CLASS} value={form.governanceLevel} onChange={(event) => updateForm("governanceLevel", event.target.value)}><option>OBSERVED</option><option>MANAGED</option><option>GOVERNED</option></select></label>
              <Field label="Capability ID" name="capabilityId" value={form.capabilityId} onChange={(value) => updateForm("capabilityId", value)} placeholder="cap-observe" />
              <Field label="Capability name" name="capabilityName" value={form.capabilityName} onChange={(value) => updateForm("capabilityName", value)} placeholder="observer" />
              <Field label="Capability schema" name="capabilitySchemaVersion" value={form.capabilitySchemaVersion} onChange={(value) => updateForm("capabilitySchemaVersion", value)} />
              <Field label="Operations（逗号分隔）" name="capabilityOperations" value={form.capabilityOperations} onChange={(value) => updateForm("capabilityOperations", value)} placeholder="observe" />
              <label className="block"><span className={LABEL_CLASS}>Capability 最低治理</span><select className={INPUT_CLASS} value={form.capabilityGovernanceLevel} onChange={(event) => updateForm("capabilityGovernanceLevel", event.target.value)}><option>OBSERVED</option><option>MANAGED</option><option>GOVERNED</option></select></label>
            </div>
            <div className="mt-4 flex justify-end gap-2"><button type="button" className="console-action" onClick={() => setFormOpen(false)}>取消</button><button type="submit" className="btn-primary-ink inline-flex items-center gap-2 rounded-lg px-4 py-2 text-xs font-semibold text-on-primary" disabled={submitting}>{submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}提交注册</button></div>
          </form>
        )}

        <div className="mt-5 rounded-xl border border-outline-variant/15 bg-surface-container-low px-4 py-3 text-xs text-outline">
          <span className="font-semibold text-on-surface-variant">治理提示：</span> OBSERVED 只表示可观测，MANAGED 不等于全链路受控；只有所有动作都回到受治理 Gateway 并有证据时才可标为 GOVERNED。
        </div>
      </div>
    </div>
  );
}
