package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersionStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.RunPolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceStateFact;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLease;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Durable, fail-closed boundary for replacing an Executor after loss of
 * service.
 *
 * <p>This service is deliberately narrower than Resume.  It never starts an
 * adapter and never reconstructs a Mission.  It reads the durable Run/Node,
 * AgentInstance, lease and Action facts, asks the capability Router for a
 * fresh assignment, and records one replacement event.  A replacement is
 * therefore a new identity and authorization chain, not a continuation of a
 * stale callback.</p>
 */
public final class ExecutorReplacementService {

    private static final String REPLACEMENT_KIND = "run.node.reassigned";
    private static final String WAITING_KIND = "run.node.replacement.waiting";
    private static final Set<NodeRunLifecycleState> AUTOMATIC_NODE_STATES = Set.of(
            NodeRunLifecycleState.PENDING,
            NodeRunLifecycleState.NOT_STARTED,
            NodeRunLifecycleState.INTERRUPTED,
            NodeRunLifecycleState.BLOCKED,
            NodeRunLifecycleState.FAILED_SAFE_TO_RETRY,
            NodeRunLifecycleState.RUNNING,
            NodeRunLifecycleState.WAITING_PROVIDER);

    private final ExecutorRouter router;
    private final MissionApplicationService missions;
    private final OrganizationVersionApplicationService organizationVersions;
    private final PolicyVersionApplicationService policyVersions;
    private final RuntimeStateRepository runtimeStates;
    private final RuntimeAgentLeaseRepository runtimeAgentLeases;
    private final DelegationLeaseService delegations;
    private final ActionLedgerRepository actionLedger;
    private final EvidenceRepository evidence;
    private final RunCheckpointRepository checkpoints;
    private final RunControlJournal journal;
    private final ReferenceAuthorizer referenceAuthorizer;
    private final Clock clock;
    private final Object lock = new Object();

