import { useCallback, useEffect, useMemo, useState, type FormEvent } from "react";
import { AlertCircle, Building2, CheckCircle2, Link2, Loader2, Plus, RefreshCw, ShieldAlert, Users } from "lucide-react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { ApiError } from "@/lib/api";
import {
  assignmentCompatibility,
  createAssignment,
  createOrganization,
  createProfile,
  createRole,
  explainControlPlaneError,
  explainGovernance,
  listOrganizations,
  loadOrganizationWorkspace,
  type ControlPlaneAgentProfile,
  type ControlPlaneAssignment,
  type ControlPlaneExecutor,
  type ControlPlaneOrganization,
  type CreateAssignmentInput,
  type CreateOrganizationInput,
  type CreateProfileInput,
  type CreateRoleInput,
  type OrganizationWorkspaceData,
} from "@/lib/controlCenter";
import { cn } from "@/lib/utils";

const INPUT_CLASS = "field w-full";
const LABEL_CLASS = "mb-1 block text-[10px] font-semibold uppercase tracking-wider text-outline";

const EMPTY_ORGANIZATION_FORM: CreateOrganizationInput = { organizationId: "", displayName: "" };
const EMPTY_ROLE_FORM: CreateRoleInput = {
  organizationId: "",
  roleId: "",
  name: "",
  description: "",
  capabilityId: "",
  capabilitySchemaVersion: "1.0",
  capabilityOperations: "",
  minimumGovernance: "MANAGED",
};
const EMPTY_PROFILE_FORM: CreateProfileInput = { organizationId: "", agentProfileId: "", roleId: "", displayName: "" };
const EMPTY_ASSIGNMENT_FORM: CreateAssignmentInput = { organizationId: "", assignmentId: "", agentProfileId: "", executorId: "", priority: 0 };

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
      <input className={INPUT_CLASS} name={name} type={type} value={value} onChange={(event) => onChange(event.target.value)} placeholder={placeholder} required={required} />
    </label>
  );
}

function PageState({ state, message }: { readonly state: "loading" | "empty" | "error" | "forbidden"; readonly message?: string }) {
  if (state === "loading") return <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-10 text-center text-xs text-outline" data-state="loading"><Loader2 className="mx-auto mb-2 h-4 w-4 animate-spin" />正在读取 Organization 控制面…</div>;
  if (state === "empty") return <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-10 text-center" data-state="empty"><Building2 className="mx-auto mb-2 h-6 w-6 text-outline" /><div className="text-sm font-semibold text-on-surface">暂无 Organization</div><div className="mt-1 text-xs text-outline">空状态来自后端；创建第一个 Organization 后再配置 Role 和 Profile。</div></div>;
  return <div className="rounded-xl border border-error/25 bg-error-container/10 px-4 py-8 text-center" data-state={state}><AlertCircle className="mx-auto mb-2 h-5 w-5 text-error" /><div className="text-sm font-semibold text-error">{state === "forbidden" ? "无权限查看" : "控制平面不可用"}</div><div className="mt-1 text-xs text-outline">{message ?? "未显示本地或示例数据。"}</div></div>;
}

function organizationStatusClass(status: string): string {
  return status === "ACTIVE" ? "bg-tertiary-container/25 text-tertiary" : "bg-surface-container-high text-outline";
}

function executorStatus(executor: ControlPlaneExecutor | undefined): string {
  return executor?.status ?? "UNKNOWN";
}

function assignmentLabel(priority: number): string {
  return priority === 0 ? "主执行者" : `备用 #${priority}`;
}

function impactForAssignment(assignment: ControlPlaneAssignment, profiles: readonly ControlPlaneAgentProfile[], executors: readonly ControlPlaneExecutor[]) {
  const executor = executors.find((item) => item.executorId === assignment.executorId);
  const profile = profiles.find((item) => item.agentProfileId === assignment.agentProfileId);
  return { executor, profile };
}

