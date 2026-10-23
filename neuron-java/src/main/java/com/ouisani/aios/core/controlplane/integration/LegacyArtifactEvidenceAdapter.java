package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.audit.UnifiedAuditLog;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Read-only compatibility adapter for the existing file ArtifactRoutes and
 * JSONL UnifiedAuditLog.  It creates no second user-visible artifact store and
 * never invents an audit/event ID when the legacy source has none.
 */
public final class LegacyArtifactEvidenceAdapter {

    /** Converts an existing {@code workspaces/{workflowId}/factory/{name}} descriptor. */
    public ArtifactMetadata describeLegacyFile(
            StableId artifactId,
            StableId organizationId,
            StableId runId,
            StableId producerAgentId,
            StableId producerExecutorId,
            String workflowId,
            String fileName,
            String mediaType,
            String contentDigest,
            long size,
            Instant createdAt,
            List<StableId> inputRefs) {
        Objects.requireNonNull(workflowId, "legacy workflow id must not be null");
        Objects.requireNonNull(fileName, "legacy artifact name must not be null");
        if (workflowId.isBlank() || fileName.isBlank()
                || workflowId.contains("\\") || workflowId.contains("/")
                || fileName.contains("\\") || fileName.contains("/")) {
            throw new IllegalArgumentException("legacy artifact path is not a single route segment");
        }
        return new ArtifactMetadata(artifactId, organizationId, runId, producerAgentId,
                producerExecutorId, mediaType, SchemaVersion.V1_0,
                "legacy://workflow/" + workflowId + "/factory/" + fileName,
                contentDigest, size, createdAt, inputRefs);
    }

    /**
     * Reads existing audit entries only.  Null/legacy-less event IDs are
     * omitted instead of being replaced by a fabricated StableId.
     */
    public List<LegacyAuditReference> readAuditReferences(UnifiedAuditLog.TimelineQuery query) {
        return UnifiedAuditLog.query(query).stream()
                .filter(entry -> entry.eventId() != null && !entry.eventId().isBlank())
                .map(LegacyArtifactEvidenceAdapter::toReference)
                .filter(Objects::nonNull)
                .toList();
    }

    private static LegacyAuditReference toReference(UnifiedAuditLog.AuditEntry entry) {
        try {
            return new LegacyAuditReference(new StableId(entry.eventId()), entry.layer(),
                    entry.eventType(), entry.runId(), entry.traceId());
        } catch (IllegalArgumentException invalidLegacyId) {
            return null;
        }
    }

    public record LegacyAuditReference(
            StableId eventId,
            String layer,
            String eventType,
            String runId,
            String traceId
    ) {
        public LegacyAuditReference {
            eventId = Objects.requireNonNull(eventId);
            layer = layer == null ? "" : layer;
            eventType = eventType == null ? "" : eventType;
        }
    }
}
