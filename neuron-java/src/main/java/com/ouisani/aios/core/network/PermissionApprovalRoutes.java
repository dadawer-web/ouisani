package com.ouisani.aios.core.network;

import com.ouisani.aios.core.permission.ToolPermissionChannel;
import com.ouisani.aios.core.permission.ToolPermissionChannel.ApprovalResponse;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.LegacyApprovalAdapter;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 工具权限审批流路由 — 把 {@link ToolPermissionChannel#CHANNEL} 上的 ASK 请求桥接到前端，
 * 并接收前端回填的审批决策。
 * <p>
 * <b>双向通道</b>（一个 WS 端点承担两个方向，借鉴 {@link HitlStateRoutes} 的 onMessage 分发）：
 * <ul>
 *   <li><b>后端 → 前端</b>：onConnect 时 {@link EventBus#subscribe} 订阅
 *       {@link ToolPermissionChannel#CHANNEL}，handler 把 payload 原样 {@code ctx.send} 给该客户端。
 *       此订阅使 {@code subscriberCount > 0}，激活 QueryEngine 的阻塞审批路径；
 *       无订阅时由权限通道 fail-closed 拒绝。</li>
 *   <li><b>前端 → 后端</b>：onMessage 解析 {@code {type:"permission_response", requestId, decision}}
 *       → {@link ToolPermissionChannel#respond} 唤醒阻塞的 CompletableFuture。</li>
 * </ul>
 * <p>
 * <b>生命周期</b>：每个 WS 连接在 onConnect 注册 handler，在 onClose/onError 批量
 * {@link EventBus#unsubscribe} 注销，防止连接断开后 EventBus 继续推送导致 OOM
 * （与 {@link SystemAlertRoutes} 同构）。
 * <p>
 * OS 类比：Linux 的 {@code /dev/hid} — 用户态输入设备，内核把需要人介入的事件上报，
 * 用户态回填输入后内核继续执行。
 */
final class PermissionApprovalRoutes {

    private static final Logger log = LoggerFactory.getLogger(PermissionApprovalRoutes.class);

    /** 已连接的审批流客户端 */
    private static final Set<io.javalin.websocket.WsContext> clients = ConcurrentHashMap.newKeySet();

    /** 每个会话注册的 EventBus handler，断开时注销 */
    private static final Map<String, Consumer<String>> subscriptions = new ConcurrentHashMap<>();

    private PermissionApprovalRoutes() {}

    static void attachTo(Javalin app) {
        attachTo(app, null);
    }

    static void attachTo(Javalin app, LegacyApprovalAdapter approvalAdapter) {
        app.ws("/api/permission/stream", ws -> {
            ws.onConnect(ctx -> {
                if (!AuthManager.instance().verifyWebSocket(ctx)) {
                    log.warn("[PermissionApproval] 未授权连接被拒绝");
                    ctx.session.close();
                    return;
                }

                String sessionId = ctx.sessionId();
                clients.add(ctx);

                // 订阅审批请求通道 —— handler 闭包捕获 ctx，把 payload 转发给该客户端
                Consumer<String> handler = payload -> {
                    if (!ctx.session.isOpen()) return;
                    try {
                        if (approvalAdapter != null) {
                            LegacyApprovalAdapter.RequestResult persistence =
                                    persistApprovalRequest(payload, approvalAdapter);
                            if (!persistence.accepted()) {
                                String requestId = value(com.google.gson.JsonParser.parseString(payload)
                                        .getAsJsonObject(), "requestId");
                                String digest = value(com.google.gson.JsonParser.parseString(payload)
                                        .getAsJsonObject(), "actionDigest");
                                if (requestId != null) {
                                    ToolPermissionChannel.respond(requestId, ApprovalResponse.DENY, digest);
                                }
                                log.warn("[PermissionApproval] reason_code={} requestId={}",
                                        persistence.reasonCode(), safeLogValue(requestId));
                            }
                        }
                        ctx.send(payload);
                    } catch (Exception e) {
                        log.debug("[PermissionApproval] 推送审批请求失败: {}", e.getMessage());
                    }
                };
                EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
                subscriptions.put(sessionId, handler);

                log.info("[PermissionApproval] 客户端已连接并订阅审批流。总数: {}, sessionId: {}",
                        clients.size(), sessionId);
                System.out.printf("  🔒 [PermissionApproval] 客户端已订阅工具审批流。总数: %d%n", clients.size());
            });

            ws.onMessage(ctx -> {
                String msg = ctx.message();
                try {
                    var jsonObj = com.google.gson.JsonParser.parseString(msg).getAsJsonObject();
                    String type = jsonObj.has("type") ? jsonObj.get("type").getAsString() : "";

                    if ("PING".equals(type) || (msg != null && msg.contains("\"PING\""))) {
                        ctx.send("{\"type\":\"PONG\"}");
                        return;
                    }
                    if ("permission_response".equals(type)) {
                        String requestId = jsonObj.get("requestId").getAsString();
                        String decision = null;
                        if (jsonObj.has("decision") && !jsonObj.get("decision").isJsonNull()) {
                            decision = jsonObj.get("decision").getAsString();
                        }
                        String actionDigest = jsonObj.has("actionDigest") && !jsonObj.get("actionDigest").isJsonNull()
                                ? jsonObj.get("actionDigest").getAsString() : null;
                        ApprovalResponse resp = ApprovalResponse.safeValueOf(decision);
                        LegacyApprovalAdapter.DecisionResult persisted = null;
                        if (approvalAdapter != null) {
                            persisted = decidePersistedApproval(approvalAdapter, requestId,
                                    actionDigest, decision, true);
                        }
                        boolean success;
                        if (approvalAdapter == null) {
                            // The old in-memory approval path is only a transport
                            // compatibility channel.  Without the canonical
                            // ApprovalService it can never authorize an action.
                            success = ToolPermissionChannel.respond(requestId,
                                    ApprovalResponse.DENY, actionDigest);
                        } else {
                            // A persistent boundary is authoritative when installed.
                            // Missing/invalid legacy context is an immediate DENY rather
                            // than a fallback to the in-memory allow path.
                            ApprovalResponse safe = persisted != null && persisted.allowed()
                                    ? ApprovalResponse.ALLOW_ONCE : ApprovalResponse.DENY;
                            success = ToolPermissionChannel.respond(requestId, safe, actionDigest);
                        }
                        String reasonCode = persisted == null
                                ? "CANONICAL_APPROVAL_SERVICE_UNAVAILABLE"
                                : persisted.reasonCode();
                        ctx.send("{\"type\":\"permission_response_ack\",\"success\":" + success
                                + ",\"requestId\":\"" + escapeJson(requestId) + "\",\"reasonCode\":\""
                                + escapeJson(reasonCode) + "\"}");
                        log.info("[PermissionApproval] reason_code=APPROVAL_RESPONSE_RECEIVED requestId={}, decision={}, success={}, persistence={}",
                                safeLogValue(requestId), resp, success, reasonCode);
                        return;
                    }
                    ctx.send("{\"type\":\"error\",\"message\":\"Unknown type: " + type + "\"}");
                } catch (Exception e) {
                    log.warn("[PermissionApproval] reason_code=APPROVAL_MESSAGE_INVALID");
                    ctx.send("{\"type\":\"error\",\"message\":\"invalid_permission_response\"}");
                }
            });

            ws.onClose(ctx -> {
                String sessionId = ctx.sessionId();
                clients.remove(ctx);
                unsubscribe(sessionId);
                log.info("[PermissionApproval] 客户端已断开。总数: {}", clients.size());
            });

            ws.onError(ctx -> {
                String sessionId = ctx.sessionId();
                clients.remove(ctx);
                unsubscribe(sessionId);
                log.warn("[PermissionApproval] 错误: {}",
                        ctx.error() != null ? ctx.error().getMessage() : "unknown");
            });
        });

        log.info("[PermissionApproval] 工具权限审批流 WebSocket 已挂载: /api/permission/stream");
        System.out.println("  ✓ [PermissionApproval] 工具权限审批流 WebSocket: /api/permission/stream");
    }

    private static LegacyApprovalAdapter.RequestResult persistApprovalRequest(
            String payload, LegacyApprovalAdapter adapter) {
        try {
            var json = com.google.gson.JsonParser.parseString(payload).getAsJsonObject();
            ApprovalService.RequestCommand command = requestCommand(json);
            return adapter.persist(command);
        } catch (RuntimeException invalid) {
            return new LegacyApprovalAdapter.RequestResult(false, "APPROVAL_CONTEXT_INVALID");
        }
    }

    private static LegacyApprovalAdapter.DecisionResult decidePersistedApproval(
            LegacyApprovalAdapter adapter, String requestId, String actionDigest,
            String response, boolean consumerPresent) {
        try {
            return adapter.decide(new StableId(requestId), actionDigest, response,
                    "APPROVAL_DECISION_FROM_LOCAL_SESSION", consumerPresent);
        } catch (RuntimeException invalid) {
            return new LegacyApprovalAdapter.DecisionResult(false, true,
                    "APPROVAL_CONTEXT_INVALID");
        }
    }

    private static ApprovalService.RequestCommand requestCommand(com.google.gson.JsonObject json) {
        String requestId = value(json, "requestId");
        String decisionId = value(json, "decisionId");
        if (requestId == null || (decisionId != null && !requestId.equals(decisionId))) return null;
        String organizationId = value(json, "organizationId");
        String runId = value(json, "runId");
        String agentInstanceId = value(json, "agentInstanceId");
        String actionId = value(json, "actionId");
        String digest = value(json, "actionDigest");
        String delegationId = value(json, "delegationId");
        String policySetId = value(json, "policySetId");
        String resourceSpaceId = value(json, "resourceSpaceId");
        String ruleId = value(json, "ruleId");
        String capability = value(json, "capability");
        String risk = value(json, "risk");
        String summary = value(json, "parameterSummary");
        if (summary == null) summary = value(json, "description");
        String version = value(json, "policyVersion");
        String ttl = value(json, "ttlSeconds");
        if (organizationId == null || runId == null || agentInstanceId == null || actionId == null
                || digest == null || delegationId == null || policySetId == null
                || resourceSpaceId == null || ruleId == null || capability == null
                || risk == null || summary == null || version == null) {
            return null;
        }
        long policyVersion = Long.parseLong(version);
        long ttlSeconds = ttl == null ? 120L : Long.parseLong(ttl);
        if (ttlSeconds <= 0 || ttlSeconds > 86_400) return null;
        return new ApprovalService.RequestCommand(
                new StableId(requestId), new StableId(organizationId), new StableId(runId),
                new StableId(agentInstanceId), new StableId(actionId), digest,
                sanitizeSummary(summary), RiskLevel.valueOf(risk.trim().toUpperCase()),
                new StableId(delegationId), new PolicySetRef(new StableId(policySetId), policyVersion),
                ruleId, capability, new ResourceSpaceRef(new StableId(resourceSpaceId)),
                java.time.Duration.ofSeconds(ttlSeconds));
    }

    private static String value(com.google.gson.JsonObject json, String field) {
        if (json == null || !json.has(field) || json.get(field).isJsonNull()) return null;
        String value = json.get(field).getAsString();
        return value == null || value.isBlank() ? null : value;
    }

    private static String sanitizeSummary(String value) {
        String summary = value == null ? "" : value.trim();
        summary = summary.replaceAll("(?i)(token|secret|password|api[_-]?key)\\s*[:=]\\s*[^,;\\s]+",
                "$1=<redacted>");
        return summary.length() > 2048 ? summary.substring(0, 2048) : summary;
    }

    private static String escapeJson(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static String safeLogValue(String value) {
        if (value == null || value.isBlank()) return "<blank>";
        return value.replaceAll("[^A-Za-z0-9_.:/-]", "_");
    }

    /** 注销指定会话的 EventBus handler，防止内存泄漏。 */
    private static void unsubscribe(String sessionId) {
        Consumer<String> handler = subscriptions.remove(sessionId);
        if (handler != null) {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
            log.info("[PermissionApproval] 已注销审批流处理器，会话: {}", sessionId);
        }
    }
}
