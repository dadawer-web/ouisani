package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ouisani.aios.core.permission.ActionTier;
import com.ouisani.aios.core.permission.Urgency;
import com.ouisani.aios.core.tool.McpTool;
import com.ouisani.aios.core.tool.ToolContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * MCP 客户端全局注册表 (The Device Manager)
 * <p>
 * OS 类比：相当于 Linux 的设备驱动注册中心 — 每个驱动（MCP 服务器）
 * 注册自己的能力（工具），内核通过统一接口调用。
 * <p>
 * 新架构：底层使用 {@link McpClient} 管理真实的 Stdio 连接，
 * 上层保留兼容 API 供 McpTool / SyscallDispatcher / PluginManager 调用。
 */
public class McpClientRegistry {
    private static final Logger log = LoggerFactory.getLogger(McpClientRegistry.class);
    private static final McpClientRegistry INSTANCE = new McpClientRegistry();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 新架构：真实的 MCP 客户端连接 */
    private final ConcurrentHashMap<String, McpClient> clients = new ConcurrentHashMap<>();
    /** Explicit canonical scope for each compatibility client entry. */
    private final ConcurrentHashMap<String, String> clientScopeKeys = new ConcurrentHashMap<>();

    /** 旧架构兼容：连接元数据 */
    private final ConcurrentHashMap<String, McpConnection> connections = new ConcurrentHashMap<>();

    /**
     * Explicit server-to-governed-facade bindings for the legacy callTool API.
     * An empty map is intentional: callers without an application-composed
     * canonical boundary must be rejected rather than using the old client or
     * stub fallback.
     */
    private volatile Map<String, GovernedMcpHttpTransport> governedCallBindings = Map.of();

    /** Explicit fixed-client bindings for canonical tools/list discovery. */
    private volatile Map<String, GovernedMcpToolDiscovery> governedDiscoveryBindings = Map.of();

    /** Explicit P4 MCP capability/execution gateways; never resolved from clients. */
    private volatile Map<String, GovernedMcpGateway> governedGatewayBindings = Map.of();

    /** MCP 连接状态 */
    public enum ConnectionState {
        DISCONNECTED, CONNECTING, CONNECTED, AUTH_REQUIRED, FAILED
    }

    /** MCP 连接（兼容旧 API） */
    public static class McpConnection {
        private final String serverName;
        private final McpConfigManager.McpServerConfig config;
        private volatile ConnectionState state = ConnectionState.DISCONNECTED;
        private final List<McpToolDef> tools = new ArrayList<>();
        private String authToken;

        public McpConnection(String serverName, McpConfigManager.McpServerConfig config) {
            this.serverName = serverName;
            this.config = config;
        }

        public String serverName() { return serverName; }
        public McpConfigManager.McpServerConfig config() { return config; }
        public ConnectionState state() { return state; }
        public void setState(ConnectionState s) { this.state = s; }
        public List<McpToolDef> tools() { return Collections.unmodifiableList(tools); }
        public void addTool(McpToolDef tool) { tools.add(tool); }
        public String authToken() { return authToken; }
        public void setAuthToken(String token) { this.authToken = token; }
    }

    /** MCP 工具定义 */
    public record McpToolDef(
            String name,
            String description,
            String inputSchema,
            String serverName,
            ActionTier tier,
            Urgency urgency
    ) {
        public McpToolDef {
            if (tier == null) tier = ActionTier.RequiresPermission;
            if (urgency == null) urgency = Urgency.Normal;
        }
    }

    private McpClientRegistry() {
        this(true);
    }

    public McpClientRegistry(boolean autoDiscover) {
        if (autoDiscover) {
            autoDiscoverAndMount();
        }
    }

    public static McpClientRegistry getInstance() { return INSTANCE; }
    public static McpClientRegistry instance() { return INSTANCE; }

