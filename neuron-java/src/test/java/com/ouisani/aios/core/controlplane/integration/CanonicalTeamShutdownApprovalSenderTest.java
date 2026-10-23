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
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamShutdownApprovalMessageSender;
import com.ouisani.aios.core.team.TeamShutdownRejectionMessageSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the exact legacy {@code TeamManager#approveShutdown}
 * sender.  All fixtures use temporary SQLite and an in-memory recording
 * compatibility gateway; no Agent, network or user data is started.
 */
class CanonicalTeamShutdownApprovalSenderTest {

    private static final Instant NOW = Instant.parse("2026-09-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-team-approval");
    private static final StableId SPACE = new StableId("space-team-approval");
    private static final StableId MISSION = new StableId("mission-team-approval");
    private static final StableId PLAN = new StableId("plan:mission-team-approval:v1");
    private static final StableId RUN = new StableId("run-team-approval");
    private static final StableId NODE = new StableId("node-team-approval");
    private static final StableId DELEGATOR = new StableId("agent-team-approval-delegator");
    private static final StableId LEAD = new StableId("team-approval-lead");
    private static final StableId REQUESTER = new StableId("team-approval-requester");
    private static final StableId REQUEST_DELEGATION = new StableId("delegation-team-approval-request");
    private static final StableId LEAD_DELEGATION = new StableId("delegation-team-approval-lead");
    private static final StableId REQUEST_MESSAGE = new StableId("team-approval-message-request");
    private static final StableId APPROVAL_MESSAGE = new StableId("team-approval-message-approval");
    private static final StableId REJECTION_MESSAGE = new StableId("team-approval-message-rejection");
    private static final StableId CORRELATION = new StableId("correlation-team-approval");

    @TempDir
    Path tempDir;

    @Test
    void approvalPersistsCanonicalAnswerEvidenceThenTerminatesTeam() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-approval-success");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "approve shutdown safely"));
        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());
        CanonicalTeamShutdownApprovalSender sender = fixture.approvalSender(gateway);
        manager.installCanonicalShutdownApprovalSender(sender);

        try {
            manager.approveShutdownWithCanonicalContext(teamName, LEAD.value(),
                    REQUEST_MESSAGE, fixture.approval());
        } finally {
            manager.clearCanonicalShutdownApprovalSender(sender);
        }

        assertNull(manager.getTeamState(teamName));
        assertEquals(4, gateway.deliveries.size(),
                "request, approval and two canonical termination projections");
        assertEquals(MailMessage.MessageType.REPLY, gateway.deliveries.get(1).getType());
        assertEquals(MailMessage.MessageType.POISON_PILL, gateway.deliveries.get(2).getType());
        assertEquals(MailMessage.MessageType.POISON_PILL, gateway.deliveries.get(3).getType());

        AgentMessageRepository.StoredMessage approval = fixture.messages
                .find(APPROVAL_MESSAGE).orElseThrow();
        assertEquals(fixture.approval(), approval.message());
        assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED,
                approval.deliveryStatus());
        assertTrue(fixture.messages.findAudit(APPROVAL_MESSAGE).stream().anyMatch(audit ->
                "TEAM_SHUTDOWN_APPROVAL_ACCEPTED".equals(audit.reasonCode())));

        EvidenceRecord evidence = fixture.evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> "TEAM_SHUTDOWN_APPROVAL".equals(value.kind()))
                .findFirst().orElseThrow();
        assertEquals(APPROVAL_MESSAGE, evidence.agentMessageId());
        assertEquals(LEAD_DELEGATION, evidence.delegationId());
        assertTrue(fixture.evidence.agentMessageExists(ORG, RUN, APPROVAL_MESSAGE));
        assertEquals(REQUEST_MESSAGE, fixture.messages.find(APPROVAL_MESSAGE).orElseThrow()
                .message().causationId());
    }

    @Test
    void duplicateApprovalAndTerminationAreDurablyIdempotent() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalTeamShutdownApprovalSender sender = fixture.approvalSender(gateway);
        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());

        TeamShutdownApprovalMessageSender.DeliveryResult first = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.approval());
        TeamShutdownApprovalMessageSender.DeliveryResult repeated = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.approval());

        assertTrue(first.accepted());
        assertTrue(repeated.accepted());
        assertEquals("TEAM_SHUTDOWN_APPROVAL_IDEMPOTENT", repeated.reasonCode());
        assertEquals(4, gateway.deliveries.size(),
                "recreated approval cannot redispatch the reply or poison pills");
    }

    @Test
    void missingRequestWrongCausationAndWrongApproverCannotTerminate() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalTeamShutdownApprovalSender sender = fixture.approvalSender(gateway);

        TeamShutdownApprovalMessageSender.DeliveryResult missing = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.approval());
        assertFalse(missing.accepted());
        assertEquals("TEAM_SHUTDOWN_REQUEST_NOT_PERSISTED", missing.reasonCode());

        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());
        AgentMessageEnvelope wrongCausation = answer(new StableId("other-request"));
        TeamShutdownApprovalMessageSender.DeliveryResult causation = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, wrongCausation);
        assertFalse(causation.accepted());
        assertEquals("TEAM_SHUTDOWN_APPROVAL_CAUSATION_INVALID", causation.reasonCode());

        AgentMessageEnvelope wrongApprover = new AgentMessageEnvelope(
                SchemaVersion.V1_0, new StableId("team-approval-message-wrong-lead"),
                ORG, RUN, PLAN, REQUESTER, null, REQUESTER, AgentMessageType.ANSWER,
                REQUEST_MESSAGE, CORRELATION, 2, NOW, AnswerPayload.TYPE,
                new AnswerPayload("ALLOW_ONCE", List.of(), List.of()),
                List.of(), List.of(), REQUEST_DELEGATION);
        TeamShutdownApprovalMessageSender.DeliveryResult source = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, wrongApprover);
        assertFalse(source.accepted());
        assertEquals("TEAM_SHUTDOWN_APPROVER_SOURCE_INVALID", source.reasonCode());
        assertEquals(1, gateway.deliveries.size(), "only the original request was projected");
    }

    @Test
    void projectionFailureIsInDoubtAndDoesNotRemoveOrReplayTeam() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalTeamShutdownApprovalSender sender = fixture.approvalSender(gateway);
        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());
        gateway.failDispatch.set(true);

        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-approval-failure");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "retain on approval projection failure"));
        manager.installCanonicalShutdownApprovalSender(sender);
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> manager.approveShutdownWithCanonicalContext(teamName, LEAD.value(),
                            REQUEST_MESSAGE, fixture.approval()));
            assertEquals("TEAM_SHUTDOWN_APPROVAL_PROJECTION_FAILED", failure.getMessage());
        } finally {
            manager.clearCanonicalShutdownApprovalSender(sender);
        }

        assertNotNull(manager.getTeamState(teamName));
        assertEquals(1, gateway.deliveries.size(), "approval was never projected or terminated");
        TeamShutdownApprovalMessageSender.DeliveryResult retry = sender.approve(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.approval());
        assertFalse(retry.accepted());
        assertEquals("TEAM_SHUTDOWN_APPROVAL_PROJECTION_IN_DOUBT", retry.reasonCode());
        assertEquals(1, gateway.deliveries.size(), "failed projection is never replayed automatically");
    }

    @Test
    void oldApprovalSignatureFailsClosedBeforeAnySideEffect() {
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-approval-legacy");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "legacy approval must deny"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.approveShutdown(teamName, LEAD.value()));

        assertEquals("TEAM_SHUTDOWN_APPROVAL_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
        assertNotNull(manager.getTeamState(teamName));
    }

    @Test
    void canonicalRejectionPersistsAnswerEvidenceAndDoesNotTerminateTeam() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-rejection-success");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "reject shutdown safely"));
        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());
        CanonicalTeamShutdownRejectionSender sender = fixture.rejectionSender(gateway);
        manager.installCanonicalShutdownRejectionSender(sender);
        try {
            manager.rejectShutdownWithCanonicalContext(teamName, LEAD.value(),
                    REQUEST_MESSAGE, fixture.rejection());
        } finally {
            manager.clearCanonicalShutdownRejectionSender(sender);
        }

        assertNotNull(manager.getTeamState(teamName), "a rejection keeps the team active");
        assertEquals(2, gateway.deliveries.size());
        assertEquals(MailMessage.MessageType.REPLY, gateway.deliveries.get(1).getType());
        assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED,
                fixture.messages.find(REJECTION_MESSAGE).orElseThrow().deliveryStatus());
        assertTrue(fixture.messages.findAudit(REJECTION_MESSAGE).stream().anyMatch(audit ->
                "TEAM_SHUTDOWN_REJECTION_ACCEPTED".equals(audit.reasonCode())));
        EvidenceRecord evidence = fixture.evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> "TEAM_SHUTDOWN_REJECTION".equals(value.kind()))
                .findFirst().orElseThrow();
        assertEquals(REJECTION_MESSAGE, evidence.agentMessageId());
        assertEquals(LEAD_DELEGATION, evidence.delegationId());
    }

    @Test
    void duplicateRejectionDoesNotProjectASecondReply() {
        Fixture fixture = fixture();
        RecordingGateway gateway = new RecordingGateway();
        CanonicalTeamShutdownRejectionSender sender = fixture.rejectionSender(gateway);
        assertTrue(fixture.requestSender(gateway).deliver(teamState(), REQUESTER.value(),
                fixture.request()).accepted());

        TeamShutdownRejectionMessageSender.DeliveryResult first = sender.reject(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.rejection());
        TeamShutdownRejectionMessageSender.DeliveryResult repeated = sender.reject(
                teamState(), LEAD.value(), REQUEST_MESSAGE, fixture.rejection());

        assertTrue(first.accepted());
        assertTrue(repeated.accepted());
        assertEquals("TEAM_SHUTDOWN_REJECTION_IDEMPOTENT", repeated.reasonCode());
        assertEquals(2, gateway.deliveries.size());
    }

    @Test
    void oldRejectionSignatureFailsClosedBeforeAnySideEffect() {
        TeamManager manager = TeamManager.instance();
        String teamName = unique("team-rejection-legacy");
        manager.createTeam(new TeamManager.TeamSpec(teamName, LEAD.value(),
                List.of(REQUESTER.value()), "legacy rejection must deny"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.rejectShutdown(teamName, LEAD.value(), "must not deliver"));

        assertEquals("TEAM_SHUTDOWN_REJECTION_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
        assertNotNull(manager.getTeamState(teamName));
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("team-shutdown-approval.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        REQUEST_DELEGATION, ORG, RUN, null, DELEGATOR, REQUESTER,
                        java.util.Set.of("control"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), java.util.Set.of("team:shutdown")),
                        DelegationBudget.of(4), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "team shutdown request")).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        LEAD_DELEGATION, ORG, RUN, null, DELEGATOR, LEAD,
                        java.util.Set.of("control"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), java.util.Set.of("team:shutdown")),
                        DelegationBudget.of(8), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "team shutdown approval")).outcome());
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
                VALUES ('org-team-approval', 'Team Approval', 'ACTIVE', 'policy-team-approval',
                        0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-team-approval', 'org-team-approval', 'file', '.', 1, 0,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-team-approval', 'org-team-approval', 1, '["control"]',
                        '["space-team-approval"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-team-approval', 'org-team-approval', 'space-team-approval',
                        'policy-team-approval', 1, 'team shutdown approval', '{}', '[]',
                        'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-team-approval', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-team-approval', 'org-team-approval', 'mission-team-approval', 1,
                        'team-approval-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-team-approval', 'node-team-approval', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-team-approval-delegator', 'run-team-approval', 'node-team-approval',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-approval-lead', 'run-team-approval', 'node-team-approval',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('team-approval-requester', 'run-team-approval', 'node-team-approval',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private TeamManager.TeamState teamState() {
        return new TeamManager.TeamState("canonical-approval-team", LEAD.value(),
                new java.util.concurrent.ConcurrentHashMap<>(Map.of(
                        LEAD.value(), new TeamManager.TeamMember(LEAD.value(),
                                TeamManager.MemberRole.LEAD, TeamManager.MemberStatus.ONLINE),
                        REQUESTER.value(), new TeamManager.TeamMember(REQUESTER.value(),
                                TeamManager.MemberRole.WORKER, TeamManager.MemberStatus.ONLINE))),
                new ArrayList<>(), TeamManager.TeamStatus.ACTIVE, NOW.toEpochMilli(),
                "canonical shutdown approval");
    }

    private static AgentMessageEnvelope answer(StableId causationId) {
        return answer(APPROVAL_MESSAGE, causationId, "ALLOW_ONCE");
    }

    private static AgentMessageEnvelope answer(StableId messageId,
                                               StableId causationId,
                                               String response) {
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0, messageId, ORG, RUN, PLAN, LEAD,
                null, REQUESTER, AgentMessageType.ANSWER, causationId, CORRELATION,
                1, NOW, AnswerPayload.TYPE,
                new AnswerPayload(response, List.of(), List.of()),
                List.of(), List.of(), LEAD_DELEGATION);
    }

    private static String unique(String prefix) {
        return prefix + "-" + System.nanoTime();
    }

    private record Fixture(SqliteConnectionFactory database,
                           AgentMessageService messages,
                           ArtifactEvidenceApplicationService evidence,
                           DelegationLeaseService delegations) {
        AgentMessageEnvelope request() {
            return new AgentMessageEnvelope(
                    SchemaVersion.V1_0, REQUEST_MESSAGE, ORG, RUN, PLAN, REQUESTER,
                    null, LEAD, AgentMessageType.QUESTION, null, CORRELATION, 1, NOW,
                    QuestionPayload.TYPE,
                    new QuestionPayload("pause after current work", List.of()),
                    List.of(), List.of(), REQUEST_DELEGATION);
        }

        AgentMessageEnvelope approval() {
            return answer(REQUEST_MESSAGE);
        }

        AgentMessageEnvelope rejection() {
            return answer(REJECTION_MESSAGE, REQUEST_MESSAGE, "DENY");
        }

        CanonicalTeamShutdownRequestSender requestSender(RecordingGateway gateway) {
            return new CanonicalTeamShutdownRequestSender(messages, evidence,
                    new CanonicalTeamRegistryMessageGateway(gateway), CLOCK);
        }

        CanonicalTeamShutdownApprovalSender approvalSender(RecordingGateway gateway) {
            CanonicalTeamRegistryMessageGateway legacy = new CanonicalTeamRegistryMessageGateway(gateway);
            CanonicalTeamTerminationSender termination = new CanonicalTeamTerminationSender(
                    messages, evidence, legacy, CLOCK);
            return new CanonicalTeamShutdownApprovalSender(messages, evidence, legacy,
                    termination, CLOCK);
        }

        CanonicalTeamShutdownRejectionSender rejectionSender(RecordingGateway gateway) {
            return new CanonicalTeamShutdownRejectionSender(messages, evidence,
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

        @Override
        public boolean retireAfterCanonicalTermination(String agentId) {
            return true;
        }
    }
}
