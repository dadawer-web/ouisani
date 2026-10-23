package com.ouisani.aios.core.network;

import com.google.gson.JsonParser;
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

/**
 * Proves the default local HTTP composition creates real AgentInstance and
 * lease facts through the Router; no direct SQLite seeding or fake UI data is
 * used.  The adapter start remains explicit and is intentionally not inferred
 * from an adapterType string.
 */
class ControlPlaneNodeRouteTest {

    @TempDir
    Path tempDir;

    @Test
    void routesNodeThenApprovalAndArtifactAreVisibleThroughApi() throws Exception {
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
                    .issueSession("node-route-test");
            HttpClient client = HttpClient.newHttpClient();
            String token = session.token();
            String org = "org-node-route";
            String executor = "executor-node-route";
            String role = "role-node-route";
            String profile = "profile-node-route";
            String assignment = "assignment-node-route";
            String space = "space-node-route";
            String policy = "policy-node-route";
            String binding = "binding-node-route";
            String mission = "mission-node-route";
            String node = "node-node-route";

            assertEquals(201, post(client, port, "/api/v1/organizations", token,
                    "org-node-route", "{\"organizationId\":\"" + org
                            + "\",\"displayName\":\"Node Route\",\"status\":\"ACTIVE\"}").statusCode());
            assertEquals(201, post(client, port, "/api/v1/executors", token,
                    "executor-node-route", "{\"executorId\":\"" + executor
                            + "\",\"adapterType\":\"builtin-query\",\"protocolVersion\":\"1.0\","
                            + "\"governanceLevel\":\"GOVERNED\",\"capabilities\":[{"
                            + "\"capabilityId\":\"cap-node-read\",\"name\":\"read\","
                            + "\"schemaVersion\":\"1.0\",\"operations\":[\"read\"],"
                            + "\"minimumGovernance\":\"GOVERNED\"}]}").statusCode());
            HttpResponse<String> healthResponse = post(client, port,
                    "/api/v1/executors/" + executor + "/health", token,
                    "health-node-route", "{\"status\":\"AVAILABLE\",\"observedAt\":"
                            + (System.currentTimeMillis() + 1000) + "}");
            assertEquals(200, healthResponse.statusCode(), healthResponse.body());
            assertTrue(healthResponse.body().contains("AVAILABLE"), healthResponse.body());
            HttpResponse<String> roleResponse = post(client, port,
                    "/api/v1/organizations/" + org + "/roles", token, "role-node-route",
                    "{\"organizationId\":\"" + org
                            + "\",\"roleId\":\"" + role + "\",\"name\":\"Reader\","
                            + "\"description\":\"Read local resources\","
                            + "\"capabilityRequirements\":[{\"capabilityId\":\"cap-node-read\","
                            + "\"schemaVersion\":\"1.0\",\"requiredOperations\":[\"read\"],"
                            + "\"minimumGovernance\":\"GOVERNED\"}]}");
            assertEquals(201, roleResponse.statusCode(), roleResponse.body());
            HttpResponse<String> profileResponse = post(client, port,
                    "/api/v1/organizations/" + org + "/agent-profiles", token,
                    "profile-node-route", "{\"organizationId\":\"" + org
                            + "\",\"agentProfileId\":\"" + profile + "\",\"roleId\":\"" + role
                            + "\",\"displayName\":\"Reader Profile\"}");
            assertEquals(201, profileResponse.statusCode(), profileResponse.body());
            HttpResponse<String> assignmentResponse = post(client, port,
                    "/api/v1/organizations/" + org + "/executor-assignments", token,
                    "assignment-node-route", "{\"organizationId\":\"" + org
                            + "\",\"assignmentId\":\"" + assignment + "\",\"agentProfileId\":\""
                            + profile + "\",\"executorId\":\"" + executor + "\",\"priority\":0}");
            assertEquals(201, assignmentResponse.statusCode(), assignmentResponse.body());
            HttpResponse<String> spaceResponse = post(client, port,
                    "/api/v1/organizations/" + org + "/resource-spaces", token,
                    "space-node-route", "{\"organizationId\":\"" + org
                            + "\",\"resourceSpaceId\":\"" + space + "\",\"connectorType\":\"file\","
                            + "\"rootLocator\":\"resource://node-route\",\"readOnly\":true,"
                            + "\"writeAllowed\":false,\"prohibitedRanges\":[],\"retentionPolicy\":\"test\"}");
            assertEquals(201, spaceResponse.statusCode(), spaceResponse.body());
            assertEquals(201, post(client, port, "/api/v1/organizations/" + org + "/policies",
                    token, "policy-node-route", "{\"organizationId\":\"" + org
                            + "\",\"policySetId\":\"" + policy + "\",\"policyVersion\":1,"
                            + "\"allowedOperations\":[\"read\"],\"resourceSpaceIds\":[\"" + space + "\"]}").statusCode());
            assertEquals(201, post(client, port, "/api/v1/organizations/" + org + "/policy-bindings",
                    token, "binding-node-route", "{\"organizationId\":\"" + org
                            + "\",\"bindingId\":\"" + binding + "\",\"policySetId\":\"" + policy
                            + "\",\"policyVersion\":1,\"agentProfileId\":\"" + profile + "\"}").statusCode());
            assertEquals(201, post(client, port, "/api/v1/organizations/" + org + "/missions",
                    token, "mission-node-route", "{\"missionId\":\"" + mission
                            + "\",\"organizationId\":\"" + org + "\",\"resourceSpaceId\":\"" + space
                            + "\",\"policySetId\":\"" + policy + "\",\"policyVersion\":1,"
                            + "\"goal\":\"route metadata\",\"artifactContract\":[\"application/json\"],"
                            + "\"acceptanceConditions\":[\"stored\"]}").statusCode());
            assertEquals(201, post(client, port, "/api/v1/missions/" + mission + "/plans",
                    token, "plan-node-route", "{\"action\":\"PUBLISH\",\"planVersion\":1,"
                            + "\"source\":\"TEMPLATE\",\"nodes\":[{\"nodeId\":\"" + node
                            + "\",\"kind\":\"read\",\"description\":\"read\",\"dependencies\":[]}]}").statusCode());
            assertEquals(200, post(client, port, "/api/v1/missions/" + mission + "/plans",
                    token, "confirm-node-route", "{\"action\":\"CONFIRM\",\"planVersion\":1}").statusCode());
            HttpResponse<String> runResponse = post(client, port,
                    "/api/v1/missions/" + mission + "/runs", token, "start-node-route",
                    "{\"planVersion\":1}");
            assertEquals(201, runResponse.statusCode(), runResponse.body());
            String run = JsonParser.parseString(runResponse.body()).getAsJsonObject()
                    .get("runId").getAsString();

            String digest = "sha256:" + "a".repeat(64);
            HttpResponse<String> routed = post(client, port,
                    "/api/v1/runs/" + run + "/nodes/" + node + "/route", token,
                    "route-node-route", "{\"agentProfileId\":\"" + profile
                            + "\",\"agentInstanceId\":\"instance-node-route\","
                            + "\"assignmentLeaseId\":\"lease-node-route\",\"policyLeaseId\":\"policy-lease-node-route\","
                            + "\"policyBindingId\":\"" + binding + "\",\"resourceSpaceId\":\"" + space
                            + "\",\"policySetId\":\"" + policy + "\",\"resourceOperation\":\"read\","
                            + "\"actionDigest\":\"" + digest + "\",\"leaseSeconds\":60,\"budgetSeconds\":120}");
            assertEquals(201, routed.statusCode(), routed.body());
            assertTrue(routed.body().contains("instance-node-route"));

            HttpResponse<String> approval = post(client, port,
                    "/api/v1/runs/" + run + "/approvals", token, "approval-node-route",
                    "{\"decisionId\":\"decision-node-route\",\"agentInstanceId\":\"instance-node-route\","
                            + "\"actionId\":\"action-node-route\",\"actionDigest\":\"" + digest
                            + "\",\"parameterSummary\":\"read metadata\",\"risk\":\"HIGH\","
                            + "\"delegationId\":\"delegation-node-route\",\"policySetId\":\"" + policy
                            + "\",\"ruleId\":\"default-deny\",\"capability\":\"read\","
                            + "\"resourceSpaceId\":\"" + space + "\",\"ttlSeconds\":60}");
            assertEquals(201, approval.statusCode(), approval.body());

            HttpResponse<String> artifact = post(client, port,
                    "/api/v1/runs/" + run + "/artifacts", token, "artifact-node-route",
                    "{\"artifactId\":\"artifact-node-route\",\"producerAgentId\":\"instance-node-route\","
                            + "\"producerExecutorId\":\"" + executor + "\",\"mediaType\":\"application/json\","
                            + "\"schemaVersion\":\"1.0\",\"locationRef\":\"resource://node-route/result.json\","
                            + "\"contentDigest\":\"sha256:" + "b".repeat(64) + "\",\"size\":42}");
            assertEquals(200, artifact.statusCode(), artifact.body());
            assertTrue(artifact.body().contains("EVIDENCE_GAP"), artifact.body());
            assertEquals(200, get(client, port, "/api/v1/runs/" + run + "/approvals", token).statusCode());
            assertTrue(get(client, port, "/api/v1/runs/" + run + "/approvals", token)
                    .body().contains("decision-node-route"));
            assertTrue(get(client, port, "/api/v1/runs/" + run + "/artifacts", token)
                    .body().contains("artifact-node-route"));
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path, String token)
            throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, int port, String path,
                                              String token, String key, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
