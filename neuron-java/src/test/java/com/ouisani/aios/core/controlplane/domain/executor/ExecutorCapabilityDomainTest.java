package com.ouisani.aios.core.controlplane.domain.executor;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorCapabilityDomainTest {

    private static CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new StableId("cap-file"), "file access",
                new SchemaVersion(1, 2), new LinkedHashSet<>(Set.of("read", "write")),
                GovernanceLevel.GOVERNED);
    }

    @Test
    void invalidStatusAndGovernanceValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ExecutorStatus.fromValue("unknown"));
        assertThrows(NullPointerException.class, () -> ExecutorStatus.fromValue(null));
        assertThrows(IllegalArgumentException.class, () -> GovernanceLevel.fromValue("future"));
        assertTrue(GovernanceLevel.RECOVERABLE.atLeast(GovernanceLevel.GOVERNED));
        assertFalse(GovernanceLevel.OBSERVED.atLeast(GovernanceLevel.MANAGED));
    }

    @Test
    void capabilityRequirementChecksIdSchemaOperationsAndGovernance() {
        CapabilityDescriptor available = descriptor();
        CapabilityRequirement requirement = new CapabilityRequirement(
                new StableId("cap-file"), new SchemaVersion(1, 1),
                Set.of("read"), GovernanceLevel.MANAGED);
        assertTrue(requirement.isSatisfiedBy(available));
        assertTrue(requirement.isCompatibleWith(available));
        assertFalse(new CapabilityRequirement(new StableId("cap-other"),
                new SchemaVersion(1, 1), Set.of("read"), GovernanceLevel.MANAGED)
                .isSatisfiedBy(available));
        assertFalse(new CapabilityRequirement(new StableId("cap-file"),
                new SchemaVersion(2, 0), Set.of("read"), GovernanceLevel.MANAGED)
                .isSatisfiedBy(available));
        assertFalse(new CapabilityRequirement(new StableId("cap-file"),
                new SchemaVersion(1, 1), Set.of("delete"), GovernanceLevel.MANAGED)
                .isSatisfiedBy(available));
    }

    @Test
    void registrationIsImmutableAndStatusTransitionsAreExplicit() {
        ExecutorRegistration registration = new ExecutorRegistration(
                new StableId("executor-1"), "reference-adapter", new SchemaVersion(1, 0),
                ExecutorStatus.REGISTERED, GovernanceLevel.GOVERNED, List.of(descriptor()));
        assertTrue(registration.hasCapability(new CapabilityRequirement(
                new StableId("cap-file"), new SchemaVersion(1, 0), Set.of("read"),
                GovernanceLevel.OBSERVED)));
        assertFalse(registration.isAvailable());
        ExecutorRegistration available = registration.withStatus(ExecutorStatus.AVAILABLE);
        assertTrue(available.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> available.withStatus(ExecutorStatus.REGISTERED));
        assertThrows(UnsupportedOperationException.class,
                () -> available.capabilities().clear());
    }
}
