package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Local Control Plane Alpha application boundary for an Executor run.
 *
 * <p>The coordinator owns no global registry and no worker thread.  It
 * validates organization/profile/role identity, selects an AVAILABLE
 * registered Executor, creates a run-scoped AgentInstance and Lease, then
 * delegates execution to the injected AgentAdapter.  Mission persistence is
 * delegated through {@link MissionGateway}; adapter-specific events and
 * results remain the stable AgentAdapter contract.</p>
 */
public final class ExecutorRunCoordinator {

    private final ExecutorRegistry registry;
    private final AdapterResolver adapters;
    private final MissionGateway missions;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object lock = new Object();
    private final Map<StableId, RunContext> runsById = new HashMap<>();
    private final Map<StableId, RunContext> runsByStartKey = new HashMap<>();

    public ExecutorRunCoordinator(
            ExecutorRegistry registry,
            AdapterResolver adapters,
            MissionGateway missions,
            DomainEventPublisher publisher,
            Clock clock) {
        this.registry = Objects.requireNonNull(registry, "executor registry must not be null");
        this.adapters = Objects.requireNonNull(adapters, "adapter resolver must not be null");
        this.missions = Objects.requireNonNull(missions, "mission gateway must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Resolver owned by composition code; implementations may choose any adapter type. */
    @FunctionalInterface
    public interface AdapterResolver {
        Optional<AgentAdapter> resolve(StableId executorId);
    }

    public enum Outcome {
        STARTED,
        IDEMPOTENT,
        ACCEPTED,
        REJECTED,
        CONFLICT,
        NOT_FOUND
    }

    public record CoordinatorError(String code, String message, boolean retryable) {
        public CoordinatorError {
            code = requiredText(code, "error code");
            message = requiredText(message, "error message");
        }
    }

    public record RunStartCommand(
            StableId idempotencyKey,
            StableId runId,
            StableId agentInstanceId,
            StableId leaseId,
            Organization organization,
            AgentProfile profile,
            RoleDefinition role,
            ExecutorAssignment assignment,
            AgentAdapter.ResourceScope resourceScope,
            AgentAdapter.Budget budget,
            Map<String, String> inputs,
            String goal,
            String traceId,
            Duration leaseDuration,
            Instant requestedAt,
            StableId nodeId
    ) {
        /** Compatibility constructor for callers that do not yet provide a canonical node. */
        public RunStartCommand(StableId idempotencyKey, StableId runId, StableId agentInstanceId,
                               StableId leaseId, Organization organization, AgentProfile profile,
                               RoleDefinition role, ExecutorAssignment assignment,
                               AgentAdapter.ResourceScope resourceScope, AgentAdapter.Budget budget,
                               Map<String, String> inputs, String goal, String traceId,
                               Duration leaseDuration, Instant requestedAt) {
            this(idempotencyKey, runId, agentInstanceId, leaseId, organization, profile, role,
                    assignment, resourceScope, budget, inputs, goal, traceId, leaseDuration,
                    requestedAt, null);
        }

        public RunStartCommand {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "start idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "run id must not be null");
            agentInstanceId = Objects.requireNonNull(agentInstanceId,
                    "agent instance id must not be null");
            leaseId = Objects.requireNonNull(leaseId, "lease id must not be null");
            organization = Objects.requireNonNull(organization, "organization must not be null");
            profile = Objects.requireNonNull(profile, "agent profile must not be null");
            role = Objects.requireNonNull(role, "role must not be null");
            assignment = Objects.requireNonNull(assignment, "assignment must not be null");
            resourceScope = Objects.requireNonNull(resourceScope, "resource scope must not be null");
            budget = Objects.requireNonNull(budget, "budget must not be null");
            inputs = immutableInputs(inputs);
            goal = requiredText(goal, "mission goal");
            traceId = requiredText(traceId, "trace id");
            leaseDuration = Objects.requireNonNull(leaseDuration, "lease duration must not be null");
            if (leaseDuration.isZero() || leaseDuration.isNegative()) {
                throw new IllegalArgumentException("lease duration must be positive");
            }
            requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        }
    }

    public record RunHandle(
            StableId organizationId,
            StableId missionId,
            StableId runId,
            StableId agentInstanceId,
            StableId agentProfileId,
            StableId executorId,
            StableId assignmentId,
            AssignmentLease lease
    ) {
        public RunHandle {
            organizationId = Objects.requireNonNull(organizationId, "handle organization id must not be null");
            missionId = Objects.requireNonNull(missionId, "handle mission id must not be null");
            runId = Objects.requireNonNull(runId, "handle run id must not be null");
            agentInstanceId = Objects.requireNonNull(agentInstanceId, "handle agent instance id must not be null");
            agentProfileId = Objects.requireNonNull(agentProfileId, "handle profile id must not be null");
            executorId = Objects.requireNonNull(executorId, "handle executor id must not be null");
            assignmentId = Objects.requireNonNull(assignmentId, "handle assignment id must not be null");
            lease = Objects.requireNonNull(lease, "handle lease must not be null");
        }
    }

    public record StartOutcome(
            Outcome outcome,
            RunHandle handle,
            AgentAdapter.StartResult adapterResult,
            CoordinatorError error
    ) {
        public StartOutcome {
            outcome = Objects.requireNonNull(outcome, "start outcome must not be null");
            if ((outcome == Outcome.STARTED || outcome == Outcome.IDEMPOTENT)
                    && handle == null) {
                throw new IllegalArgumentException("accepted start needs a run handle");
            }
            if (outcome == Outcome.REJECTED || outcome == Outcome.CONFLICT) {
                error = Objects.requireNonNull(error, "rejected start needs an error");
            }
        }
    }

    public record RunQuery(StableId organizationId, StableId runId) {
        public RunQuery {
            organizationId = Objects.requireNonNull(organizationId, "query organization id must not be null");
            runId = Objects.requireNonNull(runId, "query run id must not be null");
        }
    }

    public record EventsOutcome(
            Outcome outcome,
            List<AgentAdapter.AdapterEvent> events,
            CoordinatorError error
    ) {
        public EventsOutcome {
            outcome = Objects.requireNonNull(outcome, "events outcome must not be null");
            events = events == null ? List.of() : List.copyOf(events);
        }
    }

    public record ResultOutcome(
            Outcome outcome,
            AgentAdapter.AdapterResult result,
            CoordinatorError error
    ) {
        public ResultOutcome {
            outcome = Objects.requireNonNull(outcome, "result outcome must not be null");
        }
    }

    public record CancelCommand(
            StableId idempotencyKey,
            StableId organizationId,
            StableId runId,
            String reason,
            Instant requestedAt
    ) {
        public CancelCommand {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "cancel idempotency key must not be null");
            organizationId = Objects.requireNonNull(organizationId,
                    "cancel organization id must not be null");
            runId = Objects.requireNonNull(runId, "cancel run id must not be null");
            reason = requiredText(reason, "cancel reason");
            requestedAt = Objects.requireNonNull(requestedAt, "cancel requestedAt must not be null");
        }
    }

    public record CancelOutcome(
            Outcome outcome,
            AgentAdapter.CancelResult adapterResult,
            CoordinatorError error
    ) {
        public CancelOutcome {
            outcome = Objects.requireNonNull(outcome, "cancel outcome must not be null");
        }
    }

    public record AcceptanceCommand(
            StableId idempotencyKey,
            StableId organizationId,
            StableId runId,
            String summary,
            Instant acceptedAt
    ) {
        public AcceptanceCommand {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "acceptance idempotency key must not be null");
            organizationId = Objects.requireNonNull(organizationId,
                    "acceptance organization id must not be null");
            runId = Objects.requireNonNull(runId, "acceptance run id must not be null");
            summary = requiredText(summary, "acceptance summary");
            acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt must not be null");
        }
    }

