package com.ouisani.aios.core.team;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Agent 的私人信箱 (Actor Inbox)。
 * <p>
 * 基于 BlockingQueue 实现，结合 Java 21 Virtual Threads 的高效挂起等待：
 * 当 Agent 调用 readNext() 阻塞时，虚拟线程会自动让出载体线程，
 * 不消耗 OS 线程资源，实现百万级 Agent 并发。
 * <p>
 * 对标 oh-my-openagent 的 Team Mailbox 机制：
 * <pre>
 *   ┌─────────────┐    deliver()    ┌──────────────┐    readNext()   ┌─────────────┐
 *   │ Agent A     │ ──────────────→ │ Agent B      │ ←────────────── │ Agent B     │
 *   │ (Architect) │                 │ Mailbox      │                 │ (Coder)     │
 *   └─────────────┘                 └──────────────┘                 └─────────────┘
 * </pre>
 *
 * @see MailMessage
 */
public class AgentMailbox {

    private static final Logger log = LoggerFactory.getLogger(AgentMailbox.class);

    /** 信箱主人的 Agent ID */
    private final String ownerId;

    /** 优先级阻塞队列 — 系统级消息永远插队执行 */
    private final PriorityBlockingQueue<MailMessage> inbox = new PriorityBlockingQueue<>();

    /** 信箱容量监控 — 记录历史峰值，用于容量规划 */
    private int peakSize = 0;

    public AgentMailbox(String ownerId) {
        this.ownerId = ownerId;
    }

    /**
     * Legacy delivery is deliberately fail-closed.
     *
     * <p>A bare {@link MailMessage} carries no Organization, Run,
     * source-AgentInstance or sequence facts.  It must never be allowed to
     * become an in-process mailbox fact.  Canonical callers use
     * {@link #deliverCanonical(MailMessage, CanonicalDelivery)}.</p>
     *
     * @deprecated use {@link #deliverCanonical(MailMessage, CanonicalDelivery)}
     */
    @Deprecated
    public void deliver(MailMessage message) {
        throw new IllegalStateException("AGENT_MAILBOX_CANONICAL_CONTEXT_REQUIRED");
    }

    /**
     * Projects an already accepted canonical message into this compatibility
     * mailbox.  The context is retained at the leaf so a future caller cannot
     * accidentally replace the canonical projection with a bare message.
     *
     * @return {@code true} when the message was accepted into this mailbox;
     *         {@code false} when the projection does not match the mailbox
     *         owner or sender facts
     */
    public boolean deliverCanonical(MailMessage message, CanonicalDelivery delivery) {
        if (message == null || delivery == null || !delivery.matches(message, ownerId)) {
            log.warn("[Mailbox] canonical delivery rejected: context mismatch");
            return false;
        }
        enqueue(message);
        return true;
    }

    private void enqueue(MailMessage message) {
        inbox.offer(message);
        int currentSize = inbox.size();
        if (currentSize > peakSize) {
            peakSize = currentSize;
        }
        log.debug("[Mailbox] {} 收到来自 {} 的邮件 (Type: {}, Priority: {}, Queue: {})",
                ownerId, message.getSenderId(), message.getType(), message.getPriority(), currentSize);

        // 【广播邮件飞梭动效事件 — 供前端大屏渲染 Actor 间通讯动画】
        try {
            String payload = String.format(
                "{\"eventType\":\"MAIL_DELIVERED\", \"sender\":\"%s\", \"receiver\":\"%s\", \"mailType\":\"%s\", \"timestamp\":%d}",
                message.getSenderId(), ownerId, message.getType().name(), System.currentTimeMillis()
            );
            com.ouisani.aios.core.network.EventBus.instance().broadcast("sys.telemetry.events", payload);
        } catch (Exception ignore) {}
    }

    /** Minimal immutable context retained with a canonical mailbox projection. */
    public record CanonicalDelivery(String messageId,
                                    String organizationId,
                                    String runId,
                                    String sourceAgentInstanceId,
                                    String receiverId,
                                    long sequence) {
        public CanonicalDelivery {
            requireStableId(messageId, "messageId");
            requireStableId(organizationId, "organizationId");
            requireStableId(runId, "runId");
            requireStableId(sourceAgentInstanceId, "sourceAgentInstanceId");
            requireStableId(receiverId, "receiverId");
            if (sequence < 1) {
                throw new IllegalArgumentException("sequence must be positive");
            }
        }

        private boolean matches(MailMessage message, String expectedReceiverId) {
            return message != null
                    && expectedReceiverId != null
                    && receiverId.equals(expectedReceiverId)
                    && sourceAgentInstanceId.equals(message.getSenderId())
                    && receiverId.equals(message.getReceiverId())
                    && !sourceAgentInstanceId.equals(receiverId);
        }

        private static void requireStableId(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " must be a non-blank stable id");
            }
        }
    }

    /**
     * 阻塞读取信箱 — 结合 Java 21 虚拟线程，阻塞不消耗 OS 线程。
     * <p>
     * 适用于 Agent 的主循环：while(alive) { msg = mailbox.readNext(30, SECONDS); ... }
     *
     * @param timeout 超时时间
     * @param unit    时间单位
     * @return 收到的消息，超时返回 null
     */
    public MailMessage readNext(long timeout, TimeUnit unit) throws InterruptedException {
        return inbox.poll(timeout, unit);
    }

    /**
     * 无阻塞读取 — 扫一眼信箱有没有新信，没有立即返回 null。
     */
    public MailMessage checkNext() {
        return inbox.poll();
    }

    /**
     * 批量读取 — 一次性取出所有积压消息（非阻塞）。
     * 适用于 Agent 被唤醒后批量处理积压邮件。
     */
    public List<MailMessage> drainAll() {
        List<MailMessage> messages = new ArrayList<>();
        inbox.drainTo(messages);
        return messages;
    }

    /**
     * 按类型筛选读取 — 只取出特定类型的消息，其余放回队列。
     */
    public MailMessage readByType(MailMessage.MessageType type, long timeout, TimeUnit unit)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + unit.toMillis(timeout);
        List<MailMessage> skipped = new ArrayList<>();

        try {
            while (System.currentTimeMillis() < deadline) {
                MailMessage msg = inbox.poll(100, TimeUnit.MILLISECONDS);
                if (msg == null) continue;

                if (msg.getType() == type) {
                    return msg;
                }
                skipped.add(msg);
            }
            return null;
        } finally {
            // 放回非目标类型的消息
            for (MailMessage msg : skipped) {
                inbox.offer(msg);
            }
        }
    }

    /** 当前信箱积压数量 */
    public int size() {
        return inbox.size();
    }

    /** 信箱是否为空 */
    public boolean isEmpty() {
        return inbox.isEmpty();
    }

    /** 历史峰值积压量 */
    public int getPeakSize() {
        return peakSize;
    }

    /** 信箱主人 ID */
    public String getOwnerId() {
        return ownerId;
    }

    /**
     * 清空信箱 — Agent 销毁时调用。
     */
    public void clear() {
        int cleared = inbox.size();
        inbox.clear();
        if (cleared > 0) {
            log.debug("[Mailbox] {} cleared {} undelivered messages", ownerId, cleared);
        }
    }
}
