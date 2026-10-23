package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Explicit handoff contract; the receiver cannot infer authority from prose. */
public record TaskHandoffPayload(String acceptance,
                                 List<StableId> inputRefs,
                                 Set<String> allowedCapabilities,
                                 DelegationResourceScope resourceScope,
                                 Instant expiresAt,
                                 String taskDescription) implements AgentMessagePayload {

    public static final String TYPE = "task_handoff.v1";

    /** Source-compatible constructor for handoffs that are not team tasks. */
    public TaskHandoffPayload(String acceptance,
                               List<StableId> inputRefs,
                               Set<String> allowedCapabilities,
                               DelegationResourceScope resourceScope,
                               Instant expiresAt) {
        this(acceptance, inputRefs, allowedCapabilities, resourceScope, expiresAt, "");
    }

    public TaskHandoffPayload {
        acceptance = safeText(acceptance, "handoff acceptance", 2000);
        inputRefs = refs(inputRefs);
        allowedCapabilities = capabilities(allowedCapabilities);
        resourceScope = Objects.requireNonNull(resourceScope,
                "handoff resource scope must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "handoff expiry must not be null");
        if (expiresAt.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("handoff expiry must not be before epoch");
        }
        taskDescription = optionalText(taskDescription, "task description", 2000);
    }

    @Override
    public String payloadType() {
        return TYPE;
    }

    private static List<StableId> refs(List<StableId> values) {
        if (values == null || values.isEmpty()) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value,
                "handoff input reference must not be null"));
        return List.copyOf(unique);
    }

    private static Set<String> capabilities(Set<String> values) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("handoff capability set must not be empty");
        }
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException("handoff capability is invalid");
            }
            copy.add(value);
        }
        return Set.copyOf(copy);
    }

    static String safeText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return EvidenceSanitizer.redact(result);
    }

    private static String optionalText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) return "";
        return safeText(value, field, maxLength);
    }
}