    public record AcceptanceOutcome(Outcome outcome, CoordinatorError error) {
        public AcceptanceOutcome {
            outcome = Objects.requireNonNull(outcome, "acceptance outcome must not be null");
        }
    }

    public StartOutcome start(RunStartCommand command) {
        Objects.requireNonNull(command, "run start command must not be null");
        synchronized (lock) {
            RunContext byKey = runsByStartKey.get(command.idempotencyKey());
            if (byKey != null) {
                if (byKey.command.equals(command)) {
                    return new StartOutcome(Outcome.IDEMPOTENT, byKey.handle,
                            byKey.adapterStart, null);
                }
                return rejectedStart(Outcome.CONFLICT, command.runId(),
                        "start_idempotency_conflict", false);
            }
            if (runsById.containsKey(command.runId())) {
                return rejectedStart(Outcome.CONFLICT, command.runId(),
                        "run_already_reserved", false);
            }

            StartOutcome invalid = validate(command);
            if (invalid != null) return invalid;

            ExecutorRegistration registration = registry.find(command.assignment().executorId())
                    .map(ExecutorRegistry.ExecutorSnapshot::registration)
                    .orElse(null);
            if (registration == null) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "executor_not_registered", false);
            }
            if (!registration.isAvailable()) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "executor_not_assignable", true);
            }

            AgentAdapter adapter = adapters.resolve(registration.executorId()).orElse(null);
            if (adapter == null) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "adapter_not_bound", true);
            }
            CoordinatorError compatibility;
            try {
                compatibility = validateCompatibility(command, registration, adapter);
            } catch (RuntimeException failure) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "adapter_contract_invalid", false);
            }
            if (compatibility != null) {
                return new StartOutcome(Outcome.REJECTED, null, null, compatibility);
            }

            AssignmentLease lease = createLease(command);
            if (lease == null) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "lease_budget_mismatch", false);
            }
            AgentInstanceRef instance = new AgentInstanceRef(
                    command.agentInstanceId(), command.runId(), command.profile().agentProfileId(),
                    command.role().roleId(), command.assignment().executorId());

            CoordinatorError eventError = publishAssignment(command, registration);
            if (eventError != null) {
                return new StartOutcome(Outcome.REJECTED, null, null, eventError);
            }

            MissionGateway.MissionLink mission;
            try {
                mission = missions.ensureForRun(new MissionGateway.MissionStart(
                        command.runId(), command.organization().organizationId(),
                        command.profile().agentProfileId(), command.assignment().executorId(),
                        command.goal(), command.traceId()));
            } catch (RuntimeException failure) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "mission_gateway_failed", true);
            }
            if (mission == null) {
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "mission_link_missing", true);
            }

            AgentAdapter.StartRequest request = new AgentAdapter.StartRequest(
                    command.idempotencyKey(), command.runId(), command.assignment(), lease,
                    instance, command.budget(), command.resourceScope(), command.inputs(),
                    command.requestedAt(), command.nodeId());
            AgentAdapter.StartResult adapterStart;
            try {
                adapterStart = adapter.start(request);
            } catch (RuntimeException failure) {
                observeSafely(mission.missionId(), command, MissionGateway.RunStatus.REJECTED,
                        "adapter_start_failed");
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "adapter_start_failed", true);
            }
            if (adapterStart == null) {
                observeSafely(mission.missionId(), command, MissionGateway.RunStatus.REJECTED,
                        "adapter_returned_no_start_result");
                return rejectedStart(Outcome.REJECTED, command.runId(),
                        "adapter_contract_invalid", false);
            }
            if (!adapterStart.accepted()) {
                observeSafely(mission.missionId(), command, MissionGateway.RunStatus.REJECTED,
                        "adapter_rejected");
                return new StartOutcome(Outcome.REJECTED, null, adapterStart,
                        new CoordinatorError(
                                adapterStart.error() == null ? "adapter_rejected" : adapterStart.error().code(),
                                adapterStart.error() == null ? "adapter rejected start" : adapterStart.error().message(),
                                adapterStart.error() != null && adapterStart.error().retryable()));
            }

            RunHandle handle = new RunHandle(command.organization().organizationId(),
                    mission.missionId(), command.runId(), command.agentInstanceId(),
                    command.profile().agentProfileId(), command.assignment().executorId(),
                    command.assignment().assignmentId(), lease);
            RunContext context = new RunContext(command, handle, adapter, adapterStart);
            runsById.put(command.runId(), context);
            runsByStartKey.put(command.idempotencyKey(), context);
            observeSafely(mission.missionId(), command, MissionGateway.RunStatus.STARTING,
                    "executor start accepted");
            return new StartOutcome(Outcome.STARTED, handle, adapterStart, null);
        }
    }

    public EventsOutcome events(RunQuery query, AgentAdapter.EventCursor cursor) {
        Objects.requireNonNull(query, "events query must not be null");
        synchronized (lock) {
            RunContext context = ownedRun(query);
            if (context == null) {
                return new EventsOutcome(Outcome.NOT_FOUND, List.of(),
                        error("run_not_found_or_not_owned", false));
            }
            try {
                return new EventsOutcome(Outcome.ACCEPTED,
                        context.adapter.events(query.runId(), cursor == null
                                ? AgentAdapter.EventCursor.initial() : cursor), null);
            } catch (RuntimeException failure) {
                return new EventsOutcome(Outcome.REJECTED, List.of(),
                        error("adapter_events_failed", true));
            }
        }
    }

    public ResultOutcome result(RunQuery query) {
        Objects.requireNonNull(query, "result query must not be null");
        synchronized (lock) {
            RunContext context = ownedRun(query);
            if (context == null) {
                return new ResultOutcome(Outcome.NOT_FOUND, null,
                        error("run_not_found_or_not_owned", false));
            }
            try {
                return new ResultOutcome(Outcome.ACCEPTED,
                        context.adapter.result(query.runId()), null);
            } catch (RuntimeException failure) {
                return new ResultOutcome(Outcome.REJECTED, null,
                        error("adapter_result_failed", true));
            }
        }
    }

    public CancelOutcome cancel(CancelCommand command) {
        Objects.requireNonNull(command, "cancel command must not be null");
        synchronized (lock) {
            RunContext context = ownedRun(new RunQuery(command.organizationId(), command.runId()));
            if (context == null) {
                return new CancelOutcome(Outcome.NOT_FOUND, null,
                        error("run_not_found_or_not_owned", false));
            }
            CancelCommand previous = context.cancelCommands.get(command.idempotencyKey());
            if (previous != null) {
                if (previous.equals(command)) {
                    return new CancelOutcome(Outcome.IDEMPOTENT,
                            context.cancelResults.get(command.idempotencyKey()), null);
                }
                return new CancelOutcome(Outcome.CONFLICT, null,
                        error("cancel_idempotency_conflict", false));
            }
            AgentAdapter.CancelResult result;
            try {
                result = context.adapter.cancel(new AgentAdapter.CancelRequest(
                        command.idempotencyKey(), command.runId(), command.reason(), command.requestedAt()));
            } catch (RuntimeException failure) {
                return new CancelOutcome(Outcome.REJECTED, null,
                        error("adapter_cancel_failed", true));
            }
            if (result == null || !command.runId().equals(result.runId())) {
                return new CancelOutcome(Outcome.REJECTED, null,
                        error("adapter_contract_invalid", false));
            }
            context.cancelCommands.put(command.idempotencyKey(), command);
            context.cancelResults.put(command.idempotencyKey(), result);
            if (result.status() == AgentAdapter.OperationStatus.ACCEPTED) {
                observeSafely(context.handle.missionId(), context, MissionGateway.RunStatus.CANCEL_REQUESTED,
                        "cancel requested");
            } else if (result.status() == AgentAdapter.OperationStatus.CONFIRMED
                    || result.status() == AgentAdapter.OperationStatus.ALREADY_DONE) {
                observeSafely(context.handle.missionId(), context, MissionGateway.RunStatus.CANCELLED,
                        "cancel confirmed");
            }
            Outcome outcome = switch (result.status()) {
                case CONFLICT -> Outcome.CONFLICT;
                case NOT_FOUND -> Outcome.NOT_FOUND;
                case REJECTED -> Outcome.REJECTED;
                case ACCEPTED, CONFIRMED, ALREADY_DONE -> Outcome.ACCEPTED;
            };
            return new CancelOutcome(outcome, result,
                    result.error() == null ? null : new CoordinatorError(
                            result.error().code(), result.error().message(), result.error().retryable()));
        }
    }

    public AcceptanceOutcome accept(AcceptanceCommand command) {
        Objects.requireNonNull(command, "acceptance command must not be null");
        synchronized (lock) {
            RunContext context = ownedRun(new RunQuery(command.organizationId(), command.runId()));
            if (context == null) {
                return new AcceptanceOutcome(Outcome.NOT_FOUND,
                        error("run_not_found_or_not_owned", false));
            }
            AcceptanceCommand previous = context.acceptanceKeys.get(command.idempotencyKey());
            if (previous != null) {
                if (previous.equals(command)) {
                    return new AcceptanceOutcome(Outcome.IDEMPOTENT, null);
                }
                return new AcceptanceOutcome(Outcome.CONFLICT,
                        error("acceptance_idempotency_conflict", false));
            }
            AgentAdapter.AdapterResult result;
            try {
                result = context.adapter.result(command.runId());
            } catch (RuntimeException failure) {
                return new AcceptanceOutcome(Outcome.REJECTED,
                        error("adapter_result_failed", true));
            }
            if (result == null || !command.runId().equals(result.runId())) {
                return new AcceptanceOutcome(Outcome.REJECTED,
                        error("adapter_contract_invalid", false));
            }
            if (result.status() != AgentAdapter.ResultStatus.SUCCEEDED) {
                return new AcceptanceOutcome(Outcome.REJECTED,
                        error("run_not_successful", false));
            }
            try {
                missions.accept(new MissionGateway.RunAcceptance(
                        new MissionGateway.MissionLink(context.handle.missionId()),
                        command.runId(), command.summary(), "accept-" + command.runId().value()));
            } catch (RuntimeException failure) {
                return new AcceptanceOutcome(Outcome.REJECTED,
                        error("mission_acceptance_failed", true));
            }
            context.acceptanceKeys.put(command.idempotencyKey(), command);
            return new AcceptanceOutcome(Outcome.ACCEPTED, null);
        }
    }

    private StartOutcome validate(RunStartCommand command) {
        if (command.organization().status() != OrganizationStatus.ACTIVE) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "organization_not_active", false);
        }
        if (!command.profile().active()) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "agent_profile_inactive", false);
        }
        if (!command.organization().organizationId().equals(command.profile().organizationId())
                || !command.organization().organizationId().equals(command.assignment().organizationId())
                || !command.organization().organizationId().equals(command.role().organizationId())) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "organization_identity_mismatch", false);
        }
        if (!command.profile().agentProfileId().equals(command.assignment().agentProfileId())
                || !command.profile().roleId().equals(command.role().roleId())) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "assignment_identity_mismatch", false);
        }
        if (!command.assignment().isValidAt(command.requestedAt())) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "assignment_expired", false);
        }
        if (!command.inputs().containsKey("prompt") && !command.inputs().containsKey("message")) {
            return rejectedStart(Outcome.REJECTED, command.runId(),
                    "prompt_missing", false);
        }
        return null;
    }

    private CoordinatorError validateCompatibility(
            RunStartCommand command,
            ExecutorRegistration registration,
            AgentAdapter adapter) {
        AgentAdapter.AdapterDescription description = adapter.describe();
        if (!registration.executorId().equals(description.executorId())) {
            return error("adapter_executor_identity_mismatch", false);
        }
        if (!registration.adapterType().equals(description.adapterType())) {
            return error("adapter_type_mismatch", false);
        }
        if (!registration.protocolVersion().equals(description.protocolVersion())) {
            return error("protocol_version_mismatch", false);
        }
        if (!description.governanceLevel().atLeast(registration.governanceLevel())) {
            return error("governance_level_insufficient", false);
        }
        AgentAdapter.AdapterHealth health = adapter.health(clock.instant());
        if (health.state() == AgentAdapter.HealthState.OFFLINE
                || health.state() == AgentAdapter.HealthState.QUARANTINED
                || health.state() == AgentAdapter.HealthState.DEGRADED) {
            return error("adapter_not_healthy", true);
        }
        for (CapabilityRequirement requirement : command.role().capabilityRequirements()) {
            if (!registration.hasCapability(requirement)
                    || description.capabilities().stream().noneMatch(requirement::isSatisfiedBy)) {
                return error("capability_not_satisfied", false);
            }
        }
        return null;
    }

    private AssignmentLease createLease(RunStartCommand command) {
        Instant expires;
        try {
            expires = command.requestedAt().plus(command.leaseDuration());
        } catch (ArithmeticException overflow) {
            return null;
        }
        if (command.assignment().validUntil() != null
                && command.assignment().validUntil().isBefore(expires)) {
            expires = command.assignment().validUntil();
        }
        if (!expires.isAfter(command.requestedAt())
                || expires.isAfter(command.requestedAt().plusMillis(command.budget().maxDurationMillis()))) {
            return null;
        }
        return new AssignmentLease(command.leaseId(), command.assignment().assignmentId(),
                command.runId(), command.requestedAt(), expires, null);
    }

    private CoordinatorError publishAssignment(RunStartCommand command,
                                                ExecutorRegistration registration) {
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("assignment-event-" + UUID.nameUUIDFromBytes(
                        command.idempotencyKey().value().getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                ControlPlaneEvent.Type.ASSIGNMENT_CREATED,
                0,
                clock.instant(),
                command.traceId(),
                new EventPayload.Data("assignment.created", Map.of(
                        "assignmentId", command.assignment().assignmentId().value(),
                        "adapterType", registration.adapterType(),
                        "priority", Integer.toString(command.assignment().priority()))),
                command.organization().organizationId(), registration.executorId(),
                command.profile().agentProfileId(), null, null, null, null, null,
                command.resourceScope().policySet().policySetId());
        try {
            DomainEventPublisher.PublishResult result = publisher.publish(event);
            if (result == null || !result.accepted()) {
                return error("assignment_event_rejected", true);
            }
            return null;
        } catch (RuntimeException failure) {
            return error("assignment_event_failed", true);
        }
    }

    private RunContext ownedRun(RunQuery query) {
        RunContext context = runsById.get(query.runId());
        return context != null && context.handle.organizationId().equals(query.organizationId())
                ? context : null;
    }

    private void observeSafely(StableId missionId, RunContext context,
                               MissionGateway.RunStatus status, String summary) {
        observeSafely(missionId, context.command, status, summary);
    }

    private void observeSafely(StableId missionId, RunStartCommand command,
                               MissionGateway.RunStatus status, String summary) {
        try {
            missions.observeRun(new MissionGateway.RunObservation(
                    new MissionGateway.MissionLink(missionId), command.runId(),
                    command.assignment().executorId(), status,
                    summary, command.traceId()));
        } catch (RuntimeException ignored) {
            // The adapter result remains the source of execution truth; the
            // caller receives the structured adapter result and can retry the
            // mission read-model observation through a later outbox task.
        }
    }

    private static StartOutcome rejectedStart(Outcome outcome, StableId runId,
                                               String code, boolean retryable) {
        return new StartOutcome(outcome, null, null, error(code, retryable));
    }

    private static CoordinatorError error(String code, boolean retryable) {
        return new CoordinatorError(code, code.replace('_', ' '), retryable);
    }

    private static Map<String, String> immutableInputs(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> copy = new java.util.LinkedHashMap<>();
        values.forEach((key, value) -> {
            String safeKey = requiredText(key, "input key");
            copy.put(safeKey, Objects.requireNonNull(value, "input value must not be null"));
        });
        return Map.copyOf(copy);
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }

    private static final class RunContext {
        private final RunStartCommand command;
        private final RunHandle handle;
        private final AgentAdapter adapter;
        private final AgentAdapter.StartResult adapterStart;
        private final Map<StableId, CancelCommand> cancelCommands = new HashMap<>();
        private final Map<StableId, AgentAdapter.CancelResult> cancelResults = new HashMap<>();
        private final Map<StableId, AcceptanceCommand> acceptanceKeys = new HashMap<>();

        private RunContext(RunStartCommand command, RunHandle handle,
                           AgentAdapter adapter, AgentAdapter.StartResult adapterStart) {
            this.command = command;
            this.handle = handle;
            this.adapter = adapter;
            this.adapterStart = adapterStart;
        }
    }
}
