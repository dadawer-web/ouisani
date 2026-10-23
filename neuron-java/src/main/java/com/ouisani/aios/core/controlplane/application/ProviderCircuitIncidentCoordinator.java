package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.llm.ProviderCallContext;
import com.ouisani.aios.core.llm.ProviderCircuitBreaker;
import com.ouisani.aios.core.llm.ProviderCircuitKey;
import com.ouisani.aios.core.llm.ProviderCircuitSnapshot;
import com.ouisani.aios.core.llm.ProviderFailureCategory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bridges provider circuit transitions to the durable Incident and Run/Node
 * facts.  It never starts recovery, retries a request or invokes OmniMother.
 */
public final class ProviderCircuitIncidentCoordinator implements ProviderCircuitBreaker.Listener {
    private final IncidentRepository incidents;
    private final RuntimeStateRepository runtimeStates;
    private final RunControlJournal journal;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Map<String, Object> affectedNodeLocks = new ConcurrentHashMap<>();

    public ProviderCircuitIncidentCoordinator(IncidentRepository incidents,
                                              RuntimeStateRepository runtimeStates,
                                              RunControlJournal journal,
                                              DomainEventPublisher publisher,
                                              Clock clock) {
        this.incidents = Objects.requireNonNull(incidents, "incident repository must not be null");
        this.runtimeStates = Objects.requireNonNull(runtimeStates,
                "runtime state repository must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "provider circuit clock must not be null");
    }

    @Override
    public void onOpened(ProviderCircuitSnapshot snapshot, ProviderCallContext context) {
        IncidentRepository.MutationResult result = incidents.openOrUpdate(
                new IncidentRepository.OpenCommand(
                        providerIncidentId(snapshot.key()), providerIncidentKey(snapshot.key()),
                        IncidentType.PROVIDER_CIRCUIT_OPEN,
                        severity(snapshot.lastFailureCategory()),
                        new IncidentImpact(null, null, null, null, null, null,
                                "provider-circuit:" + snapshot.key().stableValue(),
                                snapshot.key().stableValue()),
                        List.of(), recommendation(snapshot.lastFailureCategory()),
                        snapshot.updatedAt()));
        if (result.value() != null && result.eventPersisted()) {
            publishIncident(result.value(), result.outcome() == IncidentRepository.Outcome.CREATED
                    ? ControlPlaneEvent.Type.INCIDENT_OPENED
                    : ControlPlaneEvent.Type.INCIDENT_UPDATED);
        }
    }

    @Override
    public void onAffected(ProviderCircuitSnapshot snapshot, ProviderCallContext context) {
        if (context == null || context.nodeId() == null) return;
        String scope = context.organizationId().value() + "/" + context.runId().value()
                + "/" + context.nodeId().value();
        Object lock = affectedNodeLocks.computeIfAbsent(scope, ignored -> new Object());
        try {
            synchronized (lock) {
                Optional<RuntimeStateRepository.NodeStateSnapshot> current = runtimeStates.findNode(
                        context.organizationId(), context.runId(), context.nodeId());
                if (current.isEmpty() || current.get().state().terminal()
                        || current.get().state() == NodeRunLifecycleState.WAITING_PROVIDER) return;

                Instant observedAt = snapshot.updatedAt().isAfter(clock.instant())
                        ? snapshot.updatedAt() : clock.instant();
                IncidentRepository.MutationResult affectedIncident = incidents.openOrUpdate(
                        new IncidentRepository.OpenCommand(
                                affectedIncidentId(snapshot.key(), context),
                                affectedIncidentKey(snapshot.key(), context),
                                IncidentType.PROVIDER_CIRCUIT_OPEN,
                                severity(snapshot.lastFailureCategory()),
                                new IncidentImpact(context.organizationId(), context.runId(),
                                        context.executorId(), context.nodeId(),
                                        context.agentInstanceId(), null,
                                        context.actionId() == null
                                                ? context.operation() : context.actionId().value(),
                                        snapshot.key().stableValue()),
                                List.of(), recommendation(snapshot.lastFailureCategory()),
                                observedAt));
                // Do not claim a node is waiting if its scoped Incident could
                // not be recorded.  The global provider Incident remains the
                // operator-level signal, while this scoped fact is what lets
                // the Run UI deep-link to the affected node.
                if (!affectedIncident.accepted()) return;
                for (int attempt = 0; attempt < 3; attempt++) {
                    long sequence = journal.nextSequence(context.organizationId(), context.runId());
                    StableId eventId = new StableId("provider-wait-event-"
                            + digest(context.organizationId().value() + ":" + context.runId().value()
                            + ":" + context.nodeId().value() + ":" + sequence));
                    Map<String, String> fields = new LinkedHashMap<>();
                    fields.put("state", NodeRunLifecycleState.WAITING_PROVIDER.name());
                    fields.put("reasonCode", "PROVIDER_CIRCUIT_OPEN");
                    fields.put("providerKey", snapshot.key().stableValue());
                    fields.put("providerCategory", category(snapshot.lastFailureCategory()));
                    fields.put("retryAt", snapshot.retryAt().toString());
                    fields.put("retryAfterMillis", Long.toString(snapshot.remainingMillis(observedAt)));
                    fields.put("requestId", snapshot.lastProviderRequestId() == null
                            ? "" : snapshot.lastProviderRequestId());
                    EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0, eventId,
                            ControlPlaneEvent.Type.ERROR, sequence, observedAt,
                            "provider-circuit:" + digest(snapshot.key().stableValue()),
                            new EventPayload.Data("provider.waiting", fields),
                            context.organizationId(), context.executorId(), context.agentProfileId(),
                            context.agentInstanceId(), context.resourceSpaceId(), context.missionId(),
                            context.runId(), context.nodeId(), null);
                    EvidenceRecord evidence = new EvidenceRecord(
                            new StableId("provider-wait-evidence-" + digest(eventId.value())),
                            context.organizationId(), context.runId(), null, null, null, null, null,
                            context.actionId(), null, null, "PROVIDER_CIRCUIT_OPEN",
                            "provider circuit is open; node waits without retry or self-healing",
                            observedAt, EvidenceStatus.EVIDENCE_GAP, "PROVIDER_ACTION_NOT_COMPLETED");
                    RunControlJournal.AppendResult written = journal.append(event, evidence);
                    if (written.accepted()) {
                        // Evidence is created by the same journal transaction
                        // as the WAITING_PROVIDER transition.  Merge the
                        // immutable reference into the scoped Incident so the
                        // operator can reverse-link Incident -> Run -> node
                        // -> evidence without copying a provider response.
                        incidents.openOrUpdate(new IncidentRepository.OpenCommand(
                                affectedIncidentId(snapshot.key(), context),
                                affectedIncidentKey(snapshot.key(), context),
                                IncidentType.PROVIDER_CIRCUIT_OPEN,
                                severity(snapshot.lastFailureCategory()),
                                new IncidentImpact(context.organizationId(), context.runId(),
                                        context.executorId(), context.nodeId(),
                                        context.agentInstanceId(), null,
                                        context.actionId() == null
                                                ? context.operation() : context.actionId().value(),
                                        snapshot.key().stableValue()),
                                List.of(evidence.evidenceId()),
                                recommendation(snapshot.lastFailureCategory()), observedAt));
                        return;
                    }
                }
            }
        } finally {
            affectedNodeLocks.remove(scope, lock);
        }
    }

