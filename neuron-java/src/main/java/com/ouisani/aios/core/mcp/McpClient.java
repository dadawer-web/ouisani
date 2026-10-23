package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * MCP 客户端 — 管理与 MCP 服务器子进程的完整生命周期。
 * <p>
 * OS 类比: 用户态程序通过系统调用与内核通信——客户端负责组装请求、
 * 匹配响应、超时管理，是传输层之上的状态管理层。
 * <p>
 * 连接流程遵循 MCP 规范：
 * 1. 启动传输层（stdio/HTTP）
 * 2. 发送 {@code initialize} 请求，交换 clientInfo/capabilities/protocolVersion
 * 3. 发送 {@code notifications/initialized} 通知，完成握手
 * 4. 进入正常通信阶段
 */
public class McpClient {
    private static final Logger log = LoggerFactory.getLogger(McpClient.class);
    private static final ObjectMapper mapper = new ObjectMapper();

    /** MCP 协议版本 */
    private static final String PROTOCOL_VERSION = "2024-11-05";

    /** 默认生命周期策略 */
    private static final SessionLifecycle DEFAULT_LIFECYCLE = SessionLifecycle.KEEP_ALIVE;

    private final String serverName;
    private final McpTransport transport;
    // 记录正在等待响应的请求 ID -> Future 的映射
    private final ConcurrentHashMap<String, CompletableFuture<McpResponse>> pendingRequests = new ConcurrentHashMap<>();

    /** 握手后服务端声明的能力 */
    private JsonNode serverCapabilities;
    /** 握手后服务端声明的协议版本 */
    private String negotiatedProtocolVersion;
    /** 会话生命周期策略 — 控制连接保活行为 */
    private SessionLifecycle lifecycle = DEFAULT_LIFECYCLE;
    /** Non-secret cache scope assigned only by the governed session factory. */
    private String sessionRegistryKey;

    /**
     * 创建使用 Stdio 传输的 MCP 客户端。
     */
    public McpClient(String serverName) {
        this.serverName = serverName;
        this.transport = new McpStdioTransport();
    }

    /**
     * 创建使用指定传输层的 MCP 客户端。
     *
     * @param serverName 服务器名称
     * @param transport  传输层实例（Stdio / HTTP）
     */
    public McpClient(String serverName, McpTransport transport) {
        this.serverName = serverName;
        this.transport = transport;
    }

    /** Stable server binding used by governed caller composition. */
    public String serverName() {
        return serverName;
    }

    /**
     * 连接到 Stdio 类型的 MCP 服务器。
     */
    public void connect(List<String> command) throws IOException {
        throw governanceRequired("MCP_STDIO_GOVERNANCE_CONTEXT_REQUIRED");
    }

    /**
     * Canonical stdio connection entry.  The legacy {@link #connect(List)}
     * overload remains source-compatible but the transport rejects it before
     * a child process can be created.
     */
    public void connectGoverned(List<String> command,
                                McpStdioTransport.CanonicalProcessStartContext context)
            throws IOException {
        log.info("[MCP Client] 正在通过 canonical Stdio 边界连接服务器 '{}'", serverName);
        if (!(transport instanceof McpStdioTransport stdio)) {
            throw new IOException("MCP_STDIO_TRANSPORT_REQUIRED");
        }
        if (context == null || !serverName.equals(context.serverName())) {
            throw new IOException("MCP_STDIO_SERVER_CONTEXT_MISMATCH");
        }
        McpStdioTransport.StartResult result = stdio.startGoverned(
                command, this::handleIncomingMessage, context);
        if (!result.accepted()) throw new IOException(result.reasonCode());
        if (result.replayed()) {
            if (stdio.isRunning()) return;
            throw new IOException("MCP_STDIO_REPLAY_PROCESS_NOT_RUNNING");
        }

        // ── MCP 规范握手流程 ──
        try {
            performHandshakeGoverned(context);
            log.info("[MCP Client] 服务器 '{}' 已通过 canonical Stdio 初始化，Protocol={}",
                    serverName, negotiatedProtocolVersion);
        } catch (Exception e) {
            log.error("[MCP Client] 服务器 '{}' canonical Stdio 握手失败: {}",
                    serverName, e.getClass().getSimpleName());
            transport.close();
            throw new IOException("MCP_STDIO_HANDSHAKE_FAILED", e);
        }
    }

