package com.ouisani.aios.core.network;

import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.controlplane.integration.LegacyMissionRouteAdapter;
import com.ouisani.aios.core.mission.MissionManager;
import io.javalin.Javalin;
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

class LegacyControlPlaneApiAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void explicitExperimentalAdapterKeepsLegacyMissionApiAndAuthContract() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("profile", "local", "port", Integer.toString(port),
                        "data-root", tempDir.resolve("user-data").toString()),
                Map.of(), Map.of(), tempDir, tempDir, 21);
        AuthManager.configure(config);
        MissionManager manager = MissionManager.instance();
        manager.setStoreFileForTest(tempDir.resolve("legacy-missions.json"));
        manager.clearForTesting();
        manager.create("legacy compatibility mission", "ready", "inspect",
                MissionManager.MissionStatus.PLANNED);

        Javalin app = Javalin.create();
        try {
            LegacyControlPlaneApiAdapter.attachTo(app, new LegacyMissionRouteAdapter(manager),
                    null, null);
            app.start(port);
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> unauthorized = get(client, port, "/api/missions", null);
            assertEquals(401, unauthorized.statusCode());
            assertTrue(unauthorized.body().contains("SESSION_INVALID"));

            LocalSessionManager.IssuedSession session = AuthManager.instance()
                    .issueSession("legacy-route-test");
            HttpResponse<String> authorized = get(client, port, "/api/missions", session.token());
            assertEquals(200, authorized.statusCode());
            assertTrue(authorized.body().contains("legacy compatibility mission"));

            HttpResponse<String> legacyControl = post(client, port,
                    "/api/runs/legacy-run/control", session.token(),
                    "{\"action\":\"CANCEL\"}", Map.of());
            assertEquals(503, legacyControl.statusCode());
            assertTrue(legacyControl.body().contains("CANONICAL_RUN_CONTROL_REQUIRED"));

            HttpResponse<String> legacyContinuation = post(client, port,
                    "/api/runs/legacy-run/continue", session.token(),
                    "{\"instruction\":\"continue\"}", Map.of());
            assertEquals(503, legacyContinuation.statusCode());
            assertTrue(legacyContinuation.body().contains("CANONICAL_RUN_CONTINUATION_REQUIRED"));
        } finally {
            app.stop();
            manager.setStoreFileForTest(Path.of(".aios", "missions.json"));
        }
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path,
                                            String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            request.header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token);
        }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, int port, String path,
                                             String token, String body,
                                             Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token);
        headers.forEach(request::header);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
