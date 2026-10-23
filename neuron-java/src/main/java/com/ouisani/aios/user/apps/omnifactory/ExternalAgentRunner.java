package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.ProcessPriority;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TaskPayload;
import com.ouisani.aios.user.sdk.AbstractAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Objects;

/**
 * 外部 Agent 运行器 — 借鉴 OmniGent 的 Runner Pattern。
 * <p>
 * 将外部成熟的 Agent CLI（如 Claude Code、Codex CLI、SWE-agent、Aider 等）
 * 包装成 AIOS 内部的 Agent 节点，统一接入会话总线和 WorkflowContext。
 * <p>
 * 机制：
 * 1. WorkflowEngine 执行 executor="external" 的节点时，创建 ExternalAgentRunner
 * 2. Runner 在工作目录中启动外部 Agent CLI 进程
 * 3. 通过 stdin/stdout 桥接，将节点 prompt 发送给外部 Agent
 * 4. 收集外部 Agent 的 stdout 输出
 * 5. 将输出写入 WorkflowContext，完成 DAG 数据流
 * <p>
 * OS 类比：Linux 的 compat 层 — 内核可以运行非原生 ABI 的二进制程序
 * （如 Linux 运行 Windows 程序通过 Wine，AIOS 运行 Claude Code 通过 ExternalAgentRunner）。
 * <p>
 * 支持的外部 Agent：
 * <ul>
 *   <li>claude-code — Anthropic 的 Claude Code CLI</li>
 *   <li>codex — OpenAI 的 Codex CLI</li>
 *   <li>swe-agent — SWE-agent 框架</li>
 *   <li>aider — AI pair programming</li>
 *   <li>custom — 自定义命令</li>
 * </ul>
 */
public class ExternalAgentRunner extends AbstractAgent {

    private static final Logger log = LoggerFactory.getLogger(ExternalAgentRunner.class);

    /** 默认超时时间（秒） */
    private static final int DEFAULT_TIMEOUT_SECONDS = 300;

    /** 最大输出长度 */
    private static final int MAX_OUTPUT_LENGTH = 50000;

    private final WorkflowNode node;
    private final WorkflowContext context;
    private final ExternalAgentExecutionBoundary executionBoundary;

    public ExternalAgentRunner(WorkflowNode node, WorkflowContext context) {
        this(node, context, "external_" + node.instanceId() + "_" + System.currentTimeMillis(),
                ExternalAgentExecutionBoundary.failClosed());
    }

    /** Canonical Run identity used by the WorkflowEngine compatibility leaf. */
    public ExternalAgentRunner(WorkflowNode node, WorkflowContext context, String agentId) {
        this(node, context, agentId, ExternalAgentExecutionBoundary.failClosed());
    }

    /**
     * Explicit execution boundary for a caller that has a complete canonical
     * Action/Delegation/Policy/Approval context.  The source-compatible
     * constructors intentionally inject a fail-closed boundary: an external
     * CLI is an experimental Process side effect and must not be started by
     * the legacy WorkflowEngine path without a composed governance service.
     */
    public ExternalAgentRunner(WorkflowNode node, WorkflowContext context, String agentId,
                               ExternalAgentExecutionBoundary executionBoundary) {
        super(agentId, ProcessPriority.NORMAL, 100000);
        this.node = Objects.requireNonNull(node, "external agent node must not be null");
        this.context = Objects.requireNonNull(context, "external agent context must not be null");
        this.executionBoundary = Objects.requireNonNull(executionBoundary,
                "external agent execution boundary must not be null");
    }

    @Override
    protected void onStart() {
        // 不使用 onStart，逻辑在 handleTask 中
    }