    /**
     * 连接到 HTTP/SSE 类型的 MCP 服务器。
     */
    public void connectHttp() throws IOException {
        throw governanceRequired("MCP_HTTP_GOVERNANCE_CONTEXT_REQUIRED");
    }

    /**
     * Canonical HTTP/SSE connection entry.  The transport claims the
     * connection before scheduling any network I/O; the legacy
     * {@link #connectHttp()} overload remains source-compatible but cannot
     * start a remote session.
     */
    public void connectHttpGoverned(
            McpHttpTransport.CanonicalHttpConnectionContext context) throws IOException {
        log.info("[MCP Client] 正在通过 canonical HTTP 边界连接服务器 '{}'", serverName);
        if (!(transport instanceof McpHttpTransport http)) {
            throw new IOException("MCP_HTTP_TRANSPORT_REQUIRED");
        }
        if (context == null || !serverName.equals(context.serverName())) {
            throw new IOException("MCP_HTTP_SERVER_CONTEXT_MISMATCH");
        }
        McpHttpTransport.StartResult result = http.startGoverned(
                this::handleIncomingMessage, context);
        if (!result.accepted()) throw new IOException(result.reasonCode());
        if (result.replayed()) {
            if (http.isRunning()) return;
            throw new IOException("MCP_HTTP_REPLAY_CONNECTION_NOT_RUNNING");
        }

        try {
            performHandshakeGoverned(context.action(), context.evidenceContext(), context.serverName());
            log.info("[MCP Client] 服务器 '{}' 已通过 canonical HTTP 初始化，Protocol={}",
                    serverName, negotiatedProtocolVersion);
        } catch (Exception failure) {
            log.error("[MCP Client] 服务器 '{}' canonical HTTP 握手失败: {}",
                    serverName, failure.getClass().getSimpleName());
            http.close();
            throw new IOException("MCP_HTTP_HANDSHAKE_FAILED", failure);
        }
    }

    /**
     * MCP 握手协议：发送 initialize 请求 + notifications/initialized 通知。
     * <p>
     * 遵循 MCP 规范 2024-11-05：
     * 1. 客户端发送 initialize 请求，包含 clientInfo、capabilities、protocolVersion
     * 2. 服务端响应其 capabilities 和 protocolVersion
     * 3. 客户端发送 notifications/initialized 通知，握手完成
     */
    private void performHandshakeGoverned(McpStdioTransport.CanonicalProcessStartContext context) {
        if (context == null || !serverName.equals(context.serverName())
                || !context.evidenceContext().matches(context.action())) {
            throw new IllegalArgumentException("MCP_HANDSHAKE_CANONICAL_CONTEXT_INVALID");
        }
        performHandshakeGoverned(context.action(), context.evidenceContext(), context.serverName());
    }

