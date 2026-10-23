import { ApiError, apiClient } from "@/lib/api";

export interface ReplayVersionEntry {
  readonly missionId: string;
  readonly planVersion: number;
  readonly organizationVersionId: string | null;
  readonly resourceSpaceId: string | null;
  readonly policySetId: string | null;
  readonly policyVersion: number | null;
}

export interface ReplayTimelineEntry {
  readonly eventId: string;
  readonly schemaVersion: string;
  readonly type: string;
  readonly sequence: number;
  readonly timestamp: string;
  readonly traceId: string | null;
  readonly payloadKind: string;
  readonly payloadFields: Readonly<Record<string, string>>;
}

export interface ReplayIdentityEntry {
  readonly sourceId: string;
  readonly agentProfileId: string | null;
  readonly agentInstanceId: string | null;
  readonly executorId: string | null;
  readonly assignmentLeaseId: string | null;
  readonly delegationId: string | null;
  readonly policyDecisionId: string | null;
  readonly approvalId: string | null;
}

export interface ReplayArtifactEntry {
  readonly artifactId: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly producerAgentId: string | null;
  readonly producerExecutorId: string | null;
  readonly resourceSpaceId: string | null;
  readonly mediaType: string;
  readonly schemaVersion: string;
  readonly locationRef: string;
  readonly contentDigest: string;
  readonly size: number;
  readonly createdAt: string | null;
  readonly inputRefs: readonly string[];
  readonly retentionPolicy: string | null;
  readonly status: string;
  readonly verificationCode: string;
  readonly digestVerified: boolean;
  readonly contentStatus: string;
}

export interface ReplayEvidenceEntry {
  readonly evidenceId: string;
  readonly artifactId: string | null;
  readonly routeDecisionId: string | null;
  readonly delegationId: string | null;
  readonly policyDecisionId: string | null;
  readonly approvalId: string | null;
  readonly actionId: string | null;
  readonly agentMessageId: string | null;
  readonly memoryRefId: string | null;
  readonly resultId: string | null;
  readonly kind: string;
  readonly summary: string;
  readonly createdAt: string | null;
  readonly status: string;
  readonly gapCode: string | null;
}

export interface ReplayGap {
  readonly code: string;
  readonly subject: string;
  readonly detail: string;
}

export interface ReplayVerification {
  readonly timelineComplete: boolean;
  readonly referencesComplete: boolean;
  readonly artifactDigestsVerified: boolean;
  readonly readOnly: boolean;
  readonly duplicateEventCount: number;
  readonly noGaps: boolean;
}

export interface EvidenceBundle {
  readonly schemaVersion: string;
  readonly organizationId: string;
  readonly runId: string;
  readonly versions: ReplayVersionEntry;
  readonly timeline: readonly ReplayTimelineEntry[];
  readonly identityChain: readonly ReplayIdentityEntry[];
  readonly routes: readonly Readonly<Record<string, unknown>>[];
  readonly delegations: readonly Readonly<Record<string, unknown>>[];
  readonly policyDecisions: readonly Readonly<Record<string, unknown>>[];
  readonly approvals: readonly Readonly<Record<string, unknown>>[];
  readonly actions: readonly Readonly<Record<string, unknown>>[];
  readonly executionActions: readonly Readonly<Record<string, unknown>>[];
  readonly results: readonly Readonly<Record<string, unknown>>[];
  readonly messages: readonly Readonly<Record<string, unknown>>[];
  readonly memoryReferences: readonly Readonly<Record<string, unknown>>[];
  readonly artifacts: readonly ReplayArtifactEntry[];
  readonly evidence: readonly ReplayEvidenceEntry[];
  readonly gaps: readonly ReplayGap[];
  readonly verification: ReplayVerification;
  readonly bundleChecksum: string;
}

export interface EvidenceExportResult {
  readonly exportId: string;
  readonly manifestDigest: string;
  readonly manifest: unknown;
  readonly files: readonly {
    readonly path: string;
    readonly digest: string;
    readonly size: number;
    readonly referenceOnly: boolean;
    readonly artifactId: string | null;
  }[];
  readonly scope: string;
  readonly privateMemory: "REDACTED";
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

function nullableNumber(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function booleanValue(value: unknown): boolean {
  return value === true;
}

function stringList(value: unknown): readonly string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === "string")
    : [];
}

function recordList(value: unknown): readonly Readonly<Record<string, unknown>>[] {
  return Array.isArray(value)
    ? value.filter(isRecord).map((item) => Object.freeze({ ...item }))
    : [];
}

