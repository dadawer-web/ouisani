package com.ouisani.aios.core.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.ouisani.aios.core.controlplane.api.v1.ApiError;
import com.ouisani.aios.core.controlplane.api.v1.ApiErrorResponse;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1RunControlDtos;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1ResumeDtos;
import com.ouisani.aios.core.controlplane.api.v1.ApiV1ResumeLeaseDtos;
import com.ouisani.aios.core.controlplane.application.MissionPlanRepository;
import com.ouisani.aios.core.controlplane.application.ManualExternalStatusQueryService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.application.RunContinuationService;
import com.ouisani.aios.core.controlplane.application.ExecutorReplacementService;
import com.ouisani.aios.core.controlplane.application.RunResumeDispatchQueryService;
import com.ouisani.aios.core.controlplane.application.RunResumeLeaseQueryService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * P1-12-B transport boundary for Local Alpha Run control.
 *
 * <p>The route only authenticates, validates scope and maps stable DTOs.  It
 * delegates PAUSE/CANCEL to the injected RunApplicationService; it never
 * starts a thread, touches the legacy workflow engine or calls a Tool.</p>
 */
public final class ControlPlaneApiV1RunControlRoutes {

    private static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class,
                    (com.google.gson.JsonSerializer<Instant>) (value, type, context) ->
                            new com.google.gson.JsonPrimitive(value.toString()))
            .create();

    private final ControlPlaneGatewayComposition composition;

    private ControlPlaneApiV1RunControlRoutes(ControlPlaneGatewayComposition composition) {
        this.composition = Objects.requireNonNull(composition,
                "control-plane composition must not be null");
    }

    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        if (app == null || composition == null) return;
        new ControlPlaneApiV1RunControlRoutes(composition).attach(app);
    }

    private void attach(Javalin app) {
        app.get("/api/v1/runs/{runId}/control-state", this::controlState);
        app.post("/api/v1/runs/{runId}/control", this::control);
        app.get("/api/v1/runs/{runId}/resume-dispatches", this::resumeDispatches);
        app.get("/api/v1/runs/{runId}/resume-leases", this::resumeLeases);
        app.get("/api/v1/runs/{runId}/checkpoints", this::checkpoints);
        app.post("/api/v1/runs/{runId}/resume", this::resume);
        app.post("/api/v1/runs/{runId}/nodes/{nodeId}/replace-executor",
                this::replaceExecutor);
        app.post("/api/v1/runs/{runId}/resume-dispatches/{dispatchId}/status",
                this::externalStatus);
    }

    /**
     * Canonical Resume command.  This endpoint intentionally does not call a
     * legacy recovery route or accept a caller supplied principal.  The
     * continuation service validates the immutable checkpoint, invalidates
     * stale authorization facts and delegates re-routing to its injected
     * RuntimeRebuilder.  A composition without that runtime returns a
     * structured fail-closed response instead of pretending to resume.
     */
    private void resume(Context ctx) {
        RunRecord run = findRun(ctx, true);
        if (run == null) return;
        String idempotencyKey = ctx.header("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || !idempotencyKey.equals(idempotencyKey.trim())) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED",
                    "Resume 命令必须提供 Idempotency-Key", false);
            return;
        }
        try {
            JsonObject body = parseObject(ctx.body());
            String requestedOrganization = optional(body, "organizationId");
            if (requestedOrganization != null
                    && !requestedOrganization.equals(run.organizationId().value())) {
                error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                return;
            }
            String requestedBy = AuthManager.instance().verifiedIdentity(ctx);
            if (requestedBy == null || requestedBy.isBlank()) {
                error(ctx, 401, "SESSION_INVALID", "会话失效", false);
                return;
            }
            RunContinuationService.ResumeResult result = composition.continuations().resume(
                    new RunContinuationService.ResumeCommand(
                            run.organizationId(), run.runId(),
                            new StableId(required(body, "checkpointId")), idempotencyKey.trim(),
                            requestedBy, Instant.now()));
            if (result.outcome() == RunContinuationService.Outcome.REJECTED) {
                int status = result.reasonCode().equals("CONTINUATION_RUNTIME_NOT_CONFIGURED")
                        ? 503 : 409;
                error(ctx, status, result.reasonCode(), "Resume 未执行",
                        status == 503);
                return;
            }
            int status = result.outcome() == RunContinuationService.Outcome.IN_PROGRESS ? 202 : 200;
            send(ctx, new HttpResult(status, new ApiV1RunControlDtos.ResumeResult(
                    result.outcome().name(), result.reasonCode(),
                    result.operationId() == null ? null : result.operationId().value(),
                    result.actions().stream()
                            .map(ControlPlaneApiV1RunControlRoutes::resumeActionDto).toList(),
                    nullable(result.newAgentInstanceId()),
                    nullable(result.newExecutionLeaseId()))));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_RESUME_REQUEST", "Resume 参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "RESUME_FAILED", "Resume 命令失败", true);
        }
    }

    private static ApiV1RunControlDtos.ResumeAction resumeActionDto(
            RunContinuationService.ActionDisposition value) {
        return new ApiV1RunControlDtos.ResumeAction(
                value.actionId().value(), value.disposition().name(), value.oldActionDigest(),
                value.resultRef(), value.oldPolicyDecisionId() == null
                        ? null : value.oldPolicyDecisionId().value(),
                value.oldApprovalId() == null ? null : value.oldApprovalId().value());
    }

    /**
     * Human-selected replacement command.  Only the old durable identities
     * and an optional preferred Executor cross the transport boundary; the
     * service reconstructs capability/policy/delegation context from the
     * canonical facts and rejects incomplete context.
     */
    private void replaceExecutor(Context ctx) {
        RunRecord run = findRun(ctx, true);
        if (run == null) return;
        String idempotencyKey = ctx.header("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || !idempotencyKey.equals(idempotencyKey.trim())) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED",
                    "Executor replacement 必须提供 Idempotency-Key", false);
            return;
        }
        try {
            JsonObject body = parseObject(ctx.body());
            String requestedOrganization = optional(body, "organizationId");
            if (requestedOrganization != null
                    && !requestedOrganization.equals(run.organizationId().value())) {
                error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                return;
            }
            String operatorId = AuthManager.instance().verifiedIdentity(ctx);
            if (operatorId == null || operatorId.isBlank()) {
                error(ctx, 401, "SESSION_INVALID", "会话失效", false);
                return;
            }
            String eligibility = optionalOr(body, "eligibility", "NOT_STARTED");
            ExecutorReplacementService.ReplacementEligibility parsedEligibility =
                    ExecutorReplacementService.ReplacementEligibility.valueOf(
                            eligibility.toUpperCase(java.util.Locale.ROOT));
            String oldAgent = required(body, "oldAgentInstanceId");
            String oldLease = required(body, "oldExecutionLeaseId");
            String preferred = optional(body, "preferredExecutorId");
            ExecutorReplacementService.ReplacementResult result = composition.executorReplacements()
                    .replaceForRun(new ExecutorReplacementService.ManualReplacementCommand(
                            new StableId(idempotencyKey.trim()), run.organizationId(), run.runId(),
                            new StableId(ctx.pathParam("nodeId")), new StableId(oldAgent),
                            new StableId(oldLease), preferred == null ? null : new StableId(preferred),
                            parsedEligibility, optional(body, "safeRetryEvidenceId"),
                            optional(body, "actionId"),
                            optional(body, "checkpointId") == null ? null
                                    : new StableId(optional(body, "checkpointId")),
                            optionalOr(body, "reason", "OPERATOR_REQUESTED_REPLACEMENT"), operatorId,
                            Instant.now()));
            if (result.outcome() == ExecutorReplacementService.Outcome.REJECTED) {
                error(ctx, 409, result.reasonCode(), "Executor replacement 未执行", false);
                return;
            }
            int status = result.outcome() == ExecutorReplacementService.Outcome.WAITING_EXECUTOR
                    ? 202 : 200;
            send(ctx, new HttpResult(status, replacementResultDto(result)));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REPLACEMENT_REQUEST",
                    "Executor replacement 参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "EXECUTOR_REPLACEMENT_FAILED",
                    "Executor replacement 命令失败", true);
        }
    }

    private static ApiV1RunControlDtos.ReplacementResult replacementResultDto(
            com.ouisani.aios.core.controlplane.application.ExecutorReplacementService.ReplacementResult value) {
        return new ApiV1RunControlDtos.ReplacementResult(value.outcome().name(), value.reasonCode(),
                value.message(), value.replacementId().value(),
                nullable(value.oldAgentInstanceId()), nullable(value.oldExecutorId()),
                nullable(value.newAgentInstanceId()), nullable(value.newExecutorId()),
                nullable(value.newExecutionLeaseId()), nullable(value.newDelegationId()),
                nullable(value.evidenceId()));
    }

    private void resumeLeases(Context ctx) {
        RunRecord run = findRun(ctx, false);
        if (run == null) return;
        try {
            RunResumeLeaseQueryService.QueryResult result = composition.resumeLeaseQuery()
                    .findByRun(run.organizationId(), run.runId());
            if (result.outcome() == RunResumeLeaseQueryService.Outcome.NOT_FOUND) {
                error(ctx, 404, result.reasonCode(), "Run 不存在", false);
                return;
            }
            if (result.outcome() == RunResumeLeaseQueryService.Outcome.DENIED) {
                error(ctx, 403, result.reasonCode(), "请求组织作用域不匹配", false);
                return;
            }
            send(ctx, new HttpResult(200, new ApiV1ResumeLeaseDtos.LeasePage(
                    result.organizationId().value(),
                    result.runId().value(), result.runStatus(), result.leases().stream()
                            .map(ControlPlaneApiV1RunControlRoutes::leaseDto).toList())));
        } catch (RuntimeException failure) {
            error(ctx, 500, "RESUME_LEASE_QUERY_FAILED", "Resume Lease 查询失败", true);
        }
    }

    /** Canonical checkpoint picker; it is separate from the legacy adapter dispatch list. */
    private void checkpoints(Context ctx) {
        RunRecord run = findRun(ctx, false);
        if (run == null) return;
        try {
            List<com.ouisani.aios.core.controlplane.application.RunCheckpoint> values =
                    composition.continuations().reusableCheckpoints(
                            run.organizationId(), run.runId());
            send(ctx, new HttpResult(200, values.stream()
                    .map(value -> new ApiV1RunControlDtos.CheckpointSummary(
                            value.checkpointId().value(), value.nodeId().value(),
                            value.replayability().name(), nullable(value.actionId()), value.actionDigest(),
                            value.summary(), value.createdAt(), value.checksumMatches(),
                            value.isSupportedSchema())).toList()));
        } catch (RuntimeException failure) {
            error(ctx, 500, "CHECKPOINT_QUERY_FAILED", "Checkpoint 查询失败", true);
        }
    }

    private static ApiV1ResumeLeaseDtos.LeaseStatus leaseDto(
            RunResumeLeaseQueryService.LeaseStatus value) {
        return new ApiV1ResumeLeaseDtos.LeaseStatus(
                value.resumeLeaseId(), value.authorizationId(), value.agentInstanceId(),
                value.assignmentLeaseId(), value.previousAssignmentLeaseId(), value.executorId(),
                value.status(), value.issuedAt(), value.expiresAt(), value.invalidationId(),
                value.invalidationReasonCode(), value.invalidatedAt(), value.approvalStatus(),
                value.policyDecisionEffect(), value.approvalCanConsume(),
                value.approvalIneligibilityReason());
    }

    private void resumeDispatches(Context ctx) {
        RunRecord run = findRun(ctx, false);
        if (run == null) return;
        try {
            var result = composition.resumeDispatches().findByRun(
                    run.organizationId(), run.runId(), ctx.queryParam("cursor"),
                    queryLimit(ctx), includeAcknowledged(ctx));
            if (result.outcome() == RunResumeDispatchQueryService.Outcome.NOT_FOUND) {
                error(ctx, 404, result.reasonCode(), "Run 不存在", false);
                return;
            }
            if (result.outcome() == RunResumeDispatchQueryService.Outcome.DENIED) {
                error(ctx, 403, result.reasonCode(), "请求组织作用域不匹配", false);
                return;
            }
            var page = result.page();
            send(ctx, new HttpResult(200, new ApiV1ResumeDtos.DispatchPage(
                    result.organizationId().value(), result.runId().value(), result.runStatus(),
                    page.items().stream().map(ControlPlaneApiV1RunControlRoutes::dispatchDto).toList(),
                    page.nextCursor(), page.hasMore())));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_CURSOR", "cursor 或 limit 无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "RESUME_DISPATCH_QUERY_FAILED", "Resume dispatch 查询失败", true);
        }
    }

    /**
     * Performs one caller-requested external status observation.  This is a
     * command-shaped HTTP request because it may cross a network boundary,
     * but it never writes control-plane facts or starts recovery.
     */
    private void externalStatus(Context ctx) {
        RunRecord run = findRun(ctx, false);
        if (run == null) return;
        ManualExternalStatusQueryService query = composition.externalStatusQuery().orElse(null);
        if (query == null) {
            error(ctx, 503, "EXTERNAL_STATUS_PORT_NOT_CONFIGURED",
                    "外部状态查询未配置", true);
            return;
        }
        String idempotencyKey = ctx.header("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || !idempotencyKey.equals(idempotencyKey.trim())) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED",
                    "状态查询必须提供 Idempotency-Key", false);
            return;
        }
        try {
            JsonObject body = parseObject(ctx.body());
            ManualExternalStatusQueryService.QueryResult result = query.query(
                    new ManualExternalStatusQueryService.QueryCommand(
                            run.organizationId(), run.runId(),
                            new StableId(ctx.pathParam("dispatchId")),
                            new StableId(required(body, "resumeLeaseId")),
                            new StableId(required(body, "executorId")), idempotencyKey));
            int status = result.outcome() == ManualExternalStatusQueryService.Outcome.REJECTED
                    ? 409 : 200;
            send(ctx, new HttpResult(status, new com.ouisani.aios.core.controlplane.api.v1
                    .ApiV1ExternalStatusDtos.Result(
                            result.outcome().name(), result.organizationId().value(),
                            result.runId().value(), result.dispatchId().value(),
                            result.status().name(), result.observedAt(), result.errorCode(),
                            result.requiresManualResolution())));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REQUEST", "状态查询参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "EXTERNAL_STATUS_QUERY_FAILED", "外部状态查询失败", true);
        }
    }

    private static ApiV1ResumeDtos.DispatchStatus dispatchDto(
            RunResumeDispatchQueryService.DispatchStatus value) {
        return new ApiV1ResumeDtos.DispatchStatus(value.dispatchId(), value.resultId(),
                value.resumeLeaseId(), value.checkpointId(), value.nodeId(), value.agentInstanceId(),
                value.executorId(), value.adapterType(), value.actionDigest(), value.status(),
                value.dispatchedAt(), value.acknowledgedAt(), value.resolutionId(),
                value.resolutionReason(), value.resolvedBy(), value.resolvedAt(), value.evidenceId(),
                value.evidenceStatus(), value.evidenceGapCode(), value.requiresExternalConfirmation());
    }

    private static boolean includeAcknowledged(Context ctx) {
        String value = ctx.queryParam("includeAcknowledged");
        return value != null && ("true".equalsIgnoreCase(value) || "1".equals(value));
    }

    private static int queryLimit(Context ctx) {
        String value = ctx.queryParam("limit");
        if (value == null || value.isBlank()) return 50;
        return Integer.parseInt(value);
    }

    private void controlState(Context ctx) {
        RunRecord run = findRun(ctx, false);
        if (run == null) return;
        RunApplicationService.RunSnapshot snapshot = composition.runControls()
                .snapshot(run.organizationId(), run.runId()).orElse(null);
        send(ctx, new HttpResult(200, detail(run, snapshot, null)));
    }

    private void control(Context ctx) {
        RunRecord run = findRun(ctx, true);
        if (run == null) return;
        String key = ctx.header("Idempotency-Key");
        if (key == null || key.isBlank()) {
            error(ctx, 400, "IDEMPOTENCY_KEY_REQUIRED",
                    "命令必须提供 Idempotency-Key", false);
            return;
        }
        try {
            // A persisted Run is the source of truth for identity.  Registering
            // its control context is idempotent and does not start execution.
            ensureRegistered(run);
            JsonObject body = parseObject(ctx.body());
            String action = required(body, "action").toUpperCase(java.util.Locale.ROOT);
            if (!action.equals("PAUSE") && !action.equals("CANCEL")) {
                error(ctx, 422, "RUN_CONTROL_ACTION_UNSUPPORTED",
                        "Local Alpha 只支持 PAUSE 或 CANCEL", false);
                return;
            }
            String organizationId = optional(body, "organizationId");
            if (organizationId != null && !organizationId.equals(run.organizationId().value())) {
                error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
                return;
            }
            String reason = optionalOr(body, "reason", "CONTROL_CENTER_REQUEST");
            Duration timeout = durationSeconds(body, "confirmationTimeoutSeconds", 30);
            RunApplicationService.CommandResult result = composition.runControls().control(
                    new RunApplicationService.ControlCommand(
                            run.organizationId(), run.runId(), new StableId(key.trim()), action,
                            reason, Instant.now(), timeout));
            int status = switch (result.outcome()) {
                case ACCEPTED, IDEMPOTENT -> 200;
                case NOT_FOUND -> 404;
                case CONFLICT, REJECTED -> 409;
            };
            send(ctx, new HttpResult(status, new ApiV1RunControlDtos.ControlResult(
                    result.outcome().name(), result.reasonCode(), result.message(),
                    result.snapshot() == null ? detail(run, null, result.reasonCode())
                            : detail(run, result.snapshot(), result.reasonCode()))));
        } catch (IllegalArgumentException invalid) {
            error(ctx, 400, "INVALID_REQUEST", "请求参数无效", false);
        } catch (RuntimeException failure) {
            error(ctx, 500, "RUN_CONTROL_FAILED", "Run 控制命令失败", true);
        }
    }

    private void ensureRegistered(RunRecord run) {
        var mission = composition.missions().findMission(run.missionId()).orElse(null);
        if (mission == null) {
            throw new IllegalArgumentException("mission for run is not available");
        }
        List<StableId> expectedNodes = composition.missions().findPlan(
                        run.missionId(), run.planVersion())
                .map(plan -> plan.nodes().stream().map(value -> value.nodeId()).toList())
                .orElse(List.of());
        composition.runControls().registerRun(new RunApplicationService.RunRegistration(
                run.organizationId(), run.missionId(), run.runId(),
                mission.value().resourceSpaceId(), mission.value().policySet().policySetId(),
                "run-control-" + run.runId().value(), run.submittedAt(), expectedNodes));
    }

    private RunRecord findRun(Context ctx, boolean command) {
        if (!authenticate(ctx)) return null;
        RunRecord run = composition.missions().findRun(new StableId(ctx.pathParam("runId")))
                .orElse(null);
        if (run == null) {
            error(ctx, 404, "RUN_NOT_FOUND", "Run 不存在", false);
            return null;
        }
        String requested = ctx.header("X-Organization-Id");
        if (requested != null && !requested.isBlank()
                && !requested.trim().equals(run.organizationId().value())) {
            error(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
            return null;
        }
        return run;
    }

    private ApiV1RunControlDtos.RunDetail detail(
            RunRecord run, RunApplicationService.RunSnapshot snapshot, String reasonCode) {
        MissionPlanRepository.VersionedMission mission = composition.missions()
                .findMission(run.missionId()).orElse(null);
        List<ApiV1RunControlDtos.Node> nodes = new ArrayList<>();
        String status = run.status().name();
        if (snapshot != null) {
            status = snapshot.status().name();
            snapshot.nodes().values().stream()
                    .sorted(java.util.Comparator.comparing(value -> value.nodeId().value()))
                    .forEach(node -> nodes.add(new ApiV1RunControlDtos.Node(
                            node.nodeId().value(), node.status().name(), nullable(node.agentProfileId()),
                            nullable(node.executorId()), nullable(node.agentInstanceId()),
                            nullable(node.assignmentLeaseId()), nullable(node.policyLeaseId()),
                            node.leaseExpiresAt(), node.actionDigest(),
                            node.risk() == null ? "UNKNOWN" : node.risk())));
        }
        return new ApiV1RunControlDtos.RunDetail(
                run.runId().value(), run.organizationId().value(), run.missionId().value(),
                run.planVersion(), status, run.submittedAt(), run.updatedAt(),
                mission == null ? null : mission.value().resourceSpaceId().value(),
                mission == null ? null : mission.value().policySet().policySetId().value(),
                mission == null ? 0 : mission.value().policySet().version(),
                "UNKNOWN", null, null, nodes, List.of(), reasonCode);
    }

    private boolean authenticate(Context ctx) {
        if (AuthManager.instance().verifyContext(ctx)) return true;
        error(ctx, 401, "SESSION_INVALID", "会话失效", false);
        return false;
    }

    private static JsonObject parseObject(String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException("body is empty");
        JsonElement value = JsonParser.parseString(body);
        if (!value.isJsonObject()) throw new IllegalArgumentException("body must be an object");
        return value.getAsJsonObject();
    }

    private static String required(JsonObject body, String field) {
        String value = optional(body, field);
        if (value == null) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static String optional(JsonObject body, String field) {
        if (body == null || !body.has(field) || body.get(field).isJsonNull()) return null;
        String value = body.get(field).getAsString();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String optionalOr(JsonObject body, String field, String fallback) {
        String value = optional(body, field);
        return value == null ? fallback : value;
    }

    private static Duration durationSeconds(JsonObject body, String field, long fallback) {
        long seconds = body == null || !body.has(field) || body.get(field).isJsonNull()
                ? fallback : body.get(field).getAsLong();
        if (seconds <= 0 || seconds > 300) {
            throw new IllegalArgumentException(field + " is outside the allowed range");
        }
        return Duration.ofSeconds(seconds);
    }

    private static String nullable(StableId value) {
        return value == null ? null : value.value();
    }

    private static void send(Context ctx, HttpResult result) {
        ctx.status(result.status());
        ctx.contentType("application/json");
        ctx.result(JSON.toJson(result.body()));
    }

    private static void error(Context ctx, int status, String code, String message,
                              boolean retryable) {
        send(ctx, new HttpResult(status, new ApiErrorResponse(
                ApiError.of(code, message, retryable, "trace-" + UUID.randomUUID()))));
    }

    private record HttpResult(int status, Object body) {
        private HttpResult {
            Objects.requireNonNull(body, "response body must not be null");
        }
    }
}
