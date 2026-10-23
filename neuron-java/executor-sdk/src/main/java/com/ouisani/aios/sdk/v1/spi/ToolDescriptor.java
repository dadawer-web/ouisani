package com.ouisani.aios.sdk.v1.spi;

import com.ouisani.aios.sdk.v1.CapabilityDescriptor;
import com.ouisani.aios.sdk.v1.StableId;

import java.util.Objects;

/** Public description of a tool capability; it grants no execution authority by itself. */
public record ToolDescriptor(StableId toolId, CapabilityDescriptor capability) {
    public ToolDescriptor {
        toolId = Objects.requireNonNull(toolId, "tool id must not be null");
        capability = Objects.requireNonNull(capability, "tool capability must not be null");
    }
}