function dateValue(value: unknown): string | null {
  if (typeof value === "string" && value.trim()) return value;
  if (typeof value === "number" && Number.isFinite(value)) return new Date(value).toISOString();
  return null;
}

function normalizeVersions(value: unknown): ReplayVersionEntry {
  const record = isRecord(value) ? value : {};
  return {
    missionId: stringValue(record.missionId),
    planVersion: numberValue(record.planVersion),
    organizationVersionId: nullableString(record.organizationVersionId),
    resourceSpaceId: nullableString(record.resourceSpaceId),
    policySetId: nullableString(record.policySetId),
    policyVersion: nullableNumber(record.policyVersion),
  };
}

function normalizeTimeline(value: unknown): readonly ReplayTimelineEntry[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item)) return [];
    const eventId = nullableString(item.eventId);
    if (!eventId) return [];
    const fields = isRecord(item.payloadFields)
      ? Object.fromEntries(Object.entries(item.payloadFields).map(([key, field]) => [key, stringValue(field)]))
      : {};
    return [{
      eventId,
      schemaVersion: stringValue(item.schemaVersion),
      type: stringValue(item.type),
      sequence: numberValue(item.sequence),
      timestamp: stringValue(item.timestamp),
      traceId: nullableString(item.traceId),
      payloadKind: stringValue(item.payloadKind),
      payloadFields: Object.freeze(fields),
    }];
  }).sort((left, right) => left.sequence - right.sequence || left.eventId.localeCompare(right.eventId));
}

function normalizeIdentities(value: unknown): readonly ReplayIdentityEntry[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item)) return [];
    const sourceId = nullableString(item.sourceId);
    if (!sourceId) return [];
    return [{
      sourceId,
      agentProfileId: nullableString(item.agentProfileId),
      agentInstanceId: nullableString(item.agentInstanceId),
      executorId: nullableString(item.executorId),
      assignmentLeaseId: nullableString(item.assignmentLeaseId),
      delegationId: nullableString(item.delegationId),
      policyDecisionId: nullableString(item.policyDecisionId),
      approvalId: nullableString(item.approvalId),
    }];
  });
}

function normalizeArtifacts(value: unknown): readonly ReplayArtifactEntry[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item)) return [];
    const artifactId = nullableString(item.artifactId);
    const organizationId = nullableString(item.organizationId);
    const runId = nullableString(item.runId);
    if (!artifactId || !organizationId || !runId) return [];
    return [{
      artifactId,
      organizationId,
      runId,
      producerAgentId: nullableString(item.producerAgentId),
      producerExecutorId: nullableString(item.producerExecutorId),
      resourceSpaceId: nullableString(item.resourceSpaceId),
      mediaType: stringValue(item.mediaType),
      schemaVersion: stringValue(item.schemaVersion),
      locationRef: stringValue(item.locationRef),
      contentDigest: stringValue(item.contentDigest),
      size: numberValue(item.size),
      createdAt: dateValue(item.createdAt),
      inputRefs: stringList(item.inputRefs),
      retentionPolicy: nullableString(item.retentionPolicy),
      status: stringValue(item.status).toUpperCase(),
      verificationCode: stringValue(item.verificationCode),
      digestVerified: booleanValue(item.digestVerified),
      contentStatus: stringValue(item.contentStatus),
    }];
  });
}

function normalizeEvidence(value: unknown): readonly ReplayEvidenceEntry[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item)) return [];
    const evidenceId = nullableString(item.evidenceId);
    if (!evidenceId) return [];
    return [{
      evidenceId,
      artifactId: nullableString(item.artifactId),
      routeDecisionId: nullableString(item.routeDecisionId),
      delegationId: nullableString(item.delegationId),
      policyDecisionId: nullableString(item.policyDecisionId),
      approvalId: nullableString(item.approvalId),
      actionId: nullableString(item.actionId),
      agentMessageId: nullableString(item.agentMessageId),
      memoryRefId: nullableString(item.memoryRefId),
      resultId: nullableString(item.resultId),
      kind: stringValue(item.kind),
      summary: stringValue(item.summary, "摘要未提供"),
      createdAt: dateValue(item.createdAt),
      status: stringValue(item.status).toUpperCase(),
      gapCode: nullableString(item.gapCode),
    }];
  });
}

