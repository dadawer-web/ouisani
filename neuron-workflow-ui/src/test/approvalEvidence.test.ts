import { describe, expect, it } from "vitest";
import {
  canDecideApproval,
  isApprovalStale,
  normalizeApproval,
  normalizeLineage,
} from "@/lib/approvalEvidence";
import { renderArtifactMetadata } from "@/lib/artifactRenderers";

const approval = normalizeApproval({
  decisionId: "decision-1", organizationId: "org-1", runId: "run-1", agentInstanceId: "instance-1",
  actionId: "action-1", actionDigest: "digest-a", parameterSummary: "path digest only", risk: "HIGH",
  createdAt: "2026-08-23T00:00:00Z", expiresAt: "2099-01-01T00:00:00Z", status: "WAITING",
  delegationId: "delegation-1", policySetId: "policy-1", policyVersion: 1, ruleId: "rule-1",
  capability: "file.write", resourceSpaceId: "space-1", effect: "DENY", stale: false,
});

describe("approvalEvidence", () => {
  it("allows only a current waiting approval and invalidates a changed digest", () => {
    expect(approval).not.toBeNull();
    expect(canDecideApproval(approval!, "digest-a")).toBe(true);
    expect(isApprovalStale(approval!, "digest-b")).toBe(true);
    expect(canDecideApproval(approval!, "digest-b")).toBe(false);
  });

  it("preserves explicit lineage gaps and keeps artifact rendering metadata-only", () => {
    const lineage = normalizeLineage({ organizationId: "org-1", rootArtifactId: "artifact-1", references: ["artifact-missing"], missingReferences: ["artifact-missing"], status: "EVIDENCE_GAP" });
    expect(lineage?.status).toBe("EVIDENCE_GAP");
    const rendered = renderArtifactMetadata({
      artifactId: "artifact-1", organizationId: "org-1", runId: "run-1", producerAgentId: null,
      producerExecutorId: "executor-1", mediaType: "text/x-diff", schemaVersion: "1.0",
      locationRef: "resource://artifact-1", contentDigest: `sha256:${"a".repeat(64)}`, size: 12,
      createdAt: null, inputRefs: [], status: "EVIDENCE_GAP", verificationCode: "MISSING_CONTENT",
    });
    expect(rendered.kind).toBe("patch");
    expect(rendered.fields.map((field) => field.label)).not.toContain("content");
  });
});
