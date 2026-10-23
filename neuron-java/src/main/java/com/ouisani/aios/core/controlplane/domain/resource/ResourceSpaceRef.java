package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Stable reference to a governed data/tool/execution resource boundary. */
public record ResourceSpaceRef(StableId resourceSpaceId) {

    public ResourceSpaceRef {
        resourceSpaceId = Objects.requireNonNull(
                resourceSpaceId, "resource space id must not be null");
    }

    public ResourceSpaceRef(String resourceSpaceId) {
        this(new StableId(resourceSpaceId));
    }
}
