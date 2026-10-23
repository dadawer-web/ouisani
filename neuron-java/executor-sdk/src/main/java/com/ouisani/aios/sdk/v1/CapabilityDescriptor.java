package com.ouisani.aios.sdk.v1;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Versioned capability metadata; it describes an operation, not permission to execute it. */
public record CapabilityDescriptor(
        StableId capabilityId,
        SchemaVersion schemaVersion,
        Set<String> operations,
        StableId inputSchemaRef,
        StableId outputSchemaRef
) {
    public CapabilityDescriptor {
        capabilityId = java.util.Objects.requireNonNull(capabilityId, "capability id must not be null");
        schemaVersion = java.util.Objects.requireNonNull(schemaVersion, "capability schema version must not be null");
        if (!schemaVersion.isV1()) throw new IllegalArgumentException("only v1 capabilities are supported");
        operations = SdkValidation.set(operations, "capability operations");
        if (operations.isEmpty()) throw new IllegalArgumentException("capability must declare an operation");
        List<String> checked = new ArrayList<>();
        for (String operation : operations) checked.add(SdkValidation.text(operation, "capability operation"));
        operations = Set.copyOf(checked);
    }

    public Map<String, Object> toWire() {
        List<String> sortedOperations = operations.stream().sorted(Comparator.naturalOrder()).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("capabilityId", capabilityId.value());
        result.put("schemaVersion", schemaVersion.wireValue());
        result.put("operations", sortedOperations);
        if (inputSchemaRef != null) result.put("inputSchemaRef", inputSchemaRef.value());
        if (outputSchemaRef != null) result.put("outputSchemaRef", outputSchemaRef.value());
        return Map.copyOf(result);
    }
}
