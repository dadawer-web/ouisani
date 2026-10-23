package com.ouisani.aios.core.team;

import com.ouisani.aios.core.telemetry.TelemetryService;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 团队管理器 — 对标 oh-my-openagent 的 Team Mode v4.0。
 * <p>
 * 核心能力：
 * <ul>
 *   <li>team_create — 从 TeamSpec 创建团队 + 成员会话</li>
 *   <li>team_delete — 拆除状态、邮箱、任务列表</li>
 *   <li>team_send_message — 成员间通信</li>
 *   <li>team_task_create / list / update / get — 共享任务列表</li>
 *   <li>team_status — 团队运行状态</li>
 *   <li>team_shutdown_request / approve / reject — 优雅关闭</li>
 * </ul>
 * <p>
 * 存储布局：内存中维护，通过 EventBus 广播状态变更。
 * <p>
 * 关键不变量：
 * - 任务认领是原子操作（synchronized）
 * - 只有 eligible 的 Agent 才能加入团队
 * - 禁止嵌套团队
 *
 * @see TeamSpec
 * @see TeamState
 * @see TeamTask
 */
public class TeamManager {

    private static final Logger log = LoggerFactory.getLogger(TeamManager.class);
    private static final TeamManager INSTANCE = new TeamManager();

    /** Generation 完成事件频道 — 当一个 generation 内所有任务完成时广播 */
    public static final String EVENT_GENERATION_COMPLETED = "team.generation.completed";

    /** 活跃团队：teamName → TeamState */
    private final ConcurrentHashMap<String, TeamState> activeTeams = new ConcurrentHashMap<>();

    /** Generation 批量任务追踪器 — 借鉴 Apix 的 generation_tasks 机制 */
    private final GenerationTracker generationTracker = new GenerationTracker();

    /**
     * Composition-owned canonical termination boundary.  The legacy
     * singleton remains source-compatible, but it must never create a
     * POISON_PILL from only a team name and a display/legacy agent id.
     */
    private volatile TeamTerminationMessageSender canonicalTerminationSender;

    /** Composition-owned canonical shutdown-request boundary. */
    private volatile TeamShutdownRequestMessageSender canonicalShutdownRequestSender;

    /** Composition-owned canonical shutdown-approval boundary. */
    private volatile TeamShutdownApprovalMessageSender canonicalShutdownApprovalSender;

    /** Composition-owned canonical shutdown-rejection boundary. */
    private volatile TeamShutdownRejectionMessageSender canonicalShutdownRejectionSender;

    /** Explicit compatibility boundary for the old team event channels. */
    private final TeamEventPublisher eventPublisher;

    private TeamManager() {
        this(new LegacyTeamEventBusPublisher());
    }

    TeamManager(TeamEventPublisher eventPublisher) {
        this.eventPublisher = Objects.requireNonNull(eventPublisher,
                "team event publisher must not be null");

        // 设置 Generation 完成回调：通过显式事件边界广播，Lead Agent 可订阅以查询结果
        generationTracker.setOnGenerationCompleted((generationId, historyId) -> {
            String payload = String.format(
                    "{\"eventType\":\"GENERATION_COMPLETED\", \"generationId\":\"%s\", \"historyId\":\"%s\", \"timestamp\":%d}",
                    generationId, historyId != null ? historyId : "", System.currentTimeMillis());
            eventPublisher.publish(EVENT_GENERATION_COMPLETED, payload);
            log.info("[TeamManager] Generation 已完成: gen={}, history={}", generationId, historyId);
        });
    }

    /** Package-private fixture seam; production composition continues using the singleton. */
    static TeamManager forTesting(TeamEventPublisher eventPublisher) {
        return new TeamManager(eventPublisher);
    }

    public static TeamManager instance() {
        return INSTANCE;
    }

    // ════════════════════════════════════════════════════════════════
    //  团队生命周期
    // ════════════════════════════════════════════════════════════════

