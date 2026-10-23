package com.ouisani.aios.sdk.v1.spi;

import com.ouisani.aios.sdk.v1.ActionResult;

import java.util.Objects;

/** Structured tool result. Large content belongs in a host artifact reference. */
public record ToolResult(ActionResult actionResult) {
    public ToolResult {
        actionResult = Objects.requireNonNull(actionResult, "tool result must not be null");
    }
}
