package com.ouisani.aios.core.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.application.MemoryGovernanceService;
import com.ouisani.aios.core.controlplane.application.MemoryMetadataRepository;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryAccessContext;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryResolutionTask;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Canonical organization-scoped Memory read/write boundary.  The old
 * {@code /api/memory/{agentId}} route remains a compatibility projection;
 * this route serializes only governed metadata and references.
 */
public final class ControlPlaneMemoryRoutes {

    private final ControlPlaneGatewayComposition composition;

    private ControlPlaneMemoryRoutes(ControlPlaneGatewayComposition composition) {
        this.composition = Objects.requireNonNull(composition,
                "control-plane composition must not be null");
    }

    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        if (app == null || composition == null) return;
        ControlPlaneMemoryRoutes routes = new ControlPlaneMemoryRoutes(composition);
        app.get("/api/v1/organizations/{organizationId}/memories", routes::list);
        app.post("/api/v1/organizations/{organizationId}/memories", routes::propose);
        app.get("/api/v1/organizations/{organizationId}/memory-resolution-tasks",
                routes::tasks);
        app.get("/api/v1/memories/{memoryId}", routes::get);
        app.post("/api/v1/memories/{memoryId}/promote", routes::promote);
        app.post("/api/v1/memory-resolution-tasks/{taskId}/resolve", routes::resolve);
        app.delete("/api/v1/memories/{memoryId}", routes::delete);
    }

    private void list(Context ctx) {
        if (!authorize(ctx, ctx.pathParam("organizationId"))) return;
        try {
            StableId organizationId = organization(ctx.pathParam("organizationId"));
            MemoryAccessContext access = access(ctx, organizationId);
            String classification = optional(ctx.queryParam("classification"));
            if (classification == null) classification = "chat";
            List<MemoryRecord> records = composition.memoryGovernance().list(access, classification);
            Map<String, Object> body = baseResponse(organizationId, classification, records);
            body.put("memories", records.stream().map(this::dto).toList());
            body.put("resolutionTasks", composition.memoryGovernance()
                    .openResolutionTasks(organizationId).stream()
                    .map(ControlPlaneMemoryRoutes::taskDto).toList());
            send(ctx, 200, body);
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_QUERY", "记忆查询条件无效", false);
        } catch (RuntimeException failure) {
            sendError(ctx, 500, "MEMORY_QUERY_FAILED", "记忆查询失败", true);
        }
    }

    private void get(Context ctx) {
        String organization = optional(ctx.header("X-Organization-Id"));
        if (organization == null) organization = optional(ctx.queryParam("organizationId"));
        if (!authorize(ctx, organization)) return;
        try {
            if (organization == null) {
                sendError(ctx, 400, "MEMORY_ORGANIZATION_REQUIRED", "必须提供组织作用域", false);
                return;
            }
            StableId organizationId = organization(organization);
            MemoryGovernanceService.ReadResult result = composition.memoryGovernance().read(
                    access(ctx, organizationId), new StableId(ctx.pathParam("memoryId")));
            if (result.record() == null) {
                sendError(ctx, result.outcome() == MemoryGovernanceService.Outcome.SCOPE_DENIED
                                ? 403 : 404,
                        result.code(), "记忆不可用", false);
                return;
            }
            send(ctx, 200, dto(result.record()));
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_ID", "记忆标识无效", false);
        }
    }

    private void propose(Context ctx) {
        if (!authorize(ctx, ctx.pathParam("organizationId"))) return;
        try {
            JsonObject body = object(ctx.body());
            StableId organizationId = organization(ctx.pathParam("organizationId"));
            StableId principal = principal(ctx);
            StableId requestedOwner = optionalId(body, "ownerId", null);
            StableId requestedCreator = optionalId(body, "createdByAgentInstanceId", null);
            if ((requestedOwner != null && !requestedOwner.equals(principal))
                    || (requestedCreator != null && !requestedCreator.equals(principal))) {
                sendError(ctx, 403, "MEMORY_IDENTITY_SCOPE_DENIED",
                        "记忆所有者或创建者必须是已验证主体", false);
                return;
            }
            StableId owner = requestedOwner == null ? principal : requestedOwner;
            StableId creator = requestedCreator == null ? principal : requestedCreator;
            MemoryGovernanceService.MemoryWriteRequest request =
                    new MemoryGovernanceService.MemoryWriteRequest(
                            new StableId(required(body, "memoryId")), organizationId,
                            enumValue(MemoryScope.class, optionalOr(body, "scope", "PRIVATE")), owner,
                            optionalId(body, "subjectId", null), ids(body, "sourceRefs"),
                            required(body, "contentRef"), required(body, "summary"),
                            optionalOr(body, "classification", "chat"), creator,
                            optionalInstant(body, "createdAt"), optionalInstant(body, "expiresAt"),
                            optionalId(body, "supersedes", null),
                            body.has("confidence") ? body.get("confidence").getAsDouble() : 1.0);
            MemoryGovernanceService.ProposalResult result = composition.memoryGovernance()
                    .propose(request);
            if (result.record() == null) {
                sendError(ctx, statusFor(result.code()), result.code(), "记忆写入未被接受", false);
                return;
            }
            Map<String, Object> response = new LinkedHashMap<>(dto(result.record()));
            response.put("outcome", result.outcome().name());
            response.put("code", result.code());
            response.put("resolutionTask", result.resolutionTask() == null
                    ? null : taskDto(result.resolutionTask()));
            send(ctx, result.outcome() == MemoryGovernanceService.Outcome.CREATED ? 201 : 200,
                    response);
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_WRITE", "记忆写入请求无效", false);
        }
    }

    private void promote(Context ctx) {
        String organization = optional(ctx.header("X-Organization-Id"));
        if (organization == null) organization = optional(ctx.queryParam("organizationId"));
        if (!authorize(ctx, organization)) return;
        try {
            if (organization == null) {
                sendError(ctx, 400, "MEMORY_ORGANIZATION_REQUIRED", "必须提供组织作用域", false);
                return;
            }
            JsonObject body = object(ctx.body());
            MemoryScope scope = enumValue(MemoryScope.class, required(body, "targetScope"));
            long version = body.get("candidateVersion").getAsLong();
            StableId organizationId = organization(organization);
            MemoryGovernanceService.PromotionResult result = composition.memoryGovernance().promote(
                    access(ctx, organizationId), new StableId(ctx.pathParam("memoryId")), version,
                    scope, optionalId(body, "targetSubject", null));
            if (result.record() == null) {
                sendError(ctx, statusFor(result.code()), result.code(), "记忆晋升未被接受", false);
                return;
            }
            send(ctx, 200, dto(result.record()));
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_PROMOTION", "记忆晋升请求无效", false);
        }
    }

    private void resolve(Context ctx) {
        String organization = optional(ctx.header("X-Organization-Id"));
        if (organization == null) organization = optional(ctx.queryParam("organizationId"));
        if (!authorize(ctx, organization)) return;
        try {
            if (organization == null) {
                sendError(ctx, 400, "MEMORY_ORGANIZATION_REQUIRED", "必须提供组织作用域", false);
                return;
            }
            JsonObject body = object(ctx.body());
            long selected = body.get("selectedVersion").getAsLong();
            MemoryGovernanceService.ResolutionResult result = composition.memoryGovernance().resolve(
                    access(ctx, organization(organization)), new StableId(ctx.pathParam("taskId")), selected);
            if (result.record() == null) {
                sendError(ctx, statusFor(result.code()), result.code(), "记忆冲突解决未被接受", false);
                return;
            }
            send(ctx, 200, dto(result.record()));
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_RESOLUTION", "记忆冲突解决请求无效", false);
        }
    }

    private void delete(Context ctx) {
        String organization = optional(ctx.header("X-Organization-Id"));
        if (organization == null) organization = optional(ctx.queryParam("organizationId"));
        if (!authorize(ctx, organization)) return;
        try {
            if (organization == null) {
                sendError(ctx, 400, "MEMORY_ORGANIZATION_REQUIRED", "必须提供组织作用域", false);
                return;
            }
            MemoryGovernanceService.DeleteResult result = composition.memoryGovernance().delete(
                    access(ctx, organization(organization)), new StableId(ctx.pathParam("memoryId")));
            if (result.outcome() != MemoryGovernanceService.Outcome.DELETED) {
                sendError(ctx, statusFor(result.code()), result.code(), "记忆删除未完成", false);
                return;
            }
            send(ctx, 200, dto((MemoryRecord) result.detail()));
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_DELETE", "记忆删除请求无效", false);
        }
    }

    private void tasks(Context ctx) {
        if (!authorize(ctx, ctx.pathParam("organizationId"))) return;
        try {
            StableId organizationId = organization(ctx.pathParam("organizationId"));
            List<Map<String, Object>> values = composition.memoryGovernance()
                    .openResolutionTasks(organizationId).stream()
                    .map(ControlPlaneMemoryRoutes::taskDto).toList();
            send(ctx, 200, Map.of("organizationId", organizationId.value(),
                    "count", values.size(), "tasks", values));
        } catch (IllegalArgumentException invalid) {
            sendError(ctx, 400, "INVALID_MEMORY_TASK_QUERY", "冲突任务查询无效", false);
        }
    }

    private boolean authorize(Context ctx, String organizationId) {
        if (!AuthManager.instance().verifyContext(ctx)) {
            sendError(ctx, 401, "SESSION_INVALID", "会话失效", false);
            return false;
        }
        String headerScope = optional(ctx.header("X-Organization-Id"));
        if (organizationId != null && headerScope != null && !organizationId.equals(headerScope)) {
            sendError(ctx, 403, "INVALID_SCOPE", "请求组织作用域不匹配", false);
            return false;
        }
        return true;
    }

    private MemoryAccessContext access(Context ctx, StableId organizationId) {
        // Role/run/grant membership is an authorization claim, not a browser
        // supplied scope hint.  The HTTP adapter currently exposes only the
        // verified session subject; richer claims must be injected by a
        // trusted application service before this boundary is expanded.
        return new MemoryAccessContext(organizationId, principal(ctx),
                Set.of(), Set.of(), Set.of());
    }

    private StableId principal(Context ctx) {
        String value = optional(AuthManager.instance().verifiedIdentity(ctx));
        if (value == null) value = "unauthenticated";
        return new StableId(value);
    }

    private Map<String, Object> dto(MemoryRecord record) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("memoryId", record.memoryId().value());
        value.put("version", record.version());
        value.put("organizationId", record.organizationId().value());
        value.put("scope", record.scope().name());
        value.put("ownerId", id(record.ownerId()));
        value.put("subjectId", id(record.subjectId()));
        value.put("sourceRefs", record.sourceRefs().stream().map(StableId::value).toList());
        value.put("contentRef", record.contentRef());
        value.put("contentVerification", composition.memoryGovernance()
                .contentVerificationStatus(record.contentRef()));
        value.put("summary", record.summary());
        value.put("classification", record.classification());
        value.put("createdByAgentInstanceId", record.createdByAgentInstanceId().value());
        value.put("createdAt", record.createdAt().toString());
        value.put("expiresAt", record.expiresAt() == null ? null : record.expiresAt().toString());
        value.put("status", record.status().name());
        value.put("supersedes", id(record.supersedes()));
        value.put("confidence", record.confidence());
        value.put("indexState", composition.memoryGovernance().metadataRepository()
                .indexState(record.organizationId(), record.memoryId(), record.version()));
        return value;
    }

    private static Map<String, Object> taskDto(MemoryResolutionTask task) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("taskId", task.taskId().value());
        value.put("organizationId", task.organizationId().value());
        value.put("memoryId", task.memoryId().value());
        value.put("leftVersion", task.leftVersion());
        value.put("rightVersion", task.rightVersion());
        value.put("status", task.status());
        value.put("createdAt", task.createdAt().toString());
        value.put("selectedVersion", task.selectedVersion());
        return value;
    }

    private Map<String, Object> baseResponse(StableId organizationId, String classification,
                                             List<MemoryRecord> records) {
        Map<String, Object> value = new LinkedHashMap<>();
        int count = records.size();
        value.put("organizationId", organizationId.value());
        value.put("classification", classification);
        value.put("count", count);
        value.put("totalRecordCount", count);
        value.put("contentProvider", composition.memoryGovernance().contentProviderName());
        value.put("indexProvider", composition.memoryGovernance().indexProviderName());
        value.put("lastWriteStatus", count == 0 ? "NEVER"
                : records.stream().anyMatch(record -> "FAILED".equals(composition.memoryGovernance()
                .metadataRepository().indexState(record.organizationId(), record.memoryId(), record.version())))
                ? "FAILED" : "SUCCESS");
        value.put("lastWriteAt", records.stream().map(MemoryRecord::createdAt)
                .max(Instant::compareTo).map(Instant::toString).orElse(null));
        value.put("lastWriteError", records.stream().anyMatch(record -> "FAILED".equals(
                composition.memoryGovernance().metadataRepository()
                        .indexState(record.organizationId(), record.memoryId(), record.version())))
                ? "memory index provider rejected the write" : null);
        return value;
    }

    private static void send(Context ctx, int status, Object body) {
        ctx.status(status);
        ctx.contentType("application/json");
        CorsSupport.apply(ctx);
        ctx.result(new com.google.gson.Gson().toJson(body));
    }

    private static void sendError(Context ctx, int status, String code, String message,
                                  boolean retryable) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("retryable", retryable);
        error.put("traceId", "memory-trace-" + java.util.UUID.randomUUID());
        send(ctx, status, Map.of("error", error));
    }

    private static JsonObject object(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("body is empty");
        JsonElement element = JsonParser.parseString(raw);
        if (!element.isJsonObject()) throw new IllegalArgumentException("body must be object");
        return element.getAsJsonObject();
    }

    private static String required(JsonObject body, String name) {
        String value = optional(body, name);
        if (value == null) throw new IllegalArgumentException(name + " is required");
        return value;
    }

    private static String optional(JsonObject body, String name) {
        if (body == null || !body.has(name) || body.get(name).isJsonNull()) return null;
        String value = body.get(name).getAsString();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String optionalOr(JsonObject body, String name, String fallback) {
        String value = optional(body, name);
        return value == null ? fallback : value;
    }

    private static StableId optionalId(JsonObject body, String name, StableId fallback) {
        String value = optional(body, name);
        return value == null ? fallback : new StableId(value);
    }

    private static List<StableId> ids(JsonObject body, String name) {
        if (!body.has(name) || !body.get(name).isJsonArray()) {
            throw new IllegalArgumentException(name + " must be an array");
        }
        List<StableId> result = new ArrayList<>();
        for (JsonElement value : body.getAsJsonArray(name)) result.add(new StableId(value.getAsString()));
        return List.copyOf(result);
    }

    private static Instant optionalInstant(JsonObject body, String name) {
        String value = optional(body, name);
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException(name + " must be ISO-8601", invalid);
        }
    }

    private static StableId organization(String value) {
        return new StableId(value);
    }

    private static String id(StableId value) {
        return value == null ? null : value.value();
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (Exception invalid) {
            throw new IllegalArgumentException("invalid " + type.getSimpleName(), invalid);
        }
    }

    private static int statusFor(String code) {
        if (code == null) return 422;
        if (code.contains("SCOPE") || code.contains("DENIED")) return 403;
        if (code.contains("CONFLICT") || code.contains("IDEMPOTENT")) return 409;
        if (code.contains("NOT_FOUND")) return 404;
        return 422;
    }
}
