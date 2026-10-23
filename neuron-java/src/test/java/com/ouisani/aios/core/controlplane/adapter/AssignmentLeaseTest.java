package com.ouisani.aios.core.controlplane.adapter;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class AssignmentLeaseTest {

    private static final Instant ISSUED = Instant.parse("2026-08-22T12:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2026-08-22T13:00:00Z");

    @Test
    void leaseIsRunScopedAndExpiresAtBoundary() {
        AssignmentLease lease = new AssignmentLease(new StableId("lease-1"),
                new StableId("assignment-1"), new StableId("run-1"), ISSUED, EXPIRES, null);

        assertTrue(lease.isValidAt(ISSUED));
        assertTrue(lease.isValidAt(ISSUED.plusSeconds(1800)));
        assertFalse(lease.isValidAt(EXPIRES));
        assertTrue(lease.isExpiredAt(EXPIRES));
    }

    @Test
    void revocationReturnsNewImmutableSnapshot() {
        AssignmentLease lease = new AssignmentLease(new StableId("lease-2"),
                new StableId("assignment-2"), new StableId("run-2"), ISSUED, EXPIRES, null);

        AssignmentLease revoked = lease.revokeAt(ISSUED.plusSeconds(300));

        assertFalse(lease.isRevoked());
        assertTrue(revoked.isRevoked());
        assertFalse(revoked.isValidAt(ISSUED.plusSeconds(300)));
        assertThrows(IllegalArgumentException.class,
                () -> lease.revokeAt(ISSUED.minusSeconds(1)));
    }
}
