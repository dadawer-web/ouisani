package com.ouisani.aios.sdk.v1.quickstart;

import com.ouisani.aios.sdk.v1.AgentInstance;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Budget;
import com.ouisani.aios.sdk.v1.ExecutionLease;
import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import com.ouisani.aios.sdk.v1.ResourceScope;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.StableId;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * Public Java SDK quickstart.  It is deterministic, offline, and deliberately
 * uses the reference Executor rather than a Neuron internal class.
 */
public final class QuickstartExecutor {
    private QuickstartExecutor() {
    }

    public static void main(String[] args) {
        ReferenceExecutor executor = ReferenceExecutor.text("java-quickstart-executor");
        StableId organization = new StableId("org-quickstart");
        StableId run = new StableId("run-quickstart");
        StableId executorId = new StableId("java-quickstart-executor");
        StableId profile = new StableId("profile-quickstart");
        StableId role = new StableId("role-text");
        Instant requestedAt = Instant.parse("2026-01-01T00:00:01Z");
        Instant validFrom = Instant.parse("2026-01-01T00:00:00Z");
        Instant validUntil = Instant.parse("2026-01-01T01:00:00Z");

        Assignment assignment = new Assignment(
                new StableId("assignment-quickstart"), organization, profile, role, executorId,
                0, validFrom, validUntil);
        ExecutionLease lease = new ExecutionLease(
                new StableId("lease-quickstart"), run, validFrom, validUntil,
                ExecutionLease.LeaseStatus.ACTIVE);
        RunnerContext context = new RunnerContext(
                new StableId("request-quickstart"), new StableId("key-quickstart"),
                organization, run, new StableId("node-text"), profile,
                new AgentInstance(new StableId("instance-quickstart"), organization, run, profile, executorId),
                executorId, assignment, lease, new Budget(60_000, 1, 1_048_576),
                new ResourceScope(new StableId("space-quickstart"), new StableId("policy-quickstart"),
                        1, Set.of("resource.read")),
                Map.of("text", "hello from the Java v1 quickstart"), requestedAt,
                new StableId("trace-quickstart"));

        var start = executor.start(context);
        AgentResult result = executor.execute(organization, run);
        System.out.println("protocol: 1.0");
        System.out.println("start: " + start.status());
        System.out.println("result: " + result.status());
        if (result.status() != RunState.SUCCEEDED || result.artifacts().isEmpty()) {
            throw new IllegalStateException("quickstart did not produce an Artifact");
        }
        System.out.println("artifact: " + result.artifacts().get(0).artifactId().value());
        System.out.println("network: not contacted");
    }
}
