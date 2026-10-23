package com.ouisani.aios.core.network;

import com.ouisani.aios.core.TaskScheduler;
import com.ouisani.aios.core.config.NeuronConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HTTP proof that the MemoryViewer shape is backed by the canonical SQLite service. */
class ControlPlaneMemoryRoutesTest {

    @TempDir
    Path tempDir;

    @Test
    void canonicalMemoryRouteUsesVerifiedIdentityAndPersistsMetadata() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("profile", "local", "port", Integer.toString(port),
                        "data-root", tempDir.resolve("user-data").toString()),
                Map.of(), Map.of(), tempDir, tempDir, 21);
        SyscallServer server = new SyscallServer(new TaskScheduler());
        try {
            server.start(config);
            LocalSessionManager.IssuedSession session = AuthManager.instance()
                    .issueSession("memory-route-user");
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> created = post(client, port,
                    "/api/v1/organizations/org-memory-route/memories", session.token(),
                    "{\"memoryId\":\"memory-route-1\",\"sourceRefs\":[\"artifact-route-1\"],"
                            + "\"contentRef\":\"artifact://memory-route-1\","
                            + "\"summary\":\"route-backed memory\",\"classification\":\"chat\"}");
            assertEquals(201, created.statusCode(), created.body());
            assertTrue(created.body().contains("\"status\":\"CANDIDATE\""));
            assertTrue(created.body().contains("\"indexState\":\"INDEXED\""));
            assertTrue(created.body().contains("\"contentVerification\":\"REFERENCE_ONLY_UNMOUNTED\""));

            HttpResponse<String> listed = get(client, port,
                    "/api/v1/organizations/org-memory-route/memories?classification=chat",
                    session.token(), Map.of("X-Principal-Id", "spoofed-principal"));
            assertEquals(200, listed.statusCode(), listed.body());
            assertTrue(listed.body().contains("\"memoryId\":\"memory-route-1\""));
            assertTrue(listed.body().contains("filesystem-memory-content-v1"));
            assertTrue(listed.body().contains("REFERENCE_ONLY_UNMOUNTED"));
            assertTrue(listed.body().contains("artifact-route-1"));

            HttpResponse<String> spoofedWrite = post(client, port,
                    "/api/v1/organizations/org-memory-route/memories", session.token(),
                    "{\"memoryId\":\"memory-route-spoof\",\"ownerId\":\"other-user\","
                            + "\"sourceRefs\":[\"artifact-route-2\"],"
                            + "\"contentRef\":\"artifact://memory-route-2\","
                            + "\"summary\":\"must reject spoofed owner\",\"classification\":\"chat\"}");
            assertEquals(403, spoofedWrite.statusCode(), spoofedWrite.body());

            HttpResponse<String> crossOrganization = get(client, port,
                    "/api/v1/memories/memory-route-1", session.token(),
                    Map.of("X-Organization-Id", "org-other"));
            assertEquals(403, crossOrganization.statusCode(), crossOrganization.body());
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> post(HttpClient client, int port, String path,
                                             String token, String body) throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path,
                                            String token, Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token);
        headers.forEach(request::header);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
