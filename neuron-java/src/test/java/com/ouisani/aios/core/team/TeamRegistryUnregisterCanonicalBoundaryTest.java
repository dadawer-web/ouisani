package com.ouisani.aios.core.team;

import com.ouisani.aios.core.ProcessPriority;
import com.ouisani.aios.user.sdk.AbstractAgent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exact boundary proof for the former direct TeamRegistry unregister leaf. */
class TeamRegistryUnregisterCanonicalBoundaryTest {

    @Test
    void legacyUnregisterDeniesBeforeLookupOrPoisonPill() {
        String agentId = "registry-unregister-boundary-" + System.nanoTime();
        AbstractAgent agent = new AbstractAgent(agentId, ProcessPriority.NORMAL, 1) {
            @Override
            protected void onStart() {
            }

            @Override
            protected void onMessage(String message) {
            }
        };
        TeamRegistry registry = TeamRegistry.getInstance();
        registry.register(agent);
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> registry.unregister(agentId));
            assertEquals("TEAM_UNREGISTER_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
            assertTrue(registry.isOnline(agentId),
                    "a legacy call must not remove the actor or emit a poison pill");
            assertTrue(agent.getMailbox().checkNext() == null,
                    "a legacy call must not write to the mailbox");
        } finally {
            registry.retireAfterCanonicalTermination(agentId);
        }
    }

    @Test
    void canonicalCleanupRemovesOnlyAfterCanonicalTerminationBoundary() {
        String agentId = "registry-canonical-retire-" + System.nanoTime();
        AbstractAgent agent = new AbstractAgent(agentId, ProcessPriority.NORMAL, 1) {
            @Override
            protected void onStart() {
            }

            @Override
            protected void onMessage(String message) {
            }
        };
        TeamRegistry registry = TeamRegistry.getInstance();
        registry.register(agent);
        assertTrue(registry.retireAfterCanonicalTermination(agentId));
        assertTrue(!registry.isOnline(agentId));
    }
}
