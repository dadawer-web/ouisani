package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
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
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamTerminationMessageSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the exact legacy {@code TeamManager#deleteTeam} sender.
 * The test uses a temporary SQLite fact source and a recording legacy gateway;
 * it never starts an Agent and never accesses a network or real user data.
 */
class CanonicalTeamTerminationSenderTest {

    private static final Instant NOW = Instant.parse("2026-09-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-team-termination");
    private static final StableId SPACE = new StableId("space-team-termination");
    private static final StableId MISSION = new StableId("mission-team-termination");
    private static final StableId PLAN = new StableId("plan:mission-team-termination:v1");
    private static final StableId RUN = new StableId("run-team-termination");
    private static final StableId NODE = new StableId("node-team-termination");
    private static final StableId DELEGATOR = new StableId("agent-team-termination-delegator");
    private static final StableId LEAD = new StableId("team-termination-lead");
    private static final StableId WORKER_ONE = new StableId("team-termination-worker-one");
    private static final StableId WORKER_TWO = new StableId("team-termination-worker-two");
    private static final StableId DELEGATION = new StableId("delegation-team-termination");

    @TempDir
    Path tempDir;

    @Test
    void canonicalDeleteWritesTimelineAndEvidenceBeforeOneWayMailboxProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        CanonicalTeamTerminationSender sender = fixture.sender(recording);
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-delete-canonical");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(WORKER_ONE.value(), WORKER_TWO.value()), "terminate safely"));
        manager.installCanonicalTerminationSender(sender);

        try {
            manager.deleteTeamWithCanonicalContext(teamName, LEAD.value(), fixture.context());
        } finally {
            manager.clearCanonicalTerminationSender(sender);
        }

        assertTrue(manager.getTeamState(teamName) == null,
                "team state is removed only after all canonical deliveries are accepted");
        assertEquals(3, recording.deliveries.size());
        assertEquals(3, recording.retirements.get());
        assertEquals(Set.of(LEAD.value(), WORKER_ONE.value(), WORKER_TWO.value()),
                recording.deliveries.stream().map(MailMessage::getReceiverId).collect(java.util.stream.Collectors.toSet()));
        assertTrue(recording.deliveries.stream().allMatch(message ->
                message.getType() == MailMessage.MessageType.POISON_PILL));

        for (AgentMessageEnvelope message : fixture.context().messages().values()) {
            AgentMessageRepository.StoredMessage stored = fixture.messages.find(message.messageId())
                    .orElseThrow();
            assertEquals(message, stored.message());
            assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED, stored.deliveryStatus());
            assertTrue(fixture.messages.findAudit(message.messageId()).stream()
                    .anyMatch(audit -> "TEAM_POISON_PILL_CLAIMED".equals(audit.reasonCode())));
            assertTrue(fixture.messages.findAudit(message.messageId()).stream()
                    .anyMatch(audit -> "TEAM_POISON_PILL_ACCEPTED".equals(audit.reasonCode())));
            EvidenceRecord evidence = fixture.evidence.findEvidence(ORG,
                    new StableId("team-termination-evidence-" + message.messageId().value()))
                    .orElseThrow();
            assertEquals(message.messageId(), evidence.agentMessageId());
            assertEquals(message.delegationId(), evidence.delegationId());
            assertTrue(fixture.evidence.agentMessageExists(ORG, RUN, message.messageId()));
        }

        long[] durableFacts = SqliteTransaction.execute(fixture.database, connection -> {
            long[] counts = new long[3];
            counts[0] = count(connection, "agent_messages", "run_id = 'run-team-termination'");
            counts[1] = count(connection, "timeline_events", "run_id = 'run-team-termination'");
            counts[2] = count(connection, "transactional_outbox",
                    "event_id LIKE 'message-event-team-termination-message-%'");
            return counts;
        });
        assertArrayEquals(new long[]{3, 3, 3}, durableFacts,
                "each control is in the durable message/event ledger before projection");
    }

    @Test
    void recreatedSenderDoesNotRedispatchAnAcceptedProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        CanonicalTeamTerminationSender first = fixture.sender(recording);
        CanonicalTeamTerminationSender recreated = fixture.sender(recording);

        TeamTerminationMessageSender.DeliveryResult initial = first.deliver(
                teamState(), LEAD.value(), fixture.context());
        TeamTerminationMessageSender.DeliveryResult retry = recreated.deliver(
                teamState(), LEAD.value(), fixture.context());

        assertTrue(initial.accepted());
        assertTrue(retry.accepted());
        assertEquals(3, initial.acceptedCount());
        assertEquals(3, retry.acceptedCount());
        assertEquals(3, recording.deliveries.size(),
                "the durable projection claim prevents a second mailbox delivery");
        assertEquals(3, recording.retirements.get(),
                "recreated sender must not retire an Agent twice");
    }

    @Test
    void projectionFailureLeavesTeamStateAndReportsPartialWithoutReplay() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        recording.failRetirement.set(true);
        CanonicalTeamTerminationSender sender = fixture.sender(recording);
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-delete-failure");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(WORKER_ONE.value(), WORKER_TWO.value()), "retain on failure"));
        manager.installCanonicalTerminationSender(sender);

        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> manager.deleteTeamWithCanonicalContext(teamName, LEAD.value(), fixture.context()));
            assertEquals("LEGACY_RETIRE_FAILED", failure.getMessage());
        } finally {
            manager.clearCanonicalTerminationSender(sender);
        }

        assertNotNull(manager.getTeamState(teamName),
                "a partial/in-doubt projection cannot remove the team state");
        assertEquals(1, recording.deliveries.size(),
                "the first failure is not hidden by a second legacy delivery");
    }

    @Test
    void oldDeleteSignatureFailsClosedBeforeAnyLegacyProjection() {
        Fixture fixture = fixture();
        RecordingGateway recording = new RecordingGateway();
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-delete-legacy");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(WORKER_ONE.value()), "legacy must deny"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.deleteTeam(teamName, LEAD.value()));

        assertEquals("TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
        assertTrue(recording.deliveries.isEmpty());
        assertNotNull(manager.getTeamState(teamName));
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("team-termination.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        DELEGATION, ORG, RUN, null, DELEGATOR, LEAD,
                        Set.of("control"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), Set.of("team:terminate")),
                        DelegationBudget.of(4), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "team termination")).outcome());
        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                AgentMessageService.denyUnresolvedReferences(),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(),
                        "TEST_PUBLISHED"), CLOCK);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), CLOCK);
        return new Fixture(database, messages, evidence, delegations);
    }

    private static void insertFixture(Connection connection) throws Exception {
        connection.createStatement().executeUpdate("""
                INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                          version, created_at, updated_at)
                VALUES ('org-team-termination', 'Team Termination', 'ACTIVE', 'policy-team-termination',
                        0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-team-termination', 'org-team-termination', 'file', '.', 1, 0,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-team-termination', 'org-team-termination', 1, '["control"]',
                        '["space-team-termination"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-team-termination', 'org-team-termination', 'space-team-termination',
                        'policy-team-termination', 1, 'team termination boundary', '{}', '[]',
                        'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-team-termination', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-team-termination', 'org-team-termination', 'mission-team-termination', 1,
                        'team-termination-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-team-termination', 'node-team-termination', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-team-termination-delegator', 'run-team-termination', 'node-team-termination',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-termination-lead', 'run-team-termination', 'node-team-termination',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-termination-worker-one', 'run-team-termination', 'node-team-termination',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-termination-worker-two', 'run-team-termination', 'node-team-termination',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private TeamManager.TeamState teamState() {
        return new TeamManager.TeamState("canonical-team", LEAD.value(),
                new java.util.concurrent.ConcurrentHashMap<>(Map.of(
                        LEAD.value(), new TeamManager.TeamMember(LEAD.value(),
                                TeamManager.MemberRole.LEAD, TeamManager.MemberStatus.ONLINE),
                        WORKER_ONE.value(), new TeamManager.TeamMember(WORKER_ONE.value(),
                                TeamManager.MemberRole.WORKER, TeamManager.MemberStatus.ONLINE),
                        WORKER_TWO.value(), new TeamManager.TeamMember(WORKER_TWO.value(),
                                TeamManager.MemberRole.WORKER, TeamManager.MemberStatus.ONLINE))),
                new ArrayList<>(), TeamManager.TeamStatus.ACTIVE, NOW.toEpochMilli(),
                "canonical termination");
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

    private static void assertArrayEquals(long[] expected, long[] actual, String message) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual, message);
    }

    private record Fixture(SqliteConnectionFactory database,
                           AgentMessageService messages,
                           ArtifactEvidenceApplicationService evidence,
                           DelegationLeaseService delegations) {
        TeamTerminationMessageSender.CanonicalTerminationContext context() {
            LinkedHashMap<String, AgentMessageEnvelope> messages = new LinkedHashMap<>();
            messages.put(LEAD.value(), control(LEAD, 1));
            messages.put(WORKER_ONE.value(), control(WORKER_ONE, 2));
            messages.put(WORKER_TWO.value(), control(WORKER_TWO, 3));
            return new TeamTerminationMessageSender.CanonicalTerminationContext(messages);
        }

        CanonicalTeamTerminationSender sender(RecordingGateway gateway) {
            return new CanonicalTeamTerminationSender(messages, evidence,
                    new CanonicalTeamRegistryMessageGateway(gateway), CLOCK);
        }

        private static AgentMessageEnvelope control(StableId target, long sequence) {
            return new AgentMessageEnvelope(
                    SchemaVersion.V1_0,
                    new StableId("team-termination-message-" + target.value()),
                    ORG, RUN, PLAN, LEAD, null, target, AgentMessageType.CONTROL,
                    null, new StableId("correlation-team-termination"), sequence, NOW,
                    ControlPayload.TYPE,
                    new ControlPayload(ControlPayload.POISON_PILL, "TEAM_DISBANDED"),
                    List.of(), List.of(), DELEGATION);
        }
    }

    private static final class RecordingGateway
            implements CanonicalTeamRegistryMessageGateway.LegacyDispatcher {
        private final List<MailMessage> deliveries = new ArrayList<>();
        private final AtomicInteger retirements = new AtomicInteger();
        private final AtomicBoolean failRetirement = new AtomicBoolean();

        @Override
        public boolean isOnline(String agentId) {
            return true;
        }

        @Override
        public void dispatch(MailMessage message) {
            deliveries.add(message);
        }

        @Override
        public boolean retireAfterCanonicalTermination(String agentId) {
            retirements.incrementAndGet();
            return !failRetirement.get();
        }
    }
}
