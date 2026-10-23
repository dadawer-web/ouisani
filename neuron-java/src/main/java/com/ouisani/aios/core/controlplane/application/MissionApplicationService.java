package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The only new Mission -> PlanVersion -> Run use-case boundary.
 *
 * <p>It validates the control-plane relationships before persistence and never
 * starts WorkflowEngine or a background executor.  A Run is submitted with a
 * fixed immutable plan; actual node routing is the responsibility of the
 * following Router work item.</p>
 */
public final class MissionApplicationService {

    private static final String DEFAULT_EVENT_SOURCE = "mission-application-service";

    private final SqliteConnectionFactory database;
    private final MissionPlanRepository repository;
    private final OrganizationApplicationService organizations;
    private final ResourceSpaceApplicationService resources;
    private final OrganizationVersionApplicationService organizationVersions;
    /** Optional canonical policy bridge; null is retained only for legacy tests/adapters. */
    private final PolicyVersionApplicationService policyVersions;
    /**
     * A real control-plane composition must not silently fall back to the P1
     * mutable PolicySet.  The source-compatible constructors are the only
     * legacy boundary and are intentionally not used by the server.
     */
    private final boolean requireCanonicalPolicy;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object writeLock = new Object();

    public MissionApplicationService(SqliteConnectionFactory database,
                                     OrganizationApplicationService organizations,
                                     ResourceSpaceApplicationService resources,
                                     DomainEventPublisher publisher) {
        this(database, organizations, resources, publisher, Clock.systemUTC(), null);
    }

    public MissionApplicationService(SqliteConnectionFactory database,
                                     OrganizationApplicationService organizations,
                                     ResourceSpaceApplicationService resources,
                                     DomainEventPublisher publisher,
                                     Clock clock) {
        this(database, organizations, resources, publisher, clock, null);
    }

    /**
     * Composition constructor for the canonical P2 PolicyVersion bridge.
     * Legacy callers remain source-compatible, while a mounted bridge causes
     * any matching immutable PolicyVersion binding to be copied onto a new
     * Run before adapter routing can use it.
     */
    public MissionApplicationService(SqliteConnectionFactory database,
                                     OrganizationApplicationService organizations,
                                     ResourceSpaceApplicationService resources,
                                     DomainEventPublisher publisher,
                                     Clock clock,
                                     PolicyVersionApplicationService policyVersions) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.repository = new MissionPlanRepository(
                this.database);
        this.organizations = Objects.requireNonNull(organizations,
                "organization service must not be null");
        this.resources = Objects.requireNonNull(resources,
                "resource service must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.policyVersions = policyVersions;
        this.requireCanonicalPolicy = policyVersions != null;
        this.organizationVersions = new OrganizationVersionApplicationService(
                database, organizations, publisher, clock);
    }

    public ServiceResult<MissionPlanRepository.VersionedMission> createMission(MissionSpec value) {
        return createMission(value, DEFAULT_EVENT_SOURCE);
    }

