import { AIOS_API_URL } from "../config";

export type AuthSessionKind = "cookie" | "bearer";

/**
 * Authentication is intentionally process-memory only. Cookie sessions are
 * sent through credentials: include; bearer tokens are injected by the
 * caller, never persisted or placed in a URL.
 */
export interface AuthSession {
  readonly kind: AuthSessionKind;
  readonly accessToken?: string;
  readonly expiresAt?: number;
}

export interface ApiErrorPayload {
  readonly code?: string;
  readonly error?: string | ApiErrorPayload;
  readonly message?: string;
  readonly traceId?: string;
  readonly [key: string]: unknown;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly traceId: string | null;
  readonly details: unknown;

  constructor(
    status: number,
    code: string,
    message: string,
    traceId: string | null = null,
    details: unknown = null,
  ) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.traceId = traceId;
    this.details = details;
  }

  get isAuthFailure(): boolean {
    return this.status === 401 || this.status === 403;
  }
}

export type ApiResponseType = "json" | "text" | "blob";

export type ApiRequestInit = RequestInit & {
  responseType?: ApiResponseType;
  timeoutMs?: number;
};

export interface ApiClientOptions {
  readonly baseUrl: string;
  readonly defaultTimeoutMs?: number;
  readonly fetchImpl?: typeof fetch;
  readonly getSession?: () => AuthSession | null | Promise<AuthSession | null>;
  /** Bootstrap a short-lived HttpOnly cookie session before the first request. */
  readonly ensureCookieSession?: boolean;
  readonly onAuthFailure?: (error: ApiError) => void;
}

export interface ApiClient {
  request<T>(path: string, init?: ApiRequestInit): Promise<T>;
  raw(path: string, init?: ApiRequestInit): Promise<Response>;
  ensureSession(): Promise<void>;
  get<T>(path: string, init?: Omit<ApiRequestInit, "method" | "body">): Promise<T>;
  post<T>(path: string, body?: unknown, init?: Omit<ApiRequestInit, "method" | "body">): Promise<T>;
}

const DEFAULT_TIMEOUT_MS = 10_000;

let activeAuthSession: AuthSession | null = null;

/** Set an in-memory session; callers must clear it when the session expires. */
export function setAuthSession(session: AuthSession | null): void {
  activeAuthSession = session ? Object.freeze({ ...session }) : null;
}

export function getAuthSession(): AuthSession | null {
  return activeAuthSession;
}

export function clearAuthSession(): void {
  activeAuthSession = null;
}

function resolveUrl(baseUrl: string, path: string): string {
  const url = new URL(path, baseUrl.endsWith("/") ? baseUrl : `${baseUrl}/`);
  if (url.searchParams.has("token")) {
    throw new ApiError(400, "URL_TOKEN_FORBIDDEN", "URL token authentication is not supported");
  }
  return url.toString();
}

function traceIdFrom(response: Response, payload: ApiErrorPayload | null): string | null {
  return payload?.traceId || response.headers.get("x-trace-id") || response.headers.get("trace-id");
}

async function readErrorPayload(response: Response): Promise<ApiErrorPayload | null> {
  try {
    const body: unknown = await response.json();
    if (!body || typeof body !== "object") return null;
    const record = body as Record<string, unknown>;
    if (record.error && typeof record.error === "object") {
      const nested = record.error as Record<string, unknown>;
      return {
        ...nested,
        ...(nested.details === undefined && record.details !== undefined ? { details: record.details } : {}),
      } as ApiErrorPayload;
    }
    return body as ApiErrorPayload;
  } catch {
    return null;
  }
}

function errorFromResponse(
  response: Response,
  payload: ApiErrorPayload | null,
): ApiError {
  const authFailure = response.status === 401 || response.status === 403;
  const code = payload?.code || (authFailure ? "SESSION_INVALID" : `HTTP_${response.status}`);
  const message = authFailure
    ? "会话失效"
    : payload?.message || (typeof payload?.error === "string" ? payload.error : undefined)
      || response.statusText || `HTTP ${response.status}`;
  return new ApiError(
    response.status,
    code,
    message,
    traceIdFrom(response, payload),
    payload?.details ?? payload,
  );
}

function timeoutSignal(
  callerSignal: AbortSignal | null | undefined,
  timeoutMs: number,
): { signal: AbortSignal; timedOut: () => boolean; cleanup: () => void } {
  const controller = new AbortController();
  let didTimeout = false;
  let timer: ReturnType<typeof setTimeout> | null = setTimeout(() => {
    didTimeout = true;
    controller.abort();
  }, timeoutMs);

  const abortFromCaller = () => controller.abort();
  if (callerSignal?.aborted) {
    abortFromCaller();
  } else {
    callerSignal?.addEventListener("abort", abortFromCaller, { once: true });
  }

  return {
    signal: controller.signal,
    timedOut: () => didTimeout,
    cleanup: () => {
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
      callerSignal?.removeEventListener("abort", abortFromCaller);
    },
  };
}

