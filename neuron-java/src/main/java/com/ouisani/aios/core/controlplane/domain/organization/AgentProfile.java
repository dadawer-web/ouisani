package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Long-lived logical Agent member; deliberately contains no Executor binding. */
public record AgentProfile(
        StableId agentProfileId,
        StableId organizationId,
        StableId roleId,
        String displayName,
        String instructions,
        String memoryScope,
        boolean active
) {

    public AgentProfile {
        agentProfileId = Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        roleId = Objects.requireNonNull(roleId, "role id must not be null");
        displayName = requireText(displayName, "agent profile display name");
        instructions = instructions == null ? "" : instructions;
        memoryScope = requireText(memoryScope, "memory scope");
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
