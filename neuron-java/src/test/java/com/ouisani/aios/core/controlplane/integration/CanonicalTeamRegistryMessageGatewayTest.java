package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Boundary proof: only an accepted canonical envelope may reach TeamRegistry. */
class CanonicalTeamRegistryMessageGatewayTest {

    private static final StableId MESSAGE_ID = new StableId("message-team-gateway");

    @Test
    void acceptedCanonicalEnvelopeIsProjectedAsStablePayload() {
        AtomicReference<MailMessage> delivered = new AtomicReference<>();
        CanonicalTeamRegistryMessageGateway gateway = new CanonicalTeamRegistryMessageGateway(
                new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        delivered.set(message);
                    }
                });
        AgentMessageEnvelope message = message();

        CanonicalTeamRegistryMessageGateway.DeliveryResult result = gateway.deliverAccepted(
                message, new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.SENT, MESSAGE_ID, "MESSAGE_PUBLISHED"));

        assertEquals(CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED, result.status());
        assertEquals("LEGACY_DELIVERED", result.reasonCode());
        assertNotNull(delivered.get());
        assertEquals(MailMessage.MessageType.STATUS_UPDATE, delivered.get().getType());
        assertEquals(message, AgentMessageCodec.decode(delivered.get().getPayloadAsString()));
    }

    @Test
    void duplicateOrMismatchedCanonicalResultCannotProject() {
        AtomicReference<MailMessage> delivered = new AtomicReference<>();
        CanonicalTeamRegistryMessageGateway gateway = new CanonicalTeamRegistryMessageGateway(
                new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        delivered.set(message);
                    }
                });
        AgentMessageEnvelope message = message();

        var duplicate = gateway.deliverAccepted(message, new AgentMessageService.SendResult(
                AgentMessageService.Outcome.DUPLICATE, MESSAGE_ID, "MESSAGE_IDEMPOTENT"));
        var mismatch = gateway.deliverAccepted(message, new AgentMessageService.SendResult(
                AgentMessageService.Outcome.SENT, new StableId("different-message"), "MESSAGE_PUBLISHED"));

        assertEquals(CanonicalTeamRegistryMessageGateway.DeliveryStatus.REJECTED, duplicate.status());
        assertEquals("CANONICAL_MESSAGE_NOT_ACCEPTED", duplicate.reasonCode());
        assertEquals(CanonicalTeamRegistryMessageGateway.DeliveryStatus.REJECTED, mismatch.status());
        assertEquals("CANONICAL_MESSAGE_ID_MISMATCH", mismatch.reasonCode());
        assertFalse(delivered.get() != null);
    }

    @Test
    void roleTargetIsNotInventedAsLegacyAgent() {
        AtomicReference<MailMessage> delivered = new AtomicReference<>();
        CanonicalTeamRegistryMessageGateway gateway = new CanonicalTeamRegistryMessageGateway(
                new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        delivered.set(message);
                    }
                });
        AgentMessageEnvelope message = new AgentMessageEnvelope(
                SchemaVersion.V1_0, MESSAGE_ID, new StableId("org-team-gateway"),
                new StableId("run-team-gateway"), new StableId("plan:team-gateway:v1"),
                new StableId("agent-team-source"), new StableId("role-validator"), null,
                AgentMessageType.RESULT, null, new StableId("correlation-team-gateway"), 1,
                Instant.parse("2026-08-25T00:00:00Z"), ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "safe", List.of(), List.of()),
                List.of(), List.of(), null);

        var result = gateway.deliverAccepted(message, new AgentMessageService.SendResult(
                AgentMessageService.Outcome.SENT, MESSAGE_ID, "MESSAGE_PUBLISHED"));

        assertEquals(CanonicalTeamRegistryMessageGateway.DeliveryStatus.REJECTED, result.status());
        assertEquals("LEGACY_ROLE_TARGET_NOT_PROJECTABLE", result.reasonCode());
        assertTrue(delivered.get() == null);
    }

    @Test
    void canonicalProjectionFailureIsReportedBeforeLegacyDelivery() {
        AtomicReference<MailMessage> delivered = new AtomicReference<>();
        CanonicalTeamRegistryMessageGateway gateway = new CanonicalTeamRegistryMessageGateway(
                new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        delivered.set(message);
                    }

                    @Override
                    public boolean dispatchAccepted(MailMessage message,
                                                     AgentMessageEnvelope canonicalMessage) {
                        return false;
                    }
                });

        var result = gateway.deliverAccepted(message(), new AgentMessageService.SendResult(
                AgentMessageService.Outcome.SENT, MESSAGE_ID, "MESSAGE_PUBLISHED"));

        assertEquals(CanonicalTeamRegistryMessageGateway.DeliveryStatus.REJECTED, result.status());
        assertEquals("LEGACY_DISPATCH_CONTEXT_REJECTED", result.reasonCode());
        assertTrue(delivered.get() == null,
                "a failed canonical projection must not fall through to legacy delivery");
    }

    private static AgentMessageEnvelope message() {
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0, MESSAGE_ID, new StableId("org-team-gateway"),
                new StableId("run-team-gateway"), new StableId("plan:team-gateway:v1"),
                new StableId("agent-team-source"), null, new StableId("agent-team-target"),
                AgentMessageType.RESULT, null, new StableId("correlation-team-gateway"), 1,
                Instant.parse("2026-08-25T00:00:00Z"), ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "safe", List.of(), List.of()),
                List.of(), List.of(), null);
    }

    private static void assertNotNull(Object value) {
        org.junit.jupiter.api.Assertions.assertNotNull(value);
    }
}
