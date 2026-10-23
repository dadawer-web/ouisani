package com.ouisani.aios.core.controlplane.domain.delegation;

import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * A resource boundary plus the explicit grants inside that boundary.  Scope
 * narrowing is set inclusion; no wildcard or implicit parent scope exists.
 */
public record DelegationResourceScope(ResourceSpaceRef resourceSpace, Set<String> grants) {

    public DelegationResourceScope {
        resourceSpace = Objects.requireNonNull(resourceSpace, "resource space must not be null");
        if (grants == null || grants.isEmpty()) {
            throw new IllegalArgumentException("delegation resource scope must contain a grant");
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String grant : grants) {
            if (grant == null || grant.isBlank()) {
                throw new IllegalArgumentException("delegation resource grant must not be blank");
            }
            normalized.add(grant.trim());
        }
        grants = Set.copyOf(normalized);
    }

    /** True only when this scope is no wider than the supplied parent scope. */
    public boolean isSubsetOf(DelegationResourceScope parent) {
        return parent != null
                && resourceSpace.equals(parent.resourceSpace)
                && parent.grants.containsAll(grants);
    }
}
