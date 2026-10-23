import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  get: vi.fn(),
  request: vi.fn(),
}));

vi.mock("@/lib/api", () => ({
  ApiError: class MockApiError extends Error {
    readonly status: number;

    constructor(status: number, message = "request failed") {
      super(message);
      this.status = status;
    }
  },
  apiClient: {
    get: mocks.get,
    request: mocks.request,
  },
}));

import { useMemoryStore } from "@/store/memoryStore";

describe("governed memory query projection", () => {
  beforeEach(() => {
    mocks.get.mockReset();
    mocks.request.mockReset();
    useMemoryStore.setState({
      agentId: "principal-a",
      organizationId: "org-a",
      memories: [],
      loading: false,
      error: null,
      lastUpdated: null,
      provider: null,
      persistent: false,
      totalRecordCount: 0,
      lastWriteAt: null,
      lastWriteStatus: "NEVER",
      lastWriteError: null,
      storageLocation: null,
      pendingKey: null,
    });
  });

  it("loads the canonical chat classification and preserves governance metadata", async () => {
    mocks.get.mockResolvedValueOnce({
      organizationId: "org-a",
      classification: "chat",
      count: 1,
      totalRecordCount: 1,
      contentProvider: "reference-only-unmounted",
      indexProvider: "index-not-mounted",
      lastWriteAt: "2026-08-28T08:00:00Z",
      lastWriteStatus: "SUCCESS",
      lastWriteError: null,
      memories: [{
        memoryId: "memory-a",
        version: 1,
        organizationId: "org-a",
        scope: "PRIVATE",
        ownerId: "principal-a",
        subjectId: null,
        sourceRefs: ["artifact-a"],
        contentRef: "artifact://memory-a",
        summary: "a governed preference",
        classification: "chat",
        createdByAgentInstanceId: "agent-instance-a",
        createdAt: "2026-08-28T07:59:00Z",
        expiresAt: null,
        status: "CANDIDATE",
        supersedes: null,
        confidence: 0.8,
        indexState: "FAILED",
      }],
    });

    await useMemoryStore.getState().fetchMemories();

    expect(mocks.get).toHaveBeenCalledOnce();
    expect(mocks.get.mock.calls[0][0]).toBe(
      "/api/v1/organizations/org-a/memories?classification=chat",
    );
    expect(mocks.get.mock.calls[0][1]).toMatchObject({
      headers: {
        "X-Organization-Id": "org-a",
        "X-Principal-Id": "principal-a",
      },
    });
    const state = useMemoryStore.getState();
    expect(state.memories[0]).toMatchObject({
      key: "memory-a",
      content: "a governed preference",
      scope: "PRIVATE",
      status: "CANDIDATE",
      sourceRefs: ["artifact-a"],
      indexState: "FAILED",
    });
    expect(state.provider).toBe("reference-only-unmounted / index-not-mounted");
    expect(state.persistent).toBe(true);
    expect(state.lastWriteAt).toBe(Date.parse("2026-08-28T08:00:00Z"));
  });
});
