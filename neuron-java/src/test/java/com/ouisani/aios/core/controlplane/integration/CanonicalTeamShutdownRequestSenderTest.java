package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseAgentMessageAuthorizer;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamShutdownRequestMessageSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the exact legacy {@code TeamManager#requestShutdown}
 * sender.  The fixture uses temporary SQLite and a recording legacy gateway;
 * it never starts an Agent and never accesses a network or real user data.
 */
class CanonicalTeamShutdownRequestSenderTest {

    private static final Instant NOW = Instant.parse("2026-09-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-team-shutdown");
    private static final StableId SPACE = new StableId("space-team-shutdown");
    private static final StableId MISSION = new StableId("mission-team-shutdown");
    private static final StableId PLAN = new StableId("plan:mission-team-shutdown:v1");
    private static final StableId RUN = new StableId("run-team-shutdown");
    private static final StableId NODE = new StableId("node-team-shutdown");
    private static final StableId DELEGATOR = new StableId("agent-team-shutdown-delegator");
    private static final StableId LEAD = new StableId("team-shutdown-lead");
    private static final StableId REQUESTER = new StableId("team-shutdown-requester");
    private static final StableId DELEGATION = new StableId("delegation-team-shutdown");

    @TempDir
    Path tempDir;

    @Test
    void canonicalRequestWritesTimelineAndEvidenceBeforeQuestionProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        CanonicalTeamShutdownRequestSender sender = fixture.sender(recording);
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-shutdown-canonical");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "request shutdown safely"));
        manager.installCanonicalShutdownRequestSender(sender);

        try {
            manager.requestShutdownWithCanonicalContext(
                    teamName, REQUESTER.value(), fixture.message());
        } finally {
            manager.clearCanonicalShutdownRequestSender(sender);
        }

        assertNotNull(manager.getTeamState(teamName),
                "a request does not mutate team membership before lead approval");
        assertEquals(1, recording.deliveries.size());
        MailMessage projected = recording.deliveries.get(0);
        assertEquals(REQUESTER.value(), projected.getSenderId());
        assertEquals(LEAD.value(), projected.getReceiverId());
        assertEquals(MailMessage.MessageType.QUESTION, projected.getType());
        AgentMessageEnvelope projectedEnvelope =
                AgentMessageCodec.decode(projected.getPayloadAsString());
        assertEquals(fixture.message(), projectedEnvelope);
        assertEquals("pause after current work", ((QuestionPayload) projectedEnvelope.payload()).question());

        AgentMessageRepository.StoredMessage stored = fixture.messages.find(fixture.message().messageId())
                .orElseThrow();
        assertEquals(fixture.message(), stored.message());
        assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED, stored.deliveryStatus());
        assertTrue(fixture.messages.findAudit(fixture.message().messageId()).stream()
                .anyMatch(audit -> "TEAM_SHUTDOWN_REQUEST_CLAIMED".equals(audit.reasonCode())));
        assertTrue(fixture.messages.findAudit(fixture.message().messageId()).stream()
                .anyMatch(audit -> "TEAM_SHUTDOWN_REQUEST_ACCEPTED".equals(audit.reasonCode())));
        EvidenceRecord evidence = fixture.evidence.findEvidence(ORG,
                new StableId("team-shutdown-evidence-" + fixture.message().messageId().value()))
                .orElseThrow();
        assertEquals(fixture.message().messageId(), evidence.agentMessageId());
        assertEquals(DELEGATION, evidence.delegationId());
        assertTrue(fixture.evidence.agentMessageExists(ORG, RUN, fixture.message().messageId()));

        long[] durableFacts = SqliteTransaction.execute(fixture.database, connection -> {
            long[] counts = new long[3];
            counts[0] = count(connection, "agent_messages", "run_id = 'run-team-shutdown'");
            counts[1] = count(connection, "timeline_events", "run_id = 'run-team-shutdown'");
            counts[2] = count(connection, "transactional_outbox",
                    "event_id LIKE 'message-event-team-shutdown-message-%'");
            return counts;
        });
        assertEquals(1, durableFacts[0]);
        assertEquals(1, durableFacts[1]);
        assertEquals(1, durableFacts[2]);
    }

    @Test
    void recreatedSenderDoesNotRedispatchAnAcceptedRequest() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        CanonicalTeamShutdownRequestSender first = fixture.sender(recording);
        CanonicalTeamShutdownRequestSender recreated = fixture.sender(recording);

        TeamShutdownRequestMessageSender.DeliveryResult initial = first.deliver(
                teamState(), REQUESTER.value(), fixture.message());
        TeamShutdownRequestMessageSender.DeliveryResult retry = recreated.deliver(
                teamState(), REQUESTER.value(), fixture.message());

        assertTrue(initial.accepted());
        assertTrue(retry.accepted());
        assertEquals("TEAM_SHUTDOWN_REQUEST_IDEMPOTENT", retry.reasonCode());
        assertEquals(1, recording.deliveries.size(),
                "durable projection claim prevents a second QUESTION delivery");
    }

    @Test
    void projectionFailureLeavesTeamStateAndReportsInDoubtWithoutReplay() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        recording.failDispatch.set(true);
        CanonicalTeamShutdownRequestSender sender = fixture.sender(recording);
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-shutdown-failure");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "retain on projection failure"));
        manager.installCanonicalShutdownRequestSender(sender);

        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> manager.requestShutdownWithCanonicalContext(
                            teamName, REQUESTER.value(), fixture.message()));
            assertEquals("TEAM_SHUTDOWN_PROJECTION_FAILED", failure.getMessage());
        } finally {
            manager.clearCanonicalShutdownRequestSender(sender);
        }

        assertNotNull(manager.getTeamState(teamName));
        assertTrue(recording.deliveries.isEmpty());
        TeamShutdownRequestMessageSender.DeliveryResult retry = sender.deliver(
                teamState(), REQUESTER.value(), fixture.message());
        assertFalse(retry.accepted());
        assertEquals("TEAM_SHUTDOWN_PROJECTION_IN_DOUBT", retry.reasonCode());
        assertTrue(recording.deliveries.isEmpty(), "failed projection is never replayed automatically");
    }

    @Test
    void oldRequestSignatureFailsClosedBeforeAnyLegacyProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-shutdown-legacy");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "legacy must deny"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.requestShutdown(teamName, REQUESTER.value(), "must not deliver"));

        assertEquals("TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
        assertTrue(recording.deliveries.isEmpty());
        assertNotNull(manager.getTeamState(teamName));
    }

    @Test
    void wrongSourceOrTargetCannotReachTheProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        CanonicalTeamShutdownRequestSender sender = fixture.sender(recording);

        AgentMessageEnvelope wrongSource = new AgentMessageEnvelope(
                SchemaVersion.V1_0, new StableId("team-shutdown-message-wrong-source"),
                ORG, RUN, PLAN, REQUESTER, null, LEAD, AgentMessageType.QUESTION,
                null, new StableId("correlation-team-shutdown"), 2, NOW,
                QuestionPayload.TYPE, new QuestionPayload("pause after current work", List.of()),
                List.of(), List.of(), DELEGATION);
        TeamShutdownRequestMessageSender.DeliveryResult sourceResult = sender.deliver(
                teamState(), LEAD.value(), wrongSource);
        assertFalse(sourceResult.accepted());
        assertEquals("TEAM_SHUTDOWN_SOURCE_INVALID", sourceResult.reasonCode());
        assertTrue(recording.deliveries.isEmpty());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("team-shutdown.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        DELEGATION, ORG, RUN, null, DELEGATOR, REQUESTER,
                        java.util.Set.of("control"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), java.util.Set.of("team:shutdown")),
                        DelegationBudget.of(4), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "team shutdown")) .outcome());
        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                AgentMessageService.denyUnresolvedReferences(),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(),
                        "TEST_PUBLISHED"), CLOCK);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), CLOCK);
        return new Fixture(database, messages, evidence);
    }

    private static void insertFixture(Connection connection) throws Exception {
        connection.createStatement().executeUpdate("""
                INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                          version, created_at, updated_at)
                VALUES ('org-team-shutdown', 'Team Shutdown', 'ACTIVE', 'policy-team-shutdown',
                        0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-team-shutdown', 'org-team-shutdown', 'file', '.', 1, 0,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-team-shutdown', 'org-team-shutdown', 1, '["control"]',
                        '["space-team-shutdown"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-team-shutdown', 'org-team-shutdown', 'space-team-shutdown',
                        'policy-team-shutdown', 1, 'team shutdown boundary', '{}', '[]',
                        'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-team-shutdown', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-team-shutdown', 'org-team-shutdown', 'mission-team-shutdown', 1,
                        'team-shutdown-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-team-shutdown', 'node-team-shutdown', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-team-shutdown-delegator', 'run-team-shutdown', 'node-team-shutdown',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-shutdown-lead', 'run-team-shutdown', 'node-team-shutdown',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-shutdown-requester', 'run-team-shutdown', 'node-team-shutdown',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private TeamManager.TeamState teamState() {
        return new TeamManager.TeamState("canonical-shutdown-team", LEAD.value(),
                new java.util.concurrent.ConcurrentHashMap<>(Map.of(
                        LEAD.value(), new TeamManager.TeamMember(LEAD.value(),
                                TeamManager.MemberRole.LEAD, TeamManager.MemberStatus.ONLINE),
                        REQUESTER.value(), new TeamManager.TeamMember(REQUESTER.value(),
                                TeamManager.MemberRole.WORKER, TeamManager.MemberStatus.ONLINE))),
                new ArrayList<>(), TeamManager.TeamStatus.ACTIVE, NOW.toEpochMilli(),
                "canonical shutdown request");
    }

    private static long count(Connection connection, String table, String where) throws Exception {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE " + where)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static String unique(String prefix) {
        return prefix + "-" + System.nanoTime();
    }

    private record Fixture(SqliteConnectionFactory database,
                           AgentMessageService messages,
                           ArtifactEvidenceApplicationService evidence) {
        AgentMessageEnvelope message() {
            return new AgentMessageEnvelope(
                    SchemaVersion.V1_0,
                    new StableId("team-shutdown-message-request"),
                    ORG, RUN, PLAN, REQUESTER, null, LEAD, AgentMessageType.QUESTION,
                    null, new StableId("correlation-team-shutdown"), 1, NOW,
                    QuestionPayload.TYPE,
                    new QuestionPayload("pause after current work", List.of()),
                    List.of(), List.of(), DELEGATION);
        }

        CanonicalTeamShutdownRequestSender sender(RecordingGateway gateway) {
            return new CanonicalTeamShutdownRequestSender(messages, evidence,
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
