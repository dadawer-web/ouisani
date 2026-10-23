import { useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import {
  AlertTriangle,
  Check,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  FileCheck2,
  Flag,
  LoaderCircle,
  LockKeyhole,
  Play,
  RefreshCw,
  ShieldCheck,
  Sparkles,
} from "lucide-react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { ApiError } from "@/lib/api";
import { explainControlPlaneError } from "@/lib/controlCenter";
import {
  capabilityPreflight,
  confirmPlan,
  createMission,
  createMissionCommandKeys,
  listPlans,
  loadMissionById,
  loadMissionCatalog,
  loadMissionContext,
  policyCoversResource,
  publishPlan,
  selectedPolicy,
  type CapabilityPreflight,
  type MissionCatalog,
  type MissionCommandKeys,
  type MissionContext,
  type MissionPlan,
  type MissionRecord,
} from "@/lib/missionControl";
import { cn } from "@/lib/utils";

const STEPS = [
  { title: "目标与验收", caption: "Mission intent" },
  { title: "Organization", caption: "归属组织" },
  { title: "ResourceSpace", caption: "工作区边界" },
  { title: "Policy / 预算", caption: "默认拒绝" },
  { title: "能力预检", caption: "不启动执行" },
  { title: "确认 Plan", caption: "不可变版本" },
] as const;

interface MissionForm {
  readonly missionId: string;
  readonly goal: string;
  readonly acceptanceConditions: string;
  readonly artifactContract: string;
  readonly organizationId: string;
  readonly resourceSpaceId: string;
  readonly policySetId: string;
  readonly budgetAcknowledged: boolean;
  readonly nodeId: string;
  readonly nodeKind: string;
  readonly nodeDescription: string;
}

const INITIAL_FORM: MissionForm = {
  missionId: "mission-local-",
  goal: "",
  acceptanceConditions: "",
  artifactContract: "",
  organizationId: "",
  resourceSpaceId: "",
  policySetId: "",
  budgetAcknowledged: false,
  nodeId: "node-1",
  nodeKind: "task",
  nodeDescription: "固定计划节点",
};

function lines(value: string): readonly string[] {
  return value.split(/\r?\n/).map((item) => item.trim()).filter(Boolean);
}

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return explainControlPlaneError(error);
  return "控制面离线或网络不可达；未使用本地示例数据替代。";
}

function fieldError(value: string): string | null {
  if (!value.trim()) return "必填。";
  return null;
}

function formatDate(value: string | null | undefined): string {
  if (!value) return "时间未知";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "时间未知" : date.toLocaleString("zh-CN", { hour12: false });
}

function StatusPanel({
  children,
  tone = "neutral",
  role,
}: {
  readonly children: ReactNode;
  readonly tone?: "neutral" | "error" | "success" | "warning";
  readonly role?: "alert" | "status";
}) {
  return (
    <div
      className={cn(
        "rounded-xl border px-4 py-4 text-sm",
        tone === "error" && "border-error/30 bg-error-container/10 text-error",
        tone === "success" && "border-tertiary/30 bg-tertiary-container/10 text-tertiary",
        tone === "warning" && "border-primary/30 bg-primary-container/10 text-on-surface",
        tone === "neutral" && "border-outline-variant/20 bg-surface-container-low text-outline",
      )}
      role={role}
    >
      {children}
    </div>
  );
}

function StepIcon({ index, active, complete }: { readonly index: number; readonly active: boolean; readonly complete: boolean }) {
  if (complete) return <Check className="h-4 w-4" aria-hidden="true" />;
  return <span className={cn("font-mono text-xs", active ? "text-on-primary" : "text-outline")}>{index + 1}</span>;
}

function FormField({
  label,
  htmlFor,
  children,
  hint,
}: {
  readonly label: string;
  readonly htmlFor: string;
  readonly children: ReactNode;
  readonly hint?: string;
}) {
  return (
    <label className="block" htmlFor={htmlFor}>
      <span className="mb-1.5 block text-xs font-semibold text-on-surface">{label}</span>
      {children}
      {hint && <span className="mt-1 block text-[11px] leading-relaxed text-outline">{hint}</span>}
    </label>
  );
}

