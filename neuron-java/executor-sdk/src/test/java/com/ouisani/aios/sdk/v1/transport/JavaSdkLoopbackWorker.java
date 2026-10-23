package com.ouisani.aios.sdk.v1.transport;

import com.ouisani.aios.sdk.v1.AgentInstance;
import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Budget;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutionLease;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import com.ouisani.aios.sdk.v1.ResourceScope;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.SecretRef;
import com.ouisani.aios.sdk.v1.StableId;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Independent Java process used only by the loopback transport conformance test. */
public final class JavaSdkLoopbackWorker {
    private JavaSdkLoopbackWorker() {
    }

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("usage: JavaSdkLoopbackWorker <base-url>");
        String baseUrl = args[0];
        HttpTransport transport = new HttpTransport(baseUrl,
                new SecretRef("loopback-session"),
                ignored -> System.getenv("NEURON_LOOPBACK_SECRET"));
        try (HttpExecutorClient client = new HttpExecutorClient(transport)) {
            ReferenceExecutor reference = ReferenceExecutor.text("java-loopback");
            ExecutorDescriptor descriptor = reference.describe();
            client.describe(descriptor);
            client.register(descriptor);
            client.health(reference.health(Instant.now()));
            boolean checkpointUnsupported = false;
            try {
                client.checkpoint(Map.of());
            } catch (HttpTransportException error) {
                checkpointUnsupported = "UNSUPPORTED_CAPABILITY".equals(error.code());
            }
            if (!checkpointUnsupported) throw new IllegalStateException("checkpoint must be capability-gated");

            Instant now = workerTime();
            RunnerContext success = context("run-java-success", descriptor.executorId(), now, false);
            WireResponse firstStart = client.start(success);
            WireResponse replayedStart = client.start(success);
            HttpExecutorClient.EventsPage firstEvents = client.events(success.organizationId(), success.executorId(),
                    success.runId(), EventCursor.initial());
            HttpExecutorClient.EventsPage replayedEvents = client.events(success.organizationId(), success.executorId(),
                    success.runId(), firstEvents.nextCursor());
            WireResponse successResult = client.result(success.organizationId(), success.executorId(), success.runId());

            RunnerContext cancelContext = context("run-java-cancel", descriptor.executorId(), now, true);
            client.start(cancelContext);
            Cancellation cancellation = new Cancellation(
                    new StableId("request-cancel-java"),
                    new StableId("cancel-key-java"),
                    cancelContext.organizationId(),
                    cancelContext.executorId(),
                    cancelContext.runId(),
                    "operator_requested",
                    now,
                    new StableId("trace-cancel-java"));
            WireResponse cancel = client.cancel(cancellation);
            WireResponse cancelReplay = client.cancel(cancellation);
            HttpExecutorClient.EventsPage cancelEvents = client.events(cancelContext.organizationId(),
                    cancelContext.executorId(), cancelContext.runId(), EventCursor.initial());
            WireResponse cancelResult = client.result(cancelContext.organizationId(), cancelContext.executorId(),
                    cancelContext.runId());

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("executor", "java-loopback");
            summary.put("described", true);
            summary.put("registered", true);
            summary.put("health", "AVAILABLE");
            summary.put("checkpointUnsupported", checkpointUnsupported);
            summary.put("startReplayStable", firstStart.payload().equals(replayedStart.payload()));
            summary.put("successEvents", firstEvents.events().size());
            summary.put("replayEvents", replayedEvents.events().size());
            summary.put("result", successResult.payload().get("status"));
            summary.put("cancel", cancel.payload().get("status"));
            summary.put("cancelReplayStable", cancel.payload().equals(cancelReplay.payload()));
            summary.put("cancelEvents", cancelEvents.events().size());
            summary.put("cancelResult", cancelResult.payload().get("status"));
            System.out.println(JsonCodec.write(summary));
        }
    }

    private static RunnerContext context(String runId, StableId executorId, Instant now, boolean cancelMode) {
        StableId organizationId = new StableId("org-loopback");
        StableId profileId = new StableId("profile-java");
        StableId roleId = new StableId("role-text");
        StableId assignmentId = new StableId("assignment-java-" + (cancelMode ? "cancel" : "success"));
        StableId leaseId = new StableId("lease-java-" + (cancelMode ? "cancel" : "success"));
        Assignment assignment = new Assignment(assignmentId, organizationId, profileId, roleId, executorId, 1,
                now.minusSeconds(60), now.plusSeconds(600));
        ExecutionLease lease = new ExecutionLease(leaseId, new StableId(runId), now.minusSeconds(30),
                now.plusSeconds(600), ExecutionLease.LeaseStatus.ACTIVE);
        AgentInstance instance = new AgentInstance(
                new StableId("instance-java-" + (cancelMode ? "cancel" : "success")),
                organizationId, new StableId(runId), profileId, executorId);
        return new RunnerContext(
                new StableId("request-start-java-" + (cancelMode ? "cancel" : "success")),
                new StableId("start-key-java-" + (cancelMode ? "cancel" : "success")),
                organizationId,
                new StableId(runId),
                new StableId("node-java"),
                profileId,
                instance,
                executorId,
                assignment,
                lease,
                new Budget(30_000, 2, 1_048_576),
                new ResourceScope(new StableId("space-loopback"), new StableId("policy-loopback"), 1,
                        java.util.Set.of("resource.read")),
                Map.of("text", cancelMode ? "cancel me" : "hello"),
                now,
                new StableId("trace-start-java-" + (cancelMode ? "cancel" : "success")));
    }

    private static Instant workerTime() {
        String supplied = System.getenv("NEURON_LOOPBACK_REQUESTED_AT");
        return supplied == null || supplied.isBlank() ? Instant.now() : Instant.parse(supplied);
    }
}
