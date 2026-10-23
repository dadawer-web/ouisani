package com.ouisani.aios.core.controlplane.api.v1;

import java.util.Objects;
import java.util.regex.Pattern;

/** Package-private validation/redaction helpers for the public v1 DTOs. */
final class ApiV1Text {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]*");
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_:-]{1,79}");
    private static final Pattern SCHEMA = Pattern.compile("[1-9][0-9]*\\.[0-9]+");
    private static final Pattern FIXED_SECRET = Pattern.compile(
            "(?i)AIOS-SUPER-SECRET-KEY|(?:sk|key)-[A-Za-z0-9_-]{16,}");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)(\\b(?:authorization\\s*:\\s*bearer|bearer)\\s+)[^\\s,;]+");
    private static final Pattern QUERY_SECRET = Pattern.compile(
            "(?i)([?&](?:token|secret|api[_-]?key|password)=)[^&\\s]+");
    private static final Pattern ASSIGNMENT_SECRET = Pattern.compile(
            "(?i)(\\b(?:token|secret|password|api[_-]?key)\\s*[:=]\\s*)[^\\s,;]+");

    private ApiV1Text() {
    }

    static String required(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    static String id(String value, String field) {
        String result = required(value, field, 128);
        if (!ID.matcher(result).matches()) throw new IllegalArgumentException(field + " is invalid");
        return result;
    }

    static String code(String value, String field) {
        String result = required(value, field, 80).toUpperCase(java.util.Locale.ROOT);
        if (!CODE.matcher(result).matches()) throw new IllegalArgumentException(field + " is invalid");
        return result;
    }

    static String schema(String value) {
        String result = required(value, "schemaVersion", 32);
        if (!SCHEMA.matcher(result).matches()) {
            throw new IllegalArgumentException("schemaVersion is invalid");
        }
        return result;
    }

    static String optional(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) return null;
        return required(value, field, maxLength);
    }

    static String redact(String value) {
        Objects.requireNonNull(value, "text must not be null");
        String result = FIXED_SECRET.matcher(value).replaceAll("[REDACTED]");
        result = BEARER.matcher(result).replaceAll("$1[REDACTED]");
        result = QUERY_SECRET.matcher(result).replaceAll("$1[REDACTED]");
        return ASSIGNMENT_SECRET.matcher(result).replaceAll("$1[REDACTED]");
    }
}
