package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Cursor for ordered, replayable adapter events. */
public record EventCursor(long sequence, String token) {
    public EventCursor {
        if (sequence < 0) throw new IllegalArgumentException("cursor sequence must not be negative");
        token = token == null ? "" : SdkValidation.redact(token);
        if (token.length() > 512) throw new IllegalArgumentException("cursor token is too long");
    }

    public static EventCursor initial() {
        return new EventCursor(0, "");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sequence", sequence);
        result.put("token", token);
        return Map.copyOf(result);
    }
}
