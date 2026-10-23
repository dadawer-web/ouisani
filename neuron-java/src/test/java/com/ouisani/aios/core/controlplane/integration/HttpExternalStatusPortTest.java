package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.JsonObject;
import com.ouisani.aios.core.controlplane.application.RunExternalStatusPort;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpExternalStatusPortTest {

    private static final Instant NOW = Instant.parse("2026-08-26T04:00:00Z");
    private static final StableId ORG = new StableId("org-http-status");
    private static final StableId RUN = new StableId("run-http-status");
    private static final StableId DISPATCH = new StableId("dispatch-http-status");
    private static final StableId RESUME_LEASE = new StableId("resume-lease-http-status");
    private static final StableId EXECUTOR = new StableId("executor-http-status");
    private static final String SECRET = "status-secret-value";

    private HttpServer server;
    private StubState stub;
    private final List<HttpExternalStatusPort> ports = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        stub = new StubState();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        ports.forEach(HttpExternalStatusPort::close);
        if (server != null) server.stop(0);
    }

    @Test
    void confirmedStatusUsesBodyIdentityAndNeverPutsCredentialInUrl() {
        HttpExternalStatusPort port = port(Duration.ofSeconds(1), Duration.ofSeconds(2), 0,
                Clock.fixed(NOW, ZoneOffset.UTC));

        RunExternalStatusPort.StatusResult result = port.query(query());

        assertEquals(RunExternalStatusPort.Status.CONFIRMED, result.status());
        assertEquals(ORG, result.organizationId());
        assertEquals(RUN, result.runId());
        assertEquals(EXECUTOR, result.executorId());
        assertEquals(1, stub.calls.get());
        assertEquals("Bearer " + SECRET, stub.authorization);
        assertEquals("/runs/" + RUN.value() + "/status", stub.path);
        assertEquals(null, stub.query);
        assertTrue(stub.body.contains("\"idempotencyKey\":\"status-key\""));
        assertFalse(stub.body.contains(SECRET));
    }

    @Test
    void transientServerFailureUsesOnlyTheConfiguredFiniteRetryBudget() {
        stub.mode = Mode.TRANSIENT;
        HttpExternalStatusPort port = port(Duration.ofSeconds(1), Duration.ofSeconds(2), 2,
                Clock.systemUTC());

        RunExternalStatusPort.StatusResult result = port.query(query());

        assertEquals(RunExternalStatusPort.Status.CONFIRMED, result.status());
        assertEquals(3, stub.calls.get(), "two retries plus the original request");
        assertEquals(List.of("status-key", "status-key", "status-key"),
                stub.idempotencyKeys);
    }

    @Test
    void unauthorizedResponseIsRejectedWithoutRetry() {
        stub.mode = Mode.UNAUTHORIZED;
        HttpExternalStatusPort port = port(Duration.ofSeconds(1), Duration.ofSeconds(2), 3,
                Clock.systemUTC());

        RunExternalStatusPort.StatusResult result = port.query(query());

        assertEquals(RunExternalStatusPort.Status.REJECTED, result.status());
        assertEquals("EXTERNAL_STATUS_REMOTE_UNAUTHORIZED", result.errorCode());
        assertEquals(1, stub.calls.get());
    }

    @Test
    void spoofedIdentityIsRejectedAndMalformedResponsesRemainUnknown() {
        stub.mode = Mode.SPOOFED_IDENTITY;
        HttpExternalStatusPort spoofed = port(Duration.ofSeconds(1), Duration.ofSeconds(2), 0,
                Clock.systemUTC());
        RunExternalStatusPort.StatusResult spoofedResult = spoofed.query(query());
        assertEquals(RunExternalStatusPort.Status.REJECTED, spoofedResult.status());
        assertEquals("EXTERNAL_STATUS_SCOPE_MISMATCH", spoofedResult.errorCode());

        stub.mode = Mode.MALFORMED;
        HttpExternalStatusPort malformed = port(Duration.ofSeconds(1), Duration.ofSeconds(2), 0,
                Clock.systemUTC());
        RunExternalStatusPort.StatusResult malformedResult = malformed.query(query());
        assertEquals(RunExternalStatusPort.Status.UNKNOWN, malformedResult.status());
        assertEquals("EXTERNAL_STATUS_RESPONSE_INVALID", malformedResult.errorCode());
    }

    @Test
    void requestAndTotalTimeoutsReturnUnknownWithinBoundedAttempts() {
        stub.mode = Mode.TIMEOUT;
        HttpExternalStatusPort port = port(Duration.ofSeconds(1), Duration.ofMillis(40),
                Duration.ofMillis(140), 3, Clock.systemUTC());
        long started = System.nanoTime();

        RunExternalStatusPort.StatusResult result = port.query(query());

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertEquals(RunExternalStatusPort.Status.UNKNOWN, result.status());
        assertTrue(result.errorCode().startsWith("EXTERNAL_STATUS_"));
        assertTrue(stub.calls.get() <= 4, "retry budget must be finite");
        assertTrue(elapsedMillis < 2_000, "total timeout must bound the explicit query");
    }

    @Test
    void interruptCancelsInFlightExplicitQuery() throws Exception {
        stub.mode = Mode.TIMEOUT;
        HttpExternalStatusPort port = port(Duration.ofSeconds(1), Duration.ofSeconds(5),
                Duration.ofSeconds(5), 0, Clock.systemUTC());
        AtomicReference<RunExternalStatusPort.StatusResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> result.set(port.query(query())), "status-query-test");
        worker.start();
        long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
        while (stub.calls.get() == 0 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        worker.interrupt();
        worker.join(2_000);

        assertFalse(worker.isAlive(), "interrupted query must return");
        assertNotNull(result.get());
        assertEquals(RunExternalStatusPort.Status.UNKNOWN, result.get().status());
        assertEquals("EXTERNAL_STATUS_INTERRUPTED", result.get().errorCode());
    }

    private HttpExternalStatusPort port(Duration connectTimeout, Duration requestTimeout,
                                        int maxRetries, Clock clock) {
        return port(connectTimeout, requestTimeout, Duration.ofSeconds(3), maxRetries, clock);
    }

    private HttpExternalStatusPort port(Duration connectTimeout, Duration requestTimeout,
                                        Duration totalTimeout, int maxRetries, Clock clock) {
        HttpExternalStatusPort port = new HttpExternalStatusPort(endpoint(),
                new SecretRef("env:status-secret"), ignored -> SECRET, connectTimeout,
                requestTimeout, totalTimeout, maxRetries, clock);
        ports.add(port);
        return port;
    }

    private URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static RunExternalStatusPort.StatusQuery query() {
        return new RunExternalStatusPort.StatusQuery(ORG, RUN, DISPATCH, RESUME_LEASE,
                EXECUTOR, "status-key", NOW);
    }

    private void handle(HttpExchange exchange) throws IOException {
        stub.calls.incrementAndGet();
        stub.path = exchange.getRequestURI().getPath();
        stub.query = exchange.getRequestURI().getQuery();
        stub.authorization = exchange.getRequestHeaders().getFirst("Authorization");
        stub.idempotencyKeys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
        stub.body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (stub.mode == Mode.TIMEOUT) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (stub.mode == Mode.UNAUTHORIZED) {
            response(exchange, 401, "");
            return;
        }
        if (stub.mode == Mode.TRANSIENT && stub.calls.get() <= 2) {
            response(exchange, 503, "");
            return;
        }
        if (stub.mode == Mode.MALFORMED) {
            response(exchange, 200, "not-json");
            return;
        }
        response(exchange, 200, statusJson(stub.mode == Mode.SPOOFED_IDENTITY));
    }

    private static String statusJson(boolean spoofedIdentity) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", "1.0");
        root.addProperty("organizationId", ORG.value());
        root.addProperty("runId", RUN.value());
        root.addProperty("dispatchId", DISPATCH.value());
        root.addProperty("resumeLeaseId", RESUME_LEASE.value());
        root.addProperty("executorId", spoofedIdentity ? "executor-spoofed" : EXECUTOR.value());
        root.addProperty("status", "CONFIRMED");
        root.addProperty("observedAt", NOW.toString());
        return root.toString();
    }

    private static void response(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private enum Mode {
        CONFIRMED,
        TRANSIENT,
        UNAUTHORIZED,
        SPOOFED_IDENTITY,
        MALFORMED,
        TIMEOUT
    }

    private static final class StubState {
        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> idempotencyKeys = new CopyOnWriteArrayList<>();
        private volatile Mode mode = Mode.CONFIRMED;
        private volatile String authorization;
        private volatile String path;
        private volatile String query;
        private volatile String body = "";
    }
}
