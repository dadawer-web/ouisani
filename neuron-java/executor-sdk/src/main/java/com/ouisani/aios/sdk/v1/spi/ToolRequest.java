package com.ouisani.aios.sdk.v1.spi;

import com.ouisani.aios.sdk.v1.ActionRequest;
import com.ouisani.aios.sdk.v1.RunnerContext;

import java.util.Objects;

/** Governed tool request passed by the host after it has performed policy checks. */
public record ToolRequest(ActionRequest action, RunnerContext context) {
    public ToolRequest {
        action = Objects.requireNonNull(action, "tool action must not be null");
        context = Objects.requireNonNull(context, "tool context must not be null");
    }
}
