package com.ouisani.aios.sdk.v1.transport;

import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StableId;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable v1 response envelope decoded without exposing internal DTOs. */
public record WireResponse(
        SchemaVersion schemaVersion,
        String messageType,
        StableId requestId,
        StableId traceId,
        Map<String, Object> payload
) {
    public WireResponse {
        schemaVersion = Objects.requireNonNull(schemaVersion, "response schema version must not be null");
        if (!schemaVersion.isV1()) throw new IllegalArgumentException("response schema version is not supported");
        messageType = text(messageType, "response message type");
        requestId = Objects.requireNonNull(requestId, "response request id must not be null");
        traceId = Objects.requireNonNull(traceId, "response trace id must not be null");
        payload = freezeObject(payload);
    }

    /** Decode the stable top-level shape and require request/trace correlation fields in payload. */
    public static WireResponse fromWire(Map<String, Object> wire, String expectedMessageType) {
        Objects.requireNonNull(wire, "response must not be null");
        String version = text(wire.get("schemaVersion"), "schemaVersion");
        SchemaVersion schemaVersion;
        try {
            schemaVersion = SchemaVersion.parse(version);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("response schema version is invalid", error);
        }
        if (!schemaVersion.isV1()) throw new IllegalArgumentException("response schema version is not supported");
        String messageType = text(wire.get("messageType"), "messageType");
        if (expectedMessageType != null && !expectedMessageType.equals(messageType)) {
            throw new IllegalArgumentException("response message type does not match request");
        }
        Object rawPayload = wire.get("payload");
        if (!(rawPayload instanceof Map<?, ?>)) throw new IllegalArgumentException("response payload must be an object");
        Map<String, Object> payload = stringMap(rawPayload, "response payload");
        StableId requestId = id(payload.get("requestId"), "requestId");
        StableId traceId = id(payload.get("traceId"), "traceId");
        return new WireResponse(schemaVersion, messageType, requestId, traceId, payload);
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", schemaVersion.wireValue());
        result.put("messageType", messageType);
        result.put("payload", payload);
        return Map.copyOf(result);
    }

    private static String text(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank() || !text.equals(text.trim())) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return text;
    }

    private static StableId id(Object value, String field) {
        if (!(value instanceof String text)) throw new IllegalArgumentException(field + " is missing");
        try {
            return new StableId(text);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(field + " is invalid", error);
        }
    }

    private static Map<String, Object> stringMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException(field + " must be an object");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException(field + " has a non-string key");
            result.put(key, entry.getValue());
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static <T> T freezeObject(T value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("JSON object key must be a string");
                copy.put(key, freezeObject(entry.getValue()));
            }
            return (T) Map.copyOf(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            for (Object item : list) copy.add(freezeObject(item));
            return (T) List.copyOf(copy);
        }
        return value;
    }
}
