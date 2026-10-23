import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  listOrganizations: vi.fn(),
  loadOrganizationWorkspace: vi.fn(),
}));

vi.mock("@/lib/controlCenter", async () => {
  const actual = await vi.importActual<typeof import("@/lib/controlCenter")>("@/lib/controlCenter");
  return {
    ...actual,
    listOrganizations: mocks.listOrganizations,
    loadOrganizationWorkspace: mocks.loadOrganizationWorkspace,
  };
});

import OrganizationWorkspace from "@/components/OrganizationWorkspace";

const organization = { organizationId: "org-alpha", displayName: "Alpha Org", status: "ACTIVE", version: 0 } as const;
const role = { roleId: "role-observer", organizationId: "org-alpha", name: "Observer", description: "Read only", capabilityRequirements: ["cap-observe@1.0"], version: 0 } as const;
const profile = { agentProfileId: "profile-alpha", organizationId: "org-alpha", roleId: "role-observer", displayName: "Alpha Observer", active: true, version: 0 } as const;

describe("OrganizationWorkspace", () => {
  beforeEach(() => {
    mocks.listOrganizations.mockReset().mockResolvedValue([organization]);
    mocks.loadOrganizationWorkspace.mockReset().mockResolvedValue({
      organization,
      roles: [role],
      profiles: [profile],
      assignments: [{
        assignmentId: "assignment-disabled",
        organizationId: "org-alpha",
        agentProfileId: "profile-alpha",
        executorId: "executor-disabled",
        priority: 1,
        validFrom: "2026-08-23T00:00:00Z",
        validUntil: null,
        version: 0,
      }],
      executors: [
        {
          executorId: "executor-disabled",
          adapterType: "http",
          protocolVersion: "1.0",
          status: "DISABLED",
          governanceLevel: "MANAGED",
          capabilities: [{ capabilityId: "cap-observe", name: "observer", schemaVersion: "1.0", operations: ["observe"], governanceLevel: "MANAGED" }],
          observedAt: "2026-08-23T00:00:00Z",
        },
      ],
    });
  });

  it("restores a deep-linked organization and shows disabled assignment impact", async () => {
    render(<MemoryRouter initialEntries={["/organizations/org-alpha"]}><Routes><Route path="/organizations/:organizationId" element={<OrganizationWorkspace />} /></Routes></MemoryRouter>);

    expect(await screen.findByRole("heading", { name: "Alpha Org", level: 2 })).toBeInTheDocument();
    expect(screen.getByTestId("assignment-impact-preview")).toBeInTheDocument();
    expect(screen.getByText(/新 Run 不会选择这些 Executor/)).toBeInTheDocument();
    expect(screen.getByText("不可用于新 Run")).toBeInTheDocument();
  });

  it("explains incompatibility before allowing a new assignment", async () => {
    render(<MemoryRouter initialEntries={["/organizations/org-alpha"]}><Routes><Route path="/organizations/:organizationId" element={<OrganizationWorkspace />} /></Routes></MemoryRouter>);

    await screen.findByRole("heading", { name: "Alpha Org", level: 2 });
    fireEvent.click(screen.getByRole("button", { name: "配置主 / 备用" }));
    fireEvent.change(screen.getByLabelText("AgentProfile"), { target: { value: "profile-alpha" } });
    fireEvent.change(screen.getByLabelText("Executor"), { target: { value: "executor-disabled" } });

    expect(screen.getByTestId("assignment-compatibility")).toHaveTextContent("不兼容");
    expect(screen.getByTestId("assignment-compatibility")).toHaveTextContent("只有 AVAILABLE 可接收新 Assignment");
    expect(screen.getByRole("button", { name: "创建 Assignment" })).toBeDisabled();
  });
});
