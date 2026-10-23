import { ApiError, type AuthSession } from "./api";

export type RealtimeCursor = string;
export type RealtimeStatus = "idle" | "connecting" | "open" | "reconnecting" | "closed" | "auth-failed";

export interface EventEnvelope<TPayload = unknown> {
  readonly schemaVersion: number;
  readonly eventId: string;
  readonly type: string;
  readonly sequence: number;
  readonly timestamp: number;
  readonly traceId: string | null;
  readonly payload: TPayload;
  readonly cursor?: RealtimeCursor;
  readonly organizationId?: string | null;
  readonly executorId?: string | null;
  readonly agentProfileId?: string | null;
  readonly agentInstanceId?: string | null;
  readonly resourceSpaceId?: string | null;
  readonly missionId?: string | null;
  readonly runId?: string | null;
}

export interface EventScope {
  readonly type?: string;
  readonly organizationId?: string;
  readonly executorId?: string;
  readonly runId?: string;
}

export interface RealtimeSocket {
  readonly readyState: number;
  onopen: (() => void) | null;
  onmessage: ((event: { data: unknown }) => void) | null;
  onerror: ((event: unknown) => void) | null;
  onclose: ((event: { code?: number; reason?: string }) => void) | null;
  send(data: string): void;
  close(code?: number, reason?: string): void;
}

export type RealtimeSocketFactory = (url: string, protocols?: string | string[]) => RealtimeSocket;
export type EventHandler<TPayload = unknown> = (event: EventEnvelope<TPayload>) => void;

export interface RealtimeClientOptions {
  readonly baseUrl: string;
  readonly path: string;
  readonly getSession?: () => AuthSession | null | Promise<AuthSession | null>;
  /** Runs before every connection attempt; used to bootstrap the local cookie session. */
  readonly beforeConnect?: () => void | Promise<void>;
  readonly socketFactory?: RealtimeSocketFactory;
  readonly initialCursor?: RealtimeCursor | null;
  readonly reconnect?: {
    readonly initialDelayMs?: number;
    readonly maxDelayMs?: number;
    readonly maxAttempts?: number;
  };
  readonly heartbeatIntervalMs?: number;
  readonly onEvent?: EventHandler;
  readonly onAuthFailure?: (error: ApiError) => void;
  readonly onError?: (error: unknown) => void;
  readonly onStateChange?: (status: RealtimeStatus) => void;
}

const SOCKET_CONNECTING = 0;
const SOCKET_OPEN = 1;
const AUTH_FAILURE_CLOSE_CODES = new Set([4001, 4003, 4401, 4403]);
const DEFAULT_HEARTBEAT_MS = 30_000;
const DEFAULT_RECONNECT_INITIAL_MS = 500;
const DEFAULT_RECONNECT_MAX_MS = 15_000;
const DEFAULT_MAX_RECONNECT_ATTEMPTS = Number.POSITIVE_INFINITY;

let legacyEventCounter = 0;

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object";
}

function stringValue(value: unknown): string | null {
  return typeof value === "string" && value.length > 0 ? value : null;
}

function numericValue(value: unknown, fallback: number): number {
  return typeof value === "number" && Number.isFinite(value) ? value : fallback;
}

function parsedMessage(value: unknown): unknown {
  if (typeof value !== "string") return value;
  try {
    return JSON.parse(value);
  } catch {
    return value;
  }
}

function eventIdForLegacy(type: string, raw: Record<string, unknown>): string {
  const supplied = stringValue(raw.eventId);
  if (supplied) return supplied;
  const sequence = numericValue(raw.sequence, 0);
  const timestamp = numericValue(raw.timestamp, Date.now());
  legacyEventCounter += 1;
  return `legacy:${type}:${sequence}:${timestamp}:${legacyEventCounter}`;
}

/** Normalize the versioned envelope and the existing EventBus wrapper. */
export function normalizeEventEnvelope(
  value: unknown,
  fallbackCursor: RealtimeCursor | null = null,
): EventEnvelope | null {
  if (!isRecord(value)) return null;
  const type = stringValue(value.type) || stringValue(value.channel);
  if (!type || type === "PONG") return null;

  const payload = Object.prototype.hasOwnProperty.call(value, "payload")
    ? value.payload
    : Object.prototype.hasOwnProperty.call(value, "message")
      ? parsedMessage(value.message)
      : value;
  const cursor = stringValue(value.cursor) || fallbackCursor || undefined;

  return {
    schemaVersion: numericValue(value.schemaVersion, 1),
    eventId: eventIdForLegacy(type, value),
    type,
    sequence: numericValue(value.sequence, 0),
    timestamp: numericValue(value.timestamp, Date.now()),
    traceId: stringValue(value.traceId),
    payload,
    ...(cursor ? { cursor } : {}),
    ...(stringValue(value.organizationId) ? { organizationId: stringValue(value.organizationId) } : {}),
    ...(stringValue(value.executorId) ? { executorId: stringValue(value.executorId) } : {}),
    ...(stringValue(value.agentProfileId) ? { agentProfileId: stringValue(value.agentProfileId) } : {}),
    ...(stringValue(value.agentInstanceId) ? { agentInstanceId: stringValue(value.agentInstanceId) } : {}),
    ...(stringValue(value.resourceSpaceId) ? { resourceSpaceId: stringValue(value.resourceSpaceId) } : {}),
    ...(stringValue(value.missionId) ? { missionId: stringValue(value.missionId) } : {}),
    ...(stringValue(value.runId) ? { runId: stringValue(value.runId) } : {}),
  };
}

