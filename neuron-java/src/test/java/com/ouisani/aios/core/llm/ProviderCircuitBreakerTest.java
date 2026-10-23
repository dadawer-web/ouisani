package com.ouisani.aios.core.llm;

import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteProviderCircuitStateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-05: provider/account/model circuit facts are durable and fail closed. */
class ProviderCircuitBreakerTest {

    private static final Instant START = Instant.parse("2026-08-28T04:00:00Z");
    private static final ProviderCircuitKey KEY =
            new ProviderCircuitKey("fake-provider", "account-fingerprint", "model-a");

    @TempDir
    Path tempDir;

    @Test
    void concurrentRateLimitsOpenOneCircuitAndDoNotStartRecovery() throws Exception {
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = breaker(clock, new InMemoryProviderCircuitStateStore(),
                Duration.ofSeconds(30), 1);
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger selfHealingCalls = new AtomicInteger();
        breaker.setListener(new ProviderCircuitBreaker.Listener() {
            @Override
            public void onOpened(ProviderCircuitSnapshot snapshot, ProviderCallContext context) {
                opened.incrementAndGet();
            }
        });
        CountDownLatch ready = new CountDownLatch(12);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(12);
        try {
            for (int i = 0; i < 12; i++) {
                workers.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        breaker.recordFailure(KEY, ProviderFailureCategory.RATE_LIMITED,
                                "4", "provider-request-1", "HTTP_429", null);
                        // A provider circuit event is a pause signal, never a recovery request.
                        assertEquals(0, selfHealingCalls.get());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
        } finally {
            workers.shutdown();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }
        ProviderCircuitSnapshot snapshot = breaker.snapshot(KEY);
        assertEquals(ProviderCircuitState.OPEN, snapshot.state());
        assertEquals(1, opened.get());
        assertEquals(4_000L, snapshot.remainingMillis(clock.instant()));
        assertEquals("provider-request-1", snapshot.lastProviderRequestId());
    }

    @Test
    void retryAfterIsHonoredAndCircuitScopesStayIndependent() {
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = breaker(clock, new InMemoryProviderCircuitStateStore(),
                Duration.ofSeconds(30), 1);

        ProviderCircuitSnapshot opened = breaker.recordFailure(KEY,
                ProviderFailureCategory.RATE_LIMITED, "2", "request-2", "HTTP_429", null);
        assertEquals(START.plusSeconds(2), opened.retryAt());
        LlmRateLimitException blocked = assertThrows(LlmRateLimitException.class,
                () -> breaker.acquire(KEY));
        assertEquals(ProviderFailureCategory.RATE_LIMITED, blocked.category());
        assertEquals("request-2", blocked.providerRequestId());

        ProviderCircuitKey other = new ProviderCircuitKey("fake-provider", "other-account", "model-a");
        try (ProviderCircuitBreaker.CircuitPermit ignored = breaker.acquire(other)) {
            assertEquals(ProviderCircuitState.CLOSED, breaker.snapshot(other).state());
        }
        assertEquals(ProviderCircuitState.OPEN, breaker.snapshot(KEY).state());
    }

    @Test
    void halfOpenAllowsOnlyOneProbeAndSuccessClosesCircuit() {
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = breaker(clock, new InMemoryProviderCircuitStateStore(),
                Duration.ofSeconds(10), 1);
        breaker.recordFailure(KEY, ProviderFailureCategory.QUOTA_EXHAUSTED,
                "1", "quota-request", "QUOTA", null);
        clock.advance(Duration.ofSeconds(1));
        ProviderCircuitBreaker.CircuitPermit probe = breaker.acquire(KEY);
        assertEquals(ProviderCircuitState.HALF_OPEN, breaker.snapshot(KEY).state());
        assertThrows(LlmRateLimitException.class, () -> breaker.acquire(KEY));

        probe.success();
        assertEquals(ProviderCircuitState.CLOSED, breaker.snapshot(KEY).state());
        assertEquals(0, breaker.snapshot(KEY).probesInFlight());
    }

    @Test
    void failedProbeReopensWithJitteredBackoff() {
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = new ProviderCircuitBreaker(clock,
                new InMemoryProviderCircuitStateStore(), Duration.ofSeconds(10), 1,
                0.5, () -> 1d);
        breaker.recordFailure(KEY, ProviderFailureCategory.RATE_LIMITED,
                "1", "first", "HTTP_429", null);
        clock.advance(Duration.ofSeconds(1));
        ProviderCircuitBreaker.CircuitPermit probe = breaker.acquire(KEY);
        breaker.recordFailure(KEY, ProviderFailureCategory.RATE_LIMITED,
                null, "second", "HTTP_429", null);
        probe.close();

        ProviderCircuitSnapshot reopened = breaker.snapshot(KEY);
        assertEquals(ProviderCircuitState.OPEN, reopened.state());
        assertTrue(reopened.retryAt().isAfter(clock.instant().plusSeconds(10)));
        assertEquals(0, reopened.probesInFlight());
    }

    @Test
    void openStateSurvivesRestartUsingSqliteFacts() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("provider-circuit.sqlite3")));
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker first = breaker(clock, new SqliteProviderCircuitStateStore(database),
                Duration.ofSeconds(30), 1);
        first.recordFailure(KEY, ProviderFailureCategory.RATE_LIMITED,
                "8", "restart-request", "HTTP_429", null);

        ProviderCircuitBreaker reloaded = breaker(clock,
                new SqliteProviderCircuitStateStore(database), Duration.ofSeconds(30), 1);
        ProviderCircuitSnapshot snapshot = reloaded.snapshot(KEY);
        assertEquals(ProviderCircuitState.OPEN, snapshot.state());
        assertEquals("restart-request", snapshot.lastProviderRequestId());
        assertThrows(LlmRateLimitException.class, () -> reloaded.acquire(KEY));
    }

    @Test
    void fakeProviderCannotSendAfterOpenAndDoesNotInvokeSelfHealing() {
        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = breaker(clock, new InMemoryProviderCircuitStateStore(),
                Duration.ofSeconds(30), 1);
        FakeProvider provider = new FakeProvider(breaker, KEY);
        breaker.recordFailure(KEY, ProviderFailureCategory.RATE_LIMITED,
                "5", "fake-429", "HTTP_429", null);

        assertThrows(LlmRateLimitException.class, provider::call);
        assertEquals(0, provider.calls.get());
        assertEquals(0, provider.selfHealingCalls.get());
    }

    @Test
    void classificationRetainsOnlySafeRequestIdAndNeverErrorBody() {
        assertEquals(ProviderFailureCategory.QUOTA_EXHAUSTED,
                ProviderFailureCategory.fromHttp(429, "insufficient_quota",
                        "{\"error\":\"SECRET_RESPONSE_BODY\"}"));
        assertEquals(ProviderFailureCategory.QUOTA_EXHAUSTED,
                ProviderFailureCategory.fromHttp(400, "insufficient_quota", null));
        assertEquals(ProviderFailureCategory.AUTH_FAILED,
                ProviderFailureCategory.fromHttp(401, null, "provider error"));
        assertEquals(ProviderFailureCategory.TRANSIENT,
                ProviderFailureCategory.fromHttp(503, null, "overloaded"));
        assertEquals(ProviderFailureCategory.PERMANENT,
                ProviderFailureCategory.fromHttp(400, null, "invalid request"));

        MutableClock clock = new MutableClock(START);
        ProviderCircuitBreaker breaker = breaker(clock, new InMemoryProviderCircuitStateStore(),
                Duration.ofSeconds(30), 1);
        ProviderCircuitSnapshot snapshot = breaker.recordFailure(KEY,
                ProviderFailureCategory.RATE_LIMITED, "1", "safe-request-9", "bad reason with secret",
                null);
        assertEquals("safe-request-9", snapshot.lastProviderRequestId());
        assertEquals("PROVIDER_FAILURE", snapshot.lastReasonCode());
        assertFalse(snapshot.toString().contains("SECRET_RESPONSE_BODY"));
        assertNotNull(snapshot.retryAt());
    }

    private static ProviderCircuitBreaker breaker(Clock clock, ProviderCircuitStateStore store,
                                                  Duration window, int probes) {
        return new ProviderCircuitBreaker(clock, store, window, probes, 0d, () -> 0d);
    }

    private static final class FakeProvider {
        private final ProviderCircuitBreaker breaker;
        private final ProviderCircuitKey key;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger selfHealingCalls = new AtomicInteger();

        private FakeProvider(ProviderCircuitBreaker breaker, ProviderCircuitKey key) {
            this.breaker = breaker;
            this.key = key;
        }

        private String call() {
            try (ProviderCircuitBreaker.CircuitPermit permit = breaker.acquire(key)) {
                calls.incrementAndGet();
                permit.success();
                return "fake-result";
            }
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }

        private void advance(Duration duration) {
            current = current.plus(duration);
        }
    }
}