function inputClass(disabled = false): string {
  return cn(
    "w-full rounded-lg border border-outline-variant/30 bg-surface-container-low px-3 py-2 text-sm text-on-surface outline-none transition focus:border-primary/60 focus:ring-2 focus:ring-primary/15",
    disabled && "cursor-not-allowed opacity-60",
  );
}

function PreflightCard({ preflight }: { readonly preflight: CapabilityPreflight }) {
  const ready = preflight.status === "READY";
  return (
    <div className="rounded-xl border border-outline-variant/20 bg-surface-container-lowest p-4" data-testid="capability-preflight">
      <div className="mb-3 flex items-start gap-3">
        {ready ? <ShieldCheck className="mt-0.5 h-5 w-5 text-tertiary" /> : <AlertTriangle className="mt-0.5 h-5 w-5 text-primary" />}
        <div className="min-w-0 flex-1">
          <h3 className="text-sm font-bold text-on-surface">Capability 缺口预检</h3>
          <p className="mt-1 text-xs leading-relaxed text-outline">
            这里只读核对 Profile、Assignment、Capability、版本和健康状态；不会分配 Executor，也不会启动 Run。
          </p>
        </div>
        <span className={cn("pill", ready ? "bg-tertiary-container/20 text-tertiary" : "bg-primary-container/20 text-primary")}>
          {ready ? "可继续" : "存在阻塞"}
        </span>
      </div>

      {ready ? (
        <div className="space-y-2" data-testid="capability-candidates">
          {preflight.candidates.map((candidate) => (
            <div key={`${candidate.agentProfileId}:${candidate.executorId}`} className="flex flex-wrap items-center gap-2 rounded-lg border border-tertiary/20 bg-tertiary-container/5 px-3 py-2 text-xs">
              <span className="font-semibold text-on-surface">{candidate.profileName}</span>
              <span className="text-outline">→</span>
              <span className="font-mono text-on-surface">{candidate.executorId}</span>
              <span className="text-outline">{candidate.adapterType}</span>
              <span className="ml-auto pill bg-surface-container-high text-outline">{candidate.governanceLevel}</span>
            </div>
          ))}
        </div>
      ) : (
        <div className="space-y-1.5" data-testid="capability-gaps">
          {preflight.gaps.length === 0 ? (
            <div className="text-xs text-outline">尚未有可预检的 Profile/Assignment 数据。</div>
          ) : preflight.gaps.map((gap) => (
            <div key={gap} className="rounded-lg border border-primary/20 bg-primary-container/5 px-3 py-2 text-xs text-on-surface">
              {gap}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

function PlanPreview({
  mission,
  plans,
  form,
  confirmed,
}: {
  readonly mission: MissionRecord | null;
  readonly plans: readonly MissionPlan[];
  readonly form: MissionForm;
  readonly confirmed: boolean;
}) {
  const currentPlan = plans.length > 0 ? plans[plans.length - 1] : null;
  return (
    <div className="rounded-xl border border-outline-variant/20 bg-surface-container-lowest p-4" data-testid="plan-preview">
      <div className="mb-3 flex items-start gap-3">
        <FileCheck2 className="mt-0.5 h-5 w-5 text-primary" />
        <div className="min-w-0 flex-1">
          <h3 className="text-sm font-bold text-on-surface">固定 Plan 预览</h3>
          <p className="mt-1 text-xs leading-relaxed text-outline">确认后 PlanVersion 只读；修改必须产生新版本，不覆盖已有 Run。</p>
        </div>
        {confirmed && <span className="pill bg-tertiary-container/20 text-tertiary">已确认</span>}
      </div>
      <div className="space-y-2 rounded-lg bg-surface-container-low px-3 py-3 text-xs">
        <div className="flex items-center justify-between gap-3">
          <span className="text-outline">Mission</span>
          <span className="font-mono text-on-surface">{(mission?.missionId ?? form.missionId) || "尚未创建"}</span>
        </div>
        <div className="flex items-center justify-between gap-3">
          <span className="text-outline">PlanVersion</span>
          <span className="font-mono text-on-surface">{currentPlan?.planVersion ?? "待发布"}</span>
        </div>
        <div className="flex items-start justify-between gap-3">
          <span className="text-outline">节点</span>
          <span className="text-right text-on-surface">{currentPlan?.nodeIds.join(", ") || form.nodeId}</span>
        </div>
        <div className="flex items-start justify-between gap-3">
          <span className="text-outline">描述</span>
          <span className="max-w-[65%] text-right text-on-surface">{form.nodeDescription}</span>
        </div>
      </div>
      {confirmed && (
        <div className="mt-3 flex items-center gap-2 text-xs text-tertiary">
          <LockKeyhole className="h-3.5 w-3.5" />
          服务器已确认此 PlanVersion；本页不会提供覆盖按钮。
        </div>
      )}
    </div>
  );
}

export default function MissionWizard() {
  const { missionId: routeMissionId } = useParams<{ missionId?: string }>();
  const navigate = useNavigate();
  const existingMissionId = routeMissionId && routeMissionId !== "new" ? routeMissionId : null;
  const [form, setForm] = useState<MissionForm>(() => ({
    ...INITIAL_FORM,
    ...(existingMissionId ? { missionId: existingMissionId } : {}),
  }));
  const [catalog, setCatalog] = useState<MissionCatalog | null>(null);
  const [context, setContext] = useState<MissionContext | null>(null);
  const [mission, setMission] = useState<MissionRecord | null>(null);
  const [plans, setPlans] = useState<readonly MissionPlan[]>([]);
  const [step, setStep] = useState(0);
  const [loading, setLoading] = useState(true);
  const [contextLoading, setContextLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [draftPlanVersion, setDraftPlanVersion] = useState<number | null>(null);
  const [confirmed, setConfirmed] = useState(false);
  const keysByMission = useRef(new Map<string, MissionCommandKeys>());

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(null);
    const request = existingMissionId
      ? loadMissionById(existingMissionId).then(({ mission: loadedMission, context: loadedContext }) => {
        if (!active) return;
        setMission(loadedMission);
        setContext(loadedContext);
        setForm((current) => ({
          ...current,
          missionId: loadedMission.missionId,
          organizationId: loadedMission.organizationId,
          resourceSpaceId: loadedMission.resourceSpaceId,
          policySetId: loadedMission.policySetId,
          goal: loadedMission.goal,
        }));
        setConfirmed(loadedMission.status === "CONFIRMED");
        setStep(loadedMission.status === "CONFIRMED" ? 5 : 0);
        return listPlans(loadedMission.missionId).then((loadedPlans) => {
          if (active) setPlans(loadedPlans);
        });
      })
      : loadMissionCatalog().then((loadedCatalog) => {
        if (!active) return;
        setCatalog(loadedCatalog);
        if (loadedCatalog.organizations.length === 1) {
          setForm((current) => ({ ...current, organizationId: loadedCatalog.organizations[0].organizationId }));
        }
      });

    request.catch((loadError: unknown) => {
      if (active) setError(errorMessage(loadError));
    }).finally(() => {
      if (active) setLoading(false);
    });
    return () => {
      active = false;
    };
  }, [existingMissionId]);

  useEffect(() => {
    if (!form.organizationId || existingMissionId) return;
    let active = true;
    setContextLoading(true);
    setContext(null);
    setError(null);
    loadMissionContext(form.organizationId).then((loadedContext) => {
      if (active) setContext(loadedContext);
    }).catch((loadError: unknown) => {
      if (active) setError(errorMessage(loadError));
    }).finally(() => {
      if (active) setContextLoading(false);
    });
    return () => {
      active = false;
    };
  }, [existingMissionId, form.organizationId]);

  const selectedResource = context?.resourceSpaces.find((item) => item.resourceSpaceId === form.resourceSpaceId);
  const policy = selectedPolicy(context, form.policySetId);
  const preflight = useMemo(
    () => context ? capabilityPreflight(context) : { status: "BLOCKED" as const, candidates: [], gaps: [] },
    [context],
  );
  const budgetKnown = false;
  const readOnly = confirmed;

  function update<K extends keyof MissionForm>(field: K, value: MissionForm[K]) {
    setForm((current) => ({ ...current, [field]: value }));
    setError(null);
    setNotice(null);
  }

  function keysForMission(missionKey: string): MissionCommandKeys {
    const existing = keysByMission.current.get(missionKey);
    if (existing) return existing;
    const created = createMissionCommandKeys(missionKey);
    keysByMission.current.set(missionKey, created);
    return created;
  }

  function validationError(): string | null {
    if (step === 0) {
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]{2,127}$/.test(form.missionId.trim())) return "Mission ID 需为 3-128 位稳定标识，不能使用展示名称代替。";
      if (fieldError(form.goal)) return "请填写目标。";
      if (lines(form.acceptanceConditions).length === 0) return "至少填写一条验收条件。";
      if (lines(form.artifactContract).length === 0) return "至少填写一项 Artifact contract。";
    }
    if (step === 1 && !form.organizationId) return "请选择 Organization。";
    if (step === 2) {
      if (contextLoading) return "ResourceSpace 正在加载。";
      if (!selectedResource) return "请选择有效的 ResourceSpace。";
    }
    if (step === 3) {
      if (!policy) return "请选择有效的 Policy。";
      if (!policyCoversResource(policy, form.resourceSpaceId)) return "当前 Policy 未绑定所选 ResourceSpace，默认拒绝。";
      if (!budgetKnown && !form.budgetAcknowledged) return "当前控制面没有预算事实，请确认“预算未知不等于 0”。";
    }
    if (step === 4 && preflight.status !== "READY") return "能力预检存在阻塞，不能确认 Plan。";
    if (step === 5) {
      if (!form.nodeId.trim() || !form.nodeDescription.trim()) return "固定 Plan 节点信息不完整。";
      if (confirmed) return null;
    }
    return null;
  }

  function next() {
    const validation = validationError();
    if (validation) {
      setError(validation);
      return;
    }
    setError(null);
    setStep((current) => Math.min(STEPS.length - 1, current + 1));
  }

  function back() {
    setError(null);
    setStep((current) => Math.max(0, current - 1));
  }

  async function confirmMission() {
    const validation = validationError();
    if (validation) {
      setError(validation);
      return;
    }
    if (readOnly) return;
    const missionKey = form.missionId.trim();
    const keys = keysForMission(missionKey);
    setSubmitting(true);
    setError(null);
    setNotice(null);
    try {
      const created = mission ?? await createMission({
        missionId: missionKey,
        organizationId: form.organizationId,
        resourceSpaceId: form.resourceSpaceId,
        policySetId: form.policySetId,
        policyVersion: policy?.policyVersion ?? 1,
        goal: form.goal,
        artifactContract: lines(form.artifactContract),
        acceptanceConditions: lines(form.acceptanceConditions),
        idempotencyKey: keys.create,
      });
      setMission(created);
      const version = draftPlanVersion ?? (plans.length > 0 ? Math.max(...plans.map((item) => item.planVersion)) + 1 : 1);
      setDraftPlanVersion(version);
      await publishPlan({
        missionId: created.missionId,
        planVersion: version,
        source: "TEMPLATE",
        nodes: [{
          nodeId: form.nodeId.trim(),
          kind: form.nodeKind.trim() || "task",
          description: form.nodeDescription.trim(),
          dependencies: [],
        }],
        idempotencyKey: keys.publish,
      });
      const publishedPlans = await listPlans(created.missionId);
      setPlans(publishedPlans);
      const confirmedMission = await confirmPlan(created.missionId, version, keys.confirm);
      const confirmedPlans = await listPlans(created.missionId);
      setMission(confirmedMission);
      setPlans(confirmedPlans.length > 0 ? confirmedPlans : publishedPlans);
      setConfirmed(true);
      setNotice(`Mission ${created.missionId} 的 PlanVersion ${version} 已确认；尚未启动 Run。`);
      navigate(`/missions/${encodeURIComponent(created.missionId)}`, { replace: true });
    } catch (submitError) {
      setError(errorMessage(submitError));
    } finally {
      setSubmitting(false);
    }
  }

  function retry() {
    window.location.reload();
  }

  if (loading) {
    return (
      <div className="h-full overflow-y-auto bg-surface px-4 py-6 sm:px-6 lg:px-8" data-testid="mission-wizard-loading">
        <StatusPanel role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取 Mission 控制面…</StatusPanel>
      </div>
    );
  }

  if (error && !catalog && !context && !mission) {
    return (
      <div className="h-full overflow-y-auto bg-surface px-4 py-6 sm:px-6 lg:px-8">
        <StatusPanel tone="error" role="alert">
          <div className="flex items-start gap-3">
            <CircleAlert className="mt-0.5 h-5 w-5 flex-shrink-0" />
            <div className="min-w-0 flex-1">
              <div className="font-semibold">无法读取 Mission 控制面</div>
              <div className="mt-1 text-xs">{error}</div>
              <button className="console-action mt-3" onClick={retry}><RefreshCw className="h-3.5 w-3.5" />重新读取</button>
            </div>
          </div>
        </StatusPanel>
      </div>
    );
  }

  const organization = catalog?.organizations.find((item) => item.organizationId === form.organizationId) ?? context?.organization;
  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="mission-wizard">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Plane / Mission Control</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Mission Control</h1>
            <p className="mt-1 max-w-3xl text-xs leading-relaxed text-outline">不打开 ChatSurface，按控制面事实创建 Mission、确认不可变 PlanVersion；确认后仍需由 Run Control 单独启动。</p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Link className="console-action" to="/"><Flag className="h-3.5 w-3.5" />Control Tower</Link>
            <Link className="console-action" to="/organizations"><Sparkles className="h-3.5 w-3.5" />Organization</Link>
          </div>
        </header>

        {notice && <StatusPanel tone="success" role="status"><Check className="mr-2 inline h-4 w-4" />{notice}</StatusPanel>}
        {error && <div className="mt-4"><StatusPanel tone="error" role="alert"><CircleAlert className="mr-2 inline h-4 w-4" />{error}</StatusPanel></div>}

        <div className="mt-5 grid gap-5 lg:grid-cols-[minmax(0,1fr)_280px]">
          <section className="min-w-0 rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm sm:p-6">
            <nav aria-label="Mission 创建步骤" className="mb-6 overflow-x-auto">
              <ol className="flex min-w-[680px] items-start gap-1">
                {STEPS.map((item, index) => {
                  const complete = index < step || (confirmed && index === STEPS.length - 1);
                  const active = index === step;
                  return (
                    <li key={item.title} className="flex min-w-0 flex-1 items-start gap-2">
                      <button
                        className={cn("flex h-7 w-7 flex-shrink-0 items-center justify-center rounded-full", active && "bg-primary text-on-primary", complete && !active && "bg-tertiary text-on-tertiary", !active && !complete && "bg-surface-container-high text-outline")}
                        onClick={() => index <= step && setStep(index)}
                        disabled={index > step || submitting}
                        aria-current={active ? "step" : undefined}
                        aria-label={`${index + 1}. ${item.title}`}
                      >
                        <StepIcon index={index} active={active} complete={complete} />
                      </button>
                      <div className="min-w-0">
                        <div className={cn("truncate text-[11px] font-semibold", active ? "text-on-surface" : "text-outline")}>{item.title}</div>
                        <div className="truncate text-[10px] text-outline">{item.caption}</div>
                      </div>
                      {index < STEPS.length - 1 && <div className="mt-3 h-px min-w-3 flex-1 bg-outline-variant/20" />}
                    </li>
                  );
                })}
              </ol>
            </nav>

            {step === 0 && (
              <div className="space-y-5" data-testid="mission-step-goal">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">定义目标与验收</h2>
                  <p className="mt-1 text-xs text-outline">目标、Artifact contract 和验收条件会成为 Mission 事实，不把对话文本当作状态。</p>
                </div>
                <FormField label="Mission ID" htmlFor="mission-id" hint="稳定标识，不使用展示名称作主键。">
                  <input id="mission-id" className={inputClass(readOnly)} value={form.missionId} onChange={(event) => update("missionId", event.target.value)} disabled={readOnly} />
                </FormField>
                <FormField label="目标" htmlFor="mission-goal">
                  <textarea id="mission-goal" className={cn(inputClass(readOnly), "min-h-24 resize-y")} value={form.goal} onChange={(event) => update("goal", event.target.value)} disabled={readOnly} placeholder="例如：读取输入目录并生成结构化报告" />
                </FormField>
                <div className="grid gap-4 md:grid-cols-2">
                  <FormField label="验收条件（每行一项）" htmlFor="mission-acceptance">
                    <textarea id="mission-acceptance" className={cn(inputClass(readOnly), "min-h-28 resize-y")} value={form.acceptanceConditions} onChange={(event) => update("acceptanceConditions", event.target.value)} disabled={readOnly} placeholder="报告包含摘要\n输入 digest 可复核" />
                  </FormField>
                  <FormField label="Artifact contract（每行一项）" htmlFor="mission-artifacts">
                    <textarea id="mission-artifacts" className={cn(inputClass(readOnly), "min-h-28 resize-y")} value={form.artifactContract} onChange={(event) => update("artifactContract", event.target.value)} disabled={readOnly} placeholder="application/json report\ntext/plain evidence" />
                  </FormField>
                </div>
              </div>
            )}

            {step === 1 && (
              <div className="space-y-5" data-testid="mission-step-organization">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">选择 Organization</h2>
                  <p className="mt-1 text-xs text-outline">Mission 独立绑定 Organization；不能跨组织读取或提交。</p>
                </div>
                <FormField label="Organization" htmlFor="mission-organization">
                  <select id="mission-organization" className={inputClass(readOnly)} value={form.organizationId} onChange={(event) => update("organizationId", event.target.value)} disabled={readOnly}>
                    <option value="">请选择 Organization</option>
                    {catalog?.organizations.map((item) => <option key={item.organizationId} value={item.organizationId}>{item.displayName} · {item.organizationId}</option>)}
                  </select>
                </FormField>
                {organization && <StatusPanel tone="success"><Check className="mr-2 inline h-4 w-4" />已选择 {organization.displayName}（{organization.organizationId}）。</StatusPanel>}
                {catalog?.organizations.length === 0 && <StatusPanel tone="warning" role="status">当前没有 Organization 事实；请先在 Organization 页面创建。</StatusPanel>}
              </div>
            )}

            {step === 2 && (
              <div className="space-y-5" data-testid="mission-step-resource">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">绑定 ResourceSpace</h2>
                  <p className="mt-1 text-xs text-outline">资源范围是服务器事实。未绑定、未知或禁止范围不会被向导自动放宽。</p>
                </div>
                {contextLoading && <StatusPanel role="status"><LoaderCircle className="mr-2 inline h-4 w-4 animate-spin" />正在读取 ResourceSpace…</StatusPanel>}
                {!contextLoading && context?.resourceSpaces.length === 0 && <StatusPanel tone="warning">当前 Organization 没有 ResourceSpace；请先建立明确的本地目录边界。</StatusPanel>}
                <FormField label="ResourceSpace" htmlFor="mission-resource">
                  <select id="mission-resource" className={inputClass(readOnly || contextLoading)} value={form.resourceSpaceId} onChange={(event) => update("resourceSpaceId", event.target.value)} disabled={readOnly || contextLoading}>
                    <option value="">请选择 ResourceSpace</option>
                    {context?.resourceSpaces.map((item) => <option key={item.resourceSpaceId} value={item.resourceSpaceId}>{item.resourceSpaceId} · {item.connectorType} · {item.accessMode}</option>)}
                  </select>
                </FormField>
                {selectedResource && <StatusPanel tone={selectedResource.accessMode === "DENY" ? "warning" : "success"}><ShieldCheck className="mr-2 inline h-4 w-4" />{selectedResource.connectorType} · {selectedResource.accessMode} · 保留策略：{selectedResource.retentionPolicy}</StatusPanel>}
              </div>
            )}

            {step === 3 && (
              <div className="space-y-5" data-testid="mission-step-policy">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">Policy 与预算边界</h2>
                  <p className="mt-1 text-xs text-outline">默认拒绝优先。当前 v1 没有预算事实接口，未知不等于 0。</p>
                </div>
                <FormField label="Policy" htmlFor="mission-policy" hint="仅显示当前 Organization 的服务器 Policy。">
                  <select id="mission-policy" className={inputClass(readOnly)} value={form.policySetId} onChange={(event) => update("policySetId", event.target.value)} disabled={readOnly}>
                    <option value="">请选择 Policy</option>
                    {context?.policies.map((item) => <option key={`${item.policySetId}:${item.policyVersion}`} value={item.policySetId}>{item.policySetId} v{item.policyVersion} · {item.status}</option>)}
                  </select>
                </FormField>
                {policy && <StatusPanel tone={policyCoversResource(policy, form.resourceSpaceId) ? "success" : "warning"}><LockKeyhole className="mr-2 inline h-4 w-4" />{policy.policySetId} v{policy.policyVersion}：{policyCoversResource(policy, form.resourceSpaceId) ? "已绑定所选 ResourceSpace" : "未绑定所选 ResourceSpace，默认拒绝"}</StatusPanel>}
                <div className="rounded-xl border border-primary/25 bg-primary-container/5 px-4 py-4" data-testid="budget-unknown">
                  <div className="flex items-start gap-3">
                    <CircleAlert className="mt-0.5 h-5 w-5 text-primary" />
                    <div className="flex-1">
                      <div className="text-sm font-semibold text-on-surface">预算：未知</div>
                      <div className="mt-1 text-xs leading-relaxed text-outline">控制面当前没有可验证的额度摘要；本向导不会把未知显示成 0，也不会伪造上限。</div>
                      <label className="mt-3 flex items-start gap-2 text-xs text-on-surface">
                        <input type="checkbox" className="mt-0.5 accent-primary" checked={form.budgetAcknowledged} onChange={(event) => update("budgetAcknowledged", event.target.checked)} disabled={readOnly} />
                        我确认预算未知，不把本次 Mission 视为拥有已批准额度。
                      </label>
                    </div>
                  </div>
                </div>
              </div>
            )}

            {step === 4 && (
              <div className="space-y-5" data-testid="mission-step-preflight">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">能力缺口预检</h2>
                  <p className="mt-1 text-xs text-outline">只证明当前至少存在兼容候选，不提前分配、不启动、不绕过 Policy。</p>
                </div>
                {context ? <PreflightCard preflight={preflight} /> : <StatusPanel tone="warning">Organization 数据尚未加载，无法进行预检。</StatusPanel>}
              </div>
            )}

            {step === 5 && (
              <div className="space-y-5" data-testid="mission-step-confirm">
                <div>
                  <h2 className="text-lg font-bold text-on-surface">确认不可变 PlanVersion</h2>
                  <p className="mt-1 text-xs text-outline">确认只提交 Mission 与固定 Plan，不启动 Run；Run Control 属于后续子工单。</p>
                </div>
                <div className="grid gap-4 md:grid-cols-3">
                  <FormField label="节点 ID" htmlFor="mission-node-id">
                    <input id="mission-node-id" className={inputClass(readOnly)} value={form.nodeId} onChange={(event) => update("nodeId", event.target.value)} disabled={readOnly} />
                  </FormField>
                  <FormField label="节点类型" htmlFor="mission-node-kind">
                    <input id="mission-node-kind" className={inputClass(readOnly)} value={form.nodeKind} onChange={(event) => update("nodeKind", event.target.value)} disabled={readOnly} />
                  </FormField>
                  <div className="md:col-span-1"><FormField label="节点描述" htmlFor="mission-node-description"><input id="mission-node-description" className={inputClass(readOnly)} value={form.nodeDescription} onChange={(event) => update("nodeDescription", event.target.value)} disabled={readOnly} /></FormField></div>
                </div>
                <PlanPreview mission={mission} plans={plans} form={form} confirmed={confirmed} />
                {!confirmed && <StatusPanel tone="warning"><LockKeyhole className="mr-2 inline h-4 w-4" />确认后服务器会冻结 PlanVersion；当前不会创建 Run，也不会调用模型。</StatusPanel>}
                {confirmed && mission && plans.length > 0 && (
                  <Link
                    className="console-action inline-flex bg-primary text-on-primary"
                    to={`/runs/new?missionId=${encodeURIComponent(mission.missionId)}&planVersion=${plans[plans.length - 1].planVersion}&organizationId=${encodeURIComponent(mission.organizationId)}`}
                    data-testid="start-run-link"
                  >
                    <Play className="h-3.5 w-3.5" />进入 Run Control 启动
                  </Link>
                )}
              </div>
            )}

            <div className="mt-7 flex flex-wrap items-center justify-between gap-3 border-t border-outline-variant/15 pt-4">
              <button className="console-action" onClick={back} disabled={step === 0 || submitting}><ChevronLeft className="h-3.5 w-3.5" />上一步</button>
              {step < STEPS.length - 1 ? (
                <button className="console-action bg-primary text-on-primary" onClick={next} disabled={submitting || readOnly}><ChevronRight className="h-3.5 w-3.5" />下一步</button>
              ) : (
                <button className="console-action bg-primary text-on-primary" onClick={() => void confirmMission()} disabled={submitting || readOnly} data-testid="confirm-mission">
                  {submitting ? <LoaderCircle className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
                  {submitting ? "提交中…" : confirmed ? "Plan 已确认" : "创建并确认 Plan"}
                </button>
              )}
            </div>
          </section>

          <aside className="space-y-4">
            <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm">
              <div className="mb-3 flex items-center gap-2"><Flag className="h-4 w-4 text-primary" /><h2 className="text-sm font-bold text-on-surface">当前事实</h2></div>
              <dl className="space-y-2 text-xs">
                <div className="flex justify-between gap-3"><dt className="text-outline">Mission</dt><dd className="max-w-[160px] truncate font-mono text-right text-on-surface">{form.missionId || "未填写"}</dd></div>
                <div className="flex justify-between gap-3"><dt className="text-outline">Organization</dt><dd className="max-w-[160px] truncate text-right text-on-surface">{organization?.displayName ?? "未选择"}</dd></div>
                <div className="flex justify-between gap-3"><dt className="text-outline">ResourceSpace</dt><dd className="max-w-[160px] truncate text-right text-on-surface">{selectedResource?.resourceSpaceId ?? "未选择"}</dd></div>
                <div className="flex justify-between gap-3"><dt className="text-outline">Policy</dt><dd className="max-w-[160px] truncate text-right text-on-surface">{policy ? `${policy.policySetId} v${policy.policyVersion}` : "未选择"}</dd></div>
                <div className="flex justify-between gap-3"><dt className="text-outline">状态</dt><dd className="text-right text-on-surface">{mission?.status ?? "草稿"}</dd></div>
              </dl>
            </section>
            <section className="rounded-xl border border-outline-variant/20 bg-surface-container-low p-4">
              <div className="flex items-start gap-3"><Sparkles className="mt-0.5 h-4 w-4 text-primary" /><p className="text-xs leading-relaxed text-outline">A 只建立 Mission 与不可变 PlanVersion。确认后请进入 Run Control；本向导不自动执行任何节点。</p></div>
            </section>
            {plans.length > 0 && <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm"><h2 className="mb-2 text-sm font-bold text-on-surface">已有 PlanVersion</h2><div className="space-y-1 text-xs text-outline">{plans.map((item) => <div key={item.planVersion} className="flex justify-between gap-3"><span className="font-mono">v{item.planVersion}</span><span>{item.source} · {formatDate(item.createdAt)}</span></div>)}</div></section>}
          </aside>
        </div>
      </div>
    </div>
  );
}
