package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable, redacted checkpoint fact for one canonical Run node.
 *
 * <p>A checkpoint is a fact about what was observed, not permission to repeat
 * an action.  Only an explicitly allow-listed read operation can produce
 * {@link Replayability#READ_ONLY_REUSABLE}; all other operations are retained
 * for evidence or require fresh authorization.</p>
 */
public record RunCheckpoint(
        StableId checkpointId,
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId actionId,
        String actionDigest,
        String resourceOperation,
        String nodeState,
        Replayability replayability,
        String summary,
        Instant createdAt,
        String checksum,
        SchemaVersion schemaVersion,
        StableId planVersionId,
        StableId organizationVersionId,
        Map<String, String> nodeStates,
        List<StableId> artifactRefs,
        List<StableId> memoryRefs,
        long lastEventSequence,
        List<StableId> pendingActionRefs
) {

    private static final Set<String> REUSABLE_READ_OPERATIONS = Set.of(
        "artifact.read", "filesystem.read", "http.read", "memory.read");

    public RunCheckpoint {
        checkpointId = Objects.requireNonNull(checkpointId, "checkpoint id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "checkpoint organization id must not be null");
        runId = Objects.requireNonNull(runId, "checkpoint run id must not be null");
        nodeId = Objects.requireNonNull(nodeId, "checkpoint node id must not be null");
        actionDigest = normalizeOptional(actionDigest, "action digest");
        resourceOperation = requiredText(resourceOperation, "resource operation");
        nodeState = requiredText(nodeState, "node state");
        replayability = Objects.requireNonNull(replayability, "replayability must not be null");
        summary = EvidenceSanitizer.redact(requiredText(summary, "checkpoint summary"));
        if (summary.length() > 2000) throw new IllegalArgumentException("checkpoint summary is too long");
        createdAt = Objects.requireNonNull(createdAt, "checkpoint createdAt must not be null");
        if (createdAt.toEpochMilli() < 0) {
            throw new IllegalArgumentException("checkpoint createdAt must not be negative");
        }
        checksum = requiredText(checksum, "checkpoint checksum");
        schemaVersion = Objects.requireNonNull(schemaVersion,
                "checkpoint schema version must not be null");
        if ((planVersionId == null) != (organizationVersionId == null)) {
            throw new IllegalArgumentException(
                    "plan and organization version references must be supplied together");
        }
        nodeStates = immutableNodeStates(nodeStates);
        artifactRefs = immutableIds(artifactRefs, "artifact references");
        memoryRefs = immutableIds(memoryRefs, "memory references");
        pendingActionRefs = immutableIds(pendingActionRefs, "pending action references");
        if (lastEventSequence < 0) {
            throw new IllegalArgumentException("checkpoint last event sequence must not be negative");
        }
        if (replayability == Replayability.READ_ONLY_REUSABLE
                && !REUSABLE_READ_OPERATIONS.contains(resourceOperation)) {
            throw new IllegalArgumentException(
                "only allow-listed read operations may be replayable");
        }
    }

    /** Compatibility constructor for the pre-P3-04 single-node checkpoint shape. */
    public RunCheckpoint(StableId checkpointId, StableId organizationId, StableId runId,
                         StableId nodeId, StableId actionId, String actionDigest,
                         String resourceOperation, String nodeState, Replayability replayability,
                         String summary, Instant createdAt, String checksum) {
        this(checkpointId, organizationId, runId, nodeId, actionId, actionDigest,
                resourceOperation, nodeState, replayability, summary, createdAt, checksum,
                SchemaVersion.V1_0, null, null, Map.of(), List.of(), List.of(), 0, List.of());
    }

    public static RunCheckpoint forNodeOutcome(StableId checkpointId,
                                               StableId organizationId,
                                               StableId runId,
                                               StableId nodeId,
                                               StableId actionId,
                                               String actionDigest,
                                               String resourceOperation,
                                               String nodeState,
                                               String summary,
                                               Instant createdAt) {
        String operation = requiredText(resourceOperation, "resource operation");
        Replayability replayability = "SUCCEEDED".equals(nodeState)
                && REUSABLE_READ_OPERATIONS.contains(operation)
                ? Replayability.READ_ONLY_REUSABLE : Replayability.REAUTH_REQUIRED;
        return create(checkpointId, organizationId, runId, nodeId, actionId, actionDigest,
                operation, nodeState, replayability, summary, createdAt);
    }

    public static RunCheckpoint sideEffectRetained(StableId checkpointId,
                                                    StableId organizationId,
                                                    StableId runId,
                                                    StableId nodeId,
                                                    StableId actionId,
                                                    String actionDigest,
                                                    String resourceOperation,
                                                    String nodeState,
                                                    String summary,
                                                    Instant createdAt) {
        return create(checkpointId, organizationId, runId, nodeId, actionId, actionDigest,
                resourceOperation, nodeState, Replayability.SIDE_EFFECT_RETAINED,
                summary, createdAt);
    }

    private static RunCheckpoint create(StableId checkpointId, StableId organizationId,
                                        StableId runId, StableId nodeId, StableId actionId,
                                        String actionDigest, String resourceOperation,
                                        String nodeState, Replayability replayability,
                                        String summary, Instant createdAt) {
        String safeSummary = EvidenceSanitizer.redact(requiredText(summary, "checkpoint summary"));
        String checksum = checksum(checkpointId, organizationId, runId, nodeId, actionId,
                actionDigest, resourceOperation, nodeState, replayability, safeSummary, createdAt);
        return new RunCheckpoint(checkpointId, organizationId, runId, nodeId, actionId,
                actionDigest, resourceOperation, nodeState, replayability, safeSummary,
                createdAt, checksum);
    }

    /**
     * Creates the complete immutable Run snapshot used by explicit P3-04
     * continuation.  The snapshot contains references and summaries only;
     * it has no slot for a provider client, thread, secret or other runtime
     * object.
     */
    public static RunCheckpoint forRunSnapshot(
            StableId checkpointId,
            StableId organizationId,
            StableId runId,
            StableId planVersionId,
            StableId organizationVersionId,
            StableId nodeId,
            StableId actionId,
            String actionDigest,
            String resourceOperation,
            String nodeState,
            Replayability replayability,
            String summary,
            Map<String, String> nodeStates,
            List<StableId> artifactRefs,
            List<StableId> memoryRefs,
            long lastEventSequence,
            List<StableId> pendingActionRefs,
            Instant createdAt) {
        return forRunSnapshot(SchemaVersion.V1_0, checkpointId, organizationId, runId,
                planVersionId, organizationVersionId, nodeId, actionId, actionDigest,
                resourceOperation, nodeState, replayability, summary, nodeStates, artifactRefs,
                memoryRefs, lastEventSequence, pendingActionRefs, createdAt);
    }

    /**
     * Version-selecting factory used by migration/compatibility tests and by
     * future checkpoint writers.  The default overload above remains the
     * current production schema.
     */
    public static RunCheckpoint forRunSnapshot(
            SchemaVersion schemaVersion,
            StableId checkpointId,
            StableId organizationId,
            StableId runId,
            StableId planVersionId,
            StableId organizationVersionId,
            StableId nodeId,
            StableId actionId,
            String actionDigest,
            String resourceOperation,
            String nodeState,
            Replayability replayability,
            String summary,
            Map<String, String> nodeStates,
            List<StableId> artifactRefs,
            List<StableId> memoryRefs,
            long lastEventSequence,
            List<StableId> pendingActionRefs,
            Instant createdAt) {
        Objects.requireNonNull(schemaVersion, "checkpoint schema version must not be null");
        String safeSummary = EvidenceSanitizer.redact(requiredText(summary, "checkpoint summary"));
        RunCheckpoint value = new RunCheckpoint(checkpointId, organizationId, runId, nodeId,
                actionId, actionDigest, resourceOperation, nodeState, replayability, safeSummary,
                createdAt, "pending", schemaVersion, planVersionId,
                organizationVersionId, nodeStates, artifactRefs, memoryRefs, lastEventSequence,
                pendingActionRefs);
        return new RunCheckpoint(value.checkpointId(), value.organizationId(), value.runId(),
                value.nodeId(), value.actionId(), value.actionDigest(), value.resourceOperation(),
                value.nodeState(), value.replayability(), value.summary(), value.createdAt(),
                value.versionedChecksum(), value.schemaVersion(), value.planVersionId(),
                value.organizationVersionId(), value.nodeStates(), value.artifactRefs(),
                value.memoryRefs(), value.lastEventSequence(), value.pendingActionRefs());
    }

    /** Alias retained for callers that use the domain term rather than storage term. */
    public static RunCheckpoint versioned(
            StableId checkpointId, StableId organizationId, StableId runId,
            StableId planVersionId, StableId organizationVersionId, StableId nodeId,
            StableId actionId, String actionDigest, String resourceOperation, String nodeState,
            Replayability replayability, String summary, Map<String, String> nodeStates,
            List<StableId> artifactRefs, List<StableId> memoryRefs, long lastEventSequence,
            List<StableId> pendingActionRefs, Instant createdAt) {
        return forRunSnapshot(checkpointId, organizationId, runId, planVersionId,
                organizationVersionId, nodeId, actionId, actionDigest, resourceOperation,
                nodeState, replayability, summary, nodeStates, artifactRefs, memoryRefs,
                lastEventSequence, pendingActionRefs, createdAt);
    }

    public boolean checksumMatches() {
        if (checksum.equals(versionedChecksum())) return true;
        // Rows written by the v22 migration and callers using the old
        // constructor have no version references or snapshot collections.
        // Keep that history readable while requiring the new checksum for a
        // complete P3-04 snapshot.
        return isLegacyShape() && checksum.equals(checksum(checkpointId, organizationId,
                runId, nodeId, actionId, actionDigest, resourceOperation, nodeState,
                replayability, summary, createdAt));
    }

    public boolean mayReuseReadOnlyResult() {
        return replayability == Replayability.READ_ONLY_REUSABLE && checksumMatches();
    }

    public boolean isSupportedSchema() {
        return schemaVersion.major() == SchemaVersion.V1_0.major()
                && schemaVersion.minor() <= SchemaVersion.V1_0.minor();
    }

    public boolean isCompleteSnapshot() {
        return planVersionId != null && organizationVersionId != null
                && !nodeStates.isEmpty();
    }

    /** Stable, display-name-independent reference used to bind a Run plan. */
    public static StableId planVersionIdFor(StableId missionId, long planVersion) {
        Objects.requireNonNull(missionId, "mission id must not be null");
        if (planVersion < 1) throw new IllegalArgumentException("plan version must be positive");
        return new StableId("plan-" + missionId.value() + "-v" + planVersion);
    }

    /** Returns a copy bound to the journal sequence, with a fresh checksum. */
    public RunCheckpoint withLastEventSequence(long sequence) {
        if (sequence < 0) throw new IllegalArgumentException("event sequence must not be negative");
        if (lastEventSequence == sequence) return this;
        return new RunCheckpoint(checkpointId, organizationId, runId, nodeId, actionId,
                actionDigest, resourceOperation, nodeState, replayability, summary, createdAt,
                "pending", schemaVersion, planVersionId, organizationVersionId, nodeStates,
                artifactRefs, memoryRefs, sequence, pendingActionRefs).withCalculatedChecksum();
    }

    private RunCheckpoint withCalculatedChecksum() {
        return new RunCheckpoint(checkpointId, organizationId, runId, nodeId, actionId,
                actionDigest, resourceOperation, nodeState, replayability, summary, createdAt,
                versionedChecksum(), schemaVersion, planVersionId, organizationVersionId,
                nodeStates, artifactRefs, memoryRefs, lastEventSequence, pendingActionRefs);
    }

    private String versionedChecksum() {
        return checksum(schemaVersion, checkpointId, organizationId, runId, nodeId, actionId,
                actionDigest, resourceOperation, nodeState, replayability, summary, createdAt,
                planVersionId, organizationVersionId, nodeStates, artifactRefs, memoryRefs,
                lastEventSequence, pendingActionRefs);
    }

    private boolean isLegacyShape() {
        return planVersionId == null && organizationVersionId == null && nodeStates.isEmpty()
                && artifactRefs.isEmpty() && memoryRefs.isEmpty()
                && lastEventSequence == 0 && pendingActionRefs.isEmpty();
    }

    public static String checksum(SchemaVersion schemaVersion, StableId checkpointId,
                                  StableId organizationId, StableId runId, StableId nodeId,
                                  StableId actionId, String actionDigest,
                                  String resourceOperation, String nodeState,
                                  Replayability replayability, String summary, Instant createdAt,
                                  StableId planVersionId, StableId organizationVersionId,
                                  Map<String, String> nodeStates, List<StableId> artifactRefs,
                                  List<StableId> memoryRefs, long lastEventSequence,
                                  List<StableId> pendingActionRefs) {
        String states = (nodeStates == null ? Map.<String, String>of() : nodeStates).entrySet()
                .stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> value(entry.getKey()) + "=" + value(entry.getValue()))
                .collect(Collectors.joining("\u001e"));
        String canonical = String.join("\u001f", value(schemaVersion), value(checkpointId),
                value(organizationId), value(runId), value(nodeId), value(actionId),
                value(actionDigest), value(resourceOperation), value(nodeState),
                replayability.name(), value(summary), Long.toString(createdAt.toEpochMilli()),
                value(planVersionId), value(organizationVersionId), states,
                idsCanonical(artifactRefs), idsCanonical(memoryRefs),
                Long.toString(lastEventSequence), idsCanonical(pendingActionRefs));
        return sha256(canonical);
    }

    public static String checksum(StableId checkpointId, StableId organizationId, StableId runId,
                                  StableId nodeId, StableId actionId, String actionDigest,
                                  String resourceOperation, String nodeState,
                                  Replayability replayability, String summary, Instant createdAt) {
        String canonical = String.join("\u001f", value(checkpointId), value(organizationId),
                value(runId), value(nodeId), value(actionId), value(actionDigest),
                value(resourceOperation), value(nodeState), replayability.name(),
                value(summary), Long.toString(createdAt.toEpochMilli()));
        return sha256(canonical);
    }

    private static String sha256(String canonical) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String idsCanonical(List<StableId> values) {
        return (values == null ? List.<StableId>of() : values).stream()
                .map(RunCheckpoint::value).collect(Collectors.joining("\u001e"));
    }

    private static Map<String, String> immutableNodeStates(Map<String, String> values) {
        if (values == null) return Map.of();
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((key, state) -> {
            if (key == null || state == null) {
                throw new IllegalArgumentException("checkpoint node states must not contain null");
            }
            new StableId(key);
            result.put(requiredText(key, "checkpoint node state id"),
                    requiredText(state, "checkpoint node state"));
        });
        return Map.copyOf(result);
    }

    private static List<StableId> immutableIds(List<StableId> values, String field) {
        List<StableId> result = new ArrayList<>(values == null ? List.of() : values);
        result.forEach(value -> Objects.requireNonNull(value, field + " must not contain null"));
        if (result.stream().distinct().count() != result.size()) {
            throw new IllegalArgumentException(field + " must not contain duplicates");
        }
        return List.copyOf(result);
    }

    private static String value(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String normalizeOptional(String value, String field) {
        if (value == null || value.isBlank()) return null;
        return requiredText(value, field);
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }

    public enum Replayability {
        READ_ONLY_REUSABLE,
        SIDE_EFFECT_RETAINED,
        REAUTH_REQUIRED
    }
}
