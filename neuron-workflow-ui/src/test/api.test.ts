import { describe, expect, it, vi } from "vitest";
import { ApiError, clearAuthSession, createApiClient } from "@/lib/api";

describe("apiClient", () => {
  it("normalizes 401 JSON errors and keeps bearer auth out of the URL", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "SESSION_EXPIRED", message: "expired" }), {
        headers: { "content-type": "application/json", "x-trace-id": "trace-401" },
        status: 401,
      }),
    );
    const onAuthFailure = vi.fn();
    const client = createApiClient({
      baseUrl: "http://localhost:8080",
      fetchImpl: fetchImpl as unknown as typeof fetch,
      getSession: () => ({ kind: "bearer", accessToken: "memory-only", expiresAt: Date.now() + 10_000 }),
      onAuthFailure,
    });

    await expect(client.get("/api/wiki?agentId=agent-1")).rejects.toMatchObject({
      code: "SESSION_EXPIRED",
      message: "会话失效",
      status: 401,
      traceId: "trace-401",
    });
    expect(onAuthFailure).toHaveBeenCalledOnce();

    const [url, init] = fetchImpl.mock.calls[0] as [string, RequestInit];
    expect(url).toBe("http://localhost:8080/api/wiki?agentId=agent-1");
    expect(url).not.toContain("token=");
    expect(new Headers(init.headers).get("Authorization")).toBe("Bearer memory-only");
    expect(init.credentials).toBe("include");
  });

  it("unwraps the structured v1 error envelope for actionable UI reasons", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ error: {
        code: "CAPABILITY_INCOMPATIBLE",
        message: "incompatible",
        retryable: false,
        traceId: "trace-capability",
        details: { missing: ["cap-observe@1.0"] },
      } }), {
        headers: { "content-type": "application/json" },
        status: 422,
      }),
    );
    const client = createApiClient({ baseUrl: "http://localhost:8080", fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.get("/api/v1/organizations/org-alpha/executor-assignments")).rejects.toMatchObject({
      code: "CAPABILITY_INCOMPATIBLE",
      message: "incompatible",
      traceId: "trace-capability",
      details: { missing: ["cap-observe@1.0"] },
    });
  });

  it("rejects URL token paths and honors request timeout", async () => {
    const client = createApiClient({
      baseUrl: "http://localhost:8080",
      defaultTimeoutMs: 5,
      fetchImpl: vi.fn().mockImplementation((_input: RequestInfo | URL, init?: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => reject(new DOMException("Aborted", "AbortError")));
        }),
      ) as unknown as typeof fetch,
    });

    await expect(client.get("/api/wiki?" + "token" + "=forbidden")).rejects.toMatchObject({
      code: "URL_TOKEN_FORBIDDEN",
    });
    await expect(client.get("/api/slow")).rejects.toBeInstanceOf(ApiError);
    await expect(client.get("/api/slow")).rejects.toMatchObject({ code: "REQUEST_TIMEOUT", status: 408 });
  });

  it("bootstraps a short-lived cookie session without exposing its value", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "SESSION_CREATED", expiresAt: Date.now() + 60_000 }), {
        headers: { "content-type": "application/json" },
        status: 201,
      }),
    );
    const client = createApiClient({
      baseUrl: "http://localhost:8080",
      ensureCookieSession: true,
      fetchImpl: fetchImpl as unknown as typeof fetch,
    });

    try {
      await client.ensureSession();
      const [url, init] = fetchImpl.mock.calls[0] as [string, RequestInit];
      expect(url).toBe("http://localhost:8080/api/auth/session");
      expect(init.method).toBe("POST");
      expect(init.credentials).toBe("include");
      expect(new Headers(init.headers).has("Authorization")).toBe(false);
    } finally {
      clearAuthSession();
    }
  });

  it("propagates a caller AbortSignal instead of converting it to a timeout", async () => {
    const controller = new AbortController();
    const fetchImpl = vi.fn().mockImplementation(
      (_input: RequestInfo | URL, init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
        const rejectAbort = () => reject(new DOMException("Aborted", "AbortError"));
        if (init?.signal?.aborted) {
          rejectAbort();
        } else {
          init?.signal?.addEventListener("abort", rejectAbort, { once: true });
        }
      }),
    );
    const client = createApiClient({
      baseUrl: "http://localhost:8080",
      defaultTimeoutMs: 1000,
      fetchImpl: fetchImpl as unknown as typeof fetch,
    });

    const request = client.get("/api/wiki", { signal: controller.signal });
    controller.abort();

    await expect(request).rejects.toMatchObject({ name: "AbortError" });
    expect(fetchImpl).toHaveBeenCalledOnce();
  });
});
