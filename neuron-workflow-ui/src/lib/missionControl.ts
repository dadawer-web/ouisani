import { ApiError, apiClient } from "@/lib/api";
import {
  assignmentCompatibility,
  listOrganizations,
  loadOrganizationWorkspace,
  type ControlPlaneAssignment,
  type ControlPlaneOrganization,
  type OrganizationWorkspaceData,
} from "@/lib/controlCenter";
import { responseItems } from "@/lib/controlTower";

export interface MissionResourceSpace {
  readonly resourceSpaceId: string;
  readonly organizationId: string;
  readonly connectorType: string;
  readonly accessMode: string;
  readonly retentionPolicy: string;
  readonly version: number;
}

export interface MissionPolicy {
  readonly policySetId: string;
  readonly organizationId: string;
  readonly policyVersion: number;
  readonly resourceSpaceIds: readonly string[];
  readonly status: string;
}

export interface MissionRecord {
  readonly missionId: string;
  readonly organizationId: string;
  readonly resourceSpaceId: string;
  readonly policySetId: string;
  readonly policyVersion: number;
  readonly goal: string;
  readonly status: string;
  readonly version: number;
}

export interface MissionPlan {
  readonly missionId: string;
  readonly planVersion: number;
  readonly source: string;
  readonly nodeIds: readonly string[];
  readonly createdAt: string | null;
}

export interface MissionCatalog {
  readonly organizations: readonly ControlPlaneOrganization[];
}

export interface MissionContext extends OrganizationWorkspaceData {
  readonly resourceSpaces: readonly MissionResourceSpace[];
  readonly policies: readonly MissionPolicy[];
}

export interface CapabilityCandidate {
  readonly agentProfileId: string;
  readonly profileName: string;
  readonly executorId: string;
  readonly adapterType: string;
  readonly governanceLevel: string;
}

export interface CapabilityPreflight {
  readonly status: "READY" | "BLOCKED";
  readonly candidates: readonly CapabilityCandidate[];
  readonly gaps: readonly string[];
}

export interface MissionCommandKeys {
  readonly create: string;
  readonly publish: string;
  readonly confirm: string;
}

export interface CreateMissionInput {
  readonly missionId: string;
  readonly organizationId: string;
  readonly resourceSpaceId: string;
  readonly policySetId: string;
  readonly policyVersion: number;
  readonly goal: string;
  readonly artifactContract: readonly string[];
  readonly acceptanceConditions: readonly string[];
  readonly idempotencyKey: string;
}

