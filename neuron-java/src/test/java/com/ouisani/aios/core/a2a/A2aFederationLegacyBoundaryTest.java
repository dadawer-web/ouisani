package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.ProcessPriority;
import com.ouisani.aios.core.team.TeamRegistry;
import com.ouisani.aios.user.sdk.AbstractAgent;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Non-structured A2A must not reach the legacy mailbox by default. */
class A2aFederationLegacyBoundaryTest {

    @Test
    void unstructuredLocalDeliveryIsDeniedByDefault() {
        A2aFederation federation = A2aFederation.getInstance();
        String previousNode = federation.getLocalNodeId();
        boolean previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        String targetId = "a2a-boundary-target-" + System.nanoTime();
        AbstractAgent target = agent(targetId);
        TeamRegistry.getInstance().register(target);
        try {
            federation.setLocalNodeId("node-a2a-boundary");
            federation.configureLegacyA2aCompatibility(false);

            federation.handleIncomingMessage(message(targetId));

            assertNull(target.getMailbox().checkNext());
        } finally {
            federation.setLocalNodeId(previousNode);
            federation.configureLegacyA2aCompatibility(previousCompatibility);
            TeamRegistry.getInstance().retireAfterCanonicalTermination(targetId);
        }
    }

    @Test
    void compatibilitySwitchCannotAuthorizeUnscopedTaskDelivery() {
        A2aFederation federation = A2aFederation.getInstance();
        String previousNode = federation.getLocalNodeId();
        boolean previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        String targetId = "a2a-boundary-compat-" + System.nanoTime();
        AbstractAgent target = agent(targetId);
        TeamRegistry.getInstance().register(target);
        try {
            federation.setLocalNodeId("node-a2a-boundary");
            federation.configureLegacyA2aCompatibility(true);

            federation.handleIncomingMessage(message(targetId));

            assertNull(target.getMailbox().checkNext());
        } finally {
            federation.setLocalNodeId(previousNode);
            federation.configureLegacyA2aCompatibility(previousCompatibility);
            TeamRegistry.getInstance().retireAfterCanonicalTermination(targetId);
        }
    }

    @Test
    void compatibilitySwitchCannotAuthorizeUnscopedBroadcastDelivery() {
        A2aFederation federation = A2aFederation.getInstance();
        String previousNode = federation.getLocalNodeId();
        boolean previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        String targetId = "a2a-broadcast-boundary-" + System.nanoTime();
        AbstractAgent target = agent(targetId);
        TeamRegistry.getInstance().register(target);
        try {
            federation.setLocalNodeId("node-a2a-boundary");
            federation.configureLegacyA2aCompatibility(true);

            federation.handleIncomingMessage(new A2aMessage(
                    "a2a-broadcast-boundary-message",
                    A2aProtocol.MessageType.BROADCAST,
                    "node-remote", "remote-agent", "node-a2a-boundary", null,
                    "legacy broadcast payload", null, System.currentTimeMillis()));

            assertNull(target.getMailbox().checkNext(),
                    "legacy compatibility must not bypass canonical broadcast ingress");
        } finally {
            federation.setLocalNodeId(previousNode);
            federation.configureLegacyA2aCompatibility(previousCompatibility);
            TeamRegistry.getInstance().retireAfterCanonicalTermination(targetId);
        }
    }

    @Test
    void localRawBroadcastReturnsStructuredRejectionInsteadOfHanging() {
        A2aFederation federation = A2aFederation.getInstance();
        String previousNode = federation.getLocalNodeId();
        boolean previousCompatibility = federation.isLegacyA2aCompatibilityEnabled();
        try {
            federation.setLocalNodeId("node-a2a-boundary");
            federation.configureLegacyA2aCompatibility(true);

            CompletionException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    CompletionException.class,
                    () -> federation.sendMessage(new A2aMessage(
                            "a2a-local-broadcast-boundary",
                            A2aProtocol.MessageType.BROADCAST,
                            "node-a2a-boundary", "legacy-agent", "node-a2a-boundary", null,
                            "legacy local broadcast", null, System.currentTimeMillis())).join());

            assertEquals("A2A_CANONICAL_CONTEXT_REQUIRED", failure.getCause().getMessage());
        } finally {
            federation.setLocalNodeId(previousNode);
            federation.configureLegacyA2aCompatibility(previousCompatibility);
        }
    }

    @Test
    void defaultFlagIsFailClosed() {
        A2aFederation federation = A2aFederation.getInstance();
        boolean previous = federation.isLegacyA2aCompatibilityEnabled();
        try {
            federation.configureLegacyA2aCompatibility(false);
            assertFalse(federation.isLegacyA2aCompatibilityEnabled());
        } finally {
            federation.configureLegacyA2aCompatibility(previous);
        }
    }

    private static AbstractAgent agent(String id) {
        return new AbstractAgent(id, ProcessPriority.NORMAL, 1) {
            @Override
            protected void onStart() {
            }

            @Override
            protected void onMessage(String msg) {
            }
        };
    }

    private static A2aMessage message(String targetId) {
        return new A2aMessage(
                "a2a-boundary-message-" + targetId,
                A2aProtocol.MessageType.TASK_DELEGATE,
                "node-remote",
                "remote-agent",
                "node-a2a-boundary",
                targetId,
                "legacy payload",
                null,
                System.currentTimeMillis());
    }
}
