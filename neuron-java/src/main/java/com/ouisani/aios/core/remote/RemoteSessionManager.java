package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.transport.Transport;
import com.ouisani.aios.core.transport.WebSocketTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 远程会话管理器 — 对标 Claude Code 的 RemoteSessionManager。
 * <p>
 * 管理与 CCR (Cloud Code Runtime) 后端的远程会话：
 * - WebSocket 连接管理
 * - 权限桥接（远程权限请求 → 本地审批）
 * - SDK 消息适配
 * - 心跳保活
 * <p>
 * OS 类比：相当于 SSH 客户端 — 本地终端 ↔ 远程 Shell 桥接。
 */
public class RemoteSessionManager {

    private static final Logger log = LoggerFactory.getLogger(RemoteSessionManager.class);

    /** 远程会话配置 */
    public record RemoteSessionConfig(
            String sessionId,
            String wsUrl,
            String accessToken,
            boolean viewerOnly
    ) {}

    /** 远程会话回调 */
    public interface RemoteSessionCallbacks {
        void onMessage(String message);
        void onPermissionRequest(String requestId, String toolName, String input);
        void onPermissionCancelled(String requestId);
        void onConnected();
        void onDisconnected(String reason);
        void onReconnecting();
        void onError(String error);
    }

    /** 权限响应 */
    public record PermissionResponse(
            String requestId,
            boolean allowed,
            String message,
            String updatedInput
    ) {}

    private Transport transport;
    private RemoteSessionConfig config;
    private RemoteSessionCallbacks callbacks;
    private final Map<String, PermissionResponse> pendingPermissions = new ConcurrentHashMap<>();
    private volatile boolean active = false;
    /** Canonical remote sender supplied by the application composition. */
    private volatile CanonicalRemoteMessageSender canonicalSender;

    public RemoteSessionManager() {
    }

    /** Package-private transport seam for deterministic boundary tests. */
    RemoteSessionManager(Transport transport) {
        this.transport = Objects.requireNonNull(transport, "remote transport must not be null");
    }

    /**
     * 初始化远程会话。
     */
    public void init(RemoteSessionConfig config, RemoteSessionCallbacks callbacks) {
        this.config = config;
        this.callbacks = callbacks;

        transport = new WebSocketTransport(config.wsUrl());

        transport.onData(data -> {
            try {
                handleIncomingMessage(data);
            } catch (Exception e) {
                log.error("[RemoteSession] Message handling error: {}", e.getMessage());
            }
        });

        transport.onClose(reason -> {
            if (callbacks != null) callbacks.onDisconnected(reason);
        });

        log.info("[RemoteSession] Initialized for session: {}", config.sessionId());
    }

    /**
     * 连接到远程会话。
     */
    public void connect() {
        active = true;
        transport.connect();
        if (callbacks != null) callbacks.onConnected();
        log.info("[RemoteSession] Connected");
    }

    /**
     * 断开远程会话。
     */
    public void disconnect() {
        active = false;
        transport.close();
        log.info("[RemoteSession] Disconnected");
    }

    /**
     * Legacy raw send is deliberately fail-closed. A string does not carry
     * the canonical identity, Run scope, delegation or event ledger claim
     * required for a remote side effect.
     *
     * @deprecated use {@link #sendMessageGoverned(String, RemoteMessageContext)}
     */
    @Deprecated
    public void sendMessage(String message) {
        log.warn("[RemoteSession] reason=canonical_context_required operation=send_message");
    }

    /**
     * Sends through an application-composed canonical boundary. The sender
     * must persist/authorize the context and claim its durable event ledger
     * before it performs any transport write.
     */
    public SendResult sendMessageGoverned(String message, RemoteMessageContext context) {
        if (message == null || message.isBlank()) {
            return SendResult.rejected("REMOTE_MESSAGE_INVALID");
        }
        if (context == null) {
            log.warn("[RemoteSession] reason=canonical_context_required operation=send_message");
            return SendResult.rejected("REMOTE_CANONICAL_CONTEXT_REQUIRED");
        }
        CanonicalRemoteMessageSender sender = canonicalSender;
        if (sender == null) {
            log.warn("[RemoteSession] reason=canonical_sender_unavailable operation=send_message");
            return SendResult.rejected("REMOTE_CANONICAL_SENDER_UNAVAILABLE");
        }
        try {
            SendResult result = sender.send(message, context);
            return result == null
                    ? SendResult.rejected("REMOTE_CANONICAL_RESULT_INVALID") : result;
        } catch (RuntimeException failure) {
            log.warn("[RemoteSession] reason=canonical_send_failed class={}",
                    failure.getClass().getSimpleName());
            return SendResult.rejected("REMOTE_CANONICAL_SEND_FAILED");
        }
    }

