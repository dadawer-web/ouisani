import { ApiError, apiClient } from "@/lib/api";
import { responseItems } from "@/lib/controlTower";
import type { EventEnvelope } from "@/lib/realtime";

export type RunControlAction = "PAUSE" | "CANCEL";

export interface ResumeCheckpoint {
  readonly checkpointId: string;
  readonly nodeId: string;
  readonly replayability: string;
  readonly actionId: string | null;
  readonly actionDigest: string | null;
  readonly summary: string;
  readonly createdAt: string | null;
  readonly checksumVerified: boolean;
  readonly schemaSupported: boolean;
  readonly status: string;
}

export interface ResumeAction {
  readonly actionId: string;
  readonly disposition: string;
  readonly oldActionDigest: string;
  readonly resultRef: string | null;
  readonly oldPolicyDecisionId: string | null;
  readonly oldApprovalId: string | null;
}

export interface ResumeRunResult {
  readonly outcome: string;
  readonly reasonCode: string;
  readonly operationId: string | null;
  readonly actions: readonly ResumeAction[];
  readonly newAgentInstanceId: string | null;
  readonly newExecutionLeaseId: string | null;
}

export type ReplacementEligibility = "NOT_STARTED" | "SAFE_TO_RETRY" | "RECONCILED_SAFE_TO_RETRY";

export interface ReplaceExecutorInput {
  readonly preferredExecutorId?: string;
  readonly eligibility: ReplacementEligibility;
  readonly safeRetryEvidenceId?: string;
  readonly actionId?: string;
  readonly checkpointId?: string;
  readonly reason?: string;
}

export interface ReplaceExecutorResult {
  readonly outcome: string;
  readonly reasonCode: string;
  readonly message: string;
  readonly replacementId: string;
  readonly oldAgentInstanceId: string | null;
  readonly oldExecutorId: string | null;
  readonly newAgentInstanceId: string | null;
  readonly newExecutorId: string | null;
  readonly newExecutionLeaseId: string | null;
  readonly newDelegationId: string | null;
  readonly evidenceId: string | null;
}

export interface RunNode {
  readonly nodeId: string;
  readonly status: string;
  readonly agentProfileId: string | null;
  readonly executorId: string | null;
  readonly agentInstanceId: string | null;
  readonly assignmentLeaseId: string | null;
  readonly policyLeaseId: string | null;
  readonly leaseExpiresAt: string | null;
  readonly actionDigest: string | null;
  readonly risk: string;
}

export interface RunDetail {
  readonly runId: string;
  readonly organizationId: string;
  readonly missionId: string;
  readonly planVersion: number;
  readonly status: string;
  readonly submittedAt: string | null;
  readonly updatedAt: string | null;
  readonly resourceSpaceId: string | null;
  readonly policySetId: string | null;
  readonly policyVersion: number | null;
  readonly budgetStatus: string;
  readonly currentActionDigest: string | null;
  readonly timelineCursor: string | null;
  readonly nodes: readonly RunNode[];
  readonly artifactRefs: readonly string[];
  readonly reasonCode: string | null;
}

export interface RunEvent extends EventEnvelope {
  readonly runId: string | null;
}

export interface RunPage<T> {
  readonly items: readonly T[];
  readonly nextCursor: string | null;
  readonly hasMore: boolean;
}

export interface StartRunInput {
  readonly missionId: string;
  readonly planVersion: number;
  readonly idempotencyKey: string;
  readonly organizationId?: string;
}

export interface DelegationRecord {
  readonly delegationId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly parentDelegationId: string | null;
  readonly delegatorAgentInstanceId: string;
  readonly delegateeAgentInstanceId: string;
  readonly capabilities: readonly string[];
  readonly resourceSpaceId: string;
  readonly resourceGrants: readonly string[];
  readonly maxActions: number;
  readonly usedActions: number;
  readonly issuedAt: string | null;
  readonly expiresAt: string | null;
  readonly status: string;
}

