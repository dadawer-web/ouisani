package com.ouisani.aios.core.network;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.TaskScheduler;
import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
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

/** Local-only HTTP contract test: no provider, model or public network is used. */
class ApprovalEvidenceRouteTest {

    @TempDir
    Path tempDir;

    @Test
    void approvalEffectTtlAndEvidenceRoutesFailClosed() throws Exception {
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
                    .issueSession("approval-evidence-route-test");
            HttpClient client = HttpClient.newHttpClient();
            String org = "org-c-route";
            String space = "space-c-route";
            String policy = "policy-c-route";
            String mission = "mission-c-route";
            setupControlFacts(client, port, session.token(), org, space, policy, mission);
            String started = postJson(client, port, "/api/v1/missions/" + mission + "/runs",
                    session.token(), "run-c-start", "{\"planVersion\":1}").body();
            String run = JsonParser.parseString(started).getAsJsonObject().get("runId").getAsString();
            seedAgentInstance(run);

            HttpResponse<String> delegation = postJson(client, port,
                    "/api/v1/runs/" + run + "/delegations", session.token(),
                    "delegation-create-c", "{" +
                            "\"delegationId\":\"delegation-c-route\",\"delegatorAgentInstanceId\":\"instance-c-delegator\"," +
                            "\"delegateeAgentInstanceId\":\"instance-c-route\",\"capabilities\":[\"observe\"]," +
                            "\"resourceSpaceId\":\"" + space + "\",\"resourceGrants\":[\"observe\"]," +
                            "\"maxActions\":1,\"ttlSeconds\":60,\"reason\":\"route-test\"}");
            assertEquals(201, delegation.statusCode(), delegation.body());
            assertTrue(delegation.body().contains("\"status\":\"ACTIVE\""));
            assertEquals(201, postJson(client, port,
                    "/api/v1/runs/" + run + "/delegations", session.token(),
                    "delegation-create-c", "{" +
                            "\"delegationId\":\"delegation-c-route\",\"delegatorAgentInstanceId\":\"instance-c-delegator\"," +
                            "\"delegateeAgentInstanceId\":\"instance-c-route\",\"capabilities\":[\"observe\"]," +
                            "\"resourceSpaceId\":\"" + space + "\",\"resourceGrants\":[\"observe\"]," +
                            "\"maxActions\":1,\"ttlSeconds\":60,\"reason\":\"route-test\"}").statusCode());
            assertEquals(200, get(client, port, "/api/v1/runs/" + run + "/delegations",
                    session.token()).statusCode());

            String request = "{" +
                    "\"decisionId\":\"decision-c-route\",\"agentInstanceId\":\"instance-c-route\"," +
                    "\"actionId\":\"action-c-route\",\"actionDigest\":\"digest-c-route\"," +
                    "\"parameterSummary\":\"bounded summary\",\"risk\":\"HIGH\"," +
                    "\"delegationId\":\"delegation-c-route\",\"policySetId\":\"" + policy + "\"," +
                    "\"policyVersion\":1,\"ruleId\":\"rule-c-route\",\"capability\":\"file.write\"," +
                    "\"resourceSpaceId\":\"" + space + "\",\"ttlSeconds\":60}";
            HttpResponse<String> createdApproval = postJson(client, port,
                    "/api/v1/runs/" + run + "/approvals", session.token(),
                    "approval-create-c", request);
            assertEquals(201, createdApproval.statusCode(), createdApproval.body());

            String decisionPrefix = "{\"decisionId\":\"decision-c-route\",\"agentInstanceId\":\"instance-c-route\"," +
                    "\"actionDigest\":\"digest-c-route\",\"response\":";
            assertEquals(422, postJson(client, port, "/api/v1/runs/" + run + "/approvals",
                    session.token(), "approval-unknown-c", decisionPrefix + "\"PROMOTE\"}").statusCode());
            assertEquals(422, postJson(client, port, "/api/v1/runs/" + run + "/approvals",
                    session.token(), "approval-always-c", decisionPrefix + "\"ALLOW_ALWAYS\"}").statusCode());
            assertEquals(422, postJson(client, port, "/api/v1/runs/" + run + "/approvals",
                    session.token(), "approval-empty-c", decisionPrefix + "\"\"}").statusCode());
            HttpResponse<String> denied = postJson(client, port,
                    "/api/v1/runs/" + run + "/approvals", session.token(), "approval-deny-c",
                    decisionPrefix + "\"DENY\"}");
            assertEquals(200, denied.statusCode());
            assertTrue(denied.body().contains("\"status\":\"DENIED\""));

            HttpResponse<String> filtered = get(client, port,
                    "/api/v1/approvals?organizationId=" + org + "&risk=HIGH&status=DENIED",
                    session.token());
            assertEquals(200, filtered.statusCode());
            assertTrue(filtered.body().contains("decision-c-route"));

            String secondApproval = request.replace("decision-c-route", "decision-c-route-2")
                    .replace("action-c-route", "action-c-route-2")
                    .replace("digest-c-route", "digest-c-route-2");
            assertEquals(201, postJson(client, port, "/api/v1/runs/" + run + "/approvals",
                    session.token(), "approval-create-c-2", secondApproval).statusCode());
            HttpResponse<String> revoked = postJson(client, port,
                    "/api/v1/runs/" + run + "/approvals/decision-c-route-2/revoke",
                    session.token(), "approval-revoke-c-2", "{\"reason\":\"operator-revoked\"}");
            assertEquals(200, revoked.statusCode(), revoked.body());
            assertTrue(revoked.body().contains("\"status\":\"REVOKED\""));

            HttpResponse<String> lease = postJson(client, port,
                    "/api/v1/runs/" + run + "/policy-leases", session.token(), "lease-create-c",
                    "{\"resourceSpaceId\":\"" + space + "\",\"policySetId\":\"" + policy
                            + "\",\"policyVersion\":1,\"bindingId\":\"binding-c-route\","
                            + "\"capability\":\"observe\",\"ttlSeconds\":60}");
            assertEquals(201, lease.statusCode(), lease.body());
            assertTrue(lease.body().contains("organization/resourceSpace/run/capability/ttl"));

            assertEquals(200, get(client, port, "/api/v1/runs/" + run + "/evidence",
                    session.token()).statusCode());
            assertEquals(200, get(client, port, "/api/v1/runs/" + run + "/artifacts",
                    session.token()).statusCode());
            HttpResponse<String> replay = get(client, port,
                    "/api/v1/runs/" + run + "/evidence/replay", session.token());
            assertEquals(200, replay.statusCode(), replay.body());
            assertTrue(replay.body().contains("\"bundleChecksum\":"));
            HttpResponse<String> export = postJson(client, port,
                    "/api/v1/runs/" + run + "/evidence/export", session.token(),
                    "evidence-export-c", "{\"scope\":\"RUN_DEFAULT\"}");
            assertEquals(201, export.statusCode(), export.body());
            assertTrue(export.body().contains("\"manifestDigest\":"));
            assertTrue(export.body().contains("\"privateMemory\":\"REDACTED\""));
        } finally {
            server.stop();
        }
    }

    private void seedAgentInstance(String runId) {
        SqliteConnectionFactory database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("user-data/var/db/memory/aios-memory.sqlite3")));
        SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status,
                                                created_at, updated_at)
                    VALUES (?, ?, ?, NULL, NULL, 'CREATED', 0, 0)
                    """)) {
                statement.setString(1, "instance-c-route");
                statement.setString(2, runId);
                statement.setString(3, "node-c-route");
                statement.executeUpdate();
                statement.setString(1, "instance-c-delegator");
                statement.setString(2, runId);
                statement.setString(3, "node-c-route");
                statement.executeUpdate();
            }
            return null;
        });
    }

    private void setupControlFacts(HttpClient client, int port, String token, String org,
                                   String space, String policy, String mission) throws Exception {
        assertEquals(201, postJson(client, port, "/api/v1/organizations", token, "org-c-route",
                "{\"organizationId\":\"" + org + "\",\"displayName\":\"C Route\",\"status\":\"ACTIVE\"}").statusCode());
        assertEquals(201, postJson(client, port, "/api/v1/organizations/" + org + "/resource-spaces",
                token, "space-c-route", "{\"organizationId\":\"" + org + "\",\"resourceSpaceId\":\"" + space +
                        "\",\"connectorType\":\"file\",\"rootLocator\":\"C:/temp/c-route\",\"readOnly\":true,\"writeAllowed\":false,\"prohibitedRanges\":[],\"retentionPolicy\":\"test-only\"}").statusCode());
        assertEquals(201, postJson(client, port, "/api/v1/organizations/" + org + "/policies", token,
                "policy-c-route", "{\"organizationId\":\"" + org + "\",\"policySetId\":\"" + policy +
                        "\",\"policyVersion\":1,\"allowedOperations\":[\"observe\"],\"resourceSpaceIds\":[\"" + space + "\"]}").statusCode());
        assertEquals(201, postJson(client, port, "/api/v1/organizations/" + org + "/missions", token,
                "mission-c-route", "{\"missionId\":\"" + mission + "\",\"organizationId\":\"" + org +
                        "\",\"resourceSpaceId\":\"" + space + "\",\"policySetId\":\"" + policy +
                        "\",\"policyVersion\":1,\"goal\":\"offline\",\"artifactContract\":[\"text\"],\"acceptanceConditions\":[\"submitted\"]}").statusCode());
        assertEquals(201, postJson(client, port, "/api/v1/missions/" + mission + "/plans", token,
                "plan-c-route", "{\"action\":\"PUBLISH\",\"planVersion\":1,\"source\":\"TEMPLATE\",\"nodes\":[{\"nodeId\":\"node-c-route\",\"kind\":\"observe\",\"description\":\"offline\",\"dependencies\":[]}]}").statusCode());
        assertEquals(200, postJson(client, port, "/api/v1/missions/" + mission + "/plans", token,
                "plan-confirm-c-route", "{\"action\":\"CONFIRM\",\"planVersion\":1}").statusCode());
        assertEquals(201, postJson(client, port, "/api/v1/organizations/" + org
                + "/policy-bindings", token, "binding-c-route", "{\"organizationId\":\"" + org
                + "\",\"bindingId\":\"binding-c-route\",\"policySetId\":\"" + policy
                + "\",\"policyVersion\":1,\"missionId\":\"" + mission + "\"}").statusCode());
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path, String token)
            throws Exception {
        return client.send(HttpRequest.newBuilder().uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient client, int port, String path,
                                                  String token, String idempotencyKey, String body)
            throws Exception {
        return client.send(HttpRequest.newBuilder().uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", idempotencyKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