export interface PublishPlanInput {
  readonly missionId: string;
  readonly planVersion: number;
  readonly source: "TEMPLATE" | "IMPORTED" | "PLANNER";
  readonly nodes: readonly {
    readonly nodeId: string;
    readonly kind: string;
    readonly description: string;
    readonly dependencies: readonly string[];
  }[];
  readonly idempotencyKey: string;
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

function normalizeResourceSpace(value: Record<string, unknown>): MissionResourceSpace | null {
  const resourceSpaceId = nullableString(value.resourceSpaceId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  if (!resourceSpaceId || !organizationId) return null;
  return {
    resourceSpaceId,
    organizationId,
    connectorType: stringValue(value.connectorType),
    accessMode: stringValue(value.accessMode, "DENY").toUpperCase(),
    retentionPolicy: stringValue(value.retentionPolicy, "未提供"),
    version: numberValue(value.version),
  };
}

function normalizePolicy(value: Record<string, unknown>): MissionPolicy | null {
  const policySetId = nullableString(value.policySetId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  if (!policySetId || !organizationId) return null;
  const resourceSpaceIds = Array.isArray(value.resourceSpaceIds)
    ? value.resourceSpaceIds.filter((item): item is string => typeof item === "string")
    : [];
  return {
    policySetId,
    organizationId,
    policyVersion: numberValue(value.policyVersion, 1),
    resourceSpaceIds,
    status: stringValue(value.status).toUpperCase(),
  };
}

function normalizeMission(value: Record<string, unknown>): MissionRecord | null {
  const missionId = nullableString(value.missionId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const resourceSpaceId = nullableString(value.resourceSpaceId);
  const policySetId = nullableString(value.policySetId);
  if (!missionId || !organizationId || !resourceSpaceId || !policySetId) return null;
  return {
    missionId,
    organizationId,
    resourceSpaceId,
    policySetId,
    policyVersion: numberValue(value.policyVersion, 1),
    goal: stringValue(value.goal, "未提供目标"),
    status: stringValue(value.status).toUpperCase(),
    version: numberValue(value.version),
  };
}

function normalizePlan(value: Record<string, unknown>): MissionPlan | null {
  const missionId = nullableString(value.missionId);
  const planVersion = numberValue(value.planVersion ?? value.version, 0);
  if (!missionId || planVersion < 1) return null;
  const nodeIds = Array.isArray(value.nodeIds)
    ? value.nodeIds.filter((item): item is string => typeof item === "string")
    : [];
  return {
    missionId,
    planVersion,
    source: stringValue(value.source, "TEMPLATE").toUpperCase(),
    nodeIds,
    createdAt: nullableString(value.createdAt),
  };
}

function commandOptions(idempotencyKey: string, organizationId?: string): { headers: Record<string, string> } {
  return {
    headers: {
      "Idempotency-Key": idempotencyKey,
      ...(organizationId ? { "X-Organization-Id": organizationId } : {}),
    },
  };
}

function commandKey(prefix: string, missionId: string): string {
  const random = typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `${prefix}-${missionId}-${random}`;
}

export function createMissionCommandKeys(missionId: string): MissionCommandKeys {
  return {
    create: commandKey("mission-create", missionId),
    publish: commandKey("plan-publish", missionId),
    confirm: commandKey("plan-confirm", missionId),
  };
}

export async function loadMissionCatalog(): Promise<MissionCatalog> {
  return { organizations: await listOrganizations() };
}

export async function loadMissionContext(organizationId: string): Promise<MissionContext> {
  const [workspace, resourcesResponse, policiesResponse] = await Promise.all([
    loadOrganizationWorkspace(organizationId),
    apiClient.get<unknown>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/resource-spaces`),
    apiClient.get<unknown>(`/api/v1/organizations/${encodeURIComponent(organizationId)}/policies`),
  ]);
  return {
    ...workspace,
    resourceSpaces: responseItems(resourcesResponse)
      .map(normalizeResourceSpace)
      .filter((item): item is MissionResourceSpace => item !== null),
    policies: responseItems(policiesResponse)
      .map(normalizePolicy)
      .filter((item): item is MissionPolicy => item !== null),
  };
}

export async function listMissions(organizationId: string): Promise<readonly MissionRecord[]> {
  const response = await apiClient.get<unknown>(
    `/api/v1/organizations/${encodeURIComponent(organizationId)}/missions`,
  );
  return responseItems(response)
    .map(normalizeMission)
    .filter((item): item is MissionRecord => item !== null);
}

export async function loadMissionById(missionId: string): Promise<{
  readonly mission: MissionRecord;
  readonly context: MissionContext;
}> {
  const catalog = await loadMissionCatalog();
  for (const organization of catalog.organizations) {
    const missions = await listMissions(organization.organizationId);
    const mission = missions.find((item) => item.missionId === missionId);
    if (mission) return { mission, context: await loadMissionContext(mission.organizationId) };
  }
  throw new ApiError(404, "MISSION_NOT_FOUND", "Mission 不存在");
}

export async function listPlans(missionId: string): Promise<readonly MissionPlan[]> {
  const response = await apiClient.get<unknown>(
    `/api/v1/missions/${encodeURIComponent(missionId)}/plans`,
  );
  return responseItems(response)
    .map(normalizePlan)
    .filter((item): item is MissionPlan => item !== null)
    .sort((left, right) => left.planVersion - right.planVersion);
}

export async function createMission(input: CreateMissionInput): Promise<MissionRecord> {
  const result = await apiClient.post<unknown>(
    `/api/v1/organizations/${encodeURIComponent(input.organizationId)}/missions`,
    {
      missionId: input.missionId.trim(),
      organizationId: input.organizationId,
      resourceSpaceId: input.resourceSpaceId,
      policySetId: input.policySetId,
      policyVersion: input.policyVersion,
      goal: input.goal.trim(),
      artifactContract: input.artifactContract,
      acceptanceConditions: input.acceptanceConditions,
    },
    commandOptions(input.idempotencyKey, input.organizationId),
  );
  if (!isRecord(result)) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "控制面返回格式无效");
  const mission = normalizeMission(result);
  if (!mission) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "Mission 返回格式无效");
  return mission;
}

export async function publishPlan(input: PublishPlanInput): Promise<MissionRecord> {
  const result = await apiClient.post<unknown>(
    `/api/v1/missions/${encodeURIComponent(input.missionId)}/plans`,
    {
      action: "PUBLISH",
      planVersion: input.planVersion,
      source: input.source,
      nodes: input.nodes,
    },
    commandOptions(input.idempotencyKey),
  );
  if (!isRecord(result)) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "控制面返回格式无效");
  const mission = normalizeMission(result);
  if (!mission) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "Plan 返回格式无效");
  return mission;
}

export async function confirmPlan(
  missionId: string,
  planVersion: number,
  idempotencyKey: string,
): Promise<MissionRecord> {
  const result = await apiClient.post<unknown>(
    `/api/v1/missions/${encodeURIComponent(missionId)}/plans`,
    { action: "CONFIRM", planVersion },
    commandOptions(idempotencyKey),
  );
  if (!isRecord(result)) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "控制面返回格式无效");
  const mission = normalizeMission(result);
  if (!mission) throw new ApiError(502, "INVALID_CONTROL_PLANE_DATA", "确认 Plan 返回格式无效");
  return mission;
}

function assignmentActive(assignment: ControlPlaneAssignment, now: number): boolean {
  const from = Date.parse(assignment.validFrom);
  const until = assignment.validUntil === null ? Number.POSITIVE_INFINITY : Date.parse(assignment.validUntil);
  return (!Number.isFinite(from) || from <= now) && (!Number.isFinite(until) || now < until);
}

export function capabilityPreflight(context: MissionContext, now = Date.now()): CapabilityPreflight {
  const candidates: CapabilityCandidate[] = [];
  const gaps: string[] = [];
  for (const profile of context.profiles) {
    if (!profile.active) {
      gaps.push(`${profile.displayName}：AgentProfile 已禁用`);
      continue;
    }
    const profileAssignments = context.assignments.filter((item) => item.agentProfileId === profile.agentProfileId);
    if (profileAssignments.length === 0) {
      gaps.push(`${profile.displayName}：没有 ExecutorAssignment`);
      continue;
    }
    for (const assignment of profileAssignments) {
      const executor = context.executors.find((item) => item.executorId === assignment.executorId);
      const compatibility = assignmentCompatibility(profile, context.roles, executor);
      if (!assignmentActive(assignment, now)) {
        gaps.push(`${profile.displayName} → ${assignment.executorId}：Assignment 已过期或尚未生效`);
      } else if (!compatibility.compatible) {
        gaps.push(`${profile.displayName} → ${assignment.executorId}：${compatibility.reason}`);
      } else if (executor) {
        candidates.push({
          agentProfileId: profile.agentProfileId,
          profileName: profile.displayName,
          executorId: executor.executorId,
          adapterType: executor.adapterType,
          governanceLevel: executor.governanceLevel,
        });
      }
    }
  }
  return {
    status: candidates.length > 0 ? "READY" : "BLOCKED",
    candidates: candidates.sort((left, right) => left.executorId.localeCompare(right.executorId)),
    gaps: [...new Set(gaps)],
  };
}

export function selectedPolicy(
  context: MissionContext | null,
  policySetId: string,
): MissionPolicy | undefined {
  return context?.policies.find((policy) => policy.policySetId === policySetId);
}

export function policyCoversResource(policy: MissionPolicy | undefined, resourceSpaceId: string): boolean {
  return Boolean(policy && policy.status === "ACTIVE" && policy.resourceSpaceIds.includes(resourceSpaceId));
}
