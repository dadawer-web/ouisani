package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.McpToolExecutionContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 动态 MCP 工具 — 将单个 MCP 服务器工具包装为带强类型 I/O 契约的 Tool。
 * <p>
 * 借鉴 Apix 的 {@code mcp_tool.py} 中将 MCP 工具视为普通 Tool 挂载的设计，
 * 并增强为<b>每个 MCP 工具独立注册</b>到 ToolRegistry，携带 I/O 端口契约。
 * <p>
 * <b>与 {@link McpTool} 的区别</b>：
 * <ul>
 *   <li>{@code McpTool} — 统一调度器（黑盒），所有 MCP 调用走一个 "mcp" 工具入口，
 *       LLM 需要指定 server_name + tool_name，无 I/O 契约</li>
 *   <li>{@code DynamicMcpTool} — 每个 MCP 工具独立注册为 {@code mcp__{server}__{tool}}，
 *       从 inputSchema 自动推导 InputPort，LLM 可像调用原生工具一样调用，
 *       支持 DAG 流水线类型校验</li>
 * </ul>
 * <p>
 * <b>I/O 契约推导</b>：
 * <ul>
 *   <li>InputPort：从 MCP 工具的 {@code inputSchema.properties} 自动推导，
 *       每个属性对应一个 Port，dataType 映射为 DataTypes 中的标准类型</li>
 *   <li>OutputPort：单端口 {@code result}，dataType 为 {@code any}（MCP 不定义输出 schema）</li>
 * </ul>
 * <p>
 * <b>OS 类比</b>：相当于 Linux 的 {@code modprobe} — 加载内核模块（MCP 工具）后，
 * 模块自动注册自己的设备接口（I/O 端口），用户态程序通过标准接口调用。
 *
 * @see McpToolBridge
 * @see McpTool
 */
