package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.transport.Transport;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exact boundary proof for the legacy raw RemoteSessionManager sender. */
class RemoteSessionManagerCanonicalBoundaryTest {

    @Test
    void legacyRawSendDoesNotInvokeTransport() {
        RecordingTransport transport = new RecordingTransport();
        RemoteSessionManager manager = new RemoteSessionManager(transport);

        manager.sendMessage("{\"type\":\"must-not-send\"}");

        assertEquals(0, transport.sent.get());
    }

    @Test
    void governedSendWithoutCanonicalSenderDoesNotInvokeTransport() {
        RecordingTransport transport = new RecordingTransport();
        RemoteSessionManager manager = new RemoteSessionManager(transport);

        RemoteSessionManager.SendResult result = manager.sendMessageGoverned(
                "canonical-payload", context());

        assertFalse(result.accepted());
        assertEquals("REMOTE_CANONICAL_SENDER_UNAVAILABLE", result.reasonCode());
        assertEquals(0, transport.sent.get());
    }

    @Test
    void governedSendPassesTheCompleteImmutableContextToTheInjectedBoundary() {
        RecordingTransport transport = new RecordingTransport();
        RemoteSessionManager manager = new RemoteSessionManager(transport);
        AtomicInteger senderCalls = new AtomicInteger();
        AtomicInteger transportCallsFromSender = new AtomicInteger();
        RemoteSessionManager.RemoteMessageContext expected = context();
        manager.configureCanonicalSender((message, received) -> {
            senderCalls.incrementAndGet();
            assertEquals("canonical-payload", message);
            assertEquals(expected, received);
            transport.send(message);
            transportCallsFromSender.incrementAndGet();
            return new RemoteSessionManager.SendResult(true, "REMOTE_ACCEPTED");
        });

        RemoteSessionManager.SendResult result = manager.sendMessageGoverned(
                "canonical-payload", expected);

        assertTrue(result.accepted());
        assertEquals(1, senderCalls.get());
        assertEquals(1, transportCallsFromSender.get());
        assertEquals(1, transport.sent.get());
    }

    @Test
    void contextRejectsMissingOrMalformedStableIds() {
        assertThrows(IllegalArgumentException.class,
                () -> new RemoteSessionManager.RemoteMessageContext(
                        "message", "event", "org", "run", "agent", "", 1, "trace"));
        assertThrows(IllegalArgumentException.class,
                () -> new RemoteSessionManager.RemoteMessageContext(
                        "message", "event", "org", "run", "agent", "delegation", 0, "trace"));
    }

    @Test
    void sourceKeepsRawMethodSeparateFromCanonicalSender() throws Exception {
        Path source = Path.of("src", "main", "java", "com", "ouisani", "aios",
                "core", "remote", "RemoteSessionManager.java");
        String text = Files.readString(source, StandardCharsets.UTF_8);

        assertTrue(text.contains("CanonicalRemoteMessageSender"));
        assertTrue(text.contains("reason=canonical_context_required operation=send_message"));
        assertTrue(text.contains("sendMessageGoverned(String message, RemoteMessageContext context)"));
    }

    private static RemoteSessionManager.RemoteMessageContext context() {
        return new RemoteSessionManager.RemoteMessageContext(
                "message-remote-boundary", "event-remote-boundary", "org-remote-boundary",
                "run-remote-boundary", "agent-remote-boundary", "delegation-remote-boundary",
                1, "trace-remote-boundary");
    }

    private static final class RecordingTransport implements Transport {
        private final AtomicInteger sent = new AtomicInteger();

        @Override public void connect() { }
        @Override public void close() { }
        @Override public void send(String data) { sent.incrementAndGet(); }
        @Override public void onData(Consumer<String> handler) { }
        @Override public void onClose(Consumer<String> handler) { }
        @Override public boolean isConnected() { return true; }
    }
}
