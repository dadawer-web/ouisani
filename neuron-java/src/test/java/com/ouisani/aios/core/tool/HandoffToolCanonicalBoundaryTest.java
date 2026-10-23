package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fail-closed proof for the HandoffTool structured message boundary. */
class HandoffToolCanonicalBoundaryTest {

    private static final StableId MESSAGE_ID = new StableId("message-handoff-tool-1");

    @Test
    void missingCanonicalContextDoesNotDispatchLegacyTask() {
        ToolOutput result = new HandoffTool().call(
                new HandoffInput("agent-target", "reason", "context"),
                new ToolContext("agent-source", null, "/tmp"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_CONTEXT_MISSING"));
    }

    @Test
    void validHandoffCarriesExplicitAuthorityAndTtlInEnvelope() {
        AtomicReference<AgentMessageEnvelope> sent = new AtomicReference<>();
        ToolContext context = context(Instant.now().plusSeconds(60), message -> {
            sent.set(message);
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                    "MESSAGE_PUBLISHED");
        });

        ToolOutput result = new HandoffTool().call(
                new HandoffInput("agent-target", "natural language reason", "ignored scope prose"), context);

        assertTrue(result.success());
        assertNotNull(sent.get());
        assertEquals(AgentMessageType.TASK_HANDOFF, sent.get().messageType());
        assertEquals(new StableId("agent-target"), sent.get().toAgentInstanceId());
        assertEquals(new StableId("delegation-handoff-tool"), sent.get().delegationId());
        assertTrue(sent.get().payload() instanceof TaskHandoffPayload);
        TaskHandoffPayload payload = (TaskHandoffPayload) sent.get().payload();
        assertEquals("acceptance from policy", payload.acceptance());
        assertEquals(Set.of("resource.read"), payload.allowedCapabilities());
        assertEquals(new ResourceSpaceRef(new StableId("space-handoff-tool")),
                payload.resourceScope().resourceSpace());
        assertTrue(payload.expiresAt().isAfter(sent.get().createdAt()));
    }

    @Test
    void expiredHandoffIsDeniedBeforeSender() {
        AtomicInteger sends = new AtomicInteger();
        ToolContext context = context(Instant.now().minusSeconds(1), message -> {
            sends.incrementAndGet();
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                    "MESSAGE_PUBLISHED");
        });

        ToolOutput result = new HandoffTool().call(
                new HandoffInput("agent-target", "reason", "context"), context);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_HANDOFF_EXPIRED"));
        assertEquals(0, sends.get());
    }

    @Test
    void sourceMismatchAndUnstableTargetAreRejected() {
        AtomicInteger sends = new AtomicInteger();
        ToolMessageContext messageContext = messageContext(Instant.now().plusSeconds(60), message -> {
            sends.incrementAndGet();
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                    "MESSAGE_PUBLISHED");
        }, new StableId("agent-other"));
        ToolContext context = new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(messageContext);

        ToolOutput sourceMismatch = new HandoffTool().call(
                new HandoffInput("agent target", "reason", "context"), context);

        assertFalse(sourceMismatch.success());
        assertTrue(sourceMismatch.toText().contains("MESSAGE_SOURCE_ID_MISMATCH"));
        assertEquals(0, sends.get());
    }

    @Test
    void duplicateHandoffIsIdempotent() {
        ToolContext context = context(Instant.now().plusSeconds(60), message ->
                new ToolMessageContext.SendResult(ToolMessageContext.Outcome.DUPLICATE,
                        "MESSAGE_IDEMPOTENT"));

        ToolOutput result = new HandoffTool().call(
                new HandoffInput("agent-target", "reason", "context"), context);

        assertTrue(result.success());
        assertTrue(result.toText().contains("MESSAGE_IDEMPOTENT"));
    }

    private static ToolContext context(Instant expiresAt,
                                       ToolMessageContext.StructuredMessageSender sender) {
        return new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(messageContext(expiresAt, sender,
                        new StableId("agent-source")));
    }

    private static ToolMessageContext messageContext(
            Instant expiresAt,
            ToolMessageContext.StructuredMessageSender sender,
            StableId sourceId) {
        return new ToolMessageContext(
                MESSAGE_ID,
                new StableId("org-handoff-tool"),
                new StableId("run-handoff-tool"),
                new StableId("plan:handoff-tool:v1"),
                sourceId,
                new StableId("correlation-handoff-tool"),
                null,
                new StableId("delegation-handoff-tool"),
                3,
                Instant.now(),
                sender,
                new ToolMessageContext.HandoffScope(
                        "acceptance from policy",
                        List.of(new StableId("artifact-input-handoff")),
                        Set.of("resource.read"),
                        new DelegationResourceScope(
                                new ResourceSpaceRef(new StableId("space-handoff-tool")),
                                Set.of("path:reports")),
                        expiresAt));
    }
}
