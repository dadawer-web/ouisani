package com.ouisani.aios.core.controlplane.api.v1;

import java.util.List;

/** Stable page shape for list and event endpoints. */
public record ApiPage<T>(List<T> items, String nextCursor, boolean hasMore) {
    public ApiPage {
        items = List.copyOf(items == null ? List.of() : items);
        nextCursor = ApiV1Text.optional(nextCursor, "nextCursor", 512);
        if (hasMore && nextCursor == null) {
            throw new IllegalArgumentException("hasMore pages must provide nextCursor");
        }
        if (!hasMore && nextCursor != null) {
            throw new IllegalArgumentException("final page must not provide nextCursor");
        }
    }

    public static <T> ApiPage<T> complete(List<T> items) {
        return new ApiPage<>(items, null, false);
    }
}
