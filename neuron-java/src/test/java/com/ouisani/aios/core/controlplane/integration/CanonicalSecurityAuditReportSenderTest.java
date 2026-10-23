package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseAgentMessageAuthorizer;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.security.redteam.SecurityAuditReportContext;
import com.ouisani.aios.core.security.redteam.SecurityAuditReportMessageSender;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.user.apps.redteam.SecurityAuditorAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the exact SecurityAuditorAgent report sender.  The scan
 * itself is not run: fixtures use a temporary SQLite database and a local
 * recording compatibility dispatcher only.
 */
class CanonicalSecurityAuditReportSenderTest {

    private static final Instant NOW = Instant.parse("2026-09-01T14:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-security-report");
    private static final StableId SPACE = new StableId("space-security-report");
    private static final StableId MISSION = new StableId("mission-security-report");
    private static final StableId PLAN = new StableId("plan:mission-security-report:v1");
    private static final StableId RUN = new StableId("run-security-report");
    private static final StableId NODE = new StableId("node-security-report");
    private static final StableId DELEGATOR = new StableId("agent-security-delegator");
    private static final StableId AUDITOR = new StableId("agent-security-auditor");
    private static final StableId DEVELOPER = new StableId("agent-security-developer");
    private static final StableId DELEGATION = new StableId("delegation-security-report");
    private static final StableId CAUSATION = new StableId("action-security-scan");
    private static final StableId CORRELATION = new StableId("correlation-security-report");

    @TempDir
    Path tempDir;

    @Test
    void reportPersistsStructuredResultAndReverseLinkableEvidence() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalSecurityAuditReportSender sender = fixture.sender(gateway);
        AgentMessageEnvelope report = context().result(
                "Authorization: Bearer top-secret token=top-secret", NOW);

        SecurityAuditReportMessageSender.DeliveryResult result = sender.send(report);

        assertEquals(SecurityAuditReportMessageSender.Outcome.SENT, result.outcome());
        assertEquals(1, gateway.deliveries.size());
        assertEquals(MailMessage.MessageType.STATUS_UPDATE,
                gateway.deliveries.get(0).getType());
        AgentMessageRepository.StoredMessage stored = fixture.messages
                .find(report.messageId()).orElseThrow();
        assertEquals(report, stored.message());
        assertFalse(AgentMessageCodec.encode(stored.message()).contains("top-secret"),
                "structured output must redact credentials");

