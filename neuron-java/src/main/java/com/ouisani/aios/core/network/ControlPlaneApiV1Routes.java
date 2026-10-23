package com.ouisani.aios.core.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.api.v1.ApiCommandMetadata;
import com.ouisani.aios.core.controlplane.api.v1.ApiError;
import com.ouisani.aios.core.controlplane.api.v1.ApiErrorResponse;
import com.ouisani.aios.core.controlplane.api.v1.ApiPage;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1ResourceDtos;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.ExecutorHealthService;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationRepository;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceRepository;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * P1-10-B transport module for Executor, Organization and Resource routes.
 *
 * <p>The module only authenticates, validates JSON, maps stable DTOs and
 * delegates to injected application services.  It never serializes a domain
 * record directly and never starts a workflow or execution thread.</p>
 */
public final class ControlPlaneApiV1Routes {

    private static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class,
                    (com.google.gson.JsonSerializer<Instant>) (value, type, context) ->
                            new com.google.gson.JsonPrimitive(value.toString()))
            .create();

    private final ControlPlaneGatewayComposition composition;
    private final ConcurrentMap<String, CachedCommand> commands = new ConcurrentHashMap<>();

    private ControlPlaneApiV1Routes(ControlPlaneGatewayComposition composition) {
        this.composition = Objects.requireNonNull(composition, "control-plane composition must not be null");
    }

    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        if (app == null || composition == null) return;
        new ControlPlaneApiV1Routes(composition).attach(app);
    }

    private void attach(Javalin app) {
        app.get("/api/v1/executors", this::listExecutors);
        app.post("/api/v1/executors", ctx -> command(ctx, "EXECUTORS", this::registerExecutor));
        app.post("/api/v1/executors/{executorId}/health",
                ctx -> command(ctx, "EXECUTOR_HEALTH", this::updateExecutorHealth));
        app.get("/api/v1/executors/{executorId}/capabilities", this::listCapabilities);

        app.get("/api/v1/organizations", this::listOrganizations);
        app.post("/api/v1/organizations", ctx -> command(ctx, "ORGANIZATIONS", this::createOrganization));
        app.get("/api/v1/organizations/{organizationId}/roles", this::listRoles);
        app.post("/api/v1/organizations/{organizationId}/roles", ctx -> command(ctx, "ROLES", this::createRole));
        app.get("/api/v1/organizations/{organizationId}/agent-profiles", this::listProfiles);
        app.post("/api/v1/organizations/{organizationId}/agent-profiles",
                ctx -> command(ctx, "AGENT_PROFILES", this::createProfile));
        app.get("/api/v1/organizations/{organizationId}/executor-assignments", this::listAssignments);
        app.post("/api/v1/organizations/{organizationId}/executor-assignments",
                ctx -> command(ctx, "EXECUTOR_ASSIGNMENTS", this::createAssignment));

        app.get("/api/v1/organizations/{organizationId}/resource-spaces", this::listResourceSpaces);
        app.post("/api/v1/organizations/{organizationId}/resource-spaces",
                ctx -> command(ctx, "RESOURCE_SPACES", this::createResourceSpace));
        app.get("/api/v1/organizations/{organizationId}/policies", this::listPolicies);
        app.post("/api/v1/organizations/{organizationId}/policies",
                ctx -> command(ctx, "POLICIES", this::createPolicy));
        app.post("/api/v1/organizations/{organizationId}/policy-bindings",
                ctx -> command(ctx, "POLICY_BINDINGS", this::createPolicyBinding));
    }

    private void listExecutors(Context ctx) {
        read(ctx, null, ignored -> page(composition.executorRegistry().findAll().stream()
                .map(this::executorDto).toList()));
    }

    private HttpResult registerExecutor(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        List<CapabilityDescriptor> capabilities = new ArrayList<>();
        for (JsonObject capability : objects(body, "capabilities")) {
            capabilities.add(new CapabilityDescriptor(
                    new StableId(required(capability, "capabilityId")),
                    required(capability, "name"),
                    SchemaVersion.parse(required(capability, "schemaVersion")),
                    Set.copyOf(strings(capability, "operations")),
                    GovernanceLevel.fromValue(required(capability, "minimumGovernance"))));
        }
        ExecutorRegistry.RegistrationRequest request = new ExecutorRegistry.RegistrationRequest(
                required(body, "executorId"), required(body, "adapterType"),
                SchemaVersion.parse(required(body, "protocolVersion")),
                GovernanceLevel.fromValue(required(body, "governanceLevel")),
                capabilities, metadata.idempotencyKey());
        ExecutorRegistry.RegistrationResult result = composition.executorRegistry().register(request);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(result.outcome() == ExecutorRegistry.Outcome.CREATED ? 201 : 200,
                executorDto(result.snapshot()));
    }

    private HttpResult updateExecutorHealth(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        ExecutorStatus status = ExecutorStatus.fromValue(optionalOr(body, "status", "AVAILABLE"));
        Long observedMonotonic = body.has("monotonicObservedAt")
                ? longValue(body, "monotonicObservedAt", -1) : body.has("observedAt")
                ? longValue(body, "observedAt", -1) : null;
        if (observedMonotonic != null && observedMonotonic < 0) {
            throw new IllegalArgumentException("monotonicObservedAt must not be negative");
        }
        Instant wallClockAt = optionalInstant(body, "wallClockAt");
        String clockDomainId = optional(body, "clockDomainId");
        String reasonCode = optional(body, "reasonCode");
        ExecutorHealthService.HeartbeatResult result = composition.executorHealth().heartbeat(
                new ExecutorHealthService.HeartbeatRequest(new StableId(ctx.pathParam("executorId")),
                        observedMonotonic, wallClockAt, clockDomainId, status, reasonCode));
        if (!result.accepted()) {
            return serviceError(null, result.reasonCode().isBlank()
                    ? result.outcome().name() : result.reasonCode());
        }
        ExecutorRegistry.ExecutorSnapshot snapshot = composition.executorRegistry()
                .find(new StableId(ctx.pathParam("executorId"))).orElse(null);
        if (snapshot == null) return serviceError(null, "EXECUTOR_NOT_FOUND");
        return new HttpResult(200, executorDto(snapshot));
    }

    private void listCapabilities(Context ctx) {
        read(ctx, null, ignored -> {
            StableId id = new StableId(ctx.pathParam("executorId"));
            Optional<ExecutorRegistry.ExecutorSnapshot> snapshot = composition.executorRegistry().find(id);
            if (snapshot.isEmpty()) return serviceError(null, "EXECUTOR_NOT_FOUND");
            return page(snapshot.get().registration().capabilities().stream()
                    .map(this::capabilityDto).toList());
        });
    }

    private void listOrganizations(Context ctx) {
        read(ctx, null, ignored -> page(composition.organizations().findOrganizations().stream()
                .map(this::organizationDto).toList()));
    }

    private HttpResult createOrganization(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        String policySetId = optional(body, "policySetId");
        Organization value = new Organization(new StableId(required(body, "organizationId")),
                first(body, "displayName", "name"),
                OrganizationStatus.fromValue(optionalOr(body, "status", "ACTIVE")),
                policySetId == null ? null : new StableId(policySetId));
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedOrganization> result =
                composition.organizations().createOrganization(value);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(201, organizationDto(result.value()));
    }

    private void listRoles(Context ctx) {
        organizationRead(ctx, ignored -> page(composition.organizations()
                .findRoles(new StableId(ctx.pathParam("organizationId"))).stream()
                .map(this::roleDto).toList()));
    }

    private HttpResult createRole(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        List<CapabilityRequirement> requirements = new ArrayList<>();
        for (JsonObject capability : objects(body, "capabilityRequirements")) {
            requirements.add(new CapabilityRequirement(
                    new StableId(required(capability, "capabilityId")),
                    SchemaVersion.parse(required(capability, "schemaVersion")),
                    Set.copyOf(strings(capability, "requiredOperations")),
                    GovernanceLevel.fromValue(required(capability, "minimumGovernance"))));
        }
        RoleDefinition value = new RoleDefinition(new StableId(required(body, "roleId")),
                organizationId, required(body, "name"), optionalOr(body, "description", ""), requirements);
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedRole> result =
                composition.organizations().createRole(value);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(201, roleDto(result.value()));
    }

    private void listProfiles(Context ctx) {
        organizationRead(ctx, ignored -> page(composition.organizations()
                .findProfiles(new StableId(ctx.pathParam("organizationId"))).stream()
                .map(this::profileDto).toList()));
    }

    private HttpResult createProfile(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        AgentProfile value = new AgentProfile(new StableId(required(body, "agentProfileId")),
                organizationId, new StableId(required(body, "roleId")),
                first(body, "displayName", "name"), optionalOr(body, "instructions", ""),
                optionalOr(body, "memoryScope", "run"), booleanValue(body, "active", true));
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedProfile> result =
                composition.organizations().createProfile(value);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(201, profileDto(result.value()));
    }

    private void listAssignments(Context ctx) {
        organizationRead(ctx, ignored -> page(composition.organizations()
                .findAssignments(new StableId(ctx.pathParam("organizationId"))).stream()
                .map(this::assignmentDto).toList()));
    }

    private HttpResult createAssignment(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        ExecutorAssignment value = new ExecutorAssignment(new StableId(required(body, "assignmentId")),
                organizationId, new StableId(required(body, "agentProfileId")),
                new StableId(required(body, "executorId")), integerValue(body, "priority", 0),
                instant(body, "validFrom", Instant.now()), optionalInstant(body, "validUntil"));
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedAssignment> result =
                composition.organizations().createAssignment(value);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(201, assignmentDto(result.value()));
    }

    private void listResourceSpaces(Context ctx) {
        organizationRead(ctx, ignored -> page(composition.resources()
                .findResourceSpaces(new StableId(ctx.pathParam("organizationId"))).stream()
                .map(this::resourceSpaceDto).toList()));
    }

    private HttpResult createResourceSpace(Context ctx, JsonObject body, ApiCommandMetadata ignored) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        String secretRef = optional(body, "secretRef");
        ResourceSpace value = new ResourceSpace(new StableId(required(body, "resourceSpaceId")),
                organizationId, required(body, "connectorType"), required(body, "rootLocator"),
                booleanValue(body, "readOnly", true), booleanValue(body, "writeAllowed", false),
                strings(body, "prohibitedRanges"), secretRef == null ? null : new SecretRef(secretRef),
                required(body, "retentionPolicy"));
        ResourceSpaceApplicationService.ServiceResult<ResourceSpaceRepository.VersionedResourceSpace> result =
                composition.resources().createResourceSpace(value);
        if (!result.accepted()) return serviceError(result.error(), result.outcome().name());
        return new HttpResult(201, resourceSpaceDto(result.value()));
    }

    private void listPolicies(Context ctx) {
        organizationRead(ctx, ignored -> page(composition.resources()
                .findPolicySets(new StableId(ctx.pathParam("organizationId"))).stream()
                .map(this::policyDto).toList()));
    }

    private HttpResult createPolicy(Context ctx, JsonObject body, ApiCommandMetadata metadata) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        Set<StableId> resources = new java.util.LinkedHashSet<>();
        for (String value : strings(body, "resourceSpaceIds")) resources.add(new StableId(value));
        PolicySet value = new PolicySet(
                new PolicySetRef(new StableId(required(body, "policySetId")),
                        longValue(body, "policyVersion", 1L)), organizationId,
                Set.copyOf(strings(body, "allowedOperations")), resources);

        // The old P1 row is a compatibility projection, never the first fact.
        ResourceSpaceApplicationService.ServiceError validation =
                composition.resources().validatePolicySet(value);
        if (validation != null) return serviceError(validation, validation.code());

        // The application service owns one SQLite transaction: canonical
        // PolicyVersion first, then the old P1 projection.  A projection
        // failure therefore rolls the canonical insert back as well.
        var canonical = composition.policyVersions().importLegacyPolicyWithProjection(value,
                "api-v1:" + metadata.idempotencyKey());
        if (!canonical.accepted()) return policyProjectionServiceError(canonical);
        return new HttpResult(canonical.outcome()
                == com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService.Outcome.IDEMPOTENT
                ? 200 : 201, policyDto(canonical.projection()));
    }

    private HttpResult createPolicyBinding(Context ctx, JsonObject body,
                                            ApiCommandMetadata metadata) {
        StableId organizationId = scopedOrganization(ctx, required(body, "organizationId"));
        StableId profileId = optional(body, "agentProfileId") == null
                ? null : new StableId(optional(body, "agentProfileId"));
        StableId missionId = optional(body, "missionId") == null
                ? null : new StableId(optional(body, "missionId"));
        PolicyBinding value = new PolicyBinding(new StableId(required(body, "bindingId")),
                organizationId,
                new PolicySetRef(new StableId(required(body, "policySetId")),
                        longValue(body, "policyVersion", 1L)), profileId, missionId);
        ResourceSpaceApplicationService.ServiceError validation =
                composition.resources().validatePolicyBinding(value);
        if (validation != null) return serviceError(validation, validation.code());

        // Canonical binding and the old P1 row are one transaction.  The P1
        // row is a projection only; it is never written before the immutable
        // PolicyVersionBinding exists.
        var canonical = composition.policyVersions().bindLegacyPolicyWithProjection(
                value, "api-v1:" + metadata.idempotencyKey());
        if (!canonical.accepted()) return policyBindingProjectionServiceError(canonical);
        return new HttpResult(canonical.outcome()
                == com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService.Outcome.IDEMPOTENT
                ? 200 : 201, policyBindingDto(canonical.projection()));
    }

    private void organizationRead(Context ctx, Function<Context, HttpResult> operation) {
        String organizationId = ctx.pathParam("organizationId");
        read(ctx, organizationId, operation);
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

    private void command(Context ctx, String resource, CommandOperation operation) {
        if (!authorize(ctx, scopeFromContext(ctx))) return;
        String key = ctx.header("Idempotency-Key");
        if (key == null || key.isBlank()) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED", "命令必须提供 Idempotency-Key", false);
            return;
        }
        String body = ctx.body() == null ? "" : ctx.body();
        String fingerprint = fingerprint(resource + "|" + body);
        String cacheKey = resource + "|" + key.trim();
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
            ApiCommandMetadata metadata = new ApiCommandMetadata(key.trim(), traceId(ctx));
            HttpResult result = operation.apply(ctx, json, metadata);
            String serialized = serialize(result.body());
            if (result.status() >= 200 && result.status() < 300) {
                commands.putIfAbsent(cacheKey, new CachedCommand(fingerprint, result.status(), serialized));
            }
            ctx.status(result.status());
            ctx.contentType("application/json");
            ctx.result(serialized);
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REQUEST", "请求参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "CONTROL_PLANE_COMMAND_FAILED", "控制面命令失败", true);
        }
    }

    private boolean authorize(Context ctx, String scope) {
        if (!AuthManager.instance().verifyContext(ctx)) {
            error(ctx, 401, "SESSION_INVALID", "会话失效", false);
            return false;
        }
        String requestedScope = ctx.header("X-Organization-Id");
        if (requestedScope != null && !requestedScope.isBlank()
                && scope != null && !scope.equals(requestedScope.trim())) {
            error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
            return false;
        }
        return true;
    }

    private StableId scopedOrganization(Context ctx, String organizationId) {
        String requested = ctx.header("X-Organization-Id");
        if (requested != null && !requested.isBlank() && !requested.trim().equals(organizationId)) {
            throw new IllegalArgumentException("organization scope mismatch");
        }
        return new StableId(organizationId);
    }

    private String scopeFromContext(Context ctx) {
        String path = ctx.path();
        if (path.contains("/organizations/")) {
            String marker = "/organizations/";
            int start = path.indexOf(marker) + marker.length();
            int end = path.indexOf('/', start);
            return end < 0 ? path.substring(start) : path.substring(start, end);
        }
        return null;
    }

    private ApiV1ResourceDtos.Executor executorDto(ExecutorRegistry.ExecutorSnapshot snapshot) {
        var registration = snapshot.registration();
        var health = composition.executorHealth().find(registration.executorId()).orElse(null);
        return new ApiV1ResourceDtos.Executor(registration.executorId().value(),
                registration.adapterType(), registration.protocolVersion().toString(),
                registration.status().name(), registration.governanceLevel().name(),
                registration.capabilities().stream().map(this::capabilityDto).toList(),
                snapshot.observedAt() <= 0 ? null : Instant.ofEpochMilli(snapshot.observedAt()),
                health == null ? null : health.state().name(),
                health == null ? null : health.lastHeartbeatAt());
    }

    private ApiV1ResourceDtos.Capability capabilityDto(CapabilityDescriptor value) {
        return new ApiV1ResourceDtos.Capability(value.capabilityId().value(), value.name(),
                value.schemaVersion().toString(), value.operations(), value.minimumGovernance().name());
    }

    private ApiV1ResourceDtos.Organization organizationDto(OrganizationRepository.VersionedOrganization value) {
        return new ApiV1ResourceDtos.Organization(value.value().organizationId().value(),
                value.value().name(), value.value().status().name(), value.version());
    }

    private ApiV1ResourceDtos.Role roleDto(OrganizationRepository.VersionedRole value) {
        return new ApiV1ResourceDtos.Role(value.value().roleId().value(),
                value.value().organizationId().value(), value.value().name(), value.value().description(),
                value.value().capabilityRequirements().stream()
                        .map(requirement -> requirement.capabilityId().value() + "@"
                                + requirement.schemaVersion()).toList(), value.version());
    }

    private ApiV1ResourceDtos.AgentProfile profileDto(OrganizationRepository.VersionedProfile value) {
        return new ApiV1ResourceDtos.AgentProfile(value.value().agentProfileId().value(),
                value.value().organizationId().value(), value.value().roleId().value(),
                value.value().displayName(), value.value().active(), value.version());
    }

    private ApiV1ResourceDtos.ExecutorAssignment assignmentDto(
            OrganizationRepository.VersionedAssignment value) {
        return new ApiV1ResourceDtos.ExecutorAssignment(value.value().assignmentId().value(),
                value.value().organizationId().value(), value.value().agentProfileId().value(),
                value.value().executorId().value(), value.value().priority(), value.value().validFrom(),
                value.value().validUntil(), value.version());
    }

    private ApiV1ResourceDtos.ResourceSpace resourceSpaceDto(
            ResourceSpaceRepository.VersionedResourceSpace value) {
        ResourceSpace resource = value.value();
        String access = resource.readOnly() ? "READ_ONLY" : resource.writeAllowed() ? "READ_WRITE" : "DENY";
        return new ApiV1ResourceDtos.ResourceSpace(resource.resourceSpaceId().value(),
                resource.organizationId().value(), resource.connectorType(), access,
                resource.retentionPolicy(), value.version());
    }

    private ApiV1ResourceDtos.Policy policyDto(ResourceSpaceRepository.VersionedPolicySet value) {
        PolicySet policy = value.value();
        return new ApiV1ResourceDtos.Policy(policy.policySet().policySetId().value(),
                policy.organizationId().value(), policy.policySet().version(),
                policy.resourceSpaceIds().stream().map(StableId::value).collect(java.util.stream.Collectors.toSet()),
                "ACTIVE");
    }

    private ApiV1ResourceDtos.PolicyBinding policyBindingDto(PolicyBinding value) {
        return new ApiV1ResourceDtos.PolicyBinding(value.bindingId().value(),
                value.organizationId().value(), value.policySet().policySetId().value(),
                value.policySet().version(), value.agentProfileId() == null
                        ? null : value.agentProfileId().value(),
                value.missionId() == null ? null : value.missionId().value());
    }

    private static HttpResult page(List<?> items) {
        return new HttpResult(200, ApiPage.complete(items));
    }

    private static HttpResult serviceError(Object error, String fallback) {
        if (error instanceof ExecutorRegistry.RegistryError value) {
            return new HttpResult(statusFor(value.code()), new ApiErrorResponse(
                    ApiError.of(value.code(), value.message(), false, newTraceId())));
        }
        if (error instanceof OrganizationApplicationService.ServiceError value) {
            return new HttpResult(statusFor(value.code()), new ApiErrorResponse(
                    ApiError.of(value.code(), value.message(), false, newTraceId())));
        }
        if (error instanceof ResourceSpaceApplicationService.ServiceError value) {
            return new HttpResult(statusFor(value.code()), new ApiErrorResponse(
                    ApiError.of(value.code(), value.message(), false, newTraceId())));
        }
        return new HttpResult(statusFor(fallback), new ApiErrorResponse(
                ApiError.of(fallback, "控制面请求未被接受", false, newTraceId())));
    }

    private static HttpResult policyServiceError(
            com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService.ServiceResult<?> result) {
        String code = result.error() == null ? result.outcome().name() : result.error().code();
        String message = result.error() == null ? "canonical policy migration was rejected"
                : result.error().message();
        return new HttpResult(statusFor(code), new ApiErrorResponse(
                ApiError.of(code, message, false, newTraceId())));
    }

    private static HttpResult policyProjectionServiceError(
            com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService.CanonicalProjectionResult result) {
        String code = result.error() == null ? result.outcome().name() : result.error().code();
        String message = result.error() == null ? "canonical policy projection was rejected"
                : result.error().message();
        return new HttpResult(statusFor(code), new ApiErrorResponse(
                ApiError.of(code, message, false, newTraceId())));
    }

    private static HttpResult policyBindingProjectionServiceError(
            com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService.CanonicalBindingResult result) {
        String code = result.error() == null ? result.outcome().name() : result.error().code();
        String message = result.error() == null ? "canonical policy binding projection was rejected"
                : result.error().message();
        return new HttpResult(statusFor(code), new ApiErrorResponse(
                ApiError.of(code, message, false, newTraceId())));
    }

    private static int statusFor(String code) {
        if (code == null) return 422;
        if (code.contains("NOT_FOUND")) return 404;
        if (code.contains("CONFLICT") || code.contains("ALREADY")) return 409;
        return 422;
    }

    private static void send(Context ctx, HttpResult result) {
        ctx.status(result.status());
        ctx.contentType("application/json");
        ctx.result(serialize(result.body()));
    }

    private static void error(Context ctx, int status, String code, String message, boolean retryable) {
        send(ctx, new HttpResult(status, new ApiErrorResponse(
                ApiError.of(code, message, retryable, traceId(ctx)))));
    }

    private static String serialize(Object value) {
        return JSON.toJson(value);
    }

    private static JsonObject parseObject(String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException("request body is empty");
        JsonElement element = JsonParser.parseString(body);
        if (!element.isJsonObject()) throw new IllegalArgumentException("request body must be an object");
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

    private static String first(JsonObject object, String primary, String fallback) {
        String value = optional(object, primary);
        return value == null ? required(object, fallback) : value;
    }

    private static String optionalOr(JsonObject object, String field, String fallback) {
        String value = optional(object, field);
        return value == null ? fallback : value;
    }

    private static boolean booleanValue(JsonObject object, String field, boolean fallback) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return fallback;
        return object.get(field).getAsBoolean();
    }

    private static int integerValue(JsonObject object, String field, int fallback) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return fallback;
        return object.get(field).getAsInt();
    }

    private static long longValue(JsonObject object, String field, long fallback) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return fallback;
        return object.get(field).getAsLong();
    }

    private static List<String> strings(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return List.of();
        if (!object.get(field).isJsonArray()) throw new IllegalArgumentException(field + " must be an array");
        List<String> values = new ArrayList<>();
        for (JsonElement element : object.getAsJsonArray(field)) {
            String value = element.getAsString();
            if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " contains blank value");
            values.add(value.trim());
        }
        return List.copyOf(values);
    }

    private static List<JsonObject> objects(JsonObject object, String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) return List.of();
        if (!object.get(field).isJsonArray()) throw new IllegalArgumentException(field + " must be an array");
        List<JsonObject> values = new ArrayList<>();
        for (JsonElement element : object.getAsJsonArray(field)) {
            if (!element.isJsonObject()) throw new IllegalArgumentException(field + " contains a non-object");
            values.add(element.getAsJsonObject());
        }
        return List.copyOf(values);
    }

    private static Instant instant(JsonObject object, String field, Instant fallback) {
        String value = optional(object, field);
        if (value == null) return fallback;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException(field + " must be an ISO-8601 instant");
        }
    }

    private static Instant optionalInstant(JsonObject object, String field) {
        String value = optional(object, field);
        if (value == null) return null;
        return instant(object, field, null);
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
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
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
            if (status < 100 || status > 599) throw new IllegalArgumentException("invalid HTTP status");
            Objects.requireNonNull(body, "HTTP body must not be null");
        }
    }

    private record CachedCommand(String fingerprint, int status, String body) {
    }
}
