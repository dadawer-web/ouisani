package com.ouisani.aios.core.a2a;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Bounded HTTP transport for the explicit remote A2A boundary.
 *
 * <p>This class only transports an already validated {@link A2aMessage}; it
 * does not deliver messages to an Agent, mailbox, workflow or tool.  HTTP
 * failures are returned as structured, retry-safe results and response
 * bodies are deliberately not copied into logs or error messages.</p>
 */
final class A2aRemoteHttpTransport {

    private static final int MAX_RETRIES = 2;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final Duration totalTimeout;
    private final int maxRetries;

    A2aRemoteHttpTransport() {
        this(HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .version(HttpClient.Version.HTTP_1_1)
                        .build(),
                Duration.ofSeconds(10), Duration.ofSeconds(20), MAX_RETRIES);
    }

    A2aRemoteHttpTransport(HttpClient client, Duration requestTimeout,
                           Duration totalTimeout, int maxRetries) {
        this.client = Objects.requireNonNull(client, "http client must not be null");
        this.requestTimeout = positive(requestTimeout, "request timeout");
        this.totalTimeout = positive(totalTimeout, "total timeout");
        if (maxRetries < 0 || maxRetries > MAX_RETRIES) {
            throw new IllegalArgumentException("max retries must be between 0 and 2");
        }
        this.maxRetries = maxRetries;
    }

    SendResult send(String endpoint, A2aMessage message) {
        return send(endpoint, message, null);
    }

    SendResult send(String endpoint, A2aMessage message, String signature) {
        final URI target;
        try {
            target = messageEndpoint(endpoint);
        } catch (RuntimeException invalidEndpoint) {
            return SendResult.rejected("A2A_ENDPOINT_INVALID", 0);
        }
        if (message == null) return SendResult.rejected("A2A_MESSAGE_MISSING", 0);

        Instant deadline = Instant.now().plus(totalTimeout);
        int attempts = maxRetries + 1;
        for (int attempt = 0; attempt < attempts; attempt++) {
            Duration remaining = Duration.between(Instant.now(), deadline);
            if (remaining.isZero() || remaining.isNegative()) {
                return SendResult.timeout("A2A_TOTAL_TIMEOUT", attempt);
            }
            try {
                HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(target)
                        .timeout(min(requestTimeout, remaining))
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("X-A2A-Schema-Version", value(message.getSchemaVersion()))
                        .header("X-A2A-Event-Id", value(message.getEventId()))
                        .header("X-A2A-Run-Id", value(message.getRunId()))
                        .header("X-A2A-Sender-Node", value(message.getSenderNodeId()))
                        .header("X-A2A-Target-Node", value(message.getTargetNodeId()));
                if (signature != null && !signature.isBlank()) {
                    requestBuilder.header("X-A2A-Signature", signature);
                }
                HttpRequest request = requestBuilder
                        .POST(HttpRequest.BodyPublishers.ofString(message.toJson()))
                        .build();
                HttpResponse<String> response = client.send(
                        request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    return SendResult.accepted(attempt + 1);
                }
                if (status == 401 || status == 403) {
                    return SendResult.rejected(status == 401
                            ? "A2A_REMOTE_UNAUTHORIZED" : "A2A_REMOTE_FORBIDDEN", attempt + 1);
                }
                if (retryable(status) && attempt + 1 < attempts) {
                    if (!backoff(attempt, deadline)) {
                        return SendResult.timeout("A2A_TOTAL_TIMEOUT", attempt + 1);
                    }
                    continue;
                }
                return SendResult.failed(httpReason(status), attempt + 1);
            } catch (HttpTimeoutException timeout) {
                if (attempt + 1 < attempts && backoff(attempt, deadline)) continue;
                return SendResult.timeout("A2A_HTTP_TIMEOUT", attempt + 1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return SendResult.failed("A2A_INTERRUPTED", attempt + 1);
            } catch (IOException | RuntimeException transportFailure) {
                if (attempt + 1 < attempts && backoff(attempt, deadline)) continue;
                return SendResult.failed("A2A_HTTP_FAILURE", attempt + 1);
            }
        }
        return SendResult.failed("A2A_RETRY_EXHAUSTED", attempts);
    }

    private static URI messageEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("endpoint is blank");
        }
        URI base = URI.create(endpoint.trim());
        String scheme = base.getScheme();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null) {
            throw new IllegalArgumentException("endpoint must be HTTP(S) without credentials/query");
        }
        return base.resolve(A2aProtocol.HTTP_ENDPOINT.substring(1));
    }

    private boolean backoff(int attempt, Instant deadline) {
        long millis = Math.min(50L << Math.min(attempt, 2), 200L);
        Duration remaining = Duration.between(Instant.now(), deadline);
        if (remaining.isZero() || remaining.isNegative()) return false;
        long sleep = Math.min(millis, Math.max(1L, remaining.toMillis()));
        try {
            Thread.sleep(sleep);
            return !Thread.currentThread().isInterrupted();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static boolean retryable(int status) {
        return status == 408 || status == 425 || status == 429 || status >= 500;
    }

    private static String httpReason(int status) {
        if (status == 404) return "A2A_REMOTE_NOT_FOUND";
        if (status >= 500) return "A2A_REMOTE_UNAVAILABLE";
        return "A2A_REMOTE_HTTP_" + status;
    }

    private static Duration min(Duration left, Duration right) {
        return left.compareTo(right) <= 0 ? left : right;
    }

    private static Duration positive(Duration value, String field) {
        Duration result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isZero() || result.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return result;
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    record SendResult(Status status, String reasonCode, int attempts) {
        SendResult {
            status = Objects.requireNonNull(status);
            reasonCode = Objects.requireNonNull(reasonCode);
            if (attempts < 0) throw new IllegalArgumentException("attempt count must not be negative");
        }

        static SendResult accepted(int attempts) {
            return new SendResult(Status.ACCEPTED, "A2A_HTTP_ACCEPTED", attempts);
        }

        static SendResult rejected(String reason, int attempts) {
            return new SendResult(Status.REJECTED, reason, attempts);
        }

        static SendResult failed(String reason, int attempts) {
            return new SendResult(Status.FAILED, reason, attempts);
        }

        static SendResult timeout(String reason, int attempts) {
            return new SendResult(Status.TIMEOUT, reason, attempts);
        }
    }

    enum Status { ACCEPTED, REJECTED, FAILED, TIMEOUT }
}
