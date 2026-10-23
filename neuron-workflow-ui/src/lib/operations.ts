import { ApiError, apiClient } from "./api";
import type { EventEnvelope } from "./realtime";

export type OperationsLoadState = "ready" | "empty" | "forbidden" | "error";

export interface OperationsFilters {
  readonly organizationId?: string;
  readonly runId?: string;
  readonly from?: string;
  readonly to?: string;
}

export interface OperationsUsage {
  readonly known: boolean;
  readonly tokensKnown: boolean;
  readonly costKnown: boolean;
  readonly inputTokens: number | null;
  readonly outputTokens: number | null;
  readonly cost: number | null;
  readonly currency: string | null;
  readonly status: "UNKNOWN" | "PARTIAL" | "REPORTED" | string;
  readonly reason: string;
}

export interface OperationsDimensionMetric {
  readonly dimension: "ORGANIZATION" | "MISSION" | "ROLE" | "EXECUTOR" | string;
  readonly organizationId: string;
  readonly missionId: string | null;
  readonly roleId: string | null;
  readonly executorId: string | null;
  readonly recordedActionCount: number;
  readonly usage: OperationsUsage;
}

export interface OperationsCount {
  readonly key: string;
  readonly count: number;
}

export interface OperationsSnapshot {
  readonly generatedAt: string;
  readonly organizationId: string | null;
  readonly runId: string | null;
  readonly fromInclusive: string;
  readonly toExclusive: string;
  readonly dimensions: readonly OperationsDimensionMetric[];
  readonly actionRisk: readonly OperationsCount[];
  readonly approvals: {
    readonly statuses: readonly OperationsCount[];
    readonly waiting: number;
    readonly denied: number;
    readonly revoked: number;
  };
  readonly routes: {
    readonly failureCount: number;
    readonly reasons: readonly OperationsCount[];
    readonly source: string;
  };
  readonly governance: {
    readonly claimedScopeCount: number;
    readonly governedScopeCount: number;
    readonly governedCoveragePercent: number | null;
    readonly levels: readonly OperationsCount[];
    readonly explanation: string;
  };
  readonly usage: OperationsUsage;
  readonly budget: {
    readonly known: boolean;
    readonly used: number | null;
    readonly limit: number | null;
    readonly currency: string | null;
    readonly status: "UNKNOWN" | string;
    readonly reason: string;
  };
  readonly dataQuality: {
    readonly partial: boolean;
    readonly unknownFields: readonly string[];
    readonly sources: readonly string[];
  };
}