    /**
     * 创建团队 — 从 TeamSpec 生成团队和成员。
     *
     * @param spec 团队规格
     * @return 创建的团队状态
     */
    public TeamState createTeam(TeamSpec spec) {
        if (activeTeams.containsKey(spec.name())) {
            throw new IllegalStateException("Team '" + spec.name() + "' already exists");
        }

        TeamState team = new TeamState(
                spec.name(),
                spec.leadAgentId(),
                new ConcurrentHashMap<>(),  // members
                new ArrayList<>(),           // tasks
                TeamStatus.ACTIVE,
                System.currentTimeMillis(),
                spec.objective()
        );

        // 注册 Lead
        team.members().put(spec.leadAgentId(), new TeamMember(spec.leadAgentId(), MemberRole.LEAD, MemberStatus.ONLINE));

        // 注册成员
        for (String memberId : spec.memberIds()) {
            team.members().put(memberId, new TeamMember(memberId, MemberRole.WORKER, MemberStatus.PENDING));
        }

        activeTeams.put(spec.name(), team);

        // 广播团队创建事件
        broadcastTeamEvent("TEAM_CREATED", spec.name(), spec.leadAgentId(),
                "Team created with " + spec.memberIds().size() + " members");

        // 遥测
        TelemetryService.instance().logEvent("team_created", Map.of(
                "teamName", spec.name(),
                "leadAgentId", spec.leadAgentId(),
                "memberCount", spec.memberIds().size()
        ));

        log.info("[TeamManager] 团队已创建 '{}'。Lead: {}, Members: {}",
                spec.name(), spec.leadAgentId(), spec.memberIds());

        return team;
    }

