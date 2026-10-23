import { ApiError, apiClient } from "./api";
import type { EventEnvelope } from "./realtime";

export type SectionStatus = "ready" | "empty" | "forbidden" | "unavailable" | "error";

export interface ControlTowerSection<T> {
  readonly status: SectionStatus;
  readonly items: readonly T[];
  readonly errorCode?: string;
  readonly message?: string;
}

export interface ControlTowerExecutor {
  readonly executorId: string;
  readonly adapterType: string;
  readonly status: string;
  readonly governanceLevel: string;
  readonly capabilities: readonly string[];
}

export interface ControlTowerRun {
  readonly runId: string;
  readonly missionId: string;
  readonly status: string;
  readonly reason: string | null;
  readonly evidenceGap: string | null;
  readonly updatedAt: string | null;
}

export interface ControlTowerApproval {
  readonly approvalId: string;
  readonly runId: string;
  readonly status: string;
  readonly expiresAt: string | null;
}

export interface ControlTowerBlocker {
  readonly eventId: string;
  readonly type: string;
  readonly runId: string | null;
  readonly reason: string;
  readonly evidenceGap: string | null;
  readonly timestamp: number;
}

export type BudgetSummary =
  | { readonly kind: "unknown"; readonly reason: string }
  | { readonly kind: "known"; readonly used: number; readonly limit: number | null; readonly currency: string };

export interface ControlTowerSnapshot {
  readonly executors: ControlTowerSection<ControlTowerExecutor>;
  readonly runs: ControlTowerSection<ControlTowerRun>;
  readonly approvals: ControlTowerSection<ControlTowerApproval>;
  readonly budget: BudgetSummary;
  readonly blockers: readonly ControlTowerBlocker[];
}

export interface ControlTowerLoadResult {
  readonly snapshot: ControlTowerSnapshot;
  readonly loadedAt: number;
}

const EMPTY_SNAPSHOT: ControlTowerSnapshot = {
  executors: { status: "empty", items: [] },
  runs: { status: "empty", items: [] },
  approvals: { status: "empty", items: [] },
  budget: { kind: "unknown", reason: "预算 API 尚未提供" },
  blockers: [],
};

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

/** Accepts the frozen ApiPage shape and the ordinary array shape during migration. */
export function responseItems(value: unknown): readonly Record<string, unknown>[] {
  if (Array.isArray(value)) return value.filter(isRecord);
  if (!isRecord(value)) return [];
  if (Array.isArray(value.items)) return value.items.filter(isRecord);
  if (isRecord(value.data) && Array.isArray(value.data.items)) return value.data.items.filter(isRecord);
  if (Array.isArray(value.data)) return value.data.filter(isRecord);
  return [];
}

export function normalizeExecutor(value: Record<string, unknown>): ControlTowerExecutor | null {
  const executorId = nullableString(value.executorId ?? value.id);
  if (!executorId) return null;
  const rawCapabilities = Array.isArray(value.capabilities) ? value.capabilities : [];
  return {
    executorId,
    adapterType: stringValue(value.adapterType),
    status: stringValue(value.status).toUpperCase(),
    governanceLevel: stringValue(value.governanceLevel),
    capabilities: rawCapabilities.map((capability) => {
      if (typeof capability === "string") return capability;
      return isRecord(capability)
        ? stringValue(capability.name ?? capability.capabilityId)
        : "UNKNOWN";
    }),
  };
}

export function normalizeRun(value: Record<string, unknown>): ControlTowerRun | null {
  const runId = nullableString(value.runId ?? value.id);
  if (!runId) return null;
  return {
    runId,
    missionId: stringValue(value.missionId),
    status: stringValue(value.status).toUpperCase(),
    reason: nullableString(value.reasonCode ?? value.reason),
    evidenceGap: nullableString(value.evidenceGap ?? value.evidenceStatus),
    updatedAt: nullableString(value.updatedAt ?? value.submittedAt),
  };
}

