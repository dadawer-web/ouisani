package com.ouisani.aios.core.network;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory opaque browser sessions for the local runtime profile.
 *
 * <p>The bearer presented to the browser is never persisted and is stored in
 * this manager only as a SHA-256 digest. A restart invalidates all sessions.
 * This class deliberately has no database, HTTP or logging dependency.</p>
 */
public final class LocalSessionManager {

    public static final String COOKIE_NAME = "AIOS_SESSION";
    public static final long MAX_TTL_SECONDS = 15 * 60L;

    private final Duration ttl;
    private final Clock clock;
    private final SecureRandom random;
    private final Map<String, SessionRecord> sessions = new ConcurrentHashMap<>();

    public LocalSessionManager(Duration ttl) {
        this(ttl, Clock.systemUTC(), new SecureRandom());
    }

    LocalSessionManager(Duration ttl, Clock clock, SecureRandom random) {
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
        long seconds = ttl.toSeconds();
        if (seconds <= 0 || seconds > MAX_TTL_SECONDS) {
            throw new IllegalArgumentException("Local session TTL must be between 1 and "
                    + MAX_TTL_SECONDS + " seconds");
        }
    }

    public IssuedSession issue(String subject) {
        String safeSubject = subject == null || subject.isBlank() ? "local-user" : subject;
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(ttl);
        sessions.put(digest(token), new SessionRecord(safeSubject, issuedAt, expiresAt));
        return new IssuedSession(token, safeSubject, issuedAt, expiresAt);
    }

    public boolean verify(String token) {
        return session(token) != null;
    }

    /** Return the verified subject without exposing the opaque session token. */
    public String subject(String token) {
        SessionRecord record = session(token);
        return record == null ? null : record.subject();
    }

    private SessionRecord session(String token) {
        if (token == null || token.isBlank()) return null;
        String key = digest(token.trim());
        SessionRecord record = sessions.get(key);
        if (record == null) return null;
        if (!record.expiresAt().isAfter(clock.instant())) {
            sessions.remove(key, record);
            return null;
        }
        return record;
    }

    public boolean revoke(String token) {
        if (token == null || token.isBlank()) return false;
        return sessions.remove(digest(token.trim())) != null;
    }

    public int activeSessionCount() {
        purgeExpired();
        return sessions.size();
    }

    public long ttlSeconds() {
        return ttl.toSeconds();
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        sessions.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    private static String digest(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }

    public record IssuedSession(
            String token,
            String subject,
            Instant issuedAt,
            Instant expiresAt
    ) {
        public IssuedSession {
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(issuedAt, "issuedAt");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    private record SessionRecord(String subject, Instant issuedAt, Instant expiresAt) {
    }
}
