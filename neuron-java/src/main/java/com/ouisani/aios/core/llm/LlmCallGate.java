package com.ouisani.aios.core.llm;

import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteProviderCircuitStateStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/**
 * Compatibility facade for LLM concurrency plus provider-scoped circuit
 * breaking. Existing callers may keep using the no-argument methods; new
 * provider code supplies a {@link ProviderCircuitKey}.
 */
public final class LlmCallGate {
    private static final Logger log = LoggerFactory.getLogger(LlmCallGate.class);
    private static final int MAX_CONCURRENCY = positiveInt(
            "aios.llm.maxConcurrency", "AIOS_LLM_MAX_CONCURRENCY", 1);
    private static final long DEFAULT_COOLDOWN_MS = positiveLong(
            "aios.llm.rateLimitCooldownMs", "AIOS_LLM_RATE_LIMIT_COOLDOWN_MS", 60_000L);
    private static final Semaphore PERMITS = new Semaphore(MAX_CONCURRENCY, true);
    private static final ProviderCircuitKey LEGACY_KEY =
            new ProviderCircuitKey("legacy-llm", "default", "default");
    private static volatile ProviderCircuitBreaker breaker = new ProviderCircuitBreaker(
            Clock.systemUTC(), new InMemoryProviderCircuitStateStore(),
            Duration.ofMillis(DEFAULT_COOLDOWN_MS), 1, 0.25,
            () -> java.util.concurrent.ThreadLocalRandom.current().nextDouble());

    private LlmCallGate() {
    }

    /** Acquires the compatibility/global provider scope. */
    public static Permit acquire() {
        return acquire(LEGACY_KEY);
    }

    /** Acquires a concurrency permit only after the provider circuit allows it. */
    public static Permit acquire(ProviderCircuitKey key) {
        try {
            PERMITS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for an LLM request permit", e);
        }
        try {
            return new Permit(breaker.acquire(Objects.requireNonNull(key,
                    "provider circuit key must not be null")));
        } catch (RuntimeException failure) {
            PERMITS.release();
            throw failure;
        }
    }

    /** Records a provider response failure and returns the typed fail-closed signal. */
    public static LlmRateLimitException trip(int statusCode, String retryAfterHeader,
                                             String detail) {
        ProviderFailureCategory category = ProviderFailureCategory.fromHttp(statusCode, detail, detail);
        return trip(LEGACY_KEY, statusCode, retryAfterHeader, null, category, detail,
                LlmCallContext.current().orElse(null));
    }

    public static LlmRateLimitException trip(ProviderCircuitKey key, int statusCode,
                                             String retryAfterHeader, String providerRequestId,
                                             ProviderFailureCategory category, String reasonCode) {
        return trip(key, statusCode, retryAfterHeader, providerRequestId, category, reasonCode,
                LlmCallContext.current().orElse(null));
    }

    public static LlmRateLimitException trip(ProviderCircuitKey key, int statusCode,
                                             String retryAfterHeader, String providerRequestId,
                                             ProviderFailureCategory category, String reasonCode,
                                             ProviderCallContext context) {
        ProviderFailureCategory effective = category == null
                ? ProviderFailureCategory.fromHttp(statusCode, null, null) : category;
        ProviderCircuitSnapshot snapshot = breaker.recordFailure(key, effective,
                retryAfterHeader, providerRequestId, reasonCode, context);
        long remaining = snapshot.remainingMillis(Clock.systemUTC().instant());
        // Retry-After is an operator/provider instruction.  Keep the public
        // signal conservative even when a few milliseconds elapsed between
        // reading the header and constructing the exception.
        long requested = ProviderCircuitBreaker.parseRetryAfterMillis(
                retryAfterHeader, Instant.now());
        if (requested > remaining) remaining = requested;
        String safeReason = snapshot.lastReasonCode() == null ? "PROVIDER_FAILURE"
                : snapshot.lastReasonCode();
        log.warn("provider failure category={} scope={} reason={} retryAfterMs={} requestId={}",
                effective, key.stableValue(), safeReason, remaining,
                snapshot.lastProviderRequestId() == null ? "-" : snapshot.lastProviderRequestId());
        return new LlmRateLimitException(
                "Provider circuit response (HTTP " + statusCode + "); request was not retried",
                remaining, effective, key, snapshot.lastProviderRequestId(), safeReason);
    }

    /** Records a typed provider failure without turning ordinary failures into a retry signal. */
    public static ProviderCircuitSnapshot observeFailure(ProviderCircuitKey key,
                                                         ProviderFailureCategory category,
                                                         String retryAfterHeader,
                                                         String providerRequestId,
                                                         String reasonCode,
                                                         ProviderCallContext context) {
        return breaker.recordFailure(Objects.requireNonNull(key, "provider circuit key must not be null"),
                category == null ? ProviderFailureCategory.TRANSIENT : category,
                retryAfterHeader, providerRequestId, reasonCode, context);
    }

    public static long remainingCooldownMillis() {
        return breaker.snapshot(LEGACY_KEY).remainingMillis(Clock.systemUTC().instant());
    }

    public static List<ProviderCircuitSnapshot> circuitSnapshots() {
        return breaker.snapshots();
    }

    public static void install(ProviderCircuitBreaker replacement) {
        breaker = Objects.requireNonNull(replacement,
                "provider circuit breaker must not be null");
    }

    /** Installs the composition-owned durable provider circuit store. */
    public static void configureDurable(SqliteConnectionFactory database) {
        configureDurable(database, Clock.systemUTC(), null);
    }

    /** Installs a durable store and an optional Incident/Runtime listener. */
    public static ProviderCircuitBreaker configureDurable(SqliteConnectionFactory database,
                                                          Clock clock,
                                                          ProviderCircuitBreaker.Listener listener) {
        ProviderCircuitBreaker durable = new ProviderCircuitBreaker(
                Objects.requireNonNull(clock, "provider circuit clock must not be null"),
                new SqliteProviderCircuitStateStore(database),
                Duration.ofMillis(DEFAULT_COOLDOWN_MS), 1, 0.25,
                () -> java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        durable.setListener(listener);
        install(durable);
        return durable;
    }

    public static LlmCallContext.Scope withContext(ProviderCallContext context) {
        return LlmCallContext.open(context);
    }

    static void resetForTest() {
        breaker = new ProviderCircuitBreaker(Clock.systemUTC(), new InMemoryProviderCircuitStateStore(),
                Duration.ofMillis(DEFAULT_COOLDOWN_MS), 1, 0.25, () -> 0d);
    }

    public static final class Permit implements AutoCloseable {
        private final ProviderCircuitBreaker.CircuitPermit circuitPermit;
        private boolean closed;

        private Permit(ProviderCircuitBreaker.CircuitPermit circuitPermit) {
            this.circuitPermit = circuitPermit;
        }

        /** Marks a successful provider response, closing a HALF_OPEN circuit. */
        public void success() {
            circuitPermit.success();
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                circuitPermit.close();
                PERMITS.release();
            }
        }
    }

    private static int positiveInt(String property, String environment, int fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = System.getenv(environment);
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static long positiveLong(String property, String environment, long fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = System.getenv(environment);
        try {
            return Math.max(1L, Long.parseLong(value));
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
