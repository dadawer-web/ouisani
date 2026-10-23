package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.message.AgentMessageDelegationAuthorizer;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePayload;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageReferenceAuthorizer;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Use-case boundary for validated, persisted AgentMessage delivery. */
public final class AgentMessageService {

    private final AgentMessageRepository repository;
    private final AgentMessageDelegationAuthorizer delegationAuthorizer;
    private final AgentMessageReferenceAuthorizer referenceAuthorizer;
    private final AgentMessagePublisher publisher;
    private final Clock clock;

    public AgentMessageService(SqliteConnectionFactory database,
                               AgentMessageDelegationAuthorizer delegationAuthorizer,
                               AgentMessageReferenceAuthorizer referenceAuthorizer,
                               AgentMessagePublisher publisher,
                               Clock clock) {
        this.repository = new AgentMessageRepository(database);
        this.delegationAuthorizer = Objects.requireNonNull(delegationAuthorizer,
                "message delegation authorizer must not be null");
        this.referenceAuthorizer = Objects.requireNonNull(referenceAuthorizer,
                "message reference authorizer must not be null");
        this.publisher = Objects.requireNonNull(publisher, "message publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "message clock must not be null");
    }

    public SendResult send(AgentMessageEnvelope message) {
        return send(message, "AgentMessageService");
    }

    /**
     * Sends a message from a named application boundary.  The source is only
     * retained as a normalized audit code; it is never copied into payloads or
     * logs, so callers cannot turn provenance into a secret-leak channel.
     */
    public SendResult send(AgentMessageEnvelope message, String source) {
        String auditSource = safeSource(source);
        if (message == null) return rejected(null, "MESSAGE_MISSING");
        Instant now = clock.instant();
        if (message.createdAt().isAfter(now)) {
            return reject(message, "MESSAGE_CREATED_IN_FUTURE", auditSource);
        }
        if (message.messageType() == com.ouisani.aios.core.controlplane.domain.message.AgentMessageType.TASK_HANDOFF
                && !((TaskHandoffPayload) message.payload()).expiresAt().isAfter(now)) {
            return reject(message, "MESSAGE_HANDOFF_EXPIRED", auditSource);
        }
        if (!payloadReferencesAreDeclared(message)) {
            return reject(message, "MESSAGE_REFERENCE_NOT_DECLARED", auditSource);
        }
        AgentMessageDelegationAuthorizer.Decision delegation;
        AgentMessageReferenceAuthorizer.Decision references;
        try {
            delegation = delegationAuthorizer.authorize(message);
            references = referenceAuthorizer.authorize(message);
        } catch (RuntimeException failure) {
            return reject(message, "MESSAGE_AUTHORIZATION_FAILED", auditSource);
        }
        if (!delegation.allowed()) return reject(message, safeReason(delegation.reasonCode()), auditSource);
        if (!references.allowed()) return reject(message, safeReason(references.reasonCode()), auditSource);

        AgentMessageRepository.AppendResult appended;
        try {
            appended = repository.append(message, auditSource);
        } catch (AgentMessageRepository.RepositoryException failure) {
            return reject(message, failure.code(), auditSource);
        } catch (RuntimeException failure) {
            return reject(message, "MESSAGE_PERSIST_FAILED", auditSource);
        }
        if (appended.outcome() == AgentMessageRepository.Outcome.DUPLICATE) {
            return new SendResult(Outcome.DUPLICATE, message.messageId(), appended.reasonCode());
        }
        if (appended.outcome() != AgentMessageRepository.Outcome.ACCEPTED) {
            return new SendResult(Outcome.REJECTED, message.messageId(), appended.reasonCode());
        }

        AgentMessagePublisher.PublishResult published;
        try {
            published = publisher.publish(message);
        } catch (RuntimeException failure) {
            repository.markDelivery(message.messageId(), AgentMessageRepository.DeliveryStatus.FAILED,
                    "MESSAGE_PUBLISH_FAILED");
            return new SendResult(Outcome.DELIVERY_FAILED, message.messageId(), "MESSAGE_PUBLISH_FAILED");
        }
        if (published == null || published.outcome() == AgentMessagePublisher.Outcome.REJECTED) {
            repository.markDelivery(message.messageId(), AgentMessageRepository.DeliveryStatus.FAILED,
                    "MESSAGE_PUBLISH_REJECTED");
            return new SendResult(Outcome.DELIVERY_FAILED, message.messageId(), "MESSAGE_PUBLISH_REJECTED");
        }
        repository.recordConversion(message.messageId(), publisher.adapterSource());
        AgentMessageRepository.DeliveryStatus status = published.outcome()
                == AgentMessagePublisher.Outcome.DUPLICATE
                ? AgentMessageRepository.DeliveryStatus.DUPLICATE
                : AgentMessageRepository.DeliveryStatus.PUBLISHED;
        repository.markDelivery(message.messageId(), status,
                published.reason().isBlank() ? "MESSAGE_PUBLISHED" : safeReason(published.reason()));
        return new SendResult(status == AgentMessageRepository.DeliveryStatus.DUPLICATE
                ? Outcome.DUPLICATE : Outcome.SENT, message.messageId(),
                published.reason().isBlank() ? "MESSAGE_PUBLISHED" : safeReason(published.reason()));
    }

    public Optional<AgentMessageRepository.StoredMessage> find(
            com.ouisani.aios.core.controlplane.domain.common.StableId messageId) {
        return repository.find(messageId);
    }

    public java.util.List<AgentMessageRepository.StoredMessage> findByRun(
            com.ouisani.aios.core.controlplane.domain.common.StableId organizationId,
            com.ouisani.aios.core.controlplane.domain.common.StableId runId) {
        return repository.findByRun(organizationId, runId);
    }

    public java.util.List<AgentMessageRepository.AuditRecord> findAudit(
            com.ouisani.aios.core.controlplane.domain.common.StableId messageId) {
        return repository.findAudit(messageId);
    }

    /** Records the durable at-most-once claim/result for a legacy projection. */
    public void recordCompatibilityProjection(
            com.ouisani.aios.core.controlplane.domain.common.StableId messageId,
            AgentMessageRepository.ProjectionOutcome outcome,
            String reasonCode,
            String source) {
        repository.recordCompatibilityProjection(messageId, outcome, reasonCode, source);
    }

    public AgentMessageRepository repository() {
        return repository;
    }

    private SendResult reject(AgentMessageEnvelope message, String reason, String source) {
        if (message != null) repository.recordRejection(message, safeReason(reason), source);
        return new SendResult(Outcome.REJECTED, message == null ? null : message.messageId(), safeReason(reason));
    }

    private static SendResult rejected(com.ouisani.aios.core.controlplane.domain.common.StableId id,
                                       String reason) {
        return new SendResult(Outcome.REJECTED, id, reason);
    }

    private static String safeReason(String reason) {
        if (reason == null || reason.isBlank()) return "MESSAGE_REJECTED";
        String value = reason.trim();
        return value.matches("[A-Z0-9_:-]{1,128}") ? value : "MESSAGE_REJECTED";
    }

    private static String safeSource(String source) {
        if (source == null || source.isBlank()) return "AgentMessageService";
        String value = source.trim();
        return value.matches("[A-Za-z0-9_.:-]{1,128}") ? value : "AgentMessageService";
    }

    /** Helper for compositions that have not mounted a reference connector: deny every reference. */
    public static AgentMessageReferenceAuthorizer denyUnresolvedReferences() {
        return message -> hasReferences(message)
                ? new AgentMessageReferenceAuthorizer.Decision(
                        AgentMessageReferenceAuthorizer.Outcome.DENIED,
                        "MESSAGE_REFERENCE_NOT_AUTHORIZED")
                : new AgentMessageReferenceAuthorizer.Decision(
                        AgentMessageReferenceAuthorizer.Outcome.ALLOWED,
                        "MESSAGE_NO_REFERENCES");
    }

    private static boolean hasReferences(AgentMessageEnvelope message) {
        if (!message.artifactRefs().isEmpty() || !message.memoryRefs().isEmpty()) return true;
        AgentMessagePayload payload = message.payload();
        return switch (payload) {
            case TaskHandoffPayload handoff -> !handoff.inputRefs().isEmpty();
            case ResultPayload result -> !result.artifactRefs().isEmpty() || !result.memoryRefs().isEmpty();
            case QuestionPayload question -> !question.contextRefs().isEmpty();
            case AnswerPayload answer -> !answer.artifactRefs().isEmpty() || !answer.memoryRefs().isEmpty();
            default -> false;
        };
    }

    /** Payload references must be repeated in the envelope scope before an authorizer sees them. */
    private static boolean payloadReferencesAreDeclared(AgentMessageEnvelope message) {
        java.util.Set<com.ouisani.aios.core.controlplane.domain.common.StableId> declared =
                new java.util.HashSet<>(message.artifactRefs());
        declared.addAll(message.memoryRefs());
        return switch (message.payload()) {
            case TaskHandoffPayload handoff -> declared.containsAll(handoff.inputRefs());
            case ResultPayload result -> declared.containsAll(result.artifactRefs())
                    && declared.containsAll(result.memoryRefs());
            case QuestionPayload question -> declared.containsAll(question.contextRefs());
            case AnswerPayload answer -> declared.containsAll(answer.artifactRefs())
                    && declared.containsAll(answer.memoryRefs());
            default -> true;
        };
    }

    public enum Outcome { SENT, DUPLICATE, REJECTED, DELIVERY_FAILED }

    public record SendResult(Outcome outcome,
                             com.ouisani.aios.core.controlplane.domain.common.StableId messageId,
                             String reasonCode) {
        public SendResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }
}
