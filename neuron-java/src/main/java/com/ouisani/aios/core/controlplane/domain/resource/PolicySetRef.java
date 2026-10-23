package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Versioned reference to a policy set; the policy body is owned elsewhere. */
public record PolicySetRef(StableId policySetId, long version) {

    public PolicySetRef {
        policySetId = Objects.requireNonNull(policySetId, "policy set id must not be null");
        if (version < 1) throw new IllegalArgumentException("policy set version must be positive");
    }

    public PolicySetRef(String policySetId, long version) {
        this(new StableId(policySetId), version);
    }
}