    /**
     * Compose fixed governed MCP call facades.  The map is copied before it is
     * published and is never resolved from {@link #clients} at call time.
     */
    public void configureGovernedMcpCallBindings(
            Map<String, GovernedMcpHttpTransport> bindings) {
        if (bindings == null) {
            throw new IllegalArgumentException("governed MCP call bindings must not be null");
        }
        bindings.forEach((serverName, facade) -> {
            if (serverName == null || serverName.isBlank()) {
                throw new IllegalArgumentException("governed MCP server binding is invalid");
            }
            if (facade == null) {
                throw new IllegalArgumentException("governed MCP facade must not be null");
            }
            String fixedServer = facade.boundServerName();
            if (fixedServer != null && !serverName.equals(fixedServer)) {
                throw new IllegalArgumentException("governed MCP server binding mismatch");
            }
        });
        governedCallBindings = Map.copyOf(bindings);
        log.info("[MCP Registry] governed call bindings configured: count={}",
                governedCallBindings.size());
    }

    /**
     * Compose fixed MCP discovery facades.  Discovery never resolves a client
     * from this registry at operation time; the injected facade owns one
     * client and one canonical Action/Evidence boundary.
     */
    public void configureGovernedMcpDiscoveryBindings(
            Map<String, GovernedMcpToolDiscovery> bindings) {
        if (bindings == null) {
            throw new IllegalArgumentException("governed MCP discovery bindings must not be null");
        }
        bindings.forEach((serverName, facade) -> {
            if (serverName == null || serverName.isBlank()) {
                throw new IllegalArgumentException("governed MCP discovery server binding is invalid");
            }
            if (facade == null) {
                throw new IllegalArgumentException("governed MCP discovery facade must not be null");
            }
            if (!serverName.equals(facade.fixedServerName())) {
                throw new IllegalArgumentException("governed MCP discovery server binding mismatch");
            }
        });
        governedDiscoveryBindings = Map.copyOf(bindings);
        log.info("[MCP Registry] governed discovery bindings configured: count={}",
                governedDiscoveryBindings.size());
    }

    /**
     * Compose the P4 capability gateway.  This is an explicit application
     * binding only; a registry client, endpoint, or credential is never
     * inferred at operation time.
     */
    public void configureGovernedMcpGatewayBindings(
            Map<String, GovernedMcpGateway> bindings) {
        if (bindings == null) {
            throw new IllegalArgumentException("governed MCP gateway bindings must not be null");
        }
        bindings.forEach((serverName, gateway) -> {
            if (serverName == null || serverName.isBlank() || gateway == null
                    || !serverName.equals(gateway.serverName())) {
                throw new IllegalArgumentException("governed MCP gateway server binding mismatch");
            }
        });
        governedGatewayBindings = Map.copyOf(bindings);
        log.info("[MCP Registry] governed gateway bindings configured: count={}",
                governedGatewayBindings.size());
    }

    // ── 自动发现与引导挂载 ──

    /**
     * 自动发现并挂载 MCP 服务器（引导加载）。
     * <p>
     * 检查顺序：
     * <ol>
     *   <li>环境变量 {@code MCP_SERVERS}（JSON 内容字符串）</li>
     *   <li>{@code ~/.aios/mcp-servers.json} 配置文件</li>
     * </ol>
     * 配置格式：
     * <pre>
     * {
     *   "servers": [
     *     {"name": "weather", "transport": "stdio", "command": ["node", "server.js"], "args": ["--port", "8080"]},
     *     {"name": "exa", "transport": "http", "url": "https://api.exa.com/mcp", "headers": {"Authorization": "Bearer xxx"}}
     *   ]
     * }
     * </pre>
     */
    public void autoDiscoverAndMount() {
        // 1. 环境变量 MCP_SERVERS（JSON 内容）
        String envConfig = System.getenv("MCP_SERVERS");
        if (envConfig != null && !envConfig.isBlank()) {
            log.info("[MCP Registry] 从环境变量 MCP_SERVERS 加载配置");
            parseAndMount(envConfig);
            return;
        }

        // 2. ~/.aios/mcp-servers.json 配置文件
        String home = System.getProperty("user.home");
        java.nio.file.Path configPath = java.nio.file.Paths.get(home, ".aios", "mcp-servers.json");
        if (java.nio.file.Files.exists(configPath)) {
            try {
                String content = java.nio.file.Files.readString(configPath);
                log.info("[MCP Registry] 从配置文件加载: {}", configPath);
                parseAndMount(content);
            } catch (Exception e) {
                log.warn("[MCP Registry] 读取配置文件失败 {}: {}", configPath, e.getMessage());
            }
        }
    }