public class DynamicMcpTool implements Tool<DynamicMcpTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(DynamicMcpTool.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String toolName;
    private final String fullToolName;
    private final String serverName;
    private final String description;
    private final String inputSchemaJson;
    private final List<Port> inputPorts;
    private final List<Port> outputPorts;
    private final GovernedMcpHttpTransport governedTransport;

    /**
     * 创建动态 MCP 工具。
     *
     * @param serverName     MCP 服务器名
     * @param toolName       工具名（MCP 服务器暴露的名称）
     * @param description    工具描述
     * @param inputSchemaJson 输入 schema（JSON Schema 格式字符串）
     */
    public DynamicMcpTool(String serverName, String toolName, String description, String inputSchemaJson) {
        this(serverName, toolName, description, inputSchemaJson, null);
    }

    /**
     * Creates a dynamic MCP tool with an explicitly fixed governed transport.
     * The transport is bound when the tool is composed; it is never looked up
     * from {@code McpClientRegistry} during {@link #call(Input, ToolContext)}.
     *
     * @param serverName       fixed MCP server name
     * @param toolName         fixed MCP tool name
     * @param description      tool description
     * @param inputSchemaJson  input schema (JSON Schema string)
     * @param governedTransport durable MCP governance facade for this server
     */
    public DynamicMcpTool(String serverName, String toolName, String description,
                          String inputSchemaJson,
                          GovernedMcpHttpTransport governedTransport) {
        this.serverName = serverName;
        this.toolName = toolName;
        this.fullToolName = "mcp__" + serverName + "__" + toolName;
        this.description = description != null ? description : "MCP tool: " + toolName;
        this.inputSchemaJson = inputSchemaJson != null ? inputSchemaJson : "{}";
        this.inputPorts = deriveInputPorts(this.inputSchemaJson);
        this.outputPorts = List.of(new Port("result", DataTypes.ANY, "MCP 工具返回结果"));
        this.governedTransport = governedTransport;
    }

    /**
     * 从 JSON Schema 推导输入端口 — 将每个 property 映射为一个 Port。
     */
    private static List<Port> deriveInputPorts(String schemaJson) {
        List<Port> ports = new ArrayList<>();
        try {
            JsonNode schema = MAPPER.readTree(schemaJson);
            JsonNode properties = schema.path("properties");
            JsonNode required = schema.path("required");

            if (properties.isObject()) {
                properties.fields().forEachRemaining(entry -> {
                    String propName = entry.getKey();
                    JsonNode propDef = entry.getValue();
                    String propType = mapJsonSchemaType(propDef.path("type").asText("string"));
                    String propDesc = propDef.path("description").asText("");
                    boolean isRequired = required.isArray() && containsText(required, propName);
                    ports.add(new Port(propName, propType, propDesc, isRequired));
                });
            }
        } catch (Exception e) {
            log.warn("[DynamicMcpTool] 输入端口推导失败，使用通用端口: error={}", e.getMessage());
            ports.add(new Port("arguments", DataTypes.ANY, "工具参数（JSON）"));
        }
        return ports;
    }

    /** JSON Schema 类型 → DataTypes 映射 */
    private static String mapJsonSchemaType(String jsonType) {
        return switch (jsonType) {
            case "string" -> DataTypes.PLAIN_TEXT;
            case "number", "integer" -> DataTypes.PLAIN_TEXT;
            case "boolean" -> DataTypes.PLAIN_TEXT;
            case "object" -> DataTypes.JSON_DATA;
            case "array" -> DataTypes.STRING_LIST;
            default -> DataTypes.ANY;
        };
    }

    private static boolean containsText(JsonNode array, String text) {
        for (JsonNode node : array) {
            if (text.equals(node.asText())) return true;
        }
        return false;
    }

    // ════════════════════════════════════════════════════════════════
    //  Tool 接口实现
    // ════════════════════════════════════════════════════════════════

    @Override
    public String name() {
        return fullToolName;
    }

    @Override
    public String description() {
        return description + " (via MCP server: " + serverName + ")";
    }

    @Override
    public String inputSchema() {
        return inputSchemaJson;
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) {
            return ToolOutput.fail("MCP_DYNAMIC_INPUT_REQUIRED");
        }
        McpToolExecutionContext executionContext = context == null
                ? null : context.mcpExecutionContext();
        if (executionContext == null) {
            log.warn("[DynamicMcpTool] reason=governance_context_required");
            return ToolOutput.fail("MCP_DYNAMIC_GOVERNANCE_CONTEXT_REQUIRED");
        }
        if (governedTransport == null) {
            log.warn("[DynamicMcpTool] reason=governed_transport_not_bound");
            return ToolOutput.fail("MCP_DYNAMIC_GOVERNED_TRANSPORT_NOT_BOUND");
        }

        try {
            // The server and tool are fixed by construction.  Only the input
            // object is supplied by the caller; the facade performs the
            // canonical digest, gate, ledger and evidence checks.
            String message = McpTool.toJsonRpcMessage(
                    new McpTool.Input(serverName, toolName, input.arguments()),
                    executionContext.action().actionId());
            GovernedMcpHttpTransport.ExecutionResult result = governedTransport.execute(
                    executionContext.action(), message, context,
                    executionContext.permissionChecker(), executionContext.delegationContext(),
                    executionContext.evidenceContext());
            if (!result.success()) {
                return ToolOutput.fail("MCP_DYNAMIC_GOVERNED_CALL_REJECTED:" + result.reasonCode());
            }
            return ToolOutput.ok(result.mcpResult().message());
        } catch (IllegalArgumentException failure) {
            log.warn("[DynamicMcpTool] reason=invalid_input class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("MCP_DYNAMIC_INPUT_INVALID");
        } catch (RuntimeException failure) {
            log.warn("[DynamicMcpTool] reason=governed_call_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("MCP_DYNAMIC_GOVERNED_CALL_FAILED");
        }
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public String prompt() {
        return "MCP 工具 '" + toolName + "' (服务器: " + serverName + ")。"
                + " 参数格式: JSON 字符串，包含工具所需的输入参数。";
    }

    // ── 强类型 I/O 契约 ──

    @Override
    public List<Port> inputPorts() {
        return inputPorts;
    }

    @Override
    public List<Port> outputPorts() {
        return outputPorts;
    }

    /**
     * 工具输入参数。
     *
     * @param arguments JSON 字符串格式的工具参数
     */
    public record Input(String arguments) implements ToolInput {
        public Input {
            if (arguments == null) arguments = "{}";
        }

        @Override
        public String toJson() {
            return "{\"arguments\":" + arguments + "}";
        }
    }

    /** 获取 MCP 服务器名 */
    public String serverName() {
        return serverName;
    }

    /** 获取原始工具名 */
    public String originalToolName() {
        return toolName;
    }
}
