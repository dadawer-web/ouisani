import { ApiError, apiClient } from "./api";
import { responseItems } from "./controlTower";

export interface ControlPlaneCapability {
  readonly capabilityId: string;
  readonly name: string;
  readonly schemaVersion: string;
  readonly operations: readonly string[];
  readonly governanceLevel: string;
}

export interface ControlPlaneExecutor {
  readonly executorId: string;
  readonly adapterType: string;
  readonly protocolVersion: string;
  readonly status: string;
  readonly governanceLevel: string;
  readonly capabilities: readonly ControlPlaneCapability[];
  readonly observedAt: string | null;
}

export interface ControlPlaneOrganization {
  readonly organizationId: string;
  readonly displayName: string;
  readonly status: string;
  readonly version: number;
}

export interface ControlPlaneRole {
  readonly roleId: string;
  readonly organizationId: string;
  readonly name: string;
  readonly description: string;
  readonly capabilityRequirements: readonly string[];
  readonly version: number;
}

export interface ControlPlaneAgentProfile {
  readonly agentProfileId: string;
  readonly organizationId: string;
  readonly roleId: string;
  readonly displayName: string;
  readonly active: boolean;
  readonly version: number;
}

export interface ControlPlaneAssignment {
  readonly assignmentId: string;
  readonly organizationId: string;
  readonly agentProfileId: string;
  readonly executorId: string;
  readonly priority: number;
  readonly validFrom: string;
  readonly validUntil: string | null;
  readonly version: number;
}

export interface OrganizationWorkspaceData {
  readonly organization: ControlPlaneOrganization | null;
  readonly roles: readonly ControlPlaneRole[];
  readonly profiles: readonly ControlPlaneAgentProfile[];
  readonly assignments: readonly ControlPlaneAssignment[];
  readonly executors: readonly ControlPlaneExecutor[];
}

export interface RegisterExecutorInput {
  readonly executorId: string;
  readonly adapterType: string;
  readonly protocolVersion: string;
  readonly governanceLevel: string;
  readonly capabilityId: string;
  readonly capabilityName: string;
  readonly capabilitySchemaVersion: string;
  readonly capabilityOperations: string;
  readonly capabilityGovernanceLevel: string;
}

export interface CreateOrganizationInput {
  readonly organizationId: string;
  readonly displayName: string;
}

export interface CreateRoleInput {
  readonly organizationId: string;
  readonly roleId: string;
  readonly name: string;
  readonly description: string;
  readonly capabilityId: string;
  readonly capabilitySchemaVersion: string;
  readonly capabilityOperations: string;
  readonly minimumGovernance: string;
}

export interface CreateProfileInput {
  readonly organizationId: string;
  readonly agentProfileId: string;
  readonly roleId: string;
  readonly displayName: string;
}

export interface CreateAssignmentInput {
  readonly organizationId: string;
  readonly assignmentId: string;
  readonly agentProfileId: string;
  readonly executorId: string;
  readonly priority: number;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object";
}

function stringValue(value: unknown, fallback = "UNKNOWN"): string {
  return typeof value === "string" && value.trim().length > 0 ? value : fallback;
}

function nullableString(value: unknown): string | null {
  return typeof value === "string" && value.trim().length > 0 ? value : null;
}

function numberValue(value: unknown, fallback = 0): number {
  return typeof value === "number" && Number.isFinite(value) ? value : fallback;
}

function booleanValue(value: unknown, fallback = false): boolean {
  return typeof value === "boolean" ? value : fallback;
}

function normalizeCapability(value: Record<string, unknown>): ControlPlaneCapability | null {
  const capabilityId = nullableString(value.capabilityId ?? value.id);
  if (!capabilityId) return null;
  const operations = Array.isArray(value.operations)
    ? value.operations.filter((operation): operation is string => typeof operation === "string")
    : [];
  return {
    capabilityId,
    name: stringValue(value.name, capabilityId),
    schemaVersion: stringValue(value.schemaVersion),
    operations,
    governanceLevel: stringValue(value.governanceLevel ?? value.minimumGovernance),
  };
}

