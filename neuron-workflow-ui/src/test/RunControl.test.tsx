import { render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  loadRun: vi.fn(),
  loadRunControlState: vi.fn(),
  listRunEvents: vi.fn(),
  listResumeCheckpoints: vi.fn(),
  controlRun: vi.fn(),
  resumeRun: vi.fn(),
  replaceExecutor: vi.fn(),
  loadEvidenceReplay: vi.fn(),
  exportEvidence: vi.fn(),
}));

vi.mock("@/lib/runControl", async () => {
  const actual = await vi.importActual<typeof import("@/lib/runControl")>("@/lib/runControl");
  return { ...actual, ...mocks };
});
vi.mock("@/lib/evidenceReplay", async () => {
  const actual = await vi.importActual<typeof import("@/lib/evidenceReplay")>("@/lib/evidenceReplay");
  return { ...actual, ...mocks };
});

import RunControl from "@/components/RunControl";

const run = {
  runId: "run-alpha", organizationId: "org-alpha", missionId: "mission-alpha", planVersion: 1,
  status: "RUNNING", submittedAt: "2026-08-23T00:00:00Z", updatedAt: "2026-08-23T00:00:01Z",
  resourceSpaceId: "resource-alpha", policySetId: "policy-default-deny", policyVersion: 1,
  budgetStatus: "UNKNOWN", currentActionDigest: null, timelineCursor: null, nodes: [], artifactRefs: [], reasonCode: null,
} as const;

function renderDetail() {
  return render(<MemoryRouter initialEntries={["/runs/run-alpha"]}><Routes><Route path="/runs/:runId" element={<RunControl />} /></Routes></MemoryRouter>);
}

describe("RunControl", () => {
  beforeEach(() => {
    mocks.loadRun.mockReset().mockResolvedValue(run);
    mocks.loadRunControlState.mockReset().mockResolvedValue(run);
    mocks.listRunEvents.mockReset().mockResolvedValue({ items: [], nextCursor: null, hasMore: false });
    mocks.listResumeCheckpoints.mockReset().mockResolvedValue([]);
    mocks.controlRun.mockReset().mockResolvedValue({ outcome: "ACCEPTED", reasonCode: "PAUSED", message: "run paused", run: { ...run, status: "PAUSED" } });
    mocks.resumeRun.mockReset().mockResolvedValue({ outcome: "RESUMED", reasonCode: "CONTINUATION_RUNTIME_REBUILT", operationId: "op-1", actions: [], newAgentInstanceId: "agent-new", newExecutionLeaseId: "lease-new" });
    mocks.replaceExecutor.mockReset().mockResolvedValue({ outcome: "ACCEPTED", reasonCode: "EXECUTOR_REPLACED", message: "replacement recorded", replacementId: "replacement-1", oldAgentInstanceId: "agent-old", oldExecutorId: "executor-old", newAgentInstanceId: "agent-new", newExecutorId: "executor-new", newExecutionLeaseId: "lease-new", newDelegationId: "delegation-new", evidenceId: "evidence-1" });
    mocks.loadEvidenceReplay.mockReset().mockResolvedValue({
      schemaVersion: "evidence-bundle.v1", organizationId: run.organizationId, runId: run.runId,
      versions: { missionId: run.missionId, planVersion: run.planVersion, organizationVersionId: null, resourceSpaceId: run.resourceSpaceId, policySetId: run.policySetId, policyVersion: run.policyVersion },
      timeline: [], identityChain: [], routes: [], delegations: [], policyDecisions: [], approvals: [],
      actions: [], executionActions: [], results: [], messages: [], memoryReferences: [], artifacts: [], evidence: [], gaps: [],
      verification: { timelineComplete: true, referencesComplete: true, artifactDigestsVerified: true, readOnly: true, duplicateEventCount: 0, noGaps: true },
      bundleChecksum: "sha256:test",
    });
    mocks.exportEvidence.mockReset();
  });

  it("renders server facts and unknown budget without a ChatSurface", async () => {
    renderDetail();
    expect(await screen.findByTestId("run-detail")).toBeInTheDocument();
    expect(screen.getByText("run-alpha")).toBeInTheDocument();
    expect(screen.getByText("未知（不等于 0）")).toBeInTheDocument();
    expect(screen.getByTestId("run-nodes-empty")).toHaveTextContent("不会从对话文本推断状态");
    expect(screen.queryByText("Awaiting agent render signal")).not.toBeInTheDocument();
  });

  it("sends PAUSE through the governed control command and updates the status", async () => {
    renderDetail();
    await screen.findByTestId("run-detail");
    screen.getByRole("button", { name: /^暂停$/ }).click();
    await waitFor(() => expect(mocks.controlRun).toHaveBeenCalledWith(
      "run-alpha", "org-alpha", "PAUSE", "CONTROL_CENTER_REQUEST", expect.stringContaining("run-pause-run-alpha-"),
    ));
    expect(await screen.findByText("run paused")).toBeInTheDocument();
  });

  it("offers canonical Resume only with a persisted checkpoint", async () => {
    const paused = { ...run, status: "PAUSED" } as const;
    mocks.loadRun.mockResolvedValue(paused);
    mocks.loadRunControlState.mockResolvedValue(paused);
    mocks.listResumeCheckpoints.mockResolvedValue([{
      checkpointId: "checkpoint-1", nodeId: "node-1", replayability: "READ_ONLY_REUSABLE",
      actionId: null, actionDigest: null, summary: "reusable", createdAt: null,
      checksumVerified: true, schemaSupported: true, status: "REUSABLE",
    }]);
    renderDetail();
    await screen.findByTestId("run-detail");
    screen.getByRole("button", { name: "Resume" }).click();
    await waitFor(() => expect(mocks.resumeRun).toHaveBeenCalledWith(
      "run-alpha", "org-alpha", "checkpoint-1", expect.stringContaining("run-resume-run-alpha-checkpoint-1-"),
    ));
  });
});
