import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  loadControlTower: vi.fn(),
}));

vi.mock("@/lib/controlTower", async () => {
  const actual = await vi.importActual<typeof import("@/lib/controlTower")>("@/lib/controlTower");
  return { ...actual, loadControlTower: mocks.loadControlTower };
});

vi.mock("@/lib/realtime", () => ({
  RealtimeClient: class FakeRealtimeClient {
    connect() {}
    dispose() {}
  },
}));

import ControlTower from "@/components/ControlTower";

describe("ControlTower", () => {
  beforeEach(() => {
    mocks.loadControlTower.mockReset().mockResolvedValue({
      loadedAt: 1_700_000_000_000,
      snapshot: {
        executors: {
          status: "ready",
          items: [{
            executorId: "executor-1",
            adapterType: "fake",
            status: "AVAILABLE",
            governanceLevel: "MANAGED",
            capabilities: ["inspect"],
          }],
        },
        runs: {
          status: "ready",
          items: [{
            runId: "run-1",
            missionId: "mission-1",
            status: "BLOCKED",
            reason: "BLOCKED_NO_EXECUTOR",
            evidenceGap: "MISSING_ACTION",
            updatedAt: null,
          }],
        },
        approvals: { status: "empty", items: [] },
        budget: { kind: "unknown", reason: "预算 API 尚未提供" },
        blockers: [],
      },
    });
  });

  it("shows real-data states and compatibility deep links without ChatSurface", async () => {
    render(<ControlTower />);

    expect(screen.getByTestId("control-tower")).toBeInTheDocument();
    expect(await screen.findByText("executor-1")).toBeInTheDocument();
    expect(screen.getByText("BLOCKED_NO_EXECUTOR")).toBeInTheDocument();
    expect(screen.getByText("未知")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /Agent Network/ })).toHaveAttribute(
      "href",
      "/agent-network",
    );
    expect(screen.getByRole("link", { name: /Approval \/ Evidence/ })).toHaveAttribute(
      "href",
      "/approvals",
    );
    expect(screen.getByRole("link", { name: "Mission Control" })).toHaveAttribute("href", "/missions");
    expect(screen.getByRole("link", { name: "查看证据" })).toHaveAttribute("href", "/runs/run-1/evidence");
    expect(screen.queryByText("Awaiting agent render signal")).not.toBeInTheDocument();
  });
});
