package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Capability-based selection boundary for canonical RunNodes.
 *
 * <p>The router only resolves durable assignments and issues run-scoped
 * leases.  It never resolves a brand-specific adapter, starts a WorkflowEngine
 * or falls back to a global Agent.</p>
 */
public final class ExecutorRouter {

    public static final String RULES_VERSION = "executor-router.v2";

    private final ExecutorRegistry registry;
    private final OrganizationApplicationService organizations;
    private final MissionApplicationService missions;
    private final ResourceSpaceApplicationService resources;
    /** Optional only for source-compatible legacy unit fixtures. */
    private final PolicyVersionApplicationService policyVersions;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final ExecutorRoutingFacts.Provider factsProvider;
    private final Object lock = new Object();
    private final Map<NodeKey, RouteDecision> byNode = new HashMap<>();
    private final Map<CommandKey, RouteDecision> byCommand = new HashMap<>();
    private final Map<StableId, Long> nextRunSequence = new HashMap<>();

    public ExecutorRouter(ExecutorRegistry registry,
                          OrganizationApplicationService organizations,
                          MissionApplicationService missions,
                          ResourceSpaceApplicationService resources,
                          DomainEventPublisher publisher,
                          Clock clock) {
        this(registry, organizations, missions, resources, publisher, clock,
                ExecutorRoutingFacts.Provider.unspecified(), null);
    }

    public ExecutorRouter(ExecutorRegistry registry,
                          OrganizationApplicationService organizations,
                          MissionApplicationService missions,
                          ResourceSpaceApplicationService resources,
                          DomainEventPublisher publisher,
                          Clock clock,
                          ExecutorRoutingFacts.Provider factsProvider) {
        this(registry, organizations, missions, resources, publisher, clock,
                factsProvider, null);
    }

    /**
     * Server composition constructor.  A mounted PolicyVersion service makes
     * the Run's immutable canonical policy binding a routing prerequisite;
     * the older constructors remain a deliberate compatibility boundary for
     * isolated P1 fixtures only.
     */
    public ExecutorRouter(ExecutorRegistry registry,
                          OrganizationApplicationService organizations,
                          MissionApplicationService missions,
                          ResourceSpaceApplicationService resources,
                          DomainEventPublisher publisher,
                          Clock clock,
                          PolicyVersionApplicationService policyVersions) {
        this(registry, organizations, missions, resources, publisher, clock,
                ExecutorRoutingFacts.Provider.unspecified(), policyVersions);
    }

    public ExecutorRouter(ExecutorRegistry registry,
                          OrganizationApplicationService organizations,
                          MissionApplicationService missions,
                          ResourceSpaceApplicationService resources,
                          DomainEventPublisher publisher,
                          Clock clock,
                          ExecutorRoutingFacts.Provider factsProvider,
                          PolicyVersionApplicationService policyVersions) {
        this.registry = Objects.requireNonNull(registry, "executor registry must not be null");
        this.organizations = Objects.requireNonNull(organizations,
                "organization service must not be null");
        this.missions = Objects.requireNonNull(missions, "mission service must not be null");
        this.resources = Objects.requireNonNull(resources, "resource service must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.factsProvider = Objects.requireNonNull(factsProvider,
                "executor routing facts provider must not be null");
        this.policyVersions = policyVersions;
    }

