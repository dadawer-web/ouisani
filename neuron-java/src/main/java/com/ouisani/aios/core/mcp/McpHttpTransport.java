package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * MCP HTTP/SSE 传输层 — 通过 HTTP POST 发送请求，通过 SSE 接收响应。
 * <p>
 * OS 类比: 网络设备驱动——通过 HTTP 协议与远程 MCP 服务器通信，
 * 类似于内核通过网卡驱动与远程存储通信。
 * <p>
 * MCP 规范的 Streamable HTTP 传输：
 * - 客户端通过 HTTP POST 发送 JSON-RPC 请求
 * - 服务端通过 SSE (Server-Sent Events) 流式返回响应
 * - 支持会话管理（Mcp-Session-Id 头）
 * <p>
 * 同时兼容旧版 SSE 传输：
 * - 客户端先 GET /sse 建立 SSE 连接
 * - 通过 POST /messages 发送请求
 * - 响应通过 SSE 流推送
 */
public class McpHttpTransport implements McpTransport {
    private static final Logger log = LoggerFactory.getLogger(McpHttpTransport.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String HTTP_CONNECTION_TOOL_NAME = "mcp_http_connect";

    private final String serverUrl;
    private final Map<String, String> headers;
    private final HttpClient httpClient;

    private String sessionId; // MCP 会话 ID（由服务端分配）
    private String sseEndpoint; // SSE 事件流端点（旧版 SSE 传输使用）
    private Thread sseThread;
    private volatile boolean running = false;
    private Consumer<String> messageHandler;
    private volatile CanonicalHttpConnectionBoundary canonicalBoundary;

    /**
     * 创建 HTTP 传输层。
     *
     * @param serverUrl MCP 服务器 URL（如 https://api.example.com/mcp）
     * @param headers   额外的 HTTP 头（如 Authorization: Bearer xxx）
     */
    public McpHttpTransport(String serverUrl, Map<String, String> headers) {
        this.serverUrl = serverUrl;
        this.headers = headers != null ? headers : Map.of();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 启动 HTTP/SSE 传输。
     * <p>
     * 尝试 Streamable HTTP 模式（直接 POST 到 serverUrl），
     * 如果服务端返回 SSE 端点，则回退到旧版 SSE 模式。
     */
    public void start(Consumer<String> onMessageReceived) {
        this.messageHandler = onMessageReceived;
        this.running = true;

        // 尝试先建立 SSE 连接（旧版兼容）
        // 如果服务端支持 /sse 端点，则使用旧版 SSE 传输
        trySseConnection();
    }

    /**
     * Starts the HTTP/SSE transport only after an explicit canonical
     * connection claim.  The endpoint itself is never passed to the claim or
     * written to the ledger; callers bind its stable digest into the action.
     */
    public StartResult startGoverned(Consumer<String> onMessageReceived,
                                     CanonicalHttpConnectionContext context) {
        String invalid = validateCanonicalStart(onMessageReceived, context);
        if (invalid != null) return StartResult.rejected(invalid);

        CanonicalHttpConnectionBoundary boundary = canonicalBoundary;
        if (boundary == null) {
            log.warn("[MCP HTTP] reason=canonical_boundary_unavailable operation=start_http");
            return StartResult.rejected("MCP_HTTP_CANONICAL_BOUNDARY_UNAVAILABLE");
        }
        if (!context.governedToken().consume()) {
            log.warn("[MCP HTTP] reason=governance_token_missing_or_reused operation=start_http");
            return StartResult.rejected("MCP_HTTP_GOVERNANCE_TOKEN_REUSED");
        }

        CanonicalHttpConnectionBoundary.ConnectionClaim claim;
        try {
            claim = boundary.claim(context, context.endpointDigest());
        } catch (RuntimeException failure) {
            log.warn("[MCP HTTP] reason=canonical_claim_failed operation=start_http class={}",
                    failure.getClass().getSimpleName());
            return StartResult.rejected("MCP_HTTP_CANONICAL_CLAIM_FAILED");
        }
        if (claim == null) return StartResult.rejected("MCP_HTTP_CANONICAL_CLAIM_INVALID");
        if (claim.replayed()) {
            return running
                    ? StartResult.replayedResult(claim.reasonCode())
                    : StartResult.rejected("MCP_HTTP_REPLAY_CONNECTION_NOT_RUNNING");
        }
        if (!claim.accepted()) return StartResult.rejected(claim.reasonCode());

        this.messageHandler = onMessageReceived;
        this.running = true;
        try {
            trySseConnection();
            boundary.started(claim, context);
            return StartResult.started();
        } catch (RuntimeException failure) {
            running = false;
            safelyInDoubt(boundary, claim, context, "MCP_HTTP_CONNECTION_START_FAILED");
            log.warn("[MCP HTTP] reason=connection_start_failed operation=start_http class={}",
                    failure.getClass().getSimpleName());
            return StartResult.rejected("MCP_HTTP_CONNECTION_START_FAILED");
        }
    }

    /**
     * 尝试建立旧版 SSE 连接。
     * 如果服务端不支持 SSE（返回 404 等），则回退到 Streamable HTTP 模式。
     */
    private void trySseConnection() {
        String sseUrl = serverUrl.endsWith("/") ? serverUrl + "sse" : serverUrl + "/sse";

        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(sseUrl))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "text/event-stream")
                    .GET();

            headers.forEach(reqBuilder::header);

            // 异步发起 SSE 连接
            sseThread = Thread.startVirtualThread(() -> {
                try {
                    log.info("[MCP HTTP] 尝试 SSE 连接");
                    HttpResponse<java.util.stream.Stream<String>> response = httpClient.send(
                            reqBuilder.build(),
                            HttpResponse.BodyHandlers.ofLines()
                    );

                    if (response.statusCode() == 200) {
                        log.info("[MCP HTTP] SSE 连接已建立: endpoint_digest={}", endpointDigest(serverUrl));
                        // 解析 SSE 事件流
                        response.body().forEach(line -> {
                            if (!running) return;
                            if (line.startsWith("data: ")) {
                                String data = line.substring(6).trim();
                                if (!data.isEmpty() && messageHandler != null) {
                                    log.debug("[MCP HTTP] SSE RECV: data_bytes={}", data.length());
                                    messageHandler.accept(data);
                                }
                            } else if (line.startsWith("event: endpoint")) {
                                // 旧版 SSE 传输：服务端告知消息发送端点
                                // 下一行 data 包含端点 URL
                            }
                        });
                    } else {
                        log.debug("[MCP HTTP] SSE 端点不可用 ({})，使用 Streamable HTTP 模式", response.statusCode());
                    }
                } catch (Exception e) {
                    if (running) {
                        log.debug("[MCP HTTP] SSE 连接失败（Streamable HTTP 服务器预期行为）: {}", e.getMessage());
                    }
                }
            });
        } catch (Exception e) {
            log.debug("[MCP HTTP] SSE 设置失败，使用 Streamable HTTP 模式: {}", e.getMessage());
        }
    }

    /**
     * 发送 JSON-RPC 消息。
     * <p>
     * Streamable HTTP 模式：POST 到 serverUrl，响应可能是：
     * 1. 直接返回 JSON（单个响应）
     * 2. 返回 SSE 流（多个事件，如进度通知 + 最终结果）
     * <p>
     * 会话管理：首次请求后，服务端会在响应头中返回 Mcp-Session-Id，
     * 后续请求必须携带此头。
     */
    public synchronized void send(String jsonMessage) throws IOException {
        if (!isValidMcpMessage(jsonMessage)) {
            throw new IOException("MCP message validation failed");
        }
        if (isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP tools/call requires governance context");
        }
        sendTransport(jsonMessage);
    }

    /**
     * The only transport method exposed to the governed tools/call facade.
     * Package visibility prevents legacy callers in other packages from using
     * this path without an explicit governed composition.
     */
    synchronized void sendGoverned(String jsonMessage) throws IOException {
        if (!isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP governed transport requires tools/call");
        }
        sendTransport(jsonMessage);
    }

    /** Package-private control-plane leaf used only by a canonical handshake. */
    synchronized void sendControlGoverned(String jsonMessage) throws IOException {
        if (isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP governed control transport rejects tools/call");
        }
        sendTransport(jsonMessage);
    }

    private synchronized void sendTransport(String jsonMessage) throws IOException {
        if (!running && messageHandler == null) {
            throw new IOException("传输层未启动");
        }

        log.debug("[MCP HTTP] SEND: message_bytes={}", jsonMessage.length());

        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(serverUrl))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonMessage));

            // 注入自定义头（如 Authorization）
            headers.forEach(reqBuilder::header);

            // 注入会话 ID（握手后服务端分配）
            if (sessionId != null && !sessionId.isEmpty()) {
                reqBuilder.header("Mcp-Session-Id", sessionId);
            }

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());

            // 提取会话 ID
            String newSessionId = response.headers().firstValue("Mcp-Session-Id").orElse(null);
            if (newSessionId != null) {
                this.sessionId = newSessionId;
                log.debug("[MCP HTTP] Session ID 已更新");
            }

            String contentType = response.headers().firstValue("Content-Type").orElse("");
            String body = response.body();

            if (response.statusCode() >= 400) {
                log.error("[MCP HTTP] 服务器返回错误: status={}", response.statusCode());
                throw new IOException("MCP HTTP error: " + response.statusCode());
            }

            if (contentType.contains("text/event-stream") && body != null) {
                // SSE 响应：解析事件流
                parseSseResponse(body);
            } else if (contentType.contains("application/json") && body != null && !body.isBlank()) {
                // 直接 JSON 响应
                log.debug("[MCP HTTP] RECV: response_bytes={}", body.length());
                if (messageHandler != null) {
                    messageHandler.accept(body);
                }
            } else if (response.statusCode() == 202) {
                // 已接受，响应将通过 SSE 流异步到达
                log.debug("[MCP HTTP] 请求已接受 (202)，响应将通过 SSE 流异步到达");
            }

        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("MCP HTTP 发送失败: " + e.getMessage(), e);
        }
    }

    /** Package-private boundary used by the governed MCP facade and tests. */
    static boolean isToolCallMessage(String jsonMessage) {
        if (!isValidMcpMessage(jsonMessage)) return false;
        try {
            JsonNode root = MAPPER.readTree(jsonMessage);
            return "tools/call".equals(root.path("method").asText());
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isValidMcpMessage(String jsonMessage) {
        if (jsonMessage == null || jsonMessage.isBlank()) return false;
        try {
            JsonNode root = MAPPER.readTree(jsonMessage);
            return root != null && root.isObject() && root.path("method").isTextual()
                    && !root.path("method").asText().isBlank();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 解析 SSE 格式的响应体。
     */
    private void parseSseResponse(String sseBody) {
        String[] lines = sseBody.split("\n");
        for (String line : lines) {
            if (line.startsWith("data: ")) {
                String data = line.substring(6).trim();
                if (!data.isEmpty() && messageHandler != null) {
                    log.debug("[MCP HTTP] SSE RECV: data_bytes={}", data.length());
                    messageHandler.accept(data);
                }
            }
        }
    }

    /**
     * 关闭传输层。
     */
    public void close() {
        running = false;
        if (sseThread != null) {
            sseThread.interrupt();
        }
        log.info("[MCP HTTP] 传输层已关闭");
    }

    public boolean isRunning() {
        return running;
    }

    /** Installs the request-scoped connection boundary before any network I/O. */
    public void configureCanonicalBoundary(CanonicalHttpConnectionBoundary boundary) {
        this.canonicalBoundary = Objects.requireNonNull(boundary,
                "MCP HTTP canonical boundary must not be null");
    }

    public void clearCanonicalBoundary(CanonicalHttpConnectionBoundary expected) {
        if (expected == null || canonicalBoundary == expected) canonicalBoundary = null;
    }

    /** Stable non-secret fingerprint for the configured endpoint. */
    public static String endpointDigest(String endpoint) {
        Objects.requireNonNull(endpoint, "MCP HTTP endpoint must not be null");
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(endpoint.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    /** Stable action parameters; the raw endpoint is deliberately excluded. */
    public static String endpointParameters(String serverName, String endpointDigest) {
        return "{\"serverName\":\"" + jsonEscape(serverName)
                + "\",\"endpointDigest\":\"" + jsonEscape(endpointDigest) + "\"}";
    }

    private String validateCanonicalStart(Consumer<String> onMessageReceived,
                                          CanonicalHttpConnectionContext context) {
        if (onMessageReceived == null) return "MCP_HTTP_MESSAGE_HANDLER_MISSING";
        if (context == null) return "MCP_HTTP_CANONICAL_CONTEXT_REQUIRED";
        if (!serverName(context.serverName())) {
            return "MCP_HTTP_SERVER_CONTEXT_MISMATCH";
        }
        if (serverUrl == null || serverUrl.isBlank()) {
            return "MCP_HTTP_ENDPOINT_MISSING";
        }
        if (!context.endpointDigest().equals(endpointDigest(serverUrl))) {
            return "MCP_HTTP_ENDPOINT_DIGEST_MISMATCH";
        }
        ActionEnvelope action = context.action();
        if (!context.governedToken().matches(action)) {
            return "MCP_HTTP_GOVERNANCE_TOKEN_MISMATCH";
        }
        if (!HTTP_CONNECTION_TOOL_NAME.equals(action.toolName())) {
            return "MCP_HTTP_TOOL_BINDING_MISMATCH";
        }
        if (!("mcp-http://" + context.serverName()).equals(action.target())) {
            return "MCP_HTTP_TARGET_MISMATCH";
        }
        if (!action.actionDigest().equals(action.recomputeDigest(
                endpointParameters(context.serverName(), context.endpointDigest())))) {
            return "MCP_HTTP_ACTION_DIGEST_MISMATCH";
        }
        if (!context.evidenceContext().matches(action)) {
            return "MCP_HTTP_EVIDENCE_CONTEXT_MISMATCH";
        }
        return null;
    }

    private static boolean serverName(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    }

    private static String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static void safelyInDoubt(CanonicalHttpConnectionBoundary boundary,
                                      CanonicalHttpConnectionBoundary.ConnectionClaim claim,
                                      CanonicalHttpConnectionContext context,
                                      String reasonCode) {
        try {
            boundary.inDoubt(claim, context, reasonCode);
        } catch (RuntimeException ignored) {
            log.warn("[MCP HTTP] reason=canonical_indoubt_record_failed operation=start_http");
        }
    }

    /** 获取当前会话 ID */
    public String getSessionId() {
        return sessionId;
    }

    public interface CanonicalHttpConnectionBoundary {
        ConnectionClaim claim(CanonicalHttpConnectionContext context, String endpointDigest);

        void started(ConnectionClaim claim, CanonicalHttpConnectionContext context);

        void failed(ConnectionClaim claim, CanonicalHttpConnectionContext context,
                    String reasonCode);

        default void inDoubt(ConnectionClaim claim, CanonicalHttpConnectionContext context,
                             String reasonCode) {
            failed(claim, context, reasonCode);
        }

        record ConnectionClaim(boolean accepted, boolean replayed,
                               String reasonCode, Object handle) {
            public ConnectionClaim {
                reasonCode = Objects.requireNonNull(reasonCode,
                        "MCP HTTP claim reason must not be null");
            }

            public static ConnectionClaim accepted(Object handle) {
                return new ConnectionClaim(true, false, "CLAIMED", handle);
            }

            public static ConnectionClaim replayed(Object handle) {
                return new ConnectionClaim(true, true, "ACTION_ALREADY_SETTLED", handle);
            }

            public static ConnectionClaim rejected(String reasonCode) {
                return new ConnectionClaim(false, false, reasonCode, null);
            }
        }
    }

    /** Canonical action/evidence context for one HTTP/SSE connection start. */
    public record CanonicalHttpConnectionContext(
            ActionEnvelope action,
            GovernedExecutionToken governedToken,
            String serverName,
            String eventId,
            String endpointDigest,
            GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext) {
        public CanonicalHttpConnectionContext {
            action = Objects.requireNonNull(action, "MCP HTTP action must not be null");
            governedToken = Objects.requireNonNull(governedToken,
                    "MCP HTTP governance token must not be null");
            serverName = requiredId(serverName, "serverName");
            eventId = requiredId(eventId, "eventId");
            endpointDigest = Objects.requireNonNull(endpointDigest,
                    "MCP HTTP endpoint digest must not be null");
            evidenceContext = Objects.requireNonNull(evidenceContext,
                    "MCP HTTP evidence context must not be null");
        }

        private static String requiredId(String value, String field) {
            if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }

    public record StartResult(boolean accepted, boolean replayed, String reasonCode) {
        public StartResult {
            reasonCode = Objects.requireNonNull(reasonCode,
                    "MCP HTTP start reason must not be null");
        }

        static StartResult started() {
            return new StartResult(true, false, "MCP_HTTP_STARTED");
        }

        static StartResult replayedResult(String reason) {
            return new StartResult(true, true,
                    reason == null ? "ACTION_ALREADY_SETTLED" : reason);
        }

        static StartResult rejected(String reason) {
            return new StartResult(false, false, reason);
        }
    }
}