    private void performHandshakeGoverned(
            ActionEnvelope action,
            GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext,
            String expectedServerName) {
        if (action == null || evidenceContext == null
                || !serverName.equals(expectedServerName)
                || !evidenceContext.matches(action)) {
            throw new IllegalArgumentException("MCP_HANDSHAKE_CANONICAL_CONTEXT_INVALID");
        }
        // 构建 initialize 请求参数
        ObjectNode initParams = mapper.createObjectNode();
        initParams.put("protocolVersion", PROTOCOL_VERSION);

        ObjectNode clientInfo = mapper.createObjectNode();
        clientInfo.put("name", "aios-mcp-client");
        clientInfo.put("version", "1.0.0");
        initParams.set("clientInfo", clientInfo);

        ObjectNode capabilities = mapper.createObjectNode();
        // 声明客户端支持的能力
        capabilities.putObject("roots"); // 支持 roots/list
        capabilities.putObject("sampling"); // 支持 sampling/createMessage
        initParams.set("capabilities", capabilities);

        // 发送 initialize 请求（超时 10 秒）
        JsonNode initResult = requestInternal("initialize", initParams, 10_000);

        // 解析服务端能力
        if (initResult != null) {
            this.serverCapabilities = initResult.path("capabilities");
            this.negotiatedProtocolVersion = initResult.path("protocolVersion").asText(PROTOCOL_VERSION);
            JsonNode serverInfo = initResult.path("serverInfo");
            String remoteServerName = serverInfo.path("name").asText("unknown");
            String serverVersion = serverInfo.path("version").asText("unknown");
            log.info("[MCP Client] 服务器信息: name={}, version={}, protocol={}, capabilities={}",
                    remoteServerName, serverVersion, negotiatedProtocolVersion,
                    serverCapabilities != null && !serverCapabilities.isMissingNode() ? serverCapabilities.fieldNames().hasNext() : "none");
        }

        // 发送 initialized 通知（无 id，不需要响应）
        try {
            McpNotification notification = new McpNotification("notifications/initialized", null);
            sendRequest(mapper.writeValueAsString(notification));
            log.debug("[MCP Client] 已发送 notifications/initialized 到服务器 '{}'", expectedServerName);
        } catch (IOException e) {
            log.warn("[MCP Client] 发送 initialized 通知失败: {}", e.getMessage());
        }
    }

    private void handleIncomingMessage(String rawJson) {
        try {
            JsonNode root = mapper.readTree(rawJson);
            // 区分 Response 和 Notification
            if (root.has("id") && (root.has("result") || root.has("error"))) {
                String id = root.get("id").asText();
                CompletableFuture<McpResponse> future = pendingRequests.remove(id);
                if (future != null) {
                    McpResponse response = mapper.treeToValue(root, McpResponse.class);
                    future.complete(response);
                } else {
                    log.warn("[MCP Client] 收到未知/过期 ID 的响应: {}", id);
                }
            } else if (root.has("method")) {
                // 处理服务端发来的通知 (如 log/message, notifications/resources/updated)
                String method = root.get("method").asText();
                log.info("[MCP Client] 收到服务器 '{}' 的通知: {}", serverName, method);
            }
        } catch (Exception e) {
            log.error("[MCP Client] 解析传入消息失败: {}", rawJson, e);
        }
    }

    /**
     * Compatibility request seam.  The old overload remains source-compatible,
     * but it can no longer send any protocol request without an explicit
     * canonical operation context.  Handshake and discovery use their
     * dedicated governed methods below; this prevents an old caller from
     * turning a low-level client into an unscoped network bypass.
     */
    public JsonNode request(String method, JsonNode params, long timeoutMs) {
        if ("tools/call".equals(method)) {
            throw new IllegalStateException("MCP_GOVERNANCE_CONTEXT_REQUIRED");
        }
        if ("tools/list".equals(method)) {
            throw new IllegalStateException("MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED");
        }
        throw new IllegalStateException("MCP_CONTROL_GOVERNANCE_CONTEXT_REQUIRED");
    }

    /**
     * Sends one MCP tools/call only after the owning governed tool has
     * validated the Action/Delegation/Evidence context.  The public legacy
     * {@link #request(String, JsonNode, long)} method intentionally rejects
     * the same operation before it can touch the transport.
     */
    public JsonNode requestGoverned(String method, JsonNode params, long timeoutMs,
                                    GovernedExecutionToken token,
                                    McpToolExecutionContext executionContext) {
        String invalid = validateGovernedRequest(method, params, token, executionContext);
        if (invalid != null) throw new IllegalArgumentException(invalid);
        return requestInternal(method, params, timeoutMs);
    }

    /**
     * Sends the read-only {@code tools/list} discovery request through the
     * canonical control transport.  The legacy request overload remains
     * source-compatible, but a registry caller must provide the explicit
     * Run/identity/delegation/evidence context here before the client is
     * touched.
     */
    public JsonNode requestGovernedControl(String method, JsonNode params, long timeoutMs,
                                           GovernedExecutionToken token,
                                           McpDiscoveryExecutionContext discoveryContext) {
        String invalid = validateGovernedDiscoveryRequest(method, params, token, discoveryContext);
        if (invalid != null) throw new IllegalArgumentException(invalid);
        if (!token.consume()) throw new IllegalArgumentException("MCP_DISCOVERY_TOKEN_REUSED");
        return requestInternal(method, params, timeoutMs);
    }