function OrganizationCard({ organization, selected }: { readonly organization: ControlPlaneOrganization; readonly selected: boolean }) {
  return (
    <Link to={`/organizations/${encodeURIComponent(organization.organizationId)}`} className={cn("block rounded-xl border p-4 transition-colors", selected ? "border-primary/40 bg-primary-container/10" : "border-outline-variant/15 bg-surface-container-lowest hover:border-primary/30")} data-testid={`organization-${organization.organizationId}`}>
      <div className="flex items-start gap-3">
        <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-surface-container-high"><Building2 className="h-4 w-4 text-primary" /></div>
        <div className="min-w-0 flex-1"><div className="truncate text-sm font-semibold text-on-surface">{organization.displayName}</div><div className="mt-1 font-mono text-[10px] text-outline">{organization.organizationId}</div></div>
        <span className={cn("rounded-full px-2 py-1 text-[10px] font-semibold", organizationStatusClass(organization.status))}>{organization.status}</span>
      </div>
    </Link>
  );
}

export default function OrganizationWorkspace() {
  const { organizationId } = useParams<{ organizationId?: string }>();
  const navigate = useNavigate();
  const [organizations, setOrganizations] = useState<readonly ControlPlaneOrganization[]>([]);
  const [workspace, setWorkspace] = useState<OrganizationWorkspaceData | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [organizationForm, setOrganizationForm] = useState<CreateOrganizationInput>(EMPTY_ORGANIZATION_FORM);
  const [roleForm, setRoleForm] = useState<CreateRoleInput>(EMPTY_ROLE_FORM);
  const [profileForm, setProfileForm] = useState<CreateProfileInput>(EMPTY_PROFILE_FORM);
  const [assignmentForm, setAssignmentForm] = useState<CreateAssignmentInput>(EMPTY_ASSIGNMENT_FORM);
  const [activeForm, setActiveForm] = useState<"organization" | "role" | "profile" | "assignment" | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const listed = await listOrganizations();
      setOrganizations(listed);
      if (organizationId) {
        const detail = await loadOrganizationWorkspace(organizationId);
        setWorkspace(detail);
        if (detail.organization) {
          setRoleForm((current) => ({ ...current, organizationId }));
          setProfileForm((current) => ({ ...current, organizationId }));
          setAssignmentForm((current) => ({ ...current, organizationId }));
        }
      } else {
        setWorkspace(null);
      }
    } catch (loadFailure) {
      setWorkspace(null);
      setError(loadFailure);
    } finally {
      setLoading(false);
    }
  }, [organizationId]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const selectedOrganization = workspace?.organization ?? organizations.find((item) => item.organizationId === organizationId) ?? null;
  const executorById = useMemo(() => new Map((workspace?.executors ?? []).map((executor) => [executor.executorId, executor])), [workspace?.executors]);
  const profileById = useMemo(() => new Map((workspace?.profiles ?? []).map((profile) => [profile.agentProfileId, profile])), [workspace?.profiles]);
  const selectedProfile = profileById.get(assignmentForm.agentProfileId);
  const selectedExecutor = executorById.get(assignmentForm.executorId);
  const compatibility = assignmentCompatibility(selectedProfile, workspace?.roles ?? [], selectedExecutor);
  const impactedAssignments = (workspace?.assignments ?? []).filter((assignment) => {
    const { executor } = impactForAssignment(assignment, workspace?.profiles ?? [], workspace?.executors ?? []);
    return executor && executor.status !== "AVAILABLE";
  });

  const clearFeedback = () => {
    setNotice(null);
    setActionError(null);
  };

  const submitCommand = async (action: () => Promise<unknown>, success: string, after?: () => void) => {
    setSubmitting(true);
    clearFeedback();
    try {
      await action();
      setNotice(success);
      after?.();
      await refresh();
    } catch (commandFailure) {
      setActionError(explainControlPlaneError(commandFailure));
    } finally {
      setSubmitting(false);
    }
  };

  const submitOrganization = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    await submitCommand(async () => {
      const created = await createOrganization(organizationForm);
      setOrganizationForm(EMPTY_ORGANIZATION_FORM);
      navigate(`/organizations/${encodeURIComponent(created.organizationId)}`);
    }, "Organization 已创建。", () => setActiveForm(null));
  };

  const submitRole = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    await submitCommand(async () => {
      await createRole(roleForm);
      setRoleForm((current) => ({ ...EMPTY_ROLE_FORM, organizationId: current.organizationId }));
    }, "Role 已创建。", () => setActiveForm(null));
  };

  const submitProfile = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    await submitCommand(async () => {
      await createProfile(profileForm);
      setProfileForm((current) => ({ ...EMPTY_PROFILE_FORM, organizationId: current.organizationId }));
    }, "AgentProfile 已创建。", () => setActiveForm(null));
  };

  const submitAssignment = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    await submitCommand(async () => {
      await createAssignment(assignmentForm);
      setAssignmentForm((current) => ({ ...EMPTY_ASSIGNMENT_FORM, organizationId: current.organizationId }));
    }, "Executor Assignment 已创建。", () => setActiveForm(null));
  };

  const updateOrganization = (key: keyof CreateOrganizationInput, value: string) => setOrganizationForm((current) => ({ ...current, [key]: value }));
  const updateRole = (key: keyof CreateRoleInput, value: string) => setRoleForm((current) => ({ ...current, [key]: value }));
  const updateProfile = (key: keyof CreateProfileInput, value: string) => setProfileForm((current) => ({ ...current, [key]: value }));
  const updateAssignment = (key: keyof CreateAssignmentInput, value: string | number) => setAssignmentForm((current) => ({ ...current, [key]: value }));

  const emptyOrgs = !loading && !error && organizations.length === 0;
  const unknownOrg = Boolean(organizationId && !loading && !error && !selectedOrganization);
  const offlineMessage = error instanceof ApiError && error.isAuthFailure
    ? "会话失效，请重新建立本地会话；未显示示例组织。"
    : explainControlPlaneError(error);

  return (
    <div className="custom-scrollbar h-full overflow-y-auto bg-surface px-4 py-5 sm:px-6 lg:px-8" data-testid="organization-workspace">
      <div className="mx-auto max-w-7xl">
        <header className="mb-5 flex flex-wrap items-start gap-4">
          <div className="min-w-0 flex-1">
            <div className="mb-1 text-[10px] font-bold uppercase tracking-[0.22em] text-primary">Control Center / Organization</div>
            <h1 className="font-headline text-2xl font-bold tracking-tight text-on-surface">Organization</h1>
            <p className="mt-1 max-w-2xl text-xs leading-relaxed text-outline">组织、Role、AgentProfile 与 ExecutorAssignment 是服务器事实；本页不复制到 Zustand。</p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <a className="console-action" href="/">Control Tower</a>
            <Link className="console-action" to="/agent-network">Agent Network</Link>
            <a className="console-action" href="/tools?surface=capabilities">Legacy Chat / Tools</a>
            <button className="console-action" onClick={() => void refresh()} disabled={loading} aria-label="刷新 Organization">
              <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />刷新
            </button>
          </div>
        </header>

        <div className="mb-5 flex flex-wrap items-center gap-2 rounded-xl border border-primary/20 bg-primary-container/10 px-4 py-3 text-xs text-on-surface-variant">
          <Link2 className="h-4 w-4 flex-shrink-0 text-primary" />
          <span>可深链：</span>
          <span className="font-mono text-primary">/organizations/{organizationId ?? ":organizationId"}</span>
          <span className="text-outline">刷新页面会重新从控制面恢复组织关系。</span>
        </div>

        {notice && <div className="mb-4 flex items-start gap-2 rounded-xl border border-tertiary/25 bg-tertiary-container/10 px-4 py-3 text-xs text-on-surface-variant" role="status"><CheckCircle2 className="mt-0.5 h-4 w-4 flex-shrink-0 text-tertiary" /><span>{notice}</span></div>}
        {actionError && <div className="mb-4 flex items-start gap-2 rounded-xl border border-error/25 bg-error-container/10 px-4 py-3 text-xs text-error" role="alert"><AlertCircle className="mt-0.5 h-4 w-4 flex-shrink-0" /><span>{actionError}</span></div>}

        <div className="grid gap-4 lg:grid-cols-[20rem_minmax(0,1fr)]">
          <aside className="space-y-3">
            <div className="flex items-center gap-2"><Building2 className="h-4 w-4 text-primary" /><h2 className="font-headline text-sm font-bold text-on-surface">Organizations</h2><span className="pill bg-surface-container-high text-outline">{organizations.length}</span><button className="console-action ml-auto" onClick={() => setActiveForm(activeForm === "organization" ? null : "organization")}><Plus className="h-3.5 w-3.5" />新建</button></div>
            {loading && <PageState state="loading" />}
            {!loading && error && <PageState state={error instanceof ApiError && error.isAuthFailure ? "forbidden" : "error"} message={offlineMessage} />}
            {emptyOrgs && <PageState state="empty" />}
            {!loading && !error && organizations.length > 0 && <div className="space-y-2">{organizations.map((organization) => <OrganizationCard key={organization.organizationId} organization={organization} selected={organization.organizationId === organizationId} />)}</div>}
            {activeForm === "organization" && <form className="rounded-xl border border-primary/20 bg-surface-container-lowest p-3" onSubmit={(event) => void submitOrganization(event)}><div className="mb-3 text-xs font-semibold text-on-surface">创建 Organization</div><div className="space-y-3"><Field label="Organization ID" name="organizationId" value={organizationForm.organizationId} onChange={(value) => updateOrganization("organizationId", value)} placeholder="org-local" /><Field label="Display name" name="displayName" value={organizationForm.displayName} onChange={(value) => updateOrganization("displayName", value)} placeholder="Local Alpha" /></div><div className="mt-3 flex justify-end"><button className="btn-primary-ink inline-flex items-center gap-2 rounded-lg px-3 py-2 text-xs font-semibold text-on-primary" disabled={submitting}>{submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}创建</button></div></form>}
          </aside>

          <main className="min-w-0">
            {!organizationId && <div className="rounded-xl border border-outline-variant/20 bg-surface-container-low px-4 py-10 text-center"><Users className="mx-auto mb-2 h-6 w-6 text-outline" /><div className="text-sm font-semibold text-on-surface">选择一个 Organization</div><div className="mt-1 text-xs text-outline">或从左侧创建组织；后续配置会写入对应服务器实体。</div></div>}
            {unknownOrg && <PageState state="error" message="Organization 不存在或当前会话无权访问；没有生成本地占位实体。" />}
            {organizationId && selectedOrganization && workspace && (
              <div className="space-y-4">
                <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm"><div className="flex flex-wrap items-start gap-3"><div className="min-w-0 flex-1"><div className="flex flex-wrap items-center gap-2"><h2 className="font-headline text-lg font-bold text-on-surface">{selectedOrganization.displayName}</h2><span className={cn("rounded-full px-2 py-1 text-[10px] font-semibold", organizationStatusClass(selectedOrganization.status))}>{selectedOrganization.status}</span></div><div className="mt-1 font-mono text-[10px] text-outline">{selectedOrganization.organizationId} · version {selectedOrganization.version}</div></div><div className="text-xs text-outline">{workspace.executors.length} Executors · {workspace.profiles.length} Profiles · {workspace.assignments.length} Assignments</div></div></section>

                {impactedAssignments.length > 0 && <section className="rounded-xl border border-error/25 bg-error-container/10 p-4" data-testid="assignment-impact-preview"><div className="flex items-start gap-2"><ShieldAlert className="mt-0.5 h-4 w-4 flex-shrink-0 text-error" /><div><h2 className="text-sm font-semibold text-error">禁用影响预览</h2><p className="mt-1 text-xs leading-relaxed text-on-surface-variant">{impactedAssignments.length} 条 Assignment 当前绑定的 Executor 不是 AVAILABLE。新 Run 不会选择这些 Executor；已有 Run 不自动迁移，需人工重新分配。</p><div className="mt-2 space-y-1">{impactedAssignments.map((assignment) => <div key={assignment.assignmentId} className="font-mono text-[10px] text-error">{assignment.assignmentId} → {assignment.executorId}（{executorStatus(executorById.get(assignment.executorId))}）</div>)}</div></div></div></section>}

                <div className="grid gap-4 xl:grid-cols-2">
                  <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm"><div className="mb-3 flex items-center gap-2"><Users className="h-4 w-4 text-primary" /><h2 className="font-headline text-sm font-bold text-on-surface">Roles</h2><span className="pill bg-surface-container-high text-outline">{workspace.roles.length}</span><button className="console-action ml-auto" onClick={() => setActiveForm(activeForm === "role" ? null : "role")}><Plus className="h-3.5 w-3.5" />新建 Role</button></div>{workspace.roles.length === 0 ? <div className="rounded-lg bg-surface-container-low px-3 py-6 text-center text-xs text-outline">暂无 Role</div> : <div className="space-y-2">{workspace.roles.map((role) => <div key={role.roleId} className="rounded-lg border border-outline-variant/15 px-3 py-2"><div className="flex items-center gap-2"><span className="font-mono text-xs font-semibold text-on-surface">{role.roleId}</span><span className="text-xs text-on-surface-variant">{role.name}</span></div><div className="mt-1 text-[10px] text-outline">{role.description}</div><div className="mt-2 flex flex-wrap gap-1">{role.capabilityRequirements.length === 0 ? <span className="text-[10px] text-outline">无 Capability 要求</span> : role.capabilityRequirements.map((item) => <span key={item} className="rounded bg-primary-container/15 px-1.5 py-0.5 font-mono text-[10px] text-primary">{item}</span>)}</div></div>)}</div>}</section>

                  <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm"><div className="mb-3 flex items-center gap-2"><Users className="h-4 w-4 text-primary" /><h2 className="font-headline text-sm font-bold text-on-surface">Agent Profiles</h2><span className="pill bg-surface-container-high text-outline">{workspace.profiles.length}</span><button className="console-action ml-auto" onClick={() => setActiveForm(activeForm === "profile" ? null : "profile")}><Plus className="h-3.5 w-3.5" />新建 Profile</button></div>{workspace.profiles.length === 0 ? <div className="rounded-lg bg-surface-container-low px-3 py-6 text-center text-xs text-outline">暂无 AgentProfile</div> : <div className="space-y-2">{workspace.profiles.map((profile) => <div key={profile.agentProfileId} className="rounded-lg border border-outline-variant/15 px-3 py-2"><div className="flex items-center gap-2"><span className="font-mono text-xs font-semibold text-on-surface">{profile.agentProfileId}</span><span className="text-xs text-on-surface-variant">{profile.displayName}</span><span className={cn("ml-auto rounded-full px-2 py-0.5 text-[10px]", profile.active ? "bg-tertiary-container/20 text-tertiary" : "bg-error-container/20 text-error")}>{profile.active ? "ACTIVE" : "DISABLED"}</span></div><div className="mt-1 text-[10px] text-outline">Role: {profile.roleId}</div></div>)}</div>}</section>
                </div>

                <section className="rounded-xl bg-surface-container-lowest p-4 ambient-shadow-sm"><div className="mb-3 flex items-center gap-2"><ShieldAlert className="h-4 w-4 text-primary" /><h2 className="font-headline text-sm font-bold text-on-surface">Executor Assignments</h2><span className="pill bg-surface-container-high text-outline">{workspace.assignments.length}</span><button className="console-action ml-auto" onClick={() => setActiveForm(activeForm === "assignment" ? null : "assignment")}><Plus className="h-3.5 w-3.5" />配置主 / 备用</button></div>{workspace.assignments.length === 0 ? <div className="rounded-lg bg-surface-container-low px-3 py-6 text-center text-xs text-outline">暂无 Assignment；创建前会重新检查 Capability、版本和 AVAILABLE 状态。</div> : <div className="space-y-2">{workspace.assignments.map((assignment) => { const { executor, profile } = impactForAssignment(assignment, workspace.profiles, workspace.executors); const available = executor?.status === "AVAILABLE"; return <div key={assignment.assignmentId} className="flex flex-wrap items-center gap-3 rounded-lg border border-outline-variant/15 px-3 py-2"><div className="min-w-0 flex-1"><div className="flex flex-wrap items-center gap-2"><span className="font-mono text-xs font-semibold text-on-surface">{assignment.assignmentId}</span><span className="rounded-full bg-primary-container/15 px-2 py-0.5 text-[10px] text-primary">{assignmentLabel(assignment.priority)}</span>{!available && <span className="rounded-full bg-error-container/20 px-2 py-0.5 text-[10px] text-error">不可用于新 Run</span>}</div><div className="mt-1 text-[10px] text-outline">{profile?.displayName ?? assignment.agentProfileId} → <span className="font-mono text-on-surface-variant">{assignment.executorId}</span> · {executorStatus(executor)}</div></div><div className="text-right text-[10px] text-outline">valid from<br /><span className="font-mono">{assignment.validFrom}</span></div></div>; })}</div>}</section>

                {activeForm === "role" && <form className="rounded-xl border border-primary/20 bg-surface-container-lowest p-4" onSubmit={(event) => void submitRole(event)}><h2 className="mb-3 text-sm font-semibold text-on-surface">创建 Role</h2><div className="grid gap-3 sm:grid-cols-2"><Field label="Role ID" name="roleId" value={roleForm.roleId} onChange={(value) => updateRole("roleId", value)} placeholder="role-observer" /><Field label="Name" name="name" value={roleForm.name} onChange={(value) => updateRole("name", value)} placeholder="Observer" /><Field label="Description" name="description" value={roleForm.description} onChange={(value) => updateRole("description", value)} placeholder="只读观察职责" /><Field label="Capability ID（可选）" name="capabilityId" value={roleForm.capabilityId} onChange={(value) => updateRole("capabilityId", value)} placeholder="cap-observe" /><Field label="Capability schema" name="capabilitySchemaVersion" value={roleForm.capabilitySchemaVersion} onChange={(value) => updateRole("capabilitySchemaVersion", value)} /><Field label="Operations（逗号分隔）" name="capabilityOperations" value={roleForm.capabilityOperations} onChange={(value) => updateRole("capabilityOperations", value)} placeholder="observe" /><label className="block"><span className={LABEL_CLASS}>最低治理</span><select className={INPUT_CLASS} value={roleForm.minimumGovernance} onChange={(event) => updateRole("minimumGovernance", event.target.value)}><option>OBSERVED</option><option>MANAGED</option><option>GOVERNED</option></select></label></div><div className="mt-4 flex justify-end gap-2"><button type="button" className="console-action" onClick={() => setActiveForm(null)}>取消</button><button className="btn-primary-ink inline-flex items-center gap-2 rounded-lg px-3 py-2 text-xs font-semibold text-on-primary" disabled={submitting}>{submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}创建 Role</button></div></form>}

                {activeForm === "profile" && <form className="rounded-xl border border-primary/20 bg-surface-container-lowest p-4" onSubmit={(event) => void submitProfile(event)}><h2 className="mb-3 text-sm font-semibold text-on-surface">创建 AgentProfile</h2><div className="grid gap-3 sm:grid-cols-2"><Field label="Profile ID" name="agentProfileId" value={profileForm.agentProfileId} onChange={(value) => updateProfile("agentProfileId", value)} placeholder="profile-local" /><Field label="Display name" name="displayName" value={profileForm.displayName} onChange={(value) => updateProfile("displayName", value)} placeholder="Local Observer" /><label className="block"><span className={LABEL_CLASS}>Role</span><select className={INPUT_CLASS} value={profileForm.roleId} onChange={(event) => updateProfile("roleId", event.target.value)} required><option value="">选择 Role</option>{workspace.roles.map((role) => <option key={role.roleId} value={role.roleId}>{role.name} ({role.roleId})</option>)}</select></label></div><div className="mt-4 flex justify-end gap-2"><button type="button" className="console-action" onClick={() => setActiveForm(null)}>取消</button><button className="btn-primary-ink inline-flex items-center gap-2 rounded-lg px-3 py-2 text-xs font-semibold text-on-primary" disabled={submitting}>{submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}创建 Profile</button></div></form>}

                {activeForm === "assignment" && <form className="rounded-xl border border-primary/20 bg-surface-container-lowest p-4" onSubmit={(event) => void submitAssignment(event)}><h2 className="mb-3 text-sm font-semibold text-on-surface">配置主 / 备用 Executor</h2><div className="grid gap-3 sm:grid-cols-2"><Field label="Assignment ID" name="assignmentId" value={assignmentForm.assignmentId} onChange={(value) => updateAssignment("assignmentId", value)} placeholder="assignment-primary" /><label className="block"><span className={LABEL_CLASS}>AgentProfile</span><select className={INPUT_CLASS} value={assignmentForm.agentProfileId} onChange={(event) => updateAssignment("agentProfileId", event.target.value)} required><option value="">选择 Profile</option>{workspace.profiles.map((profile) => <option key={profile.agentProfileId} value={profile.agentProfileId}>{profile.displayName}</option>)}</select></label><label className="block"><span className={LABEL_CLASS}>Executor</span><select className={INPUT_CLASS} value={assignmentForm.executorId} onChange={(event) => updateAssignment("executorId", event.target.value)} required><option value="">选择 Executor</option>{workspace.executors.map((executor) => <option key={executor.executorId} value={executor.executorId}>{executor.executorId} · {executor.status}</option>)}</select></label><label className="block"><span className={LABEL_CLASS}>优先级（0 = 主）</span><input className={INPUT_CLASS} name="priority" type="number" min="0" value={assignmentForm.priority} onChange={(event) => updateAssignment("priority", Number(event.target.value))} required /></label></div><div className={cn("mt-3 rounded-lg border px-3 py-2 text-xs", compatibility.compatible ? "border-tertiary/25 bg-tertiary-container/10 text-tertiary" : "border-error/25 bg-error-container/10 text-error")} data-testid="assignment-compatibility"><div className="font-semibold">{compatibility.compatible ? "兼容" : "不兼容"}</div><div className="mt-1">{compatibility.reason}</div></div><div className="mt-4 flex justify-end gap-2"><button type="button" className="console-action" onClick={() => setActiveForm(null)}>取消</button><button className="btn-primary-ink inline-flex items-center gap-2 rounded-lg px-3 py-2 text-xs font-semibold text-on-primary" disabled={submitting || !compatibility.compatible}>{submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}创建 Assignment</button></div></form>}

                <div className="rounded-xl border border-outline-variant/15 bg-surface-container-low px-4 py-3 text-xs text-outline"><span className="font-semibold text-on-surface-variant">治理与生命周期：</span> {workspace.executors.map((executor) => `${executor.executorId}: ${explainGovernance(executor.governanceLevel)}`).join(" ") || "尚无 Executor 治理证据。"}</div>
              </div>
            )}
          </main>
        </div>
      </div>
    </div>
  );
}
