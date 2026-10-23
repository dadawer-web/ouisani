package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.util.Map;

/**
 * Fail-closed validation for the remote A2A transport boundary.
 *
 * <p>The legacy {@link A2aMessage} shape remains source compatible, but a
 * remote task/result is not accepted merely because it has a JSON payload.
 * The transport must carry a supported schema, event id, Run scope and node
 * identity, and the canonical AgentMessageEnvelope in the payload must agree
 * with those fields.</p>
 */
final class A2aRemoteMessageValidator {

    private static final String PROTOCOL = A2aProtocol.PROTOCOL_VERSION;

    private A2aRemoteMessageValidator() {
    }

    static Validation outbound(A2aMessage message, String localNodeId, String expectedTargetNodeId) {
        String nodeFailure = validateNodeFields(message, localNodeId, expectedTargetNodeId);
        if (nodeFailure != null) return invalid(nodeFailure);
        return validateStructuredFields(message);
    }

    static Validation inbound(A2aMessage message, String localNodeId,
                              Map<String, A2aNodeDescriptor> knownRemoteNodes) {
        if (message == null) return invalid("A2A_MESSAGE_MISSING");
        String nodeFailure = validateNodeFields(message, null, localNodeId);
        if (nodeFailure != null) return invalid(nodeFailure);
        if (localNodeId.equals(message.getSenderNodeId())) {
            return invalid("A2A_SOURCE_NODE_INVALID");
        }
        if (knownRemoteNodes == null || !knownRemoteNodes.containsKey(message.getSenderNodeId())) {
            return invalid("A2A_SOURCE_NODE_UNKNOWN");
        }
        return validateStructuredFields(message);
    }

    private static String validateNodeFields(A2aMessage message,
                                             String expectedSenderNodeId,
                                             String expectedTargetNodeId) {
        if (message == null) return "A2A_MESSAGE_MISSING";
        if (!safeId(message.getMessageId())) {
            return "A2A_MESSAGE_ID_MISSING";
        }
        if (!safeId(message.getEventId())) {
            return "A2A_EVENT_ID_MISSING";
        }
        if (!PROTOCOL.equals(message.getSchemaVersion())) {
            return "A2A_SCHEMA_VERSION_UNSUPPORTED";
        }
        if (message.getReplyTo() != null && !safeId(message.getReplyTo())) {
            return "A2A_REPLY_ID_INVALID";
        }
        if (!safeId(message.getSenderNodeId())) {
            return "A2A_SOURCE_NODE_MISSING";
        }
        if (!safeId(message.getTargetNodeId())) {
            return "A2A_TARGET_NODE_MISSING";
        }
        if (expectedSenderNodeId != null && !expectedSenderNodeId.equals(message.getSenderNodeId())) {
            return "A2A_SOURCE_NODE_MISMATCH";
        }
        if (expectedTargetNodeId != null && !expectedTargetNodeId.equals(message.getTargetNodeId())) {
            return "A2A_TARGET_NODE_MISMATCH";
        }
        return null;
    }

    private static Validation validateStructuredFields(A2aMessage message) {
        if (!requiresCanonicalEnvelope(message.getType())) {
            return valid(null);
        }
        if (message.getRunId() == null || message.getRunId().isBlank()) {
            return invalid("A2A_RUN_ID_MISSING");
        }
        final AgentMessageEnvelope envelope;
        try {
            envelope = AgentMessageCodec.decode(message.getPayload());
        } catch (RuntimeException invalid) {
            return invalid("A2A_CANONICAL_ENVELOPE_INVALID");
        }
        if (!SchemaVersion.V1_0.equals(envelope.schemaVersion())) {
            return invalid("A2A_CANONICAL_SCHEMA_UNSUPPORTED");
        }
        if (!message.getRunId().equals(envelope.runId().value())) {
            return invalid("A2A_RUN_SCOPE_MISMATCH");
        }
        // One transport event represents one persisted AgentMessage.  This
        // makes duplicate event delivery durable through AgentMessageService.
        if (!envelope.messageId().value().equals(message.getEventId())) {
            return invalid("A2A_EVENT_ID_MISMATCH");
        }
        if (message.getSenderAgentId() == null || message.getSenderAgentId().isBlank()
                || !envelope.fromAgentInstanceId().value().equals(message.getSenderAgentId())) {
            return invalid("A2A_SOURCE_AGENT_MISMATCH");
        }
        if (envelope.toAgentInstanceId() != null
                && (message.getTargetAgentId() == null
                || !envelope.toAgentInstanceId().value().equals(message.getTargetAgentId()))) {
            return invalid("A2A_TARGET_AGENT_MISMATCH");
        }
        return valid(envelope);
    }

    private static boolean requiresCanonicalEnvelope(A2aProtocol.MessageType type) {
        return type == A2aProtocol.MessageType.TASK_DELEGATE
                || type == A2aProtocol.MessageType.TASK_RESULT
                || type == A2aProtocol.MessageType.BROADCAST
                || type == A2aProtocol.MessageType.AGENT_MESSAGE;
    }

    private static boolean safeId(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    }

    private static Validation valid(AgentMessageEnvelope envelope) {
        return new Validation(true, "A2A_VALID", envelope);
    }

    private static Validation invalid(String reasonCode) {
        return new Validation(false, reasonCode, null);
    }

    record Validation(boolean valid, String reasonCode, AgentMessageEnvelope envelope) {
    }
}