    /**
     * Creates a canonical Mission while preserving the migration/import source
     * in the structured event envelope.  The source is metadata only; it is
     * never used to select an executor or bypass validation.
     */
    public ServiceResult<MissionPlanRepository.VersionedMission> createMission(
            MissionSpec value, String eventSource) {
        Objects.requireNonNull(value, "mission must not be null");
        String source = eventSource(eventSource);
        synchronized (writeLock) {
            ServiceError relation = validateMissionRelation(value);
            if (relation != null) return rejected(relation);
            try {
                Instant now = now();
                EventEnvelope event = event(ControlPlaneEvent.Type.MISSION_CREATED,
                        value, null, now, "mission.created", source);
                MissionPlanRepository.VersionedMission created = repository.insertMission(value,
                        event, now.toEpochMilli());
                return publish(new ServiceResult<>(Outcome.CREATED, created, null, null), event);
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /** Appends an immutable PlanVersion; the previous version is never edited. */
    public ServiceResult<MissionPlanRepository.VersionedMission> publishPlan(PlanVersion value) {
        return publishPlan(value, DEFAULT_EVENT_SOURCE);
    }

    /** Appends a plan with an explicit non-sensitive source attribution. */
    public ServiceResult<MissionPlanRepository.VersionedMission> publishPlan(
            PlanVersion value, String eventSource) {
        Objects.requireNonNull(value, "plan version must not be null");
        String source = eventSource(eventSource);
        synchronized (writeLock) {
            MissionPlanRepository.VersionedMission mission = repository.findMission(value.missionId())
                    .orElse(null);
            if (mission == null) return rejected("MISSION_NOT_FOUND", "mission is not found");
            if (mission.status() == MissionStatus.COMPLETED) {
                return rejected("MISSION_COMPLETED", "completed mission cannot receive a plan");
            }
            if (mission.latestPlanVersion() != null
                    && value.version() <= mission.latestPlanVersion()) {
                return rejected("PLAN_VERSION_NOT_APPEND_ONLY",
                        "plan version must be newer than the stored version");
            }
            try {
                Instant now = now();
                EventEnvelope event = event(ControlPlaneEvent.Type.MISSION_UPDATED,
                        mission.value(), null, now, "mission.plan_published", source);
                MissionPlanRepository.VersionedMission updated = repository.insertPlan(value,
                        event, now.toEpochMilli());
                return publish(new ServiceResult<>(Outcome.CREATED, updated, null, null), event);
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<MissionPlanRepository.VersionedMission> confirmPlan(
            StableId missionId, long planVersion) {
        return confirmPlan(missionId, planVersion, DEFAULT_EVENT_SOURCE);
    }

    /** Confirms a plan with an explicit non-sensitive source attribution. */
    public ServiceResult<MissionPlanRepository.VersionedMission> confirmPlan(
            StableId missionId, long planVersion, String eventSource) {
        Objects.requireNonNull(missionId, "mission id must not be null");
        if (planVersion < 1) return rejected("PLAN_VERSION_INVALID", "plan version must be positive");
        String source = eventSource(eventSource);
        synchronized (writeLock) {
            MissionPlanRepository.VersionedMission mission = repository.findMission(missionId)
                    .orElse(null);
            if (mission == null) return rejected("MISSION_NOT_FOUND", "mission is not found");
            if (mission.status() == MissionStatus.CONFIRMED
                    && Long.valueOf(planVersion).equals(mission.confirmedPlanVersion())) {
                return new ServiceResult<>(Outcome.IDEMPOTENT, mission, null, null);
            }
            try {
                Instant now = now();
                EventEnvelope event = event(ControlPlaneEvent.Type.MISSION_UPDATED,
                        mission.value(), null, now, "mission.plan_confirmed", source);
                MissionPlanRepository.VersionedMission updated = repository.confirmPlan(missionId,
                        planVersion, event, now.toEpochMilli());
                return publish(new ServiceResult<>(Outcome.UPDATED, updated, null, null), event);
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /** Submits a fixed plan and creates a stable Run without starting a workflow thread. */
    public ServiceResult<RunRecord> startRun(StartRunRequest request) {
        Objects.requireNonNull(request, "run start request must not be null");
        return startRun(request, new StableId("run-" + UUID.randomUUID()));
    }

    /**
     * Canonical compatibility boundary for callers that already own a
     * durable run identity.  It never starts execution and never derives a
     * second workflow id; the supplied runId is the only persisted Run key.
     */
    public ServiceResult<RunRecord> startRun(StartRunRequest request, StableId runId) {
        Objects.requireNonNull(request, "run start request must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        synchronized (writeLock) {
            MissionPlanRepository.VersionedMission mission = repository.findMission(request.missionId())
                    .orElse(null);
            if (mission == null) return rejected("MISSION_NOT_FOUND", "mission is not found");
            if (mission.status() != MissionStatus.CONFIRMED
                    || !Long.valueOf(request.planVersion()).equals(mission.confirmedPlanVersion())) {
                return rejected("PLAN_NOT_CONFIRMED", "requested plan version is not confirmed");
            }
            PlanVersion plan = repository.findPlan(request.missionId(), request.planVersion())
                    .orElse(null);
            if (plan == null) return rejected("PLAN_VERSION_NOT_FOUND", "plan version is not found");
            OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> version =
                    organizationVersions.ensurePublishedVersion(mission.value().organizationId());
            if (!version.accepted()) {
                return rejected("ORGANIZATION_VERSION_NOT_AVAILABLE",
                        version.error() == null ? "organization version is not available"
                                : version.error().message());
            }
            PolicyVersionBindingSelection canonicalPolicy = resolveCanonicalPolicy(mission.value(), request);
            if (canonicalPolicy.rejected()) {
                return rejected(canonicalPolicy.code(), canonicalPolicy.message());
            }
            try {
                Instant now = now();
                EventEnvelope event = event(ControlPlaneEvent.Type.RUN_STARTED,
                        mission.value(), runId, now, "run.submitted", DEFAULT_EVENT_SOURCE);
                MissionPlanRepository.RunMutation mutation = repository.insertRun(mission.value(),
                        plan, runId, version.value().organizationVersionId(),
                        request.idempotencyKey(), event, now.toEpochMilli());
                if (!mutation.created()) {
                    return new ServiceResult<>(Outcome.IDEMPOTENT, mutation.run(), null, null);
                }
                if (canonicalPolicy.binding() != null) {
                    PolicyVersionApplicationService.ServiceResult<
                            com.ouisani.aios.core.controlplane.domain.resource.RunPolicyVersionBinding> bound =
                            policyVersions.bindRun(runId, canonicalPolicy.binding().bindingId(),
                                    request.boundBy());
                    if (!bound.accepted()) {
                        return rejected(bound.error() == null ? "RUN_POLICY_BINDING_REJECTED"
                                : bound.error().code(), bound.error() == null
                                ? "run policy binding was rejected" : bound.error().message());
                    }
                }
                return publish(new ServiceResult<>(Outcome.CREATED, mutation.run(), null, null), event);
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /**
     * Records a legacy Gateway observation against the canonical Run journal.
     * Timeline, outbox, derived Run status and Evidence are committed by the
     * same SQLite transaction; the old MissionManager is never consulted.
     */
    public ServiceResult<RunRecord> observeRun(MissionGateway.RunObservation observation) {
        Objects.requireNonNull(observation, "run observation must not be null");
        synchronized (writeLock) {
            try {
                FactWrite<RunRecord> written = SqliteTransaction.execute(database,
                        connection -> writeObservation(connection, observation));
                if (written.idempotent()) {
                    return new ServiceResult<>(Outcome.IDEMPOTENT, written.value(), null, null);
                }
                return publishAll(new ServiceResult<>(Outcome.CREATED, written.value(), null, null),
                        written.events());
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            } catch (RuntimeException failure) {
                return rejected("MISSION_RUN_OBSERVATION_FAILED",
                        "canonical run observation was not persisted");
            }
        }
    }

    /**
     * Records acceptance and completes the canonical Mission atomically with
     * its terminal Run timeline/evidence facts.  Repeating the same trace is
     * idempotent; changing the summary under that trace is a conflict.
     */
    public ServiceResult<RunRecord> acceptRun(MissionGateway.RunAcceptance acceptance) {
        Objects.requireNonNull(acceptance, "run acceptance must not be null");
        synchronized (writeLock) {
            try {
                FactWrite<RunRecord> written = SqliteTransaction.execute(database,
                        connection -> writeAcceptance(connection, acceptance));
                if (written.idempotent()) {
                    return new ServiceResult<>(Outcome.IDEMPOTENT, written.value(), null, null);
                }
                return publishAll(new ServiceResult<>(Outcome.UPDATED, written.value(), null, null),
                        written.events());
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            } catch (RuntimeException failure) {
                return rejected("MISSION_RUN_ACCEPTANCE_FAILED",
                        "canonical run acceptance was not persisted");
            }
        }
    }

    private FactWrite<RunRecord> writeObservation(java.sql.Connection connection,
                                                   MissionGateway.RunObservation observation)
            throws java.sql.SQLException {
        MissionPlanRepository.VersionedMission mission = requireMission(connection,
                observation.mission().missionId());
        RunRecord run = requireRun(connection, observation.runId());
        verifyRunScope(mission, run, observation.mission().missionId());

        StableId eventId = stableId("legacy-observation",
                observation.runId().value() + "|" + observation.traceId());
        Instant timestamp = now();
        String summary = safeSummary(observation.summary());
        RunFactState state = observationState(observation.status());
        EventEnvelope event = runFactEvent(eventId, state.eventType(), state.kind(),
                state.persistedStatus(), observation.status().name(), summary,
                observation.traceId(), mission.value(), run.runId(),
                observation.executorId(), timestamp,
                SqliteRunControlJournal.nextSequenceOnConnection(connection,
                        run.organizationId(), run.runId()));
        Optional<EventEnvelope> existing = SqliteRunControlJournal.findEventOnConnection(
                connection, eventId);
        if (existing.isPresent()) {
            if (!sameFact(existing.get(), event)) {
                throw new MissionPlanRepository.RepositoryException(
                        "RUN_OBSERVATION_CONFLICT", "observation trace already contains different facts");
            }
            return new FactWrite<>(run, List.of(), true);
        }
        if (isTerminal(run.status())) {
            throw new MissionPlanRepository.RepositoryException("RUN_TERMINAL",
                    "terminal Run cannot accept a new observation");
        }
        EvidenceRecord evidence = runEvidence(event, "LEGACY_RUN_OBSERVATION", summary);
        SqliteRunControlJournal.appendOnConnection(connection, event, evidence);
        RunRecord updated = requireRun(connection, run.runId());
        return new FactWrite<>(updated, List.of(event), false);
    }

    private FactWrite<RunRecord> writeAcceptance(java.sql.Connection connection,
                                                  MissionGateway.RunAcceptance acceptance)
            throws java.sql.SQLException {
        MissionPlanRepository.VersionedMission mission = requireMission(connection,
                acceptance.mission().missionId());
        RunRecord run = requireRun(connection, acceptance.runId());
        verifyRunScope(mission, run, acceptance.mission().missionId());

        StableId eventId = stableId("legacy-acceptance",
                acceptance.runId().value() + "|" + acceptance.traceId());
        Instant timestamp = now();
        String summary = safeSummary(acceptance.summary());
        EventEnvelope event = runFactEvent(eventId, ControlPlaneEvent.Type.RUN_COMPLETED,
                "run.completed", "SUCCEEDED", "SUCCEEDED", summary,
                acceptance.traceId(), mission.value(), run.runId(), null, timestamp,
                SqliteRunControlJournal.nextSequenceOnConnection(connection,
                        run.organizationId(), run.runId()));
        Optional<EventEnvelope> existing = SqliteRunControlJournal.findEventOnConnection(
                connection, eventId);
        if (existing.isPresent()) {
            if (!sameFact(existing.get(), event)) {
                throw new MissionPlanRepository.RepositoryException(
                        "RUN_ACCEPTANCE_CONFLICT", "acceptance trace already contains different facts");
            }
            return new FactWrite<>(run, List.of(), true);
        }
        if (run.status() == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.FAILED
                || run.status() == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.CANCELLED
                || run.status() == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.INTERRUPTED
                || run.status() == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.BLOCKED) {
            throw new MissionPlanRepository.RepositoryException("RUN_ACCEPTANCE_REJECTED",
                    "Run is not eligible for acceptance");
        }
        EventEnvelope missionEvent = new EventEnvelope(SchemaVersion.V1_0,
                stableId("legacy-mission-completed", acceptance.runId().value()
                        + "|" + acceptance.traceId()), ControlPlaneEvent.Type.MISSION_UPDATED,
                0, timestamp, acceptance.traceId(),
                new EventPayload.Data("mission.completed", Map.of(
                        "source", "legacy-mission-gateway",
                        "summary", summary)),
                mission.value().organizationId(), null, null, null,
                mission.value().resourceSpaceId(), mission.value().missionId(), null, null,
                mission.value().policySet().policySetId());
        MissionPlanRepository.VersionedMission completed = repository.completeMissionOnConnection(
                connection, mission.value().missionId(), missionEvent, timestamp.toEpochMilli());
        EvidenceRecord evidence = runEvidence(event, "LEGACY_RUN_ACCEPTANCE", summary);
        SqliteRunControlJournal.appendOnConnection(connection, event, evidence);
        RunRecord updated = requireRun(connection, run.runId());
        return new FactWrite<>(updated, List.of(missionEvent, event), false);
    }

    private MissionPlanRepository.VersionedMission requireMission(java.sql.Connection connection,
                                                                    StableId missionId)
            throws java.sql.SQLException {
        MissionPlanRepository.VersionedMission mission =
                MissionPlanRepository.findMissionOnConnection(connection, missionId);
        if (mission == null) throw new MissionPlanRepository.RepositoryException(
                "MISSION_NOT_FOUND", "mission is not found");
        return mission;
    }

    private RunRecord requireRun(java.sql.Connection connection, StableId runId)
            throws java.sql.SQLException {
        RunRecord run = MissionPlanRepository.findRunOnConnection(connection, runId);
        if (run == null) throw new MissionPlanRepository.RepositoryException(
                "RUN_NOT_FOUND", "run is not found");
        return run;
    }

    private static void verifyRunScope(MissionPlanRepository.VersionedMission mission,
                                       RunRecord run, StableId missionId) {
        if (!mission.value().missionId().equals(missionId)
                || !run.missionId().equals(missionId)
                || !run.organizationId().equals(mission.value().organizationId())) {
            throw new MissionPlanRepository.RepositoryException("RUN_SCOPE_MISMATCH",
                    "Run does not belong to the canonical Mission scope");
        }
    }

    private EventEnvelope runFactEvent(StableId eventId, ControlPlaneEvent.Type type,
                                       String kind, String phase, String observedStatus,
                                       String summary, String traceId, MissionSpec mission,
                                       StableId runId, StableId executorId, Instant timestamp,
                                       long sequence) {
        return new EventEnvelope(SchemaVersion.V1_0, eventId, type, sequence, timestamp,
                traceId, new EventPayload.Data(kind, Map.of(
                        "phase", phase,
                        "observedStatus", observedStatus,
                        "summary", summary,
                        "source", "legacy-mission-gateway")),
                mission.organizationId(), executorId, null, null, mission.resourceSpaceId(),
                mission.missionId(), runId, null, mission.policySet().policySetId());
    }

    private static EvidenceRecord runEvidence(EventEnvelope event, String kind, String summary) {
        return new EvidenceRecord(stableId("evidence", event.eventId().value()),
                event.organizationId(), event.runId(), null, null, null, null, null, null,
                null, null, kind, summary, event.timestamp(), EvidenceStatus.VERIFIED, null, null);
    }

    private static RunFactState observationState(MissionGateway.RunStatus status) {
        return switch (status) {
            case SUCCEEDED -> new RunFactState(ControlPlaneEvent.Type.RUN_COMPLETED,
                    "run.completed", "SUCCEEDED");
            case FAILED, REJECTED -> new RunFactState(ControlPlaneEvent.Type.RUN_COMPLETED,
                    "run.completed", "FAILED");
            case CANCELLED -> new RunFactState(ControlPlaneEvent.Type.RUN_CANCELLED,
                    "run.cancel", "CANCELLED");
            case STARTING, RUNNING, CANCEL_REQUESTED -> new RunFactState(
                    ControlPlaneEvent.Type.RUN_PROGRESS, "run.progress", "RUNNING");
        };
    }

    private static boolean isTerminal(com.ouisani.aios.core.controlplane.domain.mission.RunStatus status) {
        return status == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.SUCCEEDED
                || status == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.FAILED
                || status == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.CANCELLED
                || status == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.INTERRUPTED
                || status == com.ouisani.aios.core.controlplane.domain.mission.RunStatus.BLOCKED;
    }

    private static boolean sameFact(EventEnvelope left, EventEnvelope right) {
        return left.type() == right.type()
                && Objects.equals(left.traceId(), right.traceId())
                && Objects.equals(left.payload(), right.payload())
                && Objects.equals(left.organizationId(), right.organizationId())
                && Objects.equals(left.executorId(), right.executorId())
                && Objects.equals(left.resourceSpaceId(), right.resourceSpaceId())
                && Objects.equals(left.missionId(), right.missionId())
                && Objects.equals(left.runId(), right.runId())
                && Objects.equals(left.policySetId(), right.policySetId());
    }

    private static String safeSummary(String value) {
        String safe = EvidenceSanitizer.redact(value == null ? "" : value);
        if (safe.isBlank()) return "(empty summary)";
        return safe.length() <= 1000 ? safe : safe.substring(0, 1000);
    }

    private static StableId stableId(String prefix, String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 12; i++) hex.append(String.format("%02x", digest[i]));
            return new StableId(prefix + "-" + hex);
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private <T> ServiceResult<T> publishAll(ServiceResult<T> result, List<EventEnvelope> events) {
        DomainEventPublisher.PublishResult published = null;
        for (EventEnvelope event : events) {
            try {
                published = publisher.publish(event);
                if (published == null) {
                    published = new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.REJECTED, event.eventId(),
                            "publisher_returned_null");
                }
            } catch (RuntimeException failure) {
                published = new DomainEventPublisher.PublishResult(
                        DomainEventPublisher.Outcome.REJECTED, event.eventId(),
                        "publisher_exception");
            }
        }
        return result.withEventResult(published);
    }

    private record RunFactState(ControlPlaneEvent.Type eventType, String kind,
                                String persistedStatus) {
    }

    private record FactWrite<T>(T value, List<EventEnvelope> events, boolean idempotent) {
    }

    public Optional<MissionPlanRepository.VersionedMission> findMission(StableId missionId) {
        return repository.findMission(missionId);
    }

    public java.util.List<MissionPlanRepository.VersionedMission> findMissions(
            StableId organizationId) {
        return repository.findMissions(organizationId);
    }

    public Optional<PlanVersion> findPlan(StableId missionId, long version) {
        return repository.findPlan(missionId, version);
    }

    public java.util.List<PlanVersion> findPlans(StableId missionId) {
        return repository.findPlans(missionId);
    }

    public Optional<RunRecord> findRun(StableId runId) {
        return repository.findRun(runId);
    }

    public java.util.List<RunRecord> findRuns(StableId missionId) {
        return repository.findRuns(missionId);
    }

    public java.util.List<RunRecord> findAllRuns() {
        return repository.findAllRuns();
    }

    public java.util.List<RunRecord> findRunsForOrganization(StableId organizationId) {
        return repository.findRunsForOrganization(organizationId);
    }

    /** Exposes the same composition-owned version service to control-plane routes. */
    public OrganizationVersionApplicationService organizationVersions() {
        return organizationVersions;
    }

    /** Returns the mounted canonical policy service, if this is the server composition. */
    public Optional<PolicyVersionApplicationService> policyVersions() {
        return Optional.ofNullable(policyVersions);
    }

    /** Records a router-created AgentInstance without starting execution. */
    public ServiceResult<AgentInstanceRef> recordAgentInstance(StableId nodeId,
                                                               AgentInstanceRef instance,
                                                               String status) {
        Objects.requireNonNull(nodeId, "agent instance node id must not be null");
        Objects.requireNonNull(instance, "agent instance must not be null");
        Objects.requireNonNull(status, "agent instance status must not be null");
        synchronized (writeLock) {
            try {
                AgentInstanceRef stored = repository.insertAgentInstance(nodeId, instance,
                        status, now().toEpochMilli());
                return new ServiceResult<>(Outcome.CREATED, stored, null, null);
            } catch (MissionPlanRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    private ServiceError validateMissionRelation(MissionSpec value) {
        OrganizationRepository.VersionedOrganization organization = organizations
                .findOrganization(value.organizationId()).orElse(null);
        if (organization == null) return new ServiceError("ORGANIZATION_NOT_FOUND",
                "organization is not found");
        if (organization.value().status() != com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus.ACTIVE) {
            return new ServiceError("ORGANIZATION_NOT_ACTIVE", "organization is not active");
        }
        ResourceSpaceRepository.VersionedResourceSpace resource = resources
                .findResourceSpace(value.resourceSpaceId()).orElse(null);
        if (resource == null) return new ServiceError("RESOURCE_SPACE_NOT_FOUND",
                "resource space is not found");
        if (!resource.value().organizationId().equals(value.organizationId())) {
            return new ServiceError("RESOURCE_ORGANIZATION_MISMATCH",
                    "resource belongs to another organization");
        }
        ResourceSpaceRepository.VersionedPolicySet policy = resources
                .findPolicySet(value.policySet()).orElse(null);
        if (policy == null) return new ServiceError("POLICY_SET_NOT_FOUND",
                "policy set is not found");
        if (!policy.value().organizationId().equals(value.organizationId())) {
            return new ServiceError("POLICY_ORGANIZATION_MISMATCH",
                    "policy belongs to another organization");
        }
        if (!policy.value().resourceSpaceIds().contains(value.resourceSpaceId())) {
            return new ServiceError("POLICY_RESOURCE_NOT_BOUND",
                    "policy does not bind this resource space");
        }
        return null;
    }

    private EventEnvelope event(ControlPlaneEvent.Type type, MissionSpec mission,
                                StableId runId, Instant timestamp, String kind,
                                String source) {
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + UUID.randomUUID()), type,
                runId == null ? 0 : 1, timestamp, source,
                new EventPayload.Data(kind, Map.of("missionId", mission.missionId().value(),
                        "source", source)),
                mission.organizationId(), null, null, null, mission.resourceSpaceId(),
                mission.missionId(), runId, null, mission.policySet().policySetId());
    }

    private static String eventSource(String value) {
        String source = Objects.requireNonNull(value, "event source must not be null");
        if (source.isBlank() || !source.equals(source.trim()) || source.length() > 256
                || source.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("event source is invalid");
        }
        return source;
    }

    private Instant now() {
        Instant value = clock.instant();
        if (value.isBefore(Instant.EPOCH)) throw new IllegalStateException("clock returned a negative timestamp");
        return value;
    }

    private PolicyVersionBindingSelection resolveCanonicalPolicy(MissionSpec mission,
                                                                  StartRunRequest request) {
        if (policyVersions == null) return PolicyVersionBindingSelection.none();
        var matchingBindings = request.policyBindingId() == null
                ? policyVersions.findBindings(mission.organizationId(), mission.policySet())
                : List.<com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding>of();
        var binding = request.policyBindingId() == null
                ? matchingBindings.size() == 1 ? matchingBindings.getFirst() : null
                : policyVersions.findBinding(request.policyBindingId()).orElse(null);
        if (request.policyBindingId() == null && matchingBindings.size() > 1) {
            return PolicyVersionBindingSelection.rejected("POLICY_BINDING_AMBIGUOUS",
                    "multiple canonical policy bindings match; the Run must select one explicitly");
        }
        if (request.policyBindingId() != null && binding == null) {
            return PolicyVersionBindingSelection.rejected("POLICY_BINDING_NOT_FOUND",
                    "requested canonical policy binding is not found");
        }
        if (binding == null) {
            if (requireCanonicalPolicy) {
                return PolicyVersionBindingSelection.rejected("POLICY_BINDING_REQUIRED",
                        "the canonical control-plane composition requires a published policy binding");
            }
            // Compatibility boundary: a legacy P1 PolicySet can still be read
            // and submitted, but it is explicitly not claimed as a P2
            // canonical PolicyVersion binding.
            return PolicyVersionBindingSelection.none();
        }
        if (!binding.organizationId().equals(mission.organizationId())
                || !binding.policySet().equals(mission.policySet())) {
            return PolicyVersionBindingSelection.rejected("POLICY_BINDING_SCOPE_MISMATCH",
                    "canonical policy binding does not match the mission scope");
        }
        var version = policyVersions.find(binding.policySet()).orElse(null);
        if (version == null || !version.published()
                || !version.validationDigest().equals(binding.validationDigest())) {
            return PolicyVersionBindingSelection.rejected("POLICY_VERSION_NOT_PUBLISHED",
                    "canonical run policy must reference the unchanged published version");
        }
        return PolicyVersionBindingSelection.of(binding);
    }

    private record PolicyVersionBindingSelection(
            com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding binding,
            String code, String message) {
        static PolicyVersionBindingSelection none() {
            return new PolicyVersionBindingSelection(null, null, null);
        }

        static PolicyVersionBindingSelection of(
                com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding binding) {
            return new PolicyVersionBindingSelection(binding, null, null);
        }

        static PolicyVersionBindingSelection rejected(String code, String message) {
            return new PolicyVersionBindingSelection(null, code, message);
        }

        boolean rejected() {
            return code != null;
        }
    }

    private <T> ServiceResult<T> publish(ServiceResult<T> result, EventEnvelope event) {
        DomainEventPublisher.PublishResult published;
        try {
            published = publisher.publish(event);
            if (published == null) {
                published = new DomainEventPublisher.PublishResult(
                        DomainEventPublisher.Outcome.REJECTED, event.eventId(),
                        "publisher_returned_null");
            }
        } catch (RuntimeException failure) {
            published = new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED, event.eventId(),
                    "publisher_exception");
        }
        return result.withEventResult(published);
    }

    private static <T> ServiceResult<T> rejected(MissionPlanRepository.RepositoryException failure) {
        Outcome outcome = failure.code().contains("CONFLICT")
                || failure.code().contains("VERSION") ? Outcome.CONFLICT
                : failure.code().endsWith("_NOT_FOUND") ? Outcome.NOT_FOUND : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null,
                new ServiceError(failure.code(), failure.getMessage()), null);
    }

    private static <T> ServiceResult<T> rejected(ServiceError error) {
        Outcome outcome = error.code().endsWith("_NOT_FOUND")
                ? Outcome.NOT_FOUND : error.code().contains("CONFLICT")
                || error.code().contains("VERSION") ? Outcome.CONFLICT : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null, error, null);
    }

    private static <T> ServiceResult<T> rejected(String code, String message) {
        return rejected(new ServiceError(code, message));
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        IDEMPOTENT,
        CONFLICT,
        NOT_FOUND,
        REJECTED
    }

    public record ServiceError(String code, String message) {
        public ServiceError {
            if (code == null || code.isBlank() || !code.matches("[A-Za-z0-9_:-]+")) {
                throw new IllegalArgumentException("error code is invalid");
            }
            message = Objects.requireNonNull(message, "error message must not be null");
        }
    }

    public record ServiceResult<T>(Outcome outcome, T value, ServiceError error,
                                   DomainEventPublisher.PublishResult eventResult) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome, "outcome must not be null");
            if ((outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.IDEMPOTENT) && value == null) {
                throw new IllegalArgumentException("accepted result needs a value");
            }
        }

        private ServiceResult<T> withEventResult(DomainEventPublisher.PublishResult result) {
            return new ServiceResult<>(outcome, value, error, result);
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.IDEMPOTENT;
        }
    }

    public record StartRunRequest(StableId missionId, long planVersion, String idempotencyKey,
                                  StableId policyBindingId, String boundBy) {
        public StartRunRequest(StableId missionId, long planVersion, String idempotencyKey) {
            this(missionId, planVersion, idempotencyKey, null, "mission-application-service");
        }

        public StartRunRequest {
            missionId = Objects.requireNonNull(missionId, "mission id must not be null");
            if (planVersion < 1) throw new IllegalArgumentException("plan version must be positive");
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "idempotency key must not be null");
            if (idempotencyKey.isBlank() || !idempotencyKey.equals(idempotencyKey.trim())
                    || !idempotencyKey.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
                throw new IllegalArgumentException("idempotency key is invalid");
            }
            if (boundBy == null || boundBy.isBlank() || !boundBy.equals(boundBy.trim())) {
                throw new IllegalArgumentException("run policy boundBy is invalid");
            }
        }
    }
}
