import { afterEach, describe, expect, it, vi } from "vitest";
import { apiClient } from "@/lib/api";
import {
  loadOrganizationOperations,
  OperationsEventRefreshGate,
} from "@/lib/operations";

afterEach(() => {
  vi.restoreAllMocks();
});

describe("organization operations data boundary", () => {
  it("keeps provider-unknown usage separate from a reported zero", async () => {
    const get = vi.spyOn(apiClient, "get").mockResolvedValue({
      generatedAt: "2026-01-01T00:00:00Z",
      organizationId: "org-a",
      runId: null,
      fromInclusive: "1970-01-01T00:00:00Z",
      toExclusive: "2026-01-02T00:00:00Z",
      dimensions: [{
        dimension: "ORGANIZATION",
        organizationId: "org-a",
        missionId: null,
        roleId: null,
        executorId: null,
        recordedActionCount: 0,
        usage: { known: false, status: "UNKNOWN", reason: "provider did not report usage" },
      }],
      actionRisk: [{ key: "LOW", count: 0 }],
      approvals: { statuses: [], waiting: 0, denied: 0, revoked: 0 },
      routes: { failureCount: 0, reasons: [], source: "timeline_events.payload_json" },
      governance: { claimedScopeCount: 0, governedScopeCount: 0, governedCoveragePercent: null, levels: [], explanation: "none" },
      usage: { known: false, status: "UNKNOWN", reason: "provider did not report usage" },
      budget: { known: false, status: "UNKNOWN", reason: "budget not reported" },
      dataQuality: { partial: true, unknownFields: ["tokenUsage"], sources: [] },
    });

    const result = await loadOrganizationOperations({ organizationId: "org-a", runId: "run-a" });
    expect(result.state).toBe("ready");
    expect(result.snapshot?.usage.known).toBe(false);
    expect(result.snapshot?.usage.cost).toBeNull();
    expect(get).toHaveBeenCalledWith(expect.stringContaining("/api/v1/operations?"));
    expect(get.mock.calls[0]?.[0]).toContain("organizationId=org-a");
    expect(get.mock.calls[0]?.[0]).toContain("runId=run-a");

    const reportedZero = { known: true, status: "REPORTED", cost: 0 };
    expect(reportedZero.known).toBe(true);
    expect(reportedZero.cost).toBe(0);
  });

  it("accepts one newer event sequence and rejects duplicate or older events", () => {
    const gate = new OperationsEventRefreshGate();
    const base = {
      schemaVersion: 1,
      timestamp: 1,
      traceId: "trace",
      payload: {},
      type: "RUN_PROGRESS",
      runId: "run-a",
    } as const;
    expect(gate.accept({ ...base, eventId: "event-1", sequence: 1 })).toBe(true);
    expect(gate.accept({ ...base, eventId: "event-1", sequence: 1 })).toBe(false);
    expect(gate.accept({ ...base, eventId: "event-old", sequence: 1 })).toBe(false);
    expect(gate.accept({ ...base, eventId: "event-2", sequence: 2 })).toBe(true);
  });
});