export interface CreateRootDelegationInput {
  readonly runId: string;
  readonly organizationId: string;
  readonly delegationId: string;
  readonly delegatorAgentInstanceId: string;
  readonly delegateeAgentInstanceId: string;
  readonly resourceSpaceId: string;
  readonly capabilities: readonly string[];
  readonly resourceGrants: readonly string[];
  readonly maxActions: number;
  readonly ttlSeconds: number;
  readonly reason?: string;
}

export interface ExecuteNodeInput {
  readonly runId: string;
  readonly organizationId: string;
  readonly nodeId: string;
  readonly agentInstanceId: string;
  readonly delegationId: string;
  readonly inputs: Readonly<Record<string, string>>;
  readonly permissions: readonly string[];
  readonly maxDurationSeconds?: number;
  readonly maxActions?: number;
  readonly maxOutputBytes?: number;
  readonly approvalTtlSeconds?: number;
}

export interface NodeExecutionResult {
  readonly status: string;
  readonly code: string;
  readonly message: string;
  readonly decisionId: string | null;
  readonly adapterStatus: string | null;
  readonly summary: string;
  readonly artifactIds: readonly string[];
  readonly idempotent: boolean;
  readonly resultId: string | null;
}

export interface ControlRunResult {
  readonly outcome: string;
  readonly reasonCode: string;
  readonly message: string;
  readonly run: RunDetail;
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

function dateValue(value: unknown): string | null {
  if (typeof value === "string" && value.trim().length > 0) return value;
  if (typeof value === "number" && Number.isFinite(value)) return new Date(value).toISOString();
  return null;
}

function headers(idempotencyKey?: string, organizationId?: string): Record<string, string> {
  return {
    ...(idempotencyKey ? { "Idempotency-Key": idempotencyKey } : {}),
    ...(organizationId ? { "X-Organization-Id": organizationId } : {}),
  };
}

function normalizeNode(value: unknown): RunNode | null {
  if (!isRecord(value)) return null;
  const nodeId = nullableString(value.nodeId);
  if (!nodeId) return null;
  return {
    nodeId,
    status: stringValue(value.status).toUpperCase(),
    agentProfileId: nullableString(value.agentProfileId),
    executorId: nullableString(value.executorId),
    agentInstanceId: nullableString(value.agentInstanceId),
    assignmentLeaseId: nullableString(value.assignmentLeaseId),
    policyLeaseId: nullableString(value.policyLeaseId),
    leaseExpiresAt: dateValue(value.leaseExpiresAt),
    actionDigest: nullableString(value.actionDigest),
    risk: stringValue(value.risk),
  };
}

export function normalizeRunDetail(value: unknown): RunDetail | null {
  if (!isRecord(value)) return null;
  const runId = nullableString(value.runId);
  const organizationId = nullableString(value.organizationId);
  const missionId = nullableString(value.missionId);
  if (!runId || !organizationId || !missionId) return null;
  const rawNodes = Array.isArray(value.nodes) ? value.nodes : [];
  return {
    runId,
    organizationId,
    missionId,
    planVersion: numberValue(value.planVersion, 0),
    status: stringValue(value.status).toUpperCase(),
    submittedAt: dateValue(value.submittedAt),
    updatedAt: dateValue(value.updatedAt),
    resourceSpaceId: nullableString(value.resourceSpaceId),
    policySetId: nullableString(value.policySetId),
    policyVersion: typeof value.policyVersion === "number" ? value.policyVersion : null,
    budgetStatus: stringValue(value.budgetStatus),
    currentActionDigest: nullableString(value.currentActionDigest),
    timelineCursor: nullableString(value.timelineCursor),
    nodes: rawNodes.map(normalizeNode).filter((item): item is RunNode => item !== null),
    artifactRefs: Array.isArray(value.artifactRefs)
      ? value.artifactRefs.filter((item): item is string => typeof item === "string")
      : [],
    reasonCode: nullableString(value.reasonCode),
  };
}

export function normalizeRunEvent(value: unknown): RunEvent | null {
  if (!isRecord(value)) return null;
  const eventId = nullableString(value.eventId);
  const type = nullableString(value.type);
  if (!eventId || !type) return null;
  const rawTimestamp = value.timestamp;
  const timestamp = typeof rawTimestamp === "number"
    ? rawTimestamp
    : typeof rawTimestamp === "string" ? Date.parse(rawTimestamp) : NaN;
  return {
    schemaVersion: numberValue(value.schemaVersion, 1),
    eventId,
    type,
    sequence: numberValue(value.sequence, 0),
    timestamp: Number.isFinite(timestamp) ? timestamp : Date.now(),
    traceId: nullableString(value.traceId),
    payload: value.payload ?? {},
    cursor: nullableString(value.cursor) ?? undefined,
    organizationId: nullableString(value.organizationId),
    executorId: nullableString(value.executorId),
    agentProfileId: nullableString(value.agentProfileId),
    agentInstanceId: nullableString(value.agentInstanceId),
    resourceSpaceId: nullableString(value.resourceSpaceId),
    missionId: nullableString(value.missionId),
    runId: nullableString(value.runId),
  };
}

function parsePage<T>(value: unknown, normalize: (item: Record<string, unknown>) => T | null): RunPage<T> {
  const items = responseItems(value).map(normalize).filter((item): item is T => item !== null);
  const record = isRecord(value) ? value : {};
  return {
    items,
    nextCursor: nullableString(record.nextCursor),
    hasMore: record.hasMore === true,
  };
}

export async function loadRun(runId: string): Promise<RunDetail> {
  const value = normalizeRunDetail(await apiClient.get<unknown>(`/api/v1/runs/${encodeURIComponent(runId)}`));
  if (!value) throw new ApiError(502, "INVALID_RUN_RESPONSE", "控制面返回的 Run 数据无效");
  return value;
}

export async function loadRunControlState(runId: string): Promise<RunDetail> {
  const value = normalizeRunDetail(await apiClient.get<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/control-state`,
  ));
  if (!value) throw new ApiError(502, "INVALID_RUN_CONTROL_RESPONSE", "控制面返回的 Run 状态无效");
  return value;
}

export async function listRuns(organizationId?: string): Promise<RunPage<RunDetail>> {
  const path = organizationId
    ? `/api/v1/runs?organizationId=${encodeURIComponent(organizationId)}`
    : "/api/v1/runs";
  return parsePage(await apiClient.get<unknown>(path), normalizeRunDetail);
}

export async function listRunEvents(runId: string, cursor?: string): Promise<RunPage<RunEvent>> {
  const query = cursor ? `?cursor=${encodeURIComponent(cursor)}` : "";
  return parsePage(await apiClient.get<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/events${query}`,
  ), normalizeRunEvent);
}

