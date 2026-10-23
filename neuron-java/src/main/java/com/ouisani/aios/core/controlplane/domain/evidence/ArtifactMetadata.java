package com.ouisani.aios.core.controlplane.domain.evidence;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Immutable metadata fact for content held by a ResourceSpace/Artifact
 * Connector.  The content, full log and credential value are deliberately
 * outside this object and therefore outside the SQLite fact source.
 */
public record ArtifactMetadata(
        StableId artifactId,
        StableId organizationId,
        StableId runId,
        StableId producerAgentId,
        StableId producerExecutorId,
        String mediaType,
        SchemaVersion schemaVersion,
        String locationRef,
        String contentDigest,
        long size,
        java.time.Instant createdAt,
        List<StableId> inputRefs,
        StableId resourceSpaceId,
        String retentionPolicy
) {

    /** Compatibility constructor for metadata written before P3-08. */
    public ArtifactMetadata(StableId artifactId, StableId organizationId, StableId runId,
                            StableId producerAgentId, StableId producerExecutorId,
                            String mediaType, SchemaVersion schemaVersion, String locationRef,
                            String contentDigest, long size, java.time.Instant createdAt,
                            List<StableId> inputRefs) {
        this(artifactId, organizationId, runId, producerAgentId, producerExecutorId, mediaType,
                schemaVersion, locationRef, contentDigest, size, createdAt, inputRefs, null, null);
    }

    public ArtifactMetadata {
        artifactId = Objects.requireNonNull(artifactId, "artifact id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "artifact organization id must not be null");
        runId = Objects.requireNonNull(runId, "artifact run id must not be null");
        mediaType = requiredText(mediaType, "artifact media type");
        schemaVersion = Objects.requireNonNull(schemaVersion,
                "artifact schema version must not be null");
        locationRef = EvidenceSanitizer.requireSafeLocation(locationRef);
        contentDigest = requireDigest(contentDigest);
        if (size < 0) throw new IllegalArgumentException("artifact size must not be negative");
        createdAt = Objects.requireNonNull(createdAt, "artifact createdAt must not be null");
        inputRefs = immutableRefs(inputRefs);
        if (retentionPolicy != null) {
            retentionPolicy = requiredText(retentionPolicy, "artifact retention policy");
        }
    }

    private static List<StableId> immutableRefs(List<StableId> values) {
        if (values == null || values.isEmpty()) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value,
                "artifact input reference must not be null"));
        return List.copyOf(unique);
    }

    private static String requireDigest(String value) {
        String result = requiredText(value, "artifact content digest");
        if (!result.matches("sha256:[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("artifact digest must be sha256:<64 hex characters>");
        }
        return result.toLowerCase(java.util.Locale.ROOT);
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        if (result.length() > 512) throw new IllegalArgumentException(field + " is too long");
        return result;
    }
}