function matchesScope(event: EventEnvelope, scope: EventScope): boolean {
  if (scope.type !== undefined && scope.type !== event.type) return false;
  if (scope.organizationId !== undefined && scope.organizationId !== event.organizationId) return false;
  if (scope.executorId !== undefined && scope.executorId !== event.executorId) return false;
  if (scope.runId !== undefined && scope.runId !== event.runId) return false;
  return true;
}

function defaultSocketFactory(url: string, protocols?: string | string[]): RealtimeSocket {
  return new WebSocket(url, protocols) as unknown as RealtimeSocket;
}

export class RealtimeClient {
  private readonly options: RealtimeClientOptions;
  private readonly socketFactory: RealtimeSocketFactory;
  private readonly getSession: () => AuthSession | null | Promise<AuthSession | null>;
  private readonly initialDelayMs: number;
  private readonly maxDelayMs: number;
  private readonly maxAttempts: number;
  private readonly heartbeatIntervalMs: number;
  private readonly seenEventIds = new Set<string>();
  private readonly subscriptions = new Map<number, { scope: EventScope; handler: EventHandler }>();

  private socket: RealtimeSocket | null = null;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private heartbeatTimer: ReturnType<typeof setInterval> | null = null;
  private reconnectAttempt = 0;
  private subscriptionId = 0;
  private connecting = false;
  private disposed = false;
  private authFailed = false;
  private status: RealtimeStatus = "idle";
  private cursor: RealtimeCursor | null;

  constructor(options: RealtimeClientOptions) {
    this.options = options;
    this.socketFactory = options.socketFactory || defaultSocketFactory;
    this.getSession = options.getSession || (() => null);
    this.initialDelayMs = Math.max(0, options.reconnect?.initialDelayMs ?? DEFAULT_RECONNECT_INITIAL_MS);
    this.maxDelayMs = Math.max(this.initialDelayMs, options.reconnect?.maxDelayMs ?? DEFAULT_RECONNECT_MAX_MS);
    this.maxAttempts = options.reconnect?.maxAttempts ?? DEFAULT_MAX_RECONNECT_ATTEMPTS;
    this.heartbeatIntervalMs = Math.max(0, options.heartbeatIntervalMs ?? DEFAULT_HEARTBEAT_MS);
    this.cursor = options.initialCursor ?? null;
  }

  getState(): RealtimeStatus {
    return this.status;
  }

  getCursor(): RealtimeCursor | null {
    return this.cursor;
  }

  get readyState(): number {
    return this.socket?.readyState ?? 3;
  }

  /** Send an application message only while the governed socket is open. */
  send(data: string): void {
    if (this.socket?.readyState !== SOCKET_OPEN || this.disposed) {
      throw new Error("Realtime channel is not open");
    }
    this.socket.send(data);
  }

  subscribe(scope: EventScope, handler: EventHandler): () => void {
    const id = ++this.subscriptionId;
    this.subscriptions.set(id, { scope, handler });
    return () => this.subscriptions.delete(id);
  }

  connect(): void {
    if (this.disposed || this.authFailed || this.connecting) return;
    if (this.socket && (this.socket.readyState === SOCKET_CONNECTING || this.socket.readyState === SOCKET_OPEN)) return;
    this.clearReconnectTimer();
    this.connecting = true;
    void this.open();
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.clearReconnectTimer();
    this.clearHeartbeatTimer();
    const socket = this.socket;
    this.socket = null;
    if (socket && (socket.readyState === SOCKET_CONNECTING || socket.readyState === SOCKET_OPEN)) {
      socket.close(1000, "disposed");
    }
    this.setStatus("closed");
    this.subscriptions.clear();
  }

