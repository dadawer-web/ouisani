package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapterConformanceTestBase;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.tool.QueryEngine;
import com.ouisani.aios.core.tool.QueryEngineEventListener;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BuiltinQueryAgentAdapterConformanceTest extends AgentAdapterConformanceTestBase {

    private static final StableId EXECUTOR = new StableId("executor-conformance-builtin");
    private static final StableId ORG = new StableId("org-conformance");
    private static final StableId PROFILE = new StableId("profile-conformance");
    private static final StableId RUN = new StableId("run-conformance-builtin");
    private static final StableId CAPABILITY = new StableId("cap-conformance");
    private static final String SENSITIVE = "conformance-secret";

    @Override
    protected Fixture fixture(boolean blocking) {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                EXECUTOR,
                (request, tools, governed, listener, directory) ->
                        new ConformanceQueryEngine(request.runId(), listener, blocking),
                List.of(tool()), List.of(capability()),
                new GovernedToolExecutor(ActionGate.instance()), GovernanceLevel.GOVERNED, true,
                scope -> "C:\\tmp", 2, 64, 60_000, workers, true);
        AgentAdapter.StartRequest request = request(
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2030-01-01T00:00:00Z"),
                "start-conformance-builtin");
        AgentAdapter.StartRequest expired = request(
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2025-12-31T23:59:59.500Z"), "start-expired-builtin");
        return new Fixture("BuiltinQueryAgentAdapter", adapter, request, expired, SENSITIVE,
                false, adapter::close);
    }

    private static AgentAdapter.StartRequest request(Instant requestedAt, Instant leaseExpiry,
                                                       String key) {
        StableId assignmentId = new StableId("assignment-conformance-builtin");
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, ORG, PROFILE,
                EXECUTOR, 1, requestedAt.minusSeconds(1), Instant.parse("2030-01-01T00:00:00Z"));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-conformance-builtin"),
                assignmentId, RUN, requestedAt.minusSeconds(1), leaseExpiry, null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-conformance-builtin"),
                RUN, PROFILE, new StableId("role-conformance"), EXECUTOR);
        return new AgentAdapter.StartRequest(new StableId(key), RUN, assignment, lease, instance,
                new AgentAdapter.Budget(30_000, 20, 1_000_000),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef("space-conformance"),
                        new PolicySetRef("policy-conformance", 1), Set.of("inspect")),
                Map.of("prompt", "conformance prompt"), requestedAt);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "conformance-tool", SchemaVersion.V1_0,
                Set.of("conformance-tool"), GovernanceLevel.GOVERNED);
    }

    private static Tool<ToolInput> tool() {
        return new Tool<>() {
            @Override public String name() { return "conformance-tool"; }
            @Override public String description() { return "offline conformance fixture"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input,
                                              com.ouisani.aios.core.tool.ToolContext context) {
                return ToolOutput.ok("conformance-tool-result");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private static final class ConformanceQueryEngine extends QueryEngine {
        private final StableId runId;
        private final QueryEngineEventListener listener;
        private final boolean blocking;
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean interrupted;

        private ConformanceQueryEngine(StableId runId, QueryEngineEventListener listener,
                                       boolean blocking) {
            super(null, "conformance-agent", "C:\\tmp", List.of(),
                    new GovernedToolExecutor(ActionGate.instance()), listener,
                    () -> runId.value());
            this.runId = runId;
            this.listener = listener;
            this.blocking = blocking;
        }

        @Override
        public String query(String prompt) {
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.started(
                    runId.value(), prompt.length()));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.actionRequested(
                    runId.value(), "conformance-tool", "sha256:conformance", true));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.progress(runId.value(), 1));
            if (blocking) {
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            }
            if (interrupted) {
                listener.onEvent(QueryEngineEventListener.QueryEngineEvent.cancelled(runId.value()));
                return "cancelled";
            }
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.result(
                    runId.value(), "conformance-tool", "sha256:conformance", true));
            return "conformance-result";
        }

        @Override
        public void requestInterrupt() {
            interrupted = true;
            release.countDown();
        }

        @Override
        public boolean isInterruptRequested() {
            return interrupted;
        }
    }
}
