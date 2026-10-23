package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.health.ExecutorHealthFact;
import com.ouisani.aios.core.controlplane.domain.health.ExecutorHealthState;
import com.ouisani.aios.core.controlplane.domain.health.HeartbeatWindow;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Application boundary for Executor liveness.
 *
 * <p>The durable health fact is the authority for the three-state monitor
 * (HEALTHY/SUSPECT/OFFLINE).  The older ExecutorRegistry remains the
 * compatibility projection used by routing: HEALTHY maps to AVAILABLE,
 * SUSPECT to DEGRADED, and OFFLINE to OFFLINE.  A monitor transition never
 * starts an adapter and a recovery heartbeat never reactivates an old lease.</p>
 */
public final class ExecutorHealthService {

    private final ExecutorRegistry registry;
    private final ExecutorHealthRepository healthFacts;
    private final IncidentRepository incidents;
    private final RuntimeAgentLeaseRepository runtimeLeases;
    private final DomainEventPublisher publisher;
    private final Clock wallClock;
    private final HeartbeatWindow window;
    private final MonotonicTimeSource monotonicTime;
    private final String clockDomainId;
    private final Object monitorLock = new Object();

    public ExecutorHealthService(ExecutorRegistry registry,
                                 ExecutorHealthRepository healthFacts,
                                 IncidentRepository incidents,
                                 RuntimeAgentLeaseRepository runtimeLeases,
                                 DomainEventPublisher publisher,
                                 Clock wallClock,
                                 HeartbeatWindow window) {
        this(registry, healthFacts, incidents, runtimeLeases, publisher, wallClock, window,
                systemMonotonicTime(), "process-" + UUID.randomUUID());
    }

