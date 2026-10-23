import { afterEach, describe, expect, it, vi } from "vitest";
import {
  RealtimeClient,
  type RealtimeSocket,
  type RealtimeSocketFactory,
} from "@/lib/realtime";

class FakeSocket implements RealtimeSocket {
  readonly sent: string[] = [];
  readonly url: string;
  readyState = 0;
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: ((event: unknown) => void) | null = null;
  onclose: ((event: { code?: number; reason?: string }) => void) | null = null;

  constructor(url: string) {
    this.url = url;
  }

  open(): void {
    this.readyState = 1;
    this.onopen?.();
  }

  message(payload: unknown): void {
    this.onmessage?.({ data: JSON.stringify(payload) });
  }

  send(data: string): void {
    this.sent.push(data);
  }

  close(code = 1000, reason = "closed"): void {
    if (this.readyState === 3) return;
    this.readyState = 3;
    this.onclose?.({ code, reason });
  }
}

afterEach(() => {
  vi.useRealTimers();
});

describe("RealtimeClient", () => {
  it("authenticates without URL tokens, resumes cursor, deduplicates, scopes, reconnects, and disposes", async () => {
    vi.useFakeTimers();
    const sockets: FakeSocket[] = [];
    const factory: RealtimeSocketFactory = (url) => {
      const socket = new FakeSocket(url);
      sockets.push(socket);
      return socket;
    };
    const received = vi.fn();
    const client = new RealtimeClient({
      baseUrl: "ws://localhost:8080",
      getSession: () => ({ kind: "bearer", accessToken: "memory-only" }),
      heartbeatIntervalMs: 0,
      initialCursor: "cursor-1",
      path: "/api/system/alerts",
      reconnect: { initialDelayMs: 10, maxDelayMs: 20 },
      socketFactory: factory,
    });
    client.subscribe({ organizationId: "org-1", runId: "run-1" }, received);

    client.connect();
    await Promise.resolve();
    expect(sockets).toHaveLength(1);
    expect(sockets[0].url).toBe("ws://localhost:8080/api/system/alerts?cursor=cursor-1");
    expect(sockets[0].url).not.toContain("token=");

    sockets[0].open();
    expect(sockets[0].sent).toEqual([JSON.stringify({ type: "AUTH", accessToken: "memory-only" })]);

    const event = {
      eventId: "event-1",
      executorId: "executor-1",
      organizationId: "org-1",
      payload: { message: "ready" },
      runId: "run-1",
      schemaVersion: 1,
      sequence: 7,
      timestamp: 1_700_000_000_000,
      traceId: "trace-1",
      type: "sys.workflow.ready",
      cursor: "cursor-2",
    };
    sockets[0].message(event);
    sockets[0].message(event);
    sockets[0].message({ ...event, eventId: "event-other", runId: "run-other" });

    expect(received).toHaveBeenCalledOnce();
    expect(client.getCursor()).toBe("cursor-2");

    sockets[0].close(1006, "network");
    vi.advanceTimersByTime(10);
    await Promise.resolve();
    expect(sockets).toHaveLength(2);
    expect(sockets[1].url).toBe("ws://localhost:8080/api/system/alerts?cursor=cursor-2");

    client.dispose();
    sockets[1].close();
    vi.advanceTimersByTime(1000);
    await Promise.resolve();
    expect(sockets).toHaveLength(2);
    expect(client.getState()).toBe("closed");
  });

  it("stops reconnecting after an authentication failure", async () => {
    vi.useFakeTimers();
    const sockets: FakeSocket[] = [];
    const authFailure = vi.fn();
    const client = new RealtimeClient({
      baseUrl: "ws://localhost:8080",
      heartbeatIntervalMs: 0,
      onAuthFailure: authFailure,
      path: "/api/system/alerts",
      reconnect: { initialDelayMs: 10, maxDelayMs: 20 },
      socketFactory: (url) => {
        const socket = new FakeSocket(url);
        sockets.push(socket);
        return socket;
      },
    });

    client.connect();
    await Promise.resolve();
    sockets[0].open();
    sockets[0].message({ status: 401, type: "ERROR" });
    vi.advanceTimersByTime(1000);

    expect(authFailure).toHaveBeenCalledOnce();
    expect(client.getState()).toBe("auth-failed");
    expect(sockets).toHaveLength(1);
  });
});
