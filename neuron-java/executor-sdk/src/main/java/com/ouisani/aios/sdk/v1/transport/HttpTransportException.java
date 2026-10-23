package com.ouisani.aios.sdk.v1.transport;

import java.util.Map;

/**
 * Redacted, structured failure from the HTTP boundary.
 *
 * <p>Messages never contain URLs with credentials, response bodies, or header
 * values.  Callers can use {@link #code()} and {@link #retryable()} for
 * bounded retry decisions.</p>
 */
public final class HttpTransportException extends RuntimeException {
    private final String code;
    private final boolean retryable;
    private final Map<String, String> details;

    public HttpTransportException(String code, String message, boolean retryable) {
        this(code, message, retryable, Map.of(), null);
    }

    public HttpTransportException(String code, String message, boolean retryable, Throwable cause) {
        this(code, message, retryable, Map.of(), cause);
    }

    public HttpTransportException(String code, String message, boolean retryable,
                                  Map<String, String> details) {
        this(code, message, retryable, details, null);
    }

    private HttpTransportException(String code, String message, boolean retryable,
                                   Map<String, String> details, Throwable cause) {
        super(message, cause);
        this.code = requireCode(code);
        this.retryable = retryable;
        this.details = Map.copyOf(details == null ? Map.of() : details);
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }

    public Map<String, String> details() {
        return details;
    }

    private static String requireCode(String value) {
        if (value == null || value.isBlank() || !value.matches("[A-Z][A-Z0-9_.:-]{1,127}")) {
            throw new IllegalArgumentException("transport error code is invalid");
        }
        return value;
    }
}
