package com.ouisani.aios.core.action;

import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.McpStdioTransport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The MCP stdio Process leaf must not be reachable from a raw command list.
 * The positive path is still offline: a recording process starter stands in
 * for the host process while the canonical context is checked end-to-end.
 */
class McpStdioTransportCanonicalBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-09-02T02:30:00Z");
    private static final List<String> COMMAND = List.of("mcp-server", "--stdio");
    private static final StableId ORG = new StableId("org-mcp-stdio");
    private static final StableId RUN = new StableId("run-mcp-stdio");
    private static final StableId NODE = new StableId("node-mcp-stdio");
    private static final StableId PROFILE = new StableId("profile-mcp-stdio");
    private static final StableId INSTANCE = new StableId("instance-mcp-stdio");
    private static final StableId EXECUTOR = new StableId("executor-mcp-stdio");
    private static final StableId ROUTE = new StableId("route-mcp-stdio");
    private static final StableId ASSIGNMENT = new StableId("assignment-mcp-stdio");
    private static final StableId POLICY_LEASE = new StableId("policy-lease-mcp-stdio");
    private static final StableId POLICY = new StableId("policy-mcp-stdio");
    private static final StableId DELEGATION = new StableId("delegation-mcp-stdio");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-mcp-stdio");
    private static final StableId ACTION = new StableId("action-mcp-stdio");
    private static final StableId RESULT = new StableId("result-mcp-stdio");

    @Test
    void legacyCommandStartFailsBeforeTheProcessStarter() {
        AtomicInteger starts = new AtomicInteger();
        McpStdioTransport transport = new McpStdioTransport(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });

        IOException failure = assertThrows(IOException.class,
                () -> transport.start(List.of("secret-mcp-server"), line -> { }));

        assertEquals("MCP_STDIO_GOVERNANCE_CONTEXT_REQUIRED", failure.getMessage());
        assertEquals(0, starts.get());
    }

    @Test
    void missingCanonicalBoundaryFailsClosedBeforeTheProcessStarter() {
        AtomicInteger starts = new AtomicInteger();
        McpStdioTransport transport = new McpStdioTransport(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });

        McpStdioTransport.StartResult result = transport.startGoverned(
                COMMAND, line -> { }, context(ActionEnvelopeForCommand()));

        assertFalse(result.accepted());
        assertEquals("MCP_STDIO_CANONICAL_BOUNDARY_UNAVAILABLE", result.reasonCode());
        assertEquals(0, starts.get());
    }

    @Test
    void canonicalContextReachesOneFixedProcessStarterAndEvidenceBoundary() {
        AtomicInteger starts = new AtomicInteger();
        AtomicReference<List<String>> startedCommand = new AtomicReference<>();
        RecordingBoundary boundary = new RecordingBoundary();
        McpStdioTransport transport = new McpStdioTransport(command -> {
            starts.incrementAndGet();
            startedCommand.set(command);
            return fakeProcess();
        });
        transport.configureCanonicalBoundary(boundary);
        ActionEnvelope action = ActionEnvelopeForCommand();

        McpStdioTransport.StartResult result = transport.startGoverned(
                COMMAND, line -> { }, context(action));

        assertTrue(result.accepted(), result.reasonCode());
        assertFalse(result.replayed());
        assertEquals(1, starts.get());
        assertEquals(COMMAND, startedCommand.get());
        assertEquals(action.actionId(), boundary.context.get().action().actionId());
        assertEquals(action.delegationId(), boundary.context.get().evidenceContext()
                .action().delegationId().value());
        assertEquals(1, boundary.claims.get());
        assertEquals(1, boundary.started.get());
        transport.close();
    }

    @Test
    void changedCommandDigestAndASecondClaimCannotStartAnotherProcess() {
        AtomicInteger starts = new AtomicInteger();
        RecordingBoundary boundary = new RecordingBoundary();
        McpStdioTransport transport = new McpStdioTransport(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });
        transport.configureCanonicalBoundary(boundary);
        ActionEnvelope action = ActionEnvelopeForCommand();

        assertTrue(transport.startGoverned(COMMAND, line -> { }, context(action)).accepted());
        McpStdioTransport.StartResult changed = transport.startGoverned(
                List.of("mcp-server", "--different"), line -> { },
                context(ActionEnvelopeForCommand()));
        assertFalse(changed.accepted());
        assertEquals("MCP_STDIO_COMMAND_DIGEST_MISMATCH", changed.reasonCode());

        boundary.replayAfterFirst = true;
        McpStdioTransport.StartResult replay = transport.startGoverned(
                COMMAND, line -> { }, context(ActionEnvelopeForCommand()));
        assertTrue(replay.accepted());
        assertTrue(replay.replayed());
        assertEquals(1, starts.get(), "a replayed stdio action must not start another process");
        transport.close();
    }

    private static ActionEnvelope ActionEnvelopeForCommand() {
        return ActionEnvelope.forTool(
                ORG.value(), "workflow-mcp-stdio", RUN.value(), "trace-mcp-stdio",
                INSTANCE.value(), "parent-mcp-stdio", DELEGATION.value(), NODE.value(), 1,
                McpStdioTransport.PROCESS_TOOL_NAME, "execute",
                "mcp-stdio://stdio-server", McpStdioTransport.commandParameters(COMMAND),
                ACTION.value(), "idempotency-mcp-stdio", EXECUTOR.value(),
                POLICY_DECISION.value(), null);
    }

    private static McpStdioTransport.CanonicalProcessStartContext context(ActionEnvelope action) {
        AdapterExecutionEvidenceRepository.RouteFact route = new AdapterExecutionEvidenceRepository.RouteFact(
                ROUTE, ORG, RUN, NODE, PROFILE, INSTANCE, EXECUTOR, ASSIGNMENT, POLICY_LEASE,
                POLICY, 1, new StableId("resource-mcp-stdio"), "rules-v1", "trace-mcp-stdio", NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        ACTION, ORG, RUN, NODE, ROUTE, DELEGATION, POLICY_DECISION, null,
                        INSTANCE, "mcp.process.start", "start", action.actionDigest(),
                        "stdio command fingerprint", NOW);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidence =
                new GovernedMcpHttpTransport.McpExecutionEvidenceContext(route, actionFact, RESULT);
        return new McpStdioTransport.CanonicalProcessStartContext(
                action, GovernedExecutionToken.issue(action), "stdio-server", "event-mcp-stdio",
                McpStdioTransport.commandDigest(COMMAND), evidence);
    }

    private static Process fakeProcess() {
        return new Process() {
            private final InputStream input = new ByteArrayInputStream(new byte[0]);
            private final OutputStream output = new ByteArrayOutputStream();
            private boolean alive = true;

            @Override public OutputStream getOutputStream() { return output; }
            @Override public InputStream getInputStream() { return input; }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { alive = false; return 0; }
            @Override public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) {
                alive = false;
                return true;
            }
            @Override public int exitValue() { return alive ? 0 : 0; }
            @Override public void destroy() { alive = false; }
            @Override public Process destroyForcibly() { alive = false; return this; }
            @Override public boolean isAlive() { return alive; }
        };
    }

    private static final class RecordingBoundary
            implements McpStdioTransport.CanonicalProcessStartBoundary {
        private final AtomicInteger claims = new AtomicInteger();
        private final AtomicInteger started = new AtomicInteger();
        private final AtomicReference<McpStdioTransport.CanonicalProcessStartContext> context =
                new AtomicReference<>();
        private boolean replayAfterFirst;

        @Override
        public StartClaim claim(McpStdioTransport.CanonicalProcessStartContext context,
                                List<String> command) {
            this.context.set(context);
            return claims.incrementAndGet() > 1 && replayAfterFirst
                    ? StartClaim.replayed(this) : StartClaim.accepted(this);
        }

        @Override
        public void started(StartClaim claim,
                            McpStdioTransport.CanonicalProcessStartContext context) {
            started.incrementAndGet();
        }

        @Override
        public void failed(StartClaim claim,
                           McpStdioTransport.CanonicalProcessStartContext context,
                           String reasonCode) {
        }
    }
}