export function normalizeApproval(value: Record<string, unknown>): ControlTowerApproval | null {
  // The v1 approval DTO keeps the domain decision identifier as decisionId;
  // accept the generic approvalId/id aliases only for compatible callers.
  const approvalId = nullableString(value.approvalId ?? value.decisionId ?? value.id);
  const runId = nullableString(value.runId);
  if (!approvalId || !runId) return null;
  return {
    approvalId,
    runId,
    status: stringValue(value.status).toUpperCase(),
    expiresAt: nullableString(value.expiresAt),
  };
}

function sectionFrom<T>(items: readonly T[], invalidCount: number): ControlTowerSection<T> {
  if (items.length === 0 && invalidCount > 0) {
    return { status: "error", items, errorCode: "INVALID_CONTROL_PLANE_DATA", message: "控制面数据格式无效" };
  }
  return { status: items.length === 0 ? "empty" : "ready", items };
}

function sectionError<T>(error: unknown): ControlTowerSection<T> {
  if (error instanceof ApiError) {
    if (error.status === 401 || error.status === 403) {
      return { status: "forbidden", items: [], errorCode: error.code, message: "会话无权限查看此数据" };
    }
    if (error.status === 404) {
      return { status: "unavailable", items: [], errorCode: error.code, message: "控制平面 API 尚未接入" };
    }
    return { status: "error", items: [], errorCode: error.code, message: "控制面请求失败" };
  }
  return { status: "error", items: [], errorCode: "CONTROL_TOWER_LOAD_FAILED", message: "控制面数据加载失败" };
}

async function loadSection<T>(
  path: string,
  normalize: (value: Record<string, unknown>) => T | null,
): Promise<ControlTowerSection<T>> {
  try {
    const response = await apiClient.get<unknown>(path);
    const records = responseItems(response);
    const items = records.map(normalize).filter((value): value is T => value !== null);
    return sectionFrom(items, records.length - items.length);
  } catch (error) {
    return sectionError<T>(error);
  }
}

export async function loadControlTower(): Promise<ControlTowerLoadResult> {
  const [executors, runs, approvals] = await Promise.all([
    loadSection("/api/v1/executors", normalizeExecutor),
    loadSection("/api/v1/runs", normalizeRun),
    loadSection("/api/v1/approvals", normalizeApproval),
  ]);
  return {
    snapshot: {
      ...EMPTY_SNAPSHOT,
      executors,
      runs,
      approvals,
    },
    loadedAt: Date.now(),
  };
}

function payloadRecord(event: EventEnvelope): Record<string, unknown> | null {
  return isRecord(event.payload) ? event.payload : null;
}

export function blockerFromEvent(event: EventEnvelope): ControlTowerBlocker | null {
  const type = event.type.toUpperCase();
  if (!type.includes("BLOCK") && !type.includes("INTERRUPT") && !type.includes("EVIDENCE_GAP")) {
    return null;
  }
  const payload = payloadRecord(event);
  return {
    eventId: event.eventId,
    type: event.type,
    runId: event.runId ?? nullableString(payload?.runId),
    reason: stringValue(payload?.reasonCode ?? payload?.reason, event.type),
    evidenceGap: nullableString(payload?.evidenceGap ?? payload?.evidenceStatus),
    timestamp: event.timestamp,
  };
}

export function appendBlocker(
  blockers: readonly ControlTowerBlocker[],
  event: EventEnvelope,
): readonly ControlTowerBlocker[] {
  const blocker = blockerFromEvent(event);
  if (!blocker || blockers.some((item) => item.eventId === blocker.eventId)) return blockers;
  return [blocker, ...blockers].slice(0, 20);
}

export function budgetFromResponse(value: unknown): BudgetSummary {
  if (!isRecord(value)) return { kind: "unknown", reason: "预算数据缺失" };
  const used = numberValue(value.used ?? value.spent);
  const limit = numberValue(value.limit ?? value.budget);
  if (used === null && limit === null) return { kind: "unknown", reason: "预算数据缺失" };
  return {
    kind: "known",
    used: used ?? 0,
    limit,
    currency: stringValue(value.currency, "单位未提供"),
  };
}
