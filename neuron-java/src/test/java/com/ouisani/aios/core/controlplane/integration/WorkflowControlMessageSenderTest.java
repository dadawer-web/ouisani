package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Boundary tests for WorkflowEngine's canonical POISON_PILL control leaf. */
class WorkflowControlMessageSenderTest {

    private static final StableId ORG = new StableId("org-workflow-control-test");
    private static final StableId RUN = new StableId("run-workflow-control-test");
    private static final StableId PLAN = new StableId("plan:workflow-control-test:v1");
    private static final StableId SOURCE = new StableId("agent-workflow-control-source");
    private static final StableId TARGET = new StableId("agent-workflow-control-target");
    private static final StableId DELEGATION = new StableId("delegation-workflow-control-test");
    private static final StableId SPACE = new StableId("space-workflow-control-test");
    private static final Instant NOW = Instant.parse("2026-08-26T00:00:00Z");

    @Test
    void missingContextAndInvalidTargetFailClosedBeforeAnyWriterOrProjection() {
        AtomicInteger canonicalWrites = new AtomicInteger();
        AtomicInteger evidenceWrites = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowControlMessageSender sender = sender(
                message -> {
                    canonicalWrites.incrementAndGet();
                    return accepted(message);
                },
                evidence -> {
                    evidenceWrites.incrementAndGet();
                    return createdEvidence(evidence);
                },
                legacyDispatches, new AtomicReference<>(), new AtomicInteger());

        WorkflowControlMessageSender.SendResult missing = sender.sendPoisonPill(
                null, TARGET.value(), "NODE_COMPLETED");
        WorkflowControlMessageSender.SendResult malformed = sender.sendPoisonPill(
                resultMessage(), TARGET.value(), "NODE_COMPLETED");
        WorkflowControlMessageSender.SendResult wrongTarget = sender.sendPoisonPill(
                taskMessage(), "different-target", "NODE_COMPLETED");

        assertEquals(WorkflowControlMessageSender.Outcome.REJECTED, missing.outcome());
        assertEquals("WORKFLOW_CANONICAL_CONTROL_CONTEXT_REQUIRED", missing.reasonCode());
        assertEquals(WorkflowControlMessageSender.Outcome.REJECTED, malformed.outcome());
        assertEquals("WORKFLOW_CONTROL_CONTEXT_INVALID", malformed.reasonCode());
        assertEquals("LEGACY_TARGET_IDENTITY_MISMATCH", wrongTarget.reasonCode());
        assertEquals(0, canonicalWrites.get());
        assertEquals(0, evidenceWrites.get());
        assertEquals(0, legacyDispatches.get());
    }

    @Test
    void rejectedCanonicalControlCannotReachLegacyActorOrEvidence() {
        AtomicInteger evidenceWrites = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowControlMessageSender sender = sender(
                message -> new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.REJECTED, message.messageId(),
                        "DELEGATION_REVOKED"),
                evidence -> {
                    evidenceWrites.incrementAndGet();
                    return createdEvidence(evidence);
                },
                legacyDispatches, new AtomicReference<>(), new AtomicInteger());

        WorkflowControlMessageSender.SendResult result = sender.sendPoisonPill(
                taskMessage(), TARGET.value(), "NODE_CANCELLED");

