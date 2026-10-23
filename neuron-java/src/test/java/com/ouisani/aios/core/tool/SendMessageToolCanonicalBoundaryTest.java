package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fail-closed and idempotent boundary tests for the legacy send_message tool. */
class SendMessageToolCanonicalBoundaryTest {

    private static final StableId MESSAGE_ID = new StableId("message-send-tool-1");

    @Test
    void missingCanonicalContextDoesNotReachTeamRegistry() {
        AtomicInteger sends = new AtomicInteger();
        ToolOutput result = new SendMessageTool().call(
                new SendMessageTool.Input("agent-target", "secret-free message", "status"),
                new ToolContext("agent-source", null, "/tmp"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_CONTEXT_MISSING"));
        assertEquals(0, sends.get());
    }

    @Test
    void wildcardCannotBypassCanonicalRecipientScope() {
        AtomicInteger sends = new AtomicInteger();
        ToolContext context = context(message -> {
            sends.incrementAndGet();
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                    "MESSAGE_PUBLISHED");
        });

        ToolOutput result = new SendMessageTool().call(
                new SendMessageTool.Input("*", "message", "status"), context);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_BROADCAST_SCOPE_MISSING"));
        assertEquals(0, sends.get());
    }

    @Test
    void validContextBuildsVersionedEnvelopeAndUsesInjectedSender() {
        AtomicReference<AgentMessageEnvelope> sent = new AtomicReference<>();
        ToolContext context = context(message -> {
            sent.set(message);
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                    "MESSAGE_PUBLISHED");
        });

        ToolOutput result = new SendMessageTool().call(
                new SendMessageTool.Input("agent-target", "safe message", "status update"), context);

        assertTrue(result.success());
        assertNotNull(sent.get());
        assertEquals(MESSAGE_ID, sent.get().messageId());
        assertEquals(new StableId("org-send-tool"), sent.get().organizationId());
        assertEquals(new StableId("run-send-tool"), sent.get().runId());
        assertEquals(new StableId("agent-source"), sent.get().fromAgentInstanceId());
        assertEquals(new StableId("agent-target"), sent.get().toAgentInstanceId());
        assertEquals(AgentMessageType.CONTROL, sent.get().messageType());
        assertEquals(7, sent.get().sequence());
        assertTrue(result.toText().contains(MESSAGE_ID.value()));
    }

    @Test
    void sourceMismatchIsRejectedBeforeSender() {
        AtomicInteger sends = new AtomicInteger();
        ToolMessageContext messageContext = new ToolMessageContext(
                MESSAGE_ID, new StableId("org-send-tool"), new StableId("run-send-tool"),
                new StableId("plan:send-tool:v1"), new StableId("agent-other"),
                new StableId("correlation-send-tool"), null, new StableId("delegation-send-tool"),
                7, Instant.parse("2026-08-25T00:00:00Z"), message -> {
                    sends.incrementAndGet();
                    return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                            "MESSAGE_PUBLISHED");
                });
        ToolContext context = new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(messageContext);

        ToolOutput result = new SendMessageTool().call(
                new SendMessageTool.Input("agent-target", "message", "status"), context);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_SOURCE_ID_MISMATCH"));
        assertEquals(0, sends.get());
    }

    @Test
    void duplicateIsReportedAsSuccessfulIdempotentResult() {
        ToolContext context = context(message ->
                new ToolMessageContext.SendResult(ToolMessageContext.Outcome.DUPLICATE,
                        "MESSAGE_IDEMPOTENT"));

        ToolOutput result = new SendMessageTool().call(
                new SendMessageTool.Input("agent-target", "message", "status"), context);

        assertTrue(result.success());
        assertTrue(result.toText().contains("MESSAGE_IDEMPOTENT"));
    }

    private static ToolContext context(ToolMessageContext.StructuredMessageSender sender) {
        ToolMessageContext messageContext = new ToolMessageContext(
                MESSAGE_ID, new StableId("org-send-tool"), new StableId("run-send-tool"),
                new StableId("plan:send-tool:v1"), new StableId("agent-source"),
                new StableId("correlation-send-tool"), null, new StableId("delegation-send-tool"),
                7, Instant.parse("2026-08-25T00:00:00Z"), sender);
        return new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(messageContext);
    }
}
