package com.ouisani.aios.core.controlplane.domain.executor;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable registration snapshot for an Executor or Agent Adapter. */
public record ExecutorRegistration(
        StableId executorId,
        String adapterType,
        SchemaVersion protocolVersion,
        ExecutorStatus status,
        GovernanceLevel governanceLevel,
        List<CapabilityDescriptor> capabilities
) {

    public ExecutorRegistration {
        executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        adapterType = requireAdapterType(adapterType);
        protocolVersion = Objects.requireNonNull(protocolVersion, "protocol version must not be null");
        status = Objects.requireNonNull(status, "executor status must not be null");
        governanceLevel = Objects.requireNonNull(governanceLevel, "governance level must not be null");
        capabilities = immutableCapabilities(capabilities);
    }

    public ExecutorRegistration(String executorId,
                                String adapterType,
                                SchemaVersion protocolVersion,
                                ExecutorStatus status,
                                GovernanceLevel governanceLevel,
                                List<CapabilityDescriptor> capabilities) {
        this(new StableId(executorId), adapterType, protocolVersion, status,
                governanceLevel, capabilities);
    }

    public boolean hasCapability(CapabilityRequirement requirement) {
        return requirement != null && capabilities.stream().anyMatch(requirement::isSatisfiedBy);
    }

    public boolean isAvailable() {
        return status.acceptsAssignments();
    }

    public ExecutorRegistration withStatus(ExecutorStatus nextStatus) {
        Objects.requireNonNull(nextStatus, "next status must not be null");
        if (nextStatus == status) return this;
        if (!status.canTransitionTo(nextStatus)) {
            throw new IllegalStateException("illegal executor status transition");
        }
        return new ExecutorRegistration(executorId, adapterType, protocolVersion, nextStatus,
                governanceLevel, capabilities);
    }

    private static List<CapabilityDescriptor> immutableCapabilities(
            List<CapabilityDescriptor> values) {
        if (values == null) return List.of();
        List<CapabilityDescriptor> copy = new ArrayList<>(values.size());
        Set<StableId> ids = new HashSet<>();
        for (CapabilityDescriptor value : values) {
            CapabilityDescriptor capability = Objects.requireNonNull(
                    value, "capability must not be null");
            if (!ids.add(capability.capabilityId())) {
                throw new IllegalArgumentException("duplicate capability id");
            }
            copy.add(capability);
        }
        return List.copyOf(copy);
    }

    private static String requireAdapterType(String value) {
        String result = Objects.requireNonNull(value, "adapter type must not be null");
        if (result.isBlank() || !result.equals(result.trim())
                || !result.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
            throw new IllegalArgumentException("adapter type is invalid");
        }
        return result;
    }
}
