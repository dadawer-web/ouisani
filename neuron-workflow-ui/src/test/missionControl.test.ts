import { describe, expect, it } from "vitest";
import {
  capabilityPreflight,
  createMissionCommandKeys,
  policyCoversResource,
  type MissionContext,
} from "@/lib/missionControl";

const baseContext: MissionContext = {
  organization: { organizationId: "org-alpha", displayName: "Alpha", status: "ACTIVE", version: 0 },
  roles: [{
    roleId: "role-reader",
    organizationId: "org-alpha",
    name: "Reader",
    description: "Read only",
    capabilityRequirements: ["cap-read@1.0"],
    version: 0,
  }],
  profiles: [{
    agentProfileId: "profile-reader",
    organizationId: "org-alpha",
    roleId: "role-reader",
    displayName: "Reader Profile",
    active: true,
    version: 0,
  }],
  assignments: [{
    assignmentId: "assignment-reader",
    organizationId: "org-alpha",
    agentProfileId: "profile-reader",
    executorId: "executor-reader",
    priority: 0,
    validFrom: "2026-01-01T00:00:00.000Z",
    validUntil: "2099-01-01T00:00:00.000Z",
    version: 0,
  }],
  executors: [{
    executorId: "executor-reader",
    adapterType: "builtin-query",
    protocolVersion: "1.0",
    status: "AVAILABLE",
    governanceLevel: "GOVERNED",
    observedAt: "2026-01-01T00:00:00.000Z",
    capabilities: [{
      capabilityId: "cap-read",
      name: "Read",
      schemaVersion: "1.0",
      operations: ["read"],
      governanceLevel: "GOVERNED",
    }],
  }],
  resourceSpaces: [{
    resourceSpaceId: "resource-alpha",
    organizationId: "org-alpha",
    connectorType: "file",
    accessMode: "READ_ONLY",
    retentionPolicy: "run",
    version: 0,
  }],
  policies: [{
    policySetId: "policy-default-deny",
    organizationId: "org-alpha",
    policyVersion: 1,
    resourceSpaceIds: ["resource-alpha"],
    status: "ACTIVE",
  }],
};

describe("missionControl", () => {
  it("finds a compatible candidate without creating an assignment", () => {
    const result = capabilityPreflight(baseContext, Date.parse("2026-08-23T00:00:00.000Z"));

    expect(result.status).toBe("READY");
    expect(result.candidates).toEqual([expect.objectContaining({
      agentProfileId: "profile-reader",
      executorId: "executor-reader",
    })]);
    expect(result.gaps).toEqual([]);
  });

  it("reports a capability gap and expired assignment instead of falling back", () => {
    const unavailable = {
      ...baseContext,
      executors: baseContext.executors.map((executor) => ({ ...executor, status: "OFFLINE" })),
      assignments: baseContext.assignments.map((assignment) => ({
        ...assignment,
        validUntil: "2026-01-02T00:00:00.000Z",
      })),
    };

    const result = capabilityPreflight(unavailable, Date.parse("2026-08-23T00:00:00.000Z"));

    expect(result.status).toBe("BLOCKED");
    expect(result.candidates).toHaveLength(0);
    expect(result.gaps.join(" ")).toMatch(/已过期|OFFLINE/);
  });

  it("requires the selected policy to cover the selected ResourceSpace", () => {
    expect(policyCoversResource(baseContext.policies[0], "resource-alpha")).toBe(true);
    expect(policyCoversResource(baseContext.policies[0], "resource-other")).toBe(false);
  });

  it("creates separate stable command keys for create, publish and confirm", () => {
    const keys = createMissionCommandKeys("mission-alpha");

    expect(new Set(Object.values(keys)).size).toBe(3);
    expect(keys.create).toContain("mission-alpha");
    expect(keys.publish).toContain("mission-alpha");
    expect(keys.confirm).toContain("mission-alpha");
  });
});

