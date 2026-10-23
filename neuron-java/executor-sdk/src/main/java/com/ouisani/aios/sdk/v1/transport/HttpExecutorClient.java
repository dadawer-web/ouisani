package com.ouisani.aios.sdk.v1.transport;

import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.RequestContext;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunnerHealth;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StableId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Independent-process v1 client.  It knows only public SDK DTOs and the
 * transport envelope; it has no application persistence, event-broker or
 * registry dependency.
 */
public final class HttpExecutorClient implements AutoCloseable {
    private final HttpTransport transport;
    private final Map<CommandKey, CachedCommand> commandResults = new LinkedHashMap<>();
    private final Map<String, String> eventDigests = new LinkedHashMap<>();
    private final Map<ScopeKey, Long> lastSequences = new LinkedHashMap<>();
    private ExecutorDescriptor description;
    private boolean closed;

    public HttpExecutorClient(HttpTransport transport) {
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
    }

    public synchronized WireResponse describe(ExecutorDescriptor descriptor) {
        ensureOpen();
        Objects.requireNonNull(descriptor, "descriptor must not be null");
        Map<String, Object> payload = new LinkedHashMap<>(descriptor.toWire());
        payload.put("requestedAt", Instant.now().toString());
        payload.put("supportedVersions", List.of(SchemaVersion.V1_0.wireValue()));
        WireResponse response = call("describe", payload, context("describe", descriptor.executorId()));
        requireExecutor(response, descriptor.executorId(), "describe");
        description = descriptor;
        return response;
    }

    public synchronized WireResponse register(ExecutorDescriptor descriptor) {
        ensureOpen();
        Objects.requireNonNull(descriptor, "descriptor must not be null");
        WireResponse response = call("register", descriptor.toWire(), context("register", descriptor.executorId()));
        requireExecutor(response, descriptor.executorId(), "registration");
        description = descriptor;
        return response;
    }

    public synchronized WireResponse health(RunnerHealth health) {
        ensureRegistered();
        Objects.requireNonNull(health, "health must not be null");
        requireExecutorId(health.executorId(), "health");
        WireResponse response = call("health", health.toWire(), context("health", health.executorId()));
        requireExecutor(response, health.executorId(), "health");
        return response;
    }

    public synchronized WireResponse start(RunnerContext context) {
        ensureRegistered();
        Objects.requireNonNull(context, "runner context must not be null");
        requireExecutorId(context.executorId(), "start");
        CommandKey key = new CommandKey("start", context.organizationId(), context.runId(), context.idempotencyKey());
        String digest = digest(context.toStartWire());
        CachedCommand cached = commandResults.get(key);
        if (cached != null) {
            if (!cached.digest().equals(digest)) throw conflict("IDEMPOTENCY_CONFLICT", "start idempotency key was reused");
            return cached.response();
        }
        WireResponse response = call("start", context.toStartWire(),
                new RequestContext(context.requestId(), context.traceId()));
        if (!context.runId().value().equals(text(response.payload().get("runId"), "start response runId"))) {
            throw protocol("RUN_SCOPE_MISMATCH", "start response has a different run");
        }
        commandResults.put(key, new CachedCommand(digest, response));
        return response;
    }

    public synchronized EventsPage events(StableId organizationId, StableId executorId, StableId runId,
                                          EventCursor cursor) {
        ensureRegistered();
        requireExecutorId(executorId, "events");
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("organizationId", organizationId.value());
        payload.put("executorId", executorId.value());
        payload.put("runId", runId.value());
        payload.put("cursor", effective.toWire());
        WireResponse response = call("events", payload, context("events", runId));
        requireScope(response.payload(), organizationId, executorId, runId, "events");
        Object rawEvents = response.payload().get("events");
        if (!(rawEvents instanceof List<?> list)) throw protocol("INVALID_EVENTS", "events response must contain an array");
        ScopeKey scope = new ScopeKey(organizationId, runId);
        long last = lastSequences.getOrDefault(scope, effective.sequence());
        List<Map<String, Object>> accepted = new ArrayList<>();
        for (Object raw : list) {
            if (!(raw instanceof Map<?, ?> map)) throw protocol("INVALID_EVENT", "event entry must be an object");
            Map<String, Object> event = stringMap(map, "event");
            validateEvent(event, organizationId, executorId, runId);
            String eventId = text(event.get("eventId"), "eventId");
            String eventDigest = digest(event);
            String previous = eventDigests.get(eventId);
            if (previous != null) {
                if (!previous.equals(eventDigest)) throw protocol("EVENT_ID_CONFLICT", "eventId was reused with different content");
                continue;
            }
            long sequence = number(event.get("sequence"), "event sequence");
            if (sequence <= last) throw protocol("EVENT_SEQUENCE_REGRESSION", "events are out of order");
            eventDigests.put(eventId, eventDigest);
            last = sequence;
            accepted.add(event);
        }
        lastSequences.put(scope, last);
        EventCursor next = cursor(response.payload().get("nextCursor"), last);
        return new EventsPage(response, List.copyOf(accepted), next);
    }

