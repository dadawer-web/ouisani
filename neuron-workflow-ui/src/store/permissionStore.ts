import { create } from "zustand";
import { AIOS_WS_URL } from "../config";
import { apiClient, getAuthSession } from "../lib/api";
import { RealtimeClient } from "../lib/realtime";

// ════════════════════════════════════════════════════════════════
//  permissionStore —— 工具权限审批流（Standing Scoped Approvals）
//   连 /api/permission/stream WS：
//   - 入向：后端 ToolPermissionChannel 广播的 ASK 请求
//     { requestId, agentId, toolName, target, description, timestamp }
//   - 出向：用户决策 { type:"permission_response", requestId, decision }
//     decision ∈ "ALLOW_ONCE" | "ALWAYS_TARGET" | "DENY"
//   pending 队列驱动 PermissionApprovalPopup 弹窗；ALWAYS_TARGET 时后端
//   会调 PermissionChecker.grantTargetApproval 记账，后续同 target 不再弹。
//   与 alertsStore 同构：心跳 PING + 断线重连。
// ════════════════════════════════════════════════════════════════

export type ApprovalDecision = "ALLOW_ONCE" | "ALWAYS_TARGET" | "DENY";

export interface PermissionAsk {
  requestId: string;
  agentId: string;
  toolName: string;
  target: string | null;
  description: string;
  actionDigest: string | null;
  workflowId: string | null;
  traceId: string | null;
  timestamp: number;
}

interface PermissionState {
  pending: PermissionAsk[];
  connected: boolean;
  bypassEnabled: boolean;
  modeLoading: boolean;
  connect: () => void;
  disconnect: () => void;
  respond: (requestId: string, decision: ApprovalDecision) => void;
  loadMode: () => Promise<void>;
  setBypassEnabled: (enabled: boolean) => Promise<boolean>;
}

// 单例受控 realtime channel（zustand store 外持有，便于 respond 时发送）
let _realtime: RealtimeClient | null = null;
// Prevent a StrictMode/remount race from opening multiple approval sockets and
// prevent a late duplicate broadcast from re-adding an already resolved ask.
const resolvedRequestIds = new Map<string, number>();
const RESOLVED_REQUEST_TTL_MS = 2 * 60_000;

export const usePermissionStore = create<PermissionState>((set, get) => ({
  pending: [],
  connected: false,
  bypassEnabled: false,
  modeLoading: false,

  connect: () => {
    if (_realtime && !["closed", "auth-failed"].includes(_realtime.getState())) return;

    const realtime = new RealtimeClient({
      baseUrl: AIOS_WS_URL,
      path: "/api/permission/stream",
      getSession: getAuthSession,
      beforeConnect: () => apiClient.ensureSession(),
      onStateChange: (status) => set({ connected: status === "open" }),
      onAuthFailure: () => set({ connected: false }),
      onEvent: (event) => {
        const raw = (event.payload && typeof event.payload === "object")
          ? event.payload as Record<string, unknown>
          : event as unknown as Record<string, unknown>;
        // 后端直接转发 ToolPermissionChannel 的 payload（非 {channel,message} 包装）
        if (!raw.requestId) return;
        const now = Date.now();
        for (const [id, expiresAt] of resolvedRequestIds) {
          if (expiresAt <= now) resolvedRequestIds.delete(id);
        }
        if (resolvedRequestIds.has(String(raw.requestId))) return;
        const ask: PermissionAsk = {
          requestId: String(raw.requestId),
          agentId: String(raw.agentId ?? ""),
          toolName: String(raw.toolName ?? ""),
          target: raw.target ? String(raw.target) : null,
          description: String(raw.description ?? ""),
          actionDigest: raw.actionDigest ? String(raw.actionDigest) : null,
          workflowId: raw.workflowId ? String(raw.workflowId) : null,
          traceId: raw.traceId ? String(raw.traceId) : null,
          timestamp: Number(raw.timestamp ?? Date.now()),
        };
        set((state) => ({
          // 同一 requestId 去重，避免补播导致重复弹窗
          pending: state.pending.some((p) => p.requestId === ask.requestId)
            ? state.pending
            : [...state.pending, ask],
        }));
      },
      onError: (error) => console.warn("[Permission] realtime error", error),
    });
    _realtime = realtime;
    realtime.connect();
  },

  disconnect: () => {
    _realtime?.dispose();
    _realtime = null;
    resolvedRequestIds.clear();
    set({ connected: false, pending: [] });
  },

  loadMode: async () => {
    set({ modeLoading: true });
    try {
      const body = await apiClient.get<{ bypass?: boolean }>("/api/permission/mode");
      set({ bypassEnabled: body.bypass === true });
    } catch {
      // 后端未启动时保持安全的默认视觉状态；连接恢复后由 App 重新加载。
      set({ bypassEnabled: false });
    } finally {
      set({ modeLoading: false });
    }
  },

  setBypassEnabled: async (enabled) => {
    set({ modeLoading: true });
    try {
      const body = await apiClient.request<{ bypass?: boolean }>("/api/permission/mode", {
        method: enabled ? "POST" : "DELETE",
        ...(enabled ? { body: JSON.stringify({ enabled: true }) } : {}),
      });
      const next = body.bypass === true;
      set({ bypassEnabled: next });
      return next === enabled;
    } catch {
      return false;
    } finally {
      set({ modeLoading: false });
    }
  },

  respond: (requestId, decision) => {
    const ask = get().pending.find((p) => p.requestId === requestId);
    if (!ask || resolvedRequestIds.has(requestId)) return;
    if (!_realtime || _realtime.getState() !== "open") {
      console.warn("[Permission] approval response delayed: WebSocket is not connected");
      return;
    }
    try {
      _realtime.send(JSON.stringify({
        type: "permission_response",
        requestId,
        decision,
        actionDigest: ask.actionDigest ?? undefined,
      }));
      resolvedRequestIds.set(requestId, Date.now() + RESOLVED_REQUEST_TTL_MS);
    } catch {
      console.warn("[Permission] failed to send approval response");
      return;
    }
    // Keep the Mission read-model in sync with the popup's optimistic decision.
    // This is intentionally best-effort: the permission WebSocket remains the
    // source of truth for waking the blocked agent loop.
    void apiClient.request<void>(`/api/missions/approvals/${encodeURIComponent(requestId)}/resolve`, {
      method: "POST",
    }).catch(() => undefined);
    // 乐观移除：后端收到后唤醒阻塞的 agent loop；无需等 ack
    set((state) => ({ pending: state.pending.filter((p) => p.requestId !== requestId) }));
  },
}));
