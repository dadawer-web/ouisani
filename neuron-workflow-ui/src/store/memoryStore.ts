import { create } from "zustand";
import { ApiError, apiClient } from "../lib/api";

// ════════════════════════════════════════════════════════════════
//  类型定义 — 镜像后端 com.ouisani.aios.core.memory.providers.MemoryRecord
//  端点契约见 MemoryViewerRoutes.java：GET/PATCH/DELETE /api/memory/{agentId}[/{key}]
// ════════════════════════════════════════════════════════════════

export type MemoryDomain = "USER" | "AGENT";
export type MemoryLayer = "L0" | "L1" | "L2" | "L3";
export type MemoryScope = "PRIVATE" | "ROLE" | "ORGANIZATION" | "RUN";
export type MemoryStatus =
  | "CANDIDATE"
  | "ACTIVE"
  | "CONFLICTED"
  | "SUPERSEDED"
  | "EXPIRED"
  | "TOMBSTONED"
  | "TOMBSTONE_INDEX_PENDING";

export interface MemoryRecord {
  key: string;
  content: string;
  source: string;
  timestamp: number;
  confidence: number;
  domain: MemoryDomain;
  layer: MemoryLayer;
  version: number;
  /** Canonical P3-07 fields; absent only for the legacy compatibility projection. */
  memoryId?: string;
  organizationId?: string;
  scope?: MemoryScope;
  ownerId?: string;
  subjectId?: string;
  sourceRefs?: string[];
  contentRef?: string;
  summary?: string;
  classification?: string;
  createdByAgentInstanceId?: string;
  createdAt?: string;
  expiresAt?: string;
  status?: MemoryStatus;
  supersedes?: string;
  indexState?: string;
}

export type MemoryFilter = "ALL" | "USER" | "AGENT";

interface MemoryListResponse {
  agentId?: string;
  organizationId?: string;
  count: number;
  provider: string;
  contentProvider?: string;
  indexProvider?: string;
  persistent: boolean;
  totalRecordCount: number;
  lastWriteAt: number | string | null;
  lastWriteStatus: "SUCCESS" | "FAILED" | "NEVER" | string;
  lastWriteError: string | null;
  storageLocation: string | null;
  memories: MemoryRecord[];
}

interface MemoryPatchResponse {
  ok: boolean;
  record?: MemoryRecord;
}

// ════════════════════════════════════════════════════════════════
//  Store 状态与操作
// ════════════════════════════════════════════════════════════════

const LS_KEY = "aios.memoryViewer.agentId";
const ORG_LS_KEY = "aios.memoryViewer.organizationId";
const DEFAULT_AGENT_ID = "chat";
const DEFAULT_ORGANIZATION_ID = "local";

/** 后端未注入 primary store 时返回 503 — 组件据此渲染特殊提示 */
export const ERR_PRIMARY_STORE_NOT_CONFIGURED = "PRIMARY_STORE_NOT_CONFIGURED";

interface MemoryState {
  agentId: string;
  organizationId: string;
  memories: MemoryRecord[];
  filter: MemoryFilter;
  loading: boolean;
  /** null 表示无错误；ERR_PRIMARY_STORE_NOT_CONFIGURED 为特殊 503 标记；其余为后端 error 字段或网络错误 */
  error: string | null;
  lastUpdated: number | null;
  provider: string | null;
  persistent: boolean;
  totalRecordCount: number;
  lastWriteAt: number | null;
  lastWriteStatus: string;
  lastWriteError: string | null;
  storageLocation: string | null;
  /** 当前正在 PATCH/DELETE 的 key — 用于行级 loading 指示 */
  pendingKey: string | null;

  setAgentId: (id: string) => void;
  setOrganizationId: (id: string) => void;
  setFilter: (f: MemoryFilter) => void;
  fetchMemories: () => Promise<void>;
  updateConfidence: (key: string, confidence: number) => Promise<void>;
  updateDomain: (key: string, domain: MemoryDomain) => Promise<void>;
  updateLayer: (key: string, layer: MemoryLayer) => Promise<void>;
  deleteMemory: (key: string) => Promise<void>;
}