export async function listResumeCheckpoints(runId: string): Promise<readonly ResumeCheckpoint[]> {
  const response = await apiClient.get<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/checkpoints`,
  );
  return responseItems(response).flatMap((value) => {
    if (!isRecord(value)) return [];
    const checkpointId = nullableString(value.checkpointId);
    const nodeId = nullableString(value.nodeId);
    if (!checkpointId || !nodeId) return [];
    return [{
      checkpointId,
      nodeId,
      replayability: stringValue(value.replayability),
      actionId: nullableString(value.actionId),
      actionDigest: nullableString(value.actionDigest),
      summary: stringValue(value.summary, ""),
      createdAt: dateValue(value.createdAt),
      checksumVerified: value.checksumVerified === true,
      schemaSupported: value.schemaSupported === true,
      status: "REUSABLE",
    }];
  });
}

export async function resumeRun(
  runId: string,
  organizationId: string,
  checkpointId: string,
  idempotencyKey: string,
): Promise<ResumeRunResult> {
  const response = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/resume`,
    { checkpointId },
    { headers: headers(idempotencyKey, organizationId) },
  );
  if (!isRecord(response)) throw new ApiError(502, "INVALID_RESUME_RESPONSE", "Resume 响应无效");
  const rawActions = Array.isArray(response.actions) ? response.actions : [];
  return {
    outcome: stringValue(response.outcome),
    reasonCode: stringValue(response.reasonCode),
    operationId: nullableString(response.operationId),
    actions: rawActions.flatMap((value) => {
      if (!isRecord(value)) return [];
      const actionId = nullableString(value.actionId);
      const digest = nullableString(value.oldActionDigest);
      if (!actionId || !digest) return [];
      return [{
        actionId,
        disposition: stringValue(value.disposition),
        oldActionDigest: digest,
        resultRef: nullableString(value.resultRef),
        oldPolicyDecisionId: nullableString(value.oldPolicyDecisionId),
        oldApprovalId: nullableString(value.oldApprovalId),
      }];
    }),
    newAgentInstanceId: nullableString(response.newAgentInstanceId),
    newExecutionLeaseId: nullableString(response.newExecutionLeaseId),
  };
}