    /** Deterministic constructor used by offline tests and local monitoring fixtures. */
    public ExecutorHealthService(ExecutorRegistry registry,
                                 ExecutorHealthRepository healthFacts,
                                 IncidentRepository incidents,
                                 RuntimeAgentLeaseRepository runtimeLeases,
                                 DomainEventPublisher publisher,
                                 Clock wallClock,
                                 HeartbeatWindow window,
                                 MonotonicTimeSource monotonicTime,
                                 String clockDomainId) {
        this.registry = Objects.requireNonNull(registry, "executor registry must not be null");
        this.healthFacts = Objects.requireNonNull(healthFacts, "health repository must not be null");
        this.incidents = Objects.requireNonNull(incidents, "incident repository must not be null");
        this.runtimeLeases = Objects.requireNonNull(runtimeLeases,
                "runtime lease repository must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.wallClock = Objects.requireNonNull(wallClock, "wall clock must not be null");
        this.window = Objects.requireNonNull(window, "heartbeat window must not be null");
        this.monotonicTime = Objects.requireNonNull(monotonicTime,
                "monotonic time source must not be null");
        this.clockDomainId = requiredClockDomain(clockDomainId);
    }

    public HeartbeatResult heartbeat(HeartbeatRequest request) {
        Objects.requireNonNull(request, "heartbeat request must not be null");
        synchronized (monitorLock) {
            Instant observedAt = request.observedAt() == null ? wallClock.instant()
                    : request.observedAt();
            long observedMonotonic = request.observedMonotonic() == null
                    ? nonNegative(monotonicTime.nowNanos()) : request.observedMonotonic();
            String domain = request.clockDomainId() == null
                    ? clockDomainId : requiredClockDomain(request.clockDomainId());
            validateHeartbeatTime(observedAt, observedMonotonic);

            Optional<ExecutorRegistry.ExecutorSnapshot> snapshot = registry.find(request.executorId());
            if (snapshot.isEmpty()) {
                return HeartbeatResult.rejected("EXECUTOR_NOT_FOUND", null, null, List.of());
            }
            ExecutorHealthState targetState = toHealthState(request.reportedStatus());
            ExecutorStatus targetRegistryStatus = toRegistryStatus(targetState,
                    request.reportedStatus());
            ExecutorStatus currentRegistryStatus = snapshot.get().registration().status();
            if (currentRegistryStatus != targetRegistryStatus
                    && !currentRegistryStatus.canTransitionTo(targetRegistryStatus)) {
                return HeartbeatResult.rejected("ILLEGAL_STATUS_TRANSITION", null, null, List.of());
            }

            ExecutorHealthFact before = healthFacts.find(request.executorId()).orElse(null);
            if (before != null && before.clockDomainId().equals(domain)
                    && observedMonotonic <= before.lastObservedMonotonic()) {
                return new HeartbeatResult(Outcome.STALE, before, before.state(),
                        "HEARTBEAT_OUT_OF_ORDER", List.of(), null);
            }
            ExecutorHealthRepository.HeartbeatResult persisted = healthFacts.recordHeartbeat(
                    new ExecutorHealthRepository.HeartbeatObservation(request.executorId(),
                            observedMonotonic, observedAt, domain, targetState,
                            request.reasonCode()));
            if (persisted.outcome() == ExecutorHealthRepository.Outcome.STALE) {
                return new HeartbeatResult(Outcome.STALE, persisted.fact(), persisted.previousState(),
                        persisted.reasonCode(), List.of(), null);
            }
            if (!isAccepted(persisted.outcome())) {
                return new HeartbeatResult(Outcome.REJECTED, persisted.fact(), persisted.previousState(),
                        persisted.reasonCode(), List.of(), null);
            }

            long registryObservedAt = strictlyAfter(observedMonotonic, snapshot.get().observedAt());
            ExecutorRegistry.HealthResult registryResult = registry.heartbeat(
                    new ExecutorRegistry.HealthUpdate(request.executorId(), registryObservedAt,
                            targetRegistryStatus, request.reasonCode()));
            if (!registryResult.accepted() && registryResult.outcome() != ExecutorRegistry.Outcome.STALE) {
                return new HeartbeatResult(Outcome.REJECTED, persisted.fact(), persisted.previousState(),
                        "REGISTRY_HEALTH_UPDATE_REJECTED", List.of(), null);
            }
            IncidentBatch incidentBatch = incidentsForTransition(persisted.previousState(),
                    persisted.fact(), observedAt);
            return new HeartbeatResult(persisted.outcome() == ExecutorHealthRepository.Outcome.CREATED
                    ? Outcome.CREATED : Outcome.UPDATED, persisted.fact(), persisted.previousState(),
                    persisted.reasonCode(), incidentBatch.incidents(), incidentBatch.offlineImpact());
        }
    }

    /** Evaluates all durable facts using the configured monotonic process clock. */
    public EvaluationResult evaluateMissing() {
        return evaluateMissing(nonNegative(monotonicTime.nowNanos()), wallClock.instant(), clockDomainId);
    }

    /** Explicit clock input makes boundary and restart behaviour reproducible in tests. */
    public EvaluationResult evaluateMissing(long nowMonotonic, Instant wallNow,
                                             String observedClockDomainId) {
        if (nowMonotonic < 0) throw new IllegalArgumentException("monitor tick must not be negative");
        Objects.requireNonNull(wallNow, "monitor wall time must not be null");
        String domain = requiredClockDomain(observedClockDomainId);
        validateWallTime(wallNow, "monitor wall time");
        synchronized (monitorLock) {
            List<HealthTransition> transitions = new ArrayList<>();
            for (ExecutorHealthFact current : healthFacts.findAll()) {
                long elapsed = elapsedSince(current, nowMonotonic, wallNow, domain);
                ExecutorHealthState desired = window.stateAfter(elapsed);
                if (desired == current.state() || !isWorsening(current.state(), desired)) continue;
                ExecutorHealthRepository.TransitionResult changed = healthFacts.transition(
                        new ExecutorHealthRepository.TransitionCommand(current.executorId(), desired,
                                current.version(), wallNow, reasonFor(desired)));
                if (changed.outcome() != ExecutorHealthRepository.Outcome.UPDATED) continue;
                applyRegistryState(current.executorId(), desired, wallNow, nowMonotonic,
                        reasonFor(desired));
                IncidentBatch batch = incidentsForTransition(current.state(), changed.fact(), wallNow);
                transitions.add(new HealthTransition(changed.fact(), elapsed, desired,
                        elapsedBasis(current, domain), batch.incidents(), batch.offlineImpact()));
            }
            return new EvaluationResult(transitions);
        }
    }

    public Optional<ExecutorHealthFact> find(StableId executorId) {
        return healthFacts.find(executorId);
    }

    public List<ExecutorHealthFact> findAll() {
        return healthFacts.findAll();
    }

    public IncidentRepository.MutationResult acknowledge(StableId organizationId,
                                                           StableId incidentId,
                                                           String operator,
                                                           Instant acknowledgedAt) {
        IncidentRepository.MutationResult result = incidents.acknowledge(
                new IncidentRepository.AcknowledgeCommand(organizationId, incidentId,
                        operator, acknowledgedAt));
        if (publishesLifecycleEvent(result) && result.value() != null) publishIncident(result.value(),
                ControlPlaneEvent.Type.INCIDENT_ACKNOWLEDGED, "incident.acknowledged");
        return result;
    }

    public IncidentRepository.MutationResult resolve(StableId organizationId,
                                                       StableId incidentId,
                                                       Instant resolvedAt) {
        IncidentRepository.MutationResult result = incidents.resolve(
                new IncidentRepository.ResolveCommand(organizationId, incidentId, resolvedAt));
        if (publishesLifecycleEvent(result) && result.value() != null) publishIncident(result.value(),
                ControlPlaneEvent.Type.INCIDENT_RESOLVED, "incident.resolved");
        return result;
    }

    private IncidentBatch incidentsForTransition(ExecutorHealthState previous,
                                                  ExecutorHealthFact fact,
                                                  Instant observedAt) {
        if (previous == fact.state()
                || (previous != null && !isWorsening(previous, fact.state()))) {
            return new IncidentBatch(List.of(), null);
        }
        IncidentSeverity severity = fact.state() == ExecutorHealthState.OFFLINE
                ? IncidentSeverity.CRITICAL : IncidentSeverity.WARNING;
        IncidentType type = fact.state() == ExecutorHealthState.OFFLINE
                ? IncidentType.EXECUTOR_OFFLINE : IncidentType.EXECUTOR_HEARTBEAT_MISSED;
        RuntimeAgentLeaseRepository.OfflineImpact offlineImpact = null;
        List<StableId> executorEvidenceRefs = List.of();
        if (fact.state() == ExecutorHealthState.OFFLINE) {
            offlineImpact = runtimeLeases.markExecutorUnavailable(fact.executorId(), observedAt,
                    fact.state().name());
            executorEvidenceRefs = offlineImpact.affected().stream()
                    .map(RuntimeAgentLeaseRepository.OfflineAffectedExecution::evidenceRef)
                    .filter(Objects::nonNull)
                    .toList();
        }
        IncidentRepository.MutationResult executorIncident = incidents.openOrUpdate(
                new IncidentRepository.OpenCommand(
                        new StableId("incident-" + UUID.randomUUID()),
                        "executor/" + fact.executorId().value() + "/heartbeat",
                        type, severity,
                        new IncidentImpact(null, null, fact.executorId(), null,
                                "heartbeat:" + fact.state().name()),
                        executorEvidenceRefs,
                        fact.state() == ExecutorHealthState.OFFLINE
                                ? "暂停新 Lease，并由操作员决定是否重新分配"
                                : "检查 Executor 心跳与网络可达性",
                        observedAt));
        List<Incident> opened = new ArrayList<>();
        if (publishesLifecycleEvent(executorIncident) && executorIncident.value() != null) {
            opened.add(executorIncident.value());
            publishIncident(executorIncident.value(),
                    executorIncident.outcome() == IncidentRepository.Outcome.CREATED
                            ? ControlPlaneEvent.Type.INCIDENT_OPENED
                            : ControlPlaneEvent.Type.INCIDENT_UPDATED,
                    executorIncident.outcome() == IncidentRepository.Outcome.CREATED
                            ? "incident.opened" : "incident.updated");
        }

        if (offlineImpact != null) {
            for (RuntimeAgentLeaseRepository.OfflineAffectedExecution execution
                    : offlineImpact.affected()) {
                IncidentRepository.MutationResult nodeIncident = incidents.openOrUpdate(
                        new IncidentRepository.OpenCommand(
                                new StableId("incident-" + UUID.randomUUID()),
                                "run/" + execution.runId().value() + "/node/"
                                        + execution.nodeId().value() + "/executor-offline",
                                IncidentType.NODE_WAITING_RECOVERY, IncidentSeverity.HIGH,
                                new IncidentImpact(execution.organizationId(), execution.runId(),
                                        execution.executorId(), execution.nodeId(),
                                        execution.agentInstanceId(), execution.leaseId(),
                                        "lease:" + execution.leaseId().value()),
                                execution.evidenceRef() == null
                                        ? List.of() : List.of(execution.evidenceRef()),
                                "旧 Lease 已失效；仅允许重新路由或人工恢复决定",
                                observedAt));
                if (publishesLifecycleEvent(nodeIncident) && nodeIncident.value() != null) {
                    opened.add(nodeIncident.value());
                    publishIncident(nodeIncident.value(),
                            nodeIncident.outcome() == IncidentRepository.Outcome.CREATED
                                    ? ControlPlaneEvent.Type.INCIDENT_OPENED
                                    : ControlPlaneEvent.Type.INCIDENT_UPDATED,
                            nodeIncident.outcome() == IncidentRepository.Outcome.CREATED
                                    ? "incident.opened" : "incident.updated");
                }
            }
        }
        return new IncidentBatch(List.copyOf(opened), offlineImpact);
    }

    private void applyRegistryState(StableId executorId, ExecutorHealthState target,
                                    Instant observedAt, long monitorTick, String reason) {
        ExecutorRegistry.ExecutorSnapshot current = registry.find(executorId).orElse(null);
        if (current == null) return;
        ExecutorStatus targetStatus = toRegistryStatus(target, null);
        if (current.registration().status() == targetStatus) return;
        if (!current.registration().status().canTransitionTo(targetStatus)) return;
        long observed = strictlyAfter(nonNegative(monitorTick), current.observedAt());
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(executorId, observed, targetStatus, reason));
    }

