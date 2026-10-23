package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.team.TeamRegistry;
import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.integration.StructuredA2aMessageIngress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;

/**
 * A2A 联邦管理器 — 借鉴 Agent Zero 的 A2A 协议。
 * <p>
 * 管理跨节点 Agent 联邦，支持：
 * - 节点注册/注销
 * - 跨节点消息路由
 * - 内部 MailMessage 与外部 A2A 消息的桥接
 * - 节点发现和能力匹配
 * <p>
 * OS 类比：分布式系统的 RPC 框架 — 将本地调用透明地路由到远程节点。
 */
public class A2aFederation {
    private static final Logger log = LoggerFactory.getLogger(A2aFederation.class);

    private static final A2aFederation INSTANCE = new A2aFederation();
    private static final long HEARTBEAT_TIMEOUT_MS = 60_000L;

    /** 本节点 ID */
    private volatile String localNodeId = "aios-local-" + System.currentTimeMillis() % 10000;

    /** 已注册的远程节点：nodeId → A2aNodeDescriptor */
    private final ConcurrentHashMap<String, A2aNodeDescriptor> remoteNodes = new ConcurrentHashMap<>();

    /** 待回复的请求：messageId → CompletableFuture */
    private final ConcurrentHashMap<String, CompletableFuture<A2aMessage>> pendingRequests = new ConcurrentHashMap<>();

    /** 消息处理器 */
    private final List<A2aMessageHandler> messageHandlers = new CopyOnWriteArrayList<>();

    /** Optional explicit composition hook for the canonical structured-message ingress. */
    private volatile StructuredA2aMessageIngress structuredMessageIngress;

    /** Lazily created or explicitly injected remote transport. */
    private volatile A2aRemoteHttpTransport remoteHttpTransport;

    /** Process-local guard; durable idempotency is still provided by AgentMessageService. */
    private final ConcurrentHashMap<String, String> acceptedRemoteEvents = new ConcurrentHashMap<>();

    /** Explicit SQLite trust/event boundary mounted by the server composition. */
    private volatile SqliteA2aRemoteBoundaryRepository remoteBoundary;
    private volatile TrustAnchorSecretResolver trustAnchorSecretResolver;
    /** Canonical-only outbound action sender mounted by the same composition. */
    private volatile StructuredA2aRemoteSender structuredA2aRemoteSender;

    /** Explicit compatibility boundary for legacy A2A notification channels. */
    private final A2aEventPublisher eventPublisher;

    /**
     * Legacy local mailbox routing is an explicit opt-in.  The default
     * product composition must not turn an unscoped A2A payload into a local
     * Agent action.  Compatibility deployments may enable it while they
     * migrate their sender to the structured ingress.
     */
    private volatile boolean legacyA2aCompatibilityEnabled = false;

    private A2aFederation() {
        this(new LegacyA2aEventBusPublisher());
    }

    A2aFederation(A2aEventPublisher eventPublisher) {
        this.eventPublisher = Objects.requireNonNull(eventPublisher,
                "A2A event publisher must not be null");
    }

    /** Package-private fixture seam; production composition continues using the singleton. */
    static A2aFederation forTesting(A2aEventPublisher eventPublisher) {
        return new A2aFederation(eventPublisher);
    }

    public static A2aFederation getInstance() { return INSTANCE; }

    // ── 节点管理 ──