export function createApiClient(options: ApiClientOptions): ApiClient {
  const fetchImpl = options.fetchImpl || fetch;
  const getSession = options.getSession || (() => null);
  const timeoutMs = options.defaultTimeoutMs ?? DEFAULT_TIMEOUT_MS;
  const ensureCookieSession = options.ensureCookieSession === true;
  let bootstrapPromise: Promise<void> | null = null;

  async function ensureSession(): Promise<void> {
    if (!ensureCookieSession) return;

    const current = await getSession();
    if (current?.expiresAt === undefined || current.expiresAt > Date.now()) {
      if (current) return;
    }
    if (bootstrapPromise) return bootstrapPromise;

    bootstrapPromise = (async () => {
      const url = resolveUrl(options.baseUrl, "/api/auth/session");
      const controlled = timeoutSignal(undefined, timeoutMs);
      try {
        const response = await fetchImpl(url, {
          method: "POST",
          credentials: "include",
          headers: { Accept: "application/json" },
          signal: controlled.signal,
        });
        if (!response.ok) {
          const error = errorFromResponse(response, await readErrorPayload(response));
          if (error.isAuthFailure) options.onAuthFailure?.(error);
          throw error;
        }
        const body = await response.json() as { expiresAt?: unknown };
        const expiresAt = typeof body.expiresAt === "number" ? body.expiresAt : undefined;
        setAuthSession({ kind: "cookie", ...(expiresAt === undefined ? {} : { expiresAt }) });
      } catch (error) {
        if (controlled.timedOut()) throw new ApiError(408, "REQUEST_TIMEOUT", "请求超时");
        throw error;
      } finally {
        controlled.cleanup();
      }
    })().finally(() => {
      bootstrapPromise = null;
    });
    return bootstrapPromise;
  }

  async function fetchResponse(path: string, init: ApiRequestInit = {}): Promise<Response> {
    const requestInit = { ...init };
    const requestTimeoutMs = requestInit.timeoutMs;
    delete requestInit.timeoutMs;
    delete requestInit.responseType;
    const url = resolveUrl(options.baseUrl, path);
    await ensureSession();
    const session = await getSession();

    if (session?.expiresAt !== undefined && session.expiresAt <= Date.now()) {
      const error = new ApiError(401, "SESSION_EXPIRED", "会话失效");
      options.onAuthFailure?.(error);
      throw error;
    }

    const headers = new Headers(requestInit.headers);
    headers.set("Accept", "application/json");
    const body = requestInit.body;
    const isMultipart = typeof FormData !== "undefined" && body instanceof FormData;
    const isBlob = typeof Blob !== "undefined" && body instanceof Blob;
    const isUrlEncoded = typeof URLSearchParams !== "undefined" && body instanceof URLSearchParams;
    if (body !== undefined && !isMultipart && !isBlob && !isUrlEncoded && !headers.has("Content-Type")) {
      headers.set("Content-Type", "application/json");
    }
    if (session?.kind === "bearer") {
      if (!session.accessToken) {
        const error = new ApiError(401, "SESSION_INVALID", "会话失效");
        options.onAuthFailure?.(error);
        throw error;
      }
      headers.set("Authorization", `Bearer ${session.accessToken}`);
    }

    const controlled = timeoutSignal(requestInit.signal, requestTimeoutMs ?? timeoutMs);
    try {
      const response = await fetchImpl(url, {
        ...requestInit,
        credentials: requestInit.credentials ?? "include",
        headers,
        signal: controlled.signal,
      });

      if (!response.ok) {
        const error = errorFromResponse(response, await readErrorPayload(response));
        if (error.isAuthFailure) options.onAuthFailure?.(error);
        throw error;
      }
      return response;
    } catch (error) {
      if (controlled.timedOut()) {
        throw new ApiError(408, "REQUEST_TIMEOUT", "请求超时");
      }
      throw error;
    } finally {
      controlled.cleanup();
    }
  }

  async function request<T>(path: string, init: ApiRequestInit = {}): Promise<T> {
    const response = await fetchResponse(path, init);
    const responseType = init.responseType || "json";
    if (response.status === 204) return undefined as T;
    if (responseType === "text") return await response.text() as T;
    if (responseType === "blob") return await response.blob() as T;
    return await response.json() as T;
  }

  return {
    request,
    raw: fetchResponse,
    ensureSession,
    get: <T>(path: string, init?: Omit<ApiRequestInit, "method" | "body">) =>
      request<T>(path, { ...init, method: "GET" }),
    post: <T>(path: string, body?: unknown, init?: Omit<ApiRequestInit, "method" | "body">) =>
      request<T>(path, {
        ...init,
        body: body === undefined
          ? undefined
          : (typeof FormData !== "undefined" && body instanceof FormData)
            ? body
            : JSON.stringify(body),
        method: "POST",
      }),
  };
}

export const apiClient = createApiClient({
  baseUrl: AIOS_API_URL,
  defaultTimeoutMs: 65_000,
  getSession: getAuthSession,
  ensureCookieSession: true,
  onAuthFailure: clearAuthSession,
});