        assertEquals(WorkflowControlMessageSender.Outcome.REJECTED, result.outcome());
        assertEquals("DELEGATION_REVOKED", result.reasonCode());
        assertEquals(0, evidenceWrites.get());
        assertEquals(0, legacyDispatches.get());
    }

    @Test
    void evidenceGapBlocksLegacyTerminationProjection() {
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowControlMessageSender sender = sender(
                WorkflowControlMessageSenderTest::accepted,
                evidence -> new ArtifactEvidenceApplicationService.EvidenceResult(
                        ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP,
                        null, new ArtifactEvidenceApplicationService.ServiceError(
                                "EVIDENCE_GAP", "termination evidence unavailable")),
                legacyDispatches, new AtomicReference<>(), new AtomicInteger());

        WorkflowControlMessageSender.SendResult result = sender.sendPoisonPill(
                taskMessage(), TARGET.value(), "NODE_CANCELLED");

        assertEquals(WorkflowControlMessageSender.Outcome.EVIDENCE_GAP, result.outcome());
        assertEquals("EVIDENCE_GAP", result.reasonCode());
        assertEquals(0, legacyDispatches.get());
    }

    @Test
    void acceptedControlWritesEvidenceProjectsPoisonPillOnceAndRetiresActor() {
        List<AgentMessageEnvelope> canonicalMessages = new ArrayList<>();
        List<EvidenceRecord> evidenceRecords = new ArrayList<>();
        List<AgentMessageRepository.AuditRecord> audits = new ArrayList<>();
        AtomicInteger canonicalCalls = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        AtomicInteger retirements = new AtomicInteger();
        AtomicReference<MailMessage> delivered = new AtomicReference<>();

        WorkflowControlMessageSender sender = sender(
                message -> {
                    int call = canonicalCalls.incrementAndGet();
                    if (call == 1) canonicalMessages.add(message);
                    return new AgentMessageService.SendResult(
                            call == 1
                                    ? AgentMessageService.Outcome.SENT
                                    : AgentMessageService.Outcome.DUPLICATE,
                            message.messageId(), "MESSAGE_PUBLISHED");
                },
                evidence -> {
                    evidenceRecords.add(evidence);
                    return evidenceRecords.size() == 1
                            ? createdEvidence(evidence)
                            : new ArtifactEvidenceApplicationService.EvidenceResult(
                            ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT,
                            evidence, null);
                },
                legacyDispatches, delivered, retirements, audits);

        WorkflowControlMessageSender.SendResult first = sender.sendPoisonPill(
                taskMessage(), TARGET.value(), "NODE_COMPLETED");
        WorkflowControlMessageSender.SendResult duplicate = sender.sendPoisonPill(
                taskMessage(), TARGET.value(), "NODE_COMPLETED");

        assertEquals(WorkflowControlMessageSender.Outcome.SENT, first.outcome());
        assertEquals(WorkflowControlMessageSender.Outcome.DUPLICATE, duplicate.outcome());
        assertEquals(1, canonicalMessages.size());
        assertEquals(1, legacyDispatches.get(), "duplicate control must not redispatch");
        assertEquals(1, retirements.get(), "duplicate control must not retire twice");
        assertEquals(MailMessage.MessageType.POISON_PILL, delivered.get().getType());
        assertEquals(SOURCE.value(), delivered.get().getSenderId());
        assertEquals(TARGET.value(), delivered.get().getReceiverId());
        assertEquals(2, audits.size(), "claim and accepted projection must be durable");
        assertEquals("WORKFLOW_AGENT_TERMINATION", evidenceRecords.getFirst().kind());
        assertEquals(first.controlMessageId(), evidenceRecords.getFirst().agentMessageId());
        assertEquals(first.evidenceId(), duplicate.evidenceId());
    }

    @Test
    void claimedProjectionIsInDoubtAndNeverReplayed() {
        List<AgentMessageRepository.AuditRecord> audits = new ArrayList<>();
        audits.add(audit("WORKFLOW_POISON_PILL_CLAIMED", 1));
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowControlMessageSender sender = sender(
                message -> new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.DUPLICATE, message.messageId(),
                        "MESSAGE_IDEMPOTENT"),
                WorkflowControlMessageSenderTest::createdEvidence,
                legacyDispatches, new AtomicReference<>(), new AtomicInteger(), audits);

        WorkflowControlMessageSender.SendResult result = sender.sendPoisonPill(
                taskMessage(), TARGET.value(), "NODE_FAILED");

        assertEquals(WorkflowControlMessageSender.Outcome.DELIVERY_FAILED, result.outcome());
        assertEquals("WORKFLOW_POISON_PILL_IN_DOUBT", result.reasonCode());
        assertEquals(0, legacyDispatches.get());
    }

    private static WorkflowControlMessageSender sender(
            java.util.function.Function<AgentMessageEnvelope, AgentMessageService.SendResult> writer,
            java.util.function.Function<EvidenceRecord,
                    ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            AtomicInteger legacyDispatches,
            AtomicReference<MailMessage> delivered,
            AtomicInteger retirements) {
        return sender(writer, evidenceWriter, legacyDispatches, delivered, retirements,
                new ArrayList<>());
    }

    private static WorkflowControlMessageSender sender(
            java.util.function.Function<AgentMessageEnvelope, AgentMessageService.SendResult> writer,
            java.util.function.Function<EvidenceRecord,
                    ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            AtomicInteger legacyDispatches,
            AtomicReference<MailMessage> delivered,
            AtomicInteger retirements,
            List<AgentMessageRepository.AuditRecord> audits) {
        AtomicInteger auditIds = new AtomicInteger(audits.size());
        return new WorkflowControlMessageSender(writer, evidenceWriter,
                new CanonicalTeamRegistryMessageGateway(
                        new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                            @Override
                            public boolean isOnline(String agentId) {
                                return true;
                            }

                            @Override
                            public void dispatch(MailMessage message) {
                                legacyDispatches.incrementAndGet();
                                delivered.set(message);
                            }

                            @Override
                            public boolean retireAfterCanonicalTermination(String agentId) {
                                retirements.incrementAndGet();
                                return true;
                            }
                        }),
                messageId -> List.copyOf(audits),
                (messageId, outcome) -> audits.add(audit(
                        outcome == AgentMessageRepository.ProjectionOutcome.CLAIMED
                                ? "WORKFLOW_POISON_PILL_CLAIMED"
                                : outcome == AgentMessageRepository.ProjectionOutcome.ACCEPTED
                                ? "WORKFLOW_POISON_PILL_ACCEPTED" : "WORKFLOW_POISON_PILL_FAILED",
                        auditIds.incrementAndGet())),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ArtifactEvidenceApplicationService.EvidenceResult createdEvidence(
            EvidenceRecord evidence) {
        return new ArtifactEvidenceApplicationService.EvidenceResult(
                ArtifactEvidenceApplicationService.Outcome.CREATED, evidence, null);
    }

    private static AgentMessageService.SendResult accepted(AgentMessageEnvelope message) {
        return new AgentMessageService.SendResult(
                AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
    }

    private static AgentMessageRepository.AuditRecord audit(String outcome, int id) {
        return new AgentMessageRepository.AuditRecord(id,
                new StableId("workflow-poison-control-id"), ORG, RUN, "CONVERTED",
                outcome, "test", NOW, "{}");
    }

    private static AgentMessageEnvelope taskMessage() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-workflow-control-task"), ORG, RUN, PLAN, SOURCE,
                null, TARGET, AgentMessageType.TASK_HANDOFF, null,
                new StableId("correlation-workflow-control-test"), 1, NOW,
                TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("node completes", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("path:reports")),
                        NOW.plusSeconds(300), "read report"),
                List.of(), List.of(), DELEGATION);
    }

    private static AgentMessageEnvelope resultMessage() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-workflow-control-result"), ORG, RUN, PLAN, SOURCE,
                null, TARGET, AgentMessageType.RESULT, null,
                new StableId("correlation-workflow-control-result"), 1, NOW,
                com.ouisani.aios.core.controlplane.domain.message.ResultPayload.TYPE,
                new com.ouisani.aios.core.controlplane.domain.message.ResultPayload(
                        "SUCCEEDED", "result", List.of(), List.of()),
                List.of(), List.of(), null);
    }

    private static void assertTrue(boolean value) {
        org.junit.jupiter.api.Assertions.assertTrue(value);
    }

    private static void assertFalse(boolean value) {
        org.junit.jupiter.api.Assertions.assertFalse(value);
    }
}