    public synchronized WireResponse cancel(Cancellation cancellation) {
        ensureRegistered();
        Objects.requireNonNull(cancellation, "cancellation must not be null");
        requireExecutorId(cancellation.executorId(), "cancel");
        CommandKey key = new CommandKey("cancel", cancellation.organizationId(), cancellation.runId(), cancellation.idempotencyKey());
        String digest = digest(cancellation.toWire());
        CachedCommand cached = commandResults.get(key);
        if (cached != null) {
            if (!cached.digest().equals(digest)) throw conflict("IDEMPOTENCY_CONFLICT", "cancel idempotency key was reused");
            return cached.response();
        }
        WireResponse response = call("cancel", cancellation.toWire(),
                new RequestContext(cancellation.requestId(), cancellation.traceId()));
        if (!cancellation.runId().value().equals(text(response.payload().get("runId"), "cancel response runId"))) {
            throw protocol("RUN_SCOPE_MISMATCH", "cancel response has a different run");
        }
        commandResults.put(key, new CachedCommand(digest, response));
        return response;
    }

    public synchronized WireResponse result(StableId organizationId, StableId executorId, StableId runId) {
        ensureRegistered();
        requireExecutorId(executorId, "result");
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Map<String, Object> payload = Map.of("organizationId", organizationId.value(),
                "executorId", executorId.value(), "runId", runId.value());
        WireResponse response = call("result", payload, context("result", runId));
        requireScope(response.payload(), organizationId, executorId, runId, "result");
        return response;
    }

    /**
     * Send an adapter-declared checkpoint request.  An undeclared optional
     * operation is rejected locally, before a network call is attempted.
     */
    public synchronized WireResponse checkpoint(Map<String, Object> payload) {
        return optionalOperation("checkpoint", ExecutorDescriptor.CapabilityFlag.CHECKPOINT, payload);
    }

    /**
     * Send an adapter-declared resume request.  Resume is never inferred from
     * a failed start and is unavailable unless the descriptor explicitly says
     * so.
     */
    public synchronized WireResponse resume(Map<String, Object> payload) {
        return optionalOperation("resume", ExecutorDescriptor.CapabilityFlag.RESUME, payload);
    }

