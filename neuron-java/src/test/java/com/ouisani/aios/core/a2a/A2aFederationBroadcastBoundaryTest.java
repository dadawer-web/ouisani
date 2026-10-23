package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.ProcessPriority;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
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
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.StructuredA2aMessageIngress;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TeamRegistry;
import com.ouisani.aios.user.sdk.AbstractAgent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the former A2aFederation broadcast leaf.
 *
 * <p>The raw transport form is denied even when the old compatibility flag is
 * enabled.  A canonical broadcast is a structured AgentMessage, so its
 * durable message/timeline/outbox and Evidence reference are created before
 * the one-way legacy mailbox projection.  It is not a Tool Action; the test
 * therefore verifies that no synthetic Action Ledger row is created.</p>
 */
class A2aFederationBroadcastBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-09-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-a2a-broadcast");
    private static final StableId SPACE = new StableId("space-a2a-broadcast");
    private static final StableId MISSION = new StableId("mission-a2a-broadcast");
    private static final StableId PLAN = new StableId("plan:mission-a2a-broadcast:v1");
    private static final StableId RUN = new StableId("run-a2a-broadcast");
    private static final StableId NODE = new StableId("node-a2a-broadcast");
    private static final StableId SOURCE = new StableId("agent-a2a-broadcast-source");
    private static final StableId TARGET = new StableId("agent-a2a-broadcast-target");
    private static final StableId DELEGATION = new StableId("delegation-a2a-broadcast");
    private static final StableId MESSAGE = new StableId("message-a2a-broadcast");
    private static final String REMOTE_NODE = "node-a2a-broadcast-remote";
    private static final String TRUST_ANCHOR = "test:a2a:broadcast";
    private static final String TRUST_SECRET = "broadcast-boundary-test-secret";

    private final A2aFederation federation = A2aFederation.getInstance();
    private String previousNode;
    private boolean previousCompatibility;
    private String registeredTarget;
    private String registeredRemote;

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        federation.configureStructuredMessageIngress(null);
        federation.configureLegacyA2aCompatibility(previousCompatibility);
        if (registeredRemote != null) federation.deregisterRemoteNode(registeredRemote);
        federation.clearRemoteBoundary(null);
        if (previousNode != null) federation.setLocalNodeId(previousNode);
        if (registeredTarget != null) {
            TeamRegistry.getInstance().retireAfterCanonicalTermination(registeredTarget);
        }
    }

    @Test
    void canonicalBroadcastUsesMessageEvidenceAndNeverInventsActionLedgerFacts() {
        previousNode = federation.getLocalNodeId();
        previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        federation.setLocalNodeId("node-a2a-broadcast-local");
        federation.configureLegacyA2aCompatibility(true);

        SqliteConnectionFactory database = database();
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        DELEGATION, ORG, RUN, null, TARGET, SOURCE,
                        java.util.Set.of("read"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), java.util.Set.of("path:reports")),
                        DelegationBudget.of(2), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "broadcast evidence")).outcome());

        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                AgentMessageService.denyUnresolvedReferences(),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(),
                        "TEST_PUBLISHED"), CLOCK);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), CLOCK);
        federation.configureStructuredMessageIngress(new StructuredA2aMessageIngress(messages, evidence));

        AbstractAgent target = targetAgent(TARGET.value());
        registeredTarget = TARGET.value();
        TeamRegistry.getInstance().register(target);
        AgentMessageEnvelope envelope = envelope();
        A2aMessage broadcast = new A2aMessage(
                MESSAGE.value(), A2aProtocol.MessageType.BROADCAST,
                "node-a2a-broadcast-source", SOURCE.value(),
                "node-a2a-broadcast-local", TARGET.value(),
                AgentMessageCodec.encode(envelope), null, NOW.toEpochMilli(),
                A2aProtocol.PROTOCOL_VERSION, MESSAGE.value(), RUN.value());

        federation.handleIncomingMessage(broadcast);
        federation.handleIncomingMessage(broadcast);

        MailMessage projected = target.getMailbox().checkNext();
        assertEquals(MailMessage.MessageType.STATUS_UPDATE, projected.getType());
        assertEquals(envelope, AgentMessageCodec.decode(projected.getPayloadAsString()));
        assertNull(target.getMailbox().checkNext(), "duplicate broadcast must not project twice");

        AgentMessageRepository.StoredMessage stored = messages.find(MESSAGE).orElseThrow();
        assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED, stored.deliveryStatus());
        List<EvidenceRecord> lineage = evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> MESSAGE.equals(value.agentMessageId()))
                .toList();
        assertEquals(1, lineage.size(), "message evidence is deterministic and idempotent");
        assertEquals(EvidenceStatus.VERIFIED, lineage.getFirst().status());
        assertEquals(DELEGATION, lineage.getFirst().delegationId());
        assertEquals(MESSAGE, lineage.getFirst().agentMessageId());
        assertEquals(lineage,
                evidence.evidenceRepository().findByAgentMessage(ORG, RUN, MESSAGE));

        ActionLedgerRepository actions = new ActionLedgerRepository(database, false);
        assertTrue(actions.findAll(ORG, RUN).isEmpty(),
                "message delivery must not fabricate an Action Ledger claim");
    }

    @Test
    void canonicalBroadcastWithMissingRunContextIsNotProjectedOrRecordedAsAction() {
        previousNode = federation.getLocalNodeId();
        previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        federation.setLocalNodeId("node-a2a-broadcast-local");
        federation.configureLegacyA2aCompatibility(true);

        String targetId = "a2a-broadcast-unscoped-" + System.nanoTime();
        AbstractAgent target = targetAgent(targetId);
        registeredTarget = targetId;
        TeamRegistry.getInstance().register(target);

        federation.handleIncomingMessage(new A2aMessage(
                "a2a-broadcast-unscoped-message", A2aProtocol.MessageType.BROADCAST,
                "node-remote", "remote-agent", "node-a2a-broadcast-local", null,
                "unscoped broadcast", null, NOW.toEpochMilli()));

        assertTrue(target.getMailbox().isEmpty());
        assertTrue(federation.isLegacyA2aCompatibilityEnabled(),
                "the negative assertion must run with the legacy flag enabled");
    }

    @Test
    void authenticatedRemoteBroadcastUsesDurableEventLedgerBeforeProjection() {
        previousNode = federation.getLocalNodeId();
        previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        federation.setLocalNodeId("node-a2a-broadcast-local");
        federation.configureLegacyA2aCompatibility(false);

        SqliteConnectionFactory database = database();
        DelegationLeaseService delegations = new DelegationLeaseService(database, CLOCK);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        DELEGATION, ORG, RUN, null, TARGET, SOURCE,
                        java.util.Set.of("read"), new DelegationResourceScope(
                                new ResourceSpaceRef(SPACE), java.util.Set.of("path:reports")),
                        DelegationBudget.of(2), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "remote broadcast event ledger")).outcome());

        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                AgentMessageService.denyUnresolvedReferences(),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(),
                        "TEST_PUBLISHED"), CLOCK);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), CLOCK);
        federation.configureStructuredMessageIngress(new StructuredA2aMessageIngress(messages, evidence));

        SqliteA2aRemoteBoundaryRepository eventLedger =
                new SqliteA2aRemoteBoundaryRepository(database);
        federation.configureRemoteBoundary(eventLedger, ref -> TRUST_ANCHOR.equals(ref)
                ? TRUST_SECRET : null);
        registeredRemote = REMOTE_NODE;
        assertEquals(A2aFederation.RegistrationStatus.ACCEPTED,
                federation.registerRemoteNode(new A2aNodeDescriptor(
                        REMOTE_NODE, "http://127.0.0.1:1", TRUST_ANCHOR)).status());

        AbstractAgent target = targetAgent(TARGET.value());
        registeredTarget = TARGET.value();
        TeamRegistry.getInstance().register(target);

        A2aMessage broadcast = new A2aMessage(
                MESSAGE.value(), A2aProtocol.MessageType.BROADCAST,
                REMOTE_NODE, SOURCE.value(), federation.getLocalNodeId(), TARGET.value(),
                AgentMessageCodec.encode(envelope()), null, NOW.toEpochMilli(),
                A2aProtocol.PROTOCOL_VERSION, MESSAGE.value(), RUN.value());
        String signature = A2aTrustAnchorSigner.sign(broadcast, TRUST_SECRET);

        A2aFederation.RemoteIngressResult first =
                federation.handleIncomingRemoteMessage(broadcast, signature);
        A2aFederation.RemoteIngressResult duplicate =
                federation.handleIncomingRemoteMessage(broadcast, signature);

        assertEquals(A2aFederation.Status.ACCEPTED, first.status());
        assertEquals(A2aFederation.Status.DUPLICATE, duplicate.status());
        assertEquals(SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED,
                eventLedger.findEvent(MESSAGE.value()).orElseThrow().state());
        assertNotNull(target.getMailbox().checkNext());
        assertNull(target.getMailbox().checkNext(), "event duplicate must not project twice");
        assertEquals(1, evidence.findEvidenceForRun(ORG, RUN).stream()
                .filter(value -> MESSAGE.equals(value.agentMessageId())).count());
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("a2a-broadcast.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        return database;
    }

    private static void insertFixture(Connection connection) throws Exception {
        connection.createStatement().executeUpdate("""
                INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                          version, created_at, updated_at)
                VALUES ('org-a2a-broadcast', 'A2A Broadcast', 'ACTIVE', 'policy-a2a-broadcast',
                        0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-a2a-broadcast', 'org-a2a-broadcast', 'file', '.', 1, 0,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-a2a-broadcast', 'org-a2a-broadcast', 1, '["read"]',
                        '["space-a2a-broadcast"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-a2a-broadcast', 'org-a2a-broadcast', 'space-a2a-broadcast',
                        'policy-a2a-broadcast', 1, 'broadcast boundary test', '{}', '[]',
                        'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-a2a-broadcast', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-a2a-broadcast', 'org-a2a-broadcast', 'mission-a2a-broadcast', 1,
                        'a2a-broadcast-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-a2a-broadcast', 'node-a2a-broadcast', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-a2a-broadcast-source', 'run-a2a-broadcast', 'node-a2a-broadcast',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('agent-a2a-broadcast-target', 'run-a2a-broadcast', 'node-a2a-broadcast',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private static AgentMessageEnvelope envelope() {
        return new AgentMessageEnvelope(
                SchemaVersion.V1_0, MESSAGE, ORG, RUN, PLAN, SOURCE, null, TARGET,
                AgentMessageType.CONTROL, null, new StableId("correlation-a2a-broadcast"), 1,
                NOW, ControlPayload.TYPE, new ControlPayload("BROADCAST", "test boundary"),
                List.of(), List.of(), DELEGATION);
    }

    private static AbstractAgent targetAgent(String id) {
        return new AbstractAgent(id, ProcessPriority.NORMAL, 1) {
            @Override
            protected void onStart() {
            }

            @Override
            protected void onMessage(String msg) {
            }
        };
    }
}