export interface OperationsLoadResult {
  readonly state: OperationsLoadState;
  readonly snapshot: OperationsSnapshot | null;
  readonly errorCode?: string;
  readonly message?: string;
  readonly loadedAt: number;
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

function countList(value: unknown): readonly OperationsCount[] {
  if (!Array.isArray(value)) return [];
  return value.filter(isRecord).map((entry) => ({
    key: stringValue(entry.key),
    count: numberValue(entry.count),
  }));
}

function normalizeUsage(value: unknown): OperationsUsage {
  const source = isRecord(value) ? value : {};
  const legacyReported = source.known === true && source.status === "REPORTED";
  const tokensKnown = source.tokensKnown === true || legacyReported;
  const costKnown = source.costKnown === true || legacyReported;
  const known = tokensKnown || costKnown;
  return {
    known,
    tokensKnown,
    costKnown,
    inputTokens: tokensKnown ? nullableNumber(source.inputTokens) : null,
    outputTokens: tokensKnown ? nullableNumber(source.outputTokens) : null,
    cost: costKnown ? nullableNumber(source.cost) : null,
    currency: costKnown ? nullableString(source.currency) : null,
    status: known ? stringValue(source.status, costKnown ? "REPORTED" : "PARTIAL") : "UNKNOWN",
    reason: stringValue(source.reason, "Provider usage is not reported"),
  };
}

function normalizeSnapshot(value: unknown): OperationsSnapshot | null {
  if (!isRecord(value)) return null;
  const approvals = isRecord(value.approvals) ? value.approvals : {};
  const routes = isRecord(value.routes) ? value.routes : {};
  const governance = isRecord(value.governance) ? value.governance : {};
  const budget = isRecord(value.budget) ? value.budget : {};
  const quality = isRecord(value.dataQuality) ? value.dataQuality : {};
  const dimensions = Array.isArray(value.dimensions) ? value.dimensions.filter(isRecord).map((entry) => ({
    dimension: stringValue(entry.dimension),
    organizationId: stringValue(entry.organizationId),
    missionId: nullableString(entry.missionId),
    roleId: nullableString(entry.roleId),
    executorId: nullableString(entry.executorId),
    recordedActionCount: numberValue(entry.recordedActionCount),
    usage: normalizeUsage(entry.usage),
  })) : [];
  return {
    generatedAt: stringValue(value.generatedAt, new Date(0).toISOString()),
    organizationId: nullableString(value.organizationId),
    runId: nullableString(value.runId),
    fromInclusive: stringValue(value.fromInclusive, new Date(0).toISOString()),
    toExclusive: stringValue(value.toExclusive, new Date().toISOString()),
    dimensions,
    actionRisk: countList(value.actionRisk),
    approvals: {
      statuses: countList(approvals.statuses),
      waiting: numberValue(approvals.waiting),
      denied: numberValue(approvals.denied),
      revoked: numberValue(approvals.revoked),
    },
    routes: {
      failureCount: numberValue(routes.failureCount),
      reasons: countList(routes.reasons),
      source: stringValue(routes.source, "not reported"),
    },
    governance: {
      claimedScopeCount: numberValue(governance.claimedScopeCount),
      governedScopeCount: numberValue(governance.governedScopeCount),
      governedCoveragePercent: nullableNumber(governance.governedCoveragePercent),
      levels: countList(governance.levels),
      explanation: stringValue(governance.explanation, "治理覆盖说明不可用"),
    },
    usage: normalizeUsage(value.usage),
    budget: {
      known: budget.known === true,
      used: budget.known === true ? nullableNumber(budget.used) : null,
      limit: budget.known === true ? nullableNumber(budget.limit) : null,
      currency: budget.known === true ? nullableString(budget.currency) : null,
      status: budget.known === true ? stringValue(budget.status, "REPORTED") : "UNKNOWN",
      reason: stringValue(budget.reason, "Run budget is not reported"),
    },
    dataQuality: {
      partial: quality.partial === true,
      unknownFields: Array.isArray(quality.unknownFields)
        ? quality.unknownFields.filter((entry): entry is string => typeof entry === "string") : [],
      sources: Array.isArray(quality.sources)
        ? quality.sources.filter((entry): entry is string => typeof entry === "string") : [],
    },
  };
}

function pathFor(filters: OperationsFilters): string {
  const params = new URLSearchParams();
  if (filters.organizationId?.trim()) params.set("organizationId", filters.organizationId.trim());
  if (filters.runId?.trim()) params.set("runId", filters.runId.trim());
  if (filters.from) params.set("from", filters.from);
  if (filters.to) params.set("to", filters.to);
  const query = params.toString();
  return `/api/v1/operations${query ? `?${query}` : ""}`;
}

export async function loadOrganizationOperations(
  filters: OperationsFilters = {},
): Promise<OperationsLoadResult> {
  try {
    const snapshot = normalizeSnapshot(await apiClient.get<unknown>(pathFor(filters)));
    if (!snapshot) {
      return { state: "error", snapshot: null, errorCode: "INVALID_OPERATIONS_DATA",
        message: "后端 Operations 数据格式无效", loadedAt: Date.now() };
    }
    const hasFacts = snapshot.dimensions.length > 0
      || snapshot.approvals.statuses.some((entry) => entry.count > 0)
      || snapshot.routes.failureCount > 0;
    return { state: hasFacts ? "ready" : "empty", snapshot, loadedAt: Date.now() };
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.status === 401 || error.status === 403) {
        return { state: "forbidden", snapshot: null, errorCode: error.code,
          message: "会话无权限查看此 Operations 数据", loadedAt: Date.now() };
      }
      return { state: "error", snapshot: null, errorCode: error.code,
        message: "Operations 数据加载失败", loadedAt: Date.now() };
    }
    return { state: "error", snapshot: null, errorCode: "OPERATIONS_LOAD_FAILED",
      message: "Operations 数据加载失败", loadedAt: Date.now() };
  }
}

/**
 * RealtimeClient already rejects duplicate eventIds. This second boundary
 * also ignores an older/equal Run sequence, so one accepted event causes at
 * most one server refresh and never becomes a client-side metric mutation.
 */
export class OperationsEventRefreshGate {
  private readonly seenEventIds = new Set<string>();
  private readonly lastSequenceByRun = new Map<string, number>();

  accept(event: EventEnvelope): boolean {
    if (this.seenEventIds.has(event.eventId)) return false;
    this.seenEventIds.add(event.eventId);
    if (event.runId) {
      const previous = this.lastSequenceByRun.get(event.runId);
      if (previous !== undefined && event.sequence <= previous) return false;
      this.lastSequenceByRun.set(event.runId, event.sequence);
    }
    return true;
  }
}

export function operationsQueryPath(filters: OperationsFilters): string {
  return pathFor(filters);
}
