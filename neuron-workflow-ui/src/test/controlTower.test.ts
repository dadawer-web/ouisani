import { describe, expect, it } from "vitest";
import {
  appendBlocker,
  blockerFromEvent,
  budgetFromResponse,
  normalizeExecutor,
  normalizeApproval,
  normalizeRun,
  responseItems,
} from "@/lib/controlTower";

describe("control tower data boundary", () => {
  it("reads frozen page items without inventing malformed records", () => {
    expect(responseItems({ items: [{ executorId: "executor-1" }, "not-an-object"] })).toHaveLength(1);
    expect(normalizeExecutor({ executorId: "executor-1", status: "available", governanceLevel: "GOVERNED" }))
      .toMatchObject({ executorId: "executor-1", status: "AVAILABLE" });
    expect(normalizeRun({ runId: "run-1", status: "blocked", reasonCode: "NO_EXECUTOR" }))
      .toMatchObject({ runId: "run-1", status: "BLOCKED", reason: "NO_EXECUTOR" });
    expect(normalizeRun({ runId: "run-2", status: "submitted" }))
      .toMatchObject({ runId: "run-2", status: "SUBMITTED" });
    expect(normalizeApproval({
      decisionId: "decision-1",
      runId: "run-1",
      status: "WAITING",
      expiresAt: "2099-01-01T00:00:00Z",
    })).toMatchObject({ approvalId: "decision-1", runId: "run-1", status: "WAITING" });
  });

  it("keeps unknown budget distinct from a known zero", () => {
    expect(budgetFromResponse(null)).toEqual({ kind: "unknown", reason: "预算数据缺失" });
    expect(budgetFromResponse({ used: 0, limit: 0, currency: "USD" })).toEqual({
      kind: "known",
      used: 0,
      limit: 0,
      currency: "USD",
    });
  });

  it("maps structured blocker events and deduplicates by eventId", () => {
    const event = {
      schemaVersion: 1,
      eventId: "event-1",
      type: "RUN_BLOCKED",
      sequence: 4,
      timestamp: 1_700_000_000_000,
      traceId: "trace-1",
      runId: "run-1",
      payload: { reasonCode: "BLOCKED_NO_EXECUTOR", evidenceGap: "MISSING_ACTION" },
    } as const;
    const blocker = blockerFromEvent(event);
    expect(blocker).toMatchObject({
      eventId: "event-1",
      runId: "run-1",
      reason: "BLOCKED_NO_EXECUTOR",
      evidenceGap: "MISSING_ACTION",
    });
    expect(appendBlocker([], event)).toHaveLength(1);
    expect(appendBlocker(appendBlocker([], event), event)).toHaveLength(1);
  });
});
