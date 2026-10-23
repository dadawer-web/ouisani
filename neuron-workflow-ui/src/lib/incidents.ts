import { ApiError, apiClient } from "./api";

export interface Incident {
  readonly incidentId: string;
  readonly incidentKey: string;
  readonly type: string;
  readonly severity: string;
  readonly status: string;
  readonly organizationId: string | null;
  readonly runId: string | null;
  readonly executorId: string | null;
  readonly nodeId: string | null;
  readonly currentAction: string | null;
  readonly providerKey: string | null;
  readonly firstObservedAt: string;
  readonly lastObservedAt: string;
  readonly evidenceRefs: readonly string[];
  readonly recommendedAction: string;
  readonly acknowledgedBy: string | null;
  readonly acknowledgedAt: string | null;
  readonly resolvedAt: string | null;
  readonly version: number;
}

export interface ProviderCircuit {
  readonly provider: string;
  readonly accountRef: string;
  readonly model: string;
  readonly providerKey: string;
  readonly state: "CLOSED" | "OPEN" | "HALF_OPEN" | string;
  readonly retryAt: string | null;
  readonly retryAfterMillis: number;
  readonly consecutiveFailures: number;
  readonly probesInFlight: number;
  readonly lastFailureCategory: string | null;
  readonly lastProviderRequestId: string | null;
  readonly lastReasonCode: string | null;
  readonly updatedAt: string;
}

export interface ProviderCircuitPage {
  readonly items: readonly ProviderCircuit[];
}

export interface IncidentPage {
  readonly items: readonly Incident[];
  readonly nextCursor?: string | null;
  readonly hasMore?: boolean;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object";
}

function nullableString(value: unknown): string | null {
  return typeof value === "string" && value.trim().length > 0 ? value : null;
}

function stringValue(value: unknown, fallback: string): string {
  return typeof value === "string" && value.trim().length > 0 ? value : fallback;
}

function numberValue(value: unknown, fallback = 0): number {
  return typeof value === "number" && Number.isFinite(value) ? value : fallback;
}

function parseIncident(value: unknown): Incident | null {
  if (!isRecord(value)) return null;
  const incidentId = nullableString(value.incidentId ?? value.id);
  if (!incidentId) return null;
  const refs = Array.isArray(value.evidenceRefs)
    ? value.evidenceRefs.filter((ref): ref is string => typeof ref === "string")
    : [];
  return {
    incidentId,
    incidentKey: stringValue(value.incidentKey, incidentId),
    type: stringValue(value.type, "UNKNOWN"),
    severity: stringValue(value.severity, "UNKNOWN"),
    status: stringValue(value.status, "UNKNOWN"),
    organizationId: nullableString(value.organizationId),
    runId: nullableString(value.runId),
    executorId: nullableString(value.executorId),
    nodeId: nullableString(value.nodeId),
    currentAction: nullableString(value.currentAction),
    providerKey: nullableString(value.providerKey),
    firstObservedAt: stringValue(value.firstObservedAt, ""),
    lastObservedAt: stringValue(value.lastObservedAt, ""),
    evidenceRefs: refs,
    recommendedAction: stringValue(value.recommendedAction, "需要操作员检查"),
    acknowledgedBy: nullableString(value.acknowledgedBy),
    acknowledgedAt: nullableString(value.acknowledgedAt),
    resolvedAt: nullableString(value.resolvedAt),
    version: typeof value.version === "number" && Number.isFinite(value.version) ? value.version : 0,
  };
}

function parseProviderCircuit(value: unknown): ProviderCircuit | null {
  if (!isRecord(value)) return null;
  const provider = nullableString(value.provider);
  const accountRef = nullableString(value.accountRef);
  const model = nullableString(value.model);
  if (!provider || !accountRef || !model) return null;
  const providerKey = stringValue(value.providerKey, `${provider}/${accountRef}/${model}`);
  return {
    provider,
    accountRef,
    model,
    providerKey,
    state: stringValue(value.state, "UNKNOWN"),
    retryAt: nullableString(value.retryAt),
    retryAfterMillis: typeof value.retryAfterMillis === "number" && Number.isFinite(value.retryAfterMillis)
      ? Math.max(0, value.retryAfterMillis) : 0,
    consecutiveFailures: numberValue(value.consecutiveFailures),
    probesInFlight: numberValue(value.probesInFlight),
    lastFailureCategory: nullableString(value.lastFailureCategory),
    lastProviderRequestId: nullableString(value.lastProviderRequestId),
    lastReasonCode: nullableString(value.lastReasonCode),
    updatedAt: stringValue(value.updatedAt, ""),
  };
}

function responseItems(value: unknown): readonly unknown[] {
  if (Array.isArray(value)) return value;
  if (!isRecord(value)) return [];
  if (Array.isArray(value.items)) return value.items;
  if (isRecord(value.data) && Array.isArray(value.data.items)) return value.data.items;
  return [];
}

export async function listIncidents(filters: {
  readonly organizationId?: string;
  readonly status?: string;
  readonly severity?: string;
} = {}): Promise<IncidentPage> {
  const query = new URLSearchParams();
  if (filters.organizationId) query.set("organizationId", filters.organizationId);
  if (filters.status) query.set("status", filters.status);
  if (filters.severity) query.set("severity", filters.severity);
  const response = await apiClient.get<unknown>(`/api/v1/incidents${query.size ? `?${query}` : ""}`);
  return { items: responseItems(response).map(parseIncident).filter((item): item is Incident => item !== null) };
}

/** Reads provider circuit facts without exposing credentials or response bodies. */
export async function listProviderCircuits(): Promise<ProviderCircuitPage> {
  const response = await apiClient.get<unknown>("/api/v1/provider-circuits");
  return {
    items: responseItems(response)
      .map(parseProviderCircuit)
      .filter((item): item is ProviderCircuit => item !== null),
  };
}

export async function acknowledgeIncident(
  incidentId: string,
  acknowledgedBy = "local-session",
  organizationId?: string | null,
): Promise<Incident> {
  return apiClient.post<Incident>(`/api/v1/incidents/${encodeURIComponent(incidentId)}/acknowledge`, { acknowledgedBy }, {
    headers: {
      "Idempotency-Key": `incident-ack-${incidentId}`,
      ...(organizationId ? { "X-Organization-Id": organizationId } : {}),
    },
  });
}

export async function resolveIncident(incidentId: string, organizationId?: string | null): Promise<Incident> {
  return apiClient.post<Incident>(`/api/v1/incidents/${encodeURIComponent(incidentId)}/resolve`, {}, {
    headers: {
      "Idempotency-Key": `incident-resolve-${incidentId}`,
      ...(organizationId ? { "X-Organization-Id": organizationId } : {}),
    },
  });
}

export function explainIncidentError(error: unknown): string {
  if (error instanceof ApiError && error.isAuthFailure) return "会话失效，请重新建立本地会话。";
  if (error instanceof ApiError && error.code === "INCIDENT_NOT_FOUND") return "Incident 已不存在或不在当前组织作用域。";
  return "控制面不可用，未显示本地占位数据。";
}
