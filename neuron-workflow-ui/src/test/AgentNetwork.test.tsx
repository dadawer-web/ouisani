import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  listExecutors: vi.fn(),
  registerExecutor: vi.fn(),
  setExecutorStatus: vi.fn(),
}));

vi.mock("@/lib/controlCenter", async () => {
  const actual = await vi.importActual<typeof import("@/lib/controlCenter")>("@/lib/controlCenter");
  return {
    ...actual,
    listExecutors: mocks.listExecutors,
    registerExecutor: mocks.registerExecutor,
    setExecutorStatus: mocks.setExecutorStatus,
  };
});

import AgentNetwork from "@/components/AgentNetwork";

const executor = {
  executorId: "executor-http",
  adapterType: "http",
  protocolVersion: "1.0",
  status: "AVAILABLE",
  governanceLevel: "MANAGED",
  capabilities: [{
    capabilityId: "cap-observe",
    name: "observer",
    schemaVersion: "1.0",
    operations: ["observe"],
    governanceLevel: "MANAGED",
  }],
  observedAt: "2026-08-23T00:00:00Z",
} as const;

describe("AgentNetwork", () => {
  beforeEach(() => {
    mocks.listExecutors.mockReset().mockResolvedValue([executor]);
    mocks.registerExecutor.mockReset().mockResolvedValue(executor);
    mocks.setExecutorStatus.mockReset().mockResolvedValue({ ...executor, status: "DISABLED" });
  });

  it("shows server executor facts and explains that MANAGED is not fully governed", async () => {
    render(<MemoryRouter initialEntries={["/agent-network"]}><AgentNetwork /></MemoryRouter>);

    expect(await screen.findByText("executor-http")).toBeInTheDocument();
    expect(screen.getByText("cap-observe@1.0")).toBeInTheDocument();
    expect(screen.getByText(/MANAGED 不等于全链路受控/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Organization" })).toHaveAttribute("href", "/organizations");
  });

  it("requires confirmation before disabling an executor and reports the impact", async () => {
    render(<MemoryRouter initialEntries={["/agent-network"]}><AgentNetwork /></MemoryRouter>);

    await screen.findByText("executor-http");
    fireEvent.click(screen.getByRole("button", { name: "禁用测试 Executor" }));
    expect(screen.getByRole("alertdialog", { name: "确认禁用 Executor" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "确认禁用" }));

    await waitFor(() => expect(mocks.setExecutorStatus).toHaveBeenCalledWith("executor-http", "DISABLED"));
    expect(await screen.findByText(/后续 Assignment 会被拒绝/)).toBeInTheDocument();
  });

  it("does not substitute sample executors when the control plane is offline", async () => {
    mocks.listExecutors.mockRejectedValue(new TypeError("offline"));
    render(<MemoryRouter initialEntries={["/agent-network"]}><AgentNetwork /></MemoryRouter>);

    expect(await screen.findByText("控制平面不可用")).toBeInTheDocument();
    expect(screen.getByText("控制平面离线或网络不可达。")).toBeInTheDocument();
    expect(screen.queryByText("executor-http")).not.toBeInTheDocument();
  });
});
