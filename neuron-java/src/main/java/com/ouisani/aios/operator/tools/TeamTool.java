package com.ouisani.aios.operator.tools;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamManager.*;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolMessageContext;
import com.ouisani.aios.core.tool.ToolOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 团队协作工具集 — 对标 oh-my-openagent 的 12 个 team_* 工具。
 * <p>
 * 将 Team Mode 的核心操作封装为 LLM 可调用的工具，
 * 大模型通过这些工具实现多 Agent 组队协作。
 * <p>
 * 支持的操作：
 * - create: 创建团队
 * - delete: 删除团队
 * - send_message: 发送团队消息（点对点/广播）
 * - task_create: 创建任务
 * - task_list: 列出任务
 * - task_update: 更新任务状态
 * - status: 查看团队状态
 * - shutdown_request: 请求关闭
 * - shutdown_approve: 批准关闭
 * - shutdown_reject: 拒绝关闭
 *
 * @see TeamManager
 */
public class TeamTool implements Tool<TeamTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(TeamTool.class);

    @Override
    public String name() { return "team"; }

    @Override
    public String description() {
        return "Multi-agent team collaboration tool. Supports: create, delete, send_message, "
                + "task_create, task_list, task_update, status, shutdown_request, shutdown_approve, shutdown_reject. "
                + "Use this to orchestrate multiple agents working together on complex tasks.";
    }

    @Override
    public String inputSchema() {
        return """
                {
                  "type": "object",
                  "properties": {
                    "action": {
                      "type": "string",
                      "enum": ["create", "delete", "send_message", "task_create", "task_list", "task_update", "status", "shutdown_request", "shutdown_approve", "shutdown_reject"],
                      "description": "Team operation to perform"
                    },
                    "team_name": { "type": "string", "description": "Team name" },
                    "agent_id": { "type": "string", "description": "Your agent ID" },
                    "target_id": { "type": "string", "description": "Target agent ID (for send_message) or '*' for broadcast" },
                    "member_ids": { "type": "string", "description": "Comma-separated member agent IDs (for create)" },
                    "objective": { "type": "string", "description": "Team objective (for create)" },
                    "message": { "type": "string", "description": "Message content (for send_message, shutdown_request/reject)" },
                    "task_id": { "type": "string", "description": "Task ID (for task_update)" },
                    "description": { "type": "string", "description": "Task description (for task_create)" },
                    "assignee_id": { "type": "string", "description": "Assignee agent ID (for task_create/task_update)" },
                    "task_status": { "type": "string", "enum": ["PENDING", "IN_PROGRESS", "COMPLETED", "FAILED", "CANCELLED"], "description": "New task status (for task_update)" },
                    "task_filter": { "type": "string", "enum": ["PENDING", "IN_PROGRESS", "COMPLETED", "FAILED", "CANCELLED"], "description": "Filter tasks by status (for task_list)" }
                  },
                  "required": ["action", "team_name", "agent_id"]
                }""";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        try {
            return switch (input.action()) {
                case "create" -> handleCreate(input);
                case "delete" -> handleDelete(input);
                case "send_message" -> handleSendMessage(input, context);
                case "task_create" -> handleTaskCreate(input, context);
                case "task_list" -> handleTaskList(input);
                case "task_update" -> handleTaskUpdate(input);
                case "status" -> handleStatus(input);
                case "shutdown_request" -> handleShutdownRequest(input, context);
                case "shutdown_approve" -> handleShutdownApprove(input, context);
                case "shutdown_reject" -> handleShutdownReject(input, context);
                default -> ToolOutput.fail("Unknown team action: " + input.action());
            };
        } catch (Exception e) {
            log.warn("[TeamTool] 动作 '{}' 失败: {}", input.action(), e.getMessage());
            return ToolOutput.fail("Team operation failed: " + e.getMessage());
        }
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public String prompt() {
        return """
                Use the team tool to orchestrate multi-agent collaboration:
                1. team(create, team_name, agent_id, member_ids, objective) — Create a team
                2. team(send_message, team_name, agent_id, target_id, message) — Send message (* for broadcast)
                3. team(task_create, team_name, agent_id, description, assignee_id) — Create shared task
                4. team(task_update, team_name, agent_id, task_id, task_status) — Update task (claim/complete)
                5. team(status, team_name, agent_id) — Check team status
                """;
    }

    // ── 操作处理器 ──

    private ToolOutput handleCreate(Input input) {
        List<String> memberIds = input.memberIds() != null && !input.memberIds().isBlank()
                ? List.of(input.memberIds().split(","))
                : List.of();

        TeamSpec spec = new TeamSpec(input.teamName(), input.agentId(), memberIds, input.objective());
        TeamState team = TeamManager.instance().createTeam(spec);

        return ToolOutput.ok("Team '" + input.teamName() + "' created. Lead: " + input.agentId()
                + ", Members: " + memberIds.size()
                + ", Objective: " + input.objective());
    }

    private ToolOutput handleDelete(Input input) {
        TeamManager.instance().deleteTeam(input.teamName(), input.agentId());
        return ToolOutput.ok("Team '" + input.teamName() + "' deleted.");
    }

    private ToolOutput handleSendMessage(Input input, ToolContext context) {
        if (input.targetId() == null || input.message() == null) {
            return ToolOutput.fail("send_message requires target_id and message");
        }
        // Team membership and wildcard delivery were a legacy in-process
        // mailbox boundary.  Reuse the canonical message tool so the caller
        // must provide Organization/Run/AgentInstance/sequence context and a
        // stable single recipient.  Missing context fails closed.
        ToolOutput result = new com.ouisani.aios.core.tool.SendMessageTool().call(
                new com.ouisani.aios.core.tool.SendMessageTool.Input(
                        input.targetId(), input.message(), "team_message"), context);
        if (!result.success()) return result;
        return ToolOutput.ok("Team message accepted by canonical boundary\n" + result.toText());
    }

    private ToolOutput handleTaskCreate(Input input, ToolContext context) {
        if (input.description() == null) {
            return ToolOutput.fail("task_create requires description");
        }
        if (input.assigneeId() == null || input.assigneeId().isBlank()
                || "unassigned".equals(input.assigneeId())) {
            // Creating an unassigned local task has no mailbox side effect;
            // retain the legacy task-list behavior until its lifecycle is
            // migrated separately.
            TeamTask task = TeamManager.instance().createTask(
                    input.teamName(), input.agentId(), input.description(), input.assigneeId());
            return taskCreated(task);
        }

        if (context == null || context.messageContext() == null) {
            return ToolOutput.fail("TASK_ASSIGNMENT_CONTEXT_MISSING");
        }
        ToolMessageContext messageContext = context.messageContext();
        if (!java.util.Objects.equals(context.agentId(), messageContext.fromAgentInstanceId().value())) {
            return ToolOutput.fail("TASK_ASSIGNMENT_SOURCE_MISMATCH");
        }

        final StableId assignee;
        try {
            assignee = new StableId(input.assigneeId());
        } catch (IllegalArgumentException invalidAssignee) {
            return ToolOutput.fail("TASK_ASSIGNMENT_TARGET_INVALID");
        }

        // The canonical message id is also the task idempotency key.  A
        // retry can therefore not create a second task or deliver a second
        // TASK_HANDOFF after a process boundary.
        String stableTaskId = "task_" + messageContext.messageId().value();
        java.util.concurrent.atomic.AtomicReference<ToolMessageContext.SendResult> delivery =
                new java.util.concurrent.atomic.AtomicReference<>();
        final TeamTask task;
        try {
            task = TeamManager.instance().createTaskWithAssignmentDelivery(
                    input.teamName(), input.agentId(), input.description(), input.assigneeId(),
                    stableTaskId, created -> {
                        ToolMessageContext.SendResult result;
                        try {
                            result = messageContext.sender().send(
                                    messageContext.handoff(assignee, created.description()));
                        } catch (RuntimeException invalidHandoff) {
                            return false;
                        }
                        delivery.set(result);
                        return result.outcome() == ToolMessageContext.Outcome.SENT
                                || result.outcome() == ToolMessageContext.Outcome.DUPLICATE;
                    });
        } catch (RuntimeException rejected) {
            ToolMessageContext.SendResult result = delivery.get();
            if (result != null && result.outcome() != ToolMessageContext.Outcome.SENT
                    && result.outcome() != ToolMessageContext.Outcome.DUPLICATE) {
                return ToolOutput.fail(result.reasonCode());
            }
            return ToolOutput.fail(safeTaskFailure(rejected));
        }

        return taskCreated(task);
    }

    private ToolOutput taskCreated(TeamTask task) {
        return ToolOutput.ok("Task created: " + task.taskId() + " — " + task.description()
                + " (assignee: " + task.assigneeId() + ")");
    }

    private String safeTaskFailure(RuntimeException failure) {
        String message = failure.getMessage();
        if (message != null && message.matches("[A-Z0-9_:-]{1,128}")) return message;
        return "TASK_CREATE_CANONICAL_REJECTED";
    }

    private ToolOutput handleTaskList(Input input) {
        TaskStatus filter = input.taskFilter() != null ? TaskStatus.valueOf(input.taskFilter()) : null;
        List<TeamTask> tasks = TeamManager.instance().listTasks(input.teamName(), filter);
        if (tasks.isEmpty()) {
            return ToolOutput.ok("No tasks found in team '" + input.teamName() + "'");
        }
        StringBuilder sb = new StringBuilder("Tasks in team '" + input.teamName() + "':\n");
        for (TeamTask t : tasks) {
            sb.append("  - ").append(t.taskId()).append(": ").append(t.description())
                    .append(" [").append(t.status()).append("] assignee=").append(t.assigneeId()).append("\n");
        }
        return ToolOutput.ok(sb.toString());
    }

    private ToolOutput handleTaskUpdate(Input input) {
        if (input.taskId() == null || input.taskStatus() == null) {
            return ToolOutput.fail("task_update requires task_id and task_status");
        }
        TeamTask updated = TeamManager.instance().updateTask(
                input.teamName(), input.taskId(), input.agentId(),
                TaskStatus.valueOf(input.taskStatus()), input.assigneeId());
        return ToolOutput.ok("Task '" + updated.taskId() + "' updated to " + updated.status());
    }

    private ToolOutput handleStatus(Input input) {
        TeamState team = TeamManager.instance().getTeamState(input.teamName());
        if (team == null) {
            return ToolOutput.fail("Team '" + input.teamName() + "' not found");
        }
        long completedTasks = team.tasks().stream().filter(t -> t.status() == TaskStatus.COMPLETED).count();
        long pendingTasks = team.tasks().stream().filter(t -> t.status() == TaskStatus.PENDING).count();
        long inProgressTasks = team.tasks().stream().filter(t -> t.status() == TaskStatus.IN_PROGRESS).count();

        return ToolOutput.ok("Team '" + input.teamName() + "' status: " + team.status()
                + "\n  Members: " + team.members().size()
                + "\n  Tasks: " + team.tasks().size() + " total, "
                + completedTasks + " completed, " + inProgressTasks + " in progress, " + pendingTasks + " pending"
                + "\n  Objective: " + team.objective());
    }

    private ToolOutput handleShutdownRequest(Input input, ToolContext context) {
        if (context == null || context.messageContext() == null) {
            return ToolOutput.fail("SHUTDOWN_REQUEST_CONTEXT_MISSING");
        }
        TeamState team = TeamManager.instance().getTeamState(input.teamName());
        if (team == null) return ToolOutput.fail("TEAM_NOT_FOUND");

        String reason = input.message() == null || input.message().isBlank()
                ? "No reason provided" : input.message();
        try {
            AgentMessageEnvelope envelope = context.messageContext().question(
                    new StableId(team.leadAgentId()), reason);
            TeamManager.instance().requestShutdownWithCanonicalContext(
                    input.teamName(), input.agentId(), envelope);
            return ToolOutput.ok("Shutdown request sent for team '" + input.teamName() + "'");
        } catch (RuntimeException failure) {
            return ToolOutput.fail(safeShutdownFailure(failure));
        }
    }

    private String safeShutdownFailure(RuntimeException failure) {
        String message = failure.getMessage();
        return message != null && message.matches("[A-Z0-9_:-]{1,128}")
                ? message : "SHUTDOWN_REQUEST_CANONICAL_REJECTED";
    }

    private ToolOutput handleShutdownApprove(Input input, ToolContext context) {
        if (context == null || context.messageContext() == null) {
            return ToolOutput.fail("SHUTDOWN_APPROVAL_CONTEXT_MISSING");
        }
        if (input.targetId() == null || input.targetId().isBlank()) {
            return ToolOutput.fail("SHUTDOWN_APPROVAL_REQUESTER_REQUIRED");
        }
        StableId requestMessageId = context.messageContext().causationId();
        if (requestMessageId == null) {
            return ToolOutput.fail("SHUTDOWN_APPROVAL_REQUEST_ID_REQUIRED");
        }
        try {
            AgentMessageEnvelope approval = context.messageContext().answer(
                    new StableId(input.targetId()), "ALLOW_ONCE");
            TeamManager.instance().approveShutdownWithCanonicalContext(
                    input.teamName(), input.agentId(), requestMessageId, approval);
            return ToolOutput.ok("Team '" + input.teamName()
                    + "' shutdown approved and disbanded.");
        } catch (RuntimeException failure) {
            return ToolOutput.fail(safeShutdownApprovalFailure(failure));
        }
    }

    private String safeShutdownApprovalFailure(RuntimeException failure) {
        String message = failure.getMessage();
        return message != null && message.matches("[A-Z0-9_:-]{1,128}")
                ? message : "SHUTDOWN_APPROVAL_CANONICAL_REJECTED";
    }

    private ToolOutput handleShutdownReject(Input input, ToolContext context) {
        if (context == null || context.messageContext() == null) {
            return ToolOutput.fail("SHUTDOWN_REJECTION_CONTEXT_MISSING");
        }
        if (input.targetId() == null || input.targetId().isBlank()) {
            return ToolOutput.fail("SHUTDOWN_REJECTION_REQUESTER_REQUIRED");
        }
        StableId requestMessageId = context.messageContext().causationId();
        if (requestMessageId == null) {
            return ToolOutput.fail("SHUTDOWN_REJECTION_REQUEST_ID_REQUIRED");
        }
        try {
            AgentMessageEnvelope rejection = context.messageContext().answer(
                    new StableId(input.targetId()), "DENY");
            TeamManager.instance().rejectShutdownWithCanonicalContext(
                    input.teamName(), input.agentId(), requestMessageId, rejection);
            return ToolOutput.ok("Shutdown rejected for team '" + input.teamName() + "'");
        } catch (RuntimeException failure) {
            return ToolOutput.fail(safeShutdownRejectionFailure(failure));
        }
    }

    private String safeShutdownRejectionFailure(RuntimeException failure) {
        String message = failure.getMessage();
        return message != null && message.matches("[A-Z0-9_:-]{1,128}")
                ? message : "SHUTDOWN_REJECTION_CANONICAL_REJECTED";
    }

    /**
     * 工具输入参数
     */
    public record Input(
            String action,
            String teamName,
            String agentId,
            String targetId,
            String memberIds,
            String objective,
            String message,
            String taskId,
            String description,
            String assigneeId,
            String taskStatus,
            String taskFilter
    ) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"action\":\"" + action
                    + "\",\"team_name\":\"" + escape(teamName)
                    + "\",\"agent_id\":\"" + escape(agentId)
                    + "\"}";
        }

        private static String escape(String s) {
            return s != null ? s.replace("\"", "\\\"").replace("\n", "\\n") : "";
        }
    }
}
