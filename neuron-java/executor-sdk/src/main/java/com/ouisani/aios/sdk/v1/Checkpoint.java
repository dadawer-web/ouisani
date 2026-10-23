package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Serializable checkpoint metadata. Runtime objects and credentials are deliberately absent. */
public record Checkpoint(
        StableId checkpointId,
        StableId runId,
        StableId planVersionId,
        StableId organizationVersionId,
        Map<StableId, String> nodeStates,
        List<StableId> artifactRefs,
        List<StableId> memoryRefs,
        long lastEventSequence,
        List<StableId> pendingActionRefs,
        Instant createdAt,
        SchemaVersion schemaVersion,
        String checksum
) {
    public Checkpoint {
        checkpointId = java.util.Objects.requireNonNull(checkpointId, "checkpoint id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "checkpoint run id must not be null");
        planVersionId = java.util.Objects.requireNonNull(planVersionId, "plan version id must not be null");
        organizationVersionId = java.util.Objects.requireNonNull(organizationVersionId, "organization version id must not be null");
        if (nodeStates == null) nodeStates = Map.of();
        Map<StableId, String> states = new LinkedHashMap<>();
        for (Map.Entry<StableId, String> entry : nodeStates.entrySet()) {
            states.put(java.util.Objects.requireNonNull(entry.getKey(), "node state id must not be null"),
                    SdkValidation.redact(SdkValidation.text(entry.getValue(), "node state")));
        }
        nodeStates = Map.copyOf(states);
        artifactRefs = SdkValidation.list(artifactRefs, "checkpoint artifact refs");
        memoryRefs = SdkValidation.list(memoryRefs, "checkpoint memory refs");
        pendingActionRefs = SdkValidation.list(pendingActionRefs, "checkpoint action refs");
        if (lastEventSequence < 0) throw new IllegalArgumentException("checkpoint sequence must not be negative");
        createdAt = java.util.Objects.requireNonNull(createdAt, "checkpoint creation time must not be null");
        schemaVersion = java.util.Objects.requireNonNull(schemaVersion, "checkpoint schema version must not be null");
        if (!schemaVersion.isV1()) throw new IllegalArgumentException("only v1 checkpoints are supported");
        checksum = SdkValidation.digest(checksum, "checkpoint checksum");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkpointId", checkpointId.value());
        result.put("runId", runId.value());
        result.put("planVersionId", planVersionId.value());
        result.put("organizationVersionId", organizationVersionId.value());
        Map<String, String> stateWire = new LinkedHashMap<>();
        nodeStates.forEach((key, value) -> stateWire.put(key.value(), value));
        result.put("nodeStates", Map.copyOf(stateWire));
        result.put("artifactRefs", artifactRefs.stream().map(StableId::value).toList());
        result.put("memoryRefs", memoryRefs.stream().map(StableId::value).toList());
        result.put("lastEventSequence", lastEventSequence);
        result.put("pendingActionRefs", pendingActionRefs.stream().map(StableId::value).toList());
        result.put("createdAt", createdAt.toString());
        result.put("schemaVersion", schemaVersion.wireValue());
        result.put("checksum", checksum);
        return Map.copyOf(result);
    }
}
