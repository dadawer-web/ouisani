import { create } from "zustand";
import { AIOS_WS_URL } from "../config";
import { apiClient, getAuthSession } from "../lib/api";
import { RealtimeClient, type EventEnvelope } from "../lib/realtime";

// ════════════════════════════════════════════════════════════════
//  alertsStore —— 后端系统告警流
//   连 /api/system/alerts WS，接收包装格式 {channel, message}，
//   按 channel 映射 severity，提取 title/detail，主界面常驻展示。
//   频道：sys.kernel.panic / emergency_halt / sys.dlq.* / sys.cost.warning
//        / sys.workflow.suspended / sys.workflow.node_resumed
//        / sys.security.* / agent.heartbeat
// ════════════════════════════════════════════════════════════════

export type Severity = "critical" | "warning" | "info";

export interface AlertEntry {
  id: string;
  channel: string;
  severity: Severity;
  timestamp: number;
  title: string;
  detail: string;
}

type AlertPayload = Record<string, unknown>;

interface AlertsState {
  alerts: AlertEntry[];
  connected: boolean;
  unread: number;
  connect: () => void;
  disconnect: () => void;
  markAllRead: () => void;
  dismiss: (id: string) => void;
  clearAll: () => void;
}

const MAX_ALERTS = 200;
const HEARTBEAT_INTERVAL_MS = 30_000;

// ── 频道 → severity 映射 ──
const CRITICAL = new Set(["sys.kernel.panic", "emergency_halt"]);
const WARNING = new Set([
  "sys.dlq.entry_added",
  "sys.cost.warning",
  "sys.workflow.suspended",
  "sys.security.vulnerability_found",
]);

let alertsClient: RealtimeClient | null = null;
let alertsSubscription: (() => void) | null = null;

function severityOf(channel: string): Severity {
  if (CRITICAL.has(channel)) return "critical";
  if (WARNING.has(channel)) return "warning";
  return "info";
}

let _idCounter = 0;
const uid = () => `alt_${++_idCounter}_${Date.now().toString(36)}`;

/** 取对象的字符串字段，容错 */
const str = (v: unknown, d = ""): string =>
  v == null ? d : typeof v === "string" ? v : String(v);

/** 按频道从 message payload 提取 title / detail */
function extract(channel: string, m: AlertPayload): { title: string; detail: string } {
  switch (channel) {
    case "sys.kernel.panic":
      return {
        title: `Kernel Panic · ${m.agentId || "?"}`,
        detail: [m.message, m.stackTrace].filter(Boolean).join("\n"),
      };
    case "emergency_halt":
      return {
        title: `Emergency Halt · ${m.agentId || "?"}`,
        detail: [m.reason, m.stackTrace].filter(Boolean).join("\n"),
      };
    case "sys.dlq.entry_added":
      return {
        title: `DLQ Entry · ${m.agentId || "?"}`,
        detail: `${str(m.message)} [${str(m.errorType)}] retry=${m.retryCount ?? 0}`,
      };
    case "sys.dlq.retry_requested":
      return { title: `DLQ Retry · ${str(m.entryId)}`, detail: `retry #${m.retryCount ?? 0}` };
    case "sys.dlq.dismissed":
      return { title: `DLQ Dismissed · ${str(m.entryId)}`, detail: str(m.reason) };
    case "sys.dlq.resolved":
      return {
        title: `DLQ Resolved · ${str(m.entryId)}`,
        detail: `success=${m.success} · resolvedAt=${m.resolvedAt ?? ""}`,
      };
    case "sys.cost.warning":
      return {
        title: `Cost Warning · ${m.agentId || "?"}`,
        detail: `${m.cost} ≥ ${m.threshold} · ${str(m.message)}`,
      };
    case "sys.workflow.suspended":
      return {
        title: `Workflow Suspended · ${m.nodeId || m.workflowId || "?"}`,
        detail: str(m.reason),
      };
    case "sys.workflow.node_resumed":
      return {
        title: `Node Resumed · ${m.nodeId || "?"}`,
        detail: `workflow=${str(m.workflowId)} · agent=${str(m.agentId)}`,
      };
    case "sys.security.vulnerability_found":
      return {
        title: `Vulnerability · ${str(m.severity).toUpperCase()}`,
        detail: `${str(m.vulnerabilityId)}: ${str(m.description)}`,
      };
    case "sys.security.audit_complete":
      return {
        title: `Audit ${str(m.status)}`,
        detail: `${str(m.auditId)} ${str(m.reportUrl)}`.trim(),
      };
    case "agent.heartbeat":
      return {
        title: `Heartbeat · ${m.agentId || "?"}`,
        detail: `${str(m.status)} · cpu ${m.cpuUsage ?? "?"}% mem ${m.memoryUsage ?? "?"}`,
      };
    default:
      return { title: channel, detail: JSON.stringify(m) ?? "" };
  }
}

export const useAlertsStore = create<AlertsState>((set, get) => ({
  alerts: [],
  connected: false,
  unread: 0,

  connect: () => {
    const currentState = alertsClient?.getState();
    if (get().connected || currentState === "connecting" || currentState === "open" || currentState === "reconnecting") {
      return;
    }

    alertsClient?.dispose();
    alertsClient = new RealtimeClient({
      baseUrl: AIOS_WS_URL,
      path: "/api/system/alerts",
      getSession: getAuthSession,
      beforeConnect: () => apiClient.ensureSession(),
      heartbeatIntervalMs: HEARTBEAT_INTERVAL_MS,
      onAuthFailure: () => set({ connected: false }),
      onError: () => set({ connected: false }),
      onStateChange: (status) => set({ connected: status === "open" }),
      reconnect: { initialDelayMs: 500, maxDelayMs: 15_000 },
    });

    alertsSubscription?.();
    alertsSubscription = alertsClient.subscribe({}, (event: EventEnvelope) => {
      const channel = event.type;
      const payload = event.payload;
      const obj: AlertPayload = payload && typeof payload === "object"
        ? payload as AlertPayload
        : { payload };
      const { title, detail } = extract(channel, obj);
      const entry: AlertEntry = {
        id: event.eventId || uid(),
        channel,
        severity: severityOf(channel),
        timestamp: event.timestamp,
        title,
        detail,
      };

      set((state) => ({
        alerts: [entry, ...state.alerts].slice(0, MAX_ALERTS),
        unread: state.unread + 1,
      }));
    });

    alertsClient.connect();
  },

  disconnect: () => {
    alertsSubscription?.();
    alertsSubscription = null;
    alertsClient?.dispose();
    alertsClient = null;
    set({ connected: false });
  },

  markAllRead: () => set({ unread: 0 }),

  dismiss: (id) =>
    set((state) => ({ alerts: state.alerts.filter((a) => a.id !== id) })),

  clearAll: () => set({ alerts: [], unread: 0 }),
}));