        EvidenceRecord evidence = fixture.evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> "SECURITY_AUDIT_REPORT".equals(value.kind()))
                .findFirst().orElseThrow();
        assertEquals(report.messageId(), evidence.agentMessageId());
        assertEquals(DELEGATION, evidence.delegationId());
        assertTrue(fixture.evidence.agentMessageExists(ORG, RUN, report.messageId()));
        assertTrue(fixture.messages.findAudit(report.messageId()).stream().anyMatch(value ->
                "SECURITY_REPORT_PROJECTION_ACCEPTED".equals(value.reasonCode())));
    }

    @Test
    void repeatedReportIsIdempotentAndDoesNotProjectTwice() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalSecurityAuditReportSender sender = fixture.sender(gateway);
        AgentMessageEnvelope report = context().result("audit report", NOW);

        SecurityAuditReportMessageSender.DeliveryResult first = sender.send(report);
        SecurityAuditReportMessageSender.DeliveryResult repeated = sender.send(report);

        assertEquals(SecurityAuditReportMessageSender.Outcome.SENT, first.outcome());
        assertEquals(SecurityAuditReportMessageSender.Outcome.DUPLICATE, repeated.outcome());
        assertEquals(1, gateway.deliveries.size());
        assertEquals(1, fixture.evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> "SECURITY_AUDIT_REPORT".equals(value.kind())).count());
    }

    @Test
    void projectionFailureRemainsInDoubtAndIsNeverReplayed() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        gateway.failDispatch.set(true);
        CanonicalSecurityAuditReportSender sender = fixture.sender(gateway);
        AgentMessageEnvelope report = context().result("audit report", NOW);

        SecurityAuditReportMessageSender.DeliveryResult first = sender.send(report);
        SecurityAuditReportMessageSender.DeliveryResult retry = sender.send(report);

        assertEquals(SecurityAuditReportMessageSender.Outcome.DELIVERY_FAILED, first.outcome());
        assertEquals("SECURITY_REPORT_PROJECTION_FAILED", first.reasonCode());
        assertEquals(SecurityAuditReportMessageSender.Outcome.DELIVERY_FAILED, retry.outcome());
        assertEquals("SECURITY_REPORT_PROJECTION_IN_DOUBT", retry.reasonCode());
        assertTrue(gateway.deliveries.isEmpty());
    }

    @Test
    void auditorWithoutCanonicalContextFailsClosedBeforeMailboxSideEffect() {
        SecurityAuditorAgent auditor = new SecurityAuditorAgent("security-auditor");
        auditor.setTarget("127.0.0.1", "8080", "developer");

        SecurityAuditReportMessageSender.DeliveryResult result = auditor.publishReport(
                "report without run context", NOW);

        assertEquals(SecurityAuditReportMessageSender.Outcome.REJECTED, result.outcome());
        assertEquals("SECURITY_REPORT_CANONICAL_CONTEXT_REQUIRED", result.reasonCode());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("security-report.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        DELEGATION, ORG, RUN, null, DELEGATOR, AUDITOR,
                        java.util.Set.of("security:report"),
                        new com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope(
                                new com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef(SPACE),
                                java.util.Set.of("security:report")),
                        com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget.of(4),
                        NOW.minusSeconds(1), NOW.plusSeconds(300), "security report")).outcome());
        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                AgentMessageService.denyUnresolvedReferences(),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(),
                        "TEST_PUBLISHED"), CLOCK);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), CLOCK);
        return new Fixture(messages, evidence);
    }

    private static void insertFixture(Connection connection) throws Exception {
        connection.createStatement().executeUpdate("""
                INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                          version, created_at, updated_at)
                VALUES ('org-security-report', 'Security Report', 'ACTIVE', 'policy-security-report',
                        0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-security-report', 'org-security-report', 'file', '.', 1, 0,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-security-report', 'org-security-report', 1, '["security:report"]',
                        '["space-security-report"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-security-report', 'org-security-report', 'space-security-report',
                        'policy-security-report', 1, 'security report', '{}', '[]',
                        'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-security-report', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-security-report', 'org-security-report', 'mission-security-report', 1,
                        'security-report-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-security-report', 'node-security-report', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-security-delegator', 'run-security-report', 'node-security-report',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('agent-security-auditor', 'run-security-report', 'node-security-report',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('agent-security-developer', 'run-security-report', 'node-security-report',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private static SecurityAuditReportContext context() {
        return new SecurityAuditReportContext(ORG, RUN, PLAN, AUDITOR, DEVELOPER,
                CAUSATION, CORRELATION, 1, DELEGATION);
    }

    private record Fixture(AgentMessageService messages,
                           ArtifactEvidenceApplicationService evidence) {
        CanonicalSecurityAuditReportSender sender(RecordingGateway gateway) {
            return new CanonicalSecurityAuditReportSender(messages, evidence,
                    new CanonicalTeamRegistryMessageGateway(gateway), CLOCK);
        }
    }

    private static final class RecordingGateway
            implements CanonicalTeamRegistryMessageGateway.LegacyDispatcher {
        private final List<MailMessage> deliveries = new ArrayList<>();
        private final AtomicBoolean failDispatch = new AtomicBoolean();

        @Override
        public boolean isOnline(String agentId) {
            return true;
        }

        @Override
        public void dispatch(MailMessage message) {
            if (failDispatch.get()) throw new IllegalStateException("test projection failure");
            deliveries.add(message);
        }
    }
}