    /**
     * 响应权限请求。
     */
    public void respondToPermission(PermissionResponse response) {
        pendingPermissions.remove(response.requestId());
        String json = permissionResponseJson(response);
        sendMessage(json);
    }

    /**
     * Canonical permission response. The legacy overload remains a no-op
     * compatibility boundary until the caller supplies the full context.
     */
    public SendResult respondToPermission(PermissionResponse response,
                                          RemoteMessageContext context) {
        if (response == null || response.requestId() == null || response.requestId().isBlank()) {
            return SendResult.rejected("REMOTE_PERMISSION_RESPONSE_INVALID");
        }
        pendingPermissions.remove(response.requestId());
        return sendMessageGoverned(permissionResponseJson(response), context);
    }

    private static String permissionResponseJson(PermissionResponse response) {
        if (response == null) return "{\"type\":\"control_response\"}";
        return String.format(
                "{\"type\":\"control_response\",\"request_id\":\"%s\",\"allowed\":%b,\"message\":\"%s\"}",
                jsonEscape(response.requestId()), response.allowed(), jsonEscape(response.message())
        );
    }

    private static String jsonEscape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n");
    }

    /**
     * 处理入站消息。
     */
    private void handleIncomingMessage(String data) {
        if (data.contains("\"type\":\"control_request\"")) {
            // 权限请求
            String requestId = extractField(data, "request_id");
            String toolName = extractField(data, "tool_name");
            if (callbacks != null) {
                callbacks.onPermissionRequest(requestId, toolName, data);
            }
        } else {
            // 普通消息
            if (callbacks != null) {
                callbacks.onMessage(data);
            }
        }
    }

    private String extractField(String json, String field) {
        String key = "\"" + field + "\":\"";
        int start = json.indexOf(key);
        if (start < 0) return "";
        start += key.length();
        int end = json.indexOf("\"", start);
        return end > start ? json.substring(start, end) : "";
    }

    public boolean isActive() { return active; }
    public boolean isConnected() { return transport != null && transport.isConnected(); }

    /** Installs the one canonical sender for this manager's remote writes. */
    public void configureCanonicalSender(CanonicalRemoteMessageSender sender) {
        this.canonicalSender = Objects.requireNonNull(sender,
                "canonical remote sender must not be null");
    }

    public void clearCanonicalSender(CanonicalRemoteMessageSender expected) {
        if (expected == null || this.canonicalSender == expected) {
            this.canonicalSender = null;
        }
    }

    /**
     * Immutable scope passed to the canonical sender. The values are
     * identifiers only; secrets and raw credentials are intentionally not
     * representable here.
     */
    public record RemoteMessageContext(String messageId,
                                       String eventId,
                                       String organizationId,
                                       String runId,
                                       String sourceAgentInstanceId,
                                       String delegationId,
                                       long sequence,
                                       String traceId) {
        public RemoteMessageContext {
            messageId = requiredId(messageId, "messageId");
            eventId = requiredId(eventId, "eventId");
            organizationId = requiredId(organizationId, "organizationId");
            runId = requiredId(runId, "runId");
            sourceAgentInstanceId = requiredId(sourceAgentInstanceId, "sourceAgentInstanceId");
            delegationId = requiredId(delegationId, "delegationId");
            traceId = requiredId(traceId, "traceId");
            if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");
        }

        private static String requiredId(String value, String field) {
            if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }

    @FunctionalInterface
    public interface CanonicalRemoteMessageSender {
        SendResult send(String message, RemoteMessageContext context);
    }

    public record SendResult(boolean accepted, String reasonCode) {
        public SendResult {
            if (reasonCode == null || !reasonCode.matches("[A-Z0-9_:-]{1,128}")) {
                throw new IllegalArgumentException("remote send reason code is invalid");
            }
        }

        static SendResult rejected(String reasonCode) {
            return new SendResult(false, reasonCode);
        }
    }
}