    private static long elapsedSince(ExecutorHealthFact fact, long nowMonotonic,
                                     Instant wallNow, String domain) {
        if (fact.clockDomainId().equals(domain)) {
            if (nowMonotonic <= fact.lastObservedMonotonic()) return 0;
            return nowMonotonic - fact.lastObservedMonotonic();
        }
        Duration duration = Duration.between(fact.lastHeartbeatAt(), wallNow);
        if (duration.isNegative()) return 0;
        try {
            return duration.toNanos();
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static String elapsedBasis(ExecutorHealthFact fact, String domain) {
        return fact.clockDomainId().equals(domain) ? "MONOTONIC" : "WALL_CLOCK_AFTER_RESTART";
    }

    private static boolean isWorsening(ExecutorHealthState before, ExecutorHealthState after) {
        if (before == null) return true;
        return before == ExecutorHealthState.HEALTHY
                ? after == ExecutorHealthState.SUSPECT || after == ExecutorHealthState.OFFLINE
                : before == ExecutorHealthState.SUSPECT && after == ExecutorHealthState.OFFLINE;
    }

    private static String reasonFor(ExecutorHealthState state) {
        return state == ExecutorHealthState.SUSPECT ? "HEARTBEAT_WINDOW_SUSPECT"
                : "HEARTBEAT_WINDOW_OFFLINE";
    }

    private void publishIncident(Incident incident, ControlPlaneEvent.Type type, String kind) {
        IncidentImpact impact = incident.impact();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("incidentId", incident.incidentId().value());
        fields.put("incidentKey", incident.incidentKey());
        fields.put("incidentType", incident.type().name());
        fields.put("severity", incident.severity().name());
        fields.put("status", incident.status().name());
        if (impact.organizationId() != null) fields.put("organizationId", impact.organizationId().value());
        if (impact.runId() != null) fields.put("runId", impact.runId().value());
        if (impact.executorId() != null) fields.put("executorId", impact.executorId().value());
        if (impact.nodeId() != null) fields.put("nodeId", impact.nodeId().value());
        if (impact.currentAction() != null) fields.put("currentAction", impact.currentAction());
        fields.put("recommendedAction", incident.recommendedAction());
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + UUID.randomUUID()), type, 0, incident.lastObservedAt(),
                "incident-center", new EventPayload.Data(kind, fields),
                impact.organizationId(), impact.executorId(), null, null, null, null, null,
                impact.nodeId(), null);
        try {
            publisher.publish(event);
        } catch (RuntimeException ignored) {
            // The durable Incident row is authoritative; a transient legacy
            // subscriber cannot make an incident disappear or become healthy.
        }
    }

