package com.ouisani.aios.core.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleSupplier;

/**
 * Provider/account/model scoped circuit breaker.  The breaker is deliberately
 * independent of any provider implementation and never retries a request.
 */
public final class ProviderCircuitBreaker {
    private static final Logger log = LoggerFactory.getLogger(ProviderCircuitBreaker.class);
    private static final long MIN_DELAY_MILLIS = 1_000L;
    private static final long MAX_DELAY_MILLIS = 86_400_000L;

    private final Clock clock;
    private final ProviderCircuitStateStore store;
    private final long baseOpenMillis;
    private final int maxHalfOpenProbes;
    private final double jitterRatio;
    private final DoubleSupplier jitter;
    private final ConcurrentHashMap<ProviderCircuitKey, ProviderCircuitSnapshot> states =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ProviderCircuitKey, Object> locks = new ConcurrentHashMap<>();
    private volatile Listener listener = Listener.NONE;

    public ProviderCircuitBreaker() {
        this(Clock.systemUTC(), new InMemoryProviderCircuitStateStore(),
                Duration.ofMinutes(1), 1, 0.25,
                () -> java.util.concurrent.ThreadLocalRandom.current().nextDouble());
    }

    public ProviderCircuitBreaker(Clock clock, ProviderCircuitStateStore store) {
        this(clock, store, Duration.ofMinutes(1), 1, 0.25, () -> 0.5d);
    }

    public ProviderCircuitBreaker(Clock clock, ProviderCircuitStateStore store,
                                  Duration baseOpenWindow, int maxHalfOpenProbes,
                                  double jitterRatio, DoubleSupplier jitter) {
        this.clock = Objects.requireNonNull(clock, "provider circuit clock must not be null");
        this.store = Objects.requireNonNull(store, "provider circuit store must not be null");
        Objects.requireNonNull(baseOpenWindow, "provider circuit open window must not be null");
        if (baseOpenWindow.isNegative() || baseOpenWindow.isZero()
                || baseOpenWindow.toMillis() > MAX_DELAY_MILLIS) {
            throw new IllegalArgumentException("provider circuit open window is invalid");
        }
        if (maxHalfOpenProbes < 1) throw new IllegalArgumentException("probe limit must be positive");
        if (jitterRatio < 0d || jitterRatio > 1d) {
            throw new IllegalArgumentException("jitter ratio must be between zero and one");
        }
        this.baseOpenMillis = baseOpenWindow.toMillis();
        this.maxHalfOpenProbes = maxHalfOpenProbes;
        this.jitterRatio = jitterRatio;
        this.jitter = Objects.requireNonNull(jitter, "provider circuit jitter must not be null");
        for (ProviderCircuitSnapshot value : store.loadAll()) {
            states.put(value.key(), recovered(value));
        }
    }

    public void setListener(Listener listener) {
        this.listener = listener == null ? Listener.NONE : listener;
    }

    public CircuitPermit acquire(ProviderCircuitKey key) {
        Objects.requireNonNull(key, "provider circuit key must not be null");
        synchronized (lockFor(key)) {
            ProviderCircuitSnapshot current = current(key);
            Instant now = clock.instant();
            if (current.state() == ProviderCircuitState.OPEN) {
                if (current.retryAt().isAfter(now)) throw blocked(current, now, "CIRCUIT_OPEN");
                current = save(new ProviderCircuitSnapshot(key, ProviderCircuitState.HALF_OPEN,
                        current.openedAt(), now, current.consecutiveFailures(), 0,
                        current.lastFailureCategory(), current.lastProviderRequestId(),
                        "CIRCUIT_HALF_OPEN", now, current.version() + 1));
            }
            if (current.state() == ProviderCircuitState.HALF_OPEN) {
                if (current.probesInFlight() >= maxHalfOpenProbes) {
                    throw blocked(current, now, "HALF_OPEN_PROBE_LIMIT");
                }
                ProviderCircuitSnapshot reserved = save(new ProviderCircuitSnapshot(
                        key, ProviderCircuitState.HALF_OPEN, current.openedAt(), current.retryAt(),
                        current.consecutiveFailures(), current.probesInFlight() + 1,
                        current.lastFailureCategory(), current.lastProviderRequestId(),
                        "HALF_OPEN_PROBE_RESERVED", now, current.version() + 1));
                return new CircuitPermit(this, key, true, reserved.version());
            }
            return new CircuitPermit(this, key, false, current.version());
        }
    }