export async function replaceExecutor(
  runId: string,
  organizationId: string,
  nodeId: string,
  oldAgentInstanceId: string,
  oldExecutionLeaseId: string,
  input: ReplaceExecutorInput,
  idempotencyKey: string,
): Promise<ReplaceExecutorResult> {
  const response = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/nodes/${encodeURIComponent(nodeId)}/replace-executor`,
    {
      oldAgentInstanceId,
      oldExecutionLeaseId,
      ...input,
    },
    { headers: headers(idempotencyKey, organizationId) },
  );
  if (!isRecord(response)) throw new ApiError(502, "INVALID_REPLACEMENT_RESPONSE", "替换响应无效");
  const replacementId = nullableString(response.replacementId);
  if (!replacementId) throw new ApiError(502, "INVALID_REPLACEMENT_RESPONSE", "替换响应缺少稳定 ID");
  return {
    outcome: stringValue(response.outcome),
    reasonCode: stringValue(response.reasonCode),
    message: stringValue(response.message, "替换命令已处理"),
    replacementId,
    oldAgentInstanceId: nullableString(response.oldAgentInstanceId),
    oldExecutorId: nullableString(response.oldExecutorId),
    newAgentInstanceId: nullableString(response.newAgentInstanceId),
    newExecutorId: nullableString(response.newExecutorId),
    newExecutionLeaseId: nullableString(response.newExecutionLeaseId),
    newDelegationId: nullableString(response.newDelegationId),
    evidenceId: nullableString(response.evidenceId),
  };
}

export async function startRun(input: StartRunInput): Promise<RunDetail> {
  const value = normalizeRunDetail(await apiClient.post<unknown>(
    `/api/v1/missions/${encodeURIComponent(input.missionId)}/runs`,
    { planVersion: input.planVersion },
    { headers: headers(input.idempotencyKey, input.organizationId) },
  ));
  if (!value) throw new ApiError(502, "INVALID_RUN_RESPONSE", "启动响应缺少稳定 Run 事实");
  return value;
}

export async function controlRun(
  runId: string,
  organizationId: string,
  action: RunControlAction,
  reason: string,
  idempotencyKey: string,
): Promise<ControlRunResult> {
  const response = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/control`,
    { action, reason },
    { headers: headers(idempotencyKey, organizationId) },
  );
  if (!isRecord(response)) throw new ApiError(502, "INVALID_RUN_CONTROL_RESPONSE", "控制响应无效");
  const run = normalizeRunDetail(response.run);
  if (!run) throw new ApiError(502, "INVALID_RUN_CONTROL_RESPONSE", "控制响应缺少 Run 事实");
  return {
    outcome: stringValue(response.outcome),
    reasonCode: stringValue(response.reasonCode),
    message: stringValue(response.message, "命令已处理"),
    run,
  };
}

export function mergeRunEvents(
  current: readonly RunEvent[],
  incoming: readonly RunEvent[],
): readonly RunEvent[] {
  const byId = new Map(current.map((event) => [event.eventId, event]));
  incoming.forEach((event) => byId.set(event.eventId, event));
  return [...byId.values()].sort((left, right) =>
    left.sequence - right.sequence || left.timestamp - right.timestamp || left.eventId.localeCompare(right.eventId));
}

export function nextCursor(page: RunPage<RunEvent>, current: string | null = null): string | null {
  return page.nextCursor ?? page.items.at(-1)?.cursor ?? current;
}

export function controlIdempotencyKey(runId: string, action: RunControlAction): string {
  const suffix = typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `run-${action.toLowerCase()}-${runId}-${suffix}`;
}