    private static ExecutorHealthState toHealthState(ExecutorStatus status) {
        if (status == null || status == ExecutorStatus.AVAILABLE) return ExecutorHealthState.HEALTHY;
        return switch (status) {
            case DEGRADED -> ExecutorHealthState.SUSPECT;
            case OFFLINE, QUARANTINED, DISABLED -> ExecutorHealthState.OFFLINE;
            case REGISTERING -> throw new IllegalArgumentException(
                    "heartbeat cannot report REGISTERING");
            case AVAILABLE -> ExecutorHealthState.HEALTHY;
        };
    }

    private static ExecutorStatus toRegistryStatus(ExecutorHealthState state,
                                                     ExecutorStatus requested) {
        if (requested == ExecutorStatus.QUARANTINED || requested == ExecutorStatus.DISABLED) {
            return requested;
        }
        return switch (state) {
            case HEALTHY -> ExecutorStatus.AVAILABLE;
            case SUSPECT -> ExecutorStatus.DEGRADED;
            case OFFLINE -> ExecutorStatus.OFFLINE;
        };
    }

    private static boolean isAccepted(ExecutorHealthRepository.Outcome outcome) {
        return outcome == ExecutorHealthRepository.Outcome.CREATED
                || outcome == ExecutorHealthRepository.Outcome.UPDATED
                || outcome == ExecutorHealthRepository.Outcome.IDEMPOTENT;
    }