    /**
     * 注册远程节点。
     */
    public RegistrationResult registerRemoteNode(A2aNodeDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "A2A node descriptor must not be null");
        SqliteA2aRemoteBoundaryRepository boundary = remoteBoundary;
        if (boundary != null) {
            SqliteA2aRemoteBoundaryRepository.RegistrationResult result =
                    boundary.register(descriptor, java.time.Clock.systemUTC().instant());
            if (result.status() == SqliteA2aRemoteBoundaryRepository.Status.ACCEPTED
                    || result.status() == SqliteA2aRemoteBoundaryRepository.Status.DUPLICATE) {
                remoteNodes.put(descriptor.getNodeId(), descriptor);
            }
            if (result.status() == SqliteA2aRemoteBoundaryRepository.Status.ACCEPTED) {
                publishNodeRegistered(descriptor);
            }
            return new RegistrationResult(result.status() == SqliteA2aRemoteBoundaryRepository.Status.ACCEPTED
                    ? RegistrationStatus.ACCEPTED
                    : result.status() == SqliteA2aRemoteBoundaryRepository.Status.DUPLICATE
                    ? RegistrationStatus.DUPLICATE : RegistrationStatus.REJECTED,
                    descriptor.getNodeId(), result.reasonCode());
        }
        // Source-compatible in-process callers remain available while the
        // server composition is not mounted.  An anchored registration is
        // never accepted into memory only; the HTTP registration route is
        // therefore fail-closed if the persistent boundary is unavailable.
        if (descriptor.getTrustAnchorRef() != null && !descriptor.getTrustAnchorRef().isBlank()) {
            return new RegistrationResult(RegistrationStatus.REJECTED, descriptor.getNodeId(),
                    "A2A_TRUST_STORE_UNAVAILABLE");
        }
        remoteNodes.put(descriptor.getNodeId(), descriptor);
        publishNodeRegistered(descriptor);
        return new RegistrationResult(RegistrationStatus.ACCEPTED, descriptor.getNodeId(),
                descriptor.getTrustAnchorRef() == null
                        ? "A2A_NODE_EPHEMERAL_COMPATIBILITY" : "A2A_NODE_TRUST_ANCHORED");
    }

    private void publishNodeRegistered(A2aNodeDescriptor descriptor) {
        log.info("[A2A] 远程节点已注册: nodeId='{}', endpoint='{}', capabilities={}",
                descriptor.getNodeId(), descriptor.getEndpoint(), descriptor.getCapabilities());
        eventPublisher.publish("sys.a2a.node_registered",
                "{\"nodeId\":\"" + descriptor.getNodeId() + "\"}");
    }

    /**
     * 注销远程节点。
     */
    public void deregisterRemoteNode(String nodeId) {
        A2aNodeDescriptor removed = remoteNodes.remove(nodeId);
        SqliteA2aRemoteBoundaryRepository boundary = remoteBoundary;
        if (boundary != null) {
            boundary.revoke(nodeId, java.time.Clock.systemUTC().instant());
        }
        if (removed != null) {
            log.info("[A2A] 远程节点已注销: nodeId='{}'", nodeId);
            eventPublisher.publish("sys.a2a.node_deregistered",
                    "{\"nodeId\":\"" + nodeId + "\"}");
        }
    }

    /**
     * 获取所有远程节点。
     */
    public Collection<A2aNodeDescriptor> getRemoteNodes() {
        return Collections.unmodifiableCollection(remoteNodes.values());
    }

    /**
     * 按能力查找节点。
     */
    public List<A2aNodeDescriptor> findNodesByCapability(A2aProtocol.Capability cap) {
        return remoteNodes.values().stream()
                .filter(n -> n.hasCapability(cap) && n.isAlive(HEARTBEAT_TIMEOUT_MS))
                .toList();
    }

    // ── 消息路由 ──

    /**
     * 发送 A2A 消息到远程节点。
     * <p>
     * 如果目标节点是本节点，结构化消息进入 canonical ingress；旧的
     * 无作用域 TASK_DELEGATE 不再直接桥接到内部 TeamRegistry。
     * 如果是远程节点，action-bearing 消息必须通过
     * {@link StructuredA2aRemoteSender}；旧的无作用域控制消息也不再直接
     * 走 HTTP，缺少 canonical control boundary 时固定拒绝，以免绕过
     * durable event claim 和 Evidence。
     */
    public CompletableFuture<A2aMessage> sendMessage(A2aMessage message) {
        if (message == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("A2A_MESSAGE_MISSING"));
        }
        // 本地路由
        if (localNodeId.equals(message.getTargetNodeId())) {
            return routeToLocal(message);
        }

        // 远程路由
        CompletableFuture<A2aMessage> future = new CompletableFuture<>();
        pendingRequests.put(message.getMessageId(), future);

        A2aNodeDescriptor targetNode = remoteNodes.get(message.getTargetNodeId());
        if (targetNode == null) {
            future.completeExceptionally(new RuntimeException("Target node not found: " + message.getTargetNodeId()));
            pendingRequests.remove(message.getMessageId());
            return future;
        }

        A2aRemoteMessageValidator.Validation validation =
                A2aRemoteMessageValidator.outbound(message, localNodeId, targetNode.getNodeId());
        if (!validation.valid()) {
            log.warn("[A2A] remote send rejected: reason={}", validation.reasonCode());
            future.completeExceptionally(new IllegalStateException(validation.reasonCode()));
            pendingRequests.remove(message.getMessageId());
            return future;
        }

        CompletableFuture<?> sendResult;
        if (isActionBearingRemoteType(message.getType())) {
            StructuredA2aRemoteSender sender = structuredA2aRemoteSender;
            if (sender == null) {
                future.completeExceptionally(new IllegalStateException("A2A_CANONICAL_EGRESS_REQUIRED"));
                pendingRequests.remove(message.getMessageId());
                return future;
            }
            final com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope envelope;
            try {
                envelope = AgentMessageCodec.decode(message.getPayload());
            } catch (RuntimeException invalid) {
                future.completeExceptionally(new IllegalStateException("A2A_CANONICAL_ENVELOPE_INVALID"));
                pendingRequests.remove(message.getMessageId());
                return future;
            }
            sendResult = sender.send(envelope, message.getTargetNodeId(), message.getTargetAgentId());
        } else {
            // The old control-message HTTP path had no canonical Run/identity
            // context or durable event claim.  Keep the API source-compatible
            // but fail closed before any transport call.  A future control
            // sender must be an explicit canonical boundary, not a fallback.
            future.completeExceptionally(new IllegalStateException(
                    "A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED"));
            pendingRequests.remove(message.getMessageId(), future);
            return future;
        }
        sendResult.whenComplete((result, failure) -> {
            if (failure != null) {
                log.warn("[A2A] remote send failed: reason={}", safeReason(failure.getCause()));
                if (!future.isDone()) {
                    future.completeExceptionally(new IllegalStateException("A2A_HTTP_FAILURE"));
                }
                pendingRequests.remove(message.getMessageId(), future);
                return;
            }
            boolean accepted = result instanceof A2aRemoteHttpTransport.SendResult transport
                    ? transport.status() == A2aRemoteHttpTransport.Status.ACCEPTED
                    : result instanceof StructuredA2aRemoteSender.SendResult structured
                    && (structured.status() == StructuredA2aRemoteSender.SendStatus.SENT
                    || structured.status() == StructuredA2aRemoteSender.SendStatus.DUPLICATE);
            if (!accepted) {
                String reason = result instanceof A2aRemoteHttpTransport.SendResult transport
                        ? transport.reasonCode()
                        : result instanceof StructuredA2aRemoteSender.SendResult structured
                        ? structured.reasonCode() : "A2A_HTTP_FAILURE";
                int attempts = result instanceof A2aRemoteHttpTransport.SendResult transport
                        ? transport.attempts()
                        : result instanceof StructuredA2aRemoteSender.SendResult structured
                        ? structured.attempts() : 0;
                log.warn("[A2A] remote send rejected: reason={}, attempts={}",
                        reason, attempts);
                if (!future.isDone()) {
                    future.completeExceptionally(new IllegalStateException(reason));
                }
                pendingRequests.remove(message.getMessageId(), future);
            }
        });

        // 设置超时
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.schedule(() -> {
            if (!future.isDone()) {
                future.completeExceptionally(new RuntimeException("A2A request timeout"));
                pendingRequests.remove(message.getMessageId());
            }
        }, 30, TimeUnit.SECONDS);
        scheduler.shutdown();

        return future;
    }

    /**
     * Transport-only seam for the canonical remote sender.  Action-bearing
     * callers must use {@link StructuredA2aRemoteSender}; this method does
     * not accept or convert legacy free-form payloads.  It deliberately
     * returns the bounded transport result instead of the reply future used
     * by the old request/response API, so the durable event ledger can be
     * finalized at the HTTP acceptance boundary.
     */
    CompletableFuture<A2aRemoteHttpTransport.SendResult> sendStructuredTransport(
            A2aMessage message) {
        if (message == null || message.getTargetNodeId() == null
                || message.getTargetNodeId().isBlank()) {
            return CompletableFuture.completedFuture(
                    A2aRemoteHttpTransport.SendResult.rejected("A2A_TARGET_NODE_MISSING", 0));
        }
        if (localNodeId.equals(message.getTargetNodeId())) {
            return CompletableFuture.completedFuture(
                    A2aRemoteHttpTransport.SendResult.rejected("A2A_REMOTE_TARGET_REQUIRED", 0));
        }
        A2aNodeDescriptor targetNode = remoteNodes.get(message.getTargetNodeId());
        if (targetNode == null) {
            return CompletableFuture.completedFuture(
                    A2aRemoteHttpTransport.SendResult.rejected("A2A_TARGET_NODE_UNKNOWN", 0));
        }
        return sendOverHttp(targetNode.getEndpoint(), message);
    }

    /**
     * Strict remote callback boundary used by the HTTP route.  Local legacy
     * callers continue to use {@link #handleIncomingMessage(A2aMessage)} and
     * cannot accidentally gain the remote trust rules.
     */
    /**
     * Source-compatible in-process callback.  The HTTP route must use the
     * overload carrying a signature; this method intentionally does not claim
     * to authenticate a remote network peer.
     */
    public RemoteIngressResult handleIncomingRemoteMessage(A2aMessage message) {
        return handleIncomingRemoteMessage(message, null, false);
    }

    /** Authenticated remote callback boundary used by the HTTP route. */
    public RemoteIngressResult handleIncomingRemoteMessage(A2aMessage message, String signature) {
        return handleIncomingRemoteMessage(message, signature, true);
    }

    private RemoteIngressResult handleIncomingRemoteMessage(A2aMessage message,
                                                             String signature,
                                                             boolean requireTrustAnchor) {
        if (requireTrustAnchor) {
            String trustFailure = verifyRemoteTrust(message, signature);
            if (trustFailure != null) {
                log.warn("[A2A] remote ingress rejected: reason={}", trustFailure);
                return RemoteIngressResult.rejected(message, trustFailure);
            }
        }
        A2aRemoteMessageValidator.Validation validation =
                A2aRemoteMessageValidator.inbound(message, localNodeId, remoteNodes);
        if (!validation.valid()) {
            log.warn("[A2A] remote ingress rejected: reason={}", validation.reasonCode());
            return RemoteIngressResult.rejected(message, validation.reasonCode());
        }

        if (validation.envelope() != null) {
            SqliteA2aRemoteBoundaryRepository boundary = remoteBoundary;
            SqliteA2aRemoteBoundaryRepository.EventClaim durableClaim = null;
            if (requireTrustAnchor) {
                if (boundary == null) {
                    return RemoteIngressResult.rejected(message, "A2A_EVENT_LEDGER_UNAVAILABLE");
                }
                try {
                    durableClaim = boundary.beginEvent(message.getEventId(),
                            message.getSenderNodeId(), message.getRunId(),
                            validation.envelope().messageId().value(),
                            java.time.Clock.systemUTC().instant());
                } catch (RuntimeException failure) {
                    return RemoteIngressResult.rejected(message, "A2A_EVENT_LEDGER_UNAVAILABLE");
                }
                if (durableClaim.status() == SqliteA2aRemoteBoundaryRepository.Status.CONFLICT) {
                    return RemoteIngressResult.rejected(message,
                            "A2A_EVENT_ID_REUSED_ACROSS_SCOPE");
                }
                if (durableClaim.status() == SqliteA2aRemoteBoundaryRepository.Status.REJECTED) {
                    return RemoteIngressResult.rejected(message, durableClaim.reasonCode());
                }
                if (durableClaim.status() == SqliteA2aRemoteBoundaryRepository.Status.DUPLICATE) {
                    completePendingReply(message);
                    return RemoteIngressResult.duplicate(message, durableClaim.reasonCode());
                }
            } else {
                String priorRun = acceptedRemoteEvents.get(message.getEventId());
                if (priorRun != null) {
                    if (!priorRun.equals(message.getRunId())) {
                        return RemoteIngressResult.rejected(message, "A2A_EVENT_ID_REUSED_ACROSS_RUN");
                    }
                    completePendingReply(message);
                    return RemoteIngressResult.duplicate(message, "A2A_EVENT_DUPLICATE");
                }
            }

            StructuredA2aMessageIngress.IngestResult structured = ingestStructuredMessage(message);
            if (structured == null) {
                // Leave a durable claim PENDING.  A later process with a
                // mounted canonical ingress may safely retry this event.
                return RemoteIngressResult.rejected(message, "A2A_CANONICAL_INGRESS_UNAVAILABLE");
            }
            if (structured.status() == StructuredA2aMessageIngress.Status.REJECTED) {
                finishRemoteEvent(boundary, message, validation.envelope(),
                        SqliteA2aRemoteBoundaryRepository.EventState.REJECTED,
                        structured.reasonCode(), requireTrustAnchor);
                return RemoteIngressResult.rejected(message, structured.reasonCode());
            }
            if (structured.status() == StructuredA2aMessageIngress.Status.NOT_STRUCTURED) {
                finishRemoteEvent(boundary, message, validation.envelope(),
                        SqliteA2aRemoteBoundaryRepository.EventState.REJECTED,
                        "A2A_STRUCTURED_PAYLOAD_REQUIRED", requireTrustAnchor);
                return RemoteIngressResult.rejected(message, "A2A_STRUCTURED_PAYLOAD_REQUIRED");
            }
            if (requireTrustAnchor) {
                finishRemoteEvent(boundary, message, validation.envelope(),
                        SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED,
                        structured.reasonCode(), true);
            } else {
                acceptedRemoteEvents.putIfAbsent(message.getEventId(), message.getRunId());
            }
            completePendingReply(message);
            return structured.status() == StructuredA2aMessageIngress.Status.DUPLICATE
                    ? RemoteIngressResult.duplicate(message, structured.reasonCode())
                    : RemoteIngressResult.accepted(message, structured.reasonCode());
        }

        if (message.getReplyTo() != null && !pendingRequests.containsKey(message.getReplyTo())) {
            return RemoteIngressResult.rejected(message, "A2A_REPLY_NOT_PENDING");
        }

        // Heartbeat/status are transport control messages, not Agent actions.
        // They still require the versioned and addressed wire envelope above.
        if (message.getType() == A2aProtocol.MessageType.HEARTBEAT) {
            handleHeartbeat(message);
            return RemoteIngressResult.accepted(message, "A2A_HEARTBEAT_ACCEPTED");
        }
        if (message.getType() == A2aProtocol.MessageType.STATUS_QUERY) {
            if (!handleStatusQuery(message)) {
                return RemoteIngressResult.rejected(message,
                        "A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED");
            }
            return RemoteIngressResult.accepted(message, "A2A_STATUS_QUERY_ACCEPTED");
        }
        if (message.getType() == A2aProtocol.MessageType.STATUS_RESPONSE) {
            completePendingReply(message);
            return RemoteIngressResult.accepted(message, "A2A_STATUS_RESPONSE_ACCEPTED");
        }
        return RemoteIngressResult.rejected(message, "A2A_STRUCTURED_PAYLOAD_REQUIRED");
    }

    /**
     * 处理收到的 A2A 消息 — 从远程节点接收。
     * <p>
     * 桥接到内部 TeamRegistry 或直接处理。
     */
    public void handleIncomingMessage(A2aMessage message) {
        log.info("[A2A] 收到消息: type={}, from={}/{}, to={}/{}",
                message.getType(), message.getSenderNodeId(), message.getSenderAgentId(),
                message.getTargetNodeId(), message.getTargetAgentId());

        // 1. 检查是否是回复
        if (message.getReplyTo() != null) {
            CompletableFuture<A2aMessage> future = pendingRequests.remove(message.getReplyTo());
            if (future != null) {
                future.complete(message);
                return;
            }
        }

        // Keep broadcast delivery behind its named canonical sender boundary.
        // The method handles both structured ingress and raw fail-closed
        // rejection; it must not be skipped by the generic early return.
        if (message.getType() == A2aProtocol.MessageType.BROADCAST) {
            broadcastToLocalAgents(message);
            return;
        }

        if (routeToStructuredMessageService(message)) {
            return;
        }

        if (!legacyA2aCompatibilityEnabled && hasLegacyLocalDelivery(message)) {
            log.warn("[A2A] 拒绝未结构化本地投递: reason=A2A_CANONICAL_CONTEXT_REQUIRED, type={}",
                    message.getType());
            return;
        }

        // 2. The legacy compatibility flag never authorizes an unscoped
        // broadcast.  Both task and broadcast delivery require a canonical
        // AgentMessageEnvelope; only transport-control messages remain on
        // this old switch.
        switch (message.getType()) {
            case TASK_DELEGATE -> bridgeToLocalAgent(message);
            case BROADCAST -> broadcastToLocalAgents(message);
            case STATUS_QUERY -> handleStatusQuery(message);
            case HEARTBEAT -> handleHeartbeat(message);
            default -> log.warn("[A2A] 未知消息类型: {}", message.getType());
        }

        // 3. 通知消息处理器
        for (A2aMessageHandler handler : messageHandlers) {
            try {
                handler.handle(message);
            } catch (Exception e) {
                log.warn("[A2A] 消息处理器异常: {}", e.getMessage());
            }
        }
    }

    // ── 内部桥接 ──

    /**
     * 将 A2A 消息桥接到本地 Agent。
     */
    private CompletableFuture<A2aMessage> routeToLocal(A2aMessage message) {
        CompletableFuture<A2aMessage> future = new CompletableFuture<>();

        if (routeToStructuredMessageService(message)) {
            return future;
        }

        if (!legacyA2aCompatibilityEnabled && hasLegacyLocalDelivery(message)) {
            future.completeExceptionally(new IllegalStateException("A2A_CANONICAL_CONTEXT_REQUIRED"));
            return future;
        }

        if (message.getType() == A2aProtocol.MessageType.BROADCAST) {
            // A raw broadcast has no authenticated Run/AgentInstance,
            // delegation, policy or Action digest.  Do not leave callers
            // waiting forever and do not re-enter TeamRegistry.
            future.completeExceptionally(new IllegalStateException(
                    "A2A_CANONICAL_CONTEXT_REQUIRED"));
            return future;
        }

        if (message.getType() == A2aProtocol.MessageType.TASK_DELEGATE) {
            bridgeToLocalAgent(message);
            future.completeExceptionally(new IllegalStateException(
                    "A2A_CANONICAL_CONTEXT_REQUIRED"));
        }

        return future;
    }

    private boolean routeToStructuredMessageService(A2aMessage message) {
        return ingestStructuredMessage(message) != null;
    }

    private StructuredA2aMessageIngress.IngestResult ingestStructuredMessage(A2aMessage message) {
        StructuredA2aMessageIngress ingress = structuredMessageIngress;
        if (ingress == null || !ingress.accepts(message)) return null;
        StructuredA2aMessageIngress.IngestResult result = ingress.ingest(message);
        if (result.status() == StructuredA2aMessageIngress.Status.REJECTED) {
            log.warn("[A2A] canonical message rejected: reason={}", result.reasonCode());
        } else {
            log.debug("[A2A] canonical message handled: status={}, reason={}",
                    result.status(), result.reasonCode());
        }
        return result;
    }

    private static boolean hasLegacyLocalDelivery(A2aMessage message) {
        return message != null
                && (message.getType() == A2aProtocol.MessageType.TASK_DELEGATE
                || message.getType() == A2aProtocol.MessageType.BROADCAST);
    }

    private static boolean isActionBearingRemoteType(A2aProtocol.MessageType type) {
        return type == A2aProtocol.MessageType.TASK_DELEGATE
                || type == A2aProtocol.MessageType.TASK_RESULT
                || type == A2aProtocol.MessageType.BROADCAST
                || type == A2aProtocol.MessageType.AGENT_MESSAGE;
    }

    private void bridgeToLocalAgent(A2aMessage message) {
        // This method is intentionally retained as a named compatibility
        // boundary for source-level callers and the inventory.  A raw A2A
        // payload has no authenticated Run, AgentInstance, Delegation,
        // PolicyDecision or Action digest, so it must stop here.  Structured
        // payloads are handled earlier by StructuredA2aMessageIngress and
        // never pass through this legacy method.
        log.warn("[A2A] legacy TASK_DELEGATE rejected: "
                        + "reason=A2A_CANONICAL_CONTEXT_REQUIRED");
    }

    private void broadcastToLocalAgents(A2aMessage message) {
        // This named method remains for source compatibility and inventory
        // precision.  It is no longer a legacy TeamRegistry broadcaster:
        // structured payloads are submitted to the same canonical ingress
        // used by the normal inbound path, while raw payloads are denied.
        StructuredA2aMessageIngress.IngestResult result = ingestStructuredMessage(message);
        if (result == null) {
            log.warn("[A2A] legacy BROADCAST rejected: "
                    + "reason=A2A_CANONICAL_CONTEXT_REQUIRED");
        } else if (result.status() == StructuredA2aMessageIngress.Status.REJECTED) {
            log.warn("[A2A] canonical BROADCAST rejected: reason={}", result.reasonCode());
        }
    }

    private boolean handleStatusQuery(A2aMessage message) {
        // The old implementation read the in-memory TeamRegistry and sent a
        // free-form STATUS_RESPONSE directly through sendOverHttp.  That
        // reply had no canonical Run/identity/delegation/event-ledger scope.
        // Keep the inbound method source-compatible, but do not disclose
        // state or perform a network write until an explicit control-reply
        // boundary is injected.
        log.warn("[A2A] status query rejected: reason=A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED");
        return false;
    }

    private void handleHeartbeat(A2aMessage message) {
        A2aNodeDescriptor node = remoteNodes.get(message.getSenderNodeId());
        if (node != null) {
            node.updateHeartbeat();
        }
    }

    // ── HTTP 传输 ──

    private CompletableFuture<A2aRemoteHttpTransport.SendResult> sendOverHttp(
            String endpoint, A2aMessage message) {
        // The transport leaf owns only bounded HTTP I/O.  It never dispatches
        // a message; the caller has already passed the remote identity and
        // canonical Run-scope validation above.
        A2aRemoteMessageValidator.Validation validation =
                A2aRemoteMessageValidator.outbound(message, localNodeId,
                        message == null ? null : message.getTargetNodeId());
        if (!validation.valid()) {
            return CompletableFuture.completedFuture(
                    A2aRemoteHttpTransport.SendResult.rejected(validation.reasonCode(), 0));
        }
        String signature = signatureFor(message);
        if (signature == null) {
            return CompletableFuture.completedFuture(
                    A2aRemoteHttpTransport.SendResult.rejected("A2A_TRUST_ANCHOR_UNAVAILABLE", 0));
        }
        return CompletableFuture.supplyAsync(() -> remoteTransport().send(endpoint, message, signature));
    }

    private String verifyRemoteTrust(A2aMessage message, String signature) {
        if (message == null) return "A2A_MESSAGE_MISSING";
        SqliteA2aRemoteBoundaryRepository boundary = remoteBoundary;
        TrustAnchorSecretResolver resolver = trustAnchorSecretResolver;
        if (boundary == null || resolver == null) return "A2A_TRUST_STORE_UNAVAILABLE";
        A2aNodeDescriptor node = remoteNodes.get(message.getSenderNodeId());
        if (node == null) return "A2A_SOURCE_NODE_UNKNOWN";
        String ref = node.getTrustAnchorRef();
        if (ref == null || ref.isBlank()) return "A2A_TRUST_ANCHOR_MISSING";
        final String secret;
        try {
            secret = resolver.resolve(ref);
        } catch (RuntimeException failure) {
            return "A2A_TRUST_ANCHOR_UNAVAILABLE";
        }
        return A2aTrustAnchorSigner.verify(message, signature, secret)
                ? null : "A2A_SIGNATURE_INVALID";
    }

    private String signatureFor(A2aMessage message) {
        SqliteA2aRemoteBoundaryRepository boundary = remoteBoundary;
        TrustAnchorSecretResolver resolver = trustAnchorSecretResolver;
        if (boundary == null || resolver == null || message == null) return null;
        A2aNodeDescriptor node = remoteNodes.get(message.getTargetNodeId());
        if (node == null || node.getTrustAnchorRef() == null) return null;
        try {
            String secret = resolver.resolve(node.getTrustAnchorRef());
            return A2aTrustAnchorSigner.sign(message, secret);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private void finishRemoteEvent(SqliteA2aRemoteBoundaryRepository boundary,
                                   A2aMessage message,
                                   com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope envelope,
                                   SqliteA2aRemoteBoundaryRepository.EventState state,
                                   String reason,
                                   boolean durable) {
        if (!durable || boundary == null || message == null || envelope == null) return;
        try {
            boundary.finishEvent(message.getEventId(), message.getSenderNodeId(),
                    message.getRunId(), envelope.messageId().value(), state, reason,
                    java.time.Clock.systemUTC().instant());
        } catch (RuntimeException failure) {
            log.warn("[A2A] remote event ledger finalization failed: reason=A2A_EVENT_LEDGER_WRITE_FAILED");
        }
    }

    private A2aRemoteHttpTransport remoteTransport() {
        A2aRemoteHttpTransport current = remoteHttpTransport;
        if (current != null) return current;
        synchronized (this) {
            if (remoteHttpTransport == null) remoteHttpTransport = new A2aRemoteHttpTransport();
            return remoteHttpTransport;
        }
    }

    /**
     * Mounts the persistent remote-node trust and event ledger.  Loading is
     * performed at composition time, so a process restart cannot silently
     * forget an operator-approved node.
     */
    public synchronized void configureRemoteBoundary(
            SqliteA2aRemoteBoundaryRepository boundary,
            TrustAnchorSecretResolver secretResolver) {
        this.remoteBoundary = boundary;
        this.trustAnchorSecretResolver = secretResolver;
        this.acceptedRemoteEvents.clear();
        remoteNodes.clear();
        if (boundary != null) {
            if (secretResolver == null) {
                throw new IllegalArgumentException("A2A_TRUST_ANCHOR_RESOLVER_REQUIRED");
            }
            boundary.activeNodes().forEach(node -> remoteNodes.put(node.getNodeId(), node));
        }
    }

    /** Mounts the canonical action sender owned by the current composition. */
    public synchronized void configureStructuredA2aRemoteSender(
            StructuredA2aRemoteSender sender) {
        this.structuredA2aRemoteSender = Objects.requireNonNull(sender,
                "structured A2A remote sender must not be null");
    }

    /** Clears only the sender still owned by the caller's composition. */
    public synchronized void clearStructuredA2aRemoteSender(
            StructuredA2aRemoteSender expected) {
        if (expected == null || structuredA2aRemoteSender == expected) {
            structuredA2aRemoteSender = null;
        }
    }

    /** Clears only the currently mounted boundary instance. */
    public synchronized void clearRemoteBoundary(SqliteA2aRemoteBoundaryRepository expected) {
        if (expected == null || remoteBoundary == expected) {
            remoteBoundary = null;
            trustAnchorSecretResolver = null;
            acceptedRemoteEvents.clear();
            remoteNodes.clear();
        }
    }

    private void completePendingReply(A2aMessage message) {
        if (message == null || message.getReplyTo() == null) return;
        CompletableFuture<A2aMessage> future = pendingRequests.remove(message.getReplyTo());
        if (future != null) future.complete(message);
    }

    private static String safeReason(Throwable failure) {
        if (failure == null) return "A2A_HTTP_FAILURE";
        return failure.getClass().getSimpleName().replaceAll("[^A-Za-z0-9]", "_");
    }

    // ── 消息处理器 ──

    /**
     * 注册 A2A 消息处理器。
     */
    public void registerHandler(A2aMessageHandler handler) {
        messageHandlers.add(handler);
    }

    /**
     * A2A 消息处理器接口。
     */
    @FunctionalInterface
    public interface A2aMessageHandler {
        void handle(A2aMessage message);
    }

    // ── Getters ──

    public String getLocalNodeId() { return localNodeId; }
    public void setLocalNodeId(String nodeId) { this.localNodeId = nodeId; }
    /**
     * Installs the canonical structured-message ingress for an application
     * composition.  Null clears the hook; no global registry is created.
     */
    public void configureStructuredMessageIngress(StructuredA2aMessageIngress ingress) {
        this.structuredMessageIngress = ingress;
    }

    /**
     * Clears an ingress only when it is still owned by the caller. This keeps
     * an older server instance from detaching a newer composition during
     * shutdown.
     */
    public void clearStructuredMessageIngress(StructuredA2aMessageIngress expected) {
        if (expected == null || this.structuredMessageIngress == expected) {
            this.structuredMessageIngress = null;
        }
    }

    /** Package-private injection seam used by local transport tests. */
    void configureRemoteHttpTransport(A2aRemoteHttpTransport transport) {
        this.remoteHttpTransport = Objects.requireNonNull(transport,
                "remote HTTP transport must not be null");
    }

    /**
     * Enables the old unscoped TeamRegistry bridge for an explicitly marked
     * compatibility composition.  It is disabled by default and must not be
     * used as a substitute for canonical identity or authorization.
     */
    public void configureLegacyA2aCompatibility(boolean enabled) {
        this.legacyA2aCompatibilityEnabled = enabled;
    }

    public boolean isLegacyA2aCompatibilityEnabled() {
        return legacyA2aCompatibilityEnabled;
    }
    public int remoteNodeCount() { return remoteNodes.size(); }

    /** Structured result returned by the remote HTTP callback boundary. */
    public record RemoteIngressResult(Status status, String eventId, String reasonCode) {
        public RemoteIngressResult {
            status = Objects.requireNonNull(status, "remote ingress status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "remote ingress reason must not be null");
        }

        static RemoteIngressResult accepted(A2aMessage message, String reason) {
            return new RemoteIngressResult(Status.ACCEPTED,
                    message == null ? null : message.getEventId(), reason);
        }

        static RemoteIngressResult duplicate(A2aMessage message, String reason) {
            return new RemoteIngressResult(Status.DUPLICATE,
                    message == null ? null : message.getEventId(), reason);
        }

        static RemoteIngressResult rejected(A2aMessage message, String reason) {
            return new RemoteIngressResult(Status.REJECTED,
                    message == null ? null : message.getEventId(), reason);
        }
    }

    @FunctionalInterface
    public interface TrustAnchorSecretResolver {
        String resolve(String secretRef);
    }

    public record RegistrationResult(RegistrationStatus status, String nodeId, String reasonCode) {
        public RegistrationResult {
            status = Objects.requireNonNull(status, "registration status must not be null");
            nodeId = Objects.requireNonNull(nodeId, "registration node id must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "registration reason must not be null");
        }
    }

    public enum RegistrationStatus { ACCEPTED, DUPLICATE, REJECTED }

    public enum Status { ACCEPTED, DUPLICATE, REJECTED }
}
