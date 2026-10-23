package com.ouisani.aios.core.controlplane.domain.resource;

/** Pure policy result; REQUIRE_APPROVAL is distinct from ALLOW and DENY. */
public enum PolicyEvaluationOutcome {
    DENY,
    ALLOW,
    REQUIRE_APPROVAL
}
