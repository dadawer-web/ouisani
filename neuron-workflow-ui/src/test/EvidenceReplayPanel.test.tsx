import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  loadEvidenceReplay: vi.fn(),
  exportEvidence: vi.fn(),
}));

vi.mock("@/lib/evidenceReplay", async () => {
  const actual = await vi.importActual<typeof import("@/lib/evidenceReplay")>("@/lib/evidenceReplay");
  return { ...actual, ...mocks };
});

import EvidenceReplayPanel from "@/components/EvidenceReplayPanel";

const bundle = {
  schemaVersion: "evidence-bundle.v1", organizationId: "org-1", runId: "run-1",
  versions: { missionId: "mission-1", planVersion: 2, organizationVersionId: "org-v1", resourceSpaceId: "space-1", policySetId: "policy-1", policyVersion: 3 },
  timeline: [{ eventId: "event-1", schemaVersion: "1.0", type: "RUN_PROGRESS", sequence: 4, timestamp: "2026-08-28T00:00:00Z", traceId: "trace-1", payloadKind: "run.progress", payloadFields: {} }],
  identityChain: [{ sourceId: "route:route-1", agentProfileId: "profile-1", agentInstanceId: "instance-1", executorId: "executor-1", assignmentLeaseId: "lease-1", delegationId: "delegation-1", policyDecisionId: "policy-decision-1", approvalId: "approval-1" }],
  routes: [], delegations: [], policyDecisions: [], approvals: [], actions: [], executionActions: [], results: [], messages: [], memoryReferences: [], evidence: [],
  artifacts: [{ artifactId: "artifact-1", organizationId: "org-1", runId: "run-1", producerAgentId: "instance-1", producerExecutorId: "executor-1", resourceSpaceId: "space-1", mediaType: "text/x-diff", schemaVersion: "1.0", locationRef: "resource://artifact-1", contentDigest: "sha256:abc", size: 12, createdAt: "2026-08-28T00:00:00Z", inputRefs: [], retentionPolicy: "30-days", status: "VERIFIED", verificationCode: "VERIFIED", digestVerified: true, contentStatus: "STORED_VERIFIED" }],
  gaps: [{ code: "TIMELINE_SEQUENCE_GAP", subject: "event-1", detail: "expected sequence 3" }],
  verification: { timelineComplete: false, referencesComplete: true, artifactDigestsVerified: true, readOnly: true, duplicateEventCount: 1, noGaps: false },
  bundleChecksum: "sha256:bundle",
} as const;

describe("EvidenceReplayPanel", () => {
  beforeEach(() => {
    mocks.loadEvidenceReplay.mockReset().mockResolvedValue(bundle);
    mocks.exportEvidence.mockReset().mockResolvedValue({
      exportId: "export-1", manifestDigest: "sha256:manifest", manifest: {}, files: [],
      scope: "RUN_DEFAULT", privateMemory: "REDACTED",
    });
  });

  it("renders causal facts, explicit gaps and metadata-only artifact preview", async () => {
    render(<EvidenceReplayPanel runId="run-1" organizationId="org-1" />);

    expect(await screen.findByTestId("evidence-replay")).toBeInTheDocument();
    expect(screen.getByText("#4 RUN_PROGRESS")).toBeInTheDocument();
    expect(screen.getByText("TIMELINE_SEQUENCE_GAP · event-1")).toBeInTheDocument();
    expect(screen.getByTestId("replay-artifact-artifact-1")).toHaveTextContent("patch renderer");
    expect(screen.getByText(/正文未在 Replay 页面加载/)).toBeInTheDocument();
    expect(screen.getByText("Bundle checksum：sha256:bundle")).toBeInTheDocument();
  });

  it("creates only the scoped redacted export", async () => {
    render(<EvidenceReplayPanel runId="run-1" organizationId="org-1" />);
    await screen.findByTestId("evidence-replay");
    screen.getByRole("button", { name: "脱敏导出" }).click();

    await waitFor(() => expect(mocks.exportEvidence).toHaveBeenCalledWith(expect.objectContaining({
      runId: "run-1", organizationId: "org-1", scope: "RUN_DEFAULT", includeContent: false,
      idempotencyKey: "evidence-export-run-1",
    })));
    expect(await screen.findByText(/已生成脱敏导出 export-1/)).toBeInTheDocument();
  });
});
