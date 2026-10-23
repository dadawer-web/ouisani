package com.ouisani.aios.sdk.v1;

/** Stable status vocabulary for idempotent adapter operations. */
public enum OperationStatus {
    ACCEPTED,
    CONFIRMED,
    ALREADY_DONE,
    REJECTED,
    CONFLICT,
    NOT_FOUND
}