    private JsonNode requestInternal(String method, JsonNode params, long timeoutMs) {
        if (method == null || method.isBlank()) {
            throw new IllegalArgumentException("MCP_METHOD_REQUIRED");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("MCP_TIMEOUT_INVALID");
        }
        String id = UUID.randomUUID().toString();
        McpRequest req = new McpRequest(id, method, params);

        CompletableFuture<McpResponse> future = new CompletableFuture<>();
        pendingRequests.put(id, future);

        try {
            sendRequest(mapper.writeValueAsString(req));

            // 使用 Virtual Threads 阻塞等待，不消耗物理线程
            McpResponse response = future.get(timeoutMs, TimeUnit.MILLISECONDS);

            if (response.isError()) {
                throw new RuntimeException(String.format("MCP Error [%d]: %s",
                        response.getError().getCode(), response.getError().getMessage()));
            }
            return response.getResult();

        } catch (java.util.concurrent.TimeoutException e) {
            pendingRequests.remove(id);
            throw new RuntimeException("MCP 请求超时 (" + timeoutMs + "ms)");
        } catch (Exception e) {
            pendingRequests.remove(id);
            throw new RuntimeException("MCP 请求失败: " + e.getMessage(), e);
        }
    }

    private void sendRequest(String jsonMessage) throws IOException {
        if (transport instanceof McpHttpTransport http) {
            if (McpHttpTransport.isToolCallMessage(jsonMessage)) {
                http.sendGoverned(jsonMessage);
            } else {
                http.sendControlGoverned(jsonMessage);
            }
        } else if (transport instanceof McpStdioTransport stdio) {
            if (McpHttpTransport.isToolCallMessage(jsonMessage)) {
                stdio.sendGoverned(jsonMessage);
            } else {
                stdio.sendControlGoverned(jsonMessage);
            }
        } else {
            throw new IOException("MCP governed transport type is not supported");
        }
    }

    private static IOException governanceRequired(String reasonCode) {
        return new IOException(reasonCode);
    }

    private String validateGovernedRequest(String method, JsonNode params,
                                           GovernedExecutionToken token,
                                           McpToolExecutionContext executionContext) {
        // Establish the canonical boundary before inspecting the request
        // shape.  A caller without an Action/Evidence context must receive a
        // stable governance error and must never learn or reach transport
        // details through this seam.
        if (token == null || executionContext == null) {
            return "MCP_GOVERNANCE_CONTEXT_REQUIRED";
        }
        if (!"tools/call".equals(method) || params == null || !params.isObject()
                || !params.path("name").isTextual() || params.path("name").asText().isBlank()
                || !params.path("arguments").isObject()) {
            return "MCP_GOVERNED_REQUEST_SHAPE_INVALID";
        }
        if (!token.matches(executionContext.action())
                || !executionContext.evidenceContext().matches(executionContext.action())) {
            return "MCP_GOVERNANCE_CONTEXT_INVALID";
        }
        String target = executionContext.action().target();
        if (target == null || !target.startsWith("mcp://" + serverName + "/")) {
            return "MCP_GOVERNED_SERVER_CONTEXT_MISMATCH";
        }
        String expectedTool = target.substring(("mcp://" + serverName + "/").length());
        return expectedTool.equals(params.path("name").asText())
                ? null : "MCP_GOVERNED_TARGET_MISMATCH";
    }

    private String validateGovernedDiscoveryRequest(
            String method, JsonNode params, GovernedExecutionToken token,
            McpDiscoveryExecutionContext discoveryContext) {
        if (token == null || discoveryContext == null) {
            return "MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED";
        }
        if (!"tools/list".equals(method) || (params != null && !params.isObject())) {
            return "MCP_DISCOVERY_REQUEST_SHAPE_INVALID";
        }
        if (!serverName.equals(discoveryContext.serverName())
                || !token.matches(discoveryContext.action())
                || !discoveryContext.evidenceContext().matches(discoveryContext.action())) {
            return "MCP_DISCOVERY_GOVERNANCE_CONTEXT_INVALID";
        }
        String expectedTarget = "mcp://" + serverName + "/tools/list";
        return expectedTarget.equals(discoveryContext.action().target())
                ? null : "MCP_DISCOVERY_TARGET_MISMATCH";
    }