    @Override
    public void onRecovered(ProviderCircuitSnapshot snapshot) {
        Optional<Incident> existing = incidents.findGlobal(providerIncidentId(snapshot.key()));
        if (existing.isEmpty()) return;
        Incident value = existing.get();
        if (value.status() == com.ouisani.aios.core.controlplane.domain.incident.IncidentStatus.RESOLVED) {
            return;
        }
        IncidentRepository.MutationResult result = incidents.resolve(
                new IncidentRepository.ResolveCommand(null, value.incidentId(), clock.instant()));
        if (result.value() != null && result.eventPersisted()) {
            publishIncident(result.value(), ControlPlaneEvent.Type.INCIDENT_RESOLVED);
        }
    }

    private void publishIncident(Incident incident, ControlPlaneEvent.Type type) {
        IncidentImpact impact = incident.impact();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("incidentId", incident.incidentId().value());
        fields.put("incidentKey", incident.incidentKey());
        fields.put("incidentType", incident.type().name());
        fields.put("severity", incident.severity().name());
        fields.put("status", incident.status().name());
        if (impact.providerKey() != null) fields.put("providerKey", impact.providerKey());
        if (impact.currentAction() != null) fields.put("currentAction", impact.currentAction());
        fields.put("recommendedAction", incident.recommendedAction());
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("provider-incident-event-" + UUID.randomUUID()), type, 0,
                incident.lastObservedAt(), "provider-circuit-incident",
                new EventPayload.Data("provider.circuit", fields), null, null, null, null,
                null, null, null, null, null);
        try {
            publisher.publish(event);
        } catch (RuntimeException ignored) {
            // Incident facts and their durable lifecycle event remain authoritative.
        }
    }

    private static StableId providerIncidentId(ProviderCircuitKey key) {
        return new StableId("incident-provider-" + digest(key.stableValue()));
    }

    private static String providerIncidentKey(ProviderCircuitKey key) {
        return "provider/" + key.stableValue() + "/circuit";
    }

    private static StableId affectedIncidentId(ProviderCircuitKey key,
                                               ProviderCallContext context) {
        return new StableId("incident-provider-node-" + digest(affectedScope(key, context)));
    }

    private static String affectedIncidentKey(ProviderCircuitKey key,
                                               ProviderCallContext context) {
        return "provider/" + key.stableValue() + "/waiting/"
                + context.organizationId().value() + "/" + context.runId().value()
                + "/" + context.nodeId().value();
    }

    private static String affectedScope(ProviderCircuitKey key, ProviderCallContext context) {
        return key.stableValue() + ":" + context.organizationId().value() + ":"
                + context.runId().value() + ":" + context.nodeId().value();
    }

    private static IncidentSeverity severity(ProviderFailureCategory category) {
        return category == ProviderFailureCategory.QUOTA_EXHAUSTED
                ? IncidentSeverity.CRITICAL : IncidentSeverity.HIGH;
    }

    private static String recommendation(ProviderFailureCategory category) {
        return category == ProviderFailureCategory.QUOTA_EXHAUSTED
                ? "暂停受影响节点并人工切换已授权 Provider 或补充配额"
                : "等待 Retry-After 到期后由有限探针确认，不启动自愈循环";
    }

    private static String category(ProviderFailureCategory category) {
        return category == null ? ProviderFailureCategory.RATE_LIMITED.name() : category.name();
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes, 0, 16);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required for provider incident IDs", failure);
        }
    }
}
