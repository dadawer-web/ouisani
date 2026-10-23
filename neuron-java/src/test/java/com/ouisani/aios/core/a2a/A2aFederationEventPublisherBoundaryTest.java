package com.ouisani.aios.core.a2a;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Proves A2A registry notifications use the explicit publisher boundary. */
class A2aFederationEventPublisherBoundaryTest {

    @Test
    void registrationAndDeregistrationPreserveLegacyChannels() {
        List<String> channels = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        A2aFederation federation = A2aFederation.forTesting((channel, payload) -> {
            channels.add(channel);
            payloads.add(payload);
        });

        String nodeId = "event-boundary-node-" + System.nanoTime();
        A2aNodeDescriptor descriptor = new A2aNodeDescriptor(nodeId, "http://127.0.0.1:1");
        A2aFederation.RegistrationResult registered = federation.registerRemoteNode(descriptor);
        federation.deregisterRemoteNode(nodeId);

        assertEquals(A2aFederation.RegistrationStatus.ACCEPTED, registered.status());
        assertEquals(List.of("sys.a2a.node_registered", "sys.a2a.node_deregistered"), channels);
        assertTrue(payloads.get(0).contains(nodeId));
        assertTrue(payloads.get(1).contains(nodeId));
    }

    @Test
    void federationSourceHasNoDirectLegacyEventBusDependency() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java"),
                StandardCharsets.UTF_8);

        assertFalse(source.contains("import com.ouisani.aios.core.network.EventBus"));
        assertFalse(source.contains("EventBus.instance()"));
        assertTrue(source.contains("A2aEventPublisher"));
        assertTrue(source.contains("eventPublisher.publish"));
    }
}