    private static boolean publishesLifecycleEvent(IncidentRepository.MutationResult result) {
        return result != null && result.eventPersisted();
    }

    private static long strictlyAfter(long candidate, long previous) {
        long safeCandidate = nonNegative(candidate);
        if (safeCandidate > previous) return safeCandidate;
        if (previous == Long.MAX_VALUE) return Long.MAX_VALUE;
        return previous + 1;
    }

    private static long nonNegative(long value) {
        if (value >= 0) return value;
        if (value == Long.MIN_VALUE) return 0;
        return Math.abs(value);
    }

    private static void validateHeartbeatTime(Instant observedAt, long observedMonotonic) {
        validateWallTime(observedAt, "heartbeat wall time");
        if (observedMonotonic < 0) {
            throw new IllegalArgumentException("heartbeat monotonic time must not be negative");
        }
    }

    private static void validateWallTime(Instant value, String field) {
        if (value.toEpochMilli() < 0) throw new IllegalArgumentException(field + " must not be negative");
    }

    private static String requiredClockDomain(String value) {
        String result = Objects.requireNonNull(value, "clock domain id must not be null").trim();
        if (result.isBlank() || !result.equals(value)
                || !result.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new IllegalArgumentException("clock domain id is invalid");
        }
        return result;
    }

    private static MonotonicTimeSource systemMonotonicTime() {
        return System::nanoTime;
    }

    @FunctionalInterface
    public interface MonotonicTimeSource {
        long nowNanos();
    }

    public record HeartbeatRequest(StableId executorId,
                                   Long observedMonotonic,
                                   Instant observedAt,
                                   String clockDomainId,
                                   ExecutorStatus reportedStatus,
                                   String reasonCode) {
        public HeartbeatRequest {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            if (observedMonotonic != null && observedMonotonic < 0) {
                throw new IllegalArgumentException("heartbeat monotonic time must not be negative");
            }
            if (observedAt != null) validateWallTime(observedAt, "heartbeat wall time");
            if (clockDomainId != null) clockDomainId = requiredClockDomain(clockDomainId);
            if (reportedStatus == ExecutorStatus.REGISTERING) {
                throw new IllegalArgumentException("heartbeat cannot report REGISTERING");
            }
            if (reasonCode != null && !reasonCode.isBlank()
                    && !reasonCode.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
                throw new IllegalArgumentException("heartbeat reason code is invalid");
            }
        }

        public HeartbeatRequest(StableId executorId, long observedMonotonic, Instant observedAt,
                                String clockDomainId, ExecutorStatus reportedStatus,
                                String reasonCode) {
            this(executorId, Long.valueOf(observedMonotonic), observedAt, clockDomainId,
                    reportedStatus, reasonCode);
        }
    }

    public enum Outcome {
        CREATED, UPDATED, STALE, REJECTED, NOT_FOUND, CONFLICT
    }

    public record HeartbeatResult(Outcome outcome, ExecutorHealthFact fact,
                                  ExecutorHealthState previousState, String reasonCode,
                                  List<Incident> incidents,
                                  RuntimeAgentLeaseRepository.OfflineImpact offlineImpact) {
        public HeartbeatResult {
            outcome = Objects.requireNonNull(outcome, "heartbeat outcome must not be null");
            reasonCode = reasonCode == null ? "" : reasonCode;
            incidents = List.copyOf(incidents == null ? List.of() : incidents);
        }

        static HeartbeatResult rejected(String reason, ExecutorHealthFact fact,
                                        ExecutorHealthState previous, List<Incident> incidents) {
            return new HeartbeatResult(Outcome.REJECTED, fact, previous, reason, incidents, null);
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED;
        }
    }

    public record HealthTransition(ExecutorHealthFact fact, long elapsedNanos,
                                   ExecutorHealthState state, String elapsedBasis,
                                   List<Incident> incidents,
                                   RuntimeAgentLeaseRepository.OfflineImpact offlineImpact) {
        public HealthTransition {
            fact = Objects.requireNonNull(fact, "health fact must not be null");
            state = Objects.requireNonNull(state, "health state must not be null");
            elapsedBasis = Objects.requireNonNull(elapsedBasis, "elapsed basis must not be null");
            incidents = List.copyOf(incidents == null ? List.of() : incidents);
        }
    }

    public record EvaluationResult(List<HealthTransition> transitions) {
        public EvaluationResult {
            transitions = List.copyOf(transitions == null ? List.of() : transitions);
        }

        public int transitionCount() {
            return transitions.size();
        }
    }

    private record IncidentBatch(List<Incident> incidents,
                                 RuntimeAgentLeaseRepository.OfflineImpact offlineImpact) {
    }
}
