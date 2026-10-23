package com.ouisani.aios.core.controlplane.domain.delegation;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** Redacted, stable evidence summary of the complete root-to-leaf chain. */
public record DelegationChainSummary(List<StableId> delegationIds,
                                     boolean valid,
                                     String reasonCode) {

    public DelegationChainSummary {
        delegationIds = List.copyOf(delegationIds == null ? List.of() : delegationIds);
        reasonCode = Objects.requireNonNull(reasonCode, "delegation reason code must not be null");
        if (reasonCode.isBlank() || !reasonCode.matches("[A-Z0-9_:-]+")) {
            throw new IllegalArgumentException("delegation reason code must be stable");
        }
    }

    public String compact() {
        return delegationIds.stream().map(StableId::value).collect(Collectors.joining(">"));
    }

    public static DelegationChainSummary valid(List<StableId> ids) {
        return new DelegationChainSummary(ids, true, "DELEGATION_CHAIN_VALID");
    }

    public static DelegationChainSummary denied(List<StableId> ids, String reasonCode) {
        return new DelegationChainSummary(ids, false, reasonCode);
    }
}
