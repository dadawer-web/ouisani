package com.ouisani.aios.core.controlplane.event;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Stable, string-valued event payloads; no Throwable or internal object graph. */
public sealed interface EventPayload permits EventPayload.Data, EventPayload.Error {

    String kind();

    Map<String, String> fields();

    record Data(String kind, Map<String, String> fields) implements EventPayload {
        public Data {
            kind = requireText(kind, "payload kind");
            fields = immutableFields(fields);
        }
    }

    record Error(String code, String message, boolean retryable,
                 Map<String, String> details) implements EventPayload {
        public Error {
            code = requireText(code, "error code");
            message = requireText(message, "error message");
            details = immutableFields(details);
        }

        @Override
        public String kind() {
            return "ERROR";
        }

        @Override
        public Map<String, String> fields() {
            Map<String, String> fields = new LinkedHashMap<>(details);
            fields.put("code", code);
            fields.put("message", message);
            fields.put("retryable", Boolean.toString(retryable));
            return Map.copyOf(fields);
        }
    }

    private static Map<String, String> immutableFields(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            String safeKey = requireText(key, "payload field name");
            copy.put(safeKey, Objects.requireNonNull(value,
                    "payload field value must not be null"));
        });
        return Map.copyOf(copy);
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