    public ProviderCircuitSnapshot recordFailure(ProviderCircuitKey key,
                                                 ProviderFailureCategory category,
                                                 String retryAfterHeader,
                                                 String providerRequestId,
                                                 String reasonCode,
                                                 ProviderCallContext context) {
        Objects.requireNonNull(key, "provider circuit key must not be null");
        Objects.requireNonNull(category, "provider failure category must not be null");
        Instant now = clock.instant();
        ProviderCircuitSnapshot next;
        boolean opened = false;
        synchronized (lockFor(key)) {
            ProviderCircuitSnapshot current = current(key);
            boolean mustOpen = category.opensCircuit()
                    || current.state() == ProviderCircuitState.HALF_OPEN;
            if (!mustOpen && current.state() == ProviderCircuitState.CLOSED) {
                next = save(new ProviderCircuitSnapshot(key, ProviderCircuitState.CLOSED,
                        null, null, current.consecutiveFailures(), 0, category,
                        safeRequestId(providerRequestId), safeReason(reasonCode), now,
                        current.version() + 1));
            } else {
                long requested = parseRetryAfterMillis(retryAfterHeader, now);
                long exponential = exponentialDelay(Math.max(1, current.consecutiveFailures() + 1));
                long delay = requested > 0 ? requested : exponential;
                if (current.state() == ProviderCircuitState.HALF_OPEN) {
                    delay = Math.max(delay, exponentialDelay(current.consecutiveFailures() + 2));
                }
                if (requested <= 0) delay = jittered(delay);
                long retryAtMillis = safeAdd(now.toEpochMilli(), delay);
                Instant retryAt = Instant.ofEpochMilli(retryAtMillis);
                if (current.state() == ProviderCircuitState.OPEN
                        && current.retryAt() != null && current.retryAt().isAfter(retryAt)) {
                    retryAt = current.retryAt();
                }
                next = save(new ProviderCircuitSnapshot(key, ProviderCircuitState.OPEN,
                        current.openedAt() == null ? now : current.openedAt(), retryAt,
                        Math.max(1, current.consecutiveFailures() + 1), 0, category,
                        safeRequestId(providerRequestId), safeReason(reasonCode), now,
                        current.version() + 1));
                opened = current.state() != ProviderCircuitState.OPEN;
            }
        }
        notifyFailure(next, opened, context);
        return next;
    }

    public ProviderCircuitSnapshot recordSuccess(CircuitPermit permit) {
        Objects.requireNonNull(permit, "circuit permit must not be null");
        return permit.success();
    }

    public ProviderCircuitSnapshot snapshot(ProviderCircuitKey key) {
        Objects.requireNonNull(key, "provider circuit key must not be null");
        synchronized (lockFor(key)) {
            return current(key);
        }
    }

    public List<ProviderCircuitSnapshot> snapshots() {
        List<ProviderCircuitSnapshot> result = new ArrayList<>(states.values());
        result.sort(java.util.Comparator.comparing(value -> value.key().stableValue()));
        return List.copyOf(result);
    }

    public void reset() {
        states.clear();
        locks.clear();
        store.clear();
    }

    private ProviderCircuitSnapshot success(ProviderCircuitKey key, boolean probe, long permitVersion) {
        synchronized (lockFor(key)) {
            ProviderCircuitSnapshot current = current(key);
            if (!probe || current.state() != ProviderCircuitState.HALF_OPEN) return current;
            ProviderCircuitSnapshot closed = save(new ProviderCircuitSnapshot(key,
                    ProviderCircuitState.CLOSED, null, null, 0, 0, null, null,
                    "CIRCUIT_RECOVERED", clock.instant(), current.version() + 1));
            notifyRecovered(closed);
            return closed;
        }
    }

    private void releaseProbe(ProviderCircuitKey key, boolean probe, long permitVersion) {
        if (!probe) return;
        synchronized (lockFor(key)) {
            ProviderCircuitSnapshot current = current(key);
            if (current.state() != ProviderCircuitState.HALF_OPEN
                    || current.probesInFlight() <= 0 || current.version() < permitVersion) return;
            save(new ProviderCircuitSnapshot(key, ProviderCircuitState.HALF_OPEN,
                    current.openedAt(), current.retryAt(), current.consecutiveFailures(),
                    current.probesInFlight() - 1, current.lastFailureCategory(),
                    current.lastProviderRequestId(), "HALF_OPEN_PROBE_RELEASED",
                    clock.instant(), current.version() + 1));
        }
    }

    private ProviderCircuitSnapshot current(ProviderCircuitKey key) {
        return states.computeIfAbsent(key, value -> store.load(value).orElseGet(
                () -> new ProviderCircuitSnapshot(value, ProviderCircuitState.CLOSED,
                        null, null, 0, 0, null, null, "CIRCUIT_INITIALIZED",
                        clock.instant(), 0)));
    }

    private ProviderCircuitSnapshot save(ProviderCircuitSnapshot snapshot) {
        states.put(snapshot.key(), snapshot);
        store.save(snapshot);
        return snapshot;
    }