    public ExecutorReplacementService(ExecutorRouter router,
                                      MissionApplicationService missions,
                                      OrganizationVersionApplicationService organizationVersions,
                                      PolicyVersionApplicationService policyVersions,
                                      RuntimeStateRepository runtimeStates,
                                      RuntimeAgentLeaseRepository runtimeAgentLeases,
                                      DelegationLeaseService delegations,
                                      ActionLedgerRepository actionLedger,
                                      EvidenceRepository evidence,
                                      RunCheckpointRepository checkpoints,
                                      RunControlJournal journal,
                                      ReferenceAuthorizer referenceAuthorizer,
                                      Clock clock) {
        this.router = Objects.requireNonNull(router, "executor router must not be null");
        this.missions = Objects.requireNonNull(missions, "mission service must not be null");
        this.organizationVersions = Objects.requireNonNull(organizationVersions,
                "organization version service must not be null");
        this.policyVersions = Objects.requireNonNull(policyVersions,
                "policy version service must not be null");
        this.runtimeStates = Objects.requireNonNull(runtimeStates,
                "runtime state repository must not be null");
        this.runtimeAgentLeases = Objects.requireNonNull(runtimeAgentLeases,
                "runtime agent/lease repository must not be null");
        this.delegations = Objects.requireNonNull(delegations,
                "delegation lease service must not be null");
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "action ledger must not be null");
        this.evidence = Objects.requireNonNull(evidence, "evidence repository must not be null");
        this.checkpoints = Objects.requireNonNull(checkpoints,
                "checkpoint repository must not be null");
        this.journal = Objects.requireNonNull(journal, "run control journal must not be null");
        this.referenceAuthorizer = Objects.requireNonNull(referenceAuthorizer,
                "replacement reference authorizer must not be null");
        this.clock = Objects.requireNonNull(clock, "replacement clock must not be null");
    }

    /** Convenience composition for the current metadata-only Artifact service. */
    public ExecutorReplacementService(ExecutorRouter router,
                                      MissionApplicationService missions,
                                      OrganizationVersionApplicationService organizationVersions,
                                      PolicyVersionApplicationService policyVersions,
                                      RuntimeStateRepository runtimeStates,
                                      RuntimeAgentLeaseRepository runtimeAgentLeases,
                                      DelegationLeaseService delegations,
                                      ActionLedgerRepository actionLedger,
                                      EvidenceRepository evidence,
                                      RunCheckpointRepository checkpoints,
                                      RunControlJournal journal,
                                      ArtifactEvidenceApplicationService artifacts,
                                      Clock clock) {
        this(router, missions, organizationVersions, policyVersions, runtimeStates,
                runtimeAgentLeases, delegations, actionLedger, evidence, checkpoints, journal,
                ReferenceAuthorizer.artifactsOnly(artifacts), clock);
    }

    /**
     * Compact operator command used by the HTTP/UI boundary.  The server
     * expands it from the durable Run, OrganizationVersion, PolicyVersion,
     * AgentInstance, lease and Action facts before calling the canonical
     * {@link #replace(ReplacementRequest)} path.  The browser never supplies
     * a capability, policy or delegation expansion as an assertion.
     */
    public ReplacementResult replaceForRun(ManualReplacementCommand command) {
        Objects.requireNonNull(command, "manual replacement command must not be null");
        AgentInstanceStateFact oldAgent = runtimeAgentLeases.findAgentInstance(
                command.organizationId(), command.runId(), command.nodeId(),
                command.oldAgentInstanceId()).orElse(null);
        try {
            if (oldAgent == null) {
                return compactRejected(command, "OLD_AGENT_INSTANCE_NOT_FOUND",
                        "old AgentInstance is not durable", null);
            }
            RunRecord run = missions.findRun(command.runId()).orElse(null);
            if (run == null || !run.organizationId().equals(command.organizationId())) {
                return compactRejected(command, "RUN_NOT_FOUND", "Run is not in the requested organization",
                        oldAgent);
            }
            if (run.organizationVersionId() == null) {
                return compactRejected(command, "ORGANIZATION_VERSION_NOT_BOUND",
                        "Run has no immutable OrganizationVersion", oldAgent);
            }
            MissionPlanRepository.VersionedMission mission = missions.findMission(run.missionId()).orElse(null);
            PlanNode planNode = missions.findPlan(run.missionId(), run.planVersion())
                    .flatMap(plan -> plan.nodes().stream()
                            .filter(node -> node.nodeId().equals(command.nodeId())).findFirst())
                    .orElse(null);
            if (mission == null || planNode == null
                    || !mission.value().organizationId().equals(command.organizationId())) {
                return compactRejected(command, "RUN_NODE_NOT_IN_PLAN",
                        "replacement node is not part of the immutable Run plan", oldAgent);
            }
            ExecutionLease oldLease = runtimeAgentLeases.findLease(command.organizationId(),
                    command.runId(), command.nodeId(), command.oldExecutionLeaseId()).orElse(null);
            if (oldLease == null || !oldLease.agentInstanceId().equals(oldAgent.agentInstanceId())) {
                return compactRejected(command, "OLD_EXECUTION_LEASE_NOT_FOUND",
                        "old execution lease is not durable", oldAgent);
            }

            List<ActionRecord> nodeActions = actionLedger.findAll(command.organizationId(), command.runId())
                    .stream().filter(value -> value.nodeRunId().equals(command.nodeId())).toList();
            ActionRecord action = selectAction(nodeActions, command.actionId());
            if (action == null || action.delegationId() == null) {
                return compactRejected(command, "REPLACEMENT_CONTEXT_INCOMPLETE",
                        "a canonical Action with delegation context is required", oldAgent);
            }
            DelegationLease oldDelegation = delegations.find(action.delegationId()).orElse(null);
            if (oldDelegation == null) {
                return compactRejected(command, "OLD_DELEGATION_NOT_FOUND",
                        "old delegation is not durable", oldAgent);
            }

            OrganizationVersion organizationVersion = organizationVersions.find(
                    run.organizationVersionId()).orElse(null);
            AgentProfile profile = organizationVersion == null ? null : organizationVersion.profiles().stream()
                    .filter(value -> value.agentProfileId().equals(oldAgent.agentProfileId()))
                    .findFirst().orElse(null);
            RoleDefinition role = organizationVersion == null || profile == null ? null
                    : organizationVersion.roles().stream()
                    .filter(value -> value.roleId().equals(profile.roleId())).findFirst().orElse(null);
            RunPolicyVersionBinding policyBinding = policyVersions.findRunBinding(command.runId()).orElse(null);
            if (organizationVersion == null || !organizationVersion.published()
                    || profile == null || role == null || policyBinding == null
                    || !policyBinding.organizationId().equals(command.organizationId())
                    || !policyBinding.policySet().equals(mission.value().policySet())) {
                return compactRejected(command, "REPLACEMENT_CANONICAL_CONTEXT_MISSING",
                        "immutable OrganizationVersion and PolicyVersion facts are required", oldAgent);
            }
            if (oldDelegation.budget().remainingActions() <= 0) {
                return compactRejected(command, "REPLACEMENT_BUDGET_EXHAUSTED",
                        "old delegation has no remaining action budget", oldAgent);
            }

            StableId replacementSeed = command.idempotencyKey();
            StableId newAgent = derivedId("replacement-agent", replacementSeed);
            StableId newLease = derivedId("replacement-lease", replacementSeed);
            StableId newPolicyLease = derivedId("replacement-policy", replacementSeed);
            StableId newDelegation = derivedId("replacement-delegation", replacementSeed);
            Instant now = command.requestedAt();
            ExecutorRouter.RouteRequest route = new ExecutorRouter.RouteRequest(
                    command.idempotencyKey(), command.organizationId(), run.missionId(),
                    command.runId(), command.nodeId(), oldAgent.agentProfileId(), newAgent,
                    newLease, newPolicyLease, policyBinding.bindingId(),
                    mission.value().resourceSpaceId(), mission.value().policySet(),
                    action.capability(), SchemaVersion.V1_0, role.capabilityRequirements(),
                    java.time.Duration.ofMinutes(5), "trace-replacement-" + replacementSeed.value(),
                    now, java.time.Duration.ofHours(1), role.roleId());
            ReplacementRequest expanded = new ReplacementRequest(
                    command.idempotencyKey(), command.organizationId(), command.runId(), command.nodeId(),
                    command.oldAgentInstanceId(), command.oldExecutionLeaseId(), oldDelegation.delegationId(),
                    run.organizationVersionId(), route, command.preferredExecutorId(), command.eligibility(),
                    command.safeRetryEvidenceId(), action.actionId(),
                    new ReplacementReferences(command.checkpointId(), List.of(), List.of()), newDelegation,
                    oldDelegation.capabilitySet(), oldDelegation.resourceScope(),
                    DelegationBudget.of(oldDelegation.budget().remainingActions()), command.reason(),
                    command.operatorId());
            return replace(expanded);
        } catch (RuntimeException failure) {
            return compactRejected(command, "REPLACEMENT_CONTEXT_INVALID",
                    "replacement context could not be validated", oldAgent);
        }
    }

    private static ActionRecord selectAction(List<ActionRecord> actions, String actionId) {
        if (actionId != null && !actionId.isBlank()) {
            return actions.stream().filter(value -> value.actionId().equals(actionId)).findFirst().orElse(null);
        }
        return actions.size() == 1 ? actions.getFirst() : null;
    }

    private static StableId derivedId(String prefix, StableId seed) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(seed.value().getBytes(StandardCharsets.UTF_8));
            return new StableId(prefix + "-" + java.util.HexFormat.of().formatHex(digest, 0, 12));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static ReplacementResult compactRejected(ManualReplacementCommand command,
                                                       String code, String message,
                                                       AgentInstanceStateFact oldAgent) {
        return new ReplacementResult(Outcome.REJECTED, code, message, null,
                command.idempotencyKey(), command.oldAgentInstanceId(),
                oldAgent == null ? null : oldAgent.executorId(), null, null, null, null, null, null);
    }

    private static String requiredCommandText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    /**
     * Replaces one lost execution.  The command idempotency key is persisted
     * in the replacement event and is checked again after a process restart.
     */
    public ReplacementResult replace(ReplacementRequest request) {
        Objects.requireNonNull(request, "executor replacement request must not be null");
        synchronized (lock) {
            ReplacementResult previous = previousResult(request);
            if (previous != null) return previous;
            try {
                Preflight preflight = preflight(request);
                router.cancel(new ExecutorRouter.CancelRequest(request.organizationId(),
                        request.runId(), request.nodeId(), "executor_replacement", request.requestedAt()));
                ExecutorRouter.RouteResult routed = router.routeForRunControl(
                        request.routeRequest(), request.preferredExecutorId(),
                        preflight.allowedAssignmentIds(), preflight.organizationVersion());
                if (routed.outcome() == ExecutorRouter.Outcome.BLOCKED) {
                    return recordWaiting(request, preflight, routed);
                }
                if (routed.outcome() != ExecutorRouter.Outcome.ROUTED
                        && routed.outcome() != ExecutorRouter.Outcome.IDEMPOTENT) {
                    return rejected(request, preflight.oldAgent().executorId(),
                            codeOf(routed, "REPLACEMENT_ROUTING_REJECTED"),
                            messageOf(routed, "replacement routing was rejected"), routed.explanation());
                }

                ExecutorRouter.RouteDecision decision = routed.decision();
                if (!preflight.allowedAssignmentIds().contains(decision.assignment().assignmentId())) {
                    cancelNewRoute(request);
                    return rejected(request, preflight.oldAgent().executorId(),
                            "ORGANIZATION_VERSION_ASSIGNMENT_NOT_ALLOWED",
                            "replacement selected an assignment outside the Run snapshot",
                            routed.explanation());
                }

                DelegationLease newDelegation = issueReplacementDelegation(request, preflight,
                        decision);
                if (newDelegation == null) {
                    cancelNewRoute(request);
                    return rejected(request, preflight.oldAgent().executorId(),
                            "REPLACEMENT_DELEGATION_REJECTED",
                            "replacement delegation was rejected", routed.explanation());
                }

                DelegationLeaseService.ServiceResult<DelegationLease> revoked = delegations.revoke(
                        preflight.oldDelegation().delegationId(), preflight.oldDelegation().version(),
                        "EXECUTOR_REPLACED");
                if (revoked.outcome() != DelegationLeaseService.Outcome.REVOKED) {
                    revokeNewDelegation(newDelegation);
                    cancelNewRoute(request);
                    return rejected(request, preflight.oldAgent().executorId(),
                            "OLD_DELEGATION_NOT_TERMINATED",
                            "old identity chain could not be terminated", routed.explanation());
                }

                EventEnvelope event = replacementEvent(request, preflight, decision, newDelegation);
                EvidenceRecord record = replacementEvidence(request, preflight, decision,
                        newDelegation);
                RunControlJournal.AppendResult appended = journal.append(event, record);
                if (!appended.accepted()) {
                    // Fail closed after a journal error: the new delegation
                    // and route are revoked.  The old chain was already
                    // terminated, so no stale Executor can keep acting.
                    revokeNewDelegation(newDelegation);
                    cancelNewRoute(request);
                    return rejected(request, preflight.oldAgent().executorId(),
                            "REPLACEMENT_JOURNAL_REJECTED",
                            "replacement was not durably recorded", routed.explanation());
                }
                return new ReplacementResult(Outcome.ACCEPTED, "EXECUTOR_REPLACED",
                        "replacement was durably recorded", decision,
                        request.idempotencyKey(), preflight.oldAgent().agentInstanceId(),
                        preflight.oldAgent().executorId(), decision.instance().agentInstanceId(),
                        decision.registration().executorId(),
                        decision.assignmentLease().leaseId(), newDelegation.delegationId(),
                        record.evidenceId(), routed.explanation());
            } catch (Rejected failure) {
                return rejected(request, null, failure.code, failure.getMessage(), null);
            } catch (RuntimeException failure) {
                // Do not expose persistence/provider exception text.  A
                // replacement that cannot prove its commit is not accepted.
                return rejected(request, null, "REPLACEMENT_STORAGE_FAILURE",
                        "replacement could not be proven durable", null);
            }
        }
    }

    private Preflight preflight(ReplacementRequest request) {
        Instant now = request.requestedAt();
        if (now.isAfter(clock.instant())) reject("REPLACEMENT_TIMESTAMP_IN_FUTURE",
                "replacement timestamp is in the future");

        RunRecord run = missions.findRun(request.runId()).orElse(null);
        if (run == null || !run.organizationId().equals(request.organizationId())) {
            reject("RUN_NOT_FOUND", "run is not in the requested organization");
        }
        if (run.organizationVersionId() == null
                || !run.organizationVersionId().equals(request.organizationVersionId())) {
            reject("ORGANIZATION_VERSION_NOT_BOUND", "Run is bound to another organization version");
        }
        if (run.status().name().equals("SUCCEEDED") || run.status().name().equals("FAILED")
                || run.status().name().equals("CANCELLED") || run.status().name().equals("IN_DOUBT")) {
            reject("RUN_NOT_REPLACEABLE", "terminal Run cannot receive a replacement");
        }
        if (!run.missionId().equals(request.routeRequest().missionId())) {
            reject("RUN_MISSION_MISMATCH", "replacement route does not belong to the Run mission");
        }
        MissionPlanRepository.VersionedMission mission = missions.findMission(run.missionId()).orElse(null);
        if (mission == null || !mission.value().organizationId().equals(request.organizationId())
                || !mission.value().resourceSpaceId().equals(request.routeRequest().resourceSpaceId())
                || !mission.value().policySet().equals(request.routeRequest().policySet())) {
            reject("RUN_MISSION_SCOPE_MISMATCH", "replacement route does not match the immutable mission scope");
        }
        if (missions.findPlan(run.missionId(), run.planVersion()).orElse(null) == null
                || missions.findPlan(run.missionId(), run.planVersion()).orElseThrow().nodes().stream()
                .noneMatch(value -> value.nodeId().equals(request.nodeId()))) {
            reject("RUN_NODE_NOT_IN_PLAN", "replacement node is not part of the Run plan");
        }

        OrganizationVersion organizationVersion = organizationVersions
                .find(request.organizationVersionId()).orElse(null);
        if (organizationVersion == null
                || !organizationVersion.organizationId().equals(request.organizationId())
                || organizationVersion.status() == OrganizationVersionStatus.DRAFT) {
            reject("ORGANIZATION_VERSION_NOT_USABLE", "Run organization version is not immutable and usable");
        }
        AgentProfile profile = organizationVersion.profiles().stream()
                .filter(value -> value.agentProfileId().equals(request.routeRequest().agentProfileId()))
                .findFirst().orElse(null);
        if (profile == null || !profile.active()) {
            reject("ORGANIZATION_VERSION_PROFILE_NOT_FOUND",
                    "replacement profile is not present in the Run organization version");
        }
        RoleDefinition role = organizationVersion.roles().stream()
                .filter(value -> value.roleId().equals(profile.roleId()))
                .findFirst().orElse(null);
        if (role == null || (request.routeRequest().requiredRoleId() != null
                && !role.roleId().equals(request.routeRequest().requiredRoleId()))) {
            reject("ORGANIZATION_VERSION_ROLE_MISMATCH",
                    "replacement role is not present in the Run organization version");
        }
        if (!canonicalRequirements(role.capabilityRequirements()).equals(
                canonicalRequirements(request.routeRequest().capabilityRequirements()))) {
            reject("RUN_NODE_REQUIREMENTS_MISMATCH",
                    "replacement may only use the Run role capability requirements");
        }
        Set<StableId> allowedAssignments = organizationVersion.assignments().stream()
                .filter(value -> value.agentProfileId().equals(profile.agentProfileId()))
                .map(value -> value.assignmentId()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (allowedAssignments.isEmpty()) {
            reject("ORGANIZATION_VERSION_NO_ASSIGNMENT", "Run organization version has no assignment");
        }

        RunPolicyVersionBinding runPolicy = policyVersions.findRunBinding(request.runId()).orElse(null);
        if (runPolicy == null || !runPolicy.organizationId().equals(request.organizationId())
                || !runPolicy.policySet().equals(request.routeRequest().policySet())
                || !runPolicy.bindingId().equals(request.routeRequest().policyBindingId())) {
            reject("RUN_POLICY_VERSION_MISMATCH", "replacement does not use the Run policy version");
        }
        PolicyVersion policy = policyVersions.find(runPolicy.policySet()).orElse(null);
        if (policy == null || !policy.organizationId().equals(request.organizationId())
                || !policy.usableForExistingRun()
                || !policy.validationDigest().equals(runPolicy.validationDigest())) {
            reject("RUN_POLICY_VERSION_INVALID", "Run policy version is not usable");
        }

        RuntimeStateRepository.NodeStateSnapshot node = runtimeStates
                .findNode(request.organizationId(), request.runId(), request.nodeId()).orElse(null);
        if (node == null || !AUTOMATIC_NODE_STATES.contains(node.state())) {
            reject("NODE_NOT_REPLACEABLE", "node state is not eligible for replacement");
        }
        AgentInstanceStateFact oldAgent = runtimeAgentLeases.findAgentInstance(
                request.organizationId(), request.runId(), request.nodeId(),
                request.oldAgentInstanceId()).orElse(null);
        if (oldAgent == null) reject("OLD_AGENT_INSTANCE_NOT_FOUND", "old AgentInstance is not durable");
        if (!oldAgent.identityComplete()) reject("OLD_AGENT_IDENTITY_INCOMPLETE",
                "old AgentInstance identity is incomplete");
        if (oldAgent.state().terminal() || oldAgent.state() == AgentInstanceLifecycleState.IN_DOUBT) {
            reject("OLD_AGENT_NOT_REPLACEABLE", "old AgentInstance is terminal or in doubt");
        }
        ExecutionLease oldLease = runtimeAgentLeases.findLease(request.organizationId(),
                request.runId(), request.nodeId(), request.oldExecutionLeaseId()).orElse(null);
        if (oldLease == null) reject("OLD_EXECUTION_LEASE_NOT_FOUND", "old execution lease is not durable");
        if (!oldLease.agentInstanceId().equals(oldAgent.agentInstanceId())) {
            reject("OLD_LEASE_AGENT_MISMATCH", "old lease does not belong to old AgentInstance");
        }
        if (oldLease.validAt(now)) {
            reject("OLD_EXECUTION_LEASE_NOT_INVALIDATED",
                    "Executor health must invalidate the old lease before replacement");
        }
        RuntimeAgentLeaseRepository.CallbackValidation currentCallback = runtimeAgentLeases
                .validateCallback(new RuntimeAgentLeaseRepository.Callback(request.organizationId(),
                        request.runId(), request.nodeId(), request.oldAgentInstanceId(),
                        request.oldExecutionLeaseId(), request.routeRequest().policyLeaseId(), now));
        if (currentCallback.accepted()) {
            reject("OLD_EXECUTION_LEASE_STILL_ACCEPTED",
                    "old callback identity remains accepted");
        }

        DelegationLease oldDelegation = delegations.find(request.oldDelegationId()).orElse(null);
        if (oldDelegation == null || !oldDelegation.organizationId().equals(request.organizationId())
                || !oldDelegation.runId().equals(request.runId())
                || !oldDelegation.delegateeAgentInstanceId().equals(oldAgent.agentInstanceId())) {
            reject("OLD_DELEGATION_SCOPE_INVALID", "old delegation is not in the Run identity chain");
        }
        if (!oldDelegation.isValidAt(now)) {
            reject("OLD_DELEGATION_NOT_ACTIVE", "old delegation cannot authorize a replacement");
        }
        if (request.newDelegationCapabilities().isEmpty()
                || !oldDelegation.capabilitySet().containsAll(request.newDelegationCapabilities())) {
            reject("REPLACEMENT_CAPABILITY_EXPANSION", "replacement delegation expands capability");
        }
        if (!request.newDelegationResourceScope().isSubsetOf(oldDelegation.resourceScope())) {
            reject("REPLACEMENT_RESOURCE_SCOPE_EXPANSION",
                    "replacement delegation expands resource scope");
        }
        if (request.newDelegationBudget().usedActions() != 0
                || request.newDelegationBudget().maxActions() > oldDelegation.budget().remainingActions()) {
            reject("REPLACEMENT_BUDGET_EXPANSION", "replacement delegation exceeds remaining budget");
        }
        if (request.newDelegationId().equals(oldDelegation.delegationId())) {
            reject("REPLACEMENT_DELEGATION_ID_REUSED", "replacement needs a new delegation identity");
        }

        List<ActionRecord> actions = actionLedger.findAll(request.organizationId(), request.runId()).stream()
                .filter(value -> value.nodeRunId().equals(request.nodeId()))
                .sorted(Comparator.comparing(ActionRecord::actionId)).toList();
        for (ActionRecord action : actions) {
            if (request.actionId() != null && !request.actionId().equals(action.actionId())) continue;
            if (action.state() == ActionLedgerState.COMPLETED) {
                reject("ACTION_ALREADY_COMPLETED", "completed action result must be reused, not replayed");
            }
            if (action.state() == ActionLedgerState.IN_DOUBT
                    || action.state() == ActionLedgerState.UNKNOWN
                    || action.state() == ActionLedgerState.EXECUTING) {
                reject("ACTION_REPLACEMENT_BLOCKED",
                        "action is in doubt or in flight and needs reconciliation");
            }
        }

        boolean started = hasStartedEvidence(request, oldAgent.agentInstanceId())
                || node.state() == NodeRunLifecycleState.RUNNING
                || node.state() == NodeRunLifecycleState.FAILED_SAFE_TO_RETRY
                || node.state() == NodeRunLifecycleState.WAITING_PROVIDER;
        if (request.eligibility() == ReplacementEligibility.NOT_STARTED && started) {
            reject("NODE_START_EVIDENCE_PRESENT", "node has started and needs safe-retry proof");
        }
        if (request.eligibility() != ReplacementEligibility.NOT_STARTED) {
            requireSafeRetryEvidence(request);
        }
        if (node.state() == NodeRunLifecycleState.IN_DOUBT) {
            reject("IN_DOUBT_NOT_REPLACEABLE", "in-doubt node cannot be automatically replaced");
        }

        RunCheckpoint checkpoint = validateReferences(request, run);
        ReferenceAuthorizer.ReferenceDecision references;
        try {
            references = referenceAuthorizer.authorize(new ReferenceAuthorizer.ReferenceContext(
                    request.organizationId(), request.runId(), request.nodeId(), checkpoint,
                    request.references()));
        } catch (RuntimeException failure) {
            reject("REFERENCES_NOT_REAUTHORIZED", "replacement references could not be re-authorized");
            return null;
        }
        if (references == null || !references.allowed()) {
            reject(references == null ? "REFERENCES_NOT_REAUTHORIZED" : references.reasonCode(),
                    "replacement references were not re-authorized");
        }
        return new Preflight(run, node, oldAgent, oldLease, oldDelegation,
                organizationVersion, policy, allowedAssignments, checkpoint);
    }

    private RunCheckpoint validateReferences(ReplacementRequest request, RunRecord run) {
        ReplacementReferences references = request.references();
        if (references.checkpointId() == null) return null;
        RunCheckpoint checkpoint = checkpoints.find(request.organizationId(), request.runId(),
                references.checkpointId()).orElse(null);
        if (checkpoint == null) reject("CHECKPOINT_NOT_FOUND", "replacement checkpoint is not in this Run");
        if (!checkpoint.checksumMatches() || !checkpoint.isSupportedSchema()) {
            reject("CHECKPOINT_NOT_VERIFIED", "replacement checkpoint checksum or schema is invalid");
        }
        if (!checkpoint.nodeId().equals(request.nodeId())
                || !request.organizationVersionId().equals(checkpoint.organizationVersionId())
                || !checkpoint.isCompleteSnapshot()
                || !checkpoint.mayReuseReadOnlyResult()) {
            reject("CHECKPOINT_SCOPE_OR_REPLAYABILITY_INVALID",
                    "replacement may only receive a complete reusable read checkpoint");
        }
        StableId expectedPlan = RunCheckpoint.planVersionIdFor(run.missionId(), run.planVersion());
        if (!expectedPlan.equals(checkpoint.planVersionId())) {
            reject("CHECKPOINT_PLAN_VERSION_MISMATCH", "checkpoint is from another PlanVersion");
        }
        if (!checkpoint.artifactRefs().containsAll(request.references().artifactRefs())
                || !checkpoint.memoryRefs().containsAll(request.references().memoryRefs())) {
            reject("CHECKPOINT_REFERENCE_NOT_DECLARED",
                    "replacement reference is not declared by the checkpoint");
        }
        return checkpoint;
    }

    private void requireSafeRetryEvidence(ReplacementRequest request) {
        if (request.safeRetryEvidenceId() == null) {
            reject("SAFE_RETRY_EVIDENCE_REQUIRED", "safe retry or reconciliation evidence is required");
        }
        EvidenceRecord proof = evidence.find(request.organizationId(),
                        new StableId(request.safeRetryEvidenceId()))
                .orElse(null);
        if (proof == null || !proof.runId().equals(request.runId())
                || proof.status() != EvidenceStatus.VERIFIED) {
            reject("SAFE_RETRY_EVIDENCE_NOT_VERIFIED",
                    "safe retry evidence is missing, out of scope or has an evidence gap");
        }
        if (request.actionId() != null && proof.actionId() != null
                && !request.actionId().equals(proof.actionId().value())) {
            reject("SAFE_RETRY_EVIDENCE_ACTION_MISMATCH",
                    "safe retry evidence refers to another action");
        }
    }

    private boolean hasStartedEvidence(ReplacementRequest request, StableId oldAgentId) {
        return journal.events(request.organizationId(), request.runId()).stream()
                .filter(event -> request.nodeId().equals(event.nodeId()))
                .anyMatch(event -> oldAgentId.equals(event.agentInstanceId())
                        && ("run.node.started".equals(event.payload().kind())
                        || "run.node.result".equals(event.payload().kind())
                        || event.type() == ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT));
    }

    private DelegationLease issueReplacementDelegation(ReplacementRequest request,
                                                        Preflight preflight,
                                                        ExecutorRouter.RouteDecision decision) {
        Instant issuedAt = request.requestedAt();
        Instant expiresAt = decision.assignmentLease().expiresAt().isBefore(
                preflight.oldDelegation().expiresAt())
                ? decision.assignmentLease().expiresAt() : preflight.oldDelegation().expiresAt();
        if (!expiresAt.isAfter(issuedAt)) return null;
        String reason = "EXECUTOR_REPLACEMENT:" + sanitize(request.reason());
        if (preflight.oldDelegation().parentDelegationId() == null) {
            DelegationLeaseService.ServiceResult<DelegationLease> issued = delegations.issueRoot(
                    new DelegationLeaseService.RootRequest(request.newDelegationId(),
                            request.organizationId(), request.runId(), null,
                            preflight.oldDelegation().delegatorAgentInstanceId(),
                            decision.instance().agentInstanceId(), request.newDelegationCapabilities(),
                            request.newDelegationResourceScope(), request.newDelegationBudget(),
                            issuedAt, expiresAt, reason));
            return issued.value() != null
                    && (issued.outcome() == DelegationLeaseService.Outcome.ISSUED
                    || issued.outcome() == DelegationLeaseService.Outcome.IDEMPOTENT)
                    ? issued.value() : null;
        }
        DelegationLeaseService.ServiceResult<DelegationLease> issued = delegations.issueChild(
                new DelegationLeaseService.ChildRequest(request.newDelegationId(),
                        request.organizationId(), request.runId(),
                        preflight.oldDelegation().parentDelegationId(),
                        preflight.oldDelegation().delegatorAgentInstanceId(),
                        decision.instance().agentInstanceId(), request.newDelegationCapabilities(),
                        request.newDelegationResourceScope(), request.newDelegationBudget(),
                        issuedAt, expiresAt, reason));
        return issued.value() != null
                && (issued.outcome() == DelegationLeaseService.Outcome.ISSUED
                || issued.outcome() == DelegationLeaseService.Outcome.IDEMPOTENT)
                ? issued.value() : null;
    }

    private ReplacementResult recordWaiting(ReplacementRequest request, Preflight preflight,
                                            ExecutorRouter.RouteResult routed) {
        Map<String, String> fields = baseFields(request, preflight, null, null);
        fields.put("state", "BLOCKED");
        fields.put("recoveryState", "WAITING_EXECUTOR");
        fields.put("reasonCode", "NO_COMPATIBLE_EXECUTOR");
        fields.put("candidates", candidateSummary(routed.explanation()));
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                eventId(request.idempotencyKey(), "waiting"), ControlPlaneEvent.Type.ERROR,
                journal.nextSequence(request.organizationId(), request.runId()), request.requestedAt(),
                request.routeRequest().traceId(), new EventPayload.Data(WAITING_KIND, fields),
                request.organizationId(), null, request.routeRequest().agentProfileId(), null,
                request.routeRequest().resourceSpaceId(), request.routeRequest().missionId(),
                request.runId(), request.nodeId(), request.routeRequest().policySet().policySetId());
        EvidenceRecord record = new EvidenceRecord(evidenceId(request.idempotencyKey()),
                request.organizationId(), request.runId(), null, null, null, null, null,
                request.actionId() == null ? null : new StableId(request.actionId()), null, null,
                "EXECUTOR_REPLACEMENT_WAITING", "no compatible replacement Executor; Run remains WAITING_EXECUTOR",
                request.requestedAt(), EvidenceStatus.EVIDENCE_GAP, "NO_COMPATIBLE_EXECUTOR", null);
        RunControlJournal.AppendResult appended = journal.append(event, record);
        if (!appended.accepted()) {
            return rejected(request, preflight.oldAgent().executorId(),
                    "WAITING_EXECUTOR_NOT_RECORDED", "waiting state was not durably recorded",
                    routed.explanation());
        }
        return new ReplacementResult(Outcome.WAITING_EXECUTOR, "NO_COMPATIBLE_EXECUTOR",
                "Run remains waiting for a compatible Executor", null, request.idempotencyKey(),
                preflight.oldAgent().agentInstanceId(), preflight.oldAgent().executorId(), null,
                null, null, null, record.evidenceId(), routed.explanation());
    }

    private EventEnvelope replacementEvent(ReplacementRequest request, Preflight preflight,
                                           ExecutorRouter.RouteDecision decision,
                                           DelegationLease newDelegation) {
        Map<String, String> fields = baseFields(request, preflight, decision, newDelegation);
        fields.put("state", "NOT_STARTED");
        fields.put("reasonCode", "EXECUTOR_REPLACED");
        fields.put("replacementOf", preflight.oldAgent().agentInstanceId().value());
        fields.put("replacementOfLease", preflight.oldLease().leaseId().value());
        fields.put("replacementOfDelegation", preflight.oldDelegation().delegationId().value());
        fields.put("oldExecutorId", preflight.oldAgent().executorId().value());
        fields.put("newExecutorId", decision.registration().executorId().value());
        fields.put("newAgentInstanceId", decision.instance().agentInstanceId().value());
        fields.put("newExecutionLeaseId", decision.assignmentLease().leaseId().value());
        fields.put("newDelegationId", newDelegation.delegationId().value());
        fields.put("oldDelegationStatus", "REVOKED");
        fields.put("recoveryPoint", request.references().checkpointId() == null
                ? "NONE" : request.references().checkpointId().value());
        fields.put("evidenceContinuity", "VERIFIED");
        fields.put("artifactRefs", joinIds(request.references().artifactRefs()));
        fields.put("memoryRefs", joinIds(request.references().memoryRefs()));
        fields.put("replacementReason", sanitize(request.reason()));
        return new EventEnvelope(SchemaVersion.V1_0,
                eventId(request.idempotencyKey(), "accepted"), ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                journal.nextSequence(request.organizationId(), request.runId()), request.requestedAt(),
                request.routeRequest().traceId(), new EventPayload.Data(REPLACEMENT_KIND, fields),
                request.organizationId(), decision.registration().executorId(),
                decision.request().agentProfileId(), decision.instance().agentInstanceId(),
                decision.request().resourceSpaceId(), decision.request().missionId(),
                decision.request().runId(), decision.request().nodeId(),
                decision.request().policySet().policySetId());
    }

    private EvidenceRecord replacementEvidence(ReplacementRequest request, Preflight preflight,
                                                ExecutorRouter.RouteDecision decision,
                                                DelegationLease newDelegation) {
        StableId artifact = request.references().artifactRefs().isEmpty()
                ? null : request.references().artifactRefs().getFirst();
        StableId memory = request.references().memoryRefs().isEmpty()
                ? null : request.references().memoryRefs().getFirst();
        StableId action = request.actionId() == null ? null : new StableId(request.actionId());
        String summary = "Executor replacement " + preflight.oldAgent().executorId().value()
                + " -> " + decision.registration().executorId().value()
                + "; replacementOf=" + preflight.oldAgent().agentInstanceId().value()
                + "; recoveryPoint=" + (request.references().checkpointId() == null
                ? "NONE" : request.references().checkpointId().value());
        return new EvidenceRecord(evidenceId(request.idempotencyKey()), request.organizationId(),
                request.runId(), artifact, decision.decisionId(), newDelegation.delegationId(),
                null, null, action, null, memory, "EXECUTOR_REPLACEMENT", summary,
                request.requestedAt(), EvidenceStatus.VERIFIED, null, null);
    }

    private Map<String, String> baseFields(ReplacementRequest request, Preflight preflight,
                                           ExecutorRouter.RouteDecision decision,
                                           DelegationLease newDelegation) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("replacementId", request.idempotencyKey().value());
        fields.put("requestFingerprint", requestFingerprint(request));
        fields.put("nodeId", request.nodeId().value());
        fields.put("organizationVersionId", request.organizationVersionId().value());
        fields.put("policyVersion", policyRef(request.routeRequest().policySet()));
        fields.put("oldAgentInstanceId", preflight.oldAgent().agentInstanceId().value());
        fields.put("oldExecutorId", preflight.oldAgent().executorId().value());
        fields.put("oldExecutionLeaseId", preflight.oldLease().leaseId().value());
        fields.put("oldDelegationId", preflight.oldDelegation().delegationId().value());
        if (decision != null) {
            fields.put("routeDecisionId", decision.decisionId().value());
            fields.put("assignmentId", decision.assignment().assignmentId().value());
            fields.put("assignmentLeaseId", decision.assignmentLease().leaseId().value());
            fields.put("policyLeaseId", decision.policyLease().leaseId().value());
            fields.put("roleId", decision.instance().roleId().value());
            fields.put("leaseExpiresAt", Long.toString(decision.assignmentLease().expiresAt().toEpochMilli()));
            fields.put("newExecutorId", decision.registration().executorId().value());
            fields.put("newAgentInstanceId", decision.instance().agentInstanceId().value());
        }
        if (newDelegation != null) fields.put("newDelegationId", newDelegation.delegationId().value());
        return fields;
    }

    private ReplacementResult previousResult(ReplacementRequest request) {
        for (EventEnvelope event : journal.events(request.organizationId(), request.runId())) {
            if (!request.idempotencyKey().value().equals(
                    event.payload().fields().get("replacementId"))) continue;
            Map<String, String> fields = event.payload().fields();
            String persistedFingerprint = fields.get("requestFingerprint");
            if (persistedFingerprint != null
                    && !persistedFingerprint.equals(requestFingerprint(request))) {
                return rejected(request, id(fields.get("oldExecutorId")),
                        "REPLACEMENT_IDEMPOTENCY_CONFLICT",
                        "replacement idempotency key selects another command", null);
            }
            boolean waiting = WAITING_KIND.equals(event.payload().kind());
            StableId oldAgent = id(fields.get("oldAgentInstanceId"));
            StableId oldExecutor = id(fields.get("oldExecutorId"));
            StableId newAgent = id(fields.get("newAgentInstanceId"));
            StableId newExecutor = id(fields.get("newExecutorId"));
            StableId newLease = id(fields.get("assignmentLeaseId"));
            StableId newDelegation = id(fields.get("newDelegationId"));
            StableId evidenceId = evidenceId(request.idempotencyKey());
            return new ReplacementResult(Outcome.IDEMPOTENT,
                    waiting ? "NO_COMPATIBLE_EXECUTOR" : "EXECUTOR_REPLACED",
                    waiting ? "replacement is already waiting for an Executor"
                            : "replacement is already durably recorded", null,
                    request.idempotencyKey(), oldAgent, oldExecutor, newAgent, newExecutor,
                    newLease, newDelegation, evidenceId, null);
        }
        return null;
    }

    /**
     * A replacement key is a command idempotency key, not a permission to
     * reuse a result for another identity or route.  Persisting this digest
     * lets a restarted process distinguish an exact retry from a conflicting
     * command without storing sensitive request text in the journal.
     */
    private static String requestFingerprint(ReplacementRequest request) {
        StringBuilder canonical = new StringBuilder();
        append(canonical, request.idempotencyKey());
        append(canonical, request.organizationId());
        append(canonical, request.runId());
        append(canonical, request.nodeId());
        append(canonical, request.oldAgentInstanceId());
        append(canonical, request.oldExecutionLeaseId());
        append(canonical, request.oldDelegationId());
        append(canonical, request.organizationVersionId());
        append(canonical, request.preferredExecutorId());
        append(canonical, request.eligibility().name());
        append(canonical, request.safeRetryEvidenceId());
        append(canonical, request.actionId());
        append(canonical, request.references().checkpointId());
        request.references().artifactRefs().stream().sorted().forEach(value -> append(canonical, value));
        request.references().memoryRefs().stream().sorted().forEach(value -> append(canonical, value));
        append(canonical, request.newDelegationId());
        request.newDelegationCapabilities().stream().sorted().forEach(value -> append(canonical, value));
        append(canonical, request.newDelegationResourceScope().resourceSpace());
        request.newDelegationResourceScope().grants().stream().sorted()
                .forEach(value -> append(canonical, value));
        append(canonical, request.newDelegationBudget().maxActions());
        append(canonical, request.newDelegationBudget().usedActions());
        append(canonical, request.reason());
        append(canonical, request.operatorId());
        appendRoute(canonical, request.routeRequest());
        return digest(canonical.toString());
    }

    private static void appendRoute(StringBuilder target, ExecutorRouter.RouteRequest request) {
        append(target, request.idempotencyKey());
        append(target, request.organizationId());
        append(target, request.missionId());
        append(target, request.runId());
        append(target, request.nodeId());
        append(target, request.agentProfileId());
        append(target, request.agentInstanceId());
        append(target, request.assignmentLeaseId());
        append(target, request.policyLeaseId());
        append(target, request.policyBindingId());
        append(target, request.resourceSpaceId());
        append(target, request.policySet().policySetId());
        append(target, request.policySet().version());
        append(target, request.resourceOperation());
        append(target, request.protocolVersion().toString());
        request.capabilityRequirements().stream()
                .sorted(Comparator.comparing(value -> value.capabilityId().value()))
                .forEach(value -> {
                    append(target, value.capabilityId());
                    append(target, value.schemaVersion().toString());
                    append(target, value.minimumGovernance().name());
                    value.requiredOperations().stream().sorted().forEach(operation -> append(target, operation));
                });
        append(target, request.leaseDuration());
        append(target, request.traceId());
        append(target, request.requestedAt());
        append(target, request.budget());
        append(target, request.requiredRoleId());
    }

    private static void append(StringBuilder target, Object value) {
        String text = value == null ? "<null>" : value.toString();
        target.append(text.length()).append(':').append(text).append('|');
    }

    private void cancelNewRoute(ReplacementRequest request) {
        router.cancel(new ExecutorRouter.CancelRequest(request.organizationId(), request.runId(),
                request.nodeId(), "replacement_rejected", request.requestedAt()));
    }

    private void revokeNewDelegation(DelegationLease lease) {
        try {
            delegations.revoke(lease.delegationId(), lease.version(), "REPLACEMENT_NOT_COMMITTED");
        } catch (RuntimeException ignored) {
            // The new route remains unaccepted and all later calls are still
            // checked against the durable lease state.  Never turn a failed
            // compensation into a successful replacement.
        }
    }

    private static ReplacementResult rejected(ReplacementRequest request, StableId oldExecutor,
                                              String code, String message,
                                              ExecutorRouteExplanation explanation) {
        return new ReplacementResult(Outcome.REJECTED, code, message, null,
                request.idempotencyKey(), request.oldAgentInstanceId(), oldExecutor, null,
                null, null, null, null, explanation);
    }

    private static String codeOf(ExecutorRouter.RouteResult result, String fallback) {
        return result.error() == null ? fallback : result.error().code();
    }

    private static String messageOf(ExecutorRouter.RouteResult result, String fallback) {
        return result.error() == null ? fallback : result.error().message();
    }

    private static String candidateSummary(ExecutorRouteExplanation explanation) {
        if (explanation == null || explanation.candidates().isEmpty()) return "NONE";
        return explanation.candidates().stream().map(value -> value.executorId().value() + ":"
                        + String.join("|", value.reasonCodes())).collect(java.util.stream.Collectors.joining(","));
    }

    private static String joinIds(List<StableId> ids) {
        return ids.isEmpty() ? "NONE" : ids.stream().map(StableId::value)
                .sorted().collect(java.util.stream.Collectors.joining(","));
    }

    private static String policyRef(PolicySetRef value) {
        return value.policySetId().value() + ":" + value.version();
    }

    private static Set<CapabilityRequirement> canonicalRequirements(
            List<CapabilityRequirement> values) {
        if (values == null || values.isEmpty()) return Set.of();
        return values.stream().sorted(Comparator.comparing(value -> value.capabilityId().value()))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static StableId id(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static StableId eventId(StableId replacementId, String suffix) {
        return new StableId("event-replacement-" + digest(replacementId.value() + ":" + suffix));
    }

    private static StableId evidenceId(StableId replacementId) {
        return new StableId("evidence-replacement-" + digest(replacementId.value()));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required for replacement IDs", impossible);
        }
    }

    private static String sanitize(String value) {
        String result = value == null ? "unspecified" : value.trim();
        if (result.isBlank()) return "unspecified";
        return result.replaceAll("(?i)(token|secret|password|api[_-]?key)\\s*[:=]\\s*[^,; ]+",
                "$1=[REDACTED]");
    }

    private static void reject(String code, String message) {
        throw new Rejected(code, message);
    }

    public enum ReplacementEligibility {
        NOT_STARTED,
        SAFE_TO_RETRY,
        RECONCILED_SAFE_TO_RETRY
    }

    /** Minimal transport-neutral command for a human-selected replacement. */
    public record ManualReplacementCommand(
            StableId idempotencyKey,
            StableId organizationId,
            StableId runId,
            StableId nodeId,
            StableId oldAgentInstanceId,
            StableId oldExecutionLeaseId,
            StableId preferredExecutorId,
            ReplacementEligibility eligibility,
            String safeRetryEvidenceId,
            String actionId,
            StableId checkpointId,
            String reason,
            String operatorId,
            Instant requestedAt
    ) {
        public ManualReplacementCommand {
            idempotencyKey = Objects.requireNonNull(idempotencyKey);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            oldAgentInstanceId = Objects.requireNonNull(oldAgentInstanceId);
            oldExecutionLeaseId = Objects.requireNonNull(oldExecutionLeaseId);
            eligibility = Objects.requireNonNull(eligibility);
            reason = requiredCommandText(reason, "replacement reason");
            operatorId = requiredCommandText(operatorId, "replacement operator");
            requestedAt = Objects.requireNonNull(requestedAt);
        }
    }

    public enum Outcome {
        ACCEPTED,
        IDEMPOTENT,
        WAITING_EXECUTOR,
        REJECTED
    }

    public record ReplacementRequest(
            StableId idempotencyKey,
            StableId organizationId,
            StableId runId,
            StableId nodeId,
            StableId oldAgentInstanceId,
            StableId oldExecutionLeaseId,
            StableId oldDelegationId,
            StableId organizationVersionId,
            ExecutorRouter.RouteRequest routeRequest,
            StableId preferredExecutorId,
            ReplacementEligibility eligibility,
            String safeRetryEvidenceId,
            String actionId,
            ReplacementReferences references,
            StableId newDelegationId,
            Set<String> newDelegationCapabilities,
            DelegationResourceScope newDelegationResourceScope,
            DelegationBudget newDelegationBudget,
            String reason,
            String operatorId
    ) {
        public ReplacementRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey, "replacement idempotency key is required");
            organizationId = Objects.requireNonNull(organizationId, "replacement organization is required");
            runId = Objects.requireNonNull(runId, "replacement run is required");
            nodeId = Objects.requireNonNull(nodeId, "replacement node is required");
            oldAgentInstanceId = Objects.requireNonNull(oldAgentInstanceId, "old AgentInstance is required");
            oldExecutionLeaseId = Objects.requireNonNull(oldExecutionLeaseId, "old execution lease is required");
            oldDelegationId = Objects.requireNonNull(oldDelegationId, "old delegation is required");
            organizationVersionId = Objects.requireNonNull(organizationVersionId,
                    "organization version is required");
            routeRequest = Objects.requireNonNull(routeRequest, "replacement route request is required");
            preferredExecutorId = preferredExecutorId;
            eligibility = Objects.requireNonNull(eligibility, "replacement eligibility is required");
            references = references == null ? ReplacementReferences.none() : references;
            newDelegationId = Objects.requireNonNull(newDelegationId, "new delegation is required");
            newDelegationCapabilities = newDelegationCapabilities == null
                    ? Set.of() : Set.copyOf(newDelegationCapabilities);
            newDelegationResourceScope = Objects.requireNonNull(newDelegationResourceScope,
                    "new delegation resource scope is required");
            newDelegationBudget = Objects.requireNonNull(newDelegationBudget,
                    "new delegation budget is required");
            reason = requiredText(reason, "replacement reason");
            operatorId = requiredText(operatorId, "replacement operator");
            if (!idempotencyKey.equals(routeRequest.idempotencyKey())
                    || !organizationId.equals(routeRequest.organizationId())
                    || !runId.equals(routeRequest.runId())
                    || !nodeId.equals(routeRequest.nodeId())) {
                throw new IllegalArgumentException("replacement and route identity scopes must match");
            }
            if (actionId != null && (actionId.isBlank() || !actionId.equals(actionId.trim()))) {
                throw new IllegalArgumentException("replacement action id is invalid");
            }
        }

        public Instant requestedAt() {
            return routeRequest.requestedAt();
        }

        private static String requiredText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }

    public record ReplacementReferences(StableId checkpointId,
                                        List<StableId> artifactRefs,
                                        List<StableId> memoryRefs) {
        public ReplacementReferences {
            artifactRefs = immutableIds(artifactRefs);
            memoryRefs = immutableIds(memoryRefs);
        }

        public static ReplacementReferences none() {
            return new ReplacementReferences(null, List.of(), List.of());
        }

        private static List<StableId> immutableIds(List<StableId> values) {
            if (values == null || values.isEmpty()) return List.of();
            LinkedHashSet<StableId> unique = new LinkedHashSet<>();
            values.forEach(value -> unique.add(Objects.requireNonNull(value,
                    "replacement reference must not be null")));
            return List.copyOf(unique);
        }
    }

    @FunctionalInterface
    public interface ReferenceAuthorizer {
        ReferenceDecision authorize(ReferenceContext context);

        record ReferenceContext(StableId organizationId, StableId runId, StableId nodeId,
                                RunCheckpoint checkpoint, ReplacementReferences references) {
            public ReferenceContext {
                organizationId = Objects.requireNonNull(organizationId);
                runId = Objects.requireNonNull(runId);
                nodeId = Objects.requireNonNull(nodeId);
                references = Objects.requireNonNull(references);
            }
        }

        record ReferenceDecision(boolean allowed, String reasonCode) {
            public ReferenceDecision {
                reasonCode = Objects.requireNonNull(reasonCode);
            }

            public static ReferenceDecision success() {
                return new ReferenceDecision(true, "REFERENCES_REAUTHORIZED");
            }

            public static ReferenceDecision denied(String reasonCode) {
                return new ReferenceDecision(false, reasonCode);
            }
        }

        static ReferenceAuthorizer artifactsOnly(ArtifactEvidenceApplicationService artifacts) {
            Objects.requireNonNull(artifacts, "artifact service must not be null");
            return context -> {
                for (StableId artifactId : context.references().artifactRefs()) {
                    ArtifactEvidenceApplicationService.ArtifactReadResult result = artifacts.readArtifact(
                            context.organizationId(), artifactId);
                    if (result.outcome() != ArtifactEvidenceApplicationService.ReadOutcome.FOUND) {
                        return ReferenceDecision.denied(result.error() == null
                                ? "ARTIFACT_REFERENCE_NOT_AUTHORIZED" : result.error().code());
                    }
                    ArtifactRecord artifact = result.value();
                    if (!context.runId().equals(artifact.metadata().runId())) {
                        return ReferenceDecision.denied("ARTIFACT_REFERENCE_RUN_SCOPE_DENIED");
                    }
                    if (artifact.hasEvidenceGap()) {
                        return ReferenceDecision.denied("ARTIFACT_REFERENCE_NOT_VERIFIED");
                    }
                }
                if (!context.references().memoryRefs().isEmpty()) {
                    return ReferenceDecision.denied("MEMORY_REFERENCE_REAUTHORIZATION_REQUIRED");
                }
                return ReferenceDecision.success();
            };
        }

        static ReferenceAuthorizer allowNoReferences() {
            return context -> context.references().artifactRefs().isEmpty()
                    && context.references().memoryRefs().isEmpty()
                    ? ReferenceDecision.success()
                    : ReferenceDecision.denied("REFERENCE_AUTHORIZER_NOT_CONFIGURED");
        }
    }

    public record ReplacementResult(Outcome outcome,
                                    String reasonCode,
                                    String message,
                                    ExecutorRouter.RouteDecision decision,
                                    StableId replacementId,
                                    StableId oldAgentInstanceId,
                                    StableId oldExecutorId,
                                    StableId newAgentInstanceId,
                                    StableId newExecutorId,
                                    StableId newExecutionLeaseId,
                                    StableId newDelegationId,
                                    StableId evidenceId,
                                    ExecutorRouteExplanation explanation) {
        public ReplacementResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = requiredText(reasonCode, "replacement reason code");
            message = requiredText(message, "replacement message");
            replacementId = Objects.requireNonNull(replacementId);
        }

        private static String requiredText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }

    private record Preflight(RunRecord run,
                             RuntimeStateRepository.NodeStateSnapshot node,
                             AgentInstanceStateFact oldAgent,
                             ExecutionLease oldLease,
                             DelegationLease oldDelegation,
                             OrganizationVersion organizationVersion,
                             PolicyVersion policyVersion,
                             Set<StableId> allowedAssignmentIds,
                             RunCheckpoint checkpoint) {
        private Preflight {
            allowedAssignmentIds = Set.copyOf(allowedAssignmentIds);
        }
    }

    private static final class Rejected extends RuntimeException {
        private final String code;

        private Rejected(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}
