package com.ouisani.aios.core.team;

import com.ouisani.aios.user.sdk.AbstractAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 数字员工花名册与中央邮局。
 * <p>
 * 负责 Agent 的注册、销毁以及邮件的精准路由。
 * 对标 oh-my-openagent 的 Team 编排中心：所有 Agent 启动时在此注册，
 * 通过 canonical message gateway 实现跨 Agent 的异步消息投递；旧的
 * dispatch()/broadcast() 入口仅保留为 fail-closed 兼容 API。
 * <p>
 * 路由流程：
 * <pre>
 *   Agent A → AgentMessageService → CanonicalTeamRegistryMessageGateway
 *           → canonical projection → Agent B.mailbox.deliverCanonical()
 * </pre>
 *
 * @see MailMessage
 * @see AgentMailbox
 */
public class TeamRegistry {

    private static final Logger log = LoggerFactory.getLogger(TeamRegistry.class);

    private static final TeamRegistry INSTANCE = new TeamRegistry();

    /** 花名册：agentId → Agent 实例 */
    private final ConcurrentHashMap<String, AbstractAgent> agents = new ConcurrentHashMap<>();

    /** 暂存消息：agentId → 带 canonical 上下文的待投递邮件列表。 */
    private final ConcurrentHashMap<String, List<PendingCanonicalDelivery>> pendingMessages =
            new ConcurrentHashMap<>();

    public static TeamRegistry getInstance() {
        return INSTANCE;
    }

    private TeamRegistry() {}

    /**
     * 注册 Agent — Agent 上班打卡。
     * 若该 Agent 上线前有暂存消息，注册时自动投递。
     */
    public void register(AbstractAgent agent) {
        agents.put(agent.getAgentId(), agent);
        log.info("[TeamRegistry] Agent {} clocked in. Team size: {}", agent.getAgentId(), agents.size());

        // 投递该 Agent 上线前暂存的消息
        List<PendingCanonicalDelivery> pending = pendingMessages.remove(agent.getAgentId());
        if (pending != null && !pending.isEmpty()) {
            log.info("[TeamRegistry] 向 Agent {} 投递 {} 条暂存消息",
                    agent.getAgentId(), pending.size());
            for (PendingCanonicalDelivery delivery : pending) {
                if (delivery.matchesReceiver(agent.getAgentId())) {
                    if (!agent.getMailbox().deliverCanonical(delivery.message(),
                            mailboxDelivery(delivery))) {
                        log.warn("[TeamRegistry] canonical pending mailbox delivery rejected");
                    }
                } else {
                    log.warn("[TeamRegistry] canonical pending message receiver mismatch; delivery rejected");
                }
            }
        }
    }

