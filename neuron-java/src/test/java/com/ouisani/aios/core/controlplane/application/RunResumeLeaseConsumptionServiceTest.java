package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 3: a Resume lease can be consumed once and old callbacks are rejected. */
class RunResumeLeaseConsumptionServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-26T04:00:00Z");
    private static final StableId ORG = new StableId("org-resume-consume");
    private static final StableId RUN = new StableId("run-resume-consume");
    private static final StableId NODE = new StableId("node-resume-consume");
    private static final StableId OLD_AGENT = new StableId("agent-resume-consume-old");
    private static final StableId NEW_AGENT = new StableId("agent-resume-consume-new");
    private static final StableId EXECUTOR = new StableId("executor-resume-consume");
    private static final StableId SPACE = new StableId("space-resume-consume");
    private static final ResourceSpaceRef RESOURCE = new ResourceSpaceRef(SPACE);
    private static final PolicySetRef POLICY = new PolicySetRef(
            new StableId("policy-resume-consume"), 1);
    private static final StableId DELEGATION = new StableId("delegation-resume-consume");
    private static final StableId APPROVAL = new StableId("approval-resume-consume");
    private static final StableId AUTHORIZATION = new StableId("authorization-resume-consume");
    private static final StableId ACTION = new StableId("action-resume-consume");
    private static final String DIGEST = "sha256:resume-consume-read";
    private static final StableId RESUME_LEASE = new StableId("resume-lease-consume");
    private static final StableId ASSIGNMENT_LEASE = new StableId("assignment-lease-consume");
    private static final StableId ASSIGNMENT = new StableId("assignment-resume-consume");
    private static final StableId PROFILE = new StableId("profile-resume-consume");
    private static final StableId ROLE = new StableId("role-resume-consume");
    private static final StableId MISSION = new StableId("mission-resume-consume");
    private static final StableId CHECKPOINT = new StableId("checkpoint-resume-consume");

    @TempDir
    Path tempDir;

    @Test
    void consumesOnceAndRejectsRepeatedOrOldCallbacks() {
        Fixture fixture = fixture(NOW);
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-1"), "consume-key-1", "resume-operator", NOW);

        RunResumeLeaseConsumptionService.CallbackResult before = fixture.service.validateCallback(
                callback(NEW_AGENT, ASSIGNMENT_LEASE, NOW));
        assertEquals(RunResumeLeaseConsumptionService.CallbackOutcome.ACCEPTED, before.outcome());

        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(command);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED, consumed.outcome());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
        assertEquals(RunResumeLease.Status.CONSUMED,
                new RunResumeLeaseRepository(fixture.database)
                        .find(ORG, RUN, RESUME_LEASE).orElseThrow().status());
        assertEquals(RunResumeLeaseConsumptionService.CallbackOutcome.REJECTED,
                fixture.service.validateCallback(callback(NEW_AGENT, ASSIGNMENT_LEASE, NOW)).outcome());
        assertEquals("RESUME_LEASE_ALREADY_CONSUMED",
                fixture.service.validateCallback(callback(NEW_AGENT, ASSIGNMENT_LEASE, NOW)).reasonCode());

        RunResumeLeaseConsumptionService.ConsumeResult repeated = fixture.service.consume(command);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(1, fixture.journal.events(ORG, RUN).stream()
                .filter(event -> event.type() == ControlPlaneEvent.Type.RUN_RESUME_LEASE_CONSUMED)
                .count());

        RunResumeLeaseConsumptionService.LeaseCallback oldCallback = callback(
                OLD_AGENT, new StableId("assignment-lease-old"), NOW);
        assertEquals("RESUME_LEASE_CALLBACK_BINDING_MISMATCH",
                fixture.service.validateCallback(oldCallback).reasonCode(),
                "old identity/assignment cannot present the replacement Resume lease");
    }

    @Test
    void expiredLeaseCannotBeConsumedOrCallbackValidated() {
        Fixture fixture = fixture(NOW.plusSeconds(60));
        RunResumeLeaseConsumptionService.ConsumeResult result = fixture.service.consume(
                command(new StableId("consumption-expired"), "consume-expired",
                        "resume-operator", NOW.plusSeconds(60)));
        assertEquals(RunResumeLeaseConsumptionService.Outcome.REJECTED, result.outcome());
        assertEquals("RESUME_LEASE_EXPIRED", result.reasonCode());
        assertEquals(0, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
        assertEquals("RESUME_LEASE_EXPIRED_OR_REVOKED",
                fixture.service.validateCallback(callback(NEW_AGENT, ASSIGNMENT_LEASE,
                        NOW.plusSeconds(60))).reasonCode());
    }

    @Test
    void approvalRevokedAfterLeaseIssueCannotBeConsumed() {
        Fixture fixture = fixture(NOW);
        revokeApproval(fixture.database);

        RunResumeLeaseConsumptionService.ConsumeResult result = fixture.service.consume(
                command(new StableId("consumption-revoked"), "consume-revoked",
                        "resume-operator", NOW));
        assertEquals(RunResumeLeaseConsumptionService.Outcome.REJECTED, result.outcome());
        assertEquals("RESUME_APPROVAL_REVOKED", result.reasonCode());
        assertEquals(0, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
        assertEquals(RunResumeLease.Status.ISSUED,
                new RunResumeLeaseRepository(fixture.database)
                        .find(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void approvalExpiryAfterLeaseIssueCannotBeConsumed() {
        Fixture fixture = fixture(NOW);
        expireApproval(fixture.database);

        RunResumeLeaseConsumptionService.ConsumeResult result = fixture.service.consume(
                command(new StableId("consumption-approval-expired"), "consume-approval-expired",
                        "resume-operator", NOW));
        assertEquals(RunResumeLeaseConsumptionService.Outcome.REJECTED, result.outcome());
        assertEquals("RESUME_APPROVAL_EXPIRED", result.reasonCode());
        assertEquals(0, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
        assertEquals(RunResumeLease.Status.ISSUED,
                new RunResumeLeaseRepository(fixture.database)
                        .find(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void runtimeBoundaryAdmitsOnlyOneReadOnlyCallbackAndRejectsOldIdentity() {
        Fixture fixture = fixture(NOW);
        RunResumeRuntimeCallbackBoundary boundary = new RunResumeRuntimeCallbackBoundary(
                fixture.database, fixture.service);
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-runtime"), "consume-key-runtime", "resume-runtime", NOW);

        RunResumeRuntimeCallbackBoundary.Result accepted = boundary.acceptReadOnly(
                new RunResumeRuntimeCallbackBoundary.ReadOnlyCallbackRequest(command));
        assertEquals(RunResumeRuntimeCallbackBoundary.RuntimeOutcome.ACCEPTED, accepted.outcome());
        assertTrue(accepted.readOnly());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));

        assertEquals(RunResumeRuntimeCallbackBoundary.RuntimeOutcome.IDEMPOTENT,
                boundary.acceptReadOnly(new RunResumeRuntimeCallbackBoundary.ReadOnlyCallbackRequest(command))
                        .outcome());

        RunResumeLeaseConsumptionService.ConsumeCommand oldIdentity =
                new RunResumeLeaseConsumptionService.ConsumeCommand(
                        new StableId("consumption-runtime-old"), ORG, RUN, RESUME_LEASE,
                        AUTHORIZATION, OLD_AGENT, new StableId("assignment-lease-old"), DIGEST,
                        "consume-key-runtime-old", "resume-runtime", NOW);
        RunResumeRuntimeCallbackBoundary.Result rejected = boundary.acceptReadOnly(
                new RunResumeRuntimeCallbackBoundary.ReadOnlyCallbackRequest(oldIdentity));
        assertEquals(RunResumeRuntimeCallbackBoundary.RuntimeOutcome.REJECTED, rejected.outcome());
        assertEquals("RESUME_LEASE_CONSUMPTION_CONFLICT", rejected.reasonCode());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
    }

    @Test
    void recordsOnlyAnAdmittedReadOnlyResultAndPreservesLineageAfterReload() {
        Fixture fixture = fixture(NOW);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED,
                fixture.service.consume(command(new StableId("consumption-result"),
                        "consume-result", "resume-runtime", NOW)).outcome());

        RunResumeResultService service = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeResultService.RecordResult result = service.record(resultCommand(
                new StableId("resume-result-1")));
        assertEquals(RunResumeResultService.Outcome.RECORDED, result.outcome());
        assertEquals(result.result(), new RunResumeResultRepository(fixture.database)
                .find(ORG, RUN, new StableId("resume-result-1")).orElseThrow());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE result_id = ?",
                "resume-result-1"));
        assertEquals(1, fixture.journal.events(ORG, RUN).stream()
                .filter(event -> event.type() == ControlPlaneEvent.Type.RUN_RESUME_RESULT_RECORDED)
                .count());

        RunResumeResultService restarted = new RunResumeResultService(fixture.database,
                new SqliteRunControlJournal(fixture.database), fixedClock(NOW));
        assertEquals(RunResumeResultService.Outcome.IDEMPOTENT,
                restarted.record(resultCommand(new StableId("resume-result-1"))).outcome());
    }

    @Test
    void resultIsIdempotentAndCannotBeWrittenBeforeAdmissionOrWithMissingArtifact() {
        Fixture fixture = fixture(NOW);
        RunResumeResultService service = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeResultService.RecordResult beforeAdmission = service.record(resultCommand(
                new StableId("resume-result-before-admission")));
        assertEquals(RunResumeResultService.Outcome.REJECTED, beforeAdmission.outcome());
        assertEquals("RESUME_RESULT_ADMISSION_REQUIRED", beforeAdmission.reasonCode());

        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED,
                fixture.service.consume(command(new StableId("consumption-result-2"),
                        "consume-result-2", "resume-runtime", NOW)).outcome());
        RunResumeResultService.RecordCommand recorded = resultCommand(
                new StableId("resume-result-2"));
        assertEquals(RunResumeResultService.Outcome.RECORDED, service.record(recorded).outcome());
        assertEquals(RunResumeResultService.Outcome.IDEMPOTENT,
                service.record(recorded).outcome());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_result_facts WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));

        // A new result cannot attach a reference from another or missing scope.
        Fixture missingArtifactFixture = fixture(NOW);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED,
                missingArtifactFixture.service.consume(command(new StableId("consumption-result-3"),
                        "consume-result-3", "resume-runtime", NOW)).outcome());
        RunResumeResultService missingArtifactService = new RunResumeResultService(
                missingArtifactFixture.database, missingArtifactFixture.journal, fixedClock(NOW));
        RunResumeResultService.RecordResult missing = missingArtifactService.record(
                resultCommand(new StableId("resume-result-3"),
                        List.of(new StableId("artifact-not-in-run"))));
        assertEquals(RunResumeResultService.Outcome.REJECTED, missing.outcome());
        assertEquals("RESUME_RESULT_ARTIFACT_NOT_FOUND", missing.reasonCode());
    }

    @Test
    void resultKeepsArtifactReferenceAndSurfacesMissingContentAsEvidenceGap() {
        Fixture fixture = fixture(NOW);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED,
                fixture.service.consume(command(new StableId("consumption-result-artifact"),
                        "consume-result-artifact", "resume-runtime", NOW)).outcome());
        StableId artifactId = new StableId("artifact-resume-result");
        ArtifactMetadata metadata = new ArtifactMetadata(artifactId, ORG, RUN, NEW_AGENT, EXECUTOR,
                "application/json", SchemaVersion.V1_0,
                "resource://space-resume-consume/result.json",
                "sha256:" + "a".repeat(64), 12, NOW, List.of());
        // The default connector has no content access, so this is an honest
        // metadata-only EVIDENCE_GAP rather than fabricated verification.
        assertEquals(ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP,
                new ArtifactEvidenceApplicationService(fixture.database)
                        .createArtifact(metadata).outcome());

        RunResumeResultService service = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeResultService.RecordResult result = service.record(resultCommand(
                new StableId("resume-result-artifact"), List.of(artifactId)));
        assertEquals(RunResumeResultService.Outcome.RECORDED, result.outcome());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE result_id = ? AND status = 'EVIDENCE_GAP'",
                "resume-result-artifact"));
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE result_id = ? AND artifact_id = ?",
                "resume-result-artifact", artifactId.value()));
    }

    @Test
    void adapterBridgeRequiresExplicitReadOnlyCapabilityAndCallsResumeOnce() {
        Fixture fixture = fixture(NOW);
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true);
        RunResumeResultService results = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge bridge = new RunResumeAdapterBridge(fixture.database,
                new RunResumeRuntimeCallbackBoundary(fixture.database, fixture.service), results,
                id -> EXECUTOR.equals(id) ? Optional.of(adapter) : Optional.empty(), fixedClock(NOW));
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-bridge"), "consume-bridge", "resume-runtime", NOW);

        RunResumeAdapterBridge.BridgeResult first = bridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(command));
        assertEquals(RunResumeAdapterBridge.Outcome.RECORDED, first.outcome(), first.reasonCode());
        assertEquals(RunResumeResultFact.ResultStatus.SUCCEEDED, first.result().resultStatus());
        assertEquals(1, adapter.resumeCalls);
        assertEquals(RunResumeAdapterBridge.Outcome.IDEMPOTENT,
                bridge.resume(new RunResumeAdapterBridge.BridgeCommand(command)).outcome());
        assertEquals(1, adapter.resumeCalls);
    }

    @Test
    void adapterBridgeRejectsUnprovenOrFailedResumeWithoutRetryLoop() {
        Fixture unsupportedFixture = fixture(NOW);
        ReadOnlyResumeAdapter unsupported = new ReadOnlyResumeAdapter(false, true);
        RunResumeResultService unsupportedResults = new RunResumeResultService(
                unsupportedFixture.database, unsupportedFixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge unsupportedBridge = new RunResumeAdapterBridge(
                unsupportedFixture.database,
                new RunResumeRuntimeCallbackBoundary(unsupportedFixture.database,
                        unsupportedFixture.service), unsupportedResults,
                id -> Optional.of(unsupported), fixedClock(NOW));
        RunResumeLeaseConsumptionService.ConsumeCommand unsupportedCommand = command(
                new StableId("consumption-unsupported"), "consume-unsupported",
                "resume-runtime", NOW);
        RunResumeAdapterBridge.BridgeResult unsupportedResult = unsupportedBridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(unsupportedCommand));
        assertEquals(RunResumeAdapterBridge.Outcome.REJECTED, unsupportedResult.outcome());
        assertEquals("RESUME_ADAPTER_READ_ONLY_UNPROVEN", unsupportedResult.reasonCode());
        assertEquals(0, unsupported.resumeCalls);
        assertEquals(0, count(unsupportedFixture.database,
                "SELECT COUNT(*) FROM run_resume_lease_consumptions WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));

        Fixture failedFixture = fixture(NOW);
        ReadOnlyResumeAdapter failed = new ReadOnlyResumeAdapter(true, false);
        RunResumeResultService failedResults = new RunResumeResultService(
                failedFixture.database, failedFixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge failedBridge = new RunResumeAdapterBridge(failedFixture.database,
                new RunResumeRuntimeCallbackBoundary(failedFixture.database, failedFixture.service),
                failedResults, id -> Optional.of(failed), fixedClock(NOW));
        RunResumeLeaseConsumptionService.ConsumeCommand failedCommand = command(
                new StableId("consumption-failed-bridge"), "consume-failed-bridge",
                "resume-runtime", NOW);
        RunResumeAdapterBridge.BridgeResult failedResult = failedBridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(failedCommand));
        assertEquals(RunResumeAdapterBridge.Outcome.RECORDED, failedResult.outcome(),
                failedResult.reasonCode());
        assertEquals(RunResumeResultFact.ResultStatus.FAILED, failedResult.result().resultStatus());
        assertEquals(1, failed.resumeCalls);
        assertFalse(failedResult.result().summary().contains("secret"));
    }

    @Test
    void adapterBridgePersistsDispatchBeforeAcknowledgingResult() {
        Fixture fixture = fixture(NOW);
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true, () ->
                new RunResumeAdapterDispatchRepository(fixture.database)
                        .findByLease(ORG, RUN, RESUME_LEASE)
                        .map(value -> value.status() == RunResumeAdapterDispatchFact.Status.DISPATCHED)
                        .orElse(false));
        RunResumeResultService results = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge bridge = new RunResumeAdapterBridge(fixture.database,
                new RunResumeRuntimeCallbackBoundary(fixture.database, fixture.service), results,
                id -> Optional.of(adapter), fixedClock(NOW));
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-dispatch-fact"), "consume-dispatch-fact",
                "resume-runtime", NOW);

        RunResumeAdapterBridge.BridgeResult result = bridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(command));
        assertEquals(RunResumeAdapterBridge.Outcome.RECORDED, result.outcome(),
                result.reasonCode());
        RunResumeAdapterDispatchFact dispatch = new RunResumeAdapterDispatchRepository(
                fixture.database).findByLease(ORG, RUN, RESUME_LEASE).orElseThrow();
        assertEquals(RunResumeAdapterDispatchFact.Status.ACKNOWLEDGED, dispatch.status());
        assertEquals(result.resultId(), dispatch.resultId());
        assertTrue(adapter.dispatchWasDurableBeforeCall);
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM timeline_events WHERE event_type = ?",
                "RUN_RESUME_ADAPTER_DISPATCHED"));
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM run_resume_adapter_dispatches WHERE resume_lease_id = ?",
                RESUME_LEASE.value()));
    }

    @Test
    void existingDispatchReservationFailsClosedWithoutSecondExternalCall() {
        Fixture fixture = fixture(NOW);
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true);
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-pending-dispatch"), "consume-pending-dispatch",
                "resume-runtime", NOW);
        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(command);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED, consumed.outcome());
        RunResumeLease lease = new RunResumeLeaseRepository(fixture.database)
                .find(ORG, RUN, RESUME_LEASE).orElseThrow();
        StableId resultId = new StableId("resume-adapter-result-" + RESUME_LEASE.value());
        RunResumeAdapterDispatchFact dispatch = RunResumeAdapterDispatchFact.issue(
                new StableId("resume-adapter-dispatch-" + RESUME_LEASE.value()), resultId, lease,
                consumed.consumption(), adapter.describe(), NOW);
        RunResumeAdapterDispatchService dispatchService = new RunResumeAdapterDispatchService(
                fixture.database, fixture.journal, fixedClock(NOW));
        assertEquals(RunResumeAdapterDispatchService.Outcome.RESERVED,
                dispatchService.reserve(dispatch).outcome());

        RunResumeResultService results = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge bridge = new RunResumeAdapterBridge(fixture.database,
                new RunResumeRuntimeCallbackBoundary(fixture.database, fixture.service), results,
                id -> Optional.of(adapter), fixedClock(NOW));
        RunResumeAdapterBridge.BridgeResult result = bridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(command));
        assertEquals(RunResumeAdapterBridge.Outcome.REJECTED, result.outcome());
        assertEquals("RESUME_ADAPTER_DISPATCH_IN_FLIGHT", result.reasonCode());
        assertEquals(0, adapter.resumeCalls);
        assertEquals(RunResumeAdapterDispatchFact.Status.DISPATCHED,
                new RunResumeAdapterDispatchRepository(fixture.database)
                        .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void explicitInDoubtResolutionBlocksResumeAndIsIdempotent() {
        Fixture fixture = fixture(NOW);
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true);
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-in-doubt"), "consume-in-doubt", "resume-runtime", NOW);
        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(command);
        RunResumeLease lease = new RunResumeLeaseRepository(fixture.database)
                .find(ORG, RUN, RESUME_LEASE).orElseThrow();
        StableId resultId = new StableId("resume-adapter-result-" + RESUME_LEASE.value());
        StableId dispatchId = new StableId("resume-adapter-dispatch-" + RESUME_LEASE.value());
        RunResumeAdapterDispatchFact dispatch = RunResumeAdapterDispatchFact.issue(
                dispatchId, resultId, lease, consumed.consumption(), adapter.describe(), NOW);
        RunResumeAdapterDispatchService dispatchService = new RunResumeAdapterDispatchService(
                fixture.database, fixture.journal, fixedClock(NOW));
        assertEquals(RunResumeAdapterDispatchService.Outcome.RESERVED,
                dispatchService.reserve(dispatch).outcome());

        RunResumeAdapterDispatchResolutionService resolutions =
                new RunResumeAdapterDispatchResolutionService(fixture.database, fixture.journal,
                        fixedClock(NOW));
        RunResumeAdapterDispatchResolutionService.MarkCommand mark =
                new RunResumeAdapterDispatchResolutionService.MarkCommand(ORG, RUN, dispatchId,
                        RESUME_LEASE, resultId, "provider lost secret=hidden", "operator-1");
        RunResumeAdapterDispatchResolutionService.ResolutionResult marked =
                resolutions.markInDoubt(mark);
        assertEquals(RunResumeAdapterDispatchResolutionService.Outcome.MARKED_IN_DOUBT,
                marked.outcome());
        assertFalse(marked.resolution().reason().contains("hidden"));
        assertEquals(RunResumeAdapterDispatchResolutionService.Outcome.IDEMPOTENT,
                resolutions.markInDoubt(mark).outcome());

        RunResumeResultService results = new RunResumeResultService(fixture.database,
                fixture.journal, fixedClock(NOW));
        RunResumeAdapterBridge bridge = new RunResumeAdapterBridge(fixture.database,
                new RunResumeRuntimeCallbackBoundary(fixture.database, fixture.service), results,
                id -> Optional.of(adapter), fixedClock(NOW));
        RunResumeAdapterBridge.BridgeResult blocked = bridge.resume(
                new RunResumeAdapterBridge.BridgeCommand(command));
        assertEquals(RunResumeAdapterBridge.Outcome.REJECTED, blocked.outcome());
        assertEquals("RESUME_ADAPTER_DISPATCH_IN_DOUBT", blocked.reasonCode());
        assertEquals(0, adapter.resumeCalls);
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM timeline_events WHERE event_type = ?",
                "RUN_RESUME_ADAPTER_DISPATCH_IN_DOUBT"));
    }

    @Test
    void dispatchQueryIsScopedRedactedAndSurvivesReloadWithoutInventingEvidence() {
        Fixture fixture = fixture(NOW);
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-query"), "consume-query", "resume-runtime", NOW);
        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(command);
        RunResumeLease lease = new RunResumeLeaseRepository(fixture.database)
                .find(ORG, RUN, RESUME_LEASE).orElseThrow();
        StableId resultId = new StableId("resume-adapter-result-" + RESUME_LEASE.value());
        StableId dispatchId = new StableId("resume-adapter-dispatch-" + RESUME_LEASE.value());
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true);
        RunResumeAdapterDispatchFact dispatch = RunResumeAdapterDispatchFact.issue(
                dispatchId, resultId, lease, consumed.consumption(), adapter.describe(), NOW);
        RunResumeAdapterDispatchService dispatchService = new RunResumeAdapterDispatchService(
                fixture.database, fixture.journal, fixedClock(NOW));
        assertEquals(RunResumeAdapterDispatchService.Outcome.RESERVED,
                dispatchService.reserve(dispatch).outcome());

        RunResumeDispatchQueryService query = new RunResumeDispatchQueryService(fixture.database);
        RunResumeDispatchQueryService.QueryResult pendingResult = query.findByRun(
                ORG, RUN, null, 10, false);
        assertEquals(RunResumeDispatchQueryService.Outcome.FOUND, pendingResult.outcome());
        assertEquals("RUNNING", pendingResult.runStatus());
        RunResumeDispatchQueryService.DispatchStatus pending = pendingResult.page().items().get(0);
        assertEquals("DISPATCHED", pending.status());
        assertTrue(pending.requiresExternalConfirmation());
        assertEquals("VERIFIED", pending.evidenceStatus());
        assertEquals("evidence-resume-adapter-dispatch-" + dispatchId.value(),
                pending.evidenceId());
        assertEquals(RunResumeDispatchQueryService.Outcome.DENIED,
                query.findByRun(new StableId("other-org"), RUN, null, 10, false).outcome());

        RunResumeAdapterDispatchResolutionService resolutions =
                new RunResumeAdapterDispatchResolutionService(fixture.database, fixture.journal,
                        fixedClock(NOW));
        RunResumeAdapterDispatchResolutionService.ResolutionResult marked = resolutions.markInDoubt(
                new RunResumeAdapterDispatchResolutionService.MarkCommand(ORG, RUN, dispatchId,
                        RESUME_LEASE, resultId, "provider lost secret=query-hidden", "operator-query"));
        assertEquals(RunResumeAdapterDispatchResolutionService.Outcome.MARKED_IN_DOUBT,
                marked.outcome());

        RunResumeDispatchQueryService.DispatchStatus inDoubt = query.findByRun(
                ORG, RUN, null, 10, false).page().items().get(0);
        assertEquals("IN_DOUBT", inDoubt.status());
        assertTrue(inDoubt.requiresExternalConfirmation());
        assertTrue(inDoubt.resolutionReason().contains("[REDACTED]"));
        assertFalse(inDoubt.resolutionReason().contains("query-hidden"));
        assertEquals("EVIDENCE_GAP", inDoubt.evidenceStatus());
        assertEquals("EXTERNAL_OUTCOME_UNCONFIRMED", inDoubt.evidenceGapCode());

        RunResumeDispatchQueryService reloaded = new RunResumeDispatchQueryService(fixture.database);
        new SqliteRunControlJournal(fixture.database).recoverAfterStartup();
        RunResumeDispatchQueryService.QueryResult restarted = reloaded.findByRun(
                ORG, RUN, null, 10, false);
        assertEquals("INTERRUPTED", restarted.runStatus());
        assertEquals(inDoubt, restarted.page().items().get(0));

        SqliteTransaction.execute(fixture.database, connection -> {
            try (var statement = connection.prepareStatement(
                    "DELETE FROM evidence_records WHERE evidence_id = ?")) {
                statement.setString(1, inDoubt.evidenceId());
                statement.executeUpdate();
            }
            return null;
        });
        RunResumeDispatchQueryService.DispatchStatus missingEvidence = reloaded.findByRun(
                ORG, RUN, null, 10, false).page().items().get(0);
        assertEquals("EVIDENCE_GAP", missingEvidence.evidenceStatus());
        assertEquals("EVIDENCE_NOT_FOUND", missingEvidence.evidenceGapCode());
        assertEquals(null, missingEvidence.evidenceId());
    }

    @Test
    void externalStatusFailureIsUnknownWithOneCallAndNoDispatchMutation() {
        Fixture fixture = fixture(NOW);
        StatusDispatchFixture status = statusDispatch(fixture, "failure");
        int[] calls = {0};
        ManualExternalStatusQueryService query = new ManualExternalStatusQueryService(
                fixture.database, request -> {
                    calls[0]++;
                    throw new IllegalStateException("provider timeout secret=hidden");
                }, fixedClock(NOW));

        ManualExternalStatusQueryService.QueryResult result = query.query(
                new ManualExternalStatusQueryService.QueryCommand(ORG, RUN,
                        status.dispatch().dispatchId(), RESUME_LEASE, EXECUTOR,
                        status.command().idempotencyKey()));

        assertEquals(ManualExternalStatusQueryService.Outcome.UNCERTAIN, result.outcome());
        assertEquals(RunExternalStatusPort.Status.UNKNOWN, result.status());
        assertEquals("EXTERNAL_STATUS_QUERY_FAILED", result.errorCode());
        assertTrue(result.requiresManualResolution());
        assertEquals(1, calls[0], "one caller query must not create an implicit retry loop");
        assertEquals(RunResumeAdapterDispatchFact.Status.DISPATCHED,
                new RunResumeAdapterDispatchRepository(fixture.database)
                        .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void externalStatusIdentityMismatchIsRejectedWithoutChangingDurableFacts() {
        Fixture fixture = fixture(NOW);
        StatusDispatchFixture status = statusDispatch(fixture, "forged");
        int[] calls = {0};
        RunExternalStatusPort.StatusResult forged = new RunExternalStatusPort.StatusResult(
                RunExternalStatusPort.Status.CONFIRMED, ORG, RUN, status.dispatch().dispatchId(),
                RESUME_LEASE, new StableId("executor-forged"), NOW, null);
        ManualExternalStatusQueryService query = new ManualExternalStatusQueryService(
                fixture.database, request -> {
                    calls[0]++;
                    return forged;
                }, fixedClock(NOW));

        ManualExternalStatusQueryService.QueryResult result = query.query(
                new ManualExternalStatusQueryService.QueryCommand(ORG, RUN,
                        status.dispatch().dispatchId(), RESUME_LEASE, EXECUTOR,
                        status.command().idempotencyKey()));

        assertEquals(ManualExternalStatusQueryService.Outcome.REJECTED, result.outcome());
        assertEquals("EXTERNAL_STATUS_SCOPE_MISMATCH", result.errorCode());
        assertTrue(result.requiresManualResolution());
        assertEquals(1, calls[0]);
        assertEquals(RunResumeAdapterDispatchFact.Status.DISPATCHED,
                new RunResumeAdapterDispatchRepository(fixture.database)
                        .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void confirmedExternalStatusIsObservedOnlyWhenAllBindingsMatch() {
        Fixture fixture = fixture(NOW);
        StatusDispatchFixture status = statusDispatch(fixture, "confirmed");
        int[] calls = {0};
        Instant observedAt = NOW.plusSeconds(3);
        ManualExternalStatusQueryService query = new ManualExternalStatusQueryService(
                fixture.database, request -> {
                    calls[0]++;
                    return new RunExternalStatusPort.StatusResult(
                            RunExternalStatusPort.Status.CONFIRMED, ORG, RUN,
                            status.dispatch().dispatchId(), RESUME_LEASE, EXECUTOR,
                            observedAt, null);
                }, fixedClock(NOW));

        ManualExternalStatusQueryService.QueryResult result = query.query(
                new ManualExternalStatusQueryService.QueryCommand(ORG, RUN,
                        status.dispatch().dispatchId(), RESUME_LEASE, EXECUTOR,
                        status.command().idempotencyKey()));

        assertEquals(ManualExternalStatusQueryService.Outcome.OBSERVED, result.outcome());
        assertEquals(RunExternalStatusPort.Status.CONFIRMED, result.status());
        assertEquals(observedAt, result.observedAt());
        assertFalse(result.requiresManualResolution());
        assertEquals(1, calls[0]);
        assertEquals(RunResumeAdapterDispatchFact.Status.DISPATCHED,
                new RunResumeAdapterDispatchRepository(fixture.database)
                        .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    @Test
    void restartInvalidatesIssuedLeaseAndRejectsOldCallbackAndResumeAdmission() {
        Fixture fixture = fixture(NOW);
        RunResumeLeaseRepository leases = new RunResumeLeaseRepository(fixture.database);
        assertEquals(RunResumeLease.Status.ISSUED,
                leases.find(ORG, RUN, RESUME_LEASE).orElseThrow().status());

        new SqliteRunControlJournal(fixture.database).recoverAfterStartup();

        RunResumeLease revoked = leases.find(ORG, RUN, RESUME_LEASE).orElseThrow();
        assertEquals(RunResumeLease.Status.REVOKED, revoked.status());
        assertTrue(revoked.checksumMatches());
        RunResumeLeaseInvalidationFact invalidation =
                new RunResumeLeaseInvalidationRepository(fixture.database)
                        .find(ORG, RUN, RESUME_LEASE).orElseThrow();
        assertEquals(RunResumeLease.Status.ISSUED, invalidation.previousStatus());
        assertEquals(RunResumeLease.Status.REVOKED, invalidation.effectiveStatus());
        assertEquals("PROCESS_RESTART", invalidation.reasonCode());
        assertTrue(invalidation.checksumMatches());

        RunResumeLeaseQueryService.QueryResult view =
                new RunResumeLeaseQueryService(fixture.database).findByRun(ORG, RUN);
        assertEquals(RunResumeLeaseQueryService.Outcome.FOUND, view.outcome());
        assertEquals("INTERRUPTED", view.runStatus());
        assertEquals(1, view.leases().size());
        assertEquals("REVOKED", view.leases().get(0).status());
        assertEquals("PROCESS_RESTART", view.leases().get(0).invalidationReasonCode());
        assertEquals("NOT_CONSUMABLE", view.leases().get(0).approvalStatus());
        assertFalse(view.leases().get(0).approvalCanConsume());
        assertEquals("RESUME_LEASE_INVALIDATED_AFTER_RESTART",
                view.leases().get(0).approvalIneligibilityReason());

        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(
                command(new StableId("consumption-after-restart"), "restart-key",
                        "resume-operator", NOW));
        assertEquals(RunResumeLeaseConsumptionService.Outcome.REJECTED, consumed.outcome());
        assertEquals("RESUME_LEASE_INVALIDATED_AFTER_RESTART", consumed.reasonCode());
        assertEquals(RunResumeLeaseConsumptionService.CallbackOutcome.REJECTED,
                fixture.service.validateCallback(callback(NEW_AGENT, ASSIGNMENT_LEASE, NOW)).outcome());
        assertEquals("RESUME_LEASE_INVALIDATED_AFTER_RESTART",
                fixture.service.validateCallback(callback(NEW_AGENT, ASSIGNMENT_LEASE, NOW))
                        .reasonCode());

        RunResumeRuntimeCallbackBoundary.Result admission =
                new RunResumeRuntimeCallbackBoundary(fixture.database, fixture.service)
                        .acceptReadOnly(new RunResumeRuntimeCallbackBoundary.ReadOnlyCallbackRequest(
                                command(new StableId("consumption-admission-after-restart"),
                                        "restart-admission-key", "resume-operator", NOW)));
        assertEquals(RunResumeRuntimeCallbackBoundary.RuntimeOutcome.REJECTED,
                admission.outcome());
        assertEquals("RESUME_RUNTIME_LEASE_INVALIDATED_AFTER_RESTART", admission.reasonCode());

        new SqliteRunControlJournal(fixture.database).recoverAfterStartup();
        long invalidationCount = SqliteTransaction.execute(fixture.database, connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM run_resume_lease_invalidations")) {
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
        assertEquals(1, invalidationCount);
    }

    @Test
    void recordedResultEvidenceLineageSurvivesRestartWithoutReplay() {
        Fixture fixture = fixture(NOW);
        RunResumeLeaseConsumptionService.ConsumeCommand consumeCommand = command(
                new StableId("consumption-evidence-restart"), "evidence-restart-key",
                "resume-evidence", NOW);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED,
                fixture.service.consume(consumeCommand).outcome());

        StableId resultId = new StableId("resume-result-evidence-restart");
        RunResumeResultService results = new RunResumeResultService(
                fixture.database, fixture.journal, fixedClock(NOW));
        RunResumeResultService.RecordResult recorded = results.record(resultCommand(resultId));
        assertEquals(RunResumeResultService.Outcome.RECORDED, recorded.outcome(),
                recorded.reasonCode());

        EvidenceRecord beforeRestart = new EvidenceRepository(fixture.database)
                .find(ORG, new StableId("evidence-resume-result-" + resultId.value()))
                .orElseThrow();
        assertEquals(APPROVAL, beforeRestart.approvalId());
        assertEquals(APPROVAL, beforeRestart.policyDecisionId());
        assertEquals(DELEGATION, beforeRestart.delegationId());
        assertEquals(ACTION, beforeRestart.actionId());
        assertEquals(resultId, beforeRestart.resultId());
        assertEquals(resultId, new RunResumeResultRepository(fixture.database)
                .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow().resultId());

        new SqliteRunControlJournal(fixture.database).recoverAfterStartup();

        RunResumeResultFact afterRestart = new RunResumeResultRepository(fixture.database)
                .findByLease(ORG, RUN, RESUME_LEASE).orElseThrow();
        EvidenceRecord afterRestartEvidence = new EvidenceRepository(fixture.database)
                .find(ORG, beforeRestart.evidenceId()).orElseThrow();
        assertEquals(recorded.result(), afterRestart);
        assertEquals(beforeRestart, afterRestartEvidence);
        assertTrue(afterRestart.checksumMatches());
        assertEquals("INTERRUPTED", new RunResumeDispatchQueryService(fixture.database)
                .findByRun(ORG, RUN, null, 10, true).runStatus());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE evidence_id = ?",
                beforeRestart.evidenceId().value()));
        assertEquals(RunResumeLease.Status.CONSUMED,
                new RunResumeLeaseRepository(fixture.database)
                        .find(ORG, RUN, RESUME_LEASE).orElseThrow().status());
    }

    private Fixture fixture(Instant serviceTime) {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("resume-consume-" + UUID.randomUUID()
                        + ".sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seed(database);
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RunCheckpoint checkpoint = RunCheckpoint.forNodeOutcome(CHECKPOINT, ORG, RUN, NODE, ACTION,
                DIGEST, "filesystem.read", "SUCCEEDED", "read result retained", NOW);
        EventEnvelope checkpointEvent = event(journal, ControlPlaneEvent.Type.RUN_PROGRESS,
                "run.progress", Map.of("phase", "RUNNING"), OLD_AGENT);
        RunControlJournal.AppendResult checkpointAppend = journal.append(
                checkpointEvent, evidence("checkpoint"), checkpoint);
        assertTrue(checkpointAppend.accepted(), checkpointAppend.reasonCode());
        RunResumeAuthorization authorization = RunResumeAuthorization.issue(AUTHORIZATION, ORG, RUN,
                CHECKPOINT, NODE, OLD_AGENT, ACTION, DIGEST, DELEGATION, POLICY,
                "capability.resume", RESOURCE, APPROVAL,
                RunCheckpoint.Replayability.READ_ONLY_REUSABLE, "resume-operator", NOW,
                NOW.plusSeconds(30));
        EventEnvelope authorizationEvent = event(journal, ControlPlaneEvent.Type.RUN_RESUME_AUTHORIZED,
                "run.resume.authorized", Map.of("authorizationId", AUTHORIZATION.value()), OLD_AGENT);
        RunControlJournal.AppendResult authorizationAppend = journal.append(
                authorizationEvent, evidence("authorization"), authorization);
        assertTrue(authorizationAppend.accepted(), authorizationAppend.reasonCode());
        AssignmentLease assignmentLease = new AssignmentLease(ASSIGNMENT_LEASE, ASSIGNMENT, RUN,
                NOW, NOW.plusSeconds(30), null);
        AgentInstanceRef newAgent = new AgentInstanceRef(NEW_AGENT, RUN, PROFILE, ROLE, EXECUTOR);
        RunResumeLease lease = RunResumeLease.issue(RESUME_LEASE, authorization,
                new StableId("assignment-lease-old"), newAgent, assignmentLease, NOW);
        EventEnvelope leaseEvent = event(journal, ControlPlaneEvent.Type.RUN_RESUME_LEASE_ISSUED,
                "run.resume.lease_issued", Map.of("resumeLeaseId", RESUME_LEASE.value()), NEW_AGENT);
        RunControlJournal.AppendResult leaseAppend = journal.append(
                leaseEvent, evidence("lease"), lease);
        assertTrue(leaseAppend.accepted(), leaseAppend.reasonCode());
        return new Fixture(database, journal,
                new RunResumeLeaseConsumptionService(database, journal,
                        fixedClock(serviceTime)));
    }

    private RunResumeLeaseConsumptionService.ConsumeCommand command(StableId consumptionId,
                                                                      String key,
                                                                      String actor,
                                                                      Instant requestedAt) {
        return new RunResumeLeaseConsumptionService.ConsumeCommand(consumptionId, ORG, RUN,
                RESUME_LEASE, AUTHORIZATION, NEW_AGENT, ASSIGNMENT_LEASE, DIGEST, key, actor,
                requestedAt);
    }

    private RunResumeLeaseConsumptionService.LeaseCallback callback(StableId agent,
                                                                      StableId assignmentLease,
                                                                      Instant observedAt) {
        return new RunResumeLeaseConsumptionService.LeaseCallback(ORG, RUN, RESUME_LEASE,
                AUTHORIZATION, agent, assignmentLease, DIGEST, observedAt);
    }

    private StatusDispatchFixture statusDispatch(Fixture fixture, String suffix) {
        RunResumeLeaseConsumptionService.ConsumeCommand command = command(
                new StableId("consumption-status-" + suffix), "status-key-" + suffix,
                "resume-status", NOW);
        RunResumeLeaseConsumptionService.ConsumeResult consumed = fixture.service.consume(command);
        assertEquals(RunResumeLeaseConsumptionService.Outcome.CONSUMED, consumed.outcome());
        RunResumeLease lease = new RunResumeLeaseRepository(fixture.database)
                .find(ORG, RUN, RESUME_LEASE).orElseThrow();
        ReadOnlyResumeAdapter adapter = new ReadOnlyResumeAdapter(true, true);
        StableId dispatchId = new StableId("resume-status-dispatch-" + suffix);
        RunResumeAdapterDispatchFact dispatch = RunResumeAdapterDispatchFact.issue(
                dispatchId, new StableId("resume-status-result-" + suffix), lease,
                consumed.consumption(), adapter.describe(), NOW);
        assertEquals(RunResumeAdapterDispatchService.Outcome.RESERVED,
                new RunResumeAdapterDispatchService(fixture.database, fixture.journal,
                        fixedClock(NOW)).reserve(dispatch).outcome());
        return new StatusDispatchFixture(command, dispatch);
    }

    private RunResumeResultService.RecordCommand resultCommand(StableId resultId) {
        return resultCommand(resultId, List.of());
    }

    private RunResumeResultService.RecordCommand resultCommand(StableId resultId,
                                                               List<StableId> artifactRefs) {
        return new RunResumeResultService.RecordCommand(resultId, ORG, RUN, RESUME_LEASE,
                AUTHORIZATION, CHECKPOINT, NODE, ACTION, NEW_AGENT, ASSIGNMENT_LEASE, DIGEST,
                RunResumeResultFact.ResultStatus.SUCCEEDED, "read-only result", artifactRefs,
                NOW, "resume-runtime");
    }

    private EventEnvelope event(SqliteRunControlJournal journal, ControlPlaneEvent.Type type,
                                String kind, Map<String, String> fields, StableId agent) {
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + kind + "-" + UUID.randomUUID()), type,
                journal.nextSequence(ORG, RUN), NOW, "resume-consume-test",
                new EventPayload.Data(kind, fields), ORG, type == ControlPlaneEvent.Type.RUN_RESUME_LEASE_ISSUED
                ? EXECUTOR : null, type == ControlPlaneEvent.Type.RUN_RESUME_LEASE_ISSUED
                ? PROFILE : null, agent, SPACE, MISSION, RUN, NODE, POLICY.policySetId());
    }

    private EvidenceRecord evidence(String suffix) {
        return new EvidenceRecord(new StableId("evidence-resume-consume-" + suffix), ORG, RUN,
                null, null, DELEGATION, null, APPROVAL, ACTION, null, null,
                "RESUME_TEST", "deterministic resume test fact", NOW, EvidenceStatus.EVIDENCE_GAP,
                "TEST_FIXTURE");
    }

    private void seed(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-resume-consume', 'Resume Consume', 'ACTIVE', 'policy-resume-consume', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-resume-consume', 'org-resume-consume', 'file', '.', 0, 1,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-resume-consume', 'org-resume-consume', 1,
                            '[\"filesystem.read\"]', '[\"space-resume-consume\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-resume-consume', 'org-resume-consume', 'resume', 'test', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-resume-consume', 'org-resume-consume', 'role-resume-consume',
                            'resume', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-resume-consume', 'org-resume-consume', 'space-resume-consume',
                            'policy-resume-consume', 1, 'resume consume test', '{}', '[]', 'CONFIRMED',
                            1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-resume-consume', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-resume-consume', 'org-resume-consume', 'mission-resume-consume', 1,
                            'resume-consume', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-resume-consume', 'node-resume-consume', 'SUCCEEDED', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-resume-consume-old', 'run-resume-consume', 'node-resume-consume',
                            'profile-resume-consume', NULL, 'RUNNING', 0, 0),
                           ('agent-resume-consume-delegator', 'run-resume-consume', 'node-resume-consume',
                            'profile-resume-consume', NULL, 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO delegation_leases(
                        delegation_id, organization_id, run_id, parent_delegation_id,
                        delegator_agent_instance_id, delegatee_agent_instance_id,
                        capability_set_json, resource_space_id, resource_grants_json,
                        max_actions, used_actions, issued_at, expires_at, status, reason, version)
                    VALUES ('delegation-resume-consume', 'org-resume-consume', 'run-resume-consume', NULL,
                            'agent-resume-consume-delegator', 'agent-resume-consume-old',
                            '[\"filesystem.read\"]', 'space-resume-consume', '[\".\"]',
                            10, 0, 0, 30000, 'ACTIVE', 'resume test', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_decisions(
                        decision_id, organization_id, run_id, agent_instance_id, delegation_id,
                        policy_set_id, policy_version, rule_id, capability, resource_space_id,
                        action_digest, effect, reason, human_principal, created_at, expires_at, decided_at)
                    VALUES ('approval-resume-consume', 'org-resume-consume', 'run-resume-consume',
                            'agent-resume-consume-old', 'delegation-resume-consume',
                            'policy-resume-consume', 1, 'rule-resume', 'capability.resume',
                            'space-resume-consume', 'sha256:resume-consume-read', 'ALLOW_ONCE',
                            'resume test approval', 'resume-operator', 0, 9000000000000, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO approval_requests(
                        decision_id, organization_id, run_id, agent_instance_id, action_id,
                        action_digest, parameter_summary, risk, status, created_at, expires_at,
                        consumed_at)
                    VALUES ('approval-resume-consume', 'org-resume-consume', 'run-resume-consume',
                            'agent-resume-consume-old', 'action-resume-consume',
                            'sha256:resume-consume-read', 'read-only resume', 'LOW', 'ALLOWED_ONCE',
                            0, 9000000000000, NULL)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_registry(executor_id, adapter_type, protocol_major, protocol_minor,
                                                   status, governance_level, registration_key,
                                                   registration_fingerprint, observed_at, registered_at, updated_at)
                    VALUES ('executor-resume-consume', 'test', 1, 0, 'AVAILABLE', 'MANAGED',
                            'resume-consume-registration', 'fixture', 1, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_capabilities(executor_id, capability_id, capability_name,
                                                      schema_major, schema_minor, operations_json,
                                                      minimum_governance)
                    VALUES ('executor-resume-consume', 'capability.resume', 'resume', 1, 0,
                            '[\"filesystem.read\"]', 'MANAGED')
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_assignments(assignment_id, organization_id, agent_profile_id,
                                                     executor_id, priority, valid_from, valid_until,
                                                     version, created_at, updated_at)
                    VALUES ('assignment-resume-consume', 'org-resume-consume', 'profile-resume-consume',
                            'executor-resume-consume', 1, 0, NULL, 0, 0, 0)
                    """);
            return null;
        });
    }

    private static void revokeApproval(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            try (var approval = connection.prepareStatement("""
                    UPDATE approval_requests
                       SET status = 'DENIED', revoked_at = ?, revoked_by = ?,
                           revocation_reason = ?
                     WHERE decision_id = ?
                    """)) {
                approval.setLong(1, NOW.plusSeconds(1).toEpochMilli());
                approval.setString(2, "test-revoker");
                approval.setString(3, "test revocation");
                approval.setString(4, APPROVAL.value());
                approval.executeUpdate();
            }
            try (var decision = connection.prepareStatement("""
                    UPDATE policy_decisions
                       SET effect = 'DENY', reason = ?, decided_at = ?
                     WHERE decision_id = ?
                    """)) {
                decision.setString(1, "test revocation");
                decision.setLong(2, NOW.plusSeconds(1).toEpochMilli());
                decision.setString(3, APPROVAL.value());
                decision.executeUpdate();
            }
            return null;
        });
    }

    private static void expireApproval(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement("""
                    UPDATE approval_requests SET expires_at = ? WHERE decision_id = ?
                    """)) {
                statement.setLong(1, NOW.minusSeconds(1).toEpochMilli());
                statement.setString(2, APPROVAL.value());
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("""
                    UPDATE policy_decisions SET expires_at = ? WHERE decision_id = ?
                    """)) {
                statement.setLong(1, NOW.minusSeconds(1).toEpochMilli());
                statement.setString(2, APPROVAL.value());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static long count(SqliteConnectionFactory database, String sql, String value) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, value);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    private static long count(SqliteConnectionFactory database, String sql, String first,
                              String second) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, first);
                statement.setString(2, second);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    private static Clock fixedClock(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, SqliteRunControlJournal journal,
                           RunResumeLeaseConsumptionService service) {
    }

    private record StatusDispatchFixture(
            RunResumeLeaseConsumptionService.ConsumeCommand command,
            RunResumeAdapterDispatchFact dispatch) {
    }

    private static final class ReadOnlyResumeAdapter implements AgentAdapter {
        private final AdapterDescription description;
        private final boolean succeeds;
        private final java.util.function.BooleanSupplier dispatchPresentAtCall;
        private int resumeCalls;
        private boolean dispatchWasDurableBeforeCall;

        private ReadOnlyResumeAdapter(boolean declaresReadOnlyResume, boolean succeeds) {
            this(declaresReadOnlyResume, succeeds, () -> true);
        }

        private ReadOnlyResumeAdapter(boolean declaresReadOnlyResume, boolean succeeds,
                                      java.util.function.BooleanSupplier dispatchPresentAtCall) {
            this.succeeds = succeeds;
            this.dispatchPresentAtCall = dispatchPresentAtCall;
            Set<CapabilityFlag> flags = declaresReadOnlyResume
                    ? Set.of(CapabilityFlag.RESUME, CapabilityFlag.READ_ONLY_RESUME)
                    : Set.of(CapabilityFlag.RESUME);
            Set<String> operations = declaresReadOnlyResume
                    ? Set.of("resume.read_only") : Set.of("resume");
            this.description = new AdapterDescription(EXECUTOR, "test-read-only-resume",
                    SchemaVersion.V1_0,
                    List.of(new CapabilityDescriptor(new StableId("capability.resume"),
                            "read-only resume", SchemaVersion.V1_0, operations,
                            GovernanceLevel.MANAGED)), flags,
                    new AdapterLimits(1, 16, 30_000), GovernanceLevel.MANAGED);
        }

        @Override
        public AdapterDescription describe() {
            return description;
        }

        @Override
        public AdapterHealth health(Instant observedAt) {
            return new AdapterHealth(HealthState.AVAILABLE, 0, observedAt, "test");
        }

        @Override
        public StartResult start(StartRequest request) {
            return new StartResult(OperationStatus.REJECTED, request.runId(),
                    AdapterRunState.REJECTED, new StructuredError("NOT_USED", "not used", false,
                    Map.of()));
        }

        @Override
        public List<AdapterEvent> events(EventCursor cursor) {
            return List.of();
        }

        @Override
        public CancelResult cancel(CancelRequest request) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    new StructuredError("NOT_USED", "not used", false, Map.of()));
        }

        @Override
        public OperationResult checkpoint(CheckpointRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), new StructuredError("NOT_USED", "not used", false,
                    Map.of()));
        }

        @Override
        public OperationResult resume(ResumeRequest request) {
            resumeCalls++;
            dispatchWasDurableBeforeCall = dispatchPresentAtCall.getAsBoolean();
            return succeeds
                    ? new OperationResult(OperationStatus.CONFIRMED, request.runId(),
                    request.checkpointId(), null)
                    : new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), new StructuredError("ADAPTER_REJECTED",
                    "adapter rejected read-only resume secret=hidden", false, Map.of()));
        }

        @Override
        public AdapterResult result(StableId runId) {
            return new AdapterResult(runId, ResultStatus.FAILED, "not used", List.of(), List.of(),
                    new StructuredError("NOT_USED", "not used", false, Map.of()));
        }
    }
}