    @Override
    protected void handleTask(Object rawPayload) {
        if (!(rawPayload instanceof TaskPayload payload)) {
            log.error("[ExternalAgentRunner] 无效的 payload 类型: {}", rawPayload.getClass());
            return;
        }

        WorkflowNode taskNode = payload.node();
        log.info("[ExternalAgentRunner] 启动外部 Agent: node={}, executor={}",
                taskNode.instanceId(), taskNode.executor());

        try {
            // 1. 解析外部 Agent 配置
            ExternalAgentConfig config = parseConfig(taskNode);

            // 2. 构建 prompt（解析 Dify 变量）
            String prompt = buildPrompt(taskNode, config);

            // 3. The boundary owns prompt staging and Process creation.  The
            // legacy constructors inject DENY, so no file or process side
            // effect occurs until a canonical caller explicitly composes a
            // governed boundary.
            String output = executionBoundary.execute(new ExternalAgentExecutionBoundary.Request(
                    config.agentType, config.command, config.workingDir, config.timeoutSeconds,
                    config.envVars, config.outputFormat, config.usePromptFile,
                    config.promptFileName, prompt));

            // 6. 解析输出并写入 WorkflowContext
            Map<String, Object> outputs = parseOutput(output, config);
            context.commitNodeOutput(taskNode.instanceId(), outputs);

            // 7. 写入 VariablePool
            for (Map.Entry<String, Object> entry : outputs.entrySet()) {
                com.ouisani.aios.core.ipc.VariablePool.getInstance().set(
                    com.ouisani.aios.core.ipc.VariablePool.Scope.TASK,
                    taskNode.instanceId(), entry.getKey(), entry.getValue()
                );
            }

            log.info("[ExternalAgentRunner] 外部 Agent 完成: node={}, outputKeys={}",
                    taskNode.instanceId(), outputs.keySet());

            // 8. 签收回执
            payload.completionReceipt().complete(null);

        } catch (Exception e) {
            log.error("[ExternalAgentRunner] 外部 Agent 执行失败: node={}, error={}",
                    taskNode.instanceId(), e.getMessage(), e);
            payload.completionReceipt().completeExceptionally(e);
        }
    }

    @Override
    protected void onMessage(String msg) {
        // 外部 Agent 不处理消息
    }

    // ════════════════════════════════════════════════════════════════
    //  配置解析
    // ════════════════════════════════════════════════════════════════

    /**
     * 外部 Agent 配置。
     */
    public static class ExternalAgentConfig {
        /** Agent 类型：claude-code / codex / swe-agent / aider / custom */
        public String agentType;
        /** 要执行的命令（custom 模式下直接使用） */
        public String command;
        /** 工作目录 */
        public String workingDir;
        /** 超时时间（秒） */
        public int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        /** 额外环境变量 */
        public Map<String, String> envVars = new ConcurrentHashMap<>();
        /** 输出格式：raw / json / markdown */
        public String outputFormat = "raw";
        /** 是否将 prompt 写入文件（避免 stdin 超长） */
        public boolean usePromptFile = true;
        /** prompt 文件名 */
        public String promptFileName = ".aios_prompt.txt";
    }

