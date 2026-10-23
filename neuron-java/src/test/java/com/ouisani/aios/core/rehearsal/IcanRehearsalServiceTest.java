package com.ouisani.aios.core.rehearsal;

import com.ouisani.aios.core.audit.UnifiedAuditLog;
import com.ouisani.aios.core.mission.MissionManager;
import com.ouisani.aios.core.recovery.RecoveryAuthorizationManager;
import com.ouisani.aios.core.tool.DelegationGuard;
import com.ouisani.aios.core.tool.DelegationToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class IcanRehearsalServiceTest {
    private Path missionStore;
    private Path auditStore;

    @BeforeEach
    void setUp() throws Exception {
        missionStore = Files.createTempFile("ican-missions-", ".json");
        auditStore = Files.createTempFile("ican-audit-", ".jsonl");
        MissionManager.instance().setStoreFileForTest(missionStore);
        MissionManager.instance().clearForTesting();
        RecoveryAuthorizationManager.instance().clear();
        DelegationGuard.clear();
        DelegationToken.clearRevocationForTest();
        UnifiedAuditLog.setAuditFile(auditStore);
        UnifiedAuditLog.resetForTesting();
    }

    @AfterEach
    void tearDown() throws Exception {
        RecoveryAuthorizationManager.instance().clear();
        DelegationGuard.clear();
        DelegationToken.clearRevocationForTest();
        MissionManager.instance().setStoreFileForTest(Path.of(".aios", "missions.json"));
        UnifiedAuditLog.setAuditFile(Path.of(".aios", "unified_audit.jsonl"));
        Files.deleteIfExists(missionStore);
        Files.deleteIfExists(auditStore);
    }

    @Test
    void fullRehearsalClosesMissionAndProducesGovernedArtifact() throws Exception {
        DelegationToken unrelatedLiveToken = DelegationToken.root("unrelated-live-agent");
        var report = IcanRehearsalService.instance().run("制作一份可审计的项目分析报告", true);

        assertEquals("COMPLETED", report.status(),
                () -> "errors=" + report.errors() + ";checks=" + report.checks());
        assertTrue(report.passed(), report.errors().toString());
        assertTrue(unrelatedLiveToken.isValid(), "隔离预演不得撤销其他工作流 token");
        assertTrue(RecoveryAuthorizationManager.instance().boundaries().isEmpty(),
                "隔离预演不得写入生产恢复单例");
        assertNotNull(report.missionId());
        assertFalse(report.steps().isEmpty());
        assertFalse(report.audit().isEmpty());

        Map<String, Boolean> checks = report.checks().stream()
                .collect(Collectors.toMap(IcanRehearsalService.Check::name,
                        IcanRehearsalService.Check::passed));
        assertTrue(checks.get("delegation_attenuation"));
        assertTrue(checks.get("shared_memory_round_trip"));
        assertTrue(checks.get("protected_path_denied"));
        assertTrue(checks.get("publish_approval"));
        assertTrue(checks.get("restore_blocks_stale_mutation"));
        assertTrue(checks.get("recovery_reauthorization"));

        var mission = MissionManager.instance().get(report.missionId()).orElseThrow();
        assertEquals(MissionManager.MissionStatus.COMPLETED, mission.status());
        assertEquals(1, mission.runIds().size());
        assertTrue(mission.confirmedKnowledge().stream()
                .anyMatch(item -> "artifact".equals(item.kind()) && "final.json".equals(item.title())));
        assertTrue(report.artifacts().stream().anyMatch(item -> "final.json".equals(item.name())));

        Path finalArtifact = report.artifacts().stream()
                .filter(item -> "final.json".equals(item.name()))
                .map(item -> Path.of(item.path()))
                .findFirst().orElseThrow();
        assertTrue(Files.exists(finalArtifact));
        Files.deleteIfExists(finalArtifact);
        Files.deleteIfExists(finalArtifact.getParent().resolve("draft.json"));
        Files.deleteIfExists(finalArtifact.getParent());
    }

    @Test
    void rehearsalCanStopAtHumanApprovalBoundary() {
        var report = IcanRehearsalService.instance().run("预演审批暂停", false);

        assertEquals("WAITING_APPROVAL", report.status());
        assertFalse(report.passed());
        assertTrue(report.checks().stream().noneMatch(check -> "publish_approval".equals(check.name()) && check.passed()));
        var mission = MissionManager.instance().get(report.missionId()).orElseThrow();
        assertEquals(MissionManager.MissionStatus.WAITING_APPROVAL, mission.status());
        assertEquals(1, mission.pendingApprovals().size());
    }
}