    /**
     * Deletes a team through the canonical termination boundary.
     *
     * @deprecated The old signature does not carry a Run, AgentInstance,
     *             Delegation, sequence or Evidence context and is therefore
     *             intentionally fail-closed.
     */
    @Deprecated
    public void deleteTeam(String teamName, String requesterId) {
        throw new IllegalStateException("TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * Deletes a team after every member termination has been accepted by the
     * composition-owned canonical message boundary.  The manager performs
     * only team-state validation and removal; it never looks up an Agent or
     * writes a legacy Mailbox on this path.
     */
    public void deleteTeamWithCanonicalContext(
            String teamName,
            String requesterId,
            TeamTerminationMessageSender.CanonicalTerminationContext context) {
        TeamState team = activeTeams.get(teamName);
        if (team == null) {
            throw new IllegalStateException("Team '" + teamName + "' not found");
        }
        if (!team.leadAgentId().equals(requesterId)) {
            throw new SecurityException("Only the lead can delete the team");
        }

        validateTerminationContext(team, requesterId, context);
        TeamTerminationMessageSender sender = canonicalTerminationSender;
        if (sender == null) {
            throw new IllegalStateException("TEAM_DELETE_CANONICAL_SENDER_NOT_MOUNTED");
        }
        TeamTerminationMessageSender.DeliveryResult delivery = sender.deliver(
                team, requesterId, context);
        if (delivery == null || !delivery.accepted()) {
            String reason = delivery == null || delivery.reasonCode().isBlank()
                    ? "TEAM_DELETE_CANONICAL_DELIVERY_REJECTED" : delivery.reasonCode();
            throw new IllegalStateException(reason);
        }

        if (!activeTeams.remove(teamName, team)) {
            throw new IllegalStateException("TEAM_DELETE_STATE_CHANGED");
        }

        broadcastTeamEvent("TEAM_DELETED", teamName, requesterId, "Team disbanded");

        log.info("[TeamManager] Team '{}' deleted by {}", teamName, requesterId);
    }

    /** Installs the explicitly composed canonical termination boundary. */
    public synchronized void installCanonicalTerminationSender(
            TeamTerminationMessageSender sender) {
        canonicalTerminationSender = Objects.requireNonNull(sender,
                "canonical termination sender must not be null");
    }

    /** Clears only the sender owned by the caller's composition. */
    public synchronized void clearCanonicalTerminationSender(
            TeamTerminationMessageSender sender) {
        if (canonicalTerminationSender == sender) canonicalTerminationSender = null;
    }

    private static void validateTerminationContext(
            TeamState team,
            String requesterId,
            TeamTerminationMessageSender.CanonicalTerminationContext context) {
        if (context == null) {
            throw new IllegalStateException("TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED");
        }
        if (!Set.copyOf(team.members().keySet()).equals(context.targetIds())) {
            throw new IllegalStateException("TEAM_DELETE_CANONICAL_TARGETS_INVALID");
        }
        for (Map.Entry<String, AgentMessageEnvelope> entry : context.messages().entrySet()) {
            AgentMessageEnvelope message = entry.getValue();
            if (message.fromAgentInstanceId() == null
                    || !requesterId.equals(message.fromAgentInstanceId().value())) {
                throw new IllegalStateException("TEAM_DELETE_CANONICAL_SOURCE_INVALID");
            }
            if (message.delegationId() == null) {
                throw new IllegalStateException("TEAM_DELETE_CANONICAL_DELEGATION_REQUIRED");
            }
        }
    }

    /**
     * Requests a team shutdown after the canonical QUESTION has been
     * accepted and projected by the composition-owned sender.
     */
    public void requestShutdownWithCanonicalContext(
            String teamName,
            String requesterId,
            AgentMessageEnvelope message) {
        TeamState team = getTeamOrThrow(teamName);
        assertMember(team, requesterId);

        validateShutdownRequestContext(team, requesterId, message);
        TeamShutdownRequestMessageSender sender = canonicalShutdownRequestSender;
        if (sender == null) {
            throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_SENDER_NOT_MOUNTED");
        }
        TeamShutdownRequestMessageSender.DeliveryResult delivery = sender.deliver(
                team, requesterId, message);
        if (delivery == null || !delivery.accepted()) {
            String reason = delivery == null || delivery.reasonCode().isBlank()
                    ? "TEAM_SHUTDOWN_CANONICAL_DELIVERY_REJECTED" : delivery.reasonCode();
            throw new IllegalStateException(reason);
        }

        // The message fact is the durable request.  Keep the legacy manager
        // state unchanged until the lead's approval path is migrated.
        log.info("[TeamManager] Shutdown requested for team '{}' by {}",
                teamName, requesterId);
    }

    /** Installs the explicitly composed canonical shutdown-request boundary. */
    public synchronized void installCanonicalShutdownRequestSender(
            TeamShutdownRequestMessageSender sender) {
        canonicalShutdownRequestSender = Objects.requireNonNull(sender,
                "canonical shutdown request sender must not be null");
    }

    /** Clears only the shutdown sender owned by the caller's composition. */
    public synchronized void clearCanonicalShutdownRequestSender(
            TeamShutdownRequestMessageSender sender) {
        if (canonicalShutdownRequestSender == sender) canonicalShutdownRequestSender = null;
    }

    /**
     * Approves a previously persisted canonical shutdown request and removes
     * the team only after the canonical termination boundary accepts every
     * member signal.
     */
    public void approveShutdownWithCanonicalContext(
            String teamName,
            String leadId,
            com.ouisani.aios.core.controlplane.domain.common.StableId requestMessageId,
            AgentMessageEnvelope approvalMessage) {
        TeamState team = getTeamOrThrow(teamName);
        if (!team.leadAgentId().equals(leadId)) {
            throw new SecurityException("Only the lead can approve shutdown");
        }
        TeamShutdownApprovalMessageSender sender = canonicalShutdownApprovalSender;
        if (sender == null) {
            throw new IllegalStateException("TEAM_SHUTDOWN_APPROVAL_CANONICAL_SENDER_NOT_MOUNTED");
        }
        TeamShutdownApprovalMessageSender.DeliveryResult delivery = sender.approve(
                team, leadId, requestMessageId, approvalMessage);
        if (delivery == null || !delivery.accepted()) {
            String reason = delivery == null || delivery.reasonCode().isBlank()
                    ? "TEAM_SHUTDOWN_APPROVAL_REJECTED" : delivery.reasonCode();
            throw new IllegalStateException(reason);
        }
        if (!activeTeams.remove(teamName, team)) {
            throw new IllegalStateException("TEAM_SHUTDOWN_STATE_CHANGED");
        }
        broadcastTeamEvent("TEAM_DELETED", teamName, leadId, "Team disbanded");
        log.info("[TeamManager] Team '{}' shutdown approved by {}", teamName, leadId);
    }

    /** Installs the explicitly composed canonical shutdown-approval boundary. */
    public synchronized void installCanonicalShutdownApprovalSender(
            TeamShutdownApprovalMessageSender sender) {
        canonicalShutdownApprovalSender = Objects.requireNonNull(sender,
                "canonical shutdown approval sender must not be null");
    }

    /** Clears only the shutdown-approval sender owned by the caller's composition. */
    public synchronized void clearCanonicalShutdownApprovalSender(
            TeamShutdownApprovalMessageSender sender) {
        if (canonicalShutdownApprovalSender == sender) canonicalShutdownApprovalSender = null;
    }

    /**
     * Rejects a previously persisted canonical shutdown request.  The
     * canonical sender records the structured decision and compatibility
     * projection; this method never mutates team membership.
     */
    public void rejectShutdownWithCanonicalContext(
            String teamName,
            String leadId,
            com.ouisani.aios.core.controlplane.domain.common.StableId requestMessageId,
            AgentMessageEnvelope rejectionMessage) {
        TeamState team = getTeamOrThrow(teamName);
        if (!team.leadAgentId().equals(leadId)) {
            throw new SecurityException("Only the lead can reject shutdown");
        }
        TeamShutdownRejectionMessageSender sender = canonicalShutdownRejectionSender;
        if (sender == null) {
            throw new IllegalStateException("TEAM_SHUTDOWN_REJECTION_CANONICAL_SENDER_NOT_MOUNTED");
        }
        TeamShutdownRejectionMessageSender.DeliveryResult delivery = sender.reject(
                team, leadId, requestMessageId, rejectionMessage);
        if (delivery == null || !delivery.accepted()) {
            String reason = delivery == null || delivery.reasonCode().isBlank()
                    ? "TEAM_SHUTDOWN_REJECTION_REJECTED" : delivery.reasonCode();
            throw new IllegalStateException(reason);
        }
        log.info("[TeamManager] Team '{}' shutdown rejected by {}", teamName, leadId);
    }

    /** Installs the explicitly composed canonical shutdown-rejection boundary. */
    public synchronized void installCanonicalShutdownRejectionSender(
            TeamShutdownRejectionMessageSender sender) {
        canonicalShutdownRejectionSender = Objects.requireNonNull(sender,
                "canonical shutdown rejection sender must not be null");
    }

    /** Clears only the shutdown-rejection sender owned by the caller's composition. */
    public synchronized void clearCanonicalShutdownRejectionSender(
            TeamShutdownRejectionMessageSender sender) {
        if (canonicalShutdownRejectionSender == sender) canonicalShutdownRejectionSender = null;
    }

    private static void validateShutdownRequestContext(
            TeamState team,
            String requesterId,
            AgentMessageEnvelope message) {
        if (message == null) {
            throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED");
        }
        if (message.fromAgentInstanceId() == null
                || !requesterId.equals(message.fromAgentInstanceId().value())) {
            throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_SOURCE_INVALID");
        }
        if (message.toAgentInstanceId() == null
                || !team.leadAgentId().equals(message.toAgentInstanceId().value())) {
            throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_TARGET_INVALID");
        }
        if (message.delegationId() == null) {
            throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_DELEGATION_REQUIRED");
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  团队通信
    // ════════════════════════════════════════════════════════════════

    /**
     * 发送团队消息 — 保留源兼容签名，但不再执行 legacy Mailbox 投递。
     *
     * <p>带有 Run、AgentInstance、Delegation、Capability、Resource Scope、sequence
     * 和 Evidence 的消息必须通过 canonical {@code SendMessageTool} /
     * {@code AgentMessageService}。这个旧入口没有足够上下文，因此在查找成员或
     * 修改任何 Mailbox 之前拒绝。</p>
     *
     * @deprecated use the canonical structured message boundary
     * @param teamName  团队名
     * @param senderId  发送者
     * @param targetId  接收者（"*" 表示广播）
     * @param content   消息内容
     */
    @Deprecated
    public void sendMessage(String teamName, String senderId, String targetId, String content) {
        throw new IllegalStateException("TEAM_MESSAGE_CANONICAL_DELIVERY_REQUIRED");
    }

    // ════════════════════════════════════════════════════════════════
    //  共享任务列表
    // ════════════════════════════════════════════════════════════════

    /**
     * 创建团队任务。
     *
     * @deprecated Assigned tasks must use
     * {@link #createTaskWithAssignmentDelivery(String, String, String, String, String,
     * TaskAssignmentDelivery)} so that a canonical TASK_HANDOFF, delegation,
     * Run scope and idempotency boundary are present.  The legacy overload
     * still supports an unassigned task because that operation has no mailbox
     * side effect; an assigned task is rejected before any task or mailbox
     * mutation.
     */
    @Deprecated
    public TeamTask createTask(String teamName, String creatorId, String description, String assigneeId) {
        TeamState team = getTeamOrThrow(teamName);
        assertMember(team, creatorId);

        if (assigneeId != null && !assigneeId.isBlank() && !"unassigned".equals(assigneeId)) {
            throw new IllegalStateException("TEAM_TASK_CANONICAL_DELIVERY_REQUIRED");
        }

        TeamTask task = new TeamTask(
                "task_" + UUID.randomUUID().toString().substring(0, 8),
                description,
                assigneeId != null ? assigneeId : "unassigned",
                creatorId,
                TaskStatus.PENDING,
                System.currentTimeMillis()
        );

        synchronized (team.tasks()) {
            team.tasks().add(task);
        }

        broadcastTeamEvent("TASK_CREATED", teamName, creatorId,
                "Task '" + task.taskId() + "' created: " + description);

        log.info("[TeamManager] 任务已在团队中创建 '{}' in team '{}' by {}", task.taskId(), teamName, creatorId);
        return task;
    }

    /**
     * Creates a task while letting a caller supply the assignment delivery
     * boundary.  This overload is used by the canonical control-plane
     * adapter; it never looks up an in-process Agent or writes a legacy
     * mailbox.  The original method above remains a source-compatible legacy
     * path for callers that have not migrated yet.
     *
     * <p>The stable task id is the idempotency key for the migrated path.  A
     * retry with the same id and the same task fields returns the existing
     * task without delivering a second assignment.</p>
     */
    public TeamTask createTaskWithAssignmentDelivery(String teamName,
                                                     String creatorId,
                                                     String description,
                                                     String assigneeId,
                                                     String stableTaskId,
                                                     TaskAssignmentDelivery delivery) {
        TeamState team = getTeamOrThrow(teamName);
        assertMember(team, creatorId);
        if (stableTaskId == null || stableTaskId.isBlank()) {
            throw new IllegalArgumentException("stable task id is required");
        }

        String effectiveAssignee = assigneeId != null ? assigneeId : "unassigned";
        if (!"unassigned".equals(effectiveAssignee)) {
            assertMember(team, effectiveAssignee);
        }
        synchronized (team.tasks()) {
            for (TeamTask existing : team.tasks()) {
                if (stableTaskId.equals(existing.taskId())) {
                    if (!Objects.equals(existing.description(), description)
                            || !Objects.equals(existing.assigneeId(), effectiveAssignee)
                            || !Objects.equals(existing.creatorId(), creatorId)) {
                        throw new IllegalStateException("TEAM_TASK_ID_CONFLICT");
                    }
                    return existing;
                }
            }
        }

        TeamTask task = new TeamTask(
                stableTaskId,
                description,
                effectiveAssignee,
                creatorId,
                TaskStatus.PENDING,
                System.currentTimeMillis()
        );

        if (!"unassigned".equals(effectiveAssignee)) {
            if (delivery == null) {
                throw new IllegalStateException("TEAM_TASK_CANONICAL_DELIVERY_REQUIRED");
            }
            if (!delivery.deliver(task)) {
                throw new IllegalStateException("TEAM_TASK_CANONICAL_DELIVERY_REJECTED");
            }
        }

        synchronized (team.tasks()) {
            for (TeamTask existing : team.tasks()) {
                if (stableTaskId.equals(existing.taskId())) {
                    if (!Objects.equals(existing.description(), description)
                            || !Objects.equals(existing.assigneeId(), effectiveAssignee)
                            || !Objects.equals(existing.creatorId(), creatorId)) {
                        throw new IllegalStateException("TEAM_TASK_ID_CONFLICT");
                    }
                    return existing;
                }
            }
            team.tasks().add(task);
        }

        broadcastTeamEvent("TASK_CREATED", teamName, creatorId,
                "Task '" + task.taskId() + "' created: " + description);
        log.info("[TeamManager] canonical task created '{}' in team '{}' by {}",
                task.taskId(), teamName, creatorId);
        return task;
    }

    @FunctionalInterface
    public interface TaskAssignmentDelivery {
        boolean deliver(TeamTask task);
    }

    // ════════════════════════════════════════════════════════════════
    //  Generation 批量任务管理（借鉴 Apix team_task_manager.py）
    // ════════════════════════════════════════════════════════════════

    /**
     * 创建新的 Generation — 用于将一次用户请求产生的所有子任务归为一组。
     * <p>
     * Lead Agent 收到用户请求后调用此方法获取 generationId，
     * 然后通过 {@link #createTaskWithGeneration} 创建多个并行子任务。
     * 当所有子任务完成时，会通过 EventBus 广播 {@link #EVENT_GENERATION_COMPLETED} 事件。
     *
     * @return 新的 generationId
     * @see GenerationTracker
     */
    public String createGeneration() {
        return generationTracker.createGeneration();
    }

    /**
     * 创建关联到 Generation 的团队任务 — 借鉴 Apix 的 {@code submit_task}。
     * <p>
     * 创建的任务会注册到 GenerationTracker，当任务进入终态
     * （COMPLETED/FAILED/CANCELLED）时自动从 generation 集合中移除。
     * 当 generation 内所有任务均完成时，触发完成事件。
     *
     * @param teamName      团队名
     * @param creatorId     创建者 ID（通常是 Lead）
     * @param description   任务描述
     * @param assigneeId    执行者 ID（可为 null 表示未分配）
     * @param generationId  关联的 generation ID（通过 {@link #createGeneration} 获取）
     * @return 创建的任务
     */
    public TeamTask createTaskWithGeneration(String teamName, String creatorId,
                                              String description, String assigneeId,
                                              String generationId) {
        TeamTask task = createTask(teamName, creatorId, description, assigneeId);
        generationTracker.registerTask(generationId, task.taskId());
        log.info("[TeamManager] 任务已关联到 generation: task={}, gen={}", task.taskId(), generationId);
        return task;
    }

    /**
     * 标记任务完成 — 更新状态并触发 Generation 完成检测。
     * <p>
     * 这是 {@link #updateTask} 的便捷方法，专门用于任务完成场景。
     * 当任务完成导致其所属 generation 全部完成时，会广播
     * {@link #EVENT_GENERATION_COMPLETED} 事件。
     *
     * @param teamName  团队名
     * @param taskId    任务 ID
     * @param updaterId 更新者 ID
     * @param historyId 关联的会话历史 ID（用于完成回调，可为 null）
     * @return 更新后的任务
     */
    public TeamTask markTaskCompleted(String teamName, String taskId, String updaterId, String historyId) {
        TeamTask updated = updateTask(teamName, taskId, updaterId, TaskStatus.COMPLETED, null);
        emitGenerationCompletedIfNeeded(taskId, historyId);
        return updated;
    }

    /**
     * 标记任务失败 — 更新状态并触发 Generation 完成检测。
     *
     * @param teamName  团队名
     * @param taskId    任务 ID
     * @param updaterId 更新者 ID
     * @param historyId 关联的会话历史 ID（可为 null）
     * @return 更新后的任务
     */
    public TeamTask markTaskFailed(String teamName, String taskId, String updaterId, String historyId) {
        TeamTask updated = updateTask(teamName, taskId, updaterId, TaskStatus.FAILED, null);
        emitGenerationCompletedIfNeeded(taskId, historyId);
        return updated;
    }

    /**
     * 标记任务取消 — 更新状态并触发 Generation 完成检测。
     *
     * @param teamName  团队名
     * @param taskId    任务 ID
     * @param updaterId 更新者 ID
     * @param historyId 关联的会话历史 ID（可为 null）
     * @return 更新后的任务
     */
    public TeamTask markTaskCancelled(String teamName, String taskId, String updaterId, String historyId) {
        TeamTask updated = updateTask(teamName, taskId, updaterId, TaskStatus.CANCELLED, null);
        emitGenerationCompletedIfNeeded(taskId, historyId);
        return updated;
    }

    /**
     * 触发 Generation 完成检测 — 从 generation 集合中移除任务，
     * 当集合为空时通过回调广播完成事件。
     *
     * @param taskId    已完成的任务 ID
     * @param historyId 关联的会话历史 ID
     */
    private void emitGenerationCompletedIfNeeded(String taskId, String historyId) {
        GenerationTracker.GenerationFinishResult result = generationTracker.finishTask(taskId, historyId);
        if (result != null && result.generationFinished()) {
            log.info("[TeamManager] Generation 全部完成: gen={}, history={}",
                    result.generationId(), historyId);
        }
    }

    /**
     * 获取 Generation 中尚未完成的任务数量。
     *
     * @param generationId generation ID
     * @return 剩余任务数
     */
    public int getGenerationRemainingCount(String generationId) {
        return generationTracker.getRemainingTaskCount(generationId);
    }

    /**
     * 获取 Generation 中尚未完成的任务 ID 集合。
     *
     * @param generationId generation ID
     * @return 任务 ID 集合
     */
    public Set<String> getGenerationTasks(String generationId) {
        return generationTracker.getGenerationTasks(generationId);
    }

    /**
     * 获取 Generation 追踪器（用于高级场景直接操作）。
     *
     * @return GenerationTracker 实例
     */
    public GenerationTracker getGenerationTracker() {
        return generationTracker;
    }

    /**
     * 列出团队任务。
     */
    public List<TeamTask> listTasks(String teamName, TaskStatus filter) {
        TeamState team = getTeamOrThrow(teamName);
        synchronized (team.tasks()) {
            if (filter == null) {
                return new ArrayList<>(team.tasks());
            }
            return team.tasks().stream()
                    .filter(t -> t.status() == filter)
                    .toList();
        }
    }

    /**
     * 更新任务状态 — 认领/完成/删除（原子操作）。
     */
    public TeamTask updateTask(String teamName, String taskId, String updaterId,
                                TaskStatus newStatus, String newAssignee) {
        TeamState team = getTeamOrThrow(teamName);
        assertMember(team, updaterId);

        synchronized (team.tasks()) {
            for (TeamTask task : team.tasks()) {
                if (task.taskId().equals(taskId)) {
                    TeamTask updated = new TeamTask(
                            task.taskId(),
                            task.description(),
                            newAssignee != null ? newAssignee : task.assigneeId(),
                            task.creatorId(),
                            newStatus,
                            task.createdAt()
                    );
                    team.tasks().remove(task);
                    team.tasks().add(updated);

                    broadcastTeamEvent("TASK_UPDATED", teamName, updaterId,
                            "Task '" + taskId + "' → " + newStatus);

                    return updated;
                }
            }
        }
        throw new IllegalArgumentException("Task '" + taskId + "' not found in team '" + teamName + "'");
    }

    /**
     * 获取单个任务。
     */
    public TeamTask getTask(String teamName, String taskId) {
        TeamState team = getTeamOrThrow(teamName);
        synchronized (team.tasks()) {
            return team.tasks().stream()
                    .filter(t -> t.taskId().equals(taskId))
                    .findFirst()
                    .orElse(null);
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  团队关闭协议
    // ════════════════════════════════════════════════════════════════

    /**
     * 请求关闭团队 — 成员或 Lead 发起。
     *
     * @deprecated The old signature cannot carry canonical Run, AgentInstance
     *             or Delegation context and is intentionally fail-closed.
     */
    @Deprecated
    public void requestShutdown(String teamName, String requesterId, String reason) {
        throw new IllegalStateException("TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * 批准关闭团队。
     *
     * @deprecated The old signature cannot identify the canonical request,
     *             Run, AgentInstance, Delegation or Evidence chain and is
     *             intentionally fail-closed.
     */
    @Deprecated
    public void approveShutdown(String teamName, String leadId) {
        throw new IllegalStateException("TEAM_SHUTDOWN_APPROVAL_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * 拒绝关闭团队。
     *
     * @deprecated The old signature cannot identify the canonical request,
     *             Run, AgentInstance, Delegation or Evidence chain and is
     *             intentionally fail-closed.
     */
    @Deprecated
    public void rejectShutdown(String teamName, String leadId, String reason) {
        throw new IllegalStateException("TEAM_SHUTDOWN_REJECTION_CANONICAL_CONTEXT_REQUIRED");
    }

    // ════════════════════════════════════════════════════════════════
    //  状态查询
    // ════════════════════════════════════════════════════════════════

    /**
     * 获取团队状态。
     */
    public TeamStatus getTeamStatus(String teamName) {
        TeamState team = activeTeams.get(teamName);
        return team != null ? team.status() : null;
    }

    /**
     * 获取完整团队状态。
     */
    public TeamState getTeamState(String teamName) {
        return activeTeams.get(teamName);
    }

    /**
     * 列出所有活跃团队。
     */
    public List<TeamState> listTeams() {
        return new ArrayList<>(activeTeams.values());
    }

    /**
     * 成员上线 — Agent 加入团队后标记为 ONLINE。
     */
    public void memberOnline(String teamName, String agentId) {
        TeamState team = activeTeams.get(teamName);
        if (team != null) {
            TeamMember member = team.members().get(agentId);
            if (member != null) {
                team.members().put(agentId, new TeamMember(agentId, member.role(), MemberStatus.ONLINE));
                log.info("[TeamManager] Member '{}' online in team '{}'", agentId, teamName);
            }
        }
    }

    // ── 内部工具方法 ──

    private TeamState getTeamOrThrow(String teamName) {
        TeamState team = activeTeams.get(teamName);
        if (team == null) {
            throw new IllegalStateException("Team '" + teamName + "' not found");
        }
        return team;
    }

    private void assertMember(TeamState team, String agentId) {
        if (!team.members().containsKey(agentId)) {
            throw new SecurityException("Agent '" + agentId + "' is not a member of team '" + team.name() + "'");
        }
    }

    private void broadcastTeamEvent(String eventType, String teamName, String agentId, String message) {
        try {
            String payload = String.format(
                    "{\"eventType\":\"%s\", \"teamName\":\"%s\", \"agentId\":\"%s\", \"message\":\"%s\", \"timestamp\":%d}",
                    eventType, teamName, agentId,
                    message.replace("\"", "'").replace("\n", " "),
                    System.currentTimeMillis()
            );
            eventPublisher.publish("sys.telemetry.events", payload);
        } catch (Exception ignore) {}
    }

    // ════════════════════════════════════════════════════════════════
    //  数据类
    // ════════════════════════════════════════════════════════════════

    /** 团队规格 — 创建团队时的参数 */
    public record TeamSpec(
            String name,
            String leadAgentId,
            List<String> memberIds,
            String objective
    ) {}

    /** 团队状态 */
    public record TeamState(
            String name,
            String leadAgentId,
            ConcurrentHashMap<String, TeamMember> members,
            List<TeamTask> tasks,
            TeamStatus status,
            long createdAt,
            String objective
    ) {}

    /** 团队成员 */
    public record TeamMember(
            String agentId,
            MemberRole role,
            MemberStatus status
    ) {}

    /** 成员角色 */
    public enum MemberRole {
        LEAD,   // 领队 — 可以批准/拒绝关闭，删除团队
        WORKER  // 工人 — 执行任务
    }

    /** 成员状态 */
    public enum MemberStatus {
        PENDING,  // 已邀请但未上线
        ONLINE,   // 在线
        OFFLINE   // 离线
    }

    /** 团队状态 */
    public enum TeamStatus {
        ACTIVE,    // 活跃
        SHUTTING_DOWN,  // 关闭中
        COMPLETED  // 已完成
    }

    /** 团队任务 */
    public record TeamTask(
            String taskId,
            String description,
            String assigneeId,
            String creatorId,
            TaskStatus status,
            long createdAt
    ) {}

    /** 任务状态 */
    public enum TaskStatus {
        PENDING,       // 待认领
        IN_PROGRESS,   // 执行中
        COMPLETED,     // 已完成
        FAILED,        // 失败
        CANCELLED      // 已取消
    }
}
