package com.ouisani.aios.core.network;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionMode;
import io.javalin.Javalin;

import java.util.Map;

/** Runtime permission-mode controls used by the authenticated frontend. */
final class PermissionModeRoutes {
    private PermissionModeRoutes() {}

    static void attachTo(Javalin app) {
        app.get("/api/permission/mode", ctx -> {
            if (!authorized(ctx)) return;
            ctx.json(snapshot());
        });

        app.post("/api/permission/mode", ctx -> {
            if (!authorized(ctx)) return;
            JsonObject body = parse(ctx.body());
            boolean enabled = body.has("enabled") && !body.get("enabled").isJsonNull()
                    ? body.get("enabled").getAsBoolean()
                    : "bypassPermissions".equalsIgnoreCase(string(body, "mode"));
            PermissionChecker.setRuntimeModeOverride(enabled ? PermissionMode.BYPASS : null);
            ctx.json(snapshot());
        });

        app.delete("/api/permission/mode", ctx -> {
            if (!authorized(ctx)) return;
            PermissionChecker.setRuntimeModeOverride(null);
            ctx.json(snapshot());
        });

        app.options("/api/permission/mode", PermissionModeRoutes::cors);
    }

    private static Map<String, Object> snapshot() {
        PermissionMode override = PermissionChecker.runtimeModeOverride();
        return Map.of(
                "mode", override == null ? PermissionMode.DEFAULT.key() : override.key(),
                "name", override == null ? PermissionMode.DEFAULT.name() : override.name(),
                "bypass", override == PermissionMode.BYPASS,
                "runtimeOverride", override != null
        );
    }

    private static JsonObject parse(String raw) {
        try {
            var parsed = JsonParser.parseString(raw == null || raw.isBlank() ? "{}" : raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        } catch (Exception ignored) {
            return new JsonObject();
        }
    }

    private static String string(JsonObject body, String field) {
        try {
            return body.has(field) && !body.get(field).isJsonNull()
                    ? body.get(field).getAsString() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean authorized(io.javalin.http.Context ctx) {
        return AuthManager.instance().authorize(ctx);
    }

    private static void cors(io.javalin.http.Context ctx) {
        CorsSupport.apply(ctx);
        ctx.header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ctx.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
        ctx.result("");
    }
}
