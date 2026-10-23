package com.ouisani.aios.sdk.v1;

/** v1 run state shared by events, results and the runner lifecycle. */
public enum RunState {
    STARTING,
    RUNNING,
    CANCELLING,
    SUCCEEDED,
    CANCELLED,
    FAILED,
    REJECTED;

    public boolean terminal() {
        return this == SUCCEEDED || this == CANCELLED || this == FAILED || this == REJECTED;
    }
}
