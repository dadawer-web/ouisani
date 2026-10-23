package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.application.RunExternalStatusPort;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Explicit HTTP implementation of the external status observation port.
 *
 * <p>This class is deliberately a query adapter, not a recovery worker.  It
 * sends one status request per caller attempt, uses a bounded retry budget for
 * transport/server failures, and never mutates a Run, Lease, Approval or
 * dispatch fact.  A caller can cancel an in-flight request by interrupting
 * the calling thread; the interruption is returned as {@code UNKNOWN}.</p>
 *
 * <p>The wire request uses a POST body rather than URL credentials.  The
 * credential is resolved from a {@link SecretRef} at send time and is never
 * included in a result or exception message.</p>
 */
public final class HttpExternalStatusPort implements RunExternalStatusPort, AutoCloseable {

    public static final String ADAPTER_TYPE = "http-external-status";
    private static final SchemaVersion PROTOCOL_VERSION = SchemaVersion.V1_0;
    private static final int MAX_RETRIES = 3;
    private static final int MAX_ERROR_CODE_LENGTH = 128;

    private final URI endpoint;
    private final SecretRef secretRef;
    private final SecretResolver secretResolver;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final Duration totalTimeout;
    private final int maxRetries;
    private final Clock clock;
    private final AtomicBoolean closed = new AtomicBoolean();

    public HttpExternalStatusPort(URI endpoint,
                                  SecretRef secretRef,
                                  SecretResolver secretResolver,
                                  Duration connectTimeout,
                                  Duration requestTimeout,
                                  Duration totalTimeout,
                                  int maxRetries) {
        this(endpoint, secretRef, secretResolver, connectTimeout, requestTimeout,
                totalTimeout, maxRetries, Clock.systemUTC());
    }

