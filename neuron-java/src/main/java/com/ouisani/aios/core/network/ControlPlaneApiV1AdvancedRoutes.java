package com.ouisani.aios.core.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.ouisani.aios.core.controlplane.api.v1.ApiCommandMetadata;
import com.ouisani.aios.core.controlplane.api.v1.ApiCursor;
import com.ouisani.aios.core.controlplane.api.v1.ApiError;
import com.ouisani.aios.core.controlplane.api.v1.ApiErrorResponse;
import com.ouisani.aios.core.controlplane.api.v1.ApiEventDto;
import com.ouisani.aios.core.controlplane.api.v1.ApiPage;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1ApprovalEvidenceDtos;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1ResourceDtos;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1RunControlDtos;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionService;
import com.ouisani.aios.core.controlplane.application.ControlPlaneCursor;
import com.ouisani.aios.core.controlplane.application.ControlPlaneEventQueryService;
import com.ouisani.aios.core.controlplane.application.EvidenceReplayService;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.MissionPlanRepository;
import com.ouisani.aios.core.controlplane.application.OrganizationOperationsQueryService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.IncidentRepository;
import com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentStatus;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEffect;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRisk;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRule;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import com.ouisani.aios.core.llm.ProviderCircuitSnapshot;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

/**
 * P1-10-C transport module for Mission/Plan/Run/Event/Approval/Artifact.
 * Authentication, scope checks, validation, stable DTO mapping and
 * application-service delegation are kept here; this class never opens a
 * database or starts execution work.
 */
public final class ControlPlaneApiV1AdvancedRoutes {