    /**
     * 解析 MCP 配置 JSON 并挂载每个服务器。
     */
    private void parseAndMount(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode servers = root.path("servers");
            if (!servers.isArray()) {
                log.warn("[MCP Registry] 配置中缺少 'servers' 数组，跳过自动挂载");
                return;
            }
            for (JsonNode server : servers) {
                String name = server.path("name").asText("");
                String transport = server.path("transport").asText("stdio");
                if (name.isBlank()) {
                    log.warn("[MCP Registry] 跳过未命名的服务器配置: {}", server);
                    continue;
                }
                try {
                    if ("stdio".equals(transport)) {
                        List<String> command = new ArrayList<>();
                        JsonNode cmdNode = server.path("command");
                        if (cmdNode.isArray()) {
                            cmdNode.forEach(n -> command.add(n.asText()));
                        }
                        JsonNode argsNode = server.path("args");
                        if (argsNode.isArray()) {
                            argsNode.forEach(n -> command.add(n.asText()));
                        }
                        if (command.isEmpty()) {
                            log.warn("[MCP Registry] stdio 服务器 '{}' 缺少 command，跳过", name);
                            continue;
                        }
                        mountServer(name, command);
                    } else if ("http".equals(transport) || "sse".equals(transport)) {
                        String url = server.path("url").asText("");
                        if (url.isBlank()) {
                            log.warn("[MCP Registry] http 服务器 '{}' 缺少 url，跳过", name);
                            continue;
                        }
                        Map<String, String> headers = new HashMap<>();
                        JsonNode headersNode = server.path("headers");
                        if (headersNode.isObject()) {
                            headersNode.fields().forEachRemaining(
                                    e -> headers.put(e.getKey(), e.getValue().asText()));
                        }
                        mountHttpServer(name, url, headers);
                    } else {
                        log.warn("[MCP Registry] 不支持的传输类型 '{}'，跳过服务器 '{}'", transport, name);
                    }
                } catch (Exception e) {
                    log.warn("[MCP Registry] 挂载服务器 '{}' 失败: {}", name, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("[MCP Registry] 解析 MCP 配置失败: {}", e.getMessage());
        }
    }

    // ── 新架构：真实 MCP 客户端管理 ──

    /**
     * 注册并连接一个新的 MCP 服务器 (相当于挂载一个新硬件)
     * 默认使用 Stdio 传输。
     */
    public synchronized void mountServer(String serverName, List<String> commandArgs) {
        McpConnection conn = new McpConnection(serverName, new McpConfigManager.McpServerConfig(
                serverName, "stdio", null, commandArgs, Map.of(), Map.of(),
                McpConfigManager.ConfigScope.PROJECT));
        conn.setState(ConnectionState.FAILED);
        if (serverName != null && !serverName.isBlank()) connections.put(serverName, conn);
        log.warn("[MCP Registry] reason=MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED server='{}'",
                serverName);
    }

    /**
     * Canonical stdio mount.  The compatibility registry may expose the
     * connected client for old read/discovery projections, but it never
     * chooses the process boundary or an authorization context itself.
     */
    public synchronized McpConnection mountServerGoverned(
            String serverName, List<String> commandArgs,
            McpStdioTransport.CanonicalProcessStartContext context,
            McpStdioTransport.CanonicalProcessStartBoundary boundary,
            Supplier<McpClient> clientFactory) {
        McpConnection conn = new McpConnection(serverName, new McpConfigManager.McpServerConfig(
                serverName, "stdio", null, commandArgs, Map.of(), Map.of(),
                McpConfigManager.ConfigScope.PROJECT));
        if (serverName == null || serverName.isBlank()
                || commandArgs == null || commandArgs.isEmpty()
                || context == null || !serverName.equals(context.serverName())
                || boundary == null || clientFactory == null) {
            conn.setState(ConnectionState.FAILED);
            if (serverName != null && !serverName.isBlank()) connections.put(serverName, conn);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_CANONICAL_CONTEXT_INVALID");
            return conn;
        }

        String scopeKey = McpClient.canonicalSessionScope(context);
        McpClient existing = clients.get(serverName);
        if (existing != null) {
            if (scopeKey.equals(clientScopeKeys.get(serverName))) {
                conn.setState(ConnectionState.CONNECTED);
                connections.put(serverName, conn);
                return conn;
            }
            conn.setState(ConnectionState.FAILED);
            connections.put(serverName, conn);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_SCOPE_CONFLICT server='{}'", serverName);
            return conn;
        }

        try {
            McpClient client = McpClient.getOrCreateSession(serverName, commandArgs,
                    SessionLifecycle.KEEP_ALIVE, context, boundary, clientFactory);
            clients.put(serverName, client);
            clientScopeKeys.put(serverName, scopeKey);
            conn.setState(ConnectionState.CONNECTED);
            connections.put(serverName, conn);
            log.info("[MCP Registry] governed stdio server mounted: server='{}'", serverName);
        } catch (Exception failure) {
            conn.setState(ConnectionState.FAILED);
            connections.put(serverName, conn);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_GOVERNED_MOUNT_FAILED class={}",
                    failure.getClass().getSimpleName());
        }
        return conn;
    }

    /**
     * 注册并连接一个远程 MCP 服务器 (HTTP/SSE 传输)。
     * <p>
     * 适用于远程 MCP 服务器（如 Exa、Context7 等），
     * 通过 HTTP POST 发送请求，通过 SSE 接收响应。
     *
     * @param serverName 服务器名称
     * @param serverUrl  服务器 URL（如 https://api.example.com/mcp）
     * @param headers    额外的 HTTP 头（如 Authorization: Bearer xxx）
     */
    public synchronized void mountHttpServer(String serverName, String serverUrl, Map<String, String> headers) {
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                serverName, "http", serverUrl, null, headers == null ? Map.of() : Map.copyOf(headers),
                Map.of(), McpConfigManager.ConfigScope.PROJECT);
        McpConnection conn = new McpConnection(serverName, config);
        conn.setState(ConnectionState.FAILED);
        if (serverName != null && !serverName.isBlank()) connections.put(serverName, conn);
        log.warn("[MCP Registry] reason=MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED operation=mount_http");
    }

