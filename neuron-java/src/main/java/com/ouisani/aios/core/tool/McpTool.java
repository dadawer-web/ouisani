package com.ouisani.aios.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.McpToolExecutionContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;

/**
 * MCP 工具调用 — 通过 MCP (Model Context Protocol) 协议调用外部工具。
 * <p>
 * 通过构造时注入的受治理 MCP HTTP facade，将工具调用请求
 * 路由到固定服务器并返回结果。默认构造器没有服务器绑定，因而 fail-closed。
 * <p>
 * OS 类比：相当于 Linux 的 ioctl 系统调用 — 对已注册的设备驱动
 * （MCP 服务器）发送控制命令（工具调用），由驱动程序负责具体执行。
 * <p>
 * 调用流程：
 * 1. 从 ToolContext 读取显式的 Action/Delegation/Evidence context
 * 2. 从构造时固定的 server → GovernedMcpHttpTransport 绑定中选择 facade
 * 3. 由 facade 完成 ActionGate、digest、Action Ledger 和 Evidence 写回
 * 4. 返回脱敏的结构化结果
 */
public class McpTool implements Tool<McpTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(McpTool.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Map<String, GovernedMcpHttpTransport> governedTransports;

    /**
     * Compatibility constructor.  It intentionally has no registry fallback;
     * an unbound legacy caller is rejected before any MCP request is sent.
     */
    public McpTool() {
        this(Map.of());
    }

    /**
     * Explicit composition for migrated callers.  The map is a fixed server
     * name to fixed governed facade binding; it is never resolved dynamically
     * from {@link com.ouisani.aios.core.mcp.McpClientRegistry}.
     */
    public McpTool(Map<String, GovernedMcpHttpTransport> governedTransports) {
        if (governedTransports == null) {
            throw new IllegalArgumentException("MCP governed transport map must not be null");
        }
        governedTransports.forEach((server, facade) -> {
            if (server == null || server.isBlank()) {
                throw new IllegalArgumentException("MCP governed server binding is invalid");
            }
            Objects.requireNonNull(facade, "MCP governed transport must not be null");
        });
        this.governedTransports = Map.copyOf(governedTransports);
    }

    /**
     * 工具输入参数。
     *
     * @param server_name MCP 服务器名称（在 McpClientRegistry 中注册的标识）
     * @param tool_name   要调用的工具名称（MCP 服务器暴露的工具名）
     * @param arguments   工具调用参数，JSON 字符串格式
     */
    public record Input(
            String server_name,
            String tool_name,
            String arguments
    ) implements ToolInput {

        public Input {
            if (server_name == null || server_name.isBlank()) {
                throw new IllegalArgumentException("server_name 不能为空");
            }
            if (tool_name == null || tool_name.isBlank()) {
                throw new IllegalArgumentException("tool_name 不能为空");
            }
            if (arguments == null) {
                arguments = "{}";
            }
        }

        @Override
        public String toJson() {
            return "{\"server_name\":\"" + server_name.replace("\"", "\\\"")
                    + "\",\"tool_name\":\"" + tool_name.replace("\"", "\\\"")
                    + "\",\"arguments\":" + arguments + "}";
        }
    }

    @Override
    public String name() {
        return "mcp";
    }

    @Override
    public String description() {
        return "MCP (Model Context Protocol) 工具调用";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\","
                + "\"properties\":{"
                + "\"server_name\":{\"type\":\"string\",\"description\":\"MCP 服务器名称\"},"
                + "\"tool_name\":{\"type\":\"string\",\"description\":\"要调用的 MCP 工具名称\"},"
                + "\"arguments\":{\"type\":\"string\",\"description\":\"工具调用参数（JSON 字符串格式）\"}"
                + "},"
                + "\"required\":[\"server_name\",\"tool_name\"]}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) {
            return ToolOutput.fail("MCP_INPUT_REQUIRED");
        }

        McpToolExecutionContext executionContext = context == null
                ? null : context.mcpExecutionContext();
        if (executionContext == null) {
            log.warn("[McpTool] reason=governance_context_required");
            return ToolOutput.fail("MCP_GOVERNANCE_CONTEXT_REQUIRED");
        }

        GovernedMcpHttpTransport governed = governedTransports.get(input.server_name());
        if (governed == null) {
            log.warn("[McpTool] reason=governed_server_not_bound");
            return ToolOutput.fail("MCP_GOVERNED_SERVER_NOT_BOUND");
        }

        try {
            // Validate the argument object before creating the canonical MCP request.
            MAPPER.readValue(input.arguments(), new TypeReference<Map<String, Object>>() {});
            String message = toJsonRpcMessage(input, executionContext.action().actionId());
            GovernedMcpHttpTransport.ExecutionResult result = governed.execute(
                    executionContext.action(), message, context,
                    executionContext.permissionChecker(), executionContext.delegationContext(),
                    executionContext.evidenceContext());
            if (!result.success()) {
                return ToolOutput.fail("MCP_GOVERNED_CALL_REJECTED:" + result.reasonCode());
            }
            return ToolOutput.ok(result.mcpResult().message());

        } catch (Exception e) {
            log.warn("[McpTool] reason=governed_call_failed class={}",
                    e.getClass().getSimpleName());
            return ToolOutput.fail("MCP_GOVERNED_CALL_FAILED");
        }
    }

    /**
     * Creates the stable JSON-RPC message used by the governed caller path.
     * The request id is an action-bound identifier, never a secret.
     */
    public static String toJsonRpcMessage(Input input, String requestId) {
        Objects.requireNonNull(input, "MCP input must not be null");
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("MCP request id must not be blank");
        }
        try {
            JsonNode arguments = MAPPER.readTree(input.arguments());
            if (arguments == null || !arguments.isObject()) {
                throw new IllegalArgumentException("MCP arguments must be a JSON object");
            }
            ObjectNode request = MAPPER.createObjectNode();
            request.put("jsonrpc", "2.0");
            request.put("id", requestId);
            request.put("method", "tools/call");
            ObjectNode params = request.putObject("params");
            params.put("name", input.tool_name());
            params.set("arguments", arguments);
            return MAPPER.writeValueAsString(request);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("MCP arguments JSON is invalid", e);
        }
    }

    @Override
    public boolean readOnly() {
        // MCP 工具可能是读操作也可能是写操作，保守起见返回 false
        return false;
    }

    @Override
    public String prompt() {
        return "使用 mcp 工具调用 MCP (Model Context Protocol) 服务器上的工具。"
                + "需要指定 server_name（服务器名称）、tool_name（工具名称）和 arguments（JSON 格式参数）。"
                + "确保目标 MCP 服务器已注册且处于连接状态。";
    }
}
