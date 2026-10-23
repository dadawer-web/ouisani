package com.ouisani.aios.core.team;

import com.ouisani.aios.core.ProcessPriority;
import com.ouisani.aios.user.sdk.AbstractAgent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exact boundary proof for TeamRegistry's former unscoped mailbox routes. */
class TeamRegistryDispatchCanonicalBoundaryTest {

    @Test
    void legacyDispatchAndBroadcastDenyBeforeMailboxMutation() {
        String sourceId = "registry-dispatch-source-" + System.nanoTime();
        String targetId = "registry-dispatch-target-" + System.nanoTime();
        AbstractAgent target = agent(targetId);
        TeamRegistry registry = TeamRegistry.getInstance();
        registry.register(target);
        try {
            MailMessage message = new MailMessage(sourceId, targetId,
                    MailMessage.MessageType.STATUS_UPDATE, "legacy");

            IllegalStateException dispatchFailure = assertThrows(IllegalStateException.class,
                    () -> registry.dispatch(message));
            IllegalStateException broadcastFailure = assertThrows(IllegalStateException.class,
                    () -> registry.broadcast(MailMessage.MessageType.STATUS_UPDATE,
                            "legacy", sourceId));

            assertEquals("TEAM_DISPATCH_CANONICAL_CONTEXT_REQUIRED", dispatchFailure.getMessage());
            assertEquals("TEAM_BROADCAST_CANONICAL_CONTEXT_REQUIRED", broadcastFailure.getMessage());
            assertNull(target.getMailbox().checkNext(),
                    "unscoped registry calls must not mutate a mailbox");
            assertTrue(registry.isOnline(targetId));
        } finally {
            registry.retireAfterCanonicalTermination(targetId);
        }
    }

    @Test
    void canonicalProjectionRetainsContextForOfflineDelivery() {
        String sourceId = "registry-canonical-source-" + System.nanoTime();
        String targetId = "registry-canonical-offline-" + System.nanoTime();
        TeamRegistry registry = TeamRegistry.getInstance();
        int pendingBefore = registry.getPendingMessageCount();
        MailMessage message = new MailMessage(sourceId, targetId,
                MailMessage.MessageType.STATUS_UPDATE, "canonical-payload");
        TeamRegistry.CanonicalProjection projection = new TeamRegistry.CanonicalProjection(
                "message-" + System.nanoTime(), "org-team-registry", "run-team-registry",
                sourceId, 7);

        assertTrue(registry.dispatchAfterCanonicalProjection(message, projection));
        assertEquals(pendingBefore + 1, registry.getPendingMessageCount());
        assertFalse(registry.isOnline(targetId));

        AbstractAgent target = agent(targetId);
        registry.register(target);
        try {
            MailMessage delivered = target.getMailbox().checkNext();
            assertEquals(message, delivered);
            assertEquals(pendingBefore, registry.getPendingMessageCount());
        } finally {
            registry.retireAfterCanonicalTermination(targetId);
        }
    }

    @Test
    void canonicalProjectionRejectsMismatchedSourceWithoutQueueing() {
        String sourceId = "registry-canonical-source-mismatch-" + System.nanoTime();
        String targetId = "registry-canonical-target-mismatch-" + System.nanoTime();
        TeamRegistry registry = TeamRegistry.getInstance();
        int pendingBefore = registry.getPendingMessageCount();
        MailMessage message = new MailMessage(sourceId, targetId,
                MailMessage.MessageType.STATUS_UPDATE, "canonical-payload");
        TeamRegistry.CanonicalProjection projection = new TeamRegistry.CanonicalProjection(
                "message-" + System.nanoTime(), "org-team-registry", "run-team-registry",
                "different-source", 1);

        assertFalse(registry.dispatchAfterCanonicalProjection(message, projection));
        assertEquals(pendingBefore, registry.getPendingMessageCount());
        assertFalse(registry.isOnline(targetId));
    }

    private static AbstractAgent agent(String id) {
        return new AbstractAgent(id, ProcessPriority.NORMAL, 1) {
            @Override
            protected void onStart() {
            }

            @Override
            protected void onMessage(String message) {
            }
        };
    }
}