    /**
     * Canonical HTTP mount.  The old mount signature above remains a
     * compatibility projection but cannot create a client or touch the
     * endpoint.  This explicit overload delegates to the already governed
     * registration path and therefore keeps the client/transport fixed.
     */
    public synchronized McpConnection mountHttpServerGoverned(
            String serverName, McpConfigManager.McpServerConfig config,
            McpHttpTransport.CanonicalHttpConnectionContext context,
            McpHttpTransport.CanonicalHttpConnectionBoundary boundary,
            Supplier<McpClient> clientFactory) {
        return registerHttpGoverned(serverName, config, context, boundary, clientFactory);
    }

    /**
     * 卸载指定 MCP 服务器。
     */
    public synchronized void unmountServer(String serverName) {
        McpClient client = clients.remove(serverName);
        clientScopeKeys.remove(serverName);
        if (client != null) {
            client.releaseFromSessionRegistry();
        }
        connections.remove(serverName);
        log.info("[MCP Registry] 服务器 '{}' 已卸载", serverName);
    }

    /**
     * Compatibility client lookup is intentionally fail-closed.  A client
     * object is an authority-bearing transport handle, not a read-only
     * projection.  Callers must use an explicitly composed governed facade;
     * the registry never infers that scope from its in-memory cache.
     */
    public McpClient getClient(String serverName) {
        log.warn("[MCP Registry] reason=MCP_CLIENT_CANONICAL_CONTEXT_REQUIRED");
        throw new IllegalStateException("MCP_CLIENT_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * 卸载所有 MCP 服务器。
     */
    public void unmountAll() {
        clients.values().forEach(McpClient::releaseFromSessionRegistry);
        clients.clear();
        clientScopeKeys.clear();
        connections.values().forEach(c -> c.setState(ConnectionState.DISCONNECTED));
        connections.clear();
        log.info("[MCP Registry] 所有服务器已卸载");
    }

    // ── 旧架构兼容 API ──

    /**
     * 注册 MCP 服务器连接（旧 API，兼容 PluginManager 等调用方）。
     * <p>
     * 根据配置中的 type 字段自动选择传输层：
     * - stdio → McpStdioTransport
     * - http/sse → McpHttpTransport
     */
    public McpConnection register(String serverName, McpConfigManager.McpServerConfig config) {
        McpConnection conn = new McpConnection(serverName, config);
        connections.put(serverName, conn);

        String type = config.type();
        if ("stdio".equals(type)) {
            conn.setState(ConnectionState.FAILED);
            log.warn("[McpClientRegistry] reason=MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED server='{}'",
                    serverName);
            return conn;
        }

        if ("http".equals(type) || "sse".equals(type)) {
            conn.setState(ConnectionState.FAILED);
            log.warn("[McpClientRegistry] reason=MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED server='{}' type={}",
                    serverName, type);
            return conn;
        }

        if (clients.containsKey(serverName)) {
            log.info("[McpClientRegistry] 服务器 '{}' 已有活跃客户端，跳过", serverName);
            return conn;
        }

        try {
            if ("http".equals(type) || "sse".equals(type)) {
                String url = config.url();
                if (url == null || url.isEmpty()) {
                    throw new RuntimeException("HTTP/SSE 服务器需要有效的 URL");
                }
                // 旧版 sse 类型映射到 http
                Map<String, String> headers = config.headers() != null ? config.headers() : Map.of();
                McpHttpTransport httpTransport = new McpHttpTransport(url, headers);
                McpClient client = new McpClient(serverName, httpTransport);
                client.connectHttp();
                clients.put(serverName, client);
                conn.setState(ConnectionState.CONNECTED);
            } else {
                log.warn("[McpClientRegistry] 不支持的传输类型 '{}'，服务器 '{}'", type, serverName);
                conn.setState(ConnectionState.FAILED);
            }
        } catch (Exception e) {
            log.error("[MCP Registry] 服务器 '{}' 自动挂载失败: {}", serverName, e.getMessage());
            conn.setState(ConnectionState.FAILED);
        }

        log.info("[McpClientRegistry] 已注册: {} (类型: {})", serverName, type);
        return conn;
    }

    /**
     * Canonical stdio registration.  Configuration metadata is projected to
     * the compatibility connection only after the explicit process boundary
     * has completed its governed handshake.
     */
    public synchronized McpConnection registerStdioGoverned(
            String serverName, McpConfigManager.McpServerConfig config,
            McpStdioTransport.CanonicalProcessStartContext context,
            McpStdioTransport.CanonicalProcessStartBoundary boundary,
            Supplier<McpClient> clientFactory) {
        McpConnection conn = new McpConnection(serverName, config);
        if (serverName == null || serverName.isBlank() || config == null
                || !"stdio".equals(config.type()) || config.command() == null
                || config.command().isEmpty() || context == null
                || !serverName.equals(context.serverName()) || boundary == null
                || clientFactory == null) {
            conn.setState(ConnectionState.FAILED);
            if (serverName != null && !serverName.isBlank()) connections.put(serverName, conn);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_STDIO_CONTEXT_INVALID");
            return conn;
        }

        String scopeKey = McpClient.canonicalSessionScope(context);
        McpClient existing = clients.get(serverName);
        if (existing != null) {
            if (scopeKey.equals(clientScopeKeys.get(serverName))) {
                conn.setState(ConnectionState.CONNECTED);
            } else {
                conn.setState(ConnectionState.FAILED);
                log.warn("[MCP Registry] reason=MCP_REGISTRY_SCOPE_CONFLICT server='{}'", serverName);
            }
            connections.put(serverName, conn);
            return conn;
        }

        try {
            McpClient client = McpClient.getOrCreateSession(serverName, config.command(),
                    SessionLifecycle.KEEP_ALIVE, context, boundary, clientFactory);
            clients.put(serverName, client);
            clientScopeKeys.put(serverName, scopeKey);
            conn.setState(ConnectionState.CONNECTED);
        } catch (Exception failure) {
            conn.setState(ConnectionState.FAILED);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_GOVERNED_REGISTER_FAILED class={}",
                    failure.getClass().getSimpleName());
        }
        connections.put(serverName, conn);
        return conn;
    }

    /**
     * Canonical HTTP/SSE registration.  The registry only keeps a compatibility
     * projection; the injected client, transport boundary and canonical
     * context own authorization, durable claiming and network I/O.
     */
    public synchronized McpConnection registerHttpGoverned(
            String serverName, McpConfigManager.McpServerConfig config,
            McpHttpTransport.CanonicalHttpConnectionContext context,
            McpHttpTransport.CanonicalHttpConnectionBoundary boundary,
            Supplier<McpClient> clientFactory) {
        McpConnection conn = new McpConnection(serverName, config);
        if (serverName == null || serverName.isBlank() || config == null
                || !("http".equals(config.type()) || "sse".equals(config.type()))
                || config.url() == null || config.url().isBlank()
                || context == null || !serverName.equals(context.serverName())
                || !context.endpointDigest().equals(McpHttpTransport.endpointDigest(config.url()))
                || boundary == null || clientFactory == null) {
            conn.setState(ConnectionState.FAILED);
            if (serverName != null && !serverName.isBlank()) connections.put(serverName, conn);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_HTTP_CONTEXT_INVALID");
            return conn;
        }

        String scopeKey = McpClient.canonicalSessionScope(context);
        McpClient existing = clients.get(serverName);
        if (existing != null) {
            if (scopeKey.equals(clientScopeKeys.get(serverName))) {
                conn.setState(ConnectionState.CONNECTED);
            } else {
                conn.setState(ConnectionState.FAILED);
                log.warn("[MCP Registry] reason=MCP_REGISTRY_SCOPE_CONFLICT server='{}'", serverName);
            }
            connections.put(serverName, conn);
            return conn;
        }

        try {
            McpClient client = Objects.requireNonNull(clientFactory.get(),
                    "MCP HTTP client factory returned null");
            if (!serverName.equals(client.serverName())) {
                throw new IOException("MCP_HTTP_CLIENT_SERVER_MISMATCH");
            }
            client.configureCanonicalHttpBoundary(boundary);
            client.connectHttpGoverned(context);
            clients.put(serverName, client);
            clientScopeKeys.put(serverName, scopeKey);
            conn.setState(ConnectionState.CONNECTED);
            log.info("[MCP Registry] governed HTTP server registered: server='{}'", serverName);
        } catch (Exception failure) {
            conn.setState(ConnectionState.FAILED);
            log.warn("[MCP Registry] reason=MCP_REGISTRY_GOVERNED_HTTP_REGISTER_FAILED class={}",
                    failure.getClass().getSimpleName());
        }
        connections.put(serverName, conn);
        return conn;
    }

    /**
     * 获取连接。
     */
    public Optional<McpConnection> getConnection(String serverName) {
        return Optional.ofNullable(connections.get(serverName));
    }

    /**
     * 获取所有连接。
     */
    public Collection<McpConnection> allConnections() {
        return Collections.unmodifiableCollection(connections.values());
    }

    /**
     * 获取所有已连接服务器的工具列表。
     */
    public List<McpToolDef> allTools() {
        List<McpToolDef> all = new ArrayList<>();
        for (McpConnection conn : connections.values()) {
            if (conn.state() == ConnectionState.CONNECTED) {
                all.addAll(conn.tools());
            }
        }
        return all;
    }

    /**
     * 断开所有连接。
     */
    public void disconnectAll() {
        clients.values().forEach(McpClient::releaseFromSessionRegistry);
        clients.clear();
        clientScopeKeys.clear();
        connections.values().forEach(c -> c.setState(ConnectionState.DISCONNECTED));
        connections.clear();
        log.info("[McpClientRegistry] 所有连接已关闭");
    }

    /** 兼容旧 hasServer() */
    public boolean hasServer(String serverName) {
        return connections.containsKey(serverName);
    }

    /** 兼容旧 serverNames() */
    public Set<String> serverNames() {
        return Collections.unmodifiableSet(connections.keySet());
    }

    /**
     * Compatibility call with no canonical context.  It remains source
     * compatible but is deliberately fail-closed; no client or stub fallback
     * is allowed to execute a tools/call request.
     */
    public Object callTool(String serverName, String toolName, Map<String, Object> args) {
        return callTool(serverName, toolName, args, null);
    }

    /**
     * Execute one MCP tools/call through a fixed governed facade.
     *
     * <p>The Registry owns discovery/connection compatibility, but it is not
     * an execution authority.  The caller must provide the complete
     * request-scoped Action/Delegation/Evidence context, and the configured
     * facade owns ActionGate, digest validation, durable idempotency and the
     * actual client invocation.</p>
     */
    public Object callTool(String serverName, String toolName, Map<String, Object> args,
                           McpToolExecutionContext executionContext) {
        if (serverName == null || serverName.isBlank()) {
            return governedError("MCP_SERVER_INVALID");
        }
        if (toolName == null || toolName.isBlank()) {
            return governedError("MCP_TOOL_INVALID");
        }
        if (executionContext == null) {
            log.warn("[MCP Registry] reason=governance_context_required");
            return governedError("MCP_GOVERNANCE_CONTEXT_REQUIRED");
        }
        if (!targetMatchesCall(executionContext.action().target(), serverName, toolName)) {
            log.warn("[MCP Registry] reason=canonical_target_mismatch");
            return governedError("MCP_CANONICAL_TARGET_MISMATCH");
        }

        GovernedMcpHttpTransport governed = governedCallBindings.get(serverName);
        if (governed == null) {
            log.warn("[MCP Registry] reason=governed_server_not_bound");
            return governedError("MCP_GOVERNED_SERVER_NOT_BOUND");
        }

        try {
            String argumentsJson = MAPPER.writeValueAsString(args == null ? Map.of() : args);
            String message = McpTool.toJsonRpcMessage(
                    new McpTool.Input(serverName, toolName, argumentsJson),
                    executionContext.action().actionId());
            ToolContext context = new ToolContext(executionContext.action().agentId(), null, "");
            GovernedMcpHttpTransport.ExecutionResult result = governed.execute(
                    executionContext.action(), message, context,
                    executionContext.permissionChecker(), executionContext.delegationContext(),
                    executionContext.evidenceContext());
            if (!result.success()) {
                log.warn("[MCP Registry] reason=governed_call_rejected code={}",
                        safeReason(result.reasonCode()));
                return governedError("MCP_GOVERNED_CALL_REJECTED:" + safeReason(result.reasonCode()));
            }
            return legacyResult(result);
        } catch (Exception failure) {
            log.warn("[MCP Registry] reason=governed_call_failed class={}",
                    failure.getClass().getSimpleName());
            return governedError("MCP_GOVERNED_CALL_FAILED");
        }
    }

    private static boolean targetMatchesCall(String target, String serverName, String toolName) {
        return target != null && target.equals("mcp://" + serverName + "/" + toolName);
    }

    private static Object governedError(String code) {
        return Map.of("error", code);
    }

    private Object legacyResult(GovernedMcpHttpTransport.ExecutionResult result) {
        if (result.duplicate()) {
            return Map.of("status", "replayed");
        }
        String response = result.mcpResult().message();
        try {
            JsonNode parsed = MAPPER.readTree(response);
            if (parsed != null && parsed.isObject()) {
                return MAPPER.treeToValue(parsed, Map.class);
            }
        } catch (Exception ignored) {
            // HTTP facades intentionally return a stable acknowledgement, not
            // a raw response body; keep the compatibility shape bounded.
        }
        return Map.of("status", "dispatched");
    }

    private static String safeReason(String reason) {
        return reason != null && reason.matches("[A-Za-z0-9_:-]{1,128}")
                ? reason : "mcp_execution_rejected";
    }

    /**
     * Compatibility listTools() is deliberately fail-closed.  The old
     * signature has no Run/identity/delegation/evidence context, so it must
     * not read a client or send a discovery request.
     */
    public Object listTools(String serverName) {
        log.warn("[MCP Registry] reason=MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED");
        return Map.of("error", "MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED");
    }

    /**
     * Canonical tools/list discovery through an explicitly bound fixed client.
     * The compatibility tool catalog is updated only after the governed
     * operation succeeds; it remains a projection, not an authority.
     */
    public Object listToolsGoverned(String serverName,
                                    McpDiscoveryExecutionContext context) {
        if (serverName == null || serverName.isBlank()) {
            return Map.of("error", "MCP_DISCOVERY_SERVER_INVALID");
        }
        if (context == null) {
            return Map.of("error", "MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED");
        }
        if (!serverName.equals(context.serverName())) {
            return Map.of("error", "MCP_DISCOVERY_SERVER_CONTEXT_MISMATCH");
        }
        GovernedMcpToolDiscovery discovery = governedDiscoveryBindings.get(serverName);
        if (discovery == null) {
            log.warn("[MCP Registry] reason=MCP_DISCOVERY_SERVER_NOT_BOUND");
            return Map.of("error", "MCP_DISCOVERY_SERVER_NOT_BOUND");
        }

        GovernedMcpToolDiscovery.DiscoveryResult result = discovery.execute(context);
        if (!result.success()) {
            return Map.of("error", safeReason(result.reasonCode()));
        }
        McpConnection conn = connections.get(serverName);
        try {
            JsonNode parsed = MAPPER.readTree(result.json());
            syncToolsFromResult(serverName, conn, parsed);
            return parsed == null || !parsed.isObject()
                    ? Map.of("error", "MCP_DISCOVERY_RESPONSE_INVALID")
                    : MAPPER.treeToValue(parsed, Map.class);
        } catch (Exception e) {
            log.warn("[MCP Registry] reason=MCP_DISCOVERY_RESPONSE_INVALID");
            return Map.of("error", "MCP_DISCOVERY_RESPONSE_INVALID");
        }
    }

    /** P4 capability discovery; missing explicit gateway is a structured denial. */
    public GovernedMcpGateway.DiscoveryResult discoverCapabilitiesGoverned(
            String serverName, McpDiscoveryExecutionContext context) {
        if (serverName == null || serverName.isBlank()) {
            return GovernedMcpGateway.DiscoveryResult.rejected("MCP_DISCOVERY_SERVER_INVALID");
        }
        GovernedMcpGateway gateway = governedGatewayBindings.get(serverName);
        if (gateway == null) {
            return GovernedMcpGateway.DiscoveryResult.rejected("MCP_GATEWAY_NOT_BOUND");
        }
        return gateway.discover(context);
    }

    /** P4 governed call; this method has no client or tool fallback. */
    public GovernedMcpGateway.ExecutionResult executeGoverned(
            String serverName, GovernedMcpGateway.ExecutionRequest request) {
        if (serverName == null || serverName.isBlank()) {
            return GovernedMcpGateway.ExecutionResult.rejected("MCP_SERVER_INVALID");
        }
        GovernedMcpGateway gateway = governedGatewayBindings.get(serverName);
        if (gateway == null) {
            return GovernedMcpGateway.ExecutionResult.rejected("MCP_GATEWAY_NOT_BOUND");
        }
        return gateway.execute(request);
    }

    private void syncToolsFromResult(String serverName, McpConnection conn, JsonNode result) {
        if (conn == null || result == null || !result.has("tools") || !result.get("tools").isArray()) {
            return;
        }
        for (JsonNode toolNode : result.get("tools")) {
            String name = toolNode.path("name").asText();
            if (name.isBlank()) continue;
            String desc = toolNode.path("description").asText("");
            String schema = toolNode.path("inputSchema").toString();
            JsonNode ann = toolNode.path("annotations");
            ActionTier tier = ActionTier.fromString(ann.path("tier").asText(""));
            Urgency urgency = Urgency.fromString(ann.path("urgency").asText(""));
            boolean exists = conn.tools().stream().anyMatch(t -> t.name().equals(name));
            if (!exists) conn.addTool(new McpToolDef(name, desc, schema, serverName, tier, urgency));
        }
    }
}