    public void disconnect() {
        transport.close();
        pendingRequests.values().forEach(f -> f.completeExceptionally(new RuntimeException("客户端已断开连接")));
        pendingRequests.clear();
    }

    /** Package-private cleanup hook for an owning compatibility registry. */
    void releaseFromSessionRegistry() {
        if (sessionRegistryKey != null) {
            McpSessionRegistry.instance().releaseSession(serverName, sessionRegistryKey);
            sessionRegistryKey = null;
        } else {
            disconnect();
        }
    }

    /** 获取服务端能力（握手后可用） */
    public JsonNode getServerCapabilities() {
        return serverCapabilities;
    }

    /** 获取协商的协议版本 */
    public String getNegotiatedProtocolVersion() {
        return negotiatedProtocolVersion;
    }

    /**
     * 获取会话生命周期策略。
     *
     * @return 生命周期策略
     * @see SessionLifecycle
     */
    public SessionLifecycle getLifecycle() {
        return lifecycle;
    }

    /**
     * 设置会话生命周期策略 — 应在 {@link #connect} 之前调用。
     *
     * @param lifecycle 生命周期策略
     * @see SessionLifecycle
     */
    public void setLifecycle(SessionLifecycle lifecycle) {
        this.lifecycle = lifecycle != null ? lifecycle : DEFAULT_LIFECYCLE;
    }

    // ════════════════════════════════════════════════════════════════
    //  会话生命周期管理（借鉴 Apix MCPToolManager + cache_first）
    // ════════════════════════════════════════════════════════════════

