package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Boundary tests for the one WorkflowEngine legacy task projection. */
class WorkflowTaskMessageSenderTest {

    private static final StableId ORG = new StableId("org-workflow-sender-test");
    private static final StableId RUN = new StableId("run-workflow-sender-test");
    private static final StableId PLAN = new StableId("plan:workflow-sender-test:v1");
    private static final StableId SOURCE = new StableId("agent-workflow-sender-source");
    private static final StableId TARGET = new StableId("agent-workflow-sender-target");
    private static final StableId DELEGATION = new StableId("delegation-workflow-sender-test");
    private static final StableId SPACE = new StableId("space-workflow-sender-test");
    private static final Instant NOW = Instant.parse("2026-08-26T00:00:00Z");

    @Test
    void missingCanonicalContextFailsClosedBeforeAnyWriterOrLegacyDispatch() {
        AtomicInteger canonicalWrites = new AtomicInteger();
        AtomicInteger evidenceWrites = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowTaskMessageSender sender = sender(
                message -> {
                    canonicalWrites.incrementAndGet();
                    return new AgentMessageService.SendResult(
                            AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
                },
                evidence -> {
                    evidenceWrites.incrementAndGet();
                    return new ArtifactEvidenceApplicationService.EvidenceResult(
                            ArtifactEvidenceApplicationService.Outcome.CREATED, evidence, null);
                },
                legacyDispatches);

        WorkflowTaskMessageSender.SendResult missing = sender.send(null, "legacy-target", new Object());
        WorkflowTaskMessageSender.SendResult malformed = sender.send(
                messageWithoutDelegation(), "legacy-target", new Object());

        assertEquals(WorkflowTaskMessageSender.Outcome.REJECTED, missing.outcome());
        assertEquals("WORKFLOW_CANONICAL_CONTEXT_REQUIRED", missing.reasonCode());
        assertEquals(WorkflowTaskMessageSender.Outcome.REJECTED, malformed.outcome());
        assertEquals("WORKFLOW_TASK_HANDOFF_CONTEXT_INVALID", malformed.reasonCode());
        assertEquals(0, canonicalWrites.get());
        assertEquals(0, evidenceWrites.get());
        assertEquals(0, legacyDispatches.get());
    }

    @Test
    void rejectedCanonicalMessageCannotReachLegacyTaskActor() {
        AtomicInteger evidenceWrites = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowTaskMessageSender sender = sender(
                message -> new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.REJECTED, message.messageId(),
                        "DELEGATION_REVOKED"),
                evidence -> {
                    evidenceWrites.incrementAndGet();
                    return new ArtifactEvidenceApplicationService.EvidenceResult(
                            ArtifactEvidenceApplicationService.Outcome.CREATED, evidence, null);
                },
                legacyDispatches);

        WorkflowTaskMessageSender.SendResult result = sender.send(
                message(), "legacy-target", new Object());

        assertEquals(WorkflowTaskMessageSender.Outcome.REJECTED, result.outcome());
        assertEquals("DELEGATION_REVOKED", result.reasonCode());
        assertEquals(0, evidenceWrites.get());
        assertEquals(0, legacyDispatches.get());
    }

    @Test
    void acceptedMessageProjectsOriginalTaskPayloadOnceAndDuplicateDoesNotRedispatch() {
        AtomicInteger canonicalCalls = new AtomicInteger();
        AtomicInteger legacyDispatches = new AtomicInteger();
        AtomicReference<MailMessage> delivered = new AtomicReference<>();
        Object legacyPayload = new Object();
        WorkflowTaskMessageSender sender = sender(
                value -> new AgentMessageService.SendResult(
                        canonicalCalls.incrementAndGet() == 1
                                ? AgentMessageService.Outcome.SENT
                                : AgentMessageService.Outcome.DUPLICATE,
                        value.messageId(), "MESSAGE_PUBLISHED"),
                evidence -> new ArtifactEvidenceApplicationService.EvidenceResult(
                        ArtifactEvidenceApplicationService.Outcome.CREATED, evidence, null),
                legacyDispatches, delivered);

        WorkflowTaskMessageSender.SendResult first = sender.send(
                message(), TARGET.value(), legacyPayload);
        WorkflowTaskMessageSender.SendResult duplicate = sender.send(
                message(), TARGET.value(), legacyPayload);

        assertEquals(WorkflowTaskMessageSender.Outcome.SENT, first.outcome());
        assertEquals(WorkflowTaskMessageSender.Outcome.DUPLICATE, duplicate.outcome());
        assertEquals(1, legacyDispatches.get());
        assertEquals(MailMessage.MessageType.TASK_ASSIGN, delivered.get().getType());
        assertSame(legacyPayload, delivered.get().getPayload());
        assertFalse(first.evidenceId() == null);
    }

    @Test
    void legacyProjectionCannotChangeCanonicalTargetIdentity() {
        AtomicInteger legacyDispatches = new AtomicInteger();
        WorkflowTaskMessageSender sender = sender(
                message -> new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED"),
                evidence -> new ArtifactEvidenceApplicationService.EvidenceResult(
                        ArtifactEvidenceApplicationService.Outcome.CREATED, evidence, null),
                legacyDispatches);

        WorkflowTaskMessageSender.SendResult result = sender.send(
                message(), "different-legacy-target", new Object());

        assertEquals(WorkflowTaskMessageSender.Outcome.DELIVERY_FAILED, result.outcome());
        assertEquals("LEGACY_TARGET_IDENTITY_MISMATCH", result.reasonCode());
        assertEquals(0, legacyDispatches.get());
    }

    private static WorkflowTaskMessageSender sender(
            java.util.function.Function<AgentMessageEnvelope, AgentMessageService.SendResult> writer,
            java.util.function.Function<EvidenceRecord,
                    ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            AtomicInteger legacyDispatches) {
        return sender(writer, evidenceWriter, legacyDispatches, new AtomicReference<>());
    }

    private static WorkflowTaskMessageSender sender(
            java.util.function.Function<AgentMessageEnvelope, AgentMessageService.SendResult> writer,
            java.util.function.Function<EvidenceRecord,
                    ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            AtomicInteger legacyDispatches,
            AtomicReference<MailMessage> delivered) {
        return new WorkflowTaskMessageSender(writer, evidenceWriter,
                new CanonicalTeamRegistryMessageGateway(new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        legacyDispatches.incrementAndGet();
                        delivered.set(message);
                    }
                }));
    }

    private static AgentMessageEnvelope message() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-workflow-sender-test"), ORG, RUN, PLAN, SOURCE,
                null, TARGET, AgentMessageType.TASK_HANDOFF, null,
                new StableId("correlation-workflow-sender-test"), 1, NOW,
                TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("node completes", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("path:reports")),
                        NOW.plusSeconds(300), "read report"),
                List.of(), List.of(), DELEGATION);
    }

    private static AgentMessageEnvelope messageWithoutDelegation() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-workflow-sender-invalid"), ORG, RUN, PLAN, SOURCE,
                null, TARGET, AgentMessageType.RESULT, null,
                new StableId("correlation-workflow-sender-invalid"), 1, NOW,
                com.ouisani.aios.core.controlplane.domain.message.ResultPayload.TYPE,
                new com.ouisani.aios.core.controlplane.domain.message.ResultPayload(
                        "SUCCEEDED", "invalid task", List.of(), List.of()),
                List.of(), List.of(), null);
    }
}
