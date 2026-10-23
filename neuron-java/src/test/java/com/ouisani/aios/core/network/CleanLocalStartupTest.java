package com.ouisani.aios.core.network;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.TaskScheduler;
import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanLocalStartupTest {

    @TempDir
    Path tempDir;

    @Test
    void cleanLocalProfileMigratesTempDatabaseServesHealthAndStops() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        Path dataRoot = tempDir.resolve("user-data");
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("profile", "local", "port", Integer.toString(port),
                        "data-root", dataRoot.toString()),
                Map.of(), Map.of(), tempDir, tempDir, 21);
        TaskScheduler scheduler = new TaskScheduler();
        SyscallServer server = new SyscallServer(scheduler);
        try {
            server.start(config);

            LocalSessionManager.IssuedSession session = AuthManager.instance()
                    .issueSession("clean-local-test");
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/health"))
                    .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + session.token())
                    .GET().build();
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"status\":\"ok\""));
            assertTrue(response.body().contains("\"profile\":\"local\""));
            int schemaVersion = JsonParser.parseString(response.body()).getAsJsonObject()
                    .get("databaseSchemaVersion").getAsInt();
            assertTrue(schemaVersion >= 20, "control-plane migrations must be current: " + schemaVersion);

            assertEquals(401, get(client, port, "/api/v1/executors", null).statusCode());
            assertEquals(200, get(client, port, "/api/v1/executors", session.token()).statusCode());
            assertEquals(400, post(client, port, "/api/v1/organizations", session.token()).statusCode());

            // A clean default profile must not merely return a label while
            // still exposing the legacy side-effect routes.
            assertEquals(404, get(client, port, "/mcp/sse", session.token()).statusCode());
            assertEquals(404, get(client, port, "/ws/dev/test-node", session.token()).statusCode());
            assertEquals(404, get(client, port, "/ws/display", session.token()).statusCode());
            assertEquals(404, get(client, port, "/api/app/default/stream", session.token()).statusCode());
            assertEquals(404, get(client, port, "/api/missions", session.token()).statusCode());
            assertEquals(404, get(client, port, "/api/runs", session.token()).statusCode());
            assertEquals(404, get(client, port, "/api/vfs/list", session.token()).statusCode());
            assertEquals(404, get(client, port, "/api/browser/workspaces", session.token()).statusCode());
            assertEquals(404, post(client, port, "/syscall/exec", session.token()).statusCode());
            assertEquals(404, post(client, port, "/snapshot/create", session.token()).statusCode());

            Path database = dataRoot.resolve("var/db/memory/aios-memory.sqlite3");
            assertTrue(Files.isRegularFile(database));
            Set<String> tables = tableNames(new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(database)));
            assertTrue(tables.contains("schema_migrations"));
            assertTrue(tables.contains("timeline_events"));
            assertTrue(tables.contains("transactional_outbox"));
            assertTrue(Files.notExists(tempDir.resolve(".aios")),
                    "clean startup must not write runtime data under the source/fixture root");
            assertTrue(Files.notExists(tempDir.resolve(".env")),
                    "clean startup must not require a personal/source .env");
        } finally {
            server.stop();
        }
    }

    @Test
    void controlPlaneV1BUsesStableDtosAndCommandIdempotency() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        Path dataRoot = tempDir.resolve("user-data");
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("profile", "local", "port", Integer.toString(port),
                        "data-root", dataRoot.toString()),
                Map.of(), Map.of(), tempDir, tempDir, 21);
        SyscallServer server = new SyscallServer(new TaskScheduler());
        try {
            server.start(config);
            LocalSessionManager.IssuedSession session = AuthManager.instance()
                    .issueSession("control-plane-v1-b-test");
            HttpClient client = HttpClient.newHttpClient();

            String executor = """
                    {"executorId":"executor-http","adapterType":"fake",
                     "protocolVersion":"1.0","governanceLevel":"MANAGED",
                     "capabilities":[{"capabilityId":"cap-http","name":"observer",
                     "schemaVersion":"1.0","operations":["observe"],
                     "minimumGovernance":"MANAGED"}]}
                    """.replaceAll("\\s+", "");
            HttpResponse<String> createdExecutor = postJson(client, port,
                    "/api/v1/executors", session.token(), "executor-register-1", executor);
            assertEquals(201, createdExecutor.statusCode());
            assertTrue(createdExecutor.body().contains("\"executorId\":\"executor-http\""));
            HttpResponse<String> repeatedExecutor = postJson(client, port,
                    "/api/v1/executors", session.token(), "executor-register-1", executor);
            assertEquals(201, repeatedExecutor.statusCode());
            assertEquals(createdExecutor.body(), repeatedExecutor.body());

            String changedExecutor = executor.replace("observer", "changed");
            HttpResponse<String> conflictingExecutor = postJson(client, port,
                    "/api/v1/executors", session.token(), "executor-register-1", changedExecutor);
            assertEquals(409, conflictingExecutor.statusCode());
            assertTrue(conflictingExecutor.body().contains("IDEMPOTENCY_KEY_CONFLICT"));

            String organization = """
                    {"organizationId":"org-http","displayName":"HTTP Org","status":"ACTIVE"}
                    """.replaceAll("\\s+", "");
            assertEquals(201, postJson(client, port, "/api/v1/organizations", session.token(),
                    "organization-create-1", organization).statusCode());
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-http/roles", session.token(), "role-create-1",
                    "{\"organizationId\":\"org-http\",\"roleId\":\"role-http\","
                            + "\"name\":\"Observer\",\"description\":\"read only\","
                            + "\"capabilityRequirements\":[{\"capabilityId\":\"cap-http\","
                            + "\"schemaVersion\":\"1.0\",\"requiredOperations\":[\"observe\"],"
                            + "\"minimumGovernance\":\"MANAGED\"}]}").statusCode());
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-http/agent-profiles", session.token(),
                    "profile-create-1", "{\"organizationId\":\"org-http\","
                            + "\"agentProfileId\":\"profile-http\",\"roleId\":\"role-http\","
                            + "\"displayName\":\"HTTP Profile\",\"memoryScope\":\"run\"}").statusCode());
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-http/resource-spaces", session.token(),
                    "resource-create-1", "{\"organizationId\":\"org-http\","
                            + "\"resourceSpaceId\":\"space-http\",\"connectorType\":\"file\","
                            + "\"rootLocator\":\"C:/temp/http\",\"readOnly\":true,"
                            + "\"writeAllowed\":false,\"prohibitedRanges\":[],"
                            + "\"retentionPolicy\":\"test-only\"}").statusCode());
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-http/policies", session.token(), "policy-create-1",
                    "{\"organizationId\":\"org-http\",\"policySetId\":\"policy-http\","
                            + "\"policyVersion\":1,\"allowedOperations\":[\"observe\"],"
                            + "\"resourceSpaceIds\":[\"space-http\"]}").statusCode());

            assertEquals(200, get(client, port,
                    "/api/v1/organizations/org-http/resource-spaces", session.token()).statusCode());
            assertEquals(200, get(client, port,
                    "/api/v1/organizations/org-http/policies", session.token()).statusCode());
            assertEquals(403, getWithScope(client, port,
                    "/api/v1/organizations/org-http/roles", session.token(), "other-org").statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void controlPlaneV1CUsesMissionRunEventApprovalArtifactDtosAndCursor() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        Path dataRoot = tempDir.resolve("user-data");
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("profile", "local", "port", Integer.toString(port),
                        "data-root", dataRoot.toString()),
                Map.of(), Map.of(), tempDir, tempDir, 21);
        SyscallServer server = new SyscallServer(new TaskScheduler());
        try {
            server.start(config);
            LocalSessionManager.IssuedSession session = AuthManager.instance()
                    .issueSession("control-plane-v1-c-test");
            HttpClient client = HttpClient.newHttpClient();

            assertEquals(401, get(client, port, "/api/v1/organizations/org-c/missions",
                    null).statusCode());
            assertEquals(400, post(client, port, "/api/v1/organizations/org-c/missions",
                    session.token()).statusCode());
            String organization = "{\"organizationId\":\"org-c\",\"displayName\":\"C Org\","
                    + "\"status\":\"ACTIVE\"}";
            assertEquals(201, postJson(client, port, "/api/v1/organizations", session.token(),
                    "c-org-1", organization).statusCode());
            String resourceSpace = "{\"organizationId\":\"org-c\","
                    + "\"resourceSpaceId\":\"space-c\",\"connectorType\":\"file\","
                    + "\"rootLocator\":\"C:/temp/c\",\"readOnly\":true,"
                    + "\"writeAllowed\":false,\"prohibitedRanges\":[],"
                    + "\"retentionPolicy\":\"test-only\"}";
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-c/resource-spaces", session.token(),
                    "c-resource-1", resourceSpace).statusCode());
            String policy = "{\"organizationId\":\"org-c\",\"policySetId\":\"policy-c\","
                    + "\"policyVersion\":1,\"allowedOperations\":[\"observe\"],"
                    + "\"resourceSpaceIds\":[\"space-c\"]}";
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-c/policies", session.token(),
                    "c-policy-1", policy).statusCode());
            assertEquals(201, postJson(client, port,
                    "/api/v1/organizations/org-c/policy-bindings", session.token(),
                    "c-policy-binding-1", "{\"organizationId\":\"org-c\","
                            + "\"bindingId\":\"binding-c\",\"policySetId\":\"policy-c\","
                            + "\"policyVersion\":1}").statusCode());

            String mission = "{\"missionId\":\"mission-c\",\"organizationId\":\"org-c\","
                    + "\"resourceSpaceId\":\"space-c\",\"policySetId\":\"policy-c\","
                    + "\"policyVersion\":1,\"goal\":\"offline mission\","
                    + "\"artifactContract\":[\"text\"],"
                    + "\"acceptanceConditions\":[\"submitted\"]}";
            HttpResponse<String> createdMission = postJson(client, port,
                    "/api/v1/organizations/org-c/missions", session.token(),
                    "c-mission-1", mission);
            assertEquals(201, createdMission.statusCode());
            assertTrue(createdMission.body().contains("\"missionId\":\"mission-c\""));
            assertEquals(200, get(client, port, "/api/v1/organizations/org-c/missions",
                    session.token()).statusCode());

            String plan = "{\"action\":\"PUBLISH\",\"planVersion\":1,"
                    + "\"source\":\"TEMPLATE\",\"nodes\":[{\"nodeId\":\"node-c\","
                    + "\"kind\":\"observe\",\"description\":\"offline\","
                    + "\"dependencies\":[]}]};";
            plan = plan.substring(0, plan.length() - 1);
            HttpResponse<String> publishedPlan = postJson(client, port,
                    "/api/v1/missions/mission-c/plans", session.token(),
                    "c-plan-publish-1", plan);
            assertEquals(201, publishedPlan.statusCode());
            assertEquals(200, postJson(client, port,
                    "/api/v1/missions/mission-c/plans", session.token(), "c-plan-confirm-1",
                    "{\"action\":\"CONFIRM\",\"planVersion\":1}").statusCode());
            assertEquals(200, get(client, port, "/api/v1/missions/mission-c/plans",
                    session.token()).statusCode());

            String runBody = "{\"planVersion\":1}";
            HttpResponse<String> started = postJson(client, port,
                    "/api/v1/missions/mission-c/runs", session.token(),
                    "c-run-start-1", runBody);
            assertEquals(201, started.statusCode(), started.body());
            String runId = JsonParser.parseString(started.body()).getAsJsonObject()
                    .get("runId").getAsString();
            HttpResponse<String> repeated = postJson(client, port,
                    "/api/v1/missions/mission-c/runs", session.token(),
                    "c-run-start-1", runBody);
            assertEquals(201, repeated.statusCode());
            assertEquals(started.body(), repeated.body());

            assertEquals(200, get(client, port, "/api/v1/missions/mission-c/runs",
                    session.token()).statusCode());
            assertEquals(200, get(client, port, "/api/v1/runs", session.token()).statusCode());
            assertEquals(200, get(client, port, "/api/v1/runs/" + runId,
                    session.token()).statusCode());
            HttpResponse<String> events = get(client, port,
                    "/api/v1/runs/" + runId + "/events?limit=1", session.token());
            assertEquals(200, events.statusCode());
            assertTrue(events.body().contains("\"items\""));
            assertTrue(events.body().contains("RUN_STARTED"));
            assertEquals(200, get(client, port,
                    "/api/v1/runs/" + runId + "/events?cursor=v1:0&limit=1", session.token())
                    .statusCode());
            assertEquals(400, get(client, port,
                    "/api/v1/runs/" + runId + "/events?cursor=bad", session.token()).statusCode());
            assertEquals(200, get(client, port,
                    "/api/v1/runs/" + runId + "/approvals", session.token()).statusCode());
            assertEquals(200, get(client, port, "/api/v1/approvals", session.token()).statusCode());
            assertEquals(200, get(client, port,
                    "/api/v1/runs/" + runId + "/artifacts", session.token()).statusCode());

            assertEquals(403, getWithScope(client, port, "/api/v1/runs/" + runId,
                    session.token(), "other-org").statusCode());
            assertEquals(403, postJsonWithScope(client, port,
                    "/api/v1/missions/mission-c/runs", session.token(), "c-run-scope-1",
                    runBody, "other-org").statusCode());
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path,
                                            String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) request.header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token);
        return client.send(request.GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, int port, String path,
                                             String token) throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient client, int port, String path,
                                                 String token, String idempotencyKey,
                                                 String body) throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", idempotencyKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> getWithScope(HttpClient client, int port, String path,
                                                     String token, String organizationId)
            throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("X-Organization-Id", organizationId)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJsonWithScope(HttpClient client, int port,
                                                          String path, String token,
                                                          String idempotencyKey, String body,
                                                          String organizationId) throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Organization-Id", organizationId)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static Set<String> tableNames(SqliteConnectionFactory factory) throws Exception {
        Set<String> result = new HashSet<>();
        try (Connection connection = factory.open();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) result.add(rows.getString(1));
        }
        return result;
    }
}