    /**
     * 获取或创建 MCP 会话 — 缓存优先策略（借鉴 Apix 的 {@code cache_first}）。
     * <p>
     * <b>逻辑</b>：
     * <ol>
     *   <li>从 {@link McpSessionRegistry} 查找缓存的会话</li>
     *   <li>若找到且生命周期匹配，直接复用（避免重复握手）</li>
     *   <li>若未找到，创建新客户端、连接、握手，并注册到注册表</li>
     * </ol>
     * <p>
     * 对于 {@code ALWAYS_CLOSE} 策略，每次都新建连接且不缓存。
     *
     * @param serverName MCP 服务器名
     * @param command    Stdio 启动命令
     * @param lifecycle  生命周期策略
     * @return 已连接的 MCP 客户端
     * @throws IOException 连接或握手失败
     * @see McpSessionRegistry
     * @see SessionLifecycle
     */
    public static McpClient getOrCreateSession(String serverName, List<String> command,
                                                  SessionLifecycle lifecycle) throws IOException {
        throw new IOException("MCP_SESSION_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * Canonical cache-first session composition.  The cache key is derived
     * from the explicit Organization/Run/identity/delegation binding and the
     * command digest; it is never a process-wide "current run".  The factory
     * and boundary are injected so tests and hosts can use a fixed transport
     * without reintroducing a global execution path.
     */
    public static synchronized McpClient getOrCreateSession(
            String serverName, List<String> command, SessionLifecycle lifecycle,
            McpStdioTransport.CanonicalProcessStartContext context,
            McpStdioTransport.CanonicalProcessStartBoundary boundary,
            Supplier<McpClient> clientFactory) throws IOException {
        if (serverName == null || serverName.isBlank()) {
            throw new IOException("MCP_SESSION_SERVER_REQUIRED");
        }
        if (context == null || !serverName.equals(context.serverName())) {
            throw new IOException("MCP_SESSION_CANONICAL_CONTEXT_INVALID");
        }
        if (boundary == null || clientFactory == null) {
            throw new IOException("MCP_SESSION_CANONICAL_COMPOSITION_REQUIRED");
        }
        SessionLifecycle strategy = lifecycle != null ? lifecycle : DEFAULT_LIFECYCLE;
        String scopeKey = canonicalSessionScope(context);

        McpSessionRegistry registry = McpSessionRegistry.instance();
        McpClient cached = registry.getSession(serverName, strategy, scopeKey);
        if (cached != null) return cached;

        McpClient client = Objects.requireNonNull(clientFactory.get(),
                "MCP session client factory returned null");
        if (!serverName.equals(client.serverName()) || !(client.transport instanceof McpStdioTransport stdio)) {
            throw new IOException("MCP_SESSION_CANONICAL_STDIO_REQUIRED");
        }
        stdio.configureCanonicalBoundary(boundary);
        client.setLifecycle(strategy);
        client.sessionRegistryKey = scopeKey;
        client.connectGoverned(command, context);

        if (strategy != SessionLifecycle.ALWAYS_CLOSE) {
            registry.registerSession(serverName, client, strategy, scopeKey);
        }
        return client;
    }

    /** Convenience composition using the production stdio client factory. */
    public static McpClient getOrCreateSession(
            String serverName, List<String> command, SessionLifecycle lifecycle,
            McpStdioTransport.CanonicalProcessStartContext context,
            McpStdioTransport.CanonicalProcessStartBoundary boundary) throws IOException {
        return getOrCreateSession(serverName, command, lifecycle, context, boundary,
                () -> new McpClient(serverName));
    }

    static String canonicalSessionScope(
            McpStdioTransport.CanonicalProcessStartContext context) {
        ActionEnvelope action = context.action();
        return canonicalSessionScope(context.serverName(), action, context.commandDigest());
    }

    static String canonicalSessionScope(
            McpHttpTransport.CanonicalHttpConnectionContext context) {
        return canonicalSessionScope(context.serverName(), context.action(),
                context.endpointDigest());
    }

    private static String canonicalSessionScope(String serverName,
                                                ActionEnvelope action,
                                                String connectionDigest) {
        return String.join("|", "mcp-session-v1", serverName,
                safeScopePart(action.tenantId()), safeScopePart(action.workflowId()),
                safeScopePart(action.runId()), safeScopePart(action.agentId()),
                safeScopePart(action.executorId()), safeScopePart(action.delegationId()),
                safeScopePart(action.target()), connectionDigest);
    }

    /** Package-private composition hook for the registry's fixed HTTP client. */
    void configureCanonicalHttpBoundary(
            McpHttpTransport.CanonicalHttpConnectionBoundary boundary) {
        if (!(transport instanceof McpHttpTransport http)) {
            throw new IllegalArgumentException("MCP_HTTP_TRANSPORT_REQUIRED");
        }
        http.configureCanonicalBoundary(boundary);
    }

    private static String safeScopePart(String value) {
        return value == null || value.isBlank() ? "-" : value.replace("|", "%7C");
    }

    /**
     * 获取或创建 MCP 会话（默认 KEEP_ALIVE 策略）。
     *
     * @param serverName MCP 服务器名
     * @param command    Stdio 启动命令
     * @return 已连接的 MCP 客户端
     * @throws IOException 连接或握手失败
     */
    public static McpClient getOrCreateSession(String serverName, List<String> command) throws IOException {
        return getOrCreateSession(serverName, command, DEFAULT_LIFECYCLE);
    }

    /**
     * 关闭会话 — 根据生命周期策略决定是否从缓存移除。
     * <p>
     * <b>行为</b>：
     * <ul>
     *   <li>{@code ALWAYS_CLOSE}：直接断开连接</li>
     *   <li>{@code AGENT_LOOP}：断开连接并从缓存移除（循环结束）</li>
     *   <li>{@code KEEP_ALIVE}：仅断开连接，不影响缓存（缓存由 {@link McpSessionRegistry#cleanupAll} 管理）</li>
     * </ul>
     */
    public void closeSession() {
        if (lifecycle == SessionLifecycle.AGENT_LOOP) {
            releaseFromSessionRegistry();
        } else {
            disconnect();
        }
    }
}
