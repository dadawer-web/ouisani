package com.ouisani.aios.core.controlplane.domain.delegation;

/** Persisted lifecycle of a least-privilege delegation lease. */
public enum DelegationLeaseStatus {
    ACTIVE,
    REVOKED,
    EXPIRED
}