    public RouteResult route(RouteRequest request) {
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(), null));
    }

    /** Routes using explicit cost, latency and concurrency constraints. */
    public RouteResult route(RoutingRequest request) {
        Objects.requireNonNull(request, "routing request must not be null");
        return route(request, true);
    }

    /**
     * Routes a node for RunApplicationService, which owns the durable timeline
     * append and therefore must publish the corresponding event exactly once.
     * Direct Router callers keep the original publishing behavior.
     */
    public RouteResult routeForRunControl(RouteRequest request) {
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(), null), false);
    }

    /** Same ownership boundary for a manually preferred replacement Executor. */
    public RouteResult routeForRunControl(RouteRequest request, StableId preferredExecutorId) {
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(),
                preferredExecutorId), false);
    }

    /**
     * Routes a replacement against the immutable OrganizationVersion that
     * was captured by the Run.  The allow-list is an application boundary,
     * not a preference: a live assignment that was added after the Run was
     * created is not eligible for this replacement.
     */
    public RouteResult routeForRunControl(RouteRequest request,
                                          StableId preferredExecutorId,
                                          java.util.Set<StableId> allowedAssignmentIds) {
        Objects.requireNonNull(allowedAssignmentIds,
                "organization version assignment allow-list must not be null");
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(),
                preferredExecutorId), false, Set.copyOf(allowedAssignmentIds));
    }

    /**
     * Routes a replacement against the exact immutable OrganizationVersion
     * captured by the Run.  The live organization service is still consulted
     * for Executor health and policy/resource facts, but it cannot replace
     * the historical role, profile or assignment snapshot used by this
     * decision.
     */
    public RouteResult routeForRunControl(RouteRequest request,
                                          StableId preferredExecutorId,
                                          java.util.Set<StableId> allowedAssignmentIds,
                                          OrganizationVersion organizationVersion) {
        Objects.requireNonNull(allowedAssignmentIds,
                "organization version assignment allow-list must not be null");
        Objects.requireNonNull(organizationVersion,
                "organization version snapshot must not be null");
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(),
                preferredExecutorId), false, Set.copyOf(allowedAssignmentIds), organizationVersion);
    }

    /**
     * Routes with an optional human-selected Executor.  The same capability,
     * policy, availability and lease checks still run; the preference only
     * narrows the candidate set and never bypasses governance.
     */
    public RouteResult route(RouteRequest request, StableId preferredExecutorId) {
        return route(new RoutingRequest(request, ExecutorRoutingConstraints.unbounded(),
                preferredExecutorId), true);
    }

    /** Routes with explicit constraints and an optional human-selected backup. */
    public RouteResult route(RoutingRequest request, boolean publishEvent) {
        Objects.requireNonNull(request, "routing request must not be null");
        return routeInternal(request, publishEvent, null, null);
    }

    /** Internal route implementation with an explicit event ownership boundary. */
    private RouteResult route(RoutingRequest request, boolean publishEvent,
                              java.util.Set<StableId> allowedAssignmentIds) {
        Objects.requireNonNull(request, "routing request must not be null");
        return routeInternal(request, publishEvent, allowedAssignmentIds, null);
    }

    private RouteResult route(RoutingRequest request, boolean publishEvent,
                              java.util.Set<StableId> allowedAssignmentIds,
                              OrganizationVersion organizationVersion) {
        Objects.requireNonNull(request, "routing request must not be null");
        return routeInternal(request, publishEvent, allowedAssignmentIds, organizationVersion);
    }

    /** Internal route implementation with an explicit assignment snapshot. */
    private RouteResult routeInternal(RoutingRequest routingRequest, boolean publishEvent,
                                      java.util.Set<StableId> allowedAssignmentIds,
                                      OrganizationVersion organizationVersion) {
        RouteRequest request = routingRequest.request();
        StableId preferredExecutorId = routingRequest.preferredExecutorId();
        ExecutorRoutingConstraints constraints = routingRequest.constraints();
        Objects.requireNonNull(request, "route request must not be null");
        if (allowedAssignmentIds != null && allowedAssignmentIds.stream()
                .anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("assignment allow-list must not contain null");
        }
        synchronized (lock) {
            CommandKey commandKey = new CommandKey(request.organizationId(), request.runId(),
                    request.nodeId(), request.idempotencyKey(), constraints, preferredExecutorId,
                    allowedAssignmentIds == null ? null : Set.copyOf(allowedAssignmentIds));
            RouteDecision previousCommand = byCommand.get(commandKey);
            if (previousCommand != null) {
                if (previousCommand.request().equals(request)) {
                    return new RouteResult(Outcome.IDEMPOTENT, previousCommand, null,
                            previousCommand.explanation(), null);
                }
                return rejected(Outcome.CONFLICT, "ROUTE_IDEMPOTENCY_CONFLICT",
                        "route idempotency key selects another command",
                        explanation(routingRequest, List.of()));
            }

            NodeKey nodeKey = new NodeKey(request.organizationId(), request.runId(), request.nodeId());
            RouteDecision previousNode = byNode.get(nodeKey);
            if (previousNode != null && previousNode.assignmentLease().isValidAt(request.requestedAt())) {
                return rejected(Outcome.CONFLICT, "NODE_LEASE_ALREADY_ACTIVE",
                        "run node already has a valid lease",
                        explanation(routingRequest, List.of()));
            }
            if (previousNode != null && (previousNode.instance().agentInstanceId()
                    .equals(request.agentInstanceId())
                    || previousNode.assignmentLease().leaseId().equals(request.assignmentLeaseId())
                    || previousNode.policyLease().leaseId().equals(request.policyLeaseId()))) {
                return rejected(Outcome.CONFLICT, "ROUTE_REPLACEMENT_IDENTITY_REUSED",
                        "replacement must issue new agent and lease identities",
                        explanation(routingRequest, List.of()));
            }

            MissionPlanRepository.VersionedMission mission = missions.findMission(request.missionId())
                    .orElse(null);
            if (mission == null) return rejected(Outcome.NOT_FOUND, "MISSION_NOT_FOUND",
                    "mission is not found");
            if (!mission.value().organizationId().equals(request.organizationId())
                    || !mission.value().resourceSpaceId().equals(request.resourceSpaceId())
                    || !mission.value().policySet().equals(request.policySet())) {
                return rejected(Outcome.REJECTED, "MISSION_SCOPE_MISMATCH",
                        "route scope does not match the mission");
            }
            var run = missions.findRun(request.runId()).filter(candidate ->
                    candidate.organizationId().equals(request.organizationId())
                            && candidate.missionId().equals(request.missionId())).orElse(null);
            if (run == null) {
                return rejected(Outcome.NOT_FOUND, "RUN_NOT_FOUND",
                        "run is not found in this organization and mission");
            }
            var plan = missions.findPlan(request.missionId(), run.planVersion()).orElse(null);
            if (plan == null || plan.nodes().stream().noneMatch(node ->
                    node.nodeId().equals(request.nodeId()))) {
                return rejected(Outcome.NOT_FOUND, "RUN_NODE_NOT_FOUND",
                        "node is not part of the submitted plan");
            }

            var organization = organizations.findOrganization(request.organizationId()).orElse(null);
            if (organization == null) return rejected(Outcome.NOT_FOUND, "ORGANIZATION_NOT_FOUND",
                    "organization is not found");
            if (organization.value().status() != OrganizationStatus.ACTIVE) {
                return rejected(Outcome.REJECTED, "ORGANIZATION_NOT_ACTIVE",
                        "organization is not active");
            }
            AgentProfile profile = organizationVersion == null
                    ? organizations.findProfile(request.agentProfileId())
                    .map(OrganizationRepository.VersionedProfile::value).orElse(null)
                    : organizationVersion.profiles().stream()
                    .filter(value -> value.agentProfileId().equals(request.agentProfileId()))
                    .findFirst().orElse(null);
            if (profile == null) return rejected(Outcome.NOT_FOUND, "AGENT_PROFILE_NOT_FOUND",
                    "agent profile is not found");
            if (!profile.organizationId().equals(request.organizationId()) || !profile.active()) {
                return rejected(Outcome.REJECTED, "AGENT_PROFILE_NOT_ASSIGNABLE",
                        "agent profile is not assignable in this organization");
            }
            RoleDefinition role = organizationVersion == null
                    ? organizations.findRole(profile.roleId())
                    .map(OrganizationRepository.VersionedRole::value).orElse(null)
                    : organizationVersion.roles().stream()
                    .filter(value -> value.roleId().equals(profile.roleId()))
                    .findFirst().orElse(null);
            if (role == null) return rejected(Outcome.NOT_FOUND, "ROLE_NOT_FOUND",
                    "profile role is not found");
            if (request.requiredRoleId() != null && !request.requiredRoleId().equals(role.roleId())) {
                return rejected(Outcome.REJECTED, "RUN_NODE_ROLE_MISMATCH",
                        "run node role does not match the assigned profile role");
            }

            RouterError routingScopeError = validateRoutingScope(request);
            if (routingScopeError != null) {
                Outcome scopeOutcome = routingScopeError.code().endsWith("_NOT_FOUND")
                        ? Outcome.NOT_FOUND : Outcome.REJECTED;
                return rejected(scopeOutcome, routingScopeError.code(), routingScopeError.message(),
                        explanation(routingRequest, List.of()));
            }
            if (request.leaseDuration().compareTo(request.budget()) > 0) {
                return rejected(Outcome.REJECTED, "LEASE_EXCEEDS_BUDGET",
                        "requested lease exceeds the run budget",
                        explanation(routingRequest, List.of()));
            }

            ExecutorAssignment selected = null;
            ExecutorRegistration registration = null;
            List<ExecutorCandidateExplanation> candidateExplanations = new ArrayList<>();
            List<CandidateSelection> eligible = new ArrayList<>();
            List<ExecutorAssignment> assignments = organizationVersion == null
                    ? organizations.findAssignments(request.organizationId(), request.agentProfileId()).stream()
                    .map(OrganizationRepository.VersionedAssignment::value).toList()
                    : organizationVersion.assignments().stream()
                    .filter(value -> value.agentProfileId().equals(request.agentProfileId())).toList();
            assignments = assignments.stream()
                    .sorted(Comparator.comparingInt((ExecutorAssignment value) ->
                                    value.priority())
                            .thenComparing(value -> value.assignmentId().value()))
                    .toList();
            for (ExecutorAssignment assignment : assignments) {
                ExecutorRoutingFacts facts = ExecutorRoutingFacts.unspecified();
                List<String> reasons = new ArrayList<>();
                if (allowedAssignmentIds != null
                        && !allowedAssignmentIds.contains(assignment.assignmentId())) {
                    reasons.add("ORGANIZATION_VERSION_ASSIGNMENT_NOT_ALLOWED");
                }
                if (!assignment.isValidAt(request.requestedAt())) {
                    reasons.add("ASSIGNMENT_NOT_ACTIVE");
                }
                if (preferredExecutorId != null
                        && !preferredExecutorId.equals(assignment.executorId())) {
                    reasons.add("MANUAL_PREFERENCE_NOT_MATCHED");
                }
                ExecutorRegistration candidateRegistration = registry.find(assignment.executorId())
                        .map(ExecutorRegistry.ExecutorSnapshot::registration).orElse(null);
                if (candidateRegistration == null) {
                    reasons.add("EXECUTOR_NOT_REGISTERED");
                } else if (!candidateRegistration.isAvailable()) {
                    reasons.add("EXECUTOR_NOT_AVAILABLE_" + candidateRegistration.status().name());
                } else if (!candidateRegistration.protocolVersion()
                        .isCompatibleWith(request.protocolVersion())) {
                    reasons.add("PROTOCOL_VERSION_INCOMPATIBLE");
                }
                if (candidateRegistration != null) {
                    String capabilityReason = firstCapabilityReason(candidateRegistration,
                            role.capabilityRequirements(), request.capabilityRequirements());
                    if (capabilityReason != null) reasons.add(capabilityReason);
                    try {
                        ExecutorRoutingFacts supplied = factsProvider.facts(candidateRegistration,
                                request.organizationId(), request.resourceSpaceId(),
                                request.requestedAt());
                        if (supplied == null
                                || (supplied.isUnspecified()
                                && constraints.requiresObservedFacts())) {
                            reasons.add("ROUTING_FACTS_UNAVAILABLE");
                        } else facts = supplied;
                    } catch (RuntimeException failure) {
                        reasons.add("ROUTING_FACTS_UNAVAILABLE");
                    }
                }
                if (reasons.isEmpty()) {
                    if (!facts.policyEligible()) reasons.add(facts.policyReason());
                    else if (constraints.maxCostUnits() != null
                            && facts.costUnits() > constraints.maxCostUnits()) {
                        reasons.add("COST_LIMIT_EXCEEDED");
                    } else if (!facts.latencyTier().within(constraints.maxLatency())) {
                        reasons.add("LATENCY_LIMIT_EXCEEDED");
                    } else if (!facts.hasCapacity(constraints.requestedCapacity())) {
                        reasons.add("CONCURRENCY_CAPACITY_EXCEEDED");
                    }
                }
                ExecutorCandidateExplanation.Status status = reasons.isEmpty()
                        ? ExecutorCandidateExplanation.Status.ELIGIBLE
                        : ExecutorCandidateExplanation.Status.REJECTED;
                List<String> resultReasons = reasons.isEmpty() ? List.of("ELIGIBLE") : List.copyOf(reasons);
                candidateExplanations.add(new ExecutorCandidateExplanation(assignment.assignmentId(),
                        assignment.executorId(), assignment.priority(), facts, status, resultReasons));
                if (status == ExecutorCandidateExplanation.Status.ELIGIBLE) {
                    eligible.add(new CandidateSelection(assignment, candidateRegistration,
                            candidateExplanations.getLast()));
                }
            }
            eligible.sort(Comparator.comparingInt((CandidateSelection value) -> value.assignment().priority())
                    .thenComparingInt(value -> value.explanation().facts().costUnits())
                    .thenComparingInt(value -> value.explanation().facts().latencyTier().rank())
                    .thenComparing(value -> value.assignment().executorId().value())
                    .thenComparing(value -> value.assignment().assignmentId().value()));
            ExecutorRouteExplanation routeExplanation = explanation(routingRequest, candidateExplanations);
            if (eligible.isEmpty()) {
                return rejected(Outcome.BLOCKED, "BLOCKED_NO_EXECUTOR",
                        "no available executor satisfies the node requirements", routeExplanation);
            }
            CandidateSelection selectedCandidate = eligible.getFirst();
            selected = selectedCandidate.assignment();
            registration = selectedCandidate.registration();

            Instant expiresAt = effectiveExpiry(selected, request.requestedAt(),
                    request.leaseDuration());
            if (expiresAt == null) {
                return rejected(Outcome.REJECTED, "ASSIGNMENT_LEASE_INVALID",
                        "assignment cannot support the requested lease", routeExplanation);
            }
            Duration effectiveDuration = Duration.between(request.requestedAt(), expiresAt);
            ResourceSpaceApplicationService.ServiceResult<PolicyLease> policyResult =
                    resources.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                            request.policyLeaseId(), request.organizationId(), request.runId(),
                            request.resourceSpaceId(), request.policySet(), request.policyBindingId(),
                            request.agentProfileId(), request.missionId(), request.resourceOperation(),
                            effectiveDuration));
            if (!policyResult.accepted()) {
                return rejected(Outcome.REJECTED, policyResult.error().code(),
                        policyResult.error().message(), routeExplanation);
            }

            AssignmentLease assignmentLease = new AssignmentLease(request.assignmentLeaseId(),
                    selected.assignmentId(), request.runId(), request.requestedAt(), expiresAt, null);
            AgentInstanceRef instance = new AgentInstanceRef(request.agentInstanceId(), request.runId(),
                    request.agentProfileId(), role.roleId(), selected.executorId());
            MissionApplicationService.ServiceResult<com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef>
                    instanceResult = missions.recordAgentInstance(request.nodeId(), instance, "CREATED");
            if (instanceResult == null
                    || (instanceResult.outcome() != MissionApplicationService.Outcome.CREATED
                    && instanceResult.outcome() != MissionApplicationService.Outcome.IDEMPOTENT)) {
                return rejected(Outcome.REJECTED,
                        instanceResult == null || instanceResult.error() == null
                                ? "AGENT_INSTANCE_PERSISTENCE_REJECTED" : instanceResult.error().code(),
                        "agent instance could not be persisted");
            }
            RouteDecision decision = new RouteDecision(request, selected, registration, instance,
                    assignmentLease, policyResult.value(), routeExplanation.decisionId(),
                    routeExplanation.rulesVersion(), routeExplanation.candidates(),
                    previousNode == null ? null : previousNode.decisionId());

            DomainEventPublisher.PublishResult published = null;
            if (publishEvent) {
                EventEnvelope event = event(request, decision, nextSequence(request.runId()));
                published = publish(event);
                if (published == null || !published.accepted()) {
                    return rejected(Outcome.REJECTED, "ROUTE_EVENT_REJECTED",
                            "agent instance event was rejected", routeExplanation);
                }
            } else {
                // Advance the local cursor even when the durable Run journal is
                // the publisher.  A later direct Router call must not reuse it.
                nextSequence(request.runId());
            }
            byNode.put(nodeKey, decision);
            byCommand.put(commandKey, decision);
            return new RouteResult(Outcome.ROUTED, decision, published,
                    decision.explanation(), null);
        }
    }

    public CancelResult cancel(CancelRequest request) {
        Objects.requireNonNull(request, "route cancel request must not be null");
        synchronized (lock) {
            NodeKey key = new NodeKey(request.organizationId(), request.runId(), request.nodeId());
            RouteDecision current = byNode.get(key);
            if (current == null) return new CancelResult(Outcome.NOT_FOUND, null,
                    new RouterError("ROUTE_NOT_FOUND", "route is not found"));
            if (!current.assignmentLease().runId().equals(request.runId())) {
                return new CancelResult(Outcome.REJECTED, null,
                        new RouterError("RUN_SCOPE_MISMATCH", "route belongs to another run"));
            }
            if (current.assignmentLease().isRevoked()) {
                return new CancelResult(Outcome.IDEMPOTENT, current, null);
            }
            RouteDecision revoked = current.withAssignmentLease(
                    current.assignmentLease().revokeAt(request.requestedAt()));
            byNode.put(key, revoked);
            byCommand.replaceAll((command, decision) -> decision == current ? revoked : decision);
            return new CancelResult(Outcome.CANCELLED, revoked, null);
        }
    }

    /** Validates a callback before any future adapter/WorkflowEngine consumer uses it. */
    public CallbackResult validateCallback(RouteCallback callback) {
        Objects.requireNonNull(callback, "route callback must not be null");
        synchronized (lock) {
            RouteDecision decision = byNode.get(new NodeKey(callback.organizationId(),
                    callback.runId(), callback.nodeId()));
            if (decision == null) return rejectedCallback("ROUTE_NOT_FOUND", "route is not found");
            if (!decision.instance().agentInstanceId().equals(callback.agentInstanceId())
                    || !decision.assignmentLease().leaseId().equals(callback.assignmentLeaseId())
                    || !decision.policyLease().leaseId().equals(callback.policyLeaseId())) {
                return rejectedCallback("CALLBACK_IDENTITY_MISMATCH",
                        "callback identity does not match the current route");
            }
            if (!decision.assignmentLease().isValidAt(callback.observedAt())
                    || !decision.policyLease().allows(decision.request().resourceOperation(),
                    callback.observedAt())) {
                return rejectedCallback("LEASE_EXPIRED_OR_REVOKED",
                        "callback lease is expired or revoked");
            }
            return new CallbackResult(Outcome.ACCEPTED, null);
        }
    }

    private RouterError validateRoutingScope(RouteRequest request) {
        var resource = resources.findResourceSpace(request.resourceSpaceId())
                .map(ResourceSpaceRepository.VersionedResourceSpace::value).orElse(null);
        if (resource == null) {
            return new RouterError("RESOURCE_SPACE_NOT_FOUND", "resource space is not found");
        }
        if (!resource.organizationId().equals(request.organizationId())) {
            return new RouterError("RESOURCE_ORGANIZATION_MISMATCH",
                    "resource belongs to another organization");
        }
        var policy = resources.findPolicySet(request.policySet())
                .map(ResourceSpaceRepository.VersionedPolicySet::value).orElse(null);
        if (policy == null) {
            return new RouterError("POLICY_SET_NOT_FOUND", "policy set is not found");
        }
        if (!policy.organizationId().equals(request.organizationId())) {
            return new RouterError("POLICY_ORGANIZATION_MISMATCH",
                    "policy belongs to another organization");
        }
        if (!policy.allows(request.resourceSpaceId(), request.resourceOperation())) {
            return new RouterError("POLICY_OPERATION_DENIED",
                    "policy does not allow this resource operation");
        }
        var binding = resources.findBinding(request.policyBindingId()).orElse(null);
        if (binding == null) {
            return new RouterError("POLICY_BINDING_NOT_FOUND", "policy binding is not found");
        }
        if (!binding.organizationId().equals(request.organizationId())) {
            return new RouterError("BINDING_ORGANIZATION_MISMATCH",
                    "policy binding belongs to another organization");
        }
        if (!binding.policySet().equals(request.policySet())) {
            return new RouterError("BINDING_POLICY_MISMATCH",
                    "policy binding does not select the requested policy");
        }
        if (binding.agentProfileId() != null
                && !binding.agentProfileId().equals(request.agentProfileId())) {
            return new RouterError("BINDING_PROFILE_MISMATCH",
                    "policy binding is scoped to another profile");
        }
        if (binding.missionId() != null && !binding.missionId().equals(request.missionId())) {
            return new RouterError("BINDING_MISSION_MISMATCH",
                    "policy binding is scoped to another mission");
        }
        if (policyVersions != null) {
            var runBinding = policyVersions.findRunBinding(request.runId()).orElse(null);
            if (runBinding == null) {
                return new RouterError("CANONICAL_POLICY_BINDING_REQUIRED",
                        "run has no immutable canonical PolicyVersion binding");
            }
            if (!runBinding.organizationId().equals(request.organizationId())) {
                return new RouterError("CANONICAL_POLICY_ORGANIZATION_MISMATCH",
                        "run canonical policy belongs to another organization");
            }
            if (!runBinding.policySet().equals(request.policySet())) {
                return new RouterError("CANONICAL_POLICY_MISMATCH",
                        "run canonical PolicyVersion does not match the route policy");
            }
            var canonicalVersion = policyVersions.find(runBinding.policySet()).orElse(null);
            if (canonicalVersion == null || !canonicalVersion.usableForExistingRun()
                    || !canonicalVersion.validationDigest().equals(runBinding.validationDigest())) {
                return new RouterError("CANONICAL_POLICY_INVALID",
                        "run canonical PolicyVersion is missing, unpublished or changed");
            }
        }
        return null;
    }

    private static String firstCapabilityReason(ExecutorRegistration registration,
                                                List<CapabilityRequirement> roleRequirements,
                                                List<CapabilityRequirement> requestRequirements) {
        List<CapabilityRequirement> requirements = new ArrayList<>();
        if (roleRequirements != null) requirements.addAll(roleRequirements);
        if (requestRequirements != null) requirements.addAll(requestRequirements);
        for (CapabilityRequirement requirement : requirements) {
            if (!registration.governanceLevel().atLeast(requirement.minimumGovernance())) {
                return "EXECUTOR_GOVERNANCE_INSUFFICIENT_"
                        + stableReasonPart(requirement.capabilityId().value());
            }
            if (!registration.hasCapability(requirement)) {
                return "CAPABILITY_REQUIREMENT_UNSATISFIED_"
                        + stableReasonPart(requirement.capabilityId().value());
            }
        }
        return null;
    }

    private static String stableReasonPart(String value) {
        return value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
    }

    private static Instant effectiveExpiry(ExecutorAssignment assignment, Instant requestedAt,
                                           Duration duration) {
        try {
            Instant requestedExpiry = requestedAt.plus(duration);
            if (assignment.validUntil() == null) return requestedExpiry;
            return assignment.validUntil().isBefore(requestedExpiry)
                    ? assignment.validUntil() : requestedExpiry;
        } catch (DateTimeException | ArithmeticException failure) {
            return null;
        }
    }

    private long nextSequence(StableId runId) {
        // P1-08 persists RUN_STARTED as sequence 1.  Router events are local
        // alpha additions; durable sequence recovery belongs with the Run ledger.
        return nextRunSequence.merge(runId, 2L, (previous, ignored) -> previous + 1);
    }

    private EventEnvelope event(RouteRequest request, RouteDecision decision, long sequence) {
        Map<String, String> fields = new HashMap<>();
        fields.put("nodeId", request.nodeId().value());
        fields.put("assignmentId", decision.assignment().assignmentId().value());
        fields.put("adapterType", decision.registration().adapterType());
        fields.put("decisionId", decision.decisionId().value());
        fields.put("rulesVersion", decision.rulesVersion());
        if (decision.replacedDecisionId() != null) {
            fields.put("replacedDecisionId", decision.replacedDecisionId().value());
        }
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + decision.explanation().decisionId().value()
                        .substring("decision-".length())),
                ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED, sequence,
                request.requestedAt(), request.traceId(),
                new EventPayload.Data("agent_instance.started", fields),
                request.organizationId(), decision.registration().executorId(),
                request.agentProfileId(), request.agentInstanceId(), request.resourceSpaceId(),
                request.missionId(), request.runId(), request.nodeId(),
                request.policySet().policySetId());
    }

    private DomainEventPublisher.PublishResult publish(EventEnvelope event) {
        try {
            return publisher.publish(event);
        } catch (RuntimeException ignored) {
            return new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED, event.eventId(), "publisher_exception");
        }
    }

    private static RouteResult rejected(Outcome outcome, String code, String message) {
        return rejected(outcome, code, message, null);
    }

    private static RouteResult rejected(Outcome outcome, String code, String message,
                                        ExecutorRouteExplanation explanation) {
        return new RouteResult(outcome, null, null, explanation, new RouterError(code, message));
    }

    private static ExecutorRouteExplanation explanation(RoutingRequest request,
                                                         List<ExecutorCandidateExplanation> candidates) {
        return new ExecutorRouteExplanation(stableDecisionId(request), RULES_VERSION, candidates);
    }

    /**
     * The decision ID is a digest of the complete routing input, not a random
     * process value.  It is therefore stable for retries and safe to expose
     * as an idempotency/debug reference.
     */
    private static StableId stableDecisionId(RoutingRequest routingRequest) {
        RouteRequest request = routingRequest.request();
        StringBuilder canonical = new StringBuilder();
        append(canonical, request.idempotencyKey().value());
        append(canonical, request.organizationId().value());
        append(canonical, request.missionId().value());
        append(canonical, request.runId().value());
        append(canonical, request.nodeId().value());
        append(canonical, request.agentProfileId().value());
        append(canonical, request.agentInstanceId().value());
        append(canonical, request.assignmentLeaseId().value());
        append(canonical, request.policyLeaseId().value());
        append(canonical, request.policyBindingId().value());
        append(canonical, request.resourceSpaceId().value());
        append(canonical, request.policySet().policySetId().value());
        append(canonical, request.resourceOperation());
        append(canonical, request.protocolVersion().toString());
        append(canonical, request.leaseDuration().toString());
        append(canonical, request.budget().toString());
        append(canonical, request.requestedAt().toString());
        append(canonical, String.valueOf(request.requiredRoleId()));
        request.capabilityRequirements().stream()
                .sorted(Comparator.comparing(value -> value.capabilityId().value()))
                .forEach(value -> {
                    append(canonical, value.capabilityId().value());
                    append(canonical, value.schemaVersion().toString());
                    append(canonical, value.minimumGovernance().name());
                    value.requiredOperations().stream().sorted().forEach(operation -> append(canonical, operation));
                });
        ExecutorRoutingConstraints constraints = routingRequest.constraints();
        append(canonical, String.valueOf(constraints.maxCostUnits()));
        append(canonical, constraints.maxLatency().name());
        append(canonical, Integer.toString(constraints.requestedCapacity()));
        append(canonical, String.valueOf(routingRequest.preferredExecutorId()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format("%02x", value));
            return new StableId("decision-" + hex);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required for route decision IDs", impossible);
        }
    }

    private static void append(StringBuilder target, String value) {
        target.append(value == null ? "<null>" : value.length()).append(':')
                .append(value == null ? "<null>" : value).append('|');
    }

    private static CallbackResult rejectedCallback(String code, String message) {
        return new CallbackResult(Outcome.REJECTED, new RouterError(code, message));
    }

    private record NodeKey(StableId organizationId, StableId runId, StableId nodeId) {
    }

    private record CommandKey(StableId organizationId, StableId runId, StableId nodeId,
                              StableId idempotencyKey,
                              ExecutorRoutingConstraints constraints,
                              StableId preferredExecutorId,
                              java.util.Set<StableId> allowedAssignmentIds) {
    }

    private record CandidateSelection(ExecutorAssignment assignment,
                                     ExecutorRegistration registration,
                                     ExecutorCandidateExplanation explanation) {
    }

    public enum Outcome {
        ROUTED,
        IDEMPOTENT,
        BLOCKED,
        CONFLICT,
        CANCELLED,
        ACCEPTED,
        NOT_FOUND,
        REJECTED
    }

    public record RouterError(String code, String message) {
        public RouterError {
            code = Objects.requireNonNull(code, "router error code must not be null");
            message = Objects.requireNonNull(message, "router error message must not be null");
        }
    }

    public record RouteResult(Outcome outcome, RouteDecision decision,
                              DomainEventPublisher.PublishResult eventResult,
                              ExecutorRouteExplanation explanation,
                              RouterError error) {
        private RouteResult(Outcome outcome, RouteDecision decision,
                            DomainEventPublisher.PublishResult eventResult) {
            this(outcome, decision, eventResult,
                    decision == null ? null : decision.explanation(), null);
        }

        /** Compatibility constructor for callers that only consumed the old four fields. */
        public RouteResult(Outcome outcome, RouteDecision decision,
                           DomainEventPublisher.PublishResult eventResult,
                           RouterError error) {
            this(outcome, decision, eventResult,
                    decision == null ? null : decision.explanation(), error);
        }

        public RouteResult {
            outcome = Objects.requireNonNull(outcome, "route outcome must not be null");
            if ((outcome == Outcome.ROUTED || outcome == Outcome.IDEMPOTENT)
                    && decision == null) {
                throw new IllegalArgumentException("accepted route needs a decision");
            }
        }
    }

    public record RouteDecision(
            RouteRequest request,
            ExecutorAssignment assignment,
            ExecutorRegistration registration,
            AgentInstanceRef instance,
            AssignmentLease assignmentLease,
            PolicyLease policyLease,
            StableId decisionId,
            String rulesVersion,
            List<ExecutorCandidateExplanation> candidates,
            StableId replacedDecisionId
    ) {
        public RouteDecision {
            request = Objects.requireNonNull(request, "route request must not be null");
            assignment = Objects.requireNonNull(assignment, "assignment must not be null");
            registration = Objects.requireNonNull(registration, "registration must not be null");
            instance = Objects.requireNonNull(instance, "agent instance must not be null");
            assignmentLease = Objects.requireNonNull(assignmentLease,
                    "assignment lease must not be null");
            policyLease = Objects.requireNonNull(policyLease, "policy lease must not be null");
            decisionId = Objects.requireNonNull(decisionId, "decision id must not be null");
            rulesVersion = Objects.requireNonNull(rulesVersion, "routing rules version must not be null");
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }

        public ExecutorRouteExplanation explanation() {
            return new ExecutorRouteExplanation(decisionId, rulesVersion, candidates);
        }

        private RouteDecision withAssignmentLease(AssignmentLease lease) {
            return new RouteDecision(request, assignment, registration, instance, lease, policyLease,
                    decisionId, rulesVersion, candidates, replacedDecisionId);
        }
    }

    /** Complete input to one deterministic routing decision. */
    public record RoutingRequest(RouteRequest request,
                                 ExecutorRoutingConstraints constraints,
                                 StableId preferredExecutorId) {
        public RoutingRequest {
            request = Objects.requireNonNull(request, "route request must not be null");
            constraints = Objects.requireNonNull(constraints,
                    "routing constraints must not be null");
        }
    }

    public record RouteRequest(
            StableId idempotencyKey,
            StableId organizationId,
            StableId missionId,
            StableId runId,
            StableId nodeId,
            StableId agentProfileId,
            StableId agentInstanceId,
            StableId assignmentLeaseId,
            StableId policyLeaseId,
            StableId policyBindingId,
            StableId resourceSpaceId,
            PolicySetRef policySet,
            String resourceOperation,
            SchemaVersion protocolVersion,
            List<CapabilityRequirement> capabilityRequirements,
            Duration leaseDuration,
            String traceId,
            Instant requestedAt,
            Duration budget,
            StableId requiredRoleId
    ) {
        /** Backward-compatible low-level request: one-hour budget ceiling. */
        public RouteRequest(
                StableId idempotencyKey,
                StableId organizationId,
                StableId missionId,
                StableId runId,
                StableId nodeId,
                StableId agentProfileId,
                StableId agentInstanceId,
                StableId assignmentLeaseId,
                StableId policyLeaseId,
                StableId policyBindingId,
                StableId resourceSpaceId,
                PolicySetRef policySet,
                String resourceOperation,
                SchemaVersion protocolVersion,
                List<CapabilityRequirement> capabilityRequirements,
                Duration leaseDuration,
                String traceId,
                Instant requestedAt
        ) {
            this(idempotencyKey, organizationId, missionId, runId, nodeId, agentProfileId,
                    agentInstanceId, assignmentLeaseId, policyLeaseId, policyBindingId,
                    resourceSpaceId, policySet, resourceOperation, protocolVersion,
                    capabilityRequirements, leaseDuration, traceId, requestedAt,
                    Duration.ofHours(1), null);
        }

        /** Budget-aware low-level request without a role assertion. */
        public RouteRequest(
                StableId idempotencyKey,
                StableId organizationId,
                StableId missionId,
                StableId runId,
                StableId nodeId,
                StableId agentProfileId,
                StableId agentInstanceId,
                StableId assignmentLeaseId,
                StableId policyLeaseId,
                StableId policyBindingId,
                StableId resourceSpaceId,
                PolicySetRef policySet,
                String resourceOperation,
                SchemaVersion protocolVersion,
                List<CapabilityRequirement> capabilityRequirements,
                Duration leaseDuration,
                String traceId,
                Instant requestedAt,
                Duration budget
        ) {
            this(idempotencyKey, organizationId, missionId, runId, nodeId, agentProfileId,
                    agentInstanceId, assignmentLeaseId, policyLeaseId, policyBindingId,
                    resourceSpaceId, policySet, resourceOperation, protocolVersion,
                    capabilityRequirements, leaseDuration, traceId, requestedAt, budget, null);
        }

        public RouteRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey, "route idempotency key must not be null");
            organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
            missionId = Objects.requireNonNull(missionId, "mission id must not be null");
            runId = Objects.requireNonNull(runId, "run id must not be null");
            nodeId = Objects.requireNonNull(nodeId, "node id must not be null");
            agentProfileId = Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
            agentInstanceId = Objects.requireNonNull(agentInstanceId, "agent instance id must not be null");
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId,
                    "assignment lease id must not be null");
            policyLeaseId = Objects.requireNonNull(policyLeaseId, "policy lease id must not be null");
            policyBindingId = Objects.requireNonNull(policyBindingId,
                    "policy binding id must not be null");
            resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                    "resource space id must not be null");
            policySet = Objects.requireNonNull(policySet, "policy set must not be null");
            resourceOperation = requiredText(resourceOperation, "resource operation");
            protocolVersion = Objects.requireNonNull(protocolVersion, "protocol version must not be null");
            capabilityRequirements = capabilityRequirements == null
                    ? List.of() : List.copyOf(capabilityRequirements);
            capabilityRequirements.forEach(value -> Objects.requireNonNull(value,
                    "capability requirement must not be null"));
            leaseDuration = Objects.requireNonNull(leaseDuration, "lease duration must not be null");
            if (leaseDuration.isZero() || leaseDuration.isNegative()
                    || leaseDuration.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("route lease duration must be positive and at most one hour");
            }
            traceId = requiredText(traceId, "trace id");
            requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
            budget = Objects.requireNonNull(budget, "run budget must not be null");
            if (budget.isZero() || budget.isNegative()
                    || budget.compareTo(Duration.ofHours(24)) > 0) {
                throw new IllegalArgumentException("run budget must be positive and at most 24 hours");
            }
        }

        private static String requiredText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }

    public record CancelRequest(StableId organizationId, StableId runId, StableId nodeId,
                                String reason, Instant requestedAt) {
        public CancelRequest {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            reason = Objects.requireNonNull(reason);
            requestedAt = Objects.requireNonNull(requestedAt);
        }
    }

    public record CancelResult(Outcome outcome, RouteDecision decision, RouterError error) {
        public CancelResult {
            outcome = Objects.requireNonNull(outcome);
        }
    }

    public record RouteCallback(StableId organizationId, StableId runId, StableId nodeId,
                                StableId agentInstanceId, StableId assignmentLeaseId,
                                StableId policyLeaseId, Instant observedAt) {
        public RouteCallback {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            policyLeaseId = Objects.requireNonNull(policyLeaseId);
            observedAt = Objects.requireNonNull(observedAt);
        }
    }

    public record CallbackResult(Outcome outcome, RouterError error) {
        public CallbackResult {
            outcome = Objects.requireNonNull(outcome);
        }
    }
}