/** 从 localStorage 恢复上次使用的 agentId */
function loadInitialAgentId(): string {
  try {
    return localStorage.getItem(LS_KEY) || DEFAULT_AGENT_ID;
  } catch {
    return DEFAULT_AGENT_ID;
  }
}

/** 通用 PATCH/DELETE 错误解析 — 区分 503 与其他错误 */
function parseError(error: unknown): string {
  if (error instanceof ApiError && error.status === 503) return ERR_PRIMARY_STORE_NOT_CONFIGURED;
  return error instanceof Error ? error.message : "network error";
}

/** 从 localStorage 恢复当前控制平面组织；只保存标识，不保存记忆内容或凭据。 */
function loadInitialOrganizationId(): string {
  try {
    return localStorage.getItem(ORG_LS_KEY) || DEFAULT_ORGANIZATION_ID;
  } catch {
    return DEFAULT_ORGANIZATION_ID;
  }
}

/** 将 canonical MemoryRecord 映射为现有查看器的兼容显示字段。 */
function normalizeMemory(record: MemoryRecord): MemoryRecord {
  if (!record.memoryId) return record;
  const createdAt = record.createdAt ? Date.parse(record.createdAt) : NaN;
  return {
    ...record,
    key: record.memoryId,
    content: record.summary || "",
    source: (record.sourceRefs || []).join(", "),
    timestamp: Number.isFinite(createdAt) ? createdAt : 0,
    domain: "AGENT",
    layer: "L1",
    version: record.version || 1,
  };
}