function normalizeDelegation(value: unknown): DelegationRecord | null {
  if (!isRecord(value)) return null;
  const delegationId = nullableString(value.delegationId);
  const organizationId = nullableString(value.organizationId);
  const runId = nullableString(value.runId);
  const delegator = nullableString(value.delegatorAgentInstanceId);
  const delegatee = nullableString(value.delegateeAgentInstanceId);
  const resourceSpaceId = nullableString(value.resourceSpaceId);
  if (!delegationId || !organizationId || !runId || !delegator || !delegatee || !resourceSpaceId) return null;
  const stringsOf = (candidate: unknown): readonly string[] => Array.isArray(candidate)
    ? candidate.filter((item): item is string => typeof item === "string") : [];
  return {
    delegationId,
    organizationId,
    runId,
    parentDelegationId: nullableString(value.parentDelegationId),
    delegatorAgentInstanceId: delegator,
    delegateeAgentInstanceId: delegatee,
    capabilities: stringsOf(value.capabilities),
    resourceSpaceId,
    resourceGrants: stringsOf(value.resourceGrants),
    maxActions: numberValue(value.maxActions),
    usedActions: numberValue(value.usedActions),
    issuedAt: dateValue(value.issuedAt),
    expiresAt: dateValue(value.expiresAt),
    status: stringValue(value.status).toUpperCase(),
  };
}

function normalizeExecution(value: unknown): NodeExecutionResult | null {
  if (!isRecord(value)) return null;
  const status = nullableString(value.status);
  const code = nullableString(value.code);
  if (!status || !code) return null;
  return {
    status,
    code,
    message: stringValue(value.message, "执行结果未提供消息"),
    decisionId: nullableString(value.decisionId),
    adapterStatus: nullableString(value.adapterStatus),
    summary: stringValue(value.summary, ""),
    artifactIds: Array.isArray(value.artifactIds)
      ? value.artifactIds.filter((item): item is string => typeof item === "string") : [],
    idempotent: value.idempotent === true,
    resultId: nullableString(value.resultId),
  };
}

export async function createRootDelegation(input: CreateRootDelegationInput): Promise<DelegationRecord> {
  const value = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/delegations`,
    {
      delegationId: input.delegationId,
      delegatorAgentInstanceId: input.delegatorAgentInstanceId,
      delegateeAgentInstanceId: input.delegateeAgentInstanceId,
      resourceSpaceId: input.resourceSpaceId,
      capabilities: input.capabilities,
      resourceGrants: input.resourceGrants,
      maxActions: input.maxActions,
      ttlSeconds: input.ttlSeconds,
      ...(input.reason ? { reason: input.reason } : {}),
    },
    { headers: headers(`delegation-${input.delegationId}`, input.organizationId) },
  );
  const result = normalizeDelegation(value);
  if (!result) throw new ApiError(502, "INVALID_DELEGATION_RESPONSE", "Delegation 响应无效");
  return result;
}

export async function executeNode(input: ExecuteNodeInput, idempotencyKey: string): Promise<NodeExecutionResult> {
  const value = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/nodes/${encodeURIComponent(input.nodeId)}/execute`,
    {
      agentInstanceId: input.agentInstanceId,
      delegationId: input.delegationId,
      inputs: input.inputs,
      permissions: input.permissions,
      ...(input.maxDurationSeconds === undefined ? {} : { maxDurationSeconds: input.maxDurationSeconds }),
      ...(input.maxActions === undefined ? {} : { maxActions: input.maxActions }),
      ...(input.maxOutputBytes === undefined ? {} : { maxOutputBytes: input.maxOutputBytes }),
      ...(input.approvalTtlSeconds === undefined ? {} : { approvalTtlSeconds: input.approvalTtlSeconds }),
    },
    { headers: headers(idempotencyKey, input.organizationId) },
  );
  const result = normalizeExecution(value);
  if (!result) throw new ApiError(502, "INVALID_EXECUTION_RESPONSE", "执行响应无效");
  return result;
}

export function resumeIdempotencyKey(runId: string, checkpointId: string): string {
  const suffix = typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `run-resume-${runId}-${checkpointId}-${suffix}`;
}
