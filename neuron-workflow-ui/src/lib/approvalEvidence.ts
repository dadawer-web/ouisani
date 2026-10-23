import { ApiError, apiClient } from "@/lib/api";
import { responseItems } from "@/lib/controlTower";

export type ApprovalDecision = "ALLOW_ONCE" | "DENY";

export interface ApprovalExecutionResult {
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

export interface ApprovalRecord {
  readonly decisionId: string;
  readonly approvalId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly agentInstanceId: string;
  readonly actionId: string;
  readonly actionDigest: string;
  readonly parameterSummary: string;
  readonly risk: string;
  readonly createdAt: string | null;
  readonly expiresAt: string | null;
  readonly status: string;
  readonly delegationId: string | null;
  readonly policySetId: string | null;
  readonly policyVersion: number | null;
  readonly ruleId: string | null;
  readonly capability: string | null;
  readonly resourceSpaceId: string | null;
  readonly effect: string;
  readonly reason: string | null;
  readonly humanPrincipal: string | null;
  readonly decidedAt: string | null;
  readonly stale: boolean;
  readonly identityChain: string | null;
  readonly resourceTarget: string | null;
  readonly requester: string | null;
  readonly requiredApproverRole: string | null;
  readonly revokedAt: string | null;
  readonly revokedBy: string | null;
  readonly revocationReason: string | null;
  /** Returned only for the command response that attempted continuation. */
  readonly execution: ApprovalExecutionResult | null;
}

export interface ArtifactRecord {
  readonly artifactId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly producerAgentId: string | null;
  readonly producerExecutorId: string | null;
  readonly mediaType: string;
  readonly schemaVersion: string;
  readonly locationRef: string;
  readonly contentDigest: string;
  readonly size: number;
  readonly createdAt: string | null;
  readonly inputRefs: readonly string[];
  readonly status: string;
  readonly verificationCode: string;
}

export interface EvidenceRecord {
  readonly evidenceId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly artifactId: string | null;
  readonly routeDecisionId: string | null;
  readonly delegationId: string | null;
  readonly policyDecisionId: string | null;
  readonly approvalId: string | null;
  readonly actionId: string | null;
  readonly agentMessageId: string | null;
  readonly memoryRefId: string | null;
  readonly kind: string;
  readonly summary: string;
  readonly createdAt: string | null;
  readonly status: string;
  readonly gapCode: string | null;
}

export interface ArtifactLineage {
  readonly organizationId: string;
  readonly rootArtifactId: string;
  readonly references: readonly string[];
  readonly missingReferences: readonly string[];
  readonly status: string;
}

export interface ApprovalPage<T> {
  readonly items: readonly T[];
  readonly nextCursor: string | null;
  readonly hasMore: boolean;
}

export interface ApprovalFilters {
  readonly organizationId?: string;
  readonly runId?: string;
  readonly risk?: string;
  readonly status?: string;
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

function numberValue(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function dateValue(value: unknown): string | null {
  if (typeof value === "string" && value.trim().length > 0) return value;
  if (typeof value === "number" && Number.isFinite(value)) return new Date(value).toISOString();
  return null;
}

function normalizeExecution(value: unknown): ApprovalExecutionResult | null {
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
      ? value.artifactIds.filter((item): item is string => typeof item === "string")
      : [],
    idempotent: value.idempotent === true,
    resultId: nullableString(value.resultId),
  };
}

function commandHeaders(idempotencyKey: string, organizationId: string): { headers: Record<string, string> } {
  return { headers: { "Idempotency-Key": idempotencyKey, "X-Organization-Id": organizationId } };
}

export function normalizeApproval(value: Record<string, unknown>): ApprovalRecord | null {
  const decisionId = nullableString(value.decisionId ?? value.approvalId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const runId = nullableString(value.runId);
  const agentInstanceId = nullableString(value.agentInstanceId);
  if (!decisionId || !organizationId || !runId || !agentInstanceId) return null;
  return {
    decisionId,
    approvalId: nullableString(value.approvalId) ?? decisionId,
    organizationId,
    runId,
    agentInstanceId,
    actionId: stringValue(value.actionId),
    actionDigest: stringValue(value.actionDigest),
    parameterSummary: stringValue(value.parameterSummary, "参数摘要未提供"),
    risk: stringValue(value.risk),
    createdAt: dateValue(value.createdAt),
    expiresAt: dateValue(value.expiresAt),
    status: stringValue(value.status).toUpperCase(),
    delegationId: nullableString(value.delegationId),
    policySetId: nullableString(value.policySetId),
    policyVersion: numberValue(value.policyVersion),
    ruleId: nullableString(value.ruleId),
    capability: nullableString(value.capability),
    resourceSpaceId: nullableString(value.resourceSpaceId),
    effect: stringValue(value.effect, "PENDING").toUpperCase(),
    reason: nullableString(value.reason),
    humanPrincipal: nullableString(value.humanPrincipal),
    decidedAt: dateValue(value.decidedAt),
    stale: value.stale === true,
    identityChain: nullableString(value.identityChain),
    resourceTarget: nullableString(value.resourceTarget),
    requester: nullableString(value.requester),
    requiredApproverRole: nullableString(value.requiredApproverRole),
    revokedAt: dateValue(value.revokedAt),
    revokedBy: nullableString(value.revokedBy),
    revocationReason: nullableString(value.revocationReason),
    execution: normalizeExecution(value.execution),
  };
}

export function normalizeArtifact(value: Record<string, unknown>): ArtifactRecord | null {
  const artifactId = nullableString(value.artifactId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const runId = nullableString(value.runId);
  if (!artifactId || !organizationId || !runId) return null;
  return {
    artifactId,
    organizationId,
    runId,
    producerAgentId: nullableString(value.producerAgentId),
    producerExecutorId: nullableString(value.producerExecutorId),
    mediaType: stringValue(value.mediaType),
    schemaVersion: stringValue(value.schemaVersion),
    locationRef: stringValue(value.locationRef),
    contentDigest: stringValue(value.contentDigest),
    size: numberValue(value.size) ?? 0,
    createdAt: dateValue(value.createdAt),
    inputRefs: Array.isArray(value.inputRefs) ? value.inputRefs.filter((item): item is string => typeof item === "string") : [],
    status: stringValue(value.status ?? value.verificationStatus),
    verificationCode: stringValue(value.verificationCode),
  };
}

export function normalizeEvidence(value: Record<string, unknown>): EvidenceRecord | null {
  const evidenceId = nullableString(value.evidenceId ?? value.id);
  const organizationId = nullableString(value.organizationId);
  const runId = nullableString(value.runId);
  if (!evidenceId || !organizationId || !runId) return null;
  return {
    evidenceId,
    organizationId,
    runId,
    artifactId: nullableString(value.artifactId),
    routeDecisionId: nullableString(value.routeDecisionId),
    delegationId: nullableString(value.delegationId),
    policyDecisionId: nullableString(value.policyDecisionId),
    approvalId: nullableString(value.approvalId),
    actionId: nullableString(value.actionId),
    agentMessageId: nullableString(value.agentMessageId),
    memoryRefId: nullableString(value.memoryRefId),
    kind: stringValue(value.kind),
    summary: stringValue(value.summary, "摘要未提供"),
    createdAt: dateValue(value.createdAt),
    status: stringValue(value.status).toUpperCase(),
    gapCode: nullableString(value.gapCode),
  };
}

export function normalizeLineage(value: unknown): ArtifactLineage | null {
  if (!isRecord(value)) return null;
  const organizationId = nullableString(value.organizationId);
  const rootArtifactId = nullableString(value.rootArtifactId);
  if (!organizationId || !rootArtifactId) return null;
  return {
    organizationId,
    rootArtifactId,
    references: Array.isArray(value.references) ? value.references.filter((item): item is string => typeof item === "string") : [],
    missingReferences: Array.isArray(value.missingReferences) ? value.missingReferences.filter((item): item is string => typeof item === "string") : [],
    status: stringValue(value.status),
  };
}

function page<T>(value: unknown, normalize: (item: Record<string, unknown>) => T | null): ApprovalPage<T> {
  const items = responseItems(value).map(normalize).filter((item): item is T => item !== null);
  const record = isRecord(value) ? value : {};
  return { items, nextCursor: nullableString(record.nextCursor), hasMore: record.hasMore === true };
}

export async function listApprovals(runId?: string, organizationId?: string, filters?: ApprovalFilters): Promise<ApprovalPage<ApprovalRecord>> {
  const basePath = runId ? `/api/v1/runs/${encodeURIComponent(runId)}/approvals` : "/api/v1/approvals";
  const params = new URLSearchParams();
  const entries: ApprovalFilters = { ...filters, ...(runId ? { runId } : {}), ...(organizationId ? { organizationId } : {}) };
  Object.entries(entries).forEach(([key, value]) => {
    if (typeof value === "string" && value.trim()) params.set(key, value.trim());
  });
  const path = params.size > 0 ? `${basePath}?${params.toString()}` : basePath;
  const response = await apiClient.get<unknown>(path, organizationId ? { headers: { "X-Organization-Id": organizationId } } : undefined);
  return page(response, normalizeApproval);
}

export async function decideApproval(input: {
  readonly runId: string;
  readonly organizationId: string;
  readonly decisionId: string;
  readonly agentInstanceId: string;
  readonly actionDigest: string;
  readonly response: ApprovalDecision;
  readonly reason?: string;
  readonly idempotencyKey: string;
}): Promise<ApprovalRecord> {
  const raw = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/approvals`,
    {
      decisionId: input.decisionId,
      agentInstanceId: input.agentInstanceId,
      actionDigest: input.actionDigest,
      response: input.response,
      ...(input.reason ? { reason: input.reason } : {}),
    },
    commandHeaders(input.idempotencyKey, input.organizationId),
  );
  const value = isRecord(raw) ? normalizeApproval(raw) : null;
  if (!value) throw new ApiError(502, "INVALID_APPROVAL_RESPONSE", "审批响应无效");
  return value;
}

export async function revokeApproval(input: {
  readonly runId: string;
  readonly organizationId: string;
  readonly approvalId: string;
  readonly reason?: string;
  readonly idempotencyKey: string;
}): Promise<ApprovalRecord> {
  const raw = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/approvals/${encodeURIComponent(input.approvalId)}/revoke`,
    { approvalId: input.approvalId, ...(input.reason ? { reason: input.reason } : {}) },
    commandHeaders(input.idempotencyKey, input.organizationId),
  );
  const value = isRecord(raw) ? normalizeApproval(raw) : null;
  if (!value) throw new ApiError(502, "INVALID_APPROVAL_RESPONSE", "撤销响应无效");
  return value;
}

export interface ScopedPolicyLeaseRecord {
  readonly leaseId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly resourceSpaceId: string;
  readonly policySetId: string;
  readonly policyVersion: number;
  readonly operations: readonly string[];
  readonly issuedAt: string | null;
  readonly expiresAt: string | null;
  readonly scope: string;
}

export async function createScopedPolicyLease(input: {
  readonly runId: string;
  readonly organizationId: string;
  readonly resourceSpaceId: string;
  readonly policySetId: string;
  readonly policyVersion: number;
  readonly bindingId: string;
  readonly agentProfileId?: string;
  readonly missionId?: string;
  readonly capability: string;
  readonly ttlSeconds: number;
  readonly idempotencyKey: string;
}): Promise<ScopedPolicyLeaseRecord> {
  const raw = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/policy-leases`,
    {
      organizationId: input.organizationId,
      resourceSpaceId: input.resourceSpaceId,
      policySetId: input.policySetId,
      policyVersion: input.policyVersion,
      bindingId: input.bindingId,
      ...(input.agentProfileId ? { agentProfileId: input.agentProfileId } : {}),
      ...(input.missionId ? { missionId: input.missionId } : {}),
      capability: input.capability,
      ttlSeconds: input.ttlSeconds,
    },
    commandHeaders(input.idempotencyKey, input.organizationId),
  );
  if (!isRecord(raw) || !nullableString(raw.leaseId) || !nullableString(raw.organizationId)
    || !nullableString(raw.runId) || !nullableString(raw.resourceSpaceId)
    || !nullableString(raw.policySetId)) {
    throw new ApiError(502, "INVALID_POLICY_LEASE_RESPONSE", "Policy Lease 响应无效");
  }
  return {
    leaseId: raw.leaseId as string,
    organizationId: raw.organizationId as string,
    runId: raw.runId as string,
    resourceSpaceId: raw.resourceSpaceId as string,
    policySetId: raw.policySetId as string,
    policyVersion: numberValue(raw.policyVersion) ?? input.policyVersion,
    operations: Array.isArray(raw.operations) ? raw.operations.filter((item): item is string => typeof item === "string") : [],
    issuedAt: dateValue(raw.issuedAt),
    expiresAt: dateValue(raw.expiresAt),
    scope: stringValue(raw.scope, "organization/resourceSpace/run/capability/ttl"),
  };
}

export async function listArtifacts(runId: string): Promise<ApprovalPage<ArtifactRecord>> {
  return page(await apiClient.get<unknown>(`/api/v1/runs/${encodeURIComponent(runId)}/artifacts`), normalizeArtifact);
}

export async function listEvidence(runId: string): Promise<ApprovalPage<EvidenceRecord>> {
  return page(await apiClient.get<unknown>(`/api/v1/runs/${encodeURIComponent(runId)}/evidence`), normalizeEvidence);
}

export async function loadLineage(runId: string, artifactId: string): Promise<ArtifactLineage> {
  const value = normalizeLineage(await apiClient.get<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/artifacts/${encodeURIComponent(artifactId)}/lineage`,
  ));
  if (!value) throw new ApiError(502, "INVALID_LINEAGE_RESPONSE", "血缘响应无效");
  return value;
}

export function isApprovalExpired(approval: ApprovalRecord, now = Date.now()): boolean {
  return approval.status === "EXPIRED" || approval.status === "REVOKED" || approval.stale || (approval.expiresAt !== null && Date.parse(approval.expiresAt) <= now);
}

export function isApprovalStale(approval: ApprovalRecord, currentActionDigest: string | null): boolean {
  return approval.stale || isApprovalExpired(approval) || (currentActionDigest !== null && currentActionDigest !== approval.actionDigest);
}

export function canDecideApproval(approval: ApprovalRecord, currentActionDigest: string | null): boolean {
  return approval.status === "WAITING" && !isApprovalStale(approval, currentActionDigest);
}

export function approvalIdempotencyKey(decisionId: string, response: ApprovalDecision): string {
  const suffix = typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;
  return `approval-${response.toLowerCase()}-${decisionId}-${suffix}`;
}
