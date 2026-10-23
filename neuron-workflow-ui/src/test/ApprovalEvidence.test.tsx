import { render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  listApprovals: vi.fn(),
  decideApproval: vi.fn(),
  listArtifacts: vi.fn(),
  listEvidence: vi.fn(),
  loadLineage: vi.fn(),
  loadRun: vi.fn(),
}));

vi.mock("@/lib/approvalEvidence", async () => {
  const actual = await vi.importActual<typeof import("@/lib/approvalEvidence")>("@/lib/approvalEvidence");
  return { ...actual, ...mocks };
});
vi.mock("@/lib/runControl", async () => {
  const actual = await vi.importActual<typeof import("@/lib/runControl")>("@/lib/runControl");
  return { ...actual, loadRun: mocks.loadRun };
});

import ApprovalEvidence from "@/components/ApprovalEvidence";

const approval = {
  decisionId: "decision-1", organizationId: "org-1", runId: "run-1", agentInstanceId: "instance-1",
  actionId: "action-1", actionDigest: "digest-a", parameterSummary: "bounded summary", risk: "HIGH",
  createdAt: "2026-08-23T00:00:00Z", expiresAt: "2099-01-01T00:00:00Z", status: "WAITING",
  delegationId: "delegation-1", policySetId: "policy-1", policyVersion: 1, ruleId: "rule-1",
  capability: "file.write", resourceSpaceId: "space-1", effect: "DENY", reason: null,
  humanPrincipal: "local-owner", decidedAt: null, stale: false,
} as const;

function renderApprovals() {
  return render(<MemoryRouter initialEntries={["/runs/run-1/approvals"]}><Routes><Route path="/runs/:runId/approvals" element={<ApprovalEvidence />} /></Routes></MemoryRouter>);
}

describe("ApprovalEvidence", () => {
  beforeEach(() => {
    mocks.listApprovals.mockReset().mockResolvedValue({ items: [approval], nextCursor: null, hasMore: false });
    mocks.decideApproval.mockReset().mockResolvedValue({ ...approval, status: "DENIED", effect: "DENY" });
    mocks.listArtifacts.mockReset().mockResolvedValue({ items: [], nextCursor: null, hasMore: false });
    mocks.listEvidence.mockReset().mockResolvedValue({ items: [], nextCursor: null, hasMore: false });
    mocks.loadLineage.mockReset();
    mocks.loadRun.mockReset().mockResolvedValue({ currentActionDigest: "digest-a" });
  });

  it("shows identity/policy/digest facts and keeps permanent allow unavailable", async () => {
    renderApprovals();
    expect(await screen.findByTestId("approval-decision-1")).toBeInTheDocument();
    expect(screen.getByText("instance-1")).toBeInTheDocument();
    expect(screen.getByText("file.write")).toBeInTheDocument();
    expect(screen.getByText(/永久允许未开放/)).toBeInTheDocument();
  });

  it("sends a scoped deny command and refreshes the server fact", async () => {
    renderApprovals();
    await screen.findByTestId("approval-decision-1");
    screen.getByRole("button", { name: "拒绝" }).click();
    await waitFor(() => expect(mocks.decideApproval).toHaveBeenCalledWith(expect.objectContaining({
      runId: "run-1", organizationId: "org-1", response: "DENY", actionDigest: "digest-a",
    })));
    expect(await screen.findByText("已拒绝；不会产生副作用。")).toBeInTheDocument();
  });

  it("renders explicit Evidence gap instead of fabricating artifact content", async () => {
    render(<MemoryRouter initialEntries={["/runs/run-1/evidence"]}><Routes><Route path="/runs/:runId/evidence" element={<ApprovalEvidence />} /></Routes></MemoryRouter>);
    expect(await screen.findByTestId("evidence-gap-empty")).toHaveTextContent("EVIDENCE_GAP");
  });
});
