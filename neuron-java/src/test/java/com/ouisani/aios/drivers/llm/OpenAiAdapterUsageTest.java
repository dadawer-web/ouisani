package com.ouisani.aios.drivers.llm;

import com.ouisani.aios.core.llm.LlmCallGate;
import com.ouisani.aios.core.llm.LlmRateLimitException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves that the production HTTP provider records provider-declared token
 * facts without estimating a cost or contacting the public network.
 */
class OpenAiAdapterUsageTest {

    @BeforeEach
    void isolateGlobalLlmCallGateBeforeTest() {
        LlmCallGate.install(new com.ouisani.aios.core.llm.ProviderCircuitBreaker());
    }

    @AfterEach
    void restoreGlobalLlmCallGateAfterTest() {
        LlmCallGate.install(new com.ouisani.aios.core.llm.ProviderCircuitBreaker());
    }

    @Test
    void nonStreamingProviderUsageIsExposedAsTokenFactAndCostRemainsUnknown() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            respond(exchange, 200, """
                    {"choices":[{"message":{"content":"local-provider-result"}}],
                     "usage":{"prompt_tokens":13,"completion_tokens":5}}
                    """);
        });
        server.start();
        try {
            OpenAiAdapter adapter = new OpenAiAdapter("stub-secret",
                    "http://127.0.0.1:" + server.getAddress().getPort(), "local-model", 5);
            assertEquals("local-provider-result", adapter.think("hello", "system"));
            assertEquals("Bearer stub-secret", authorization.get());
            assertTrue(requestBody.get().contains("\"model\":\"local-model\""));
            var usage = adapter.lastUsage().orElseThrow();
            assertEquals(13, usage.inputTokens());
            assertEquals(5, usage.outputTokens());
            assertFalse(usage.costReported(), "the provider response has no billing price");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explicitlyReportedProviderCostIsExposedWithoutEstimation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> respond(exchange, 200, """
                {"choices":[{"message":{"content":"priced-result"}}],
                 "usage":{"prompt_tokens":7,"completion_tokens":3,"cost":0.0012,"currency":"USD"}}
                """));
        server.start();
        try {
            OpenAiAdapter adapter = new OpenAiAdapter("stub-secret",
                    "http://127.0.0.1:" + server.getAddress().getPort(), "local-model", 5);

            assertEquals("priced-result", adapter.think("hello", "system"));
            var usage = adapter.lastUsage().orElseThrow();
            assertEquals(7, usage.inputTokens());
            assertEquals(3, usage.outputTokens());
            assertEquals(new BigDecimal("0.0012"), usage.cost());
            assertEquals("USD", usage.currency());
            assertTrue(usage.costReported());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void localProvider429OpensSharedCircuitAndSecondCallNeverLeavesProcess() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().set("Retry-After", "30");
            exchange.getResponseHeaders().set("x-request-id", "stub-request-429");
            respond(exchange, 429, "{\"error\":{\"code\":\"rate_limit_exceeded\","
                    + "\"message\":\"PRIVATE_PROVIDER_BODY\"}}");
        });
        server.start();
        LlmCallGate.install(new com.ouisani.aios.core.llm.ProviderCircuitBreaker());
        String model = "rate-limited-local-" + UUID.randomUUID();
        try {
            OpenAiAdapter adapter = new OpenAiAdapter("stub-secret",
                    "http://127.0.0.1:" + server.getAddress().getPort(), model, 5);

            LlmRateLimitException first = assertThrows(LlmRateLimitException.class,
                    () -> adapter.think("hello", "system"));
            LlmRateLimitException second = assertThrows(LlmRateLimitException.class,
                    () -> adapter.think("hello again", "system"));

            assertEquals(1, calls.get(), "the open circuit must stop the second HTTP request");
            assertEquals("stub-request-429", first.providerRequestId());
            assertEquals("stub-request-429", second.providerRequestId());
            assertTrue(first.retryAfterMillis() >= 30_000L);
            assertFalse(first.getMessage().contains("PRIVATE_PROVIDER_BODY"));
        } finally {
            server.stop(0);
            LlmCallGate.install(new com.ouisani.aios.core.llm.ProviderCircuitBreaker());
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
