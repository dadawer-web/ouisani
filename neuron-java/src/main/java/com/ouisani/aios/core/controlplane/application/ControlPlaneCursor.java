package com.ouisani.aios.core.controlplane.application;

import java.util.List;
import java.util.Objects;

/**
 * Application-side cursor paging for deterministic local control-plane reads.
 * The HTTP layer passes the cursor through without treating it as a page
 * number; only this application utility understands the versioned token.
 */
public final class ControlPlaneCursor {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 100;

    private ControlPlaneCursor() {
    }

    public static <T> Page<T> page(List<T> values, String cursor, int requestedLimit) {
        Objects.requireNonNull(values, "cursor values must not be null");
        int limit = requestedLimit <= 0 ? DEFAULT_LIMIT : requestedLimit;
        if (limit > MAX_LIMIT) throw new IllegalArgumentException("limit exceeds maximum");
        int offset = decodeOffset(cursor);
        if (offset > values.size()) throw new IllegalArgumentException("cursor is outside result set");
        int end = Math.min(values.size(), offset + limit);
        boolean hasMore = end < values.size();
        String next = hasMore ? "v1:" + end : null;
        return new Page<>(values.subList(offset, end), next, hasMore);
    }

    private static int decodeOffset(String cursor) {
        if (cursor == null || cursor.isBlank() || "0".equals(cursor)) return 0;
        if (!cursor.startsWith("v1:")) throw new IllegalArgumentException("cursor version is unsupported");
        try {
            int value = Integer.parseInt(cursor.substring(3));
            if (value < 0) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("cursor is invalid", failure);
        }
    }

    public record Page<T>(List<T> items, String nextCursor, boolean hasMore) {
        public Page {
            items = List.copyOf(items == null ? List.of() : items);
            if (hasMore && nextCursor == null) throw new IllegalArgumentException(
                    "a non-final cursor page needs a next cursor");
            if (!hasMore && nextCursor != null) throw new IllegalArgumentException(
                    "a final cursor page must not have a next cursor");
        }
    }
}
