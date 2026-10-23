package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards the legacy approval transport against reintroducing a Mission/approval double-write. */
class PermissionApprovalCanonicalBoundaryTest {

    @Test
    void websocketBoundaryDoesNotWriteLegacyMissionAndDeniesWithoutCanonicalService()
            throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/PermissionApprovalRoutes.java"));
        assertFalse(source.contains("MissionManager"));
        assertFalse(source.contains("recordMissionApproval"));
        assertTrue(source.contains("CANONICAL_APPROVAL_SERVICE_UNAVAILABLE"));
        assertTrue(source.contains("ApprovalResponse.DENY"));
        assertTrue(source.contains("LegacyApprovalAdapter approvalAdapter"));
        assertTrue(source.contains("attachTo(app, null)"));
    }
}
