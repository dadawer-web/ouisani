package com.ouisani.aios.core.network;

import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.config.RuntimeProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

import io.javalin.http.Context;
import io.javalin.websocket.WsContext;

/**
 * 认证管理器 — AIOS 的 PAM 认证子系统。
 * <p>
 * 类比 Linux 的 PAM (Pluggable Authentication Modules)：
 * AuthManager 负责验证外部请求的身份凭证，决定是否允许访问内核系统调用。
 * <p>
 * 安全设计：网关密钥由已加载的 NeuronConfig 注入；缺少配置时只生成进程级随机
 * 临时密钥，不再使用固定默认值。密钥值不记录到日志中。
 */
public class AuthManager {

    private static final Logger log = LoggerFactory.getLogger(AuthManager.class);

    /** 网关密钥 — 从环境变量读取，绝不硬编码 */
    private final String gatewaySecret;
    private final boolean authenticationRequired;
    private final RuntimeProfile profile;
    private final NeuronConfig.AuthMode authMode;
    private final LocalSessionManager localSessionManager;
    private final String configuredIdentity;

    private static volatile AuthManager configuredInstance;

    private static final class Holder {
        static final AuthManager INSTANCE = new AuthManager();
    }

    public static AuthManager instance() {
        AuthManager configured = configuredInstance;
        return configured != null ? configured : Holder.INSTANCE;
    }

    /**
     * 由启动入口注入一次加载的配置；旧的 instance() 调用方无需迁移。
     */
    public static void configure(NeuronConfig config) {
        java.util.Objects.requireNonNull(config, "config");
        configuredInstance = new AuthManager(config);
    }

    private AuthManager() {
        this.profile = RuntimeProfile.LOCAL;
        this.authMode = NeuronConfig.AuthMode.TOKEN;
        this.localSessionManager = new LocalSessionManager(Duration.ofMinutes(15));
        this.configuredIdentity = null;
        String secret = System.getenv("AIOS_GATEWAY_SECRET");
        if (secret == null || secret.isEmpty()) {
            secret = generateRandomSecret();
            System.out.println("  ⚠ [AuthManager] AIOS_GATEWAY_SECRET 未设置，已生成进程级临时密钥。");
        }
        this.gatewaySecret = secret;
        this.authenticationRequired = true;
        log.info("[AuthManager] Gateway 密钥已配置 (length={}).", gatewaySecret.length());
    }

    private AuthManager(NeuronConfig config) {
        this.profile = config.profile();
        this.authMode = config.authMode();
        this.localSessionManager = new LocalSessionManager(
                Duration.ofSeconds(config.sessionTtlSeconds()));
        this.configuredIdentity = config.formalIdentity();
        this.authenticationRequired = config.authMode() != NeuronConfig.AuthMode.NONE;
        String configuredSecret = config.gatewaySecret();
        if (authenticationRequired && (configuredSecret == null || configuredSecret.isBlank())) {
            configuredSecret = generateRandomSecret();
        }
        this.gatewaySecret = configuredSecret == null ? "" : configuredSecret;
        log.info("[AuthManager] Gateway auth mode={} (secretConfigured={}).",
                config.authMode().value(), authenticationRequired && !this.gatewaySecret.isBlank());
    }

    /**
     * 生成随机密钥 — 当环境变量未配置时使用。
     */
    private static String generateRandomSecret() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * Verify a security token.
     *
     * @param token the token string (without "Bearer " prefix)
     * @return true if the token is valid
     */
    public boolean verifyToken(String token) {
        if (!authenticationRequired) {
            return true;
        }
        if (token == null || token.isBlank()) {
            return false;
        }

        // Strip "Bearer " prefix if present
        String cleaned = token.trim();
        if (cleaned.toLowerCase().startsWith("bearer ")) {
            cleaned = cleaned.substring(7).trim();
        }

        boolean valid = gatewaySecret.equals(cleaned);
        if (!valid) {
            log.warn("[API Gateway] Token 验证失败: 无效 Token");
        }
        return valid;
    }

    /**
     * Verify the supported request credentials. The session cookie is checked
     * first; a configured Bearer/shared secret remains available for team and
     * service clients during the migration.
     */
    public boolean verifyRequest(String authorizationHeader, String sessionCookie) {
        if (localSessionManager.verify(sessionCookie)) return true;
        return verifyToken(extractFromHeader(authorizationHeader));
    }

    public boolean verifyContext(Context context) {
        return context != null && verifyRequest(
                context.header("Authorization"),
                context.cookie(LocalSessionManager.COOKIE_NAME));
    }

    /**
     * Resolve the identity carried by already verified credentials.  Request
     * headers are deliberately not accepted as an identity assertion: a
     * caller with a valid cookie must not be able to impersonate another
     * memory owner by adding X-Principal-Id.
     */
    public String verifiedIdentity(Context context) {
        if (context == null) return null;
        String cookieSubject = localSessionManager.subject(
                context.cookie(LocalSessionManager.COOKIE_NAME));
        if (cookieSubject != null) return cookieSubject;
        String authorization = context.header("Authorization");
        if (verifyToken(extractFromHeader(authorization))) {
            return configuredIdentity == null || configuredIdentity.isBlank()
                    ? "service"
                    : configuredIdentity;
        }
        return null;
    }

    public boolean authorize(Context context) {
        if (verifyContext(context)) return true;
        context.status(401).json(java.util.Map.of(
                "code", "SESSION_INVALID",
                "message", "会话失效",
                "retryable", false
        ));
        return false;
    }

    public boolean verifyWebSocket(WsContext context) {
        return context != null && verifyRequest(
                context.header("Authorization"),
                context.cookie(LocalSessionManager.COOKIE_NAME));
    }

    public LocalSessionManager.IssuedSession issueSession(String subject) {
        return localSessionManager.issue(subject);
    }

    public boolean revokeSession(String sessionCookie) {
        return localSessionManager.revoke(sessionCookie);
    }

    public boolean isLocalProfile() {
        return profile == RuntimeProfile.LOCAL || profile == RuntimeProfile.TEST;
    }

    public boolean acceptsAnonymousLocalSession() {
        return isLocalProfile() && authMode == NeuronConfig.AuthMode.LOOPBACK_EPHEMERAL;
    }

    public String formalIdentity() {
        return configuredIdentity;
    }

    public RuntimeProfile profile() {
        return profile;
    }

    public NeuronConfig.AuthMode authMode() {
        return authMode;
    }

    public LocalSessionManager sessionManager() {
        return localSessionManager;
    }

    /**
     * Extract token from Authorization header.
     *
     * @param authHeader the Authorization header value
     * @return the token string, or null if absent
     */
    public String extractFromHeader(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            return null;
        }
        return authHeader.trim();
    }

}
