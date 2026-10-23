package com.ouisani.aios.core.network;

import io.javalin.http.Context;

import java.util.Set;

/** Narrow CORS helper shared by legacy route preflight handlers. */
public final class CorsSupport {

    private static final Set<String> ALLOWED_ORIGINS = Set.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:4173",
            "http://127.0.0.1:4173"
    );

    private CorsSupport() {
    }

    public static void apply(Context context) {
        String origin = context.header("Origin");
        if (origin != null && ALLOWED_ORIGINS.contains(origin)) {
            context.header("Access-Control-Allow-Origin", origin);
            context.header("Access-Control-Allow-Credentials", "true");
            context.header("Vary", "Origin");
        }
    }

    public static void preflight(Context context, String methods) {
        apply(context);
        context.header("Access-Control-Allow-Methods", methods);
        context.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
        context.result("");
    }
}