function normalizeLastWriteAt(value: number | string | null | undefined): number | null {
  if (typeof value === "number") return value || null;
  if (typeof value === "string") {
    const parsed = Date.parse(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

export const useMemoryStore = create<MemoryState>((set, get) => ({
  agentId: loadInitialAgentId(),
  organizationId: loadInitialOrganizationId(),
  memories: [],
  filter: "ALL",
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

  setAgentId: (id) => {
    set({ agentId: id });
    try {
      localStorage.setItem(LS_KEY, id);
    } catch {
      /* localStorage 不可用时静默降级 */
    }
  },

  setOrganizationId: (id) => {
    set({ organizationId: id });
    try {
      localStorage.setItem(ORG_LS_KEY, id);
    } catch {
      /* localStorage 不可用时静默降级 */
    }
  },

  setFilter: (f) => set({ filter: f }),

  fetchMemories: async () => {
    const { agentId, organizationId } = get();
    if (!agentId.trim() || !organizationId.trim()) {
      set({ error: "agentId and organizationId required", memories: [] });
      return;
    }
    set({ loading: true, error: null });
    try {
      let data: MemoryListResponse;
      let canonical = true;
      try {
        data = await apiClient.get<MemoryListResponse>(
          `/api/v1/organizations/${encodeURIComponent(organizationId)}/memories?classification=chat`,
          {
            headers: {
              "X-Organization-Id": organizationId,
              "X-Principal-Id": agentId,
            },
          },
        );
      } catch (error) {
        // 旧后端仅在 canonical 路由不存在时兼容读取；鉴权/作用域错误不得降级绕过。
        if (!(error instanceof ApiError) || error.status !== 404) throw error;
        canonical = false;
        data = await apiClient.get<MemoryListResponse>(
          `/api/memory/${encodeURIComponent(agentId)}`,
        );
      }
      const normalized = (data.memories || []).map(normalizeMemory);
      // 按 timestamp 倒序（最新在前）
      const sorted = [...normalized].sort(
        (a, b) => b.timestamp - a.timestamp
      );
      set({
        memories: sorted,
        loading: false,
        error: null,
        lastUpdated: Date.now(),
        provider: canonical
          ? `${data.contentProvider || "content:unknown"} / ${data.indexProvider || "index:unknown"}`
          : data.provider || "unknown",
        persistent: canonical || Boolean(data.persistent),
        totalRecordCount: data.totalRecordCount ?? data.count ?? sorted.length,
        lastWriteAt: normalizeLastWriteAt(data.lastWriteAt),
        lastWriteStatus: data.lastWriteStatus || "NEVER",
        lastWriteError: data.lastWriteError || null,
        storageLocation: canonical
          ? `organization:${data.organizationId || organizationId}`
          : data.storageLocation || null,
      });
    } catch (e) {
      set({
        loading: false,
        error: parseError(e),
        lastUpdated: Date.now(),
      });
    }
  },

  updateConfidence: async (key, confidence) => {
    const state = get();
    // 乐观更新 + 保存回滚快照
    const snapshot = state.memories;
    const next = state.memories.map((m) =>
      m.key === key ? { ...m, confidence } : m
    );
    set({ memories: next, pendingKey: key, error: null });
    try {
      const data = await apiClient.request<MemoryPatchResponse>(
        `/api/memory/${encodeURIComponent(state.agentId)}/${encodeURIComponent(key)}`,
        {
        method: "PATCH",
        body: JSON.stringify({ confidence }),
        },
      );
      // 用后端返回的最新 record 覆盖（拿到新 version 等）
      if (data.record) {
        set({
          memories: get().memories.map((m) =>
            m.key === key ? { ...data.record! } : m
          ),
          pendingKey: null,
          lastUpdated: Date.now(),
        });
      } else {
        set({ pendingKey: null, lastUpdated: Date.now() });
      }
    } catch (e) {
      set({
        memories: snapshot,
        pendingKey: null,
        error: parseError(e),
      });
    }
  },

  updateDomain: async (key, domain) => {
    const state = get();
    const snapshot = state.memories;
    const next = state.memories.map((m) =>
      m.key === key ? { ...m, domain } : m
    );
    set({ memories: next, pendingKey: key, error: null });
    try {
      const data = await apiClient.request<MemoryPatchResponse>(
        `/api/memory/${encodeURIComponent(state.agentId)}/${encodeURIComponent(key)}`,
        {
        method: "PATCH",
        body: JSON.stringify({ domain }),
        },
      );
      if (data.record) {
        set({
          memories: get().memories.map((m) =>
            m.key === key ? { ...data.record! } : m
          ),
          pendingKey: null,
          lastUpdated: Date.now(),
        });
      } else {
        set({ pendingKey: null, lastUpdated: Date.now() });
      }
    } catch (e) {
      set({
        memories: snapshot,
        pendingKey: null,
        error: parseError(e),
      });
    }
  },

  updateLayer: async (key, layer) => {
    const state = get();
    const snapshot = state.memories;
    const next = state.memories.map((m) =>
      m.key === key ? { ...m, layer } : m
    );
    set({ memories: next, pendingKey: key, error: null });
    try {
      const data = await apiClient.request<MemoryPatchResponse>(
        `/api/memory/${encodeURIComponent(state.agentId)}/${encodeURIComponent(key)}`,
        {
        method: "PATCH",
        body: JSON.stringify({ layer }),
        },
      );
      if (data.record) {
        set({
          memories: get().memories.map((m) =>
            m.key === key ? { ...data.record! } : m
          ),
          pendingKey: null,
          lastUpdated: Date.now(),
        });
      } else {
        set({ pendingKey: null, lastUpdated: Date.now() });
      }
    } catch (e) {
      set({
        memories: snapshot,
        pendingKey: null,
        error: parseError(e),
      });
    }
  },

  deleteMemory: async (key) => {
    const state = get();
    const snapshot = state.memories;
    const next = state.memories.filter((m) => m.key !== key);
    set({ memories: next, pendingKey: key, error: null });
    try {
      await apiClient.request<void>(
        `/api/memory/${encodeURIComponent(state.agentId)}/${encodeURIComponent(key)}`,
        { method: "DELETE" },
      );
      set({ pendingKey: null, lastUpdated: Date.now() });
    } catch (e) {
      set({
        memories: snapshot,
        pendingKey: null,
        error: parseError(e),
      });
    }
  },
}));