    public synchronized ExecutorDescriptor description() {
        return description;
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            transport.close();
        }
    }

    private WireResponse call(String operation, Map<String, Object> payload, RequestContext context) {
        HttpTransportException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return transport.post(operation, payload, context);
            } catch (HttpTransportException error) {
                last = error;
                if (!error.retryable() || attempt == 2) throw error;
                try {
                    Thread.sleep(25L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new HttpTransportException("INTERRUPTED", "control plane request was interrupted", false);
                }
            }
        }
        throw last == null ? new HttpTransportException("TRANSPORT_ERROR", "control plane request failed", false) : last;
    }

    private void ensureRegistered() {
        ensureOpen();
        if (description == null) throw protocol("NOT_REGISTERED", "register an executor before this operation");
    }

    private WireResponse optionalOperation(String operation, ExecutorDescriptor.CapabilityFlag flag,
                                           Map<String, Object> payload) {
        ensureRegistered();
        if (!description.flags().contains(flag)) {
            throw protocol("UNSUPPORTED_CAPABILITY", "adapter did not declare " + flag.name());
        }
        Objects.requireNonNull(payload, operation + " payload must not be null");
        StableId executorId = description.executorId();
        return call(operation, payload, context(operation, executorId));
    }

    private void ensureOpen() {
        if (closed) throw new HttpTransportException("TRANSPORT_CLOSED", "client is closed", false);
    }

    private void requireExecutorId(StableId executorId, String operation) {
        if (!description.executorId().equals(executorId)) throw protocol("EXECUTOR_MISMATCH", operation + " executor does not match registration");
    }

    private static void requireExecutor(WireResponse response, StableId expected, String operation) {
        if (!expected.value().equals(text(response.payload().get("executorId"), operation + " response executorId"))) {
            throw protocol("EXECUTOR_MISMATCH", operation + " response has a different executor");
        }
    }

    private static void requireScope(Map<String, Object> payload, StableId organizationId,
                                     StableId executorId, StableId runId, String operation) {
        if (!organizationId.value().equals(text(payload.get("organizationId"), operation + " organizationId"))
                || !executorId.value().equals(text(payload.get("executorId"), operation + " executorId"))
                || !runId.value().equals(text(payload.get("runId"), operation + " runId"))) {
            throw protocol("SCOPE_MISMATCH", operation + " response scope does not match request");
        }
    }

    private static void validateEvent(Map<String, Object> event, StableId organizationId,
                                      StableId executorId, StableId runId) {
        if (!"1.0".equals(text(event.get("schemaVersion"), "event schemaVersion"))) {
            throw protocol("UNSUPPORTED_SCHEMA_VERSION", "event schema version is not supported");
        }
        if (!"agent.adapter.event".equals(text(event.get("type"), "event type"))) {
            throw protocol("INVALID_EVENT_TYPE", "event type is not supported");
        }
        number(event.get("sequence"), "event sequence");
        text(event.get("timestamp"), "event timestamp");
        text(event.get("traceId"), "event traceId");
        if (!organizationId.value().equals(text(event.get("organizationId"), "event organizationId"))
                || !executorId.value().equals(text(event.get("executorId"), "event executorId"))
                || !runId.value().equals(text(event.get("runId"), "event runId"))) {
            throw protocol("EVENT_SCOPE_MISMATCH", "event scope does not match request");
        }
        Map<String, Object> payload = stringMap(event.get("payload"), "event payload");
        text(payload.get("kind"), "event payload kind");
        text(payload.get("state"), "event payload state");
    }

    private static EventCursor cursor(Object raw, long fallback) {
        if (raw == null) return new EventCursor(fallback, "");
        Map<String, Object> value = stringMap(raw, "nextCursor");
        long sequence = value.get("sequence") == null ? fallback : number(value.get("sequence"), "cursor sequence");
        String token = value.get("token") == null ? "" : text(value.get("token"), "cursor token");
        return new EventCursor(sequence, token);
    }

    private static Map<String, Object> stringMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> map)) throw protocol("INVALID_" + field.toUpperCase().replace(' ', '_'), field + " must be an object");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw protocol("INVALID_RESPONSE", field + " has a non-string key");
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static String text(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank()) throw protocol("INVALID_RESPONSE", field + " is invalid");
        return text;
    }

    private static long number(Object value, String field) {
        if (!(value instanceof Number number) || number.doubleValue() < 0 || number.doubleValue() != Math.rint(number.doubleValue())) {
            throw protocol("INVALID_RESPONSE", field + " is invalid");
        }
        return number.longValue();
    }

    private static RequestContext context(String operation, StableId scope) {
        String suffix = scope.value() + "-" + UUID.randomUUID();
        return new RequestContext(new StableId("request-" + operation + "-" + suffix),
                new StableId("trace-" + operation + "-" + suffix));
    }

    private static String digest(Object value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(JsonCodec.canonical(value).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("sha256:");
            for (byte valueByte : bytes) result.append(String.format("%02x", valueByte));
            return result.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static HttpTransportException conflict(String code, String message) {
        return new HttpTransportException(code, message, false);
    }

    private static HttpTransportException protocol(String code, String message) {
        return new HttpTransportException(code, message, false);
    }

    public record EventsPage(WireResponse response, List<Map<String, Object>> events, EventCursor nextCursor) {
        public EventsPage {
            response = Objects.requireNonNull(response, "events response must not be null");
            events = List.copyOf(events == null ? List.of() : events);
            nextCursor = Objects.requireNonNull(nextCursor, "next cursor must not be null");
        }
    }

    private record CommandKey(String operation, StableId organizationId, StableId runId, StableId idempotencyKey) {
    }

    private record CachedCommand(String digest, WireResponse response) {
    }

    private record ScopeKey(StableId organizationId, StableId runId) {
    }
}
