package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/** Shared local-only fixtures for the Java SDK contract tests. */
final class SdkTestFixtures {
    static final Instant NOW = Instant.parse("2026-08-29T12:00:00Z");
    static final StableId ORG = new StableId("org-test");
    static final StableId RUN = new StableId("run-test");
    static final StableId EXECUTOR = new StableId("executor-test");
    static final StableId PROFILE = new StableId("profile-test");
    static final StableId ROLE = new StableId("role-test");
    static final StableId NODE = new StableId("node-test");
    static final StableId TRACE = new StableId("trace-test");
    static final String DIGEST = "sha256:0123456789abcdef0123456789abcdef";

    private SdkTestFixtures() {
    }

    static RunnerContext context(StableId executorId, StableId runId, Instant requestedAt,
                                 ExecutionLease lease, Map<String, String> inputs) {
        Assignment assignment = new Assignment(new StableId("assignment-" + runId.value()), ORG, PROFILE,
                ROLE, executorId, 0, NOW.minusSeconds(30), NOW.plusSeconds(600));
        AgentInstance instance = new AgentInstance(new StableId("instance-" + runId.value()), ORG, runId,
                PROFILE, executorId);
        return new RunnerContext(
                new StableId("request-" + runId.value()),
                new StableId("start-key-" + runId.value()),
                ORG,
                runId,
                NODE,
                PROFILE,
                instance,
                executorId,
                assignment,
                lease,
                new Budget(120_000, 4, 1_048_576),
                new ResourceScope(new StableId("space-test"), new StableId("policy-test"), 1,
                        Set.of("read")),
                inputs,
                requestedAt,
                TRACE);
    }

    static ExecutionLease activeLease(StableId runId) {
        return new ExecutionLease(new StableId("lease-" + runId.value()), runId,
                NOW.minusSeconds(10), NOW.plusSeconds(300), ExecutionLease.LeaseStatus.ACTIVE);
    }

    static Cancellation cancellation(StableId runId, String suffix) {
        return new Cancellation(new StableId("cancel-request-" + suffix),
                new StableId("cancel-key-" + suffix), ORG, EXECUTOR, runId,
                "operator requested cancellation", NOW, TRACE);
    }
}
