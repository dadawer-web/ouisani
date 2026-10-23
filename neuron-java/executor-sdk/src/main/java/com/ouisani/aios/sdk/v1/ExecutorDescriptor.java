package com.ouisani.aios.sdk.v1;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Public v1 description of an Executor; it contains no implementation or persistence handles. */
public record ExecutorDescriptor(
        StableId executorId,
        String adapterType,
        SchemaVersion protocolVersion,
        List<CapabilityDescriptor> capabilities,
        Set<CapabilityFlag> flags,
        RunnerLimits limits,
        Map<Operation, OperationSemantics> semantics,
        GovernanceDeclaration governance
) {
    public enum CapabilityFlag {
        EVENTS,
        CANCEL,
        SAFE_POINT,
        CHECKPOINT,
        RESUME,
        READ_ONLY_RESUME
    }

    public enum Operation {
        START,
        EVENTS,
        CANCEL,
        CHECKPOINT,
        RESUME,
        RESULT,
        HEALTH
    }

    public ExecutorDescriptor {
        executorId = java.util.Objects.requireNonNull(executorId, "executor id must not be null");
        adapterType = SdkValidation.text(adapterType, "adapter type");
        if (adapterType.length() > 128) throw new IllegalArgumentException("adapter type is too long");
        protocolVersion = java.util.Objects.requireNonNull(protocolVersion, "protocol version must not be null");
        if (!protocolVersion.isV1()) throw new IllegalArgumentException("only v1 protocol is supported");
        capabilities = SdkValidation.list(capabilities, "capabilities");
        flags = SdkValidation.set(flags, "capability flags");
        limits = java.util.Objects.requireNonNull(limits, "runner limits must not be null");
        semantics = SdkValidation.map(semantics, "operation semantics");
        for (Operation operation : Operation.values()) {
            if (!semantics.containsKey(operation)) throw new IllegalArgumentException("missing semantics for " + operation);
        }
        governance = java.util.Objects.requireNonNull(governance, "governance declaration must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("executorId", executorId.value());
        result.put("adapterType", adapterType);
        result.put("protocolVersion", protocolVersion.wireValue());
        result.put("capabilities", capabilities.stream()
                .sorted(Comparator.comparing(capability -> capability.capabilityId().value()))
                .map(CapabilityDescriptor::toWire).toList());
        result.put("flags", flags.stream().map(Enum::name).sorted().toList());
        result.put("limits", limits.toWire());
        Map<String, Object> semanticWire = new LinkedHashMap<>();
        for (Operation operation : Operation.values()) {
            semanticWire.put(operation.name().toLowerCase(), semantics.get(operation).toWire());
        }
        result.put("semantics", Map.copyOf(semanticWire));
        result.put("governance", governance.toWire());
        return Map.copyOf(result);
    }

    public Map<String, Object> toDescribeWire(StableId requestId) {
        Map<String, Object> result = new LinkedHashMap<>(toWire());
        result.put("requestId", java.util.Objects.requireNonNull(requestId, "describe request id must not be null").value());
        return Map.copyOf(result);
    }
}