    public HttpExternalStatusPort(URI endpoint,
                                  SecretRef secretRef,
                                  SecretResolver secretResolver,
                                  Duration connectTimeout,
                                  Duration requestTimeout,
                                  Duration totalTimeout,
                                  int maxRetries,
                                  Clock clock) {
        this.endpoint = validateEndpoint(endpoint);
        this.secretRef = Objects.requireNonNull(secretRef, "secret ref must not be null");
        this.secretResolver = Objects.requireNonNull(secretResolver,
                "secret resolver must not be null");
        Duration connect = positive(connectTimeout, "connect timeout");
        this.requestTimeout = positive(requestTimeout, "request timeout");
        this.totalTimeout = positive(totalTimeout, "total timeout");
        if (maxRetries < 0 || maxRetries > MAX_RETRIES) {
            throw new IllegalArgumentException("max retries must be between 0 and 3");
        }
        this.maxRetries = maxRetries;
        this.clock = Objects.requireNonNull(clock, "status port clock must not be null");
        this.client = HttpClient.newBuilder()
                .connectTimeout(connect)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public StatusResult query(StatusQuery query) {
        Objects.requireNonNull(query, "status query must not be null");
        if (closed.get()) return unknown(query, "EXTERNAL_STATUS_ADAPTER_CLOSED");
        if (Thread.currentThread().isInterrupted()) {
            return unknown(query, "EXTERNAL_STATUS_INTERRUPTED");
        }

        String secret;
        try {
            secret = secretResolver.resolve(secretRef);
        } catch (RuntimeException failure) {
            return unknown(query, "EXTERNAL_STATUS_CREDENTIAL_UNAVAILABLE");
        }
        if (secret == null || secret.isBlank()) {
            return unknown(query, "EXTERNAL_STATUS_CREDENTIAL_UNAVAILABLE");
        }

        Instant deadline = clock.instant().plus(totalTimeout);
        int attempts = maxRetries + 1;
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (closed.get()) return unknown(query, "EXTERNAL_STATUS_ADAPTER_CLOSED");
            if (Thread.currentThread().isInterrupted()) {
                return unknown(query, "EXTERNAL_STATUS_INTERRUPTED");
            }
            Duration remaining = remaining(deadline);
            if (remaining.isZero() || remaining.isNegative()) {
                return unknown(query, "EXTERNAL_STATUS_TOTAL_TIMEOUT");
            }
            try {
                HttpResponse<String> response = client.send(
                        request(query, secret, remaining),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (isRetryableStatus(response.statusCode()) && attempt + 1 < attempts) {
                    if (!backoff(attempt, deadline)) {
                        return unknown(query, "EXTERNAL_STATUS_TOTAL_TIMEOUT");
                    }
                    continue;
                }
                if (response.statusCode() == 401 || response.statusCode() == 403) {
                    return rejected(query, response.statusCode() == 401
                            ? "EXTERNAL_STATUS_REMOTE_UNAUTHORIZED"
                            : "EXTERNAL_STATUS_REMOTE_FORBIDDEN");
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return unknown(query, httpFailureCode(response.statusCode()));
                }
                return parseResponse(query, response.body());
            } catch (HttpTimeoutException failure) {
                if (attempt + 1 < attempts && hasTimeRemaining(deadline)) {
                    if (!backoff(attempt, deadline)) {
                        return unknown(query, "EXTERNAL_STATUS_TOTAL_TIMEOUT");
                    }
                    continue;
                }
                return unknown(query, remaining(deadline).isZero()
                        ? "EXTERNAL_STATUS_TOTAL_TIMEOUT" : "EXTERNAL_STATUS_TIMEOUT");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return unknown(query, "EXTERNAL_STATUS_INTERRUPTED");
            } catch (IOException failure) {
                if (attempt + 1 < attempts && hasTimeRemaining(deadline)) {
                    if (!backoff(attempt, deadline)) {
                        return unknown(query, "EXTERNAL_STATUS_TOTAL_TIMEOUT");
                    }
                    continue;
                }
                return unknown(query, remaining(deadline).isZero()
                        ? "EXTERNAL_STATUS_TOTAL_TIMEOUT" : "EXTERNAL_STATUS_IO_FAILURE");
            } catch (RuntimeException failure) {
                return unknown(query, "EXTERNAL_STATUS_REQUEST_REJECTED");
            }
        }
        return unknown(query, "EXTERNAL_STATUS_RETRY_EXHAUSTED");
    }

    @Override
    public void close() {
        closed.set(true);
    }

    private HttpRequest request(StatusQuery query, String secret, Duration remaining) {
        return HttpRequest.newBuilder(statusEndpoint(query.runId().value()))
                .timeout(min(requestTimeout, remaining))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("X-Protocol-Version", PROTOCOL_VERSION.toString())
                .header("X-Organization-Id", query.organizationId().value())
                .header("X-Run-Id", query.runId().value())
                .header("X-Dispatch-Id", query.dispatchId().value())
                .header("X-Resume-Lease-Id", query.resumeLeaseId().value())
                .header("X-Executor-Id", query.executorId().value())
                .header("Authorization", "Bearer " + secret)
                .header("Idempotency-Key", query.idempotencyKey())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(query), StandardCharsets.UTF_8))
                .build();
    }

    private StatusResult parseResponse(StatusQuery query, String body) {
        try {
            JsonObject root = JsonParser.parseString(body == null ? "" : body).getAsJsonObject();
            if (!PROTOCOL_VERSION.toString().equals(string(root, "schemaVersion"))) {
                return unknown(query, "EXTERNAL_STATUS_SCHEMA_INVALID");
            }
            String executorId = string(root, "executorId");
            String runId = string(root, "runId");
            String organizationId = string(root, "organizationId");
            String dispatchId = string(root, "dispatchId");
            String resumeLeaseId = string(root, "resumeLeaseId");
            if (!query.organizationId().value().equals(organizationId)
                    || !query.runId().value().equals(runId)
                    || !query.dispatchId().value().equals(dispatchId)
                    || !query.resumeLeaseId().value().equals(resumeLeaseId)
                    || !query.executorId().value().equals(executorId)) {
                return rejected(query, "EXTERNAL_STATUS_SCOPE_MISMATCH");
            }
            RunExternalStatusPort.Status status = enumValue(root, "status");
            Instant observedAt = instant(root, "observedAt");
            if (status == null || observedAt == null) {
                return unknown(query, "EXTERNAL_STATUS_RESPONSE_INVALID");
            }
            String errorCode = string(root, "errorCode");
            if (errorCode != null) errorCode = safeCode(errorCode);
            try {
                return new StatusResult(status, query.organizationId(), query.runId(),
                        query.dispatchId(), query.resumeLeaseId(), query.executorId(), observedAt,
                        errorCode);
            } catch (IllegalArgumentException invalid) {
                return unknown(query, "EXTERNAL_STATUS_RESPONSE_INVALID");
            }
        } catch (RuntimeException invalidJson) {
            return unknown(query, "EXTERNAL_STATUS_RESPONSE_INVALID");
        }
    }

    private static StatusResult unknown(StatusQuery query, String code) {
        return new StatusResult(Status.UNKNOWN, query.organizationId(), query.runId(),
                query.dispatchId(), query.resumeLeaseId(), query.executorId(), Instant.EPOCH,
                safeCode(code));
    }

    private static StatusResult rejected(StatusQuery query, String code) {
        return new StatusResult(Status.REJECTED, query.organizationId(), query.runId(),
                query.dispatchId(), query.resumeLeaseId(), query.executorId(), Instant.EPOCH,
                safeCode(code));
    }

    private boolean backoff(int attempt, Instant deadline) {
        long millis = Math.min(50L << Math.min(attempt, 2), 200L);
        Duration remaining = remaining(deadline);
        if (remaining.isZero() || remaining.isNegative()) return false;
        long sleep = Math.min(millis, Math.max(1L, remaining.toMillis()));
        try {
            Thread.sleep(sleep);
            return !Thread.currentThread().isInterrupted();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Duration remaining(Instant deadline) {
        return Duration.between(clock.instant(), deadline);
    }

    private boolean hasTimeRemaining(Instant deadline) {
        Duration value = remaining(deadline);
        return !value.isZero() && !value.isNegative();
    }

    private static Duration min(Duration left, Duration right) {
        return left.compareTo(right) <= 0 ? left : right;
    }

    private URI statusEndpoint(String runId) {
        return endpoint.resolve("runs/" + encodePathSegment(runId) + "/status");
    }

    private static String requestBody(StatusQuery query) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", PROTOCOL_VERSION.toString());
        root.addProperty("organizationId", query.organizationId().value());
        root.addProperty("runId", query.runId().value());
        root.addProperty("dispatchId", query.dispatchId().value());
        root.addProperty("resumeLeaseId", query.resumeLeaseId().value());
        root.addProperty("executorId", query.executorId().value());
        root.addProperty("idempotencyKey", query.idempotencyKey());
        root.addProperty("requestedAt", query.requestedAt().toString());
        return root.toString();
    }

    private static URI validateEndpoint(URI value) {
        URI uri = Objects.requireNonNull(value, "endpoint must not be null");
        String scheme = uri.getScheme();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("endpoint must be an HTTP(S) URL without credentials or query");
        }
        String valueText = uri.toString();
        return URI.create(valueText.endsWith("/") ? valueText : valueText + "/");
    }

    private static Duration positive(Duration value, String field) {
        Duration result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isZero() || result.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return result;
    }

    private static boolean isRetryableStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static String httpFailureCode(int status) {
        if (status == 404) return "EXTERNAL_STATUS_REMOTE_NOT_FOUND";
        if (status >= 500) return "EXTERNAL_STATUS_REMOTE_UNAVAILABLE";
        return "EXTERNAL_STATUS_HTTP_" + status;
    }

    private static String string(JsonObject root, String name) {
        if (root == null || !root.has(name) || root.get(name).isJsonNull()
                || !root.get(name).isJsonPrimitive()) return null;
        String value = root.get(name).getAsString();
        return value == null || value.isBlank() ? null : value;
    }

    private static RunExternalStatusPort.Status enumValue(JsonObject root, String name) {
        String value = string(root, name);
        if (value == null) return null;
        try {
            return RunExternalStatusPort.Status.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Instant instant(JsonObject root, String name) {
        String value = string(root, name);
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String safeCode(String value) {
        if (value == null || value.isBlank()) return "EXTERNAL_STATUS_UNKNOWN";
        String safe = value.trim().toUpperCase(java.util.Locale.ROOT)
                .replaceAll("[^A-Z0-9._:-]", "_");
        return safe.isBlank() ? "EXTERNAL_STATUS_UNKNOWN"
                : safe.substring(0, Math.min(MAX_ERROR_CODE_LENGTH, safe.length()));
    }

    @FunctionalInterface
    public interface SecretResolver {
        String resolve(SecretRef ref);
    }
}
