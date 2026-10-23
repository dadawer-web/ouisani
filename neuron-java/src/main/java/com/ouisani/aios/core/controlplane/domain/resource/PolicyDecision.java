package com.ouisani.aios.core.controlplane.domain.resource;

/** Policy outcome; DENY is the only safe default. */
public enum PolicyDecision {
    DENY,
    ALLOW
}
