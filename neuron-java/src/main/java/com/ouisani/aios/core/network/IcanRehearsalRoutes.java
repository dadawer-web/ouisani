package com.ouisani.aios.core.network;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.rehearsal.IcanRehearsalService;
import io.javalin.Javalin;

import java.util.Map;

/** HTTP entry point for the deterministic iCAN booth rehearsal. */
public final class IcanRehearsalRoutes {
    private IcanRehearsalRoutes() {}

    public static void attachTo(Javalin app) {
        app.post("/api/rehearsal/ican", ctx -> {
            if (!authorized(ctx)) return;
            JsonObject body = parse(ctx.body());
            String goal = string(body, "goal");
            boolean autoApprove = !body.has("autoApprove") || !body.get("autoApprove").isJsonPrimitive()
                    || body.get("autoApprove").getAsBoolean();
            var report = IcanRehearsalService.instance().run(goal, autoApprove);
            ctx.status("COMPLETED".equals(report.status()) ? 200 : 202);
            ctx.contentType("application/json");
            ctx.json(report);
        });

        app.get("/api/rehearsal/ican/last", ctx -> {
            if (!authorized(ctx)) return;
            var report = IcanRehearsalService.instance().lastReport();
            if (report == null) {
                ctx.status(404);
                ctx.json(Map.of("error", "rehearsal_not_run"));
                return;
            }
            ctx.contentType("application/json");
            ctx.json(report);
        });

        app.options("/api/rehearsal/ican", ctx -> cors(ctx));
        app.options("/api/rehearsal/ican/last", ctx -> cors(ctx));
    }

    private static JsonObject parse(String raw) {
        try {
            if (raw == null || raw.isBlank()) return new JsonObject();
            var element = JsonParser.parseString(raw);
            return element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        } catch (Exception ignored) {
            return new JsonObject();
        }
    }

    private static String string(JsonObject body, String field) {
        try {
            if (body != null && body.has(field) && !body.get(field).isJsonNull()) {
                return body.get(field).getAsString();
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static boolean authorized(io.javalin.http.Context ctx) {
        return AuthManager.instance().authorize(ctx);
    }

    private static void cors(io.javalin.http.Context ctx) {
        CorsSupport.apply(ctx);
        ctx.header("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ctx.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
        ctx.result("");
    }
}
