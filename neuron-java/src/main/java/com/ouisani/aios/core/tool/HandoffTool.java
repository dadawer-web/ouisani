package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handoff 工具 — LLM 驱动的 Agent 切换。
 * <p>
 * 参考 OpenAI Agents Python 的 Handoff 设计：当当前 Agent 无法处理用户请求时，
 * LLM 自主决定调用此工具，将控制权移交给另一个更合适的 Agent。
 * <p>
 * 与 DAG 拓扑互补：
 * <ul>
 *   <li>DAG 拓扑：编译时确定的确定性流水线，WorkflowEngine 按拓扑顺序执行</li>
 *   <li>Handoff：运行时 LLM 自主决策的探索性切换，适用于不确定性任务</li>
 * </ul>
 * <p>
 * Handoff 不终止当前 Agent 的执行循环。它只是：
 * <ol>
 *   <li>向目标 Agent 发送 TASK_ASSIGN 消息（异步触发目标 Agent 执行）</li>
 *   <li>记录 Handoff 历史（供审计与可视化）</li>
 *   <li>广播 sys.agent.handoff 事件（供前端大屏渲染动效）</li>
 *   <li>当前 Agent 收到 handoff 确认后继续执行</li>
 * </ol>
 * <p>
 * OS 类比：相当于 Linux 的信号投递 + 上下文传递 —
 * 当前进程不退出，而是向目标进程发送任务并附带环境变量（context summary）。
 */
public class HandoffTool implements Tool<HandoffInput> {

    private static final Logger log = LoggerFactory.getLogger(HandoffTool.class);

    /** 工具名称 — 全局唯一，LLM 调用时的标识符 */
    public static final String TOOL_NAME = "transfer_to_agent";

    /** Retained channel name for old consumers; canonical events are published by the message service. */
    public static final String HANDOFF_EVENT_CHANNEL = "sys.agent.handoff";

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public String description() {
        // 动态描述：包含可用目标列表，供 LLM 决策
        return HandoffManager.instance().generateToolDescription();
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\","
                + "\"properties\":{"
                + "\"target_agent\":{\"type\":\"string\",\"description\":\"目标 Agent 的角色或 ID\"},"
                + "\"reason\":{\"type\":\"string\",\"description\":\"切换原因\"},"
                + "\"context_summary\":{\"type\":\"string\",\"description\":\"传递给目标 Agent 的上下文摘要\"}"
                + "},"
                + "\"required\":[\"target_agent\",\"reason\"]}";
    }

    @Override
    public ToolOutput call(HandoffInput input, ToolContext context) {
        if (context == null || context.messageContext() == null) {
            log.warn("[HandoffTool] canonical message context missing; legacy dispatch denied");
            return ToolOutput.fail("MESSAGE_CONTEXT_MISSING");
        }
        if (context.messageContext().handoffScope() == null
                || context.messageContext().delegationId() == null) {
            log.warn("[HandoffTool] handoff scope/delegation missing; denied");
            return ToolOutput.fail("HANDOFF_AUTHORITY_MISSING");
        }
        String sourceAgentId = context.agentId();
        String targetKey = input.getTargetAgent();
        try {
            if (!context.messageContext().fromAgentInstanceId().value().equals(sourceAgentId)) {
                log.warn("[HandoffTool] source AgentInstance does not match ToolContext agent");
                return ToolOutput.fail("MESSAGE_SOURCE_ID_MISMATCH");
            }
            if (!context.messageContext().handoffScope().expiresAt().isAfter(java.time.Instant.now())) {
                return ToolOutput.fail("MESSAGE_HANDOFF_EXPIRED");
            }
            StableId targetAgentId = new StableId(targetKey);
            var envelope = context.messageContext().handoff(targetAgentId);
            ToolMessageContext.SendResult result = context.messageContext().sender().send(envelope);
            if (result == null) return ToolOutput.fail("MESSAGE_SEND_RESULT_MISSING");
            return switch (result.outcome()) {
                case SENT -> ToolOutput.ok("Handoff 已进入 canonical message boundary\nmessageId: "
                        + envelope.messageId().value());
                case DUPLICATE -> ToolOutput.ok("Handoff 已幂等确认\nreason: " + result.reasonCode()
                        + "\nmessageId: " + envelope.messageId().value());
                case REJECTED, DELIVERY_FAILED -> ToolOutput.fail(result.reasonCode());
            };
        } catch (IllegalArgumentException invalidContext) {
            log.warn("[HandoffTool] canonical handoff context rejected: {}", invalidContext.getMessage());
            return ToolOutput.fail("HANDOFF_CONTEXT_INVALID");
        } catch (RuntimeException failure) {
            log.warn("[HandoffTool] canonical handoff send failed: {}", failure.getClass().getSimpleName());
            return ToolOutput.fail("HANDOFF_SEND_FAILED");
        }
    }

    @Override
    public boolean readOnly() {
        // Handoff 会触发目标 Agent 执行任务，属于有副作用的操作
        return false;
    }

    @Override
    public String prompt() {
        return "使用 transfer_to_agent 工具将控制权移交给另一个更合适的 Agent。"
                + "当当前 Agent 无法处理用户请求，或认为另一个 Agent 更适合处理时调用此工具。"
                + "target_agent 指定目标 Agent 的角色或 ID，"
                + "reason 说明切换原因，"
                + "context_summary 提供传递给目标 Agent 的上下文摘要。"
                + "调用后当前 Agent 不会终止，目标 Agent 将异步处理任务。";
    }

}
