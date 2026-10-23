package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyAction;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEffect;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEvaluationOutcome;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRule;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRisk;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyVersionApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p2-05");
    private static final StableId POLICY = new StableId("policy-p2-05");
    private static final StableId SPACE = new StableId("space-p2-05");
    private static final StableId OLD_BINDING = new StableId("old-binding-p2-05");
    private static final StableId MISSION = new StableId("mission-p2-05");
    private static final Instant NOW = Instant.parse("2026-02-05T00:00:00Z");
    private static final PolicySetRef OLD_POLICY = new PolicySetRef(POLICY, 1);

    @TempDir
    Path tempDir;

    @Test
    void lifecycleDiffSimulationBindingAndHistoricalRunArePersistent() throws Exception {
        Fixture fixture = fixture();
        PolicyVersionApplicationService service = fixture.service;
        PolicyRule read = rule("allow-read", "read", "space/p2/*", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, 10);
        PolicyVersionApplicationService.ServiceResult<PolicyVersion> draftResult = service.createDraft(
                ORG, POLICY, "alice", "organization:" + ORG.value(), List.of(read));
        assertEquals(PolicyVersionApplicationService.Outcome.CREATED, draftResult.outcome());
        PolicyVersion draft = draftResult.value();

        int eventCountBeforeSimulation = fixture.publisher.events.size();
        long leasesBefore = count(fixture.database, "policy_leases");
        PolicyVersionApplicationService.ServiceResult<com.ouisani.aios.core.controlplane.domain.resource.PolicyEvaluation>
                readSimulation = service.simulate(draft.policySet(), action("read", "space/p2/file"));
        assertEquals(PolicyEvaluationOutcome.ALLOW, readSimulation.value().outcome());
        assertEquals(eventCountBeforeSimulation, fixture.publisher.events.size(),
                "simulation must not publish an event");
        assertEquals(leasesBefore, count(fixture.database, "policy_leases"),
                "simulation must not issue a resource lease");
        assertEquals(0, count(fixture.database, "policy_version_bindings"));

        PolicyVersionApplicationService.ServiceResult<PolicyVersion> firstPublish = service.publish(
                draft.policySet(), draft.lockVersion(), false);
        assertEquals(PolicyVersionApplicationService.Outcome.PUBLISHED, firstPublish.outcome());
        PolicyVersion publishedOne = firstPublish.value();
        assertTrue(publishedOne.validationDigest().matches("[a-f0-9]{64}"));
        assertEquals("alice", publishedOne.publishedBy());
        assertEquals(NOW, publishedOne.publishedAt());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT,
                service.publish(publishedOne.policySet(), publishedOne.lockVersion(), false, "alice").outcome());

        PolicyVersion draftTwo = service.createDraftFrom(publishedOne.policySet(), "bob").value();
        PolicyRule approvalWrite = rule("approve-write", "write", "space/p2/*",
                PolicyEffect.REQUIRE_APPROVAL, PolicyRisk.HIGH, "human-review", 5);
        PolicyVersion edited = draftTwo.withRules(List.of(read, approvalWrite));
        PolicyVersion updated = service.updateDraft(edited, draftTwo.lockVersion()).value();
        PolicyVersionApplicationService.ServiceResult<com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionDiff>
                diff = service.diff(publishedOne.policySet(), updated.policySet());
        assertTrue(diff.value().addedRuleIds().contains(new StableId("approve-write")));
        assertTrue(diff.value().scopeExpansionRuleIds().contains(new StableId("approve-write")));
        assertTrue(diff.value().highRiskExpansion());
        assertTrue(diff.value().requiresExplicitConfirmation());

        var approvalSimulation = service.simulate(updated.policySet(),
                action("agent:a", "write", "space/p2/file"));
        assertEquals(PolicyEvaluationOutcome.REQUIRE_APPROVAL, approvalSimulation.value().outcome());
        assertEquals("human-review", approvalSimulation.value().approvalRoute());

        PolicyVersionApplicationService.ServiceResult<PolicyVersion> unsafePublish = service.publish(
                updated.policySet(), updated.lockVersion(), false);
        assertEquals(PolicyVersionApplicationService.Outcome.REJECTED, unsafePublish.outcome());
        assertEquals("HIGH_RISK_POLICY_EXPANSION_CONFIRMATION_REQUIRED", unsafePublish.error().code());
        assertEquals(PolicyVersionStatus.DRAFT, service.find(updated.policySet()).orElseThrow().status());

        PolicyVersion publishedTwo = service.publish(updated.policySet(), updated.lockVersion(), true).value();
        assertEquals(PolicyVersionStatus.PUBLISHED, publishedTwo.status());
        assertEquals(PolicyEvaluationOutcome.DENY,
                service.simulate(publishedOne.policySet(), action("agent:a", "write", "space/p2/file"))
                        .value().outcome(), "old published version remains unchanged");

        PolicyVersionBinding binding = new PolicyVersionBinding(new StableId("binding-p2-05"), ORG,
                publishedTwo.policySet(), "agent:a", "space/p2/*", NOW, "ops", publishedOne.policySet(),
                publishedTwo.validationDigest());
        PolicyVersionBinding wrongLineage = new PolicyVersionBinding(
                new StableId("binding-wrong-lineage-p2-05"), ORG, publishedTwo.policySet(),
                "agent:a", "space/p2/*", NOW, "ops", null, publishedTwo.validationDigest());
        assertEquals(PolicyVersionApplicationService.Outcome.REJECTED,
                service.bind(wrongLineage).outcome());
        assertEquals("POLICY_SOURCE_VERSION_MISMATCH", service.bind(wrongLineage).error().code());
        assertEquals(PolicyVersionApplicationService.Outcome.BOUND,
                service.bind(binding).outcome());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT,
                service.bind(binding).outcome());

        var runBinding = service.bindRun(fixture.runId, binding.bindingId(), "ops");
        assertEquals(PolicyVersionApplicationService.Outcome.BOUND, runBinding.outcome());
        assertEquals(PolicyVersionApplicationService.Outcome.REJECTED,
                service.bindRun(new StableId("missing-run-operator"), binding.bindingId(), " ").outcome());
        assertEquals("POLICY_BIND_OPERATOR_REQUIRED",
                service.bindRun(new StableId("missing-run-operator-2"), binding.bindingId(), " ").error().code());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT,
                service.bindRun(fixture.runId, binding.bindingId(), "ops").outcome());

        PolicyVersion draftThree = service.createDraftFrom(publishedTwo.policySet(), "carol").value();
        PolicyVersion publishedThree = service.publish(draftThree.policySet(), draftThree.lockVersion(), false).value();
        assertEquals(PolicyVersionStatus.RETIRED, service.find(publishedTwo.policySet()).orElseThrow().status());
        assertEquals(publishedTwo.policySet(), service.findRunBinding(fixture.runId).orElseThrow().policySet(),
                "a new publication must not rewrite an existing Run binding");
        assertEquals(PolicyVersionStatus.PUBLISHED, publishedThree.status());
        assertTrue(publishedTwo.usableForExistingRun());
        assertEquals(PolicyEvaluationOutcome.REQUIRE_APPROVAL,
                service.simulate(publishedTwo.policySet(), action("agent:a", "write", "space/p2/file"))
                        .value().outcome(),
                "retiring a version must not rewrite the rules captured by an old Run");

        PolicyVersionApplicationService staleService = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock());
        PolicyVersion draftFour = staleService.createDraftFrom(publishedThree.policySet(), "dana").value();
        PolicyVersion changed = service.updateDraft(draftFour.withRules(List.of(read)), draftFour.lockVersion()).value();
        assertEquals(PolicyVersionApplicationService.Outcome.CONFLICT,
                staleService.updateDraft(draftFour.withRules(List.of(approvalWrite)), draftFour.lockVersion()).outcome());
        assertEquals(PolicyVersionApplicationService.Outcome.CONFLICT,
                staleService.publish(draftFour.policySet(), draftFour.lockVersion(), false).outcome());
        assertNotNull(changed);
        assertEquals(PolicyVersionApplicationService.Outcome.REJECTED,
                service.updateDraft(publishedTwo, 0).outcome(), "published versions are immutable");
    }

    @Test
    void policyMigrationIsIdempotentAndRestartRestoresVersionAndRunBinding() throws Exception {
        Fixture fixture = fixture();
        PolicyVersionApplicationService service = fixture.service;
        PolicyVersion draft = service.createDraft(ORG, POLICY, "alice", "organization", List.of(
                rule("allow-read", "read", "space/p2/*", PolicyEffect.ALLOW, PolicyRisk.LOW, null, 0))).value();
        PolicyVersion published = service.publish(draft.policySet(), 0, false).value();
        PolicyVersionBinding binding = new PolicyVersionBinding(new StableId("binding-restart-p2-05"), ORG,
                published.policySet(), "*", "space/p2/*", NOW, "alice", null,
                published.validationDigest());
        service.bind(binding);
        service.bindRun(fixture.runId, binding.bindingId(), "alice");

        PolicyVersionApplicationService restarted = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock());
        assertEquals(PolicyVersionStatus.PUBLISHED,
                restarted.find(published.policySet()).orElseThrow().status());
        assertEquals(published.validationDigest(),
                restarted.findRunBinding(fixture.runId).orElseThrow().validationDigest());
        assertTrue(restarted.find(published.policySet()).orElseThrow().rules().size() == 1);
    }

    @Test
    void importingLegacyPolicyCreatesOneCanonicalPublishedVersionIdempotently() throws Exception {
        Fixture fixture = fixture();
        PolicySet legacy = new PolicySet(OLD_POLICY, ORG, Set.of("read", "observe"), Set.of(SPACE));

        PolicyVersionApplicationService.ServiceResult<PolicyVersion> imported =
                fixture.service.importLegacyPolicy(legacy, "legacy-test");
        assertEquals(PolicyVersionApplicationService.Outcome.PUBLISHED, imported.outcome());
        assertEquals(2, imported.value().rules().size());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT,
                fixture.service.importLegacyPolicy(legacy, "legacy-test").outcome());
        assertEquals(PolicyVersionStatus.PUBLISHED,
                fixture.service.find(imported.value().policySet()).orElseThrow().status());
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("policy-p2-05.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createOrganization(new Organization(ORG, "Policy Org",
                        OrganizationStatus.ACTIVE)).outcome());
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path root = tempDir.resolve("resource");
        Files.createDirectories(root);
        resources.createResourceSpace(new com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace(
                SPACE, ORG, "file", root.toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(OLD_POLICY, ORG, Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(OLD_BINDING, ORG, OLD_POLICY, null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, OLD_POLICY,
                "policy test mission", List.of(), List.of("complete")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-p2-05"), "inspect", "inspect", List.of()))));
        missions.confirmPlan(MISSION, 1);
        StableId runId = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "run-p2-05")).value().runId();
        return new Fixture(database, publisher,
                new PolicyVersionApplicationService(database, publisher, fixedClock()), runId);
    }

    private static PolicyRule rule(String id, String capability, String selector, PolicyEffect effect,
                                   PolicyRisk risk, String approvalRoute, int priority) {
        return new PolicyRule(new StableId(id), "agent:a", new StableId("cap-" + capability),
                selector, "always", effect, risk, approvalRoute, Duration.ofMinutes(10), priority);
    }

    private static PolicyAction action(String capability, String resource) {
        return action("agent:a", capability, resource);
    }

    private static PolicyAction action(String subject, String capability, String resource) {
        return new PolicyAction(subject, new StableId("cap-" + capability), resource, Map.of(), NOW);
    }

    private static long count(SqliteConnectionFactory database, String table) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
                 var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        });
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, RecordingPublisher publisher,
                           PolicyVersionApplicationService service, StableId runId) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
