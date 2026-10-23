package com.ouisani.aios.core.controlplane.domain.approval;

/** Persistent approval state machine. */
public enum ApprovalStatus {
    WAITING,
    ALLOWED_ONCE,
    DENIED,
    EXPIRED,
    CONSUMED,
    /** Stored as a denied row plus revocation metadata for v8 SQLite compatibility. */
    REVOKED
}
