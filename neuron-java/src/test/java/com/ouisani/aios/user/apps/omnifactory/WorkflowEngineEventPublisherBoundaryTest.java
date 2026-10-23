package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.network.EventBus;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression coverage for WorkflowEngine's legacy event projection seam. */
class WorkflowEngineEventPublisherBoundaryTest {

    @Test
    void enginePublishesThroughInjectedBoundaryForAllLegacyStatusEvents() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java"),
                StandardCharsets.UTF_8);

        assertFalse(source.contains("EventBus.instance().broadcast"));
        assertFalse(source.contains("import com.ouisani.aios.core.network.EventBus"));
        assertEquals(6, count(source, "eventPublisher.publish("));
    }

    @Test
    void explicitLegacyAdapterPreservesWorkflowChannelAndPayload() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<String> handler = received::add;
        EventBus bus = EventBus.instance();
        bus.subscribe("sys.workflow.rate_limited", handler);
        try {
            new LegacyWorkflowEventBusPublisher(bus).publish(
                    "sys.workflow.rate_limited", "{\"workflowId\":\"run-1\",\"retryAfterMs\":50}");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (received.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(received.contains("{\"workflowId\":\"run-1\",\"retryAfterMs\":50}"));
        } finally {
            bus.unsubscribe("sys.workflow.rate_limited", handler);
        }
    }

    @Test
    void eventPublisherIsAProjectionOnlyPort() throws Exception {
        String port = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEventPublisher.java"),
                StandardCharsets.UTF_8);
        String adapter = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/omnifactory/LegacyWorkflowEventBusPublisher.java"),
                StandardCharsets.UTF_8);
        assertTrue(port.contains("void publish(String channel, String payload)"));
        assertTrue(adapter.contains("EventBus"));
        assertTrue(adapter.contains("eventBus.broadcast(channel, payload)"));
    }

    private static int count(String value, String needle) {
        int count = 0;
        int from = 0;
        while ((from = value.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }
}
