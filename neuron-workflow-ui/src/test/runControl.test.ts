import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
}));

vi.mock("@/lib/api", async () => {
  const actual = await vi.importActual<typeof import("@/lib/api")>("@/lib/api");
  return { ...actual, apiClient: { get: mocks.get, post: mocks.post } };
});

import {
  controlRun,
  listRunEvents,
  mergeRunEvents,
  nextCursor,
  normalizeRunDetail,
  startRun,
} from "@/lib/runControl";

const run = {
  runId: "run-alpha",
  organizationId: "org-alpha",
  missionId: "mission-alpha",
  planVersion: 1,
  status: "RUNNING",
  submittedAt: "2026-08-23T00:00:00Z",
  updatedAt: "2026-08-23T00:00:01Z",
  resourceSpaceId: "resource-alpha",
  policySetId: "policy-default-deny",
  policyVersion: 1,
  budgetStatus: "UNKNOWN",
  currentActionDigest: null,
  timelineCursor: null,
  nodes: [],
  artifactRefs: [],
  reasonCode: null,
};

describe("runControl", () => {
  beforeEach(() => {
    mocks.get.mockReset();
    mocks.post.mockReset();
  });

  it("normalizes server facts and preserves unknown budget as unknown", () => {
    expect(normalizeRunDetail(run)).toEqual(expect.objectContaining({
      runId: "run-alpha",
      status: "RUNNING",
      budgetStatus: "UNKNOWN",
    }));
  });

  it("deduplicates eventId while retaining cursor recovery", () => {
    const first = { eventId: "event-1", type: "RUN_PROGRESS", sequence: 1, timestamp: 1, schemaVersion: 1, traceId: null, payload: {}, runId: "run-alpha" } as const;
    const duplicate = { ...first, payload: { duplicate: true } };
    const second = { ...first, eventId: "event-2", sequence: 2, timestamp: 2 };
    const merged = mergeRunEvents([first], [duplicate, second]);
    expect(merged).toHaveLength(2);
    expect(merged[0].payload).toEqual({ duplicate: true });
    expect(nextCursor({ items: [second], nextCursor: null, hasMore: false }, "cursor-1")).toBe("cursor-1");
    expect(nextCursor({ items: [{ ...second, cursor: "cursor-2" }], nextCursor: null, hasMore: false })).toBe("cursor-2");
  });

  it("uses one API client and explicit idempotency/scope headers for commands", async () => {
    mocks.post.mockResolvedValueOnce(run).mockResolvedValueOnce({ outcome: "ACCEPTED", reasonCode: "PAUSED", message: "已暂停", run: { ...run, status: "PAUSED" } });
    await startRun({ missionId: "mission-alpha", planVersion: 1, idempotencyKey: "start-1", organizationId: "org-alpha" });
    await controlRun("run-alpha", "org-alpha", "PAUSE", "test", "pause-1");
    expect(mocks.post).toHaveBeenNthCalledWith(1, "/api/v1/missions/mission-alpha/runs", { planVersion: 1 }, { headers: { "Idempotency-Key": "start-1", "X-Organization-Id": "org-alpha" } });
    expect(mocks.post).toHaveBeenNthCalledWith(2, "/api/v1/runs/run-alpha/control", { action: "PAUSE", reason: "test" }, { headers: { "Idempotency-Key": "pause-1", "X-Organization-Id": "org-alpha" } });
  });

  it("requests events with a cursor instead of putting credentials in a URL", async () => {
    mocks.get.mockResolvedValue({ items: [], nextCursor: null, hasMore: false });
    await listRunEvents("run-alpha", "cursor-7");
    expect(mocks.get).toHaveBeenCalledWith("/api/v1/runs/run-alpha/events?cursor=cursor-7");
    expect(mocks.get.mock.calls[0][0]).not.toContain("token=");
  });
});
