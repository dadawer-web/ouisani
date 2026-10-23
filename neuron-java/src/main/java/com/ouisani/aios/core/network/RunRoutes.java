package com.ouisani.aios.core.network;

import com.google.gson.Gson;
import com.ouisani.aios.core.audit.UnifiedAuditLog;
import com.ouisani.aios.core.continuation.ContinuationManager;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.user.apps.omnifactory.WorkflowEngine;
import io.javalin.Javalin;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** HTTP API for the Run control console. */
public final class RunRoutes {
    private static final Gson JSON = new Gson();
    private RunRoutes() {}

    public static void attachTo(Javalin app) {
        attachTo(app, null);
    }

    /**
     * Attaches the Run console with an explicit control service.  Read-only
     * legacy snapshots remain compatible, while mutating commands use the
     * injected application boundary and never manipulate WorkflowEngine
     * threads directly.
     */
    public static void attachTo(Javalin app, RunApplicationService controls) {
        app.get("/api/runs", ctx -> {
            if (!authorized(ctx)) return;
            ctx.contentType("application/json");
            ctx.json(WorkflowEngine.instance().listRunSnapshots());
        });
        app.get("/api/runs/{runId}", ctx -> {
            if (!authorized(ctx)) return;
            var snapshot = WorkflowEngine.instance().runSnapshot(ctx.pathParam("runId"));
            if (snapshot.isEmpty()) {
                ctx.status(404);
                ctx.json(Map.of("error", "run_not_found"));
                return;
            }
            ctx.contentType("application/json");
            ctx.json(snapshot.get());
        });
        app.post("/api/runs/{runId}/control", ctx -> {
            if (!authorized(ctx)) return;
            String action = "";
            Map<?, ?> body = null;
            try {
                body = JSON.fromJson(ctx.body(), Map.class);
                if (body != null && body.get("action") != null) action = String.valueOf(body.get("action"));
            } catch (Exception ignored) { }
            if (controls == null) {
                // The source-compatible overload is retained for old route
                // assembly, but it must never turn into a WorkflowEngine
                // mutation path.  Only an explicitly injected canonical
                // application service may control a Run.
                ctx.status(503).contentType("application/json").json(Map.of(
                        "accepted", false,
                        "code", "CANONICAL_RUN_CONTROL_REQUIRED",
                        "message", "run control requires the canonical application service",
                        "retryable", false));
                return;
            }
            String organizationId = bodyValue(body, "organizationId");
            if (organizationId == null || organizationId.isBlank()) {
                organizationId = ctx.header("X-Organization-Id");
            }
            String idempotency = ctx.header("Idempotency-Key");
            if (idempotency == null || idempotency.isBlank()
                    || organizationId == null || organizationId.isBlank()) {
                ctx.status(400).contentType("application/json").json(Map.of(
                        "code", "CONTROL_IDENTITY_REQUIRED",
                        "message", "organizationId and Idempotency-Key are required"));
                return;
            }
            RunApplicationService.CommandResult result;
            try {
                result = controls.control(new RunApplicationService.ControlCommand(
                        new StableId(organizationId), new StableId(ctx.pathParam("runId")),
                        new StableId(idempotency), action,
                        OptionalText(bodyValue(body, "reason"), "console_request"),
                        Instant.now(), Duration.ofSeconds(30)));
            } catch (IllegalArgumentException failure) {
                ctx.status(400).contentType("application/json").json(Map.of(
                        "code", "CONTROL_REQUEST_INVALID", "message", "run control request is invalid"));
                return;
            }
            ctx.status(result.outcome() == RunApplicationService.Outcome.REJECTED ? 409 : 200)
                    .contentType("application/json")
                    .json(Map.of("accepted", result.outcome() != RunApplicationService.Outcome.REJECTED,
                            "runId", ctx.pathParam("runId"), "action", action,
                            "outcome", result.outcome().name(), "reasonCode", result.reasonCode()));
        });
        app.get("/api/runs/{runId}/continuation", ctx -> {
            if (!authorized(ctx)) return;
            var plan = ContinuationManager.instance().get(ctx.pathParam("runId"));
            if (plan.isEmpty()) {
                ctx.status(404);
                ctx.json(Map.of("error", "continuation_not_found"));
                return;
            }
            ctx.contentType("application/json");
            ctx.json(plan.get());
        });
        app.post("/api/runs/{runId}/continue", ctx -> {
            if (!authorized(ctx)) return;
            String instruction = "";
            try {
                var body = JSON.fromJson(ctx.body(), Map.class);
                if (body != null && body.get("instruction") != null) instruction = String.valueOf(body.get("instruction"));
            } catch (Exception ignored) { }
            if (instruction.isBlank()) {
                ctx.status(400);
                ctx.json(Map.of("error", "instruction_required"));
                return;
            }
            if (controls == null) {
                ctx.status(503).contentType("application/json").json(Map.of(
                        "accepted", false,
                        "code", "CANONICAL_RUN_CONTINUATION_REQUIRED",
                        "message", "run continuation requires the canonical resume service",
                        "retryable", false));
                return;
            }
            ctx.status(409).contentType("application/json").json(Map.of(
                    "code", "CHECKPOINT_RESUME_NOT_IN_SCOPE",
                    "message", "Local Alpha does not expose legacy continuation through the control service"));
        });
        app.get("/api/runs/{runId}/timeline", ctx -> {
            if (!authorized(ctx)) return;
            String runId = ctx.pathParam("runId");
            var query = new UnifiedAuditLog.TimelineQuery(null, null, runId, runId, null,
                    Long.MIN_VALUE, Long.MAX_VALUE, java.util.Set.of(), java.util.Set.of());
            // Most runtime events use workflowId as runId; include trace-scoped fallback below.
            var entries = UnifiedAuditLog.query(query);
            if (entries.isEmpty()) {
                entries = UnifiedAuditLog.query(new UnifiedAuditLog.TimelineQuery(null, null, runId,
                        null, null, Long.MIN_VALUE, Long.MAX_VALUE, java.util.Set.of(), java.util.Set.of()));
            }
            ctx.contentType("application/json");
            ctx.json(entries);
        });
        app.options("/api/runs", ctx -> cors(ctx));
        app.options("/api/runs/{runId}", ctx -> cors(ctx));
        app.options("/api/runs/{runId}/control", ctx -> cors(ctx));
        app.options("/api/runs/{runId}/continuation", ctx -> cors(ctx));
        app.options("/api/runs/{runId}/continue", ctx -> cors(ctx));
        app.options("/api/runs/{runId}/timeline", ctx -> cors(ctx));
    }

    private static boolean authorized(io.javalin.http.Context ctx) {
        return AuthManager.instance().authorize(ctx);
    }

    @SuppressWarnings("unchecked")
    private static String bodyValue(Map<?, ?> body, String key) {
        if (body == null || body.get(key) == null) return null;
        return String.valueOf(body.get(key));
    }

    private static String OptionalText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void cors(io.javalin.http.Context ctx) {
        CorsSupport.apply(ctx);
        ctx.header("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ctx.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
        ctx.result("");
    }
}
