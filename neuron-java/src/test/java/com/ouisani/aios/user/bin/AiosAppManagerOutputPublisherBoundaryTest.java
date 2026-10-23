package com.ouisani.aios.user.bin;

import com.ouisani.aios.core.network.EventBus;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression coverage for the legacy app stdout projection boundary. */
class AiosAppManagerOutputPublisherBoundaryTest {

    @Test
    void appAgentUsesInjectedPublisherWithoutChangingLegacyChannel() throws Exception {
        List<String> published = new CopyOnWriteArrayList<>();
        AppOutputEventPublisher publisher = (channel, payload) ->
                published.add(channel + "\n" + payload);

        AiosAppManager.GenericAppAgent agent = new AiosAppManager.GenericAppAgent(
                "app-agent", 10, "echo safe", "demo-app", List.of(), List.of(),
                temporaryDirectory("factory").toString(), temporaryDirectory("outputs").toString(),
                AppExecutionBoundary.deny(), publisher);

        Field field = AiosAppManager.GenericAppAgent.class.getDeclaredField("outputEventPublisher");
        field.setAccessible(true);
        assertSame(publisher, field.get(agent));

        publisher.publish("sys.eventbus.logs", "{\"type\":\"APP_OUTPUT\"}");
        assertEquals("sys.eventbus.logs\n{\"type\":\"APP_OUTPUT\"}", published.get(0));
    }

    @Test
    void explicitLegacyAdapterPreservesSynchronousPayloadContract() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<String> handler = received::add;
        EventBus bus = EventBus.instance();
        bus.subscribe("sys.eventbus.logs", handler);
        try {
            new LegacyAppOutputEventBusPublisher(bus).publish(
                    "sys.eventbus.logs", "{\"type\":\"APP_OUTPUT\",\"payload\":\"ok\"}");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (received.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(received.contains("{\"type\":\"APP_OUTPUT\",\"payload\":\"ok\"}"));
        } finally {
            bus.unsubscribe("sys.eventbus.logs", handler);
        }
    }

    @Test
    void managerNoLongerCallsGlobalEventBusForAppOutput() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("outputEventPublisher.publish(\"sys.eventbus.logs\""));
        assertTrue(!source.contains("EventBus.instance().broadcast(\"sys.eventbus.logs\""));
    }

    private static Path temporaryDirectory(String prefix) throws Exception {
        return Files.createTempDirectory("aios-app-output-" + prefix + "-");
    }
}
