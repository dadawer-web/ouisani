package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression proof for the older independent Python worker.  It used to be
 * reported as a compatible HTTP peer even though a handshake request returned
 * 404.  This test only uses loopback and a temporary data root; it never calls
 * a provider or the public network.
 */
class LegacyPythonHttpExecutorProtocolTest {

    @TempDir
    Path tempDir;

    private Process worker;
    private String secret;

    @AfterEach
    void stopWorker() throws Exception {
        if (worker == null) return;
        worker.destroy();
        if (!worker.waitFor(5, TimeUnit.SECONDS)) {
            worker.destroyForcibly();
            worker.waitFor(5, TimeUnit.SECONDS);
        }
        Path stderr = tempDir.resolve("legacy-python.stderr");
        if (Files.exists(stderr)) {
            assertFalse(Files.readString(stderr).contains(secret),
                    "worker diagnostics must not contain the bearer credential");
        }
    }

    @Test
    void legacyWorkerExposesTheHttpAgentHandshakeAndHealthRoutes() throws Exception {
        Path repository = repositoryRoot();
        Path script = repository.resolve("neuron-java/scripts/python-http-executor.py");
        assertTrue(Files.isRegularFile(script), "legacy Python worker must be present");
        secret = "legacy-python-secret-" + UUID.randomUUID();

        Path stderr = tempDir.resolve("legacy-python.stderr");
        worker = new ProcessBuilder(python(), script.toString(),
                "--port", "0", "--root", tempDir.resolve("worker-root").toString(),
                "--secret", secret, "--executor-id", "executor-legacy-python")
                .directory(repository.toFile())
                .redirectError(stderr.toFile())
                .start();
        JsonObject ready = readReady(worker);
        int port = ready.get("port").getAsInt();
        assertEquals("executor-legacy-python", ready.get("executorId").getAsString());

        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> describe = get(client, port, "/describe", secret);
        assertEquals(200, describe.statusCode());
        assertTrue(describe.body().contains("\"adapterType\":\"http-agent\""));
        assertTrue(describe.body().contains("\"protocolVersion\":\"1.0\""));
        assertTrue(describe.body().contains("executor-legacy-python"));
        assertFalse(describe.body().contains(secret));

        HttpResponse<String> health = get(client, port, "/health", secret);
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"state\":\"AVAILABLE\""));

        HttpResponse<String> unauthorized = get(client, port, "/describe", "wrong-secret");
        assertEquals(401, unauthorized.statusCode());
        assertFalse(unauthorized.body().contains(secret));
    }

    private HttpResponse<String> get(HttpClient client, int port, String path, String bearer)
            throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Authorization", "Bearer " + bearer)
                        .header("Accept", "application/json")
                        .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static JsonObject readReady(Process process) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            assertNotNull(line, "legacy Python worker did not publish a ready line");
            return JsonParser.parseString(line).getAsJsonObject();
        }
    }

    private static String python() {
        String configured = System.getenv("PYTHON");
        return configured == null || configured.isBlank() ? "python" : configured;
    }

    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("neuron-java"))) return current;
            current = current.getParent();
        }
        throw new IllegalStateException("repository root was not found");
    }
}
