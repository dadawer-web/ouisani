package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Package-private validation helpers; it has no dependency on the application. */
final class SdkValidation {
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_.:-]{1,127}");
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-fA-F]{16,128}");

    private SdkValidation() {
    }

    static String text(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return value;
    }

    static String code(String value, String field) {
        String result = text(value, field).toUpperCase();
        if (!CODE.matcher(result).matches()) throw new IllegalArgumentException(field + " is invalid");
        return result;
    }

    static String digest(String value, String field) {
        String result = text(value, field);
        if (!DIGEST.matcher(result).matches()) throw new IllegalArgumentException(field + " is invalid");
        return result;
    }

    static <T> List<T> list(List<T> values, String field) {
        if (values == null) return List.of();
        List<T> copy = List.copyOf(values);
        copy.forEach(value -> Objects.requireNonNull(value, field + " must not contain null"));
        return copy;
    }

    static <T> Set<T> set(Set<T> values, String field) {
        if (values == null) return Set.of();
        Set<T> copy = Set.copyOf(values);
        copy.forEach(value -> Objects.requireNonNull(value, field + " must not contain null"));
        return copy;
    }

    static <K, V> Map<K, V> map(Map<K, V> values, String field) {
        if (values == null) return Map.of();
        Map<K, V> copy = Map.copyOf(values);
        copy.forEach((key, value) -> {
            Objects.requireNonNull(key, field + " key must not be null");
            Objects.requireNonNull(value, field + " value must not be null");
        });
        return copy;
    }

    static Map<String, String> safeTextMap(Map<String, String> values, String field) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : map(values, field).entrySet()) {
            String key = text(entry.getKey(), field + " key");
            String value = Objects.requireNonNull(entry.getValue(), field + " value must not be null");
            if (value.isBlank()) throw new IllegalArgumentException(field + " value must not be blank");
            result.put(key, sensitive(key) ? "[REDACTED]" : redact(value));
        }
        return Map.copyOf(result);
    }

    static String redact(String value) {
        return value.replaceAll("(?i)AIOS-SUPER-SECRET-KEY", "[REDACTED]")
                .replaceAll("(?i)Bearer\\s+[^\\s,;]+", "Bearer [REDACTED]")
                .replaceAll("(?i)([?&](?:token|secret|api[_-]?key|password)=)[^&\\s]+", "$1[REDACTED]");
    }

    static boolean sensitive(String key) {
        String lower = key.toLowerCase();
        return lower.contains("token") || lower.contains("secret") || lower.contains("password")
                || lower.contains("credential") || lower.contains("api_key") || lower.contains("apikey");
    }
}
