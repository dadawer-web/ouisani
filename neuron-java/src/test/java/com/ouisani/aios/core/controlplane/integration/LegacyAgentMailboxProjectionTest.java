package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.team.AgentMailbox;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The old mailbox can consume a projection, but cannot become canonical state. */
class LegacyAgentMailboxProjectionTest {

    @Test
    void projectsStableEnvelopeJsonAsCompatibilityPayload() {
        AgentMessageEnvelope message = new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                new StableId("message-mailbox-projection"),
                new StableId("org-mailbox-projection"),
                new StableId("run-mailbox-projection"),
                new StableId("plan:mission-mailbox:v1"),
                new StableId("agent-mailbox-from"),
                null,
                new StableId("agent-mailbox-to"),
                AgentMessageType.RESULT,
                null,
                new StableId("correlation-mailbox-projection"),
                1,
                Instant.parse("2026-03-03T00:00:00Z"),
                ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "safe summary", List.of(), List.of()),
                List.of(), List.of(), null);
        AgentMailbox mailbox = new AgentMailbox("agent-mailbox-to");

        LegacyAgentMailboxProjection.ProjectionResult result =
                new LegacyAgentMailboxProjection().project(message, mailbox);
        MailMessage projected = mailbox.checkNext();

        assertEquals(message.messageId().value(), result.sourceMessageId());
        assertEquals(MailMessage.MessageType.STATUS_UPDATE, result.legacyType());
        assertEquals("agent-mailbox-to", result.receiverId());
        assertEquals(message.fromAgentInstanceId().value(), projected.getSenderId());
        assertEquals(result.legacyMessageId(), projected.getMessageId());
        assertEquals(message, AgentMessageCodec.decode(projected.getPayloadAsString()));
        assertFalse(projected.getPayloadAsString().contains("AgentMessageEnvelope"));
    }
}