  private async open(): Promise<void> {
    let session: AuthSession | null;
    try {
      if (this.options.beforeConnect) await this.options.beforeConnect();
      session = await this.getSession();
    } catch (error) {
      this.connecting = false;
      if (error instanceof ApiError && error.isAuthFailure) {
        this.failAuthentication(error);
        return;
      }
      this.options.onError?.(error);
      this.scheduleReconnect();
      return;
    }

    if (this.disposed || this.authFailed) {
      this.connecting = false;
      return;
    }
    if (session?.expiresAt !== undefined && session.expiresAt <= Date.now()) {
      this.connecting = false;
      this.failAuthentication(new ApiError(401, "SESSION_EXPIRED", "会话失效"));
      return;
    }
    if (session?.kind === "bearer" && !session.accessToken) {
      this.connecting = false;
      this.failAuthentication(new ApiError(401, "SESSION_INVALID", "会话失效"));
      return;
    }

    let socket: RealtimeSocket;
    try {
      socket = this.socketFactory(this.buildUrl(), undefined);
    } catch (error) {
      this.connecting = false;
      this.options.onError?.(error);
      return;
    }
    this.socket = socket;
    this.connecting = false;
    this.setStatus(this.reconnectAttempt > 0 ? "reconnecting" : "connecting");

    socket.onopen = () => {
      if (this.socket !== socket || this.disposed) return;
      this.reconnectAttempt = 0;
      this.setStatus("open");
      this.startHeartbeat(socket);
      if (session?.kind === "bearer" && session.accessToken) {
        // First-frame auth avoids putting a credential in the WebSocket URL.
        socket.send(JSON.stringify({ type: "AUTH", accessToken: session.accessToken }));
      }
    };

    socket.onmessage = (message) => this.handleMessage(socket, message.data);
    socket.onerror = (error) => this.options.onError?.(error);
    socket.onclose = (event) => this.handleClose(socket, event);
  }

  private buildUrl(): string {
    const base = this.options.baseUrl.endsWith("/") ? this.options.baseUrl : `${this.options.baseUrl}/`;
    const url = new URL(this.options.path, base);
    if (this.cursor) url.searchParams.set("cursor", this.cursor);
    if (url.searchParams.has("token")) {
      throw new ApiError(400, "URL_TOKEN_FORBIDDEN", "URL token authentication is not supported");
    }
    return url.toString();
  }

  private handleMessage(socket: RealtimeSocket, rawData: unknown): void {
    if (this.socket !== socket || this.disposed) return;
    let raw: unknown = rawData;
    if (typeof rawData === "string") {
      try {
        raw = JSON.parse(rawData);
      } catch {
        this.options.onError?.(new ApiError(502, "INVALID_EVENT", "实时事件格式无效"));
        return;
      }
    }
    if (!isRecord(raw)) return;

    const status = raw.status ?? raw.statusCode ?? (isRecord(raw.payload) ? raw.payload.status : undefined);
    if (status === 401 || status === 403 || status === "401" || status === "403") {
      this.failAuthentication(new ApiError(Number(status), stringValue(raw.code) || "SESSION_INVALID", "会话失效", stringValue(raw.traceId)));
      return;
    }
    if (raw.type === "PONG") return;

    const event = normalizeEventEnvelope(raw, this.cursor);
    if (!event || this.seenEventIds.has(event.eventId)) return;
    this.rememberEventId(event.eventId);
    if (event.cursor) this.cursor = event.cursor;

    this.options.onEvent?.(event);
    for (const { scope, handler } of this.subscriptions.values()) {
      if (matchesScope(event, scope)) handler(event);
    }
  }

  private handleClose(socket: RealtimeSocket, event: { code?: number; reason?: string }): void {
    if (this.socket !== socket) return;
    this.socket = null;
    this.clearHeartbeatTimer();
    if (this.disposed || this.authFailed) return;
    if (AUTH_FAILURE_CLOSE_CODES.has(event.code ?? 0)) {
      this.failAuthentication(new ApiError(event.code === 4003 || event.code === 4403 ? 403 : 401, "SESSION_INVALID", "会话失效"));
      return;
    }
    this.setStatus("reconnecting");
    this.scheduleReconnect();
  }

  private scheduleReconnect(): void {
    if (this.disposed || this.authFailed || this.reconnectTimer || this.reconnectAttempt >= this.maxAttempts) return;
    const delay = Math.min(this.maxDelayMs, this.initialDelayMs * (2 ** this.reconnectAttempt));
    this.reconnectAttempt += 1;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, delay);
  }

  private failAuthentication(error: ApiError): void {
    if (this.authFailed) return;
    this.authFailed = true;
    this.clearReconnectTimer();
    this.clearHeartbeatTimer();
    const socket = this.socket;
    this.socket = null;
    if (socket && (socket.readyState === SOCKET_CONNECTING || socket.readyState === SOCKET_OPEN)) {
      socket.close(4001, "authentication failed");
    }
    this.setStatus("auth-failed");
    this.options.onAuthFailure?.(error);
    this.options.onError?.(error);
  }

  private startHeartbeat(socket: RealtimeSocket): void {
    this.clearHeartbeatTimer();
    if (this.heartbeatIntervalMs <= 0) return;
    this.heartbeatTimer = setInterval(() => {
      if (this.socket === socket && socket.readyState === SOCKET_OPEN) {
        socket.send(JSON.stringify({ type: "PING" }));
      }
    }, this.heartbeatIntervalMs);
  }

  private clearHeartbeatTimer(): void {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private rememberEventId(eventId: string): void {
    this.seenEventIds.add(eventId);
    if (this.seenEventIds.size > 1000) {
      const oldest = this.seenEventIds.values().next().value as string | undefined;
      if (oldest) this.seenEventIds.delete(oldest);
    }
  }

  private setStatus(status: RealtimeStatus): void {
    this.status = status;
    this.options.onStateChange?.(status);
  }
}
