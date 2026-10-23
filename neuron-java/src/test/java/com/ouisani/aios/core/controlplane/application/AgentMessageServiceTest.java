package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.CanonicalTeamRegistryMessageGateway;
import com.ouisani.aios.core.controlplane.integration.WorkflowControlMessageSender;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** P2-03 structured message, scope, idempotency and restart evidence. */
class AgentMessageServiceTest {

    private static final StableId ORG = new StableId("org-p2-03");
    private static final StableId ROLE = new StableId("role-p2-03");
    private static final StableId PROFILE = new StableId("profile-p2-03");
    private static final StableId EXECUTOR = new StableId("executor-p2-03");
    private static final StableId CAPABILITY = new StableId("cap-p2-03");
    private static final StableId SPACE = new StableId("space-p2-03");
    private static final StableId POLICY = new StableId("policy-p2-03");
    private static final StableId BINDING = new StableId("binding-p2-03");
    private static final StableId MISSION = new StableId("mission-p2-03");
    private static final StableId NODE = new StableId("node-p2-03");
    private static final StableId PARENT_AGENT = new StableId("agent-p2-03-parent");
    private static final StableId CHILD_AGENT = new StableId("agent-p2-03-child");
    private static final Instant START = Instant.parse("2026-03-03T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void validHandoffRoundTripsAndPersistsTimelineOutboxAndDelivery() throws Exception {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        RecordingMessagePublisher publisher = new RecordingMessagePublisher();
        AgentMessageService service = service(fixture, leases, publisher);
        AgentMessageEnvelope message = handoff("message-p2-03-valid", 1, START.plusSeconds(300));

        AgentMessageService.SendResult sent = service.send(message, "control-plane-api");

        assertEquals(AgentMessageService.Outcome.SENT, sent.outcome(), sent.reasonCode());
        assertEquals(List.of(message), publisher.messages);
        AgentMessageRepository.StoredMessage stored = service.find(message.messageId()).orElseThrow();
        assertEquals(message, stored.message());
        assertEquals(AgentMessageRepository.DeliveryStatus.PUBLISHED, stored.deliveryStatus());
        assertEquals(1, service.findByRun(ORG, fixture.run.runId()).size());
        assertTrue(service.findAudit(message.messageId()).stream()
                .anyMatch(audit -> audit.outcome().equals("ACCEPTED")));
        assertTrue(service.findAudit(message.messageId()).stream()
                .anyMatch(audit -> audit.outcome().equals("ACCEPTED")
                        && audit.source().equals("control-plane-api")));

        long[] counts = SqliteTransaction.execute(fixture.database, connection -> {
            long[] result = new long[3];
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT COUNT(*) FROM agent_messages WHERE message_id = ?")) {
                query.setString(1, message.messageId().value());
                try (var rows = query.executeQuery()) { rows.next(); result[0] = rows.getLong(1); }
            }
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT COUNT(*) FROM timeline_events WHERE event_id = ?")) {
                query.setString(1, "message-event-" + message.messageId().value());
                try (var rows = query.executeQuery()) { rows.next(); result[1] = rows.getLong(1); }
            }
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT COUNT(*) FROM transactional_outbox WHERE event_id = ?")) {
                query.setString(1, "message-event-" + message.messageId().value());
                try (var rows = query.executeQuery()) { rows.next(); result[2] = rows.getLong(1); }
            }
            return result;
        });
        assertArrayEquals(new long[]{1, 1, 1}, counts);

        // A new repository instance reads the same structured fact after a restart.
        AgentMessageRepository restarted = new AgentMessageRepository(fixture.database);
        assertEquals(message, restarted.find(message.messageId()).orElseThrow().message());
    }

    @Test
    void workflowTaskEvidenceCanBeReversedToTheAcceptedCanonicalMessage() {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        AgentMessageService service = service(fixture, leases, new RecordingMessagePublisher());
        AgentMessageEnvelope message = handoff("message-p2-10-workflow-task", 1,
                START.plusSeconds(300));

        assertEquals(AgentMessageService.Outcome.SENT, service.send(message).outcome());

        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                fixture.database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(),
                fixture.clock);
        EvidenceRecord record = new EvidenceRecord(
                new StableId("evidence-p2-10-workflow-task"), ORG, fixture.run.runId(),
                null, null, new StableId("delegation-p2-03-child"), null, null, null,
                message.messageId(), null, "WORKFLOW_TASK_DISPATCH",
                "canonical task dispatch", START);

        ArtifactEvidenceApplicationService.EvidenceResult stored = evidence.recordEvidence(record);

        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED, stored.outcome());
        EvidenceRecord restored = evidence.findEvidence(ORG, record.evidenceId()).orElseThrow();
        assertEquals(EvidenceStatus.VERIFIED, restored.status());
        assertEquals(message.messageId(), restored.agentMessageId());
        assertTrue(evidence.agentMessageExists(ORG, fixture.run.runId(), message.messageId()));
    }

    @Test
    void workflowPoisonControlEvidenceCanBeReversedAfterRestart() {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        AgentMessageService service = service(fixture, leases, new RecordingMessagePublisher());
        AgentMessageEnvelope task = handoff("message-p2-10-workflow-poison-task", 1,
                START.plusSeconds(300));
        AgentMessageEnvelope control = new AgentMessageEnvelope(
                SchemaVersion.V1_0, new StableId("message-p2-10-workflow-poison-control"),
                ORG, fixture.run.runId(), planId(), PARENT_AGENT, null, CHILD_AGENT,
                AgentMessageType.CONTROL, task.messageId(),
                new StableId("corr-p2-10-workflow-poison"), 2, START,
                ControlPayload.TYPE,
                new ControlPayload(ControlPayload.POISON_PILL, "NODE_COMPLETED"),
                List.of(), List.of(), new StableId("delegation-p2-03-child"));

        assertEquals(AgentMessageService.Outcome.SENT, service.send(task).outcome());
        assertEquals(AgentMessageService.Outcome.SENT, service.send(control).outcome());

        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                fixture.database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(),
                fixture.clock);
        EvidenceRecord record = new EvidenceRecord(
                new StableId("evidence-p2-10-workflow-poison"), ORG, fixture.run.runId(),
                null, null, new StableId("delegation-p2-03-child"), null, null, null,
                control.messageId(), null, "WORKFLOW_AGENT_TERMINATION",
                "canonical termination control", START);

        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED,
                evidence.recordEvidence(record).outcome());
        AgentMessageService restarted = service(fixture, leases, new RecordingMessagePublisher());
        assertEquals(control,
                restarted.find(control.messageId()).orElseThrow().message());
        assertTrue(evidence.agentMessageExists(ORG, fixture.run.runId(), control.messageId()));
        assertEquals(control.messageId(), evidence.findEvidence(ORG, record.evidenceId())
                .orElseThrow().agentMessageId());
    }

    @Test
    void workflowPoisonProjectionClaimSurvivesSenderRecreationAndPreventsReplay() {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        AgentMessageService messages = service(fixture, leases, new RecordingMessagePublisher());
        AgentMessageEnvelope task = handoff("message-p2-10-workflow-poison-ledger-task", 1,
                START.plusSeconds(300));
        assertEquals(AgentMessageService.Outcome.SENT, messages.send(task).outcome());

        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                fixture.database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(),
                fixture.clock);
        AtomicInteger dispatches = new AtomicInteger();
        AtomicInteger retirements = new AtomicInteger();
        CanonicalTeamRegistryMessageGateway gateway = new CanonicalTeamRegistryMessageGateway(
                new CanonicalTeamRegistryMessageGateway.LegacyDispatcher() {
                    @Override
                    public boolean isOnline(String agentId) {
                        return true;
                    }

                    @Override
                    public void dispatch(MailMessage message) {
                        dispatches.incrementAndGet();
                    }

                    @Override
                    public boolean retireAfterCanonicalTermination(String agentId) {
                        retirements.incrementAndGet();
                        return true;
                    }
                });

        WorkflowControlMessageSender first = new WorkflowControlMessageSender(
                messages, evidence, gateway, fixture.clock);
        WorkflowControlMessageSender.SendResult sent = first.sendPoisonPill(
                task, CHILD_AGENT.value(), "NODE_COMPLETED");
        WorkflowControlMessageSender second = new WorkflowControlMessageSender(
                messages, evidence, gateway, fixture.clock);
        WorkflowControlMessageSender.SendResult duplicate = second.sendPoisonPill(
                task, CHILD_AGENT.value(), "NODE_COMPLETED");

        assertEquals(WorkflowControlMessageSender.Outcome.SENT, sent.outcome(), sent.reasonCode());
        assertEquals(WorkflowControlMessageSender.Outcome.DUPLICATE, duplicate.outcome());
        assertEquals(1, dispatches.get());
        assertEquals(1, retirements.get());
        assertTrue(messages.findAudit(sent.controlMessageId()).stream()
                .anyMatch(audit -> audit.reasonCode().equals("WORKFLOW_POISON_PILL_CLAIMED")));
        assertTrue(messages.findAudit(sent.controlMessageId()).stream()
                .anyMatch(audit -> audit.reasonCode().equals("WORKFLOW_POISON_PILL_ACCEPTED")));
        assertTrue(evidence.agentMessageExists(ORG, fixture.run.runId(), sent.controlMessageId()));
    }

    @Test
    void duplicateMessageIsIdempotentAndSequenceCannotGoBackward() {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        RecordingMessagePublisher publisher = new RecordingMessagePublisher();
        AgentMessageService service = service(fixture, leases, publisher);
        AgentMessageEnvelope first = handoff("message-p2-03-seq-1", 1, START.plusSeconds(300));

        assertEquals(AgentMessageService.Outcome.SENT, service.send(first).outcome());
        assertEquals(AgentMessageService.Outcome.DUPLICATE, service.send(first).outcome());
        assertEquals(1, publisher.messages.size(), "duplicate must not publish twice");

        AgentMessageEnvelope third = handoff("message-p2-03-seq-3", 3, START.plusSeconds(300));
        assertEquals(AgentMessageService.Outcome.SENT, service.send(third).outcome());
        AgentMessageEnvelope second = handoff("message-p2-03-seq-2", 2, START.plusSeconds(300));
        AgentMessageService.SendResult outOfOrder = service.send(second);
        assertEquals(AgentMessageService.Outcome.REJECTED, outOfOrder.outcome());
        assertEquals("MESSAGE_SEQUENCE_NOT_MONOTONIC", outOfOrder.reasonCode());
        assertEquals(2, service.findByRun(ORG, fixture.run.runId()).size());
    }

    @Test
    void crossScopeSourceExpiryDelegationAndReferenceFailuresNeverPublish() {
        Fixture fixture = fixture();
        DelegationLeaseService leases = delegation(fixture);
        RecordingMessagePublisher publisher = new RecordingMessagePublisher();
        AgentMessageService service = service(fixture, leases, publisher);

        AgentMessageEnvelope wrongScope = result("message-p2-03-cross-scope", 1,
                new StableId("wrong-org"), new StableId("wrong-run"),
                new StableId("plan:wrong-mission:v1"), PARENT_AGENT);
        assertEquals("MESSAGE_RUN_SCOPE_DENIED", service.send(wrongScope).reasonCode());

        AgentMessageEnvelope fakeSource = result("message-p2-03-fake-source", 1, ORG,
                fixture.run.runId(), planId(), new StableId("agent-p2-03-fake"));
        assertEquals("MESSAGE_SOURCE_SCOPE_DENIED", service.send(fakeSource).reasonCode());

        AgentMessageEnvelope badDelegation = new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-p2-03-bad-delegation"), ORG, fixture.run.runId(), planId(),
                PARENT_AGENT, null, CHILD_AGENT, AgentMessageType.TASK_HANDOFF, null,
                new StableId("corr-p2-03-bad"), 1, START, TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("read report", List.of(), Set.of("read"), scope("path:reports"),
                        START.plusSeconds(300)), List.of(), List.of(), new StableId("missing-delegation"));
        assertEquals("DELEGATION_PARENT_NOT_FOUND", service.send(badDelegation).reasonCode());

        AgentMessageEnvelope handoffBeyondLease = handoff(
                "message-p2-03-handoff-beyond-lease", 1, START.plusSeconds(301));
        assertEquals("DELEGATION_HANDOFF_TTL_EXCEEDED",
                service.send(handoffBeyondLease).reasonCode());

        AgentMessageEnvelope reference = new AgentMessageEnvelope(SchemaVersion.V1_0,
                new StableId("message-p2-03-reference"), ORG, fixture.run.runId(), planId(),
                PARENT_AGENT, null, CHILD_AGENT, AgentMessageType.RESULT, null,
                new StableId("corr-p2-03-ref"), 1, START, ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "contains a reference", List.of(new StableId("artifact-secret")),
                        List.of()), List.of(new StableId("artifact-secret")), List.of(), null);
        assertEquals("MESSAGE_REFERENCE_NOT_AUTHORIZED", service.send(reference).reasonCode());

        AgentMessageEnvelope expired = handoff("message-p2-03-expired", 1, START.plusSeconds(1));
        fixture.clock.advanceSeconds(2);
        assertEquals("MESSAGE_HANDOFF_EXPIRED", service.send(expired).reasonCode());

        assertTrue(publisher.messages.isEmpty(), "all rejected messages must stay out of the publisher");
        assertThrows(IllegalArgumentException.class, () -> new AgentMessageEnvelope(
                new SchemaVersion(2, 0), new StableId("message-p2-03-v2"), ORG,
                fixture.run.runId(), planId(), PARENT_AGENT, null, CHILD_AGENT,
                AgentMessageType.RESULT, null, new StableId("corr-p2-03-v2"), 1, START,
                ResultPayload.TYPE, new ResultPayload("FAILED", "not accepted", List.of(), List.of()),
                List.of(), List.of(), null));
    }

    private AgentMessageService service(Fixture fixture, DelegationLeaseService leases,
                                        RecordingMessagePublisher publisher) {
        return new AgentMessageService(fixture.database,
                new DelegationLeaseAgentMessageAuthorizer(leases),
                AgentMessageService.denyUnresolvedReferences(), publisher, fixture.clock);
    }

    private DelegationLeaseService delegation(Fixture fixture) {
        DelegationLeaseService service = new DelegationLeaseService(fixture.database, fixture.clock);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(new DelegationLeaseService.RootRequest(
                        new StableId("delegation-p2-03-root"), ORG, fixture.run.runId(), null,
                        PARENT_AGENT, CHILD_AGENT, Set.of("read"), scope("path:reports"),
                        DelegationBudget.of(4), START, START.plusSeconds(600), "message root")).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(new DelegationLeaseService.ChildRequest(
                        new StableId("delegation-p2-03-child"), ORG, fixture.run.runId(),
                        new StableId("delegation-p2-03-root"), CHILD_AGENT, PARENT_AGENT,
                        Set.of("read"), scope("path:reports"), DelegationBudget.of(2),
                        START, START.plusSeconds(300), "message child")).outcome());
        return service;
    }

    private AgentMessageEnvelope handoff(String id, long sequence, Instant expiry) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(id), ORG,
                currentRun.runId(), planId(), PARENT_AGENT, null, CHILD_AGENT,
                AgentMessageType.TASK_HANDOFF, null, new StableId("corr-" + id), sequence,
                START, TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("read report", List.of(), Set.of("read"),
                        scope("path:reports"), expiry), List.of(), List.of(),
                new StableId("delegation-p2-03-child"));
    }

    private AgentMessageEnvelope result(String id, long sequence, StableId organizationId,
                                        StableId runId, StableId planVersionId, StableId source) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(id), organizationId, runId,
                planVersionId, source, null, CHILD_AGENT, AgentMessageType.RESULT, null,
                new StableId("corr-" + id), sequence, START, ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "result", List.of(), List.of()), List.of(), List.of(), null);
    }

    private StableId planId() {
        return new StableId("plan:" + MISSION.value() + ":v1");
    }

    private static DelegationResourceScope scope(String... grants) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grants));
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("p2-03.sqlite3")));
        MutableClock clock = new MutableClock(START);
        RecordingDomainPublisher events = new RecordingDomainPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, events, clock);
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR, "fake-adapter",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), "p2-03-register"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR, 10,
                ExecutorStatus.AVAILABLE, "ready"));
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, events, clock);
        organizations.createOrganization(new Organization(ORG, "P2-03 Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Reader", "message reader",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Reader profile",
                "test", "test", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-p2-03"),
                ORG, PROFILE, EXECUTOR, 0, START.minusSeconds(1), START.plusSeconds(3600)));
        try {
            Files.createDirectories(tempDir.resolve("resource"));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(database,
                organizations, clock);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                tempDir.resolve("resource").toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(database,
                organizations, resources, events, clock);
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, new PolicySetRef(POLICY, 1),
                "message test", List.of("report"), List.of("read")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE, "read", "read report", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "p2-03-start")).value();
        missions.recordAgentInstance(NODE, new AgentInstanceRef(PARENT_AGENT, run.runId(),
                PROFILE, ROLE, EXECUTOR, null), "CREATED");
        missions.recordAgentInstance(NODE, new AgentInstanceRef(CHILD_AGENT, run.runId(),
                PROFILE, ROLE, EXECUTOR, PARENT_AGENT), "CREATED");
        currentRun = run;
        return new Fixture(database, run, clock);
    }

    private CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "read", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private RunRecord currentRun;

    private record Fixture(SqliteConnectionFactory database, RunRecord run, MutableClock clock) {
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) { this.current = current; }

        private void advanceSeconds(long seconds) { current = current.plusSeconds(seconds); }

        @Override public Instant instant() { return current; }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }

    private static final class RecordingDomainPublisher implements DomainEventPublisher {
        @Override public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }

    private static final class RecordingMessagePublisher implements AgentMessagePublisher {
        private final List<AgentMessageEnvelope> messages = new ArrayList<>();

        @Override public PublishResult publish(AgentMessageEnvelope message) {
            messages.add(message);
            return new PublishResult(Outcome.PUBLISHED, message.messageId(), "message_published");
        }
    }
}