export function normalizeControlPlaneExecutor(value: Record<string, unknown>): ControlPlaneExecutor | null {
  const executorId = nullableString(value.executorId ?? value.id);
  if (!executorId) return null;
  const rawCapabilities = Array.isArray(value.capabilities) ? value.capabilities : [];
  return {
    executorId,
    adapterType: stringValue(value.adapterType),
    protocolVersion: stringValue(value.protocolVersion),
    status: stringValue(value.status).toUpperCase(),
    governanceLevel: stringValue(value.governanceLevel),
    capabilities: rawCapabilities
      .filter(isRecord)
      .map(normalizeCapability)
      .filter((capability): capability is ControlPlaneCapability => capability !== null),
    observedAt: nullableString(value.observedAt),
  };
}

export function normalizeOrganization(value: Record<string, unknown>): ControlPlaneOrganization | null {
  const organizationId = nullableString(value.organizationId ?? value.id);
  if (!organizationId) return null;
  return {
    organizationId,
    displayName: stringValue(value.displayName ?? value.name, organizationId),
    status: stringValue(value.status).toUpperCase(),
    version: numberValue(value.version),
  };
}

export function normalizeRole(value: Record<string, unknown>): ControlPlaneRole | null {
  const roleId = nullableString(value.roleId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  if (!roleId || !organizationId) return null;
  const requirements = Array.isArray(value.capabilityRequirements)
    ? value.capabilityRequirements.filter((item): item is string => typeof item === "string")
    : [];
  return {
    roleId,
    organizationId,
    name: stringValue(value.name, roleId),
    description: stringValue(value.description, "无职责说明"),
    capabilityRequirements: requirements,
    version: numberValue(value.version),
  };
}

export function normalizeProfile(value: Record<string, unknown>): ControlPlaneAgentProfile | null {
  const agentProfileId = nullableString(value.agentProfileId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const roleId = nullableString(value.roleId);
  if (!agentProfileId || !organizationId || !roleId) return null;
  return {
    agentProfileId,
    organizationId,
    roleId,
    displayName: stringValue(value.displayName ?? value.name, agentProfileId),
    active: booleanValue(value.active, true),
    version: numberValue(value.version),
  };
}

export function normalizeAssignment(value: Record<string, unknown>): ControlPlaneAssignment | null {
  const assignmentId = nullableString(value.assignmentId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const agentProfileId = nullableString(value.agentProfileId);
  const executorId = nullableString(value.executorId);
  if (!assignmentId || !organizationId || !agentProfileId || !executorId) return null;
  return {
    assignmentId,
    organizationId,
    agentProfileId,
    executorId,
    priority: numberValue(value.priority),
    validFrom: stringValue(value.validFrom, "未知"),
    validUntil: nullableString(value.validUntil),
    version: numberValue(value.version),
  };
}

function normalizedItems<T>(value: unknown, normalize: (item: Record<string, unknown>) => T | null): readonly T[] {
  return responseItems(value)
    .map(normalize)
    .filter((item): item is T => item !== null);
}

function commandOptions(idempotencyKey: string, organizationId?: string): {
  readonly headers: Record<string, string>;
} {
  return {
    headers: {
      "Idempotency-Key": idempotencyKey,
      ...(organizationId ? { "X-Organization-Id": organizationId } : {}),
    },
  };
}

function newIdempotencyKey(prefix: string): string {
  const random = typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `${prefix}-${random}`;
}

function commandResult<T>(value: unknown, normalize: (item: Record<string, unknown>) => T | null): T {
  if (!isRecord(value)) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "控制面返回格式无效");
  const normalized = normalize(value);
  if (!normalized) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "控制面返回格式无效");
  return normalized;
}

export async function listExecutors(): Promise<readonly ControlPlaneExecutor[]> {
  return normalizedItems(await apiClient.get<unknown>("/api/v1/executors"), normalizeControlPlaneExecutor);
}

export async function listOrganizations(): Promise<readonly ControlPlaneOrganization[]> {
  return normalizedItems(await apiClient.get<unknown>("/api/v1/organizations"), normalizeOrganization);
}

export async function loadOrganizationWorkspace(organizationId: string): Promise<OrganizationWorkspaceData> {
  const [organizations, roles, profiles, assignments, executors] = await Promise.all([
    listOrganizations(),
    apiClient.get<unknown>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/roles`),
    apiClient.get<unknown>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/agent-profiles`),
    apiClient.get<unknown>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/executor-assignments`),
    listExecutors(),
  ]);
  return {
    organization: organizations.find((item) => item.organizationId === organizationId) ?? null,
    roles: normalizedItems(roles, normalizeRole),
    profiles: normalizedItems(profiles, normalizeProfile),
    assignments: normalizedItems(assignments, normalizeAssignment),
    executors,
  };
}

export async function registerExecutor(input: RegisterExecutorInput): Promise<ControlPlaneExecutor> {
  const operations = input.capabilityOperations.split(",").map((item) => item.trim()).filter(Boolean);
  const result = await apiClient.post<unknown>("/api/v1/executors", {
    executorId: input.executorId.trim(),
    adapterType: input.adapterType.trim(),
    protocolVersion: input.protocolVersion.trim(),
    governanceLevel: input.governanceLevel,
    capabilities: [{
      capabilityId: input.capabilityId.trim(),
      name: input.capabilityName.trim(),
      schemaVersion: input.capabilitySchemaVersion.trim(),
      operations,
      minimumGovernance: input.capabilityGovernanceLevel,
    }],
  }, commandOptions(newIdempotencyKey("executor-register")));
  return commandResult(result, normalizeControlPlaneExecutor);
}

export async function setExecutorStatus(
  executorId: string,
  status: "AVAILABLE" | "DISABLED",
): Promise<ControlPlaneExecutor> {
  const result = await apiClient.post<unknown>(
    `/api/v1/executors/${encodeURIComponent(executorId)}/health`,
    { status, observedAt: Date.now(), reasonCode: status === "DISABLED" ? "MANUAL_DISABLED" : "MANUAL_READY" },
    commandOptions(newIdempotencyKey(`executor-${status.toLowerCase()}`)),
  );
  return commandResult(result, normalizeControlPlaneExecutor);
}

export async function createOrganization(input: CreateOrganizationInput): Promise<ControlPlaneOrganization> {
  const result = await apiClient.post<unknown>("/api/v1/organizations", {
    organizationId: input.organizationId.trim(),
    displayName: input.displayName.trim(),
    status: "ACTIVE",
  }, commandOptions(newIdempotencyKey("organization-create")));
  return commandResult(result, normalizeOrganization);
}

export async function createRole(input: CreateRoleInput): Promise<ControlPlaneRole> {
  const capabilityRequirements = input.capabilityId.trim()
    ? [{
      capabilityId: input.capabilityId.trim(),
      schemaVersion: input.capabilitySchemaVersion.trim() || "1.0",
      requiredOperations: input.capabilityOperations.split(",").map((item) => item.trim()).filter(Boolean),
      minimumGovernance: input.minimumGovernance,
    }]
    : [];
  const result = await apiClient.post<unknown>(
    `/api/v1/organizations/${encodeURIComponent(input.organizationId)}/roles`,
    {
      organizationId: input.organizationId,
      roleId: input.roleId.trim(),
      name: input.name.trim(),
      description: input.description.trim(),
      capabilityRequirements,
    },
    commandOptions(newIdempotencyKey("role-create"), input.organizationId),
  );
  return commandResult(result, normalizeRole);
}

export async function createProfile(input: CreateProfileInput): Promise<ControlPlaneAgentProfile> {
  const result = await apiClient.post<unknown>(
    `/api/v1/organizations/${encodeURIComponent(input.organizationId)}/agent-profiles`,
    {
      organizationId: input.organizationId,
      agentProfileId: input.agentProfileId.trim(),
      roleId: input.roleId,
      displayName: input.displayName.trim(),
      memoryScope: "run",
      active: true,
    },
    commandOptions(newIdempotencyKey("profile-create"), input.organizationId),
  );
  return commandResult(result, normalizeProfile);
}

export async function createAssignment(input: CreateAssignmentInput): Promise<ControlPlaneAssignment> {
  const validUntil = new Date(Date.now() + 365 * 24 * 60 * 60 * 1000).toISOString();
  const result = await apiClient.post<unknown>(
    `/api/v1/organizations/${encodeURIComponent(input.organizationId)}/executor-assignments`,
    {
      organizationId: input.organizationId,
      assignmentId: input.assignmentId.trim(),
      agentProfileId: input.agentProfileId,
      executorId: input.executorId,
      priority: input.priority,
      validFrom: new Date().toISOString(),
      validUntil,
    },
    commandOptions(newIdempotencyKey("assignment-create"), input.organizationId),
  );
  return commandResult(result, normalizeAssignment);
}

export function explainGovernance(level: string): string {
  switch (level.toUpperCase()) {
    case "GOVERNED":
      return "动作必须回到 Neuron Gateway，具备策略、审批、摘要和审计证据。";
    case "MANAGED":
      return "接入受到管理，但外部执行叶仍可能存在；不能视为全链路受控。";
    case "OBSERVED":
      return "只证明可观测，不证明动作拦截或审批已生效。";
    case "CONNECTED":
      return "只证明协议连接，不证明治理或事件完整性。";
    case "RECOVERABLE":
      return "已证明可检查点恢复；仍需同时满足其他治理证据。";
    default:
      return "治理证据未定义；默认按未证明处理。";
  }
}

export function explainControlPlaneError(error: unknown): string {
  if (error instanceof ApiError) {
    const mapping: Record<string, string> = {
      CAPABILITY_INCOMPATIBLE: "不兼容：Executor 缺少该 Role 要求的 Capability 或版本。",
      EXECUTOR_NOT_ASSIGNABLE: "当前 Executor 不可分配：只有 AVAILABLE 状态可接收新 Assignment。",
      EXECUTOR_NOT_FOUND: "Executor 不存在或已从控制面移除。",
      AGENT_PROFILE_NOT_FOUND: "AgentProfile 不存在。",
      ROLE_NOT_FOUND: "Role 不存在。",
      IDEMPOTENCY_KEY_CONFLICT: "幂等键已用于另一条命令，未重复执行。",
      CONTINUATION_RUNTIME_NOT_CONFIGURED: "Resume 运行时尚未挂载；旧 Lease/Approval 未被复用。",
      CHECKPOINT_NOT_FOUND: "Checkpoint 不存在或不属于当前 Run。",
      ACTION_IN_DOUBT_MANUAL_CONFIRMATION_REQUIRED: "Action 处于 IN_DOUBT，必须人工确认，不能自动续跑。",
      REPLACEMENT_CONTEXT_INCOMPLETE: "替换缺少 canonical Action/Delegation 事实，未切换 Executor。",
      OLD_EXECUTION_LEASE_NOT_INVALIDATED: "旧 Execution Lease 尚未失效，替换被拒绝。",
      ACTION_ALREADY_COMPLETED: "Action 已完成；替换不会重放该副作用。",
      ACTION_REPLACEMENT_BLOCKED: "Action 正在执行或结果不确定，必须先人工 reconcile。",
      NO_COMPATIBLE_EXECUTOR: "没有满足 Capability、Policy 和健康约束的备用 Executor。",
      SESSION_INVALID: "会话失效，请重新建立本地会话。",
      SESSION_EXPIRED: "会话失效，请重新建立本地会话。",
      REQUEST_TIMEOUT: "请求超时；未确认服务器命令结果。",
    };
    return mapping[error.code] ?? `${error.code}: ${error.message}`;
  }
  if (error instanceof TypeError) return "控制平面离线或网络不可达。";
  return "控制面请求失败；未使用本地示例数据替代。";
}

export function assignmentCompatibility(
  profile: ControlPlaneAgentProfile | undefined,
  roles: readonly ControlPlaneRole[],
  executor: ControlPlaneExecutor | undefined,
): { readonly compatible: boolean; readonly reason: string } {
  if (!profile) return { compatible: false, reason: "先选择 AgentProfile。" };
  if (!executor) return { compatible: false, reason: "先选择 Executor。" };
  if (!profile.active) return { compatible: false, reason: "AgentProfile 已禁用。" };
  if (executor.status !== "AVAILABLE") {
    return { compatible: false, reason: `Executor 当前为 ${executor.status}，只有 AVAILABLE 可接收新 Assignment。` };
  }
  const role = roles.find((item) => item.roleId === profile.roleId);
  if (!role) return { compatible: false, reason: "Profile 绑定的 Role 不存在。" };
  const missing = role.capabilityRequirements.filter((requirement) => {
    const [capabilityId, schemaVersion] = requirement.split("@", 2);
    return !executor.capabilities.some((capability) =>
      capability.capabilityId === capabilityId && capability.schemaVersion === schemaVersion);
  });
  if (missing.length > 0) {
    return { compatible: false, reason: `缺少 Capability：${missing.join(", ")}` };
  }
  return { compatible: true, reason: "Capability、版本和当前健康状态兼容。" };
}