    /**
     * Legacy unregister is deliberately fail-closed.
     *
     * <p>A registry lookup followed by a locally-created POISON_PILL is not
     * an authoritative lifecycle transition: it has no Run, identity,
     * delegation, event-ledger, or Evidence context.  Canonical termination
     * must first deliver the structured control envelope and then call
     * {@link #retireAfterCanonicalTermination(String)} for compatibility
     * cleanup.</p>
     */
    @Deprecated
    public void unregister(String agentId) {
        throw new IllegalStateException("TEAM_UNREGISTER_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * Removes an agent after a canonical lifecycle control message has
     * already delivered its termination signal.  Unlike {@link #unregister},
     * this compatibility cleanup never creates a second POISON_PILL.
     */
    public boolean retireAfterCanonicalTermination(String agentId) {
        AbstractAgent agent = agents.remove(agentId);
        if (agent == null) {
            log.warn("[TeamRegistry] canonical termination found no registered Agent: {}", agentId);
            return false;
        }
        log.info("[TeamRegistry] Agent {} retired after canonical termination. Team size: {}",
                agentId, agents.size());
        return true;
    }

    /**
     * Legacy dispatch is deliberately fail-closed.
     *
     * <p>A bare {@link MailMessage} has no organization, Run, source instance,
     * sequence, or durable canonical projection.  Callers must first publish
     * the structured envelope and then use
     * {@link #dispatchAfterCanonicalProjection(MailMessage, CanonicalProjection)}.</p>
     */
    @Deprecated
    public void dispatch(MailMessage message) {
        throw new IllegalStateException("TEAM_DISPATCH_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * Delivers a legacy mailbox projection after the canonical message has
     * already been durably accepted.  Offline delivery retains the canonical
     * projection context until the receiver registers.
     */
    public boolean dispatchAfterCanonicalProjection(MailMessage message,
                                                     CanonicalProjection projection) {
        if (message == null || projection == null || !projection.matches(message)) {
            log.warn("[TeamRegistry] canonical dispatch rejected: context mismatch");
            return false;
        }
        AbstractAgent receiver = agents.get(message.getReceiverId());
        if (receiver != null) {
            if (!receiver.getMailbox().deliverCanonical(message,
                    mailboxDelivery(projection, message.getReceiverId()))) {
                log.warn("[TeamRegistry] canonical mailbox delivery rejected");
                return false;
            }
            log.debug("[TeamRegistry] Routed: {} -> {} (Type: {})",
                    message.getSenderId(), message.getReceiverId(), message.getType());
        } else {
            // 接收者不存在，暂存消息待 Agent 注册时投递
            pendingMessages.computeIfAbsent(message.getReceiverId(),
                    k -> new CopyOnWriteArrayList<>())
                    .add(new PendingCanonicalDelivery(message, projection));
            log.warn("[TeamRegistry] 接收者 {} 未找到或离线，消息已暂存 (pendingTotal={})",
                    message.getReceiverId(), getPendingMessageCount());
        }
        return true;
    }

    /**
     * Legacy broadcast is deliberately fail-closed because it creates
     * unscoped messages for an arbitrary registry snapshot.
     */
    @Deprecated
    public void broadcast(MailMessage.MessageType type, Object payload, String senderId) {
        throw new IllegalStateException("TEAM_BROADCAST_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * 查找 Agent。
     */
    public AbstractAgent findAgent(String agentId) {
        return agents.get(agentId);
    }

    /**
     * 获取所有已注册的 Agent。
     */
    public Collection<AbstractAgent> getAllAgents() {
        return agents.values();
    }

    /**
     * 当前团队规模。
     */
    public int teamSize() {
        return agents.size();
    }

    /**
     * 当前暂存（因接收者离线而未投递）的消息总数 — 用于监控。
     */
    public int getPendingMessageCount() {
        int count = 0;
        for (List<PendingCanonicalDelivery> list : pendingMessages.values()) {
            count += list.size();
        }
        return count;
    }

    /**
     * 检查 Agent 是否在线。
     */
    public boolean isOnline(String agentId) {
        return agents.containsKey(agentId);
    }

    /** Minimal canonical context retained with a legacy projection. */
    public record CanonicalProjection(String messageId,
                                      String organizationId,
                                      String runId,
                                      String sourceAgentInstanceId,
                                      long sequence) {
        public CanonicalProjection {
            requireStableId(messageId, "messageId");
            requireStableId(organizationId, "organizationId");
            requireStableId(runId, "runId");
            requireStableId(sourceAgentInstanceId, "sourceAgentInstanceId");
            if (sequence < 1) {
                throw new IllegalArgumentException("sequence must be positive");
            }
        }

        private static void requireStableId(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " must be a non-blank stable id");
            }
        }

        private boolean matches(MailMessage message) {
            return message != null
                    && message.getSenderId() != null
                    && sourceAgentInstanceId.equals(message.getSenderId())
                    && message.getReceiverId() != null
                    && !message.getReceiverId().isBlank()
                    && !message.getReceiverId().equals(message.getSenderId());
        }
    }

    private record PendingCanonicalDelivery(MailMessage message,
                                            CanonicalProjection projection) {
        private PendingCanonicalDelivery {
            if (message == null || projection == null || !projection.matches(message)) {
                throw new IllegalArgumentException("pending delivery requires matching canonical context");
            }
        }

        private boolean matchesReceiver(String receiverId) {
            return receiverId != null
                    && message.getReceiverId().equals(receiverId)
                    && !receiverId.equals(projection.sourceAgentInstanceId());
        }
    }

    private static AgentMailbox.CanonicalDelivery mailboxDelivery(
            PendingCanonicalDelivery delivery) {
        return mailboxDelivery(delivery.projection(), delivery.message().getReceiverId());
    }

    private static AgentMailbox.CanonicalDelivery mailboxDelivery(
            CanonicalProjection projection, String receiverId) {
        return new AgentMailbox.CanonicalDelivery(
                projection.messageId(),
                projection.organizationId(),
                projection.runId(),
                projection.sourceAgentInstanceId(),
                receiverId,
                projection.sequence());
    }
}
