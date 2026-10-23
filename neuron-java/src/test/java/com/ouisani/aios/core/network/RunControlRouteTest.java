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

class RunControlRouteTest {

    @TempDir
    Path tempDir;

    @Test
    void controlRoutesAuthenticateAndFailClosedForUnknownRuns() throws Exception {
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
                    .issueSession("run-control-route-test");
            HttpClient client = HttpClient.newHttpClient();
            String path = "/api/v1/runs/run-does-not-exist/control-state";

            HttpResponse<String> unauthorized = get(client, port, path, null);
            assertEquals(401, unauthorized.statusCode());
            assertTrue(unauthorized.body().contains("SESSION_INVALID"));

            HttpResponse<String> missing = get(client, port, path, session.token());
            assertEquals(404, missing.statusCode());
            assertTrue(missing.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> missingLeases = get(client, port,
                    "/api/v1/runs/run-does-not-exist/resume-leases", session.token());
            assertEquals(404, missingLeases.statusCode());
            assertTrue(missingLeases.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> missingCheckpoints = get(client, port,
                    "/api/v1/runs/run-does-not-exist/checkpoints", session.token());
            assertEquals(404, missingCheckpoints.statusCode());
            assertTrue(missingCheckpoints.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> missingResume = post(client, port,
                    "/api/v1/runs/run-does-not-exist/resume", session.token(),
                    "{\"checkpointId\":\"checkpoint\"}");
            assertEquals(404, missingResume.statusCode());
            assertTrue(missingResume.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> missingReplacement = post(client, port,
                    "/api/v1/runs/run-does-not-exist/nodes/node/replace-executor",
                    session.token(), "{}");
            assertEquals(404, missingReplacement.statusCode());
            assertTrue(missingReplacement.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> missingStatus = post(client, port,
                    "/api/v1/runs/run-does-not-exist/resume-dispatches/dispatch/status",
                    session.token(), "{\"resumeLeaseId\":\"lease\",\"executorId\":\"executor\"}");
            assertEquals(404, missingStatus.statusCode());
            assertTrue(missingStatus.body().contains("RUN_NOT_FOUND"));

            HttpResponse<String> command = post(client, port,
                    "/api/v1/runs/run-does-not-exist/control", session.token(), "{}");
            assertEquals(404, command.statusCode());
            assertTrue(command.body().contains("RUN_NOT_FOUND"));
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path,
                                             String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) request.header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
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
}
