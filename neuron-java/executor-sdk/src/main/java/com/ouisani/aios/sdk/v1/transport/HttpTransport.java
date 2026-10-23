package com.ouisani.aios.sdk.v1.transport;

import com.ouisani.aios.sdk.v1.RequestContext;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.SecretRef;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Header-authenticated HTTP transport for the independent Java SDK.
 *
 * <p>It rejects query-bearing base URLs, sends credentials only in an
 * Authorization header, uses bounded request timeouts, and exposes no raw
 * response body in failures.</p>
 */
public final class HttpTransport implements AutoCloseable {
    private final URI baseUri;
    private final SecretRef secretRef;
    private final Function<SecretRef, String> secretResolver;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final Duration totalTimeout;
    private final HttpClient client;
    private volatile boolean closed;

    public HttpTransport(String baseUrl) {
        this(baseUrl, null, null);
    }

    public HttpTransport(String baseUrl, SecretRef secretRef,
                         Function<SecretRef, String> secretResolver) {
        this(baseUrl, secretRef, secretResolver,
                Duration.ofSeconds(2), Duration.ofSeconds(10), Duration.ofSeconds(15));
    }

    public HttpTransport(String baseUrl, SecretRef secretRef,
                         Function<SecretRef, String> secretResolver,
                         Duration connectTimeout, Duration readTimeout, Duration totalTimeout) {
        this.baseUri = parseBaseUrl(baseUrl);
        this.secretRef = secretRef;
        this.secretResolver = secretResolver;
        this.connectTimeout = positive(connectTimeout, "connect timeout");
        this.readTimeout = positive(readTimeout, "read timeout");
        this.totalTimeout = positive(totalTimeout, "total timeout");
        this.client = HttpClient.newBuilder().connectTimeout(this.connectTimeout).build();
    }

    public WireResponse post(String operation, Map<String, Object> payload, RequestContext context) {
        Objects.requireNonNull(payload, "request payload must not be null");
        Objects.requireNonNull(context, "request context must not be null");
        if (closed) throw new HttpTransportException("TRANSPORT_CLOSED", "transport is closed", false);
        if (operation == null || !operation.matches("[a-z][a-z0-9-]{0,63}")) {
            throw new IllegalArgumentException("operation is invalid");
        }
        Map<String, Object> requestPayload = new LinkedHashMap<>(payload);
        requestPayload.put("requestId", context.requestId().value());
        requestPayload.put("traceId", context.traceId().value());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("schemaVersion", SchemaVersion.V1_0.wireValue());
        envelope.put("messageType", operation + ".request");
        envelope.put("payload", requestPayload);
        String body = JsonCodec.write(envelope);
        URI endpoint = baseUri.resolve(operation);
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .timeout(min(totalTimeout, readTimeout))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("X-Request-Id", context.requestId().value())
                .header("X-Trace-Id", context.traceId().value())
                .POST(HttpRequest.BodyPublishers.ofString(body));
        String credential = resolveSecret();
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        try {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                throw new HttpTransportException("AUTH_FAILED", "control plane rejected the session", false);
            }
            if (status < 200 || status >= 300) {
                throw new HttpTransportException("HTTP_" + status, "control plane returned an HTTP error",
                        status == 408 || status == 425 || status == 429 || status >= 500);
            }
            Object decoded;
            try {
                decoded = JsonCodec.parse(response.body());
            } catch (RuntimeException error) {
                throw new HttpTransportException("INVALID_JSON", "control plane returned invalid JSON", false);
            }
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new HttpTransportException("INVALID_RESPONSE", "control plane response is not an object", false);
            }
            Map<String, Object> wire = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new HttpTransportException("INVALID_RESPONSE", "control plane response has an invalid key", false);
                }
                wire.put(key, entry.getValue());
            }
            try {
                return WireResponse.fromWire(wire, operation + ".response");
            } catch (RuntimeException error) {
                throw new HttpTransportException("PROTOCOL_ERROR", "control plane response violates v1", false);
            }
        } catch (HttpTransportException error) {
            throw error;
        } catch (HttpTimeoutException error) {
            throw new HttpTransportException("TIMEOUT", "control plane request timed out", true);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new HttpTransportException("INTERRUPTED", "control plane request was interrupted", false);
        } catch (IOException error) {
            throw new HttpTransportException("NETWORK_ERROR", "control plane connection failed", true);
        }
    }

    @Override
    public void close() {
        closed = true;
    }

    public URI baseUri() {
        return baseUri;
    }

    private String resolveSecret() {
        if (secretRef == null) return null;
        if (secretResolver == null) {
            throw new HttpTransportException("AUTH_CONFIG_MISSING", "SecretRef has no resolver", false);
        }
        String value;
        try {
            value = secretResolver.apply(secretRef);
        } catch (RuntimeException error) {
            throw new HttpTransportException("AUTH_CONFIG_MISSING", "SecretRef could not be resolved", false);
        }
        if (value == null || value.isBlank()) {
            throw new HttpTransportException("AUTH_CONFIG_MISSING", "SecretRef resolver returned no credential", false);
        }
        return value;
    }

    private static URI parseBaseUrl(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("base URL must not be blank");
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getHost().isBlank()
                    || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("base URL must be an HTTP(S) origin without query or fragment");
            }
            return URI.create(value.endsWith("/") ? value : value + "/");
        } catch (URISyntaxException | IllegalArgumentException error) {
            throw new IllegalArgumentException("base URL is invalid", error);
        }
    }

    private static Duration positive(Duration value, String field) {
        if (value == null || value.isZero() || value.isNegative()) throw new IllegalArgumentException(field + " must be positive");
        return value;
    }

    private static Duration min(Duration first, Duration second) {
        return first.compareTo(second) <= 0 ? first : second;
    }
}