function normalizeGaps(value: unknown): readonly ReplayGap[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item)) return [];
    const code = nullableString(item.code);
    const subject = nullableString(item.subject);
    if (!code || !subject) return [];
    return [{ code, subject, detail: stringValue(item.detail, "证据缺口未提供详情") }];
  });
}

export function normalizeEvidenceBundle(value: unknown): EvidenceBundle | null {
  if (!isRecord(value)) return null;
  const organizationId = nullableString(value.organizationId);
  const runId = nullableString(value.runId);
  const checksum = nullableString(value.bundleChecksum);
  if (!organizationId || !runId || !checksum) return null;
  const rawVerification = isRecord(value.verification) ? value.verification : {};
  return {
    schemaVersion: stringValue(value.schemaVersion),
    organizationId,
    runId,
    versions: normalizeVersions(value.versions),
    timeline: normalizeTimeline(value.timeline),
    identityChain: normalizeIdentities(value.identityChain),
    routes: recordList(value.routes),
    delegations: recordList(value.delegations),
    policyDecisions: recordList(value.policyDecisions),
    approvals: recordList(value.approvals),
    actions: recordList(value.actions),
    executionActions: recordList(value.executionActions),
    results: recordList(value.results),
    messages: recordList(value.messages),
    memoryReferences: recordList(value.memoryReferences),
    artifacts: normalizeArtifacts(value.artifacts),
    evidence: normalizeEvidence(value.evidence),
    gaps: normalizeGaps(value.gaps),
    verification: {
      timelineComplete: booleanValue(rawVerification.timelineComplete),
      referencesComplete: booleanValue(rawVerification.referencesComplete),
      artifactDigestsVerified: booleanValue(rawVerification.artifactDigestsVerified),
      readOnly: booleanValue(rawVerification.readOnly),
      duplicateEventCount: numberValue(rawVerification.duplicateEventCount),
      noGaps: booleanValue(rawVerification.noGaps),
    },
    bundleChecksum: checksum,
  };
}

export async function loadEvidenceReplay(runId: string, organizationId?: string): Promise<EvidenceBundle> {
  const raw = await apiClient.get<unknown>(
    `/api/v1/runs/${encodeURIComponent(runId)}/evidence/replay`,
    organizationId ? { headers: { "X-Organization-Id": organizationId } } : undefined,
  );
  const bundle = normalizeEvidenceBundle(raw);
  if (!bundle) throw new ApiError(502, "INVALID_EVIDENCE_REPLAY_RESPONSE", "证据重放响应无效");
  if (bundle.runId !== runId || (organizationId && bundle.organizationId !== organizationId)) {
    throw new ApiError(502, "EVIDENCE_SCOPE_MISMATCH", "证据重放作用域不匹配");
  }
  return bundle;
}

export async function exportEvidence(input: {
  readonly runId: string;
  readonly organizationId: string;
  readonly idempotencyKey: string;
  readonly operatorId?: string;
  readonly scope?: string;
  readonly includeContent?: boolean;
}): Promise<EvidenceExportResult> {
  const raw = await apiClient.post<unknown>(
    `/api/v1/runs/${encodeURIComponent(input.runId)}/evidence/export`,
    {
      operatorId: input.operatorId ?? "local-session",
      scope: input.scope ?? "DEFAULT",
      includeContent: input.includeContent === true,
      includePrivateMemory: false,
    },
    { headers: { "Idempotency-Key": input.idempotencyKey, "X-Organization-Id": input.organizationId } },
  );
  if (!isRecord(raw)) throw new ApiError(502, "INVALID_EVIDENCE_EXPORT_RESPONSE", "证据导出响应无效");
  const exportId = nullableString(raw.exportId);
  const manifestDigest = nullableString(raw.manifestDigest);
  if (!exportId || !manifestDigest) throw new ApiError(502, "INVALID_EVIDENCE_EXPORT_RESPONSE", "证据导出缺少稳定摘要");
  const files = Array.isArray(raw.files) ? raw.files.flatMap((item) => {
    if (!isRecord(item)) return [];
    return [{
      path: stringValue(item.path),
      digest: stringValue(item.digest),
      size: numberValue(item.size),
      referenceOnly: booleanValue(item.referenceOnly),
      artifactId: nullableString(item.artifactId),
    }];
  }) : [];
  return {
    exportId,
    manifestDigest,
    manifest: raw.manifest ?? null,
    files,
    scope: stringValue(raw.scope, "DEFAULT"),
    privateMemory: "REDACTED",
  };
}
