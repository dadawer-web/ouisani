package com.ouisani.aios.core.network;

import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Instant;
import java.util.Map;

/** HTTP bootstrap/revocation endpoints for the short-lived browser session. */
public final class AuthSessionRoutes {

    private AuthSessionRoutes() {
    }

    public static void attachTo(Javalin app) {
        app.post("/api/auth/session", AuthSessionRoutes::issue);
        app.get("/api/auth/session", AuthSessionRoutes::inspect);
        app.delete("/api/auth/session", AuthSessionRoutes::revoke);
    }

    private static void issue(Context ctx) {
        AuthManager auth = AuthManager.instance();
        boolean loopbackRequest = isLoopback(ctx.ip());
        boolean authorizedTeamRequest = auth.verifyToken(auth.extractFromHeader(ctx.header("Authorization")));
        if (!((auth.acceptsAnonymousLocalSession() && loopbackRequest) || authorizedTeamRequest)) {
            unauthorized(ctx);
            return;
        }

        String subject = auth.formalIdentity();
        LocalSessionManager.IssuedSession issued = auth.issueSession(
                subject == null || subject.isBlank() ? "local-user" : subject);
        setSessionCookie(ctx, issued);
        ctx.status(201).json(Map.of(
                "code", "SESSION_CREATED",
                "authenticated", true,
                "expiresAt", issued.expiresAt().toEpochMilli()
        ));
    }

    private static void inspect(Context ctx) {
        String cookie = ctx.cookie(LocalSessionManager.COOKIE_NAME);
        if (!AuthManager.instance().verifyRequest(ctx.header("Authorization"), cookie)) {
            unauthorized(ctx);
            return;
        }
        ctx.json(Map.of(
                "code", "SESSION_ACTIVE",
                "authenticated", true
        ));
    }

    private static void revoke(Context ctx) {
        String cookie = ctx.cookie(LocalSessionManager.COOKIE_NAME);
        AuthManager.instance().revokeSession(cookie);
        ctx.header("Set-Cookie", LocalSessionManager.COOKIE_NAME
                + "=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0");
        ctx.json(Map.of("code", "SESSION_REVOKED", "authenticated", false));
    }

    private static void setSessionCookie(Context ctx, LocalSessionManager.IssuedSession issued) {
        long maxAge = Math.max(1, issued.expiresAt().getEpochSecond() - Instant.now().getEpochSecond());
        ctx.header("Set-Cookie", LocalSessionManager.COOKIE_NAME + "=" + issued.token()
                + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + maxAge);
    }

    private static void unauthorized(Context ctx) {
        ctx.status(401).json(Map.of(
                "code", "SESSION_INVALID",
                "message", "会话失效",
                "retryable", false
        ));
    }

    private static boolean isLoopback(String address) {
        return "localhost".equalsIgnoreCase(address)
                || "127.0.0.1".equals(address)
                || "::1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address);
    }
}
