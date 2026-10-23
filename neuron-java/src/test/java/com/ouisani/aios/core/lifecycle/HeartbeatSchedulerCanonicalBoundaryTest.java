package com.ouisani.aios.core.lifecycle;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary proof for the legacy scheduled AgentMailbox sender.
 *
 * <p>The scheduler does not own canonical Run/identity/delegation facts.  It
 * must therefore use an explicitly installed canonical dispatcher and never
 * construct or dispatch a bare MailMessage.</p>
 */
class HeartbeatSchedulerCanonicalBoundaryTest {

    private final HeartbeatScheduler scheduler = HeartbeatScheduler.instance();

    @AfterEach
    void restoreFailClosedBoundary() {
        scheduler.configureCanonicalDispatcher(null);
    }

    @Test
    void absentCanonicalContextIsDenied() {
        HeartbeatScheduler.CanonicalHeartbeatDispatcher.DeliveryResult result =
                scheduler.dispatchCanonicalHeartbeat(
                        "agent-heartbeat-boundary",
                        new HeartbeatScheduler.WakeupRequest(
                                "agent-heartbeat-boundary",
                                HeartbeatScheduler.WakeupReason.ON_DEMAND,
                                "test",
                                1L));

        assertFalse(result.accepted());
        assertEquals("HEARTBEAT_CANONICAL_CONTEXT_REQUIRED", result.reasonCode());
    }

    @Test
    void configuredDispatcherReceivesScopedRequestWithoutLegacyFallback() {
        AtomicReference<String> receivedAgent = new AtomicReference<>();
        AtomicReference<HeartbeatScheduler.WakeupRequest> receivedRequest = new AtomicReference<>();
        scheduler.configureCanonicalDispatcher((agentId, request) -> {
            receivedAgent.set(agentId);
            receivedRequest.set(request);
            return HeartbeatScheduler.CanonicalHeartbeatDispatcher.DeliveryResult.accepted(
                    "HEARTBEAT_CANONICAL_DELIVERED");
        });

        HeartbeatScheduler.WakeupRequest request = new HeartbeatScheduler.WakeupRequest(
                "agent-heartbeat-scoped", HeartbeatScheduler.WakeupReason.SCHEDULED,
                "periodic", 42L);
        HeartbeatScheduler.CanonicalHeartbeatDispatcher.DeliveryResult result =
                scheduler.dispatchCanonicalHeartbeat(request.agentId(), request);

        assertTrue(result.accepted());
        assertEquals(request.agentId(), receivedAgent.get());
        assertEquals(request, receivedRequest.get());
    }

    @Test
    void dispatcherReasonIsNormalizedBeforeItCanBecomeRuntimeError() {
        scheduler.configureCanonicalDispatcher((agentId, request) ->
                HeartbeatScheduler.CanonicalHeartbeatDispatcher.DeliveryResult.rejected(
                        "provider secret\nnot a reason code"));

        HeartbeatScheduler.CanonicalHeartbeatDispatcher.DeliveryResult result =
                scheduler.dispatchCanonicalHeartbeat(
                        "agent-heartbeat-safe",
                        new HeartbeatScheduler.WakeupRequest(
                                "agent-heartbeat-safe",
                                HeartbeatScheduler.WakeupReason.ON_DEMAND,
                                "test",
                                1L));

        assertFalse(result.accepted());
        assertEquals("HEARTBEAT_CANONICAL_DISPATCH_REJECTED", result.reasonCode());
    }

    @Test
    void sourceHasNoBareMailboxDispatchOrMailMessageConstruction() throws Exception {
        Path source = Path.of("src", "main", "java", "com", "ouisani", "aios",
                "core", "lifecycle", "HeartbeatScheduler.java");
        String text = Files.readString(source, StandardCharsets.UTF_8);

        assertFalse(text.contains("teamRegistry.dispatch("));
        assertFalse(text.contains("new com.ouisani.aios.core.team.MailMessage"));
        assertTrue(text.contains("dispatchCanonicalHeartbeat"));
    }
}