    /**
     * 从 WorkflowNode 的 userParams 中解析外部 Agent 配置。
     */
    private ExternalAgentConfig parseConfig(WorkflowNode node) {
        ExternalAgentConfig config = new ExternalAgentConfig();
        Map<String, String> params = node.userParams();

        // Agent 类型：executor 格式为 "external:claude-code" 或直接 "external"
        String executor = node.executor();
        if (executor != null && executor.contains(":")) {
            config.agentType = executor.substring(executor.indexOf(':') + 1);
        } else {
            config.agentType = params.getOrDefault("agentType", "custom");
        }

        // 命令
        config.command = params.get("command");

        // 工作目录
        config.workingDir = params.getOrDefault("workingDir",
                System.getProperty("user.home") + "/.aios/workspaces");

        // 超时
        String timeout = params.get("timeout");
        if (timeout != null) {
            try { config.timeoutSeconds = Integer.parseInt(timeout); }
            catch (NumberFormatException e) { /* 用默认值 */ }
        }

        // 输出格式
        config.outputFormat = params.getOrDefault("outputFormat", "raw");

        // prompt 文件
        config.usePromptFile = !"false".equalsIgnoreCase(params.get("usePromptFile"));
        config.promptFileName = params.getOrDefault("promptFileName", ".aios_prompt.txt");

        // 环境变量（格式：KEY=VALUE;KEY2=VALUE2）
        String envStr = params.get("env");
        if (envStr != null) {
            for (String pair : envStr.split(";")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    config.envVars.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }

        return config;
    }

    // ════════════════════════════════════════════════════════════════
    //  Prompt 构建
    // ════════════════════════════════════════════════════════════════

    /**
     * 构建发送给外部 Agent 的 prompt。
     * 解析 Dify 变量 {{nodeId.key}} 为实际值。
     */
    private String buildPrompt(WorkflowNode node, ExternalAgentConfig config) {
        StringBuilder prompt = new StringBuilder();

        // 节点角色描述
        String role = node.role();
        if (role != null && !role.isBlank()) {
            prompt.append("# Task: ").append(role).append("\n\n");
        }

        // 用户参数（解析变量）
        for (Map.Entry<String, String> entry : node.userParams().entrySet()) {
            String key = entry.getKey();
            // 跳过配置参数
            if (key.equals("command") || key.equals("workingDir") || key.equals("timeout") ||
                key.equals("outputFormat") || key.equals("usePromptFile") ||
                key.equals("promptFileName") || key.equals("env") || key.equals("agentType")) {
                continue;
            }
            String value = entry.getValue();
            // Dify 变量解析
            Object resolved = context.resolveValue(value);
            prompt.append(key).append(": ").append(resolved != null ? resolved : value).append("\n");
        }

        // 订阅的上游数据
        if (node.subscribeTopic() != null && !node.subscribeTopic().isBlank()) {
            prompt.append("\n## Input Data\n");
            String[] topics = node.subscribeTopic().split(",");
            for (String topic : topics) {
                topic = topic.trim();
                Object data = context.resolveValue("{{" + topic + "}}");
                if (data != null) {
                    prompt.append(topic).append(": ").append(data).append("\n");
                }
            }
        }

        return prompt.toString();
    }

    // ════════════════════════════════════════════════════════════════
    //  输出解析
    // ════════════════════════════════════════════════════════════════

    /**
     * 解析外部 Agent 的输出为结构化数据。
     */
    private Map<String, Object> parseOutput(String output, ExternalAgentConfig config) {
        Map<String, Object> outputs = new ConcurrentHashMap<>();

        switch (config.outputFormat) {
            case "json" -> {
                // 尝试从输出中提取 JSON
                String json = extractJson(output);
                if (json != null) {
                    try {
                        com.google.gson.Gson gson = new com.google.gson.Gson();
                        @SuppressWarnings("unchecked")
                        Map<String, Object> parsed = gson.fromJson(json, Map.class);
                        if (parsed != null) {
                            outputs.putAll(parsed);
                        }
                    } catch (Exception e) {
                        log.warn("[ExternalAgentRunner] JSON 解析失败，回退到 raw: {}", e.getMessage());
                        outputs.put("result", output);
                    }
                } else {
                    outputs.put("result", output);
                }
            }
            case "markdown" -> {
                outputs.put("result", output);
                outputs.put("markdown", output);
            }
            default -> {
                outputs.put("result", output);
                outputs.put("raw_output", output);
            }
        }

        // 元数据
        outputs.put("agent_type", config.agentType);
        outputs.put("output_length", output.length());

        return outputs;
    }

    /**
     * 从文本中提取 JSON 对象。
     */
    private String extractJson(String text) {
        int start = text.indexOf('{');
        if (start < 0) return null;
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return text.substring(start, i + 1);
            }
        }
        return null;
    }
}