    private ProviderCircuitSnapshot recovered(ProviderCircuitSnapshot value) {
        if (value.state() != ProviderCircuitState.HALF_OPEN || value.probesInFlight() == 0) {
            return value;
        }
        return new ProviderCircuitSnapshot(value.key(), value.state(), value.openedAt(), value.retryAt(),
                value.consecutiveFailures(), 0, value.lastFailureCategory(),
                value.lastProviderRequestId(), "RECOVERED_AFTER_RESTART", clock.instant(),
                value.version() + 1);
    }

    private void notifyFailure(ProviderCircuitSnapshot snapshot, boolean opened,
                               ProviderCallContext context) {
        try {
            if (opened) listener.onOpened(snapshot, context);
            if (snapshot.state() == ProviderCircuitState.OPEN && context != null) {
                listener.onAffected(snapshot, context);
            }
        } catch (RuntimeException failure) {
            log.warn("provider circuit listener failed; durable circuit remains authoritative");
        }
    }

    private void notifyRecovered(ProviderCircuitSnapshot snapshot) {
        try {
            listener.onRecovered(snapshot);
        } catch (RuntimeException failure) {
            log.warn("provider circuit recovery listener failed; durable circuit remains authoritative");
        }
    }

    private LlmRateLimitException blocked(ProviderCircuitSnapshot snapshot, Instant now,
                                          String reasonCode) {
        long remaining = Math.max(MIN_DELAY_MILLIS, snapshot.remainingMillis(now));
        return new LlmRateLimitException(
                "Provider circuit is " + snapshot.state().name().toLowerCase()
                        + "; request was not sent (" + reasonCode + ")", remaining,
                snapshot.lastFailureCategory() == null
                        ? ProviderFailureCategory.RATE_LIMITED : snapshot.lastFailureCategory(),
                snapshot.key(), snapshot.lastProviderRequestId(), reasonCode);
    }

    private Object lockFor(ProviderCircuitKey key) {
        return locks.computeIfAbsent(key, ignored -> new Object());
    }

    private long exponentialDelay(int failures) {
        int exponent = Math.min(16, Math.max(0, failures - 1));
        long factor = 1L << exponent;
        return Math.min(MAX_DELAY_MILLIS, safeMultiply(baseOpenMillis, factor));
    }

    private long jittered(long value) {
        double sample;
        try {
            sample = Math.max(0d, Math.min(1d, jitter.getAsDouble()));
        } catch (RuntimeException ignored) {
            sample = 0d;
        }
        return Math.min(MAX_DELAY_MILLIS,
                value + Math.round(value * jitterRatio * sample));
    }

    public static long parseRetryAfterMillis(String raw, Instant now) {
        if (raw == null || raw.isBlank()) return -1L;
        String value = raw.trim();
        try {
            long seconds = Long.parseLong(value);
            if (seconds < 0) return -1L;
            return Math.min(MAX_DELAY_MILLIS, Math.max(MIN_DELAY_MILLIS,
                    safeMultiply(seconds, 1_000L)));
        } catch (NumberFormatException ignored) {
            try {
                Instant retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant();
                return Math.min(MAX_DELAY_MILLIS, Math.max(MIN_DELAY_MILLIS,
                        retryAt.toEpochMilli() - now.toEpochMilli()));
            } catch (DateTimeParseException ignoredDate) {
                return -1L;
            }
        }
    }

    private static long safeAdd(long left, long right) {
        if (right > Long.MAX_VALUE - left) return Long.MAX_VALUE;
        return left + Math.max(0L, right);
    }

    private static long safeMultiply(long left, long right) {
        if (left <= 0 || right <= 0) return 0L;
        if (left > Long.MAX_VALUE / right) return Long.MAX_VALUE;
        return left * right;
    }

    private static String safeRequestId(String value) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        return result.matches("[A-Za-z0-9][A-Za-z0-9._:@/-]{0,255}") ? result : null;
    }

    private static String safeReason(String value) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        return result.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}") ? result : "PROVIDER_FAILURE";
    }

    public interface Listener {
        Listener NONE = new Listener() { };

        default void onOpened(ProviderCircuitSnapshot snapshot, ProviderCallContext context) {
        }

        default void onAffected(ProviderCircuitSnapshot snapshot, ProviderCallContext context) {
        }

        default void onRecovered(ProviderCircuitSnapshot snapshot) {
        }
    }

    public static final class CircuitPermit implements AutoCloseable {
        private final ProviderCircuitBreaker owner;
        private final ProviderCircuitKey key;
        private final boolean probe;
        private final long version;
        private final AtomicBoolean closed = new AtomicBoolean();

        private CircuitPermit(ProviderCircuitBreaker owner, ProviderCircuitKey key,
                              boolean probe, long version) {
            this.owner = owner;
            this.key = key;
            this.probe = probe;
            this.version = version;
        }

        public ProviderCircuitSnapshot success() {
            if (!closed.compareAndSet(false, true)) return owner.snapshot(key);
            return owner.success(key, probe, version);
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            owner.releaseProbe(key, probe, version);
        }
    }
}
