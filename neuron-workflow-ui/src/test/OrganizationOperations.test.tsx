import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  load: vi.fn(),
}));

vi.mock("@/lib/operations", async () => {
  const actual = await vi.importActual<typeof import("@/lib/operations")>("@/lib/operations");
  return { ...actual, loadOrganizationOperations: mocks.load };
});

vi.mock("@/lib/realtime", () => ({
  RealtimeClient: class FakeRealtimeClient {
    subscribe() { return () => {}; }
    connect() {}
    dispose() {}
  },
}));

import OrganizationOperations from "@/components/OrganizationOperations";

describe("OrganizationOperations", () => {
  beforeEach(() => {
    mocks.load.mockReset().mockResolvedValue({
      state: "ready",
      loadedAt: 1_700_000_000_000,
      snapshot: {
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
          usage: { known: false, inputTokens: null, outputTokens: null, cost: null, currency: null, status: "UNKNOWN", reason: "Provider 未报告" },
        }],
        actionRisk: [{ key: "HIGH", count: 0 }],
        approvals: { statuses: [], waiting: 0, denied: 0, revoked: 0 },
        routes: { failureCount: 0, reasons: [], source: "timeline_events.payload_json" },
        governance: { claimedScopeCount: 0, governedScopeCount: 0, governedCoveragePercent: null, levels: [], explanation: "无声明" },
        usage: { known: false, inputTokens: null, outputTokens: null, cost: null, currency: null, status: "UNKNOWN", reason: "Provider 未报告" },
        budget: { known: false, used: null, limit: null, currency: null, status: "UNKNOWN", reason: "预算未报告" },
        dataQuality: { partial: true, unknownFields: ["tokenUsage", "budget"], sources: [] },
      },
    });
  });

  it("renders filters, unknown cost, and real-data empty states without ChatSurface", async () => {
    render(<OrganizationOperations />);
    expect(await screen.findByTestId("organization-operations")).toBeInTheDocument();
    expect(screen.getByText("Organization Operations")).toBeInTheDocument();
    expect(screen.getAllByText("unknown").length).toBeGreaterThan(0);
    expect(screen.getByLabelText("Organization")).toBeInTheDocument();
    expect(screen.getByLabelText("Run")).toBeInTheDocument();
    expect(screen.getByLabelText("From")).toBeInTheDocument();
    expect(screen.getByLabelText("To")).toBeInTheDocument();
    expect(screen.queryByText("Awaiting agent render signal")).not.toBeInTheDocument();
  });
});
