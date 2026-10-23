import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  loadMissionCatalog: vi.fn(),
  loadMissionContext: vi.fn(),
  loadMissionById: vi.fn(),
  listPlans: vi.fn(),
  createMission: vi.fn(),
  publishPlan: vi.fn(),
  confirmPlan: vi.fn(),
  createMissionCommandKeys: vi.fn(() => ({
    create: "key-create",
    publish: "key-publish",
    confirm: "key-confirm",
  })),
  capabilityPreflight: vi.fn(),
  policyCoversResource: vi.fn(),
  selectedPolicy: vi.fn(),
}));

vi.mock("@/lib/missionControl", () => ({
  ...mocks,
}));

import MissionWizard from "@/components/MissionWizard";

const organization = { organizationId: "org-alpha", displayName: "Alpha Organization", status: "ACTIVE", version: 0 } as const;
const context = {
  organization,
  roles: [{ roleId: "role-reader", organizationId: "org-alpha", name: "Reader", description: "Read", capabilityRequirements: ["cap-read@1.0"], version: 0 }],
  profiles: [{ agentProfileId: "profile-reader", organizationId: "org-alpha", roleId: "role-reader", displayName: "Reader Profile", active: true, version: 0 }],
  assignments: [{ assignmentId: "assignment-reader", organizationId: "org-alpha", agentProfileId: "profile-reader", executorId: "executor-reader", priority: 0, validFrom: "2026-01-01T00:00:00Z", validUntil: "2099-01-01T00:00:00Z", version: 0 }],
  executors: [{ executorId: "executor-reader", adapterType: "builtin-query", protocolVersion: "1.0", status: "AVAILABLE", governanceLevel: "GOVERNED", observedAt: "2026-01-01T00:00:00Z", capabilities: [{ capabilityId: "cap-read", name: "Read", schemaVersion: "1.0", operations: ["read"], governanceLevel: "GOVERNED" }] }],
  resourceSpaces: [{ resourceSpaceId: "resource-alpha", organizationId: "org-alpha", connectorType: "file", accessMode: "READ_ONLY", retentionPolicy: "run", version: 0 }],
  policies: [{ policySetId: "policy-default-deny", organizationId: "org-alpha", policyVersion: 1, resourceSpaceIds: ["resource-alpha"], status: "ACTIVE" }],
} as const;
const preflight = { status: "READY", candidates: [{ agentProfileId: "profile-reader", profileName: "Reader Profile", executorId: "executor-reader", adapterType: "builtin-query", governanceLevel: "GOVERNED" }], gaps: [] } as const;
const draftMission = { missionId: "mission-alpha", organizationId: "org-alpha", resourceSpaceId: "resource-alpha", policySetId: "policy-default-deny", policyVersion: 1, goal: "Read report", status: "DRAFT", version: 0 } as const;
const confirmedMission = { ...draftMission, status: "CONFIRMED" } as const;
const plan = { missionId: "mission-alpha", planVersion: 1, source: "TEMPLATE", nodeIds: ["node-1"], createdAt: null } as const;