    private static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class,
                    (com.google.gson.JsonSerializer<Instant>) (value, type, context) ->
                            new com.google.gson.JsonPrimitive(value.toString()))
            .create();

    private final ControlPlaneGatewayComposition composition;
    private final ConcurrentMap<String, CachedCommand> commands = new ConcurrentHashMap<>();

    private ControlPlaneApiV1AdvancedRoutes(ControlPlaneGatewayComposition composition) {
        this.composition = Objects.requireNonNull(composition,
                "control-plane composition must not be null");
    }

    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        if (app == null || composition == null) return;
        new ControlPlaneApiV1AdvancedRoutes(composition).attach(app);
    }

    private void attach(Javalin app) {
        app.get("/api/v1/organizations/{organizationId}/missions", this::listMissions);
        app.post("/api/v1/organizations/{organizationId}/missions",
                ctx -> command(ctx, this::createMission));
        app.post("/api/v1/organizations/{organizationId}/policy-versions",
                ctx -> command(ctx, this::createCanonicalPolicyDraft));
        app.post("/api/v1/policy-versions/{policySetId}/{version}/publish",
                ctx -> command(ctx, this::publishCanonicalPolicy));
        app.post("/api/v1/organizations/{organizationId}/policy-version-bindings",
                ctx -> command(ctx, this::bindCanonicalPolicy));
        app.get("/api/v1/missions/{missionId}/plans", this::listPlans);
        app.post("/api/v1/missions/{missionId}/plans",
                ctx -> command(ctx, this::changePlan));
        app.get("/api/v1/missions/{missionId}/runs", this::listRuns);
        app.post("/api/v1/missions/{missionId}/runs",
                ctx -> command(ctx, this::startRun));
        app.get("/api/v1/runs", this::listAllRuns);
        app.get("/api/v1/runs/{runId}", this::getRun);
        app.get("/api/v1/runs/{runId}/events", this::listEvents);
        app.post("/api/v1/runs/{runId}/nodes/{nodeId}/route",
                ctx -> command(ctx, this::routeNode));
        app.post("/api/v1/runs/{runId}/nodes/{nodeId}/execute",
                ctx -> command(ctx, this::executeNode));
        app.get("/api/v1/approvals", this::listAllApprovals);
        app.get("/api/v1/operations", this::listOperations);
        app.get("/api/v1/runs/{runId}/approvals", this::listApprovals);
        app.post("/api/v1/runs/{runId}/approvals",
                ctx -> command(ctx, this::changeApproval));
        app.post("/api/v1/runs/{runId}/approvals/{approvalId}/revoke",
                ctx -> command(ctx, this::revokeApproval));
        app.post("/api/v1/runs/{runId}/policy-leases",
                ctx -> command(ctx, this::createScopedPolicyLease));
        app.get("/api/v1/runs/{runId}/delegations", this::listDelegations);
        app.post("/api/v1/runs/{runId}/delegations",
                ctx -> command(ctx, this::createRootDelegation));
        app.post("/api/v1/runs/{runId}/delegations/{delegationId}/revoke",
                ctx -> command(ctx, this::revokeDelegation));
        app.get("/api/v1/runs/{runId}/artifacts", this::listArtifacts);
        app.post("/api/v1/runs/{runId}/artifacts",
                ctx -> command(ctx, this::createArtifact));
        app.get("/api/v1/runs/{runId}/evidence", this::listEvidence);
        app.get("/api/v1/runs/{runId}/evidence/replay", this::replayEvidence);
        app.get("/api/v1/runs/{runId}/evidence/bundle", this::replayEvidence);
        app.post("/api/v1/runs/{runId}/evidence/export",
                ctx -> command(ctx, this::exportEvidence));
        app.get("/api/v1/runs/{runId}/artifacts/{artifactId}/evidence",
                this::listArtifactEvidence);
        app.get("/api/v1/runs/{runId}/artifacts/{artifactId}/lineage", this::lineage);
        app.get("/api/v1/incidents", this::listIncidents);
        app.get("/api/v1/incidents/{incidentId}", this::getIncident);
        app.post("/api/v1/incidents/{incidentId}/acknowledge",
                ctx -> command(ctx, this::acknowledgeIncident));
        app.post("/api/v1/incidents/{incidentId}/resolve",
                ctx -> command(ctx, this::resolveIncident));
        app.get("/api/v1/provider-circuits", this::listProviderCircuits);
    }

    /**
     * Read-only provider health diagnostics.  The DTO deliberately exposes
     * only the safe circuit scope and the provider request correlation id;
     * credentials, prompts and response bodies never cross this boundary.
     */
    private void listProviderCircuits(Context ctx) {
        if (!authenticate(ctx)) return;
        Instant now = Instant.now();
        List<Map<String, Object>> values = composition.providerCircuits().snapshots().stream()
                .map(value -> providerCircuitDto(value, now))
                .toList();
        send(ctx, page(values));
    }

    private static Map<String, Object> providerCircuitDto(ProviderCircuitSnapshot value,
                                                           Instant now) {
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("provider", value.key().provider());
        dto.put("accountRef", value.key().accountRef());
        dto.put("model", value.key().model());
        dto.put("state", value.state().name());
        dto.put("openedAt", value.openedAt());
        dto.put("retryAt", value.retryAt());
        dto.put("retryAfterMillis", value.remainingMillis(now));
        dto.put("consecutiveFailures", value.consecutiveFailures());
        dto.put("probesInFlight", value.probesInFlight());
        dto.put("lastFailureCategory", value.lastFailureCategory() == null
                ? null : value.lastFailureCategory().name());
        dto.put("lastProviderRequestId", value.lastProviderRequestId());
        dto.put("lastReasonCode", value.lastReasonCode());
        dto.put("updatedAt", value.updatedAt());
        dto.put("version", value.version());
        return java.util.Collections.unmodifiableMap(dto);
    }

    private void listIncidents(Context ctx) {
        if (!authenticate(ctx)) return;
        try {
            String organizationId = optionalOrganizationScope(ctx);
            String queryOrganizationId = optionalQuery(ctx, "organizationId");
            if (queryOrganizationId != null) {
                if (organizationId != null && !organizationId.equals(queryOrganizationId)) {
                    error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                    return;
                }
                organizationId = queryOrganizationId;
            }
            IncidentStatus status = optionalIncidentStatus(ctx.queryParam("status"));
            IncidentSeverity severity = optionalIncidentSeverity(ctx.queryParam("severity"));
            String selectedOrganization = organizationId;
            List<Incident> values = selectedOrganization == null
                    ? composition.incidents().findAllGlobal()
                    : composition.incidents().findAllScoped(new StableId(selectedOrganization));
            values = values.stream()
                    .filter(value -> status == null || value.status() == status)
                    .filter(value -> severity == null || value.severity() == severity)
                    .toList();
            send(ctx, page(values.stream().map(this::incidentDto).toList()));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_INCIDENT_FILTER", "Incident 查询条件无效", false);
        }
    }

    private void getIncident(Context ctx) {
        if (!authenticate(ctx)) return;
        try {
            String organizationId = optionalOrganizationScope(ctx);
            StableId incidentId = new StableId(ctx.pathParam("incidentId"));
            var found = organizationId == null
                    ? composition.incidents().findGlobal(incidentId)
                    : composition.incidents().findScoped(new StableId(organizationId), incidentId);
            Incident value = found.orElse(null);
            if (value == null) {
                error(ctx, 404, "INCIDENT_NOT_FOUND", "Incident 不存在", false);
                return;
            }
            send(ctx, new HttpResult(200, incidentDto(value)));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_INCIDENT_ID", "Incident 标识无效", false);
        }
    }

    private HttpResult acknowledgeIncident(Context ctx, JsonObject body,
                                           ApiCommandMetadata metadata) {
        String organizationId = optionalOrganizationScope(ctx);
        IncidentRepository.MutationResult result = composition.executorHealth().acknowledge(
                organizationId == null ? null : new StableId(organizationId),
                new StableId(ctx.pathParam("incidentId")),
                optionalOr(body, "acknowledgedBy", ApprovalService.LOCAL_OWNER), Instant.now());
        if (!result.accepted() || result.value() == null) {
            return serviceError(result.reasonCode().isBlank() ? result.outcome().name()
                    : result.reasonCode(), "Incident 确认未被接受");
        }
        return new HttpResult(200, incidentDto(result.value()));
    }

    private HttpResult resolveIncident(Context ctx, JsonObject body,
                                       ApiCommandMetadata metadata) {
        String organizationId = optionalOrganizationScope(ctx);
        IncidentRepository.MutationResult result = composition.executorHealth().resolve(
                organizationId == null ? null : new StableId(organizationId),
                new StableId(ctx.pathParam("incidentId")), Instant.now());
        if (!result.accepted() || result.value() == null) {
            return serviceError(result.reasonCode().isBlank() ? result.outcome().name()
                    : result.reasonCode(), "Incident 解决未被接受");
        }
        return new HttpResult(200, incidentDto(result.value()));
    }

    private Map<String, Object> incidentDto(Incident value) {
        var impact = value.impact();
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("incidentId", value.incidentId().value());
        dto.put("incidentKey", value.incidentKey());
        dto.put("type", value.type().name());
        dto.put("severity", value.severity().name());
        dto.put("status", value.status().name());
        dto.put("organizationId", id(impact.organizationId()));
        dto.put("runId", id(impact.runId()));
        dto.put("executorId", id(impact.executorId()));
        dto.put("nodeId", id(impact.nodeId()));
        dto.put("agentInstanceId", id(impact.agentInstanceId()));
        dto.put("leaseId", id(impact.leaseId()));
        dto.put("currentAction", impact.currentAction());
        dto.put("providerKey", impact.providerKey());
        dto.put("firstObservedAt", value.firstObservedAt());
        dto.put("lastObservedAt", value.lastObservedAt());
        dto.put("evidenceRefs", value.evidenceRefs().stream().map(StableId::value).toList());
        dto.put("occurrenceCount", value.occurrenceCount());
        dto.put("version", value.version());
        dto.put("recommendedAction", value.recommendedAction());
        dto.put("acknowledgedBy", value.acknowledgedBy());
        dto.put("acknowledgedAt", value.acknowledgedAt());
        dto.put("resolvedAt", value.resolvedAt());
        dto.put("version", value.version());
        return java.util.Collections.unmodifiableMap(dto);
    }

    private static IncidentStatus optionalIncidentStatus(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return IncidentStatus.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("incident status is invalid", invalid);
        }
    }

    private static IncidentSeverity optionalIncidentSeverity(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return IncidentSeverity.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("incident severity is invalid", invalid);
        }
    }

    private void listMissions(Context ctx) {
        String organizationId = ctx.pathParam("organizationId");
        read(ctx, organizationId, ignored -> page(composition.missions()
                .findMissions(new StableId(organizationId)).stream()
                .map(this::missionDto).toList()));
    }

    private HttpResult createMission(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        String pathOrganization = ctx.pathParam("organizationId");
        String organizationId = required(body, "organizationId");
        if (!pathOrganization.equals(organizationId)) {
            return errorResult(403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
        }
        MissionSpec value = new MissionSpec(
                new StableId(required(body, "missionId")),
                new StableId(organizationId),
                new StableId(required(body, "resourceSpaceId")),
                new PolicySetRef(new StableId(required(body, "policySetId")),
                        longValue(body, "policyVersion", 1)),
                required(body, "goal"), strings(body, "artifactContract"),
                strings(body, "acceptanceConditions"));
        MissionApplicationService.ServiceResult<MissionPlanRepository.VersionedMission> result =
                composition.missions().createMission(value);
        if (!result.accepted()) return serviceError(result.error() == null ? null
                : result.error().code(), result.error() == null ? "MISSION_REJECTED"
                : result.error().message());
        return new HttpResult(result.outcome() == MissionApplicationService.Outcome.CREATED
                ? 201 : 200, missionDto(result.value()));
    }

    /** P2 canonical policy lifecycle; the old P1 PolicySet endpoints remain a read/compatibility path. */
    private HttpResult createCanonicalPolicyDraft(Context ctx, JsonObject body,
                                                  ApiCommandMetadata metadata) {
        String organizationId = ctx.pathParam("organizationId");
        String requestedOrganization = required(body, "organizationId");
        if (!organizationId.equals(requestedOrganization)) {
            return errorResult(403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
        }
        PolicyVersionApplicationService.ServiceResult<PolicyVersion> result =
                composition.policyVersions().createDraft(new StableId(organizationId),
                        new StableId(required(body, "policySetId")),
                        optionalOr(body, "createdBy", "local-session"),
                        optionalOr(body, "effectiveScope", "organization"), policyRules(body));
        if (!result.accepted()) return serviceError(result.error() == null ? result.outcome().name()
                : result.error().code(), result.error() == null ? "Policy draft rejected"
                : result.error().message());
        return new HttpResult(201, canonicalPolicyDto(result.value()));
    }

    private HttpResult publishCanonicalPolicy(Context ctx, JsonObject body,
                                              ApiCommandMetadata metadata) {
        PolicySetRef ref = new PolicySetRef(new StableId(ctx.pathParam("policySetId")),
                Long.parseLong(ctx.pathParam("version")));
        boolean confirm = body.has("confirmHighRiskExpansion")
                && !body.get("confirmHighRiskExpansion").isJsonNull()
                && body.get("confirmHighRiskExpansion").getAsBoolean();
        PolicyVersionApplicationService.ServiceResult<PolicyVersion> result =
                composition.policyVersions().publish(ref,
                        longValue(body, "expectedLockVersion", 0), confirm,
                        optionalOr(body, "publishedBy", "local-session"));
        if (!result.accepted()) return serviceError(result.error() == null ? result.outcome().name()
                : result.error().code(), result.error() == null ? "Policy publish rejected"
                : result.error().message());
        return new HttpResult(200, canonicalPolicyDto(result.value()));
    }

    private HttpResult bindCanonicalPolicy(Context ctx, JsonObject body,
                                           ApiCommandMetadata metadata) {
        String organizationId = ctx.pathParam("organizationId");
        if (!organizationId.equals(required(body, "organizationId"))) {
            return errorResult(403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
        }
        PolicySetRef ref = new PolicySetRef(new StableId(required(body, "policySetId")),
                longValue(body, "policyVersion", 1));
        PolicyVersion version = composition.policyVersions().find(ref).orElse(null);
        if (version == null) return serviceError("POLICY_VERSION_NOT_FOUND", "PolicyVersion 不存在");
        PolicyVersionBinding binding = new PolicyVersionBinding(
                new StableId(required(body, "bindingId")), new StableId(organizationId), ref,
                optionalOr(body, "subjectScope", "organization"),
                optionalOr(body, "resourceScope", "organization"),
                instant(body, "createdAt", Instant.now()),
                optionalOr(body, "createdBy", "local-session"), null,
                required(body, "validationDigest"));
        PolicyVersionApplicationService.ServiceResult<PolicyVersionBinding> result =
                composition.policyVersions().bind(binding);
        if (!result.accepted()) return serviceError(result.error() == null ? result.outcome().name()
                : result.error().code(), result.error() == null ? "Policy binding rejected"
                : result.error().message());
        return new HttpResult(201, canonicalBindingDto(result.value()));
    }

    private static List<PolicyRule> policyRules(JsonObject body) {
        List<PolicyRule> result = new ArrayList<>();
        for (JsonObject rule : objects(body, "rules")) {
            String effect = optionalOr(rule, "effect", "DENY").toUpperCase(java.util.Locale.ROOT);
            String risk = optionalOr(rule, "risk", "LOW").toUpperCase(java.util.Locale.ROOT);
            String approvalRoute = optional(rule, "approvalRoute");
            result.add(new PolicyRule(new StableId(required(rule, "ruleId")),
                    required(rule, "subject"), new StableId(required(rule, "capabilityId")),
                    required(rule, "resourceSelector"), optionalOr(rule, "condition", "always"),
                    PolicyEffect.valueOf(effect), PolicyRisk.valueOf(risk), approvalRoute,
                    Duration.ofSeconds(longValue(rule, "ttlSeconds", 300)),
                    Math.toIntExact(longValue(rule, "priority", 0))));
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> canonicalPolicyDto(PolicyVersion value) {
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("policySetId", value.policySet().policySetId().value());
        dto.put("version", value.policySet().version());
        dto.put("organizationId", value.organizationId().value());
        dto.put("status", value.status().name());
        dto.put("createdAt", value.createdAt());
        dto.put("createdBy", value.createdBy());
        dto.put("validationDigest", value.validationDigest());
        dto.put("effectiveScope", value.effectiveScope());
        dto.put("lockVersion", value.lockVersion());
        dto.put("ruleCount", value.rules().size());
        return Map.copyOf(dto);
    }

    private static Map<String, Object> canonicalBindingDto(PolicyVersionBinding value) {
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("bindingId", value.bindingId().value());
        dto.put("organizationId", value.organizationId().value());
        dto.put("policySetId", value.policySet().policySetId().value());
        dto.put("policyVersion", value.policySet().version());
        dto.put("subjectScope", value.subjectScope());
        dto.put("resourceScope", value.resourceScope());
        dto.put("validationDigest", value.validationDigest());
        dto.put("createdAt", value.createdAt());
        dto.put("createdBy", value.createdBy());
        return Map.copyOf(dto);
    }

    private void listPlans(Context ctx) {
        MissionPlanRepository.VersionedMission mission = missionForRead(ctx);
        if (mission == null) return;
        read(ctx, mission.value().organizationId().value(), ignored -> page(composition.missions()
                .findPlans(mission.value().missionId()).stream().map(this::planDto).toList()));
    }

    private HttpResult changePlan(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        MissionPlanRepository.VersionedMission mission = missionForCommand(ctx);
        if (mission == null) return new HttpResult(404, new ApiErrorResponse(
                ApiError.of("MISSION_NOT_FOUND", "Mission 不存在", false, traceId(ctx))));
        String action = optionalOr(body, "action", "PUBLISH").toUpperCase(java.util.Locale.ROOT);
        long version = longValue(body, "planVersion", longValue(body, "version", -1));
        if (version < 1) throw new IllegalArgumentException("planVersion is required");
        MissionApplicationService.ServiceResult<MissionPlanRepository.VersionedMission> result;
        if ("CONFIRM".equals(action)) {
            result = composition.missions().confirmPlan(mission.value().missionId(), version);
        } else if ("PUBLISH".equals(action)) {
            PlanSource source = PlanSource.valueOf(optionalOr(body, "source", "TEMPLATE")
                    .toUpperCase(java.util.Locale.ROOT));
            List<PlanNode> nodes = new ArrayList<>();
            for (JsonObject node : objects(body, "nodes")) {
                nodes.add(new PlanNode(new StableId(required(node, "nodeId")),
                        required(node, "kind"), required(node, "description"),
                        stringsAsIds(node, "dependencies")));
            }
            result = composition.missions().publishPlan(new PlanVersion(
                    mission.value().missionId(), version, source, nodes));
        } else {
            throw new IllegalArgumentException("unsupported plan action");
        }
        if (!result.accepted()) return missionServiceError(result);
        return new HttpResult(result.outcome() == MissionApplicationService.Outcome.CREATED
                ? 201 : 200, missionDto(result.value()));
    }

    private void listRuns(Context ctx) {
        MissionPlanRepository.VersionedMission mission = missionForRead(ctx);
        if (mission == null) return;
        read(ctx, mission.value().organizationId().value(), ignored -> page(composition.missions()
                .findRuns(mission.value().missionId()).stream().map(this::runDto).toList()));
    }

    private void listAllRuns(Context ctx) {
        if (!authenticate(ctx)) return;
        String organizationId = optionalOrganizationScope(ctx);
        List<RunRecord> runs = organizationId == null
                ? composition.missions().findAllRuns()
                : composition.missions().findRunsForOrganization(new StableId(organizationId));
        send(ctx, page(runs.stream().map(this::runDto).toList()));
    }

    private HttpResult startRun(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        MissionPlanRepository.VersionedMission mission = missionForCommand(ctx);
        if (mission == null) return new HttpResult(404, new ApiErrorResponse(
                ApiError.of("MISSION_NOT_FOUND", "Mission 不存在", false, traceId(ctx))));
        long planVersion = longValue(body, "planVersion", -1);
        if (planVersion < 1) throw new IllegalArgumentException("planVersion is required");
        MissionApplicationService.ServiceResult<RunRecord> result = composition.missions().startRun(
                new MissionApplicationService.StartRunRequest(mission.value().missionId(),
                        planVersion, metadata.idempotencyKey(),
                        optional(body, "policyBindingId") == null ? null
                                : new StableId(optional(body, "policyBindingId")),
                        optionalOr(body, "boundBy", "local-session")));
        if (!result.accepted()) return missionServiceError(result);
        return new HttpResult(result.outcome() == MissionApplicationService.Outcome.CREATED
                ? 201 : 200, runDto(result.value()));
    }

    private void getRun(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> new HttpResult(200, runDto(run)));
    }

    private void listEvents(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> {
            String cursor = cursor(ctx);
            int limit = limit(ctx);
            ControlPlaneCursor.Page<EventEnvelope> result = composition.events().findRunEvents(
                    run.organizationId(), run.runId(), cursor, limit);
            List<ApiEventDto> events = result.items().stream().map(this::eventDto).toList();
            return new HttpResult(200, new ApiPage<>(events, result.nextCursor(), result.hasMore()));
        });
    }

    /**
     * Issues one run-scoped Assignment/Lease through the canonical Router.
     * This is the explicit bridge from a persisted Run to an AgentInstance;
     * it never guesses a profile or silently starts an adapter.
     */
    private HttpResult routeNode(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        MissionPlanRepository.VersionedMission mission = composition.missions()
                .findMission(run.missionId()).orElse(null);
        if (mission == null) return errorResult(404, "MISSION_NOT_FOUND", "Mission 不存在", false);
        var plan = composition.missions().findPlan(run.missionId(), run.planVersion()).orElse(null);
        String nodeValue = ctx.pathParam("nodeId");
        if (plan == null || plan.nodes().stream().noneMatch(node ->
                node.nodeId().value().equals(nodeValue))) {
            return errorResult(404, "RUN_NODE_NOT_FOUND", "Run 节点不存在", false);
        }
        StableId organizationId = run.organizationId();
        StableId missionId = run.missionId();
        StableId nodeId = new StableId(nodeValue);
        StableId profileId = new StableId(required(body, "agentProfileId"));
        StableId resourceSpaceId = new StableId(required(body, "resourceSpaceId"));
        StableId policySetId = new StableId(required(body, "policySetId"));
        String profileRoleId = optional(body, "requiredRoleId");
        ExecutorRouter.RouteRequest request = new ExecutorRouter.RouteRequest(
                new StableId(metadata.idempotencyKey()), organizationId, missionId, run.runId(),
                nodeId, profileId, new StableId(required(body, "agentInstanceId")),
                new StableId(required(body, "assignmentLeaseId")),
                new StableId(required(body, "policyLeaseId")),
                new StableId(required(body, "policyBindingId")), resourceSpaceId,
                new PolicySetRef(policySetId, longValue(body, "policyVersion", 1L)),
                optionalOr(body, "resourceOperation", "read"),
                SchemaVersion.parse(optionalOr(body, "protocolVersion", "1.0")),
                capabilityRequirements(body),
                durationSeconds(body, "leaseSeconds", 300), metadata.traceId(),
                instant(body, "requestedAt", Instant.now()),
                durationSeconds(body, "budgetSeconds", 900),
                profileRoleId == null ? null : new StableId(profileRoleId));
        ensureRunRegistered(run, mission);
        RunApplicationService.RouteControlResult result = composition.runControls().route(request);
        if (result.decision() == null) {
            return errorResult(statusFor(result.reasonCode()),
                    result.reasonCode().isBlank() ? "ROUTE_REJECTED" : result.reasonCode(),
                    result.message().isBlank() ? "节点路由未被接受" : result.message(), false);
        }
        String actionDigest = optional(body, "actionDigest");
        if (actionDigest != null) {
            var decision = result.decision();
            RunApplicationService.CommandResult bound = composition.runControls().bindAction(
                    new RunApplicationService.ActionBinding(organizationId, run.runId(), nodeId,
                            new RunApplicationService.NodeIdentity(organizationId, run.runId(), nodeId,
                                    decision.instance().agentInstanceId(),
                                    decision.assignmentLease().leaseId(),
                                    decision.policyLease().leaseId()), actionDigest));
            if (bound.outcome() != RunApplicationService.Outcome.ACCEPTED
                    && bound.outcome() != RunApplicationService.Outcome.IDEMPOTENT) {
                return errorResult(409, bound.reasonCode(),
                        "Action digest 未能绑定到当前 Lease", false);
            }
        }
        return new HttpResult(result.outcome() == RunApplicationService.Outcome.IDEMPOTENT ? 200 : 201,
                new ApiV1RunControlDtos.RouteResult(result.outcome().name(),
                        "ROUTE_ACCEPTED", "AgentInstance 与 Lease 已建立",
                        routeNodeDto(result.decision(), actionDigest)));
    }

    private HttpResult createArtifact(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        StableId producerAgent = optional(body, "producerAgentId") == null ? null
                : new StableId(optional(body, "producerAgentId"));
        StableId producerExecutor = optional(body, "producerExecutorId") == null ? null
                : new StableId(optional(body, "producerExecutorId"));
        MissionPlanRepository.VersionedMission mission = composition.missions()
                .findMission(run.missionId()).orElse(null);
        String requestedResourceSpace = optional(body, "resourceSpaceId");
        StableId resourceSpaceId = requestedResourceSpace == null
                ? mission == null ? null : mission.value().resourceSpaceId()
                : new StableId(requestedResourceSpace);
        if (resourceSpaceId != null && (mission == null
                || !resourceSpaceId.equals(mission.value().resourceSpaceId()))) {
            return errorResult(403, "RESOURCE_SPACE_SCOPE_DENIED",
                    "Artifact 不属于该 Run 的 ResourceSpace", false);
        }
        ArtifactMetadata requested = new ArtifactMetadata(
                new StableId(required(body, "artifactId")), run.organizationId(), run.runId(),
                producerAgent, producerExecutor, required(body, "mediaType"),
                SchemaVersion.parse(optionalOr(body, "schemaVersion", "1.0")),
                required(body, "locationRef"), required(body, "contentDigest"),
                longValue(body, "size", 0), instant(body, "createdAt", Instant.now()),
                stringsAsIds(body, "inputRefs"), resourceSpaceId,
                optional(body, "retentionPolicy"));
        ArtifactEvidenceApplicationService.ArtifactResult result =
                composition.artifacts().createArtifact(requested);
        if (result.value() == null) {
            return serviceError(result.error() == null ? result.outcome().name()
                    : result.error().code(), "Artifact 元数据未被接受");
        }
        return new HttpResult(result.outcome() == ArtifactEvidenceApplicationService.Outcome.CREATED
                ? 201 : 200, artifactDto(result.value()));
    }

    /**
     * Starts the adapter that was explicitly selected by the current route.
     * A high-risk ActionRequest returns 202 and creates a persistent approval;
     * it is not silently executed in this HTTP handler.
     */
    private HttpResult executeNode(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        String nodeValue = ctx.pathParam("nodeId");
        StableId nodeId = new StableId(nodeValue);
        StableId agentInstanceId = new StableId(required(body, "agentInstanceId"));
        long maxDurationSeconds = longValue(body, "maxDurationSeconds", 60);
        long maxActions = longValue(body, "maxActions", 8);
        long maxOutputBytes = longValue(body, "maxOutputBytes", 1_000_000);
        if (maxDurationSeconds < 1 || maxDurationSeconds > 86_400
                || maxActions < 1 || maxActions > 10_000
                || maxOutputBytes < 1 || maxOutputBytes > 100_000_000) {
            return errorResult(422, "EXECUTION_BUDGET_INVALID", "执行预算超出允许范围", false);
        }
        AdapterExecutionService.ExecutionResult result = composition.adapterExecution().execute(
                new AdapterExecutionService.ExecuteCommand(
                        run.organizationId(), run.runId(), nodeId,
                        new StableId(metadata.idempotencyKey()), stringMap(body, "inputs"),
                        new com.ouisani.aios.core.controlplane.adapter.AgentAdapter.Budget(
                                Duration.ofSeconds(maxDurationSeconds).toMillis(),
                                (int) maxActions, maxOutputBytes),
                        Set.copyOf(strings(body, "permissions")),
                        durationSeconds(body, "approvalTtlSeconds", 300),
                        instant(body, "requestedAt", Instant.now()), agentInstanceId,
                        new StableId(required(body, "delegationId")),
                        optionalOr(body, "requiredApproverRole", ApprovalService.LOCAL_OWNER)));
        return new HttpResult(executionStatus(result), executionDto(result));
    }

    private void ensureRunRegistered(RunRecord run,
                                     MissionPlanRepository.VersionedMission mission) {
        List<StableId> expectedNodes = composition.missions().findPlan(
                        run.missionId(), run.planVersion())
                .map(plan -> plan.nodes().stream().map(value -> value.nodeId()).toList())
                .orElse(List.of());
        composition.runControls().registerRun(new RunApplicationService.RunRegistration(
                run.organizationId(), run.missionId(), run.runId(),
                mission.value().resourceSpaceId(), mission.value().policySet().policySetId(),
                "run-route-" + run.runId().value(), run.submittedAt(), expectedNodes));
    }

    private List<CapabilityRequirement> capabilityRequirements(JsonObject body) {
        List<CapabilityRequirement> result = new ArrayList<>();
        for (JsonObject capability : objects(body, "capabilityRequirements")) {
            result.add(new CapabilityRequirement(new StableId(required(capability, "capabilityId")),
                    SchemaVersion.parse(required(capability, "schemaVersion")),
                    Set.copyOf(strings(capability, "requiredOperations")),
                    com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel
                            .fromValue(required(capability, "minimumGovernance"))));
        }
        return List.copyOf(result);
    }

    private ApiV1RunControlDtos.Node routeNodeDto(ExecutorRouter.RouteDecision decision,
                                                   String actionDigest) {
        return new ApiV1RunControlDtos.Node(decision.request().nodeId().value(), "NOT_STARTED",
                decision.instance().agentProfileId().value(),
                decision.registration().executorId().value(),
                decision.instance().agentInstanceId().value(),
                decision.assignmentLease().leaseId().value(),
                decision.policyLease().leaseId().value(), decision.assignmentLease().expiresAt(),
                actionDigest, decision.request().resourceOperation());
    }

    private void listApprovals(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> {
            ControlPlaneCursor.Page<ApprovalRequest> result = ControlPlaneCursor.page(
                    composition.approvals().findRequests(run.organizationId(), run.runId()),
                    cursor(ctx), limit(ctx));
            return new HttpResult(200, new ApiPage<>(result.items().stream()
                    .map(this::approvalDto).toList(), result.nextCursor(), result.hasMore()));
        });
    }

    private void listAllApprovals(Context ctx) {
        if (!authenticate(ctx)) return;
        String organizationId = optionalOrganizationScope(ctx);
        String queryOrganizationId = ctx.queryParam("organizationId");
        if (queryOrganizationId != null && !queryOrganizationId.isBlank()) {
            queryOrganizationId = queryOrganizationId.trim();
            if (organizationId != null && !organizationId.equals(queryOrganizationId)) {
                error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                return;
            }
            organizationId = queryOrganizationId;
        }
        String runId = optionalQuery(ctx, "runId");
        RiskLevel risk = optionalRisk(ctx.queryParam("risk"));
        ApprovalStatus status = optionalApprovalStatus(ctx.queryParam("status"));
        List<ApprovalRequest> approvals = composition.approvals().findRequests(
                new ApprovalService.ApprovalFilter(organizationId == null ? null
                        : new StableId(organizationId), runId == null ? null : new StableId(runId),
                        risk, status));
        send(ctx, page(approvals.stream().map(this::approvalDto).toList()));
    }

    /** Read-only Organization Operations projection; no database object is serialized here. */
    private void listOperations(Context ctx) {
        if (!authenticate(ctx)) return;
        String organizationId = optionalOrganizationScope(ctx);
        String queryOrganizationId = optionalQuery(ctx, "organizationId");
        if (queryOrganizationId != null) {
            if (organizationId != null && !organizationId.equals(queryOrganizationId)) {
                error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                return;
            }
            organizationId = queryOrganizationId;
        }
        String runId = optionalQuery(ctx, "runId");
        Instant from = queryInstant(ctx, "from", Instant.EPOCH);
        Instant to = queryInstant(ctx, "to", Instant.now());
        String selectedOrganization = organizationId;
        read(ctx, selectedOrganization, ignored -> new HttpResult(200,
                composition.operations().query(new OrganizationOperationsQueryService.Query(
                        selectedOrganization, runId, from, to))));
    }

    private HttpResult changeApproval(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return new HttpResult(404, new ApiErrorResponse(
                ApiError.of("RUN_NOT_FOUND", "Run 不存在", false, traceId(ctx))));
        boolean decisionFieldPresent = body.has("response") || body.has("decision");
        String response = optional(body, "response");
        if (response == null) response = optional(body, "decision");
        if (decisionFieldPresent) {
            if (response == null) {
                return errorResult(422, "APPROVAL_RESPONSE_REQUIRED",
                        "审批决定不能为空", false);
            }
            String normalized = response.toUpperCase(java.util.Locale.ROOT);
            if (!normalized.equals("ALLOW_ONCE") && !normalized.equals("DENY")) {
                return errorResult(422, "APPROVAL_RESPONSE_UNSUPPORTED",
                        "只支持 ALLOW_ONCE 或 DENY", false);
            }
            ApprovalService.ServiceResult<ApprovalRequest> result = composition.approvals().decide(
                    new ApprovalService.DecisionCommand(
                            new StableId(required(body, "decisionId")), run.organizationId(),
                            run.runId(), new StableId(required(body, "agentInstanceId")),
                             required(body, "actionDigest"), normalized,
                             optionalOr(body, "reason", "APPROVAL_DECISION_FROM_API"), true,
                             optionalOr(body, "approverPrincipal", ApprovalService.LOCAL_OWNER),
                             optionalOr(body, "approverRole", ApprovalService.LOCAL_OWNER)));
            if (result.value() == null) return serviceError(result.reasonCode(),
                    "Approval decision was rejected");
            AdapterExecutionService.ExecutionResult execution;
            if (result.outcome() == ApprovalService.Outcome.ALLOWED_ONCE) {
                execution = composition.adapterExecution().continueAfterApproval(
                        new AdapterExecutionService.ApprovalCommand(
                                new StableId(required(body, "decisionId")), run.organizationId(),
                                run.runId(), new StableId(required(body, "agentInstanceId")),
                                required(body, "actionDigest")));
            } else {
                execution = composition.adapterExecution().deny(new StableId(required(body, "decisionId")));
            }
            // The approval decision and the execution continuation are two
            // separate durable facts.  Returning both lets a browser diagnose
            // a missing canonical context without mistaking an ALLOW_ONCE
            // decision for a completed side effect.
            return new HttpResult(200, approvalDto(result.value(), execution));
        }

        if (!body.has("ttlSeconds") || body.get("ttlSeconds").isJsonNull()) {
            return errorResult(422, "APPROVAL_TTL_REQUIRED",
                    "审批请求必须明确提供 TTL", false);
        }

        String bodyRunId = optional(body, "runId");
        if (bodyRunId != null && !run.runId().value().equals(bodyRunId)) {
            return errorResult(403, "INVALID_SCOPE", "请求 Run 作用域不匹配", false);
        }
        ApprovalService.ServiceResult<ApprovalRequest> result = composition.approvals().request(
                new ApprovalService.RequestCommand(
                        new StableId(required(body, "decisionId")), run.organizationId(), run.runId(),
                        new StableId(required(body, "agentInstanceId")),
                        new StableId(required(body, "actionId")), required(body, "actionDigest"),
                        required(body, "parameterSummary"), RiskLevel.valueOf(
                                required(body, "risk").toUpperCase(java.util.Locale.ROOT)),
                        new StableId(required(body, "delegationId")),
                         new PolicySetRef(new StableId(required(body, "policySetId")),
                                 longValue(body, "policyVersion", 1)),
                         required(body, "ruleId"), required(body, "capability"),
                         new ResourceSpaceRef(new StableId(required(body, "resourceSpaceId"))),
                         durationSeconds(body, "ttlSeconds"),
                         optionalOr(body, "identityChain", "legacy"),
                         optionalOr(body, "resourceTarget", "legacy.unknown"),
                         optionalOr(body, "requester", required(body, "agentInstanceId")),
                         optionalOr(body, "requiredApproverRole", ApprovalService.LOCAL_OWNER)));
        if (result.value() == null) return serviceError(result.reasonCode(),
                "Approval request was rejected");
        return new HttpResult(result.outcome() == ApprovalService.Outcome.CREATED ? 201 : 200,
                approvalDto(result.value()));
    }

    private HttpResult revokeApproval(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return new HttpResult(404, new ApiErrorResponse(
                ApiError.of("RUN_NOT_FOUND", "Run 不存在", false, traceId(ctx))));
        String pathApprovalId = ctx.pathParam("approvalId");
        String bodyApprovalId = optional(body, "approvalId");
        if (bodyApprovalId != null && !pathApprovalId.equals(bodyApprovalId)) {
            return errorResult(403, "INVALID_SCOPE", "审批作用域不匹配", false);
        }
        ApprovalService.ServiceResult<ApprovalRequest> result = composition.approvals().revoke(
                new ApprovalService.RevocationCommand(new StableId(pathApprovalId),
                        run.organizationId(), run.runId(),
                        optionalOr(body, "revokedBy", ApprovalService.LOCAL_OWNER),
                        optionalOr(body, "reason", "REVOKED_BY_OPERATOR")));
        if (result.value() == null) return serviceError(result.reasonCode(),
                "Approval revocation was rejected");
        return new HttpResult(200, approvalDto(result.value()));
    }

    /** Creates only an explicitly scoped, short-lived PolicyLease; never a global bypass. */
    private HttpResult createScopedPolicyLease(Context ctx, JsonObject body,
                                               ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return new HttpResult(404, new ApiErrorResponse(
                ApiError.of("RUN_NOT_FOUND", "Run 不存在", false, traceId(ctx))));
        String requestedOrganization = optional(body, "organizationId");
        if (requestedOrganization != null && !run.organizationId().value().equals(requestedOrganization)) {
            return errorResult(403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
        }
        long ttlSeconds = longValue(body, "ttlSeconds", -1);
        if (ttlSeconds <= 0 || ttlSeconds > 3_600) {
            return errorResult(422, "LEASE_TTL_INVALID", "Policy Lease TTL 必须为 1 秒至 1 小时", false);
        }
        String missionId = optionalOr(body, "missionId", run.missionId().value());
        String agentProfileId = optional(body, "agentProfileId");
        var result = composition.resources().issueLease(
                new com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService.LeaseRequest(
                        new StableId(optionalOr(body, "leaseId", "lease-" + UUID.randomUUID())),
                        run.organizationId(), run.runId(),
                        new StableId(required(body, "resourceSpaceId")),
                        new PolicySetRef(new StableId(required(body, "policySetId")),
                                longValue(body, "policyVersion", 1)),
                        new StableId(required(body, "bindingId")),
                        agentProfileId == null ? null : new StableId(agentProfileId),
                        new StableId(missionId),
                        requiredOperation(body), Duration.ofSeconds(ttlSeconds)));
        if (!result.accepted()) {
            return serviceError(result.error() == null ? "POLICY_LEASE_REJECTED" : result.error().code(),
                    result.error() == null ? "Policy Lease 创建被拒绝" : result.error().message());
        }
        var lease = result.value();
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("leaseId", lease.leaseId().value());
        dto.put("organizationId", lease.organizationId().value());
        dto.put("runId", lease.runId().value());
        dto.put("resourceSpaceId", lease.resourceSpace().resourceSpaceId().value());
        dto.put("policySetId", lease.policySet().policySetId().value());
        dto.put("policyVersion", lease.policySet().version());
        dto.put("operations", lease.allowedOperations());
        dto.put("issuedAt", lease.issuedAt());
        dto.put("expiresAt", lease.expiresAt());
        dto.put("scope", "organization/resourceSpace/run/capability/ttl");
        return new HttpResult(201, dto);
    }

    private static String requiredOperation(JsonObject body) {
        String operation = optional(body, "capability");
        if (operation == null) operation = optional(body, "operation");
        if (operation == null) throw new IllegalArgumentException("capability is required");
        return operation;
    }

    /**
     * Issues the explicit root of a run-scoped delegation chain.  A root is
     * never inferred from the authenticated session or from the current node:
     * both AgentInstance identities, the capability set, resource grants and
     * TTL must be supplied and are checked by DelegationLeaseService before
     * the lease is persisted.  This closes the real ALLOW_ONCE path without
     * creating a global grant or a second permission lifecycle.
     */
    private HttpResult createRootDelegation(Context ctx, JsonObject body,
                                            ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        long ttlSeconds = longValue(body, "ttlSeconds", -1);
        if (ttlSeconds <= 0 || ttlSeconds > 3_600) {
            return errorResult(422, "DELEGATION_TTL_INVALID",
                    "Delegation TTL 必须为 1 秒至 1 小时", false);
        }
        List<String> capabilities = strings(body, "capabilities");
        if (capabilities.isEmpty()) capabilities = strings(body, "capabilitySet");
        List<String> grants = strings(body, "resourceGrants");
        if (grants.isEmpty()) grants = strings(body, "grants");
        if (capabilities.isEmpty() || grants.isEmpty()) {
            return errorResult(422, "DELEGATION_SCOPE_REQUIRED",
                    "Delegation 必须明确 capability 和 resource grants", false);
        }
        Instant issuedAt = instant(body, "issuedAt", Instant.now());
        Instant expiresAt;
        try {
            expiresAt = issuedAt.plusSeconds(ttlSeconds);
        } catch (RuntimeException invalid) {
            return errorResult(422, "DELEGATION_TTL_INVALID",
                    "Delegation TTL 无法表示", false);
        }
        DelegationLeaseService.ServiceResult<DelegationLease> result =
                composition.delegations().issueRoot(new DelegationLeaseService.RootRequest(
                        new StableId(required(body, "delegationId")), run.organizationId(),
                        run.runId(), null, new StableId(required(body, "delegatorAgentInstanceId")),
                        new StableId(required(body, "delegateeAgentInstanceId")),
                        Set.copyOf(capabilities), new DelegationResourceScope(
                                new ResourceSpaceRef(new StableId(required(body, "resourceSpaceId"))),
                                Set.copyOf(grants)),
                        DelegationBudget.of(longValue(body, "maxActions", 1)), issuedAt,
                        expiresAt, optionalOr(body, "reason", "RUN_SCOPED_OPERATOR_DELEGATION")));
        if (result.value() == null) {
            return serviceError(result.reasonCode(), "Delegation 创建被拒绝");
        }
        return new HttpResult(result.outcome() == DelegationLeaseService.Outcome.ISSUED
                ? 201 : 200, delegationDto(result.value()));
    }

    private void listDelegations(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> page(
                composition.delegations().repository().findByRun(
                        run.organizationId(), run.runId()).stream().map(this::delegationDto).toList()));
    }

    private HttpResult revokeDelegation(Context ctx, JsonObject body,
                                        ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        StableId delegationId = new StableId(ctx.pathParam("delegationId"));
        DelegationLease existing = composition.delegations().find(delegationId).orElse(null);
        if (existing == null) return errorResult(404, "DELEGATION_NOT_FOUND",
                "Delegation 不存在", false);
        if (!run.organizationId().equals(existing.organizationId())
                || !run.runId().equals(existing.runId())) {
            return errorResult(403, "INVALID_SCOPE", "Delegation 作用域不匹配", false);
        }
        DelegationLeaseService.ServiceResult<DelegationLease> result =
                composition.delegations().revoke(delegationId,
                        longValue(body, "version", existing.version()),
                        optionalOr(body, "reason", "REVOKED_BY_OPERATOR"));
        if (result.value() == null) return serviceError(result.reasonCode(), "Delegation 撤销被拒绝");
        return new HttpResult(200, delegationDto(result.value()));
    }

    private void listArtifacts(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> {
            ControlPlaneCursor.Page<ArtifactRecord> result = ControlPlaneCursor.page(
                    composition.artifacts().findArtifacts(run.organizationId(), run.runId()),
                    cursor(ctx), limit(ctx));
            return new HttpResult(200, new ApiPage<>(result.items().stream()
                    .map(this::artifactDto).toList(), result.nextCursor(), result.hasMore()));
        });
    }

    private void listEvidence(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> page(
                composition.artifacts().findEvidenceForRun(run.organizationId(), run.runId())
                        .stream().map(this::evidenceDto).toList()));
    }

    /**
     * Read-only evidence replay.  The service only reads persisted facts and
     * returns explicit gaps; it never dispatches an adapter, tool, LLM or
     * remote call from this transport path.
     */
    private void replayEvidence(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        read(ctx, run.organizationId().value(), ignored -> {
            EvidenceReplayService.ReplayResult result = composition.evidenceReplay().replay(
                    new EvidenceReplayService.ReplayRequest(run.organizationId(), run.runId()));
            if (result.outcome() != EvidenceReplayService.ReplayOutcome.FOUND) {
                return serviceError(result.reasonCode(), "Run 证据重放未被接受");
            }
            return new HttpResult(200, EvidenceReplayService.toStableMap(result.bundle()));
        });
    }

    /** Creates a deterministic, redacted export descriptor and records its audit fact. */
    private HttpResult exportEvidence(Context ctx, JsonObject body,
                                      ApiCommandMetadata metadata) {
        RunRecord run = runForCommand(ctx);
        if (run == null) return errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false);
        EvidenceReplayService.ExportResult result = composition.evidenceReplay().export(
                new EvidenceReplayService.ExportRequest(run.organizationId(), run.runId(),
                        optionalOr(body, "operatorId", "local-session"),
                        optionalOr(body, "scope", "DEFAULT"),
                        booleanValue(body, "includePrivateMemory", false),
                        booleanValue(body, "includeContent", false)));
        if (result.outcome() != EvidenceReplayService.ExportOutcome.CREATED) {
            return serviceError(result.reasonCode(), "Run 证据导出未被接受");
        }
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("exportId", result.exportId());
        dto.put("manifestDigest", result.manifestDigest());
        dto.put("manifest", JsonParser.parseString(result.manifest()));
        dto.put("files", result.files().stream().map(file -> Map.of(
                "path", file.path(), "digest", file.digest(), "size", file.size(),
                "referenceOnly", file.referenceOnly(), "artifactId", file.artifactId())).toList());
        dto.put("scope", optionalOr(body, "scope", "DEFAULT"));
        dto.put("privateMemory", "REDACTED");
        return new HttpResult(201, dto);
    }

    private void listArtifactEvidence(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        StableId artifactId = new StableId(ctx.pathParam("artifactId"));
        if (composition.artifacts().findArtifacts(run.organizationId(), run.runId()).stream()
                .noneMatch(value -> value.metadata().artifactId().equals(artifactId))) {
            send(ctx, errorResult(404, "ARTIFACT_NOT_FOUND", "Artifact 不存在", false));
            return;
        }
        read(ctx, run.organizationId().value(), ignored -> page(
                composition.artifacts().findEvidenceForArtifact(run.organizationId(), artifactId)
                        .stream().map(this::evidenceDto).toList()));
    }

    private void lineage(Context ctx) {
        RunRecord run = runForRead(ctx);
        if (run == null) return;
        StableId artifactId = new StableId(ctx.pathParam("artifactId"));
        if (composition.artifacts().findArtifacts(run.organizationId(), run.runId()).stream()
                .noneMatch(value -> value.metadata().artifactId().equals(artifactId))) {
            send(ctx, errorResult(404, "ARTIFACT_NOT_FOUND", "Artifact 不存在", false));
            return;
        }
        read(ctx, run.organizationId().value(), ignored -> {
            var result = composition.artifacts().queryLineage(run.organizationId(), artifactId);
            if (result.outcome() != ArtifactEvidenceApplicationService.ReadOutcome.FOUND) {
                return errorResult(statusFor(result.error() == null ? null : result.error().code()),
                        result.error() == null ? "ARTIFACT_NOT_FOUND" : result.error().code(),
                        result.error() == null ? "Artifact 不存在" : result.error().message(), false);
            }
            var value = result.value();
            return new HttpResult(200, new ApiV1ApprovalEvidenceDtos.Lineage(
                    value.organizationId().value(), value.rootArtifactId().value(),
                    value.references().stream().map(StableId::value).toList(),
                    value.missingReferences().stream().map(StableId::value).toList(),
                    value.status().name()));
        });
    }

    private MissionPlanRepository.VersionedMission missionForRead(Context ctx) {
        if (!authenticate(ctx)) return null;
        MissionPlanRepository.VersionedMission mission = composition.missions()
                .findMission(new StableId(ctx.pathParam("missionId"))).orElse(null);
        if (mission == null) {
            send(ctx, errorResult(404, "MISSION_NOT_FOUND", "Mission 不存在", false));
            return null;
        }
        if (!authorizeScope(ctx, mission.value().organizationId().value())) return null;
        return mission;
    }

    private MissionPlanRepository.VersionedMission missionForCommand(Context ctx) {
        if (!authenticate(ctx)) return null;
        MissionPlanRepository.VersionedMission mission = composition.missions()
                .findMission(new StableId(ctx.pathParam("missionId"))).orElse(null);
        if (mission == null) return null;
        ensureCommandScope(ctx, mission.value().organizationId().value());
        return mission;
    }

    private RunRecord runForRead(Context ctx) {
        if (!authenticate(ctx)) return null;
        RunRecord run = composition.missions().findRun(new StableId(ctx.pathParam("runId")))
                .orElse(null);
        if (run == null) {
            send(ctx, errorResult(404, "RUN_NOT_FOUND", "Run 不存在", false));
            return null;
        }
        if (!authorizeScope(ctx, run.organizationId().value())) return null;
        return run;
    }

    private RunRecord runForCommand(Context ctx) {
        if (!authenticate(ctx)) return null;
        RunRecord run = composition.missions().findRun(new StableId(ctx.pathParam("runId")))
                .orElse(null);
        if (run == null) return null;
        ensureCommandScope(ctx, run.organizationId().value());
        return run;
    }

    private void read(Context ctx, String scope, Function<Context, HttpResult> operation) {
        if (!authorize(ctx, scope)) return;
        try {
            send(ctx, operation.apply(ctx));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REQUEST", "请求参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "CONTROL_PLANE_READ_FAILED", "控制面读取失败", true);
        }
    }

    private void command(Context ctx, CommandOperation operation) {
        if (!authorize(ctx, scopeFromPath(ctx))) return;
        String key = ctx.header("Idempotency-Key");
        if (key == null || key.isBlank()) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED", "命令必须提供 Idempotency-Key", false);
            return;
        }
        String body = ctx.body() == null ? "" : ctx.body();
        String cacheKey = ctx.path() + "|" + key.trim();
        String fingerprint = fingerprint(body);
        CachedCommand cached = commands.get(cacheKey);
        if (cached != null) {
            if (!cached.fingerprint().equals(fingerprint)) {
                error(ctx, 409, "IDEMPOTENCY_KEY_CONFLICT", "Idempotency-Key 已用于其他命令", false);
            } else {
                ctx.status(cached.status());
                ctx.contentType("application/json");
                ctx.result(cached.body());
            }
            return;
        }
        try {
            JsonObject json = parseObject(body);
            HttpResult result = operation.apply(ctx, json,
                    new ApiCommandMetadata(key.trim(), traceId(ctx)));
            String serialized = serialize(result.body());
            // A 202 execute response is a transition (WAITING_APPROVAL), not
            // the terminal command result.  Keep the service-level
            // idempotency record, but let a later retry observe the consumed
            // ALLOW_ONCE and persisted result instead of replaying the stale
            // waiting DTO from this transport cache.
            boolean transitionalExecution = result.status() == 202
                    && ctx.path().contains("/nodes/")
                    && ctx.path().endsWith("/execute");
            if (!transitionalExecution && result.status() >= 200 && result.status() < 300) {
                commands.putIfAbsent(cacheKey, new CachedCommand(fingerprint,
                        result.status(), serialized));
            }
            ctx.status(result.status());
            ctx.contentType("application/json");
            ctx.result(serialized);
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REQUEST", "请求参数无效", false);
        } catch (ScopeViolation forbidden) {
            error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "CONTROL_PLANE_COMMAND_FAILED", "控制面命令失败", true);
        }
    }

    private boolean authorize(Context ctx, String scope) {
        if (!authenticate(ctx)) return false;
        return scope == null || authorizeScope(ctx, scope);
    }

    private boolean authenticate(Context ctx) {
        if (AuthManager.instance().verifyContext(ctx)) return true;
        error(ctx, 401, "SESSION_INVALID", "会话失效", false);
        return false;
    }

    private boolean authorizeScope(Context ctx, String scope) {
        String requested = ctx.header("X-Organization-Id");
        if (requested != null && !requested.isBlank() && scope != null
                && !scope.equals(requested.trim())) {
            error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
            return false;
        }
        return true;
    }

    private static String optionalOrganizationScope(Context ctx) {
        String requested = ctx.header("X-Organization-Id");
        return requested == null || requested.isBlank() ? null : requested.trim();
    }

    private void ensureCommandScope(Context ctx, String scope) {
        String requested = ctx.header("X-Organization-Id");
        if (requested != null && !requested.isBlank() && scope != null
                && !scope.equals(requested.trim())) {
            throw new ScopeViolation();
        }
    }

    private String scopeFromPath(Context ctx) {
        String path = ctx.path();
        String marker = "/organizations/";
        int start = path.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        int end = path.indexOf('/', start);
        return end < 0 ? path.substring(start) : path.substring(start, end);
    }

    private ApiV1ResourceDtos.Mission missionDto(MissionPlanRepository.VersionedMission value) {
        MissionSpec mission = value.value();
        return new ApiV1ResourceDtos.Mission(mission.missionId().value(),
                mission.organizationId().value(), mission.resourceSpaceId().value(),
                mission.policySet().policySetId().value(), mission.policySet().version(),
                mission.goal(), value.status().name(), value.version());
    }

    private ApiV1ResourceDtos.PlanVersion planDto(PlanVersion value) {
        return new ApiV1ResourceDtos.PlanVersion(value.missionId().value(), value.version(),
                value.source().name(), value.nodes().stream().map(node -> node.nodeId().value()).toList(),
                null);
    }

    private ApiV1ResourceDtos.Run runDto(RunRecord value) {
        return new ApiV1ResourceDtos.Run(value.runId().value(), value.organizationId().value(),
                value.missionId().value(), value.planVersion(), value.status().name(),
                value.submittedAt(), value.updatedAt());
    }

    private ApiEventDto eventDto(EventEnvelope value) {
        return new ApiEventDto(value.eventId().value(), value.schemaVersion().toString(),
                value.type().name(), value.sequence(), value.timestamp(), value.traceId(),
                id(value.organizationId()), id(value.executorId()), id(value.agentProfileId()),
                id(value.agentInstanceId()), id(value.resourceSpaceId()), id(value.missionId()),
                id(value.runId()), id(value.nodeId()), id(value.policySetId()),
                value.payload().kind(), value.payload().fields());
    }

    private ApiV1ApprovalEvidenceDtos.Approval approvalDto(ApprovalRequest value) {
        return approvalDto(value, null);
    }

    private ApiV1ApprovalEvidenceDtos.Approval approvalDto(
            ApprovalRequest value, AdapterExecutionService.ExecutionResult execution) {
        PolicyDecisionRecord decision = composition.approvals()
                .findDecision(value.decisionId()).orElse(null);
        boolean stale = value.expiresAt().compareTo(Instant.now()) <= 0
                || value.status() == ApprovalStatus.EXPIRED
                || value.status() == ApprovalStatus.REVOKED;
        String policySetId = value.policyVersion() == null
                ? decision == null ? null : decision.policySet().policySetId().value()
                : value.policyVersion().policySetId().value();
        long policyVersion = value.policyVersion() == null
                ? decision == null ? 0 : decision.policySet().version()
                : value.policyVersion().version();
        return new ApiV1ApprovalEvidenceDtos.Approval(value.decisionId().value(),
                value.organizationId().value(), value.runId().value(),
                value.agentInstanceId().value(), value.actionId().value(), value.actionDigest(),
                value.parameterSummary(), value.risk().name(), value.createdAt(),
                value.expiresAt(), value.status().name(),
                decision == null ? null : decision.delegationId().value(),
                policySetId, policyVersion,
                value.ruleId() == null ? decision == null ? null : decision.ruleId() : value.ruleId(),
                value.capability(),
                decision == null ? null : decision.resourceSpace().resourceSpaceId().value(),
                decision == null ? null : decision.effect().name(),
                decision == null ? null : decision.reason(),
                decision == null ? null : decision.humanPrincipal(),
                decision == null ? null : decision.decidedAt(), stale, value.approvalId().value(),
                 value.identityChain(), value.resourceTarget(), value.requester(),
                 value.requiredApproverRole(), value.revokedAt(), value.revokedBy(),
                 value.revocationReason(), execution == null ? null : executionDto(execution));
    }

    private ApiV1ApprovalEvidenceDtos.Artifact artifactDto(ArtifactRecord value) {
        var metadata = value.metadata();
        return new ApiV1ApprovalEvidenceDtos.Artifact(metadata.artifactId().value(),
                metadata.organizationId().value(), metadata.runId().value(),
                id(metadata.producerAgentId()), id(metadata.producerExecutorId()),
                metadata.mediaType(), metadata.schemaVersion().toString(), metadata.locationRef(),
                metadata.contentDigest(), metadata.size(), metadata.createdAt(),
                metadata.inputRefs().stream().map(StableId::value).toList(),
                value.status().name(), value.verificationCode(), id(metadata.resourceSpaceId()),
                metadata.retentionPolicy());
    }

    private Map<String, Object> delegationDto(DelegationLease value) {
        Map<String, Object> dto = new java.util.LinkedHashMap<>();
        dto.put("delegationId", value.delegationId().value());
        dto.put("organizationId", value.organizationId().value());
        dto.put("runId", value.runId().value());
        dto.put("parentDelegationId", id(value.parentDelegationId()));
        dto.put("delegatorAgentInstanceId", value.delegatorAgentInstanceId().value());
        dto.put("delegateeAgentInstanceId", value.delegateeAgentInstanceId().value());
        dto.put("capabilities", value.capabilitySet().stream().sorted().toList());
        dto.put("resourceSpaceId", value.resourceScope().resourceSpace()
                .resourceSpaceId().value());
        dto.put("resourceGrants", value.resourceScope().grants().stream().sorted().toList());
        dto.put("maxActions", value.budget().maxActions());
        dto.put("usedActions", value.budget().usedActions());
        dto.put("issuedAt", value.issuedAt());
        dto.put("expiresAt", value.expiresAt());
        dto.put("status", value.status().name());
        dto.put("reason", value.reason());
        dto.put("version", value.version());
        return java.util.Collections.unmodifiableMap(dto);
    }

    private ApiV1ApprovalEvidenceDtos.Evidence evidenceDto(EvidenceRecord value) {
        return new ApiV1ApprovalEvidenceDtos.Evidence(value.evidenceId().value(),
                value.organizationId().value(), value.runId().value(), id(value.artifactId()),
                id(value.routeDecisionId()), id(value.delegationId()), id(value.policyDecisionId()),
                id(value.approvalId()), id(value.actionId()), id(value.agentMessageId()),
                id(value.memoryRefId()), value.kind(), value.summary(), value.createdAt(),
                value.status().name(), value.gapCode());
    }

    private static String id(StableId value) {
        return value == null ? null : value.value();
    }

    private static HttpResult page(List<?> values) {
        return new HttpResult(200, ApiPage.complete(values));
    }

    private static HttpResult missionServiceError(
            MissionApplicationService.ServiceResult<?> result) {
        String code = result.error() == null ? result.outcome().name() : result.error().code();
        String message = result.error() == null ? "Mission 操作未被接受" : result.error().message();
        return errorResult(statusFor(code), code, message, false);
    }

    private static HttpResult serviceError(String code, String message) {
        String safeCode = code == null || code.isBlank() ? "CONTROL_PLANE_REJECTED" : code;
        return errorResult(statusFor(safeCode), safeCode,
                message == null || message.isBlank() ? "控制面操作未被接受" : message, false);
    }

    private static HttpResult errorResult(int status, String code, String message,
                                          boolean retryable) {
        return new HttpResult(status, new ApiErrorResponse(
                ApiError.of(code, message, retryable, newTraceId())));
    }

    private static int statusFor(String code) {
        if (code == null) return 422;
        if (code.contains("NOT_FOUND")) return 404;
        if (code.contains("SCOPE") || code.contains("ORGANIZATION_MISMATCH")) return 403;
        if (code.contains("CONFLICT") || code.contains("ALREADY")) return 409;
        return 422;
    }

    private static void send(Context ctx, HttpResult result) {
        ctx.status(result.status());
        ctx.contentType("application/json");
        ctx.result(serialize(result.body()));
    }

    private static void error(Context ctx, int status, String code, String message,
                              boolean retryable) {
        send(ctx, errorResult(status, code, message, retryable));
    }

    private static String serialize(Object value) {
        return JSON.toJson(value);
    }

    private static JsonObject parseObject(String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException(
                "request body is empty");
        JsonElement element = JsonParser.parseString(body);
        if (!element.isJsonObject()) throw new IllegalArgumentException(
                "request body must be an object");
        return element.getAsJsonObject();
    }

    private static String required(JsonObject object, String field) {
        String value = optional(object, field);
        if (value == null) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static String optional(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return null;
        String value = object.get(field).getAsString();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String optionalQuery(Context ctx, String name) {
        String value = ctx.queryParam(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Instant queryInstant(Context ctx, String name, Instant fallback) {
        String value = optionalQuery(ctx, name);
        if (value == null) return fallback;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException(name + " must be an ISO-8601 instant", invalid);
        }
    }

    private static RiskLevel optionalRisk(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return RiskLevel.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("risk is invalid", invalid);
        }
    }

    private static ApprovalStatus optionalApprovalStatus(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return ApprovalStatus.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("status is invalid", invalid);
        }
    }

    private static String optionalOr(JsonObject object, String field, String fallback) {
        String value = optional(object, field);
        return value == null ? fallback : value;
    }

    private static long longValue(JsonObject object, String field, long fallback) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return fallback;
        return object.get(field).getAsLong();
    }

    private static boolean booleanValue(JsonObject object, String field, boolean fallback) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return fallback;
        JsonElement value = object.get(field);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(field + " must be boolean");
        }
        return value.getAsBoolean();
    }

    private static List<String> strings(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return List.of();
        if (!object.get(field).isJsonArray()) throw new IllegalArgumentException(
                field + " must be an array");
        List<String> result = new ArrayList<>();
        for (JsonElement element : object.getAsJsonArray(field)) {
            String value = element.getAsString();
            if (value == null || value.isBlank()) throw new IllegalArgumentException(
                    field + " contains blank value");
            result.add(value.trim());
        }
        return List.copyOf(result);
    }

    private static Map<String, String> stringMap(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return Map.of();
        if (!object.get(field).isJsonObject()) throw new IllegalArgumentException(
                field + " must be an object");
        Map<String, String> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.getAsJsonObject(field).entrySet()) {
            if (!entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(field + " values must be strings");
            }
            String key = entry.getKey();
            if (key == null || key.isBlank()) throw new IllegalArgumentException(
                    field + " contains a blank key");
            result.put(key.trim(), entry.getValue().getAsString());
        }
        return Map.copyOf(result);
    }

    private static List<StableId> stringsAsIds(JsonObject object, String field) {
        return strings(object, field).stream().map(StableId::new).toList();
    }

    private static Instant instant(JsonObject object, String field, Instant fallback) {
        String value = optional(object, field);
        if (value == null) return fallback;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException(field + " must be an ISO-8601 instant", invalid);
        }
    }

    private static List<JsonObject> objects(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return List.of();
        if (!object.get(field).isJsonArray()) throw new IllegalArgumentException(
                field + " must be an array");
        List<JsonObject> result = new ArrayList<>();
        for (JsonElement element : object.getAsJsonArray(field)) {
            if (!element.isJsonObject()) throw new IllegalArgumentException(
                    field + " contains a non-object");
            result.add(element.getAsJsonObject());
        }
        return List.copyOf(result);
    }

    private static Duration durationSeconds(JsonObject object, String field) {
        return durationSeconds(object, field, -1);
    }

    private static Duration durationSeconds(JsonObject object, String field, long fallback) {
        long seconds = longValue(object, field, fallback);
        if (seconds <= 0 || seconds > 86_400) throw new IllegalArgumentException(
                field + " is outside the allowed range");
        return Duration.ofSeconds(seconds);
    }

    private static int executionStatus(AdapterExecutionService.ExecutionResult result) {
        return switch (result.status()) {
            case "COMPLETED", "STARTED" -> result.idempotent() ? 200 : 202;
            case "WAITING_APPROVAL" -> 202;
            case "REJECTED" -> 409;
            default -> 500;
        };
    }

    private static ApiV1RunControlDtos.ExecutionResult executionDto(
            AdapterExecutionService.ExecutionResult result) {
        return new ApiV1RunControlDtos.ExecutionResult(result.status(), result.code(),
                result.message(), result.decisionId() == null ? null : result.decisionId().value(),
                result.adapterStatus(), result.summary(), result.artifactIds().stream()
                        .map(StableId::value).toList(), result.idempotent(),
                result.resultId() == null ? null : result.resultId().value());
    }

    private static String cursor(Context ctx) {
        String value = ctx.queryParam("cursor");
        return value == null || value.isBlank() ? "0" : new ApiCursor(value).value();
    }

    private static int limit(Context ctx) {
        String value = ctx.queryParam("limit");
        if (value == null || value.isBlank()) return ControlPlaneCursor.DEFAULT_LIMIT;
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < 1 || parsed > ControlPlaneCursor.MAX_LIMIT) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("limit is invalid", failure);
        }
    }

    private static String traceId(Context ctx) {
        String supplied = ctx.header("X-Trace-Id");
        if (supplied != null && supplied.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) return supplied;
        return newTraceId();
    }

    private static String newTraceId() {
        return "trace-" + UUID.randomUUID();
    }

    private static String fingerprint(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    @FunctionalInterface
    private interface CommandOperation {
        HttpResult apply(Context context, JsonObject body, ApiCommandMetadata metadata);
    }

    private record HttpResult(int status, Object body) {
        private HttpResult {
            if (status < 100 || status > 599) throw new IllegalArgumentException(
                    "invalid HTTP status");
            Objects.requireNonNull(body, "HTTP body must not be null");
        }
    }

    private record CachedCommand(String fingerprint, int status, String body) {
    }

    private static final class ScopeViolation extends RuntimeException {
    }
}
