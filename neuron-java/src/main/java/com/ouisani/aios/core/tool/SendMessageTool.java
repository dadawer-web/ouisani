package com.ouisani.aios.core.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 多代理团队通信工具 — 对标 Claude Code 的 SendMessageTool.ts。
 * <p>
 * 允许 Agent 向团队中的其他 Agent 发送消息，支持：
 * - 定向发送：指定接收者名称，通过 {@code agent.message.{to}} 频道路由
 * - 广播发送：to 为 "*" 时，通过 {@code agent.broadcast} 频道向所有 Agent 广播
 * <p>
 * OS 类比：相当于 Linux 的 kill / sigqueue 系统调用 —
 * 向指定进程（定向）或进程组（广播）发送信号（消息）。
 * 接收方通过 EventBus 订阅对应频道来处理消息。
 */
public class SendMessageTool implements Tool<SendMessageTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(SendMessageTool.class);

    /**
     * 消息工具输入参数。
     *
     * @param to      接收者名称，"*" 表示广播给所有 Agent
     * @param message 消息内容
     * @param summary 5-10 词的消息摘要，供接收方快速理解消息意图
     */
    public record Input(
            String to,
            String message,
            String summary
    ) implements ToolInput {

        public Input {
            if (to == null || to.isBlank()) throw new IllegalArgumentException("to 不能为空");
            if (message == null || message.isBlank()) throw new IllegalArgumentException("message 不能为空");
            if (summary == null) summary = "";
        }

        @Override
        public String toJson() {
            return "{\"to\":\"" + to.replace("\"", "\\\"")
                    + "\",\"message\":\"" + message.replace("\"", "\\\"")
                    + "\",\"summary\":\"" + summary.replace("\"", "\\\"") + "\"}";
        }
    }

    @Override
    public String name() {
        return "send_message";
    }

    @Override
    public String description() {
        return "多代理团队通信工具";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\","
                + "\"properties\":{"
                + "\"to\":{\"type\":\"string\",\"description\":\"接收者名称，\\\"*\\\" 表示广播给所有 Agent\"},"
                + "\"message\":{\"type\":\"string\",\"description\":\"消息内容\"},"
                + "\"summary\":{\"type\":\"string\",\"description\":\"5-10 词的消息摘要，供接收方快速理解消息意图\"}"
                + "},"
                + "\"required\":[\"to\",\"message\"]}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (context == null || context.messageContext() == null) {
            log.warn("[SendMessageTool] canonical message context missing; legacy dispatch denied");
            return ToolOutput.fail("MESSAGE_CONTEXT_MISSING");
        }
        String from = context.agentId();
        String to = input.to();
        String message = input.message();
        String summary = input.summary();

        if ("*".equals(to)) {
            // A wildcard has no stable canonical recipient set.  Do not
            // silently recreate the old broadcast side effect.
            log.warn("[SendMessageTool] wildcard target has no canonical recipient scope; denied");
            return ToolOutput.fail("MESSAGE_BROADCAST_SCOPE_MISSING");
        }

        try {
            if (!context.messageContext().fromAgentInstanceId().value().equals(from)) {
                log.warn("[SendMessageTool] source AgentInstance does not match ToolContext agent");
                return ToolOutput.fail("MESSAGE_SOURCE_ID_MISMATCH");
            }
            com.ouisani.aios.core.controlplane.domain.common.StableId target =
                    new com.ouisani.aios.core.controlplane.domain.common.StableId(to);
            com.ouisani.aios.core.controlplane.domain.message.ControlPayload payload =
                    new com.ouisani.aios.core.controlplane.domain.message.ControlPayload(
                            summary.isBlank() ? "STATUS_UPDATE" : summary, message);
            com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope envelope =
                    context.messageContext().control(target, payload);
            ToolMessageContext.SendResult result = context.messageContext().sender().send(envelope);
            if (result == null) return ToolOutput.fail("MESSAGE_SEND_RESULT_MISSING");
            return switch (result.outcome()) {
                case SENT -> ToolOutput.ok("消息已进入 canonical message boundary\nmessageId: "
                        + envelope.messageId().value());
                case DUPLICATE -> ToolOutput.ok("消息已幂等确认\nreason: " + result.reasonCode()
                        + "\nmessageId: " + envelope.messageId().value());
                case REJECTED, DELIVERY_FAILED -> ToolOutput.fail(result.reasonCode());
            };
        } catch (IllegalArgumentException invalidContext) {
            log.warn("[SendMessageTool] canonical message context rejected: {}", invalidContext.getMessage());
            return ToolOutput.fail("MESSAGE_CONTEXT_INVALID");
        } catch (RuntimeException failure) {
            log.warn("[SendMessageTool] canonical message send failed: {}", failure.getClass().getSimpleName());
            return ToolOutput.fail("MESSAGE_SEND_FAILED");
        }

    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public String prompt() {
        return "使用 send_message 向团队中的其他 Agent 发送消息。"
                + "to 指定接收者名称（\"*\" 表示广播），"
                + "message 为消息内容，"
                + "summary 为 5-10 词的消息摘要。";
    }
}
