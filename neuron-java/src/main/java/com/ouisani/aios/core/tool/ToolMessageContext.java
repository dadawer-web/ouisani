package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Explicit canonical context required by tools that send Agent messages.
 *
 * <p>Legacy ToolContext instances deliberately have no message context.  A
 * sender must therefore provide the organization/run/plan/agent/delegation
 * scope, stable message id, sequence and an injected canonical sender.  The
 * SendMessageTool never derives these values from a display name or a global
 * current-run variable.</p>
 */
public record ToolMessageContext(StableId messageId,
                                 StableId organizationId,
                                 StableId runId,
                                 StableId planVersionId,
                                 StableId fromAgentInstanceId,
                                 StableId correlationId,
                                 StableId causationId,
                                 StableId delegationId,
                                 long sequence,
                                 Instant createdAt,
                                 StructuredMessageSender sender,
                                 HandoffScope handoffScope) {

    public ToolMessageContext {
        messageId = Objects.requireNonNull(messageId, "message context id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "message context organization id must not be null");
        runId = Objects.requireNonNull(runId, "message context run id must not be null");
        planVersionId = Objects.requireNonNull(planVersionId,
                "message context plan version id must not be null");
        fromAgentInstanceId = Objects.requireNonNull(fromAgentInstanceId,
                "message context source agent instance must not be null");
        correlationId = Objects.requireNonNull(correlationId,
                "message context correlation id must not be null");
        if (sequence < 1) throw new IllegalArgumentException("message context sequence must be positive");
        createdAt = Objects.requireNonNull(createdAt, "message context createdAt must not be null");
        if (createdAt.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("message context createdAt must not be before epoch");
        }
        sender = Objects.requireNonNull(sender, "canonical message sender must not be null");
    }

    /** Source-compatible context constructor for non-handoff messages. */
    public ToolMessageContext(StableId messageId,
                              StableId organizationId,
                              StableId runId,
                              StableId planVersionId,
                              StableId fromAgentInstanceId,
                              StableId correlationId,
                              StableId causationId,
                              StableId delegationId,
                              long sequence,
                              Instant createdAt,
                              StructuredMessageSender sender) {
        this(messageId, organizationId, runId, planVersionId, fromAgentInstanceId,
                correlationId, causationId, delegationId, sequence, createdAt, sender, null);
    }

    /** Builds the only message shape currently emitted by SendMessageTool. */
    public AgentMessageEnvelope control(StableId targetAgentId,
                                        com.ouisani.aios.core.controlplane.domain.message.ControlPayload payload) {
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                messageId,
                organizationId,
                runId,
                planVersionId,
                fromAgentInstanceId,
                null,
                Objects.requireNonNull(targetAgentId, "message target id must not be null"),
                com.ouisani.aios.core.controlplane.domain.message.AgentMessageType.CONTROL,
                causationId,
                correlationId,
                sequence,
                createdAt,
                payload.payloadType(),
                payload,
                java.util.List.of(),
                java.util.List.of(),
                delegationId);
    }

    /** Builds a QUESTION from the explicit caller context; no legacy mailbox is consulted. */
    public AgentMessageEnvelope question(StableId targetAgentId, String question) {
        QuestionPayload payload = new QuestionPayload(question, List.of());
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                messageId,
                organizationId,
                runId,
                planVersionId,
                fromAgentInstanceId,
                null,
                Objects.requireNonNull(targetAgentId, "question target id must not be null"),
                com.ouisani.aios.core.controlplane.domain.message.AgentMessageType.QUESTION,
                causationId,
                correlationId,
                sequence,
                createdAt,
                payload.payloadType(),
                payload,
                List.of(),
                List.of(),
                delegationId);
    }

    /**
     * Builds a structured answer from the explicit caller context.  The
     * causation id must point at the request being answered; approval callers
     * therefore cannot approve an unbound or guessed request.
     */
    public AgentMessageEnvelope answer(StableId targetAgentId, String answer) {
        AnswerPayload payload = new AnswerPayload(answer, List.of(), List.of());
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                messageId,
                organizationId,
                runId,
                planVersionId,
                fromAgentInstanceId,
                null,
                Objects.requireNonNull(targetAgentId, "answer target id must not be null"),
                com.ouisani.aios.core.controlplane.domain.message.AgentMessageType.ANSWER,
                causationId,
                correlationId,
                sequence,
                createdAt,
                payload.payloadType(),
                payload,
                List.of(),
                List.of(),
                delegationId);
    }

    /** Builds a TASK_HANDOFF only from the explicitly supplied handoff scope. */
    public AgentMessageEnvelope handoff(StableId targetAgentId) {
        return handoff(targetAgentId, "");
    }

    /** Builds a TASK_HANDOFF with an optional structured team-task description. */
    public AgentMessageEnvelope handoff(StableId targetAgentId, String taskDescription) {
        if (handoffScope == null) {
            throw new IllegalStateException("handoff scope is missing");
        }
        if (delegationId == null) {
            throw new IllegalStateException("handoff delegation id is missing");
        }
        TaskHandoffPayload payload = new TaskHandoffPayload(
                handoffScope.acceptance(),
                handoffScope.inputRefs(),
                handoffScope.allowedCapabilities(),
                handoffScope.resourceScope(),
                handoffScope.expiresAt(),
                taskDescription);
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                messageId,
                organizationId,
                runId,
                planVersionId,
                fromAgentInstanceId,
                null,
                Objects.requireNonNull(targetAgentId, "handoff target id must not be null"),
                com.ouisani.aios.core.controlplane.domain.message.AgentMessageType.TASK_HANDOFF,
                causationId,
                correlationId,
                sequence,
                createdAt,
                payload.payloadType(),
                payload,
                handoffScope.inputRefs(),
                List.of(),
                delegationId);
    }

    /** Explicit authority and scope required by a handoff; prose cannot fill these fields. */
    public record HandoffScope(String acceptance,
                               List<StableId> inputRefs,
                               Set<String> allowedCapabilities,
                               DelegationResourceScope resourceScope,
                               Instant expiresAt) {
        public HandoffScope {
            acceptance = requiredText(acceptance, "handoff acceptance", 2000);
            inputRefs = refs(inputRefs);
            allowedCapabilities = capabilities(allowedCapabilities);
            resourceScope = Objects.requireNonNull(resourceScope,
                    "handoff resource scope must not be null");
            expiresAt = Objects.requireNonNull(expiresAt, "handoff expiry must not be null");
            if (expiresAt.isBefore(Instant.EPOCH)) {
                throw new IllegalArgumentException("handoff expiry must not be before epoch");
            }
        }

        private static String requiredText(String value, String field, int maxLength) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return result;
        }

        private static List<StableId> refs(List<StableId> values) {
            if (values == null || values.isEmpty()) return List.of();
            LinkedHashSet<StableId> unique = new LinkedHashSet<>();
            for (StableId value : values) unique.add(Objects.requireNonNull(value,
                    "handoff input reference must not be null"));
            return List.copyOf(unique);
        }

        private static Set<String> capabilities(Set<String> values) {
            if (values == null || values.isEmpty()) {
                throw new IllegalArgumentException("handoff capability set must not be empty");
            }
            LinkedHashSet<String> copy = new LinkedHashSet<>();
            for (String value : values) {
                if (value == null || value.isBlank() || !value.equals(value.trim())) {
                    throw new IllegalArgumentException("handoff capability is invalid");
                }
                copy.add(value);
            }
            return Set.copyOf(copy);
        }
    }

    @FunctionalInterface
    public interface StructuredMessageSender {
        SendResult send(AgentMessageEnvelope message);
    }

    public record SendResult(Outcome outcome, String reasonCode) {
        public SendResult {
            outcome = Objects.requireNonNull(outcome, "message send outcome must not be null");
            if (reasonCode == null || reasonCode.isBlank()
                    || !reasonCode.matches("[A-Z0-9_:-]{1,128}")) {
                throw new IllegalArgumentException("message send reason code is invalid");
            }
        }
    }

    public enum Outcome { SENT, DUPLICATE, REJECTED, DELIVERY_FAILED }
}
