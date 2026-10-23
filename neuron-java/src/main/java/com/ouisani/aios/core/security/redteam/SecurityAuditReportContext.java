package com.ouisani.aios.core.security.redteam;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Immutable canonical context supplied by the Run boundary to a red-team
 * report producer.  A report message ID is deterministic for the scoped
 * sequence, so a retry cannot create a second report delivery.
 */
public record SecurityAuditReportContext(
        StableId organizationId,
        StableId runId,
        StableId planVersionId,
        StableId fromAgentInstanceId,
        StableId toAgentInstanceId,
        StableId causationId,
        StableId correlationId,
        long sequence,
        StableId delegationId) {

    public SecurityAuditReportContext {
        organizationId = Objects.requireNonNull(organizationId,
                "security report organization id must not be null");
        runId = Objects.requireNonNull(runId, "security report run id must not be null");
        planVersionId = Objects.requireNonNull(planVersionId,
                "security report plan version id must not be null");
        fromAgentInstanceId = Objects.requireNonNull(fromAgentInstanceId,
                "security report source agent instance must not be null");
        toAgentInstanceId = Objects.requireNonNull(toAgentInstanceId,
                "security report target agent instance must not be null");
        causationId = Objects.requireNonNull(causationId,
                "security report causation id must not be null");
        correlationId = Objects.requireNonNull(correlationId,
                "security report correlation id must not be null");
        if (sequence < 1) throw new IllegalArgumentException(
                "security report sequence must be positive");
        delegationId = Objects.requireNonNull(delegationId,
                "security report delegation id must not be null");
    }

    /** Builds the only message shape accepted by the report sender. */
    public AgentMessageEnvelope result(String summary, Instant createdAt) {
        Objects.requireNonNull(createdAt, "security report createdAt must not be null");
        if (createdAt.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("security report createdAt must not be before epoch");
        }
        ResultPayload payload = new ResultPayload("SUCCEEDED", boundedSummary(summary),
                List.of(), List.of());
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0,
                messageId(),
                organizationId,
                runId,
                planVersionId,
                fromAgentInstanceId,
                null,
                toAgentInstanceId,
                AgentMessageType.RESULT,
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

    public StableId messageId() {
        return new StableId("security-audit-report-" + digest(
                organizationId.value() + "|" + runId.value() + "|"
                        + fromAgentInstanceId.value() + "|" + toAgentInstanceId.value()
                        + "|" + sequence));
    }

    private static String boundedSummary(String value) {
        String normalized = Objects.requireNonNull(value,
                "security report summary must not be null").trim();
        if (normalized.isEmpty()) normalized = "security audit report completed";
        if (normalized.length() <= 2000) return normalized;
        return normalized.substring(0, 1997) + "...";
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(32);
            for (int i = 0; i < 16; i++) result.append(String.format("%02x", bytes[i]));
            return result.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SECURITY_REPORT_MESSAGE_ID_UNAVAILABLE");
        }
    }
}
