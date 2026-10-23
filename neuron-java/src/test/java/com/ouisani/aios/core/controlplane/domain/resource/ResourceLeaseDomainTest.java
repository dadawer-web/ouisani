package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ResourceLeaseDomainTest {

    private static final Instant ISSUED = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2026-01-01T01:00:00Z");

    @Test
    void referencesRequireStableIdsAndPositivePolicyVersions() {
        assertEquals(new StableId("space-1"), new ResourceSpaceRef("space-1").resourceSpaceId());
        assertEquals(3, new PolicySetRef("policy-1", 3).version());
        assertThrows(IllegalArgumentException.class, () -> new PolicySetRef("policy-1", 0));
        assertThrows(NullPointerException.class, () -> new AgentInstanceRef(
                new StableId("instance-1"), null, new StableId("profile-1"),
                new StableId("role-1"), new StableId("executor-1")));
    }

    @Test
    void agentInstanceIsRunScopedAndLeaseExpiresOrRevokesWithoutMutation() {
        AgentInstanceRef instance = new AgentInstanceRef(
                new StableId("instance-1"), new StableId("run-1"),
                new StableId("profile-1"), new StableId("role-1"),
                new StableId("executor-1"));
        assertEquals(new StableId("run-1"), instance.runId());

        AssignmentLease lease = new AssignmentLease(new StableId("lease-1"),
                new StableId("assignment-1"), instance.runId(), ISSUED, EXPIRES, null);
        assertTrue(lease.isValidAt(ISSUED));
        assertFalse(lease.isValidAt(EXPIRES));
        AssignmentLease revoked = lease.revokeAt(ISSUED.plusSeconds(10));
        assertTrue(revoked.isRevoked());
        assertFalse(revoked.isValidAt(ISSUED.plusSeconds(10)));
        assertFalse(lease.isRevoked());
        assertThrows(IllegalArgumentException.class,
                () -> lease.revokeAt(ISSUED.minusSeconds(1)));
    }
}
