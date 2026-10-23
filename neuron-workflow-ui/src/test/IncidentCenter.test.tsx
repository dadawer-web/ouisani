import { render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  listIncidents: vi.fn(),
  listProviderCircuits: vi.fn(),
  acknowledgeIncident: vi.fn(),
  resolveIncident: vi.fn(),
}));

vi.mock("@/lib/incidents", () => ({
  listIncidents: mocks.listIncidents,
  listProviderCircuits: mocks.listProviderCircuits,
  acknowledgeIncident: mocks.acknowledgeIncident,
  resolveIncident: mocks.resolveIncident,
}));

import IncidentCenter from "@/components/IncidentCenter";

describe("IncidentCenter", () => {
  beforeEach(() => {
    mocks.listIncidents.mockReset().mockResolvedValue({
      items: [{
        incidentId: "incident-1",
        incidentKey: "run/run-1/node/node-1/executor-offline",
        type: "NODE_WAITING_RECOVERY",
        severity: "HIGH",
        status: "OPEN",
        organizationId: "org-1",
        runId: "run-1",
        executorId: "executor-1",
        nodeId: "node-1",
        currentAction: "lease:lease-1",
        providerKey: null,
        firstObservedAt: "2026-08-27T08:00:00Z",
        lastObservedAt: "2026-08-27T08:01:00Z",
        evidenceRefs: [],
        recommendedAction: "重新路由或人工恢复",
        acknowledgedBy: null,
        acknowledgedAt: null,
        resolvedAt: null,
        version: 0,
      }],
    });
    mocks.listProviderCircuits.mockReset().mockResolvedValue({ items: [] });
    mocks.acknowledgeIncident.mockResolvedValue({});
    mocks.resolveIncident.mockResolvedValue({});
  });

  it("renders durable impact and allows explicit acknowledgement", async () => {
    render(<MemoryRouter initialEntries={["/incidents"]}><IncidentCenter /></MemoryRouter>);

    expect(await screen.findByTestId("incident-incident-1")).toBeInTheDocument();
    expect(screen.getByText("executor-1")).toBeInTheDocument();
    expect(screen.getByText("重新路由或人工恢复")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "打开 Run" })).toHaveAttribute("href", "/runs/run-1");

    screen.getByRole("button", { name: "确认" }).click();
    await waitFor(() => expect(mocks.acknowledgeIncident).toHaveBeenCalledWith(
      "incident-1", "local-session", "org-1"));
  });

  it("shows an empty backend state without inventing an incident", async () => {
    mocks.listIncidents.mockResolvedValueOnce({ items: [] });
    render(<MemoryRouter><IncidentCenter /></MemoryRouter>);
    expect(await screen.findByText("当前没有匹配 Incident")).toBeInTheDocument();
    expect(screen.queryByText("executor-1")).not.toBeInTheDocument();
  });

  it("shows provider circuit retry facts and manual operator route", async () => {
    mocks.listIncidents.mockResolvedValueOnce({ items: [{
      incidentId: "provider-incident-1",
      incidentKey: "provider/fake/account/model/circuit",
      type: "PROVIDER_CIRCUIT_OPEN",
      severity: "HIGH",
      status: "OPEN",
      organizationId: null,
      runId: null,
      executorId: null,
      nodeId: null,
      currentAction: null,
      providerKey: "fake/account/model",
      firstObservedAt: "2026-08-28T04:00:00Z",
      lastObservedAt: "2026-08-28T04:00:00Z",
      evidenceRefs: [],
      recommendedAction: "等待有限探针",
      acknowledgedBy: null,
      acknowledgedAt: null,
      resolvedAt: null,
      version: 0,
    }] });
    mocks.listProviderCircuits.mockResolvedValueOnce({ items: [{
      provider: "fake",
      accountRef: "account",
      model: "model",
      providerKey: "fake/account/model",
      state: "OPEN",
      retryAt: "2026-08-28T04:00:05Z",
      retryAfterMillis: 5000,
      consecutiveFailures: 1,
      probesInFlight: 0,
      lastFailureCategory: "RATE_LIMITED",
      lastProviderRequestId: "fake-request-1",
      lastReasonCode: "HTTP_429",
      updatedAt: "2026-08-28T04:00:00Z",
    }] });

    render(<MemoryRouter><IncidentCenter /></MemoryRouter>);

    expect(await screen.findByText("Provider 级熔断：不会发送新的 LLM 请求，也不会启动自愈或工具重试。")).toBeInTheDocument();
    expect(screen.getByText(/RATE_LIMITED/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "人工切换 Provider / Executor" })).toHaveAttribute("href", "/agent-network");
  });
});