function renderWizard(path = "/missions/new") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/missions/new" element={<MissionWizard />} />
        <Route path="/missions/:missionId" element={<MissionWizard />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe("MissionWizard", () => {
  beforeEach(() => {
    mocks.loadMissionCatalog.mockReset().mockResolvedValue({ organizations: [organization] });
    mocks.loadMissionContext.mockReset().mockResolvedValue(context);
    mocks.loadMissionById.mockReset().mockResolvedValue({ mission: confirmedMission, context });
    mocks.listPlans.mockReset().mockResolvedValue([plan]);
    mocks.createMission.mockReset().mockResolvedValue(draftMission);
    mocks.publishPlan.mockReset().mockResolvedValue(draftMission);
    mocks.confirmPlan.mockReset().mockResolvedValue(confirmedMission);
    mocks.createMissionCommandKeys.mockClear();
    mocks.capabilityPreflight.mockReset().mockReturnValue(preflight);
    mocks.policyCoversResource.mockReset().mockReturnValue(true);
    mocks.selectedPolicy.mockReset().mockImplementation((value: typeof context | null, policyId: string) => value?.policies.find((item) => item.policySetId === policyId));
  });

  it("loads the server catalog and blocks progress when required facts are missing", async () => {
    mocks.capabilityPreflight.mockReturnValue({ status: "BLOCKED", candidates: [], gaps: ["没有 ExecutorAssignment"] });
    renderWizard();

    expect(await screen.findByTestId("mission-step-goal")).toBeInTheDocument();
    fireEvent.change(screen.getByRole("textbox", { name: "目标" }), { target: { value: "Read report" } });
    fireEvent.change(screen.getByRole("textbox", { name: "验收条件（每行一项）" }), { target: { value: "report exists" } });
    fireEvent.change(screen.getByRole("textbox", { name: "Artifact contract（每行一项）" }), { target: { value: "application/json report" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-organization");
    fireEvent.change(screen.getByRole("combobox", { name: "Organization" }), { target: { value: "org-alpha" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-resource");
    await waitFor(() => expect(screen.getByRole("combobox", { name: "ResourceSpace" })).not.toBeDisabled());
    fireEvent.change(screen.getByRole("combobox", { name: "ResourceSpace" }), { target: { value: "resource-alpha" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-policy");
    fireEvent.change(screen.getByRole("combobox", { name: /Policy/ }), { target: { value: "policy-default-deny" } });
    fireEvent.click(screen.getByRole("checkbox", { name: /预算未知/ }));
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));

    expect(await screen.findByTestId("capability-gaps")).toHaveTextContent("没有 ExecutorAssignment");
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    expect(screen.getByText("能力预检存在阻塞，不能确认 Plan。")).toBeInTheDocument();
    expect(mocks.createMission).not.toHaveBeenCalled();
  });

  it("creates and confirms a fixed PlanVersion through idempotent commands", async () => {
    renderWizard();

    await screen.findByTestId("mission-step-goal");
    fireEvent.change(screen.getByRole("textbox", { name: /Mission ID/ }), { target: { value: "mission-alpha" } });
    fireEvent.change(screen.getByRole("textbox", { name: "目标" }), { target: { value: "Read report" } });
    fireEvent.change(screen.getByRole("textbox", { name: "验收条件（每行一项）" }), { target: { value: "report exists" } });
    fireEvent.change(screen.getByRole("textbox", { name: "Artifact contract（每行一项）" }), { target: { value: "application/json report" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-organization");
    fireEvent.change(screen.getByRole("combobox", { name: "Organization" }), { target: { value: "org-alpha" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-resource");
    await waitFor(() => expect(screen.getByRole("combobox", { name: "ResourceSpace" })).not.toBeDisabled());
    fireEvent.change(screen.getByRole("combobox", { name: "ResourceSpace" }), { target: { value: "resource-alpha" } });
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    await screen.findByTestId("mission-step-policy");
    fireEvent.change(screen.getByRole("combobox", { name: /Policy/ }), { target: { value: "policy-default-deny" } });
    fireEvent.click(screen.getByRole("checkbox", { name: /预算未知/ }));
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    expect(await screen.findByTestId("capability-candidates")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "下一步" }));
    fireEvent.click(screen.getByTestId("confirm-mission"));

    await waitFor(() => expect(mocks.createMission).toHaveBeenCalledWith(expect.objectContaining({
      missionId: "mission-alpha",
      policySetId: "policy-default-deny",
      idempotencyKey: "key-create",
    })));
    expect(mocks.publishPlan).toHaveBeenCalledWith(expect.objectContaining({ planVersion: 1, idempotencyKey: "key-publish" }));
    expect(mocks.confirmPlan).toHaveBeenCalledWith("mission-alpha", 1, "key-confirm");
    // Confirmation navigates to the durable Mission deep link. The success
    // banner is intentionally transient; assert the persisted read-only state
    // instead of depending on the pre-navigation notice.
    await waitFor(() => expect(screen.getByText("Plan 已确认")).toBeInTheDocument(), { timeout: 5000 });
    expect(screen.getByTestId("plan-preview")).toHaveTextContent("PlanVersion1");
    expect(screen.getByText("服务器已确认此 PlanVersion；本页不会提供覆盖按钮。")).toBeInTheDocument();
  });

  it("restores a confirmed Mission as read-only from a deep link", async () => {
    renderWizard("/missions/mission-alpha");

    expect(await screen.findByText("Plan 已确认")).toBeInTheDocument();
    expect(screen.getByTestId("plan-preview")).toHaveTextContent("PlanVersion1");
    expect(screen.getByTestId("confirm-mission")).toBeDisabled();
  });
});
