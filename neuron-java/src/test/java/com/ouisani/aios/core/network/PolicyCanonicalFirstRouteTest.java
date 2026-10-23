package com.ouisani.aios.core.network;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.TaskScheduler;
import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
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
import java.time.Clock;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the v1 legacy policy endpoint imports the canonical fact first and
 * only then materializes the old P1 projection.
 */
class PolicyCanonicalFirstRouteTest {

    @TempDir
    Path tempDir;

    @Test
    void canonicalFirstIsIdempotentScopedAndRunBindingIsQueryable() throws Exception {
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
                    .issueSession("policy-canonical-first-test");
            HttpClient client = HttpClient.newHttpClient();

            assertEquals(201, post(client, port, "/api/v1/organizations", session.token(),
                    "policy-org-a", "{\"organizationId\":\"org-policy-a\","
                            + "\"displayName\":\"Policy A\",\"status\":\"ACTIVE\"}").statusCode());
            assertEquals(201, post(client, port, "/api/v1/organizations", session.token(),
                    "policy-org-b", "{\"organizationId\":\"org-policy-b\","
                            + "\"displayName\":\"Policy B\",\"status\":\"ACTIVE\"}").statusCode());
            createResourceSpace(client, port, session.token(), "org-policy-a", "space-policy-a",
                    "space-a-create");
            createResourceSpace(client, port, session.token(), "org-policy-b", "space-policy-b",
                    "space-b-create");

            String policyBody = policyBody("org-policy-a", "policy-canonical-first",
                    "space-policy-a", "read");
            HttpResponse<String> first = post(client, port,
                    "/api/v1/organizations/org-policy-a/policies", session.token(),
                    "policy-first", policyBody);
            assertEquals(201, first.statusCode(), first.body());

            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(config.databasePath()));
            PolicyVersionApplicationService policies = new PolicyVersionApplicationService(
                    database, new NoopPublisher(), Clock.systemUTC());
            PolicySetRef policyRef = new PolicySetRef(new StableId("policy-canonical-first"), 1);
            assertTrue(policies.find(policyRef).isPresent(),
                    "canonical PolicyVersion must exist before the P1 projection is read");
            assertEquals(1, countPolicy(database, "policy_sets", "org-policy-a",
                    "policy-canonical-first"));
            assertEquals(1, countPolicy(database, "policy_versions", "org-policy-a",
                    "policy-canonical-first"));

            HttpResponse<String> repeated = post(client, port,
                    "/api/v1/organizations/org-policy-a/policies", session.token(),
                    "policy-first-retry", policyBody);
            assertEquals(200, repeated.statusCode(), repeated.body());
            assertEquals(1, countPolicy(database, "policy_sets", "org-policy-a",
                    "policy-canonical-first"));
            assertEquals(1, countPolicy(database, "policy_versions", "org-policy-a",
                    "policy-canonical-first"));

            HttpResponse<String> conflictingProjection = post(client, port,
                    "/api/v1/organizations/org-policy-a/policies", session.token(),
                    "policy-conflict", policyBody("org-policy-a", "policy-canonical-first",
                            "space-policy-a", "write"));
            assertEquals(409, conflictingProjection.statusCode(), conflictingProjection.body());
            assertTrue(conflictingProjection.body().contains("POLICY_SET_PROJECTION_CONFLICT"));
            assertEquals(1, countPolicy(database, "policy_versions", "org-policy-a",
                    "policy-canonical-first"));

            HttpResponse<String> crossOrganization = post(client, port,
                    "/api/v1/organizations/org-policy-a/policies", session.token(),
                    "policy-cross-org", policyBody("org-policy-a", "policy-cross-org",
                            "space-policy-b", "read"));
            assertEquals(422, crossOrganization.statusCode(), crossOrganization.body());
            assertTrue(crossOrganization.body().contains("RESOURCE_ORGANIZATION_MISMATCH"));
            assertFalse(policies.find(new PolicySetRef(new StableId("policy-cross-org"), 1)).isPresent());
            assertEquals(0, countPolicy(database, "policy_sets", "org-policy-a",
                    "policy-cross-org"));

            HttpResponse<String> canonicalFailure = post(client, port,
                    "/api/v1/organizations/org-policy-a/policies", session.token(),
                    "policy-version-gap", policyBodyWithVersion("org-policy-a",
                            "policy-version-gap", 2, "space-policy-a", "read"));
            assertEquals(409, canonicalFailure.statusCode(), canonicalFailure.body());
            assertTrue(canonicalFailure.body().contains("POLICY_VERSION_CONFLICT"));
            assertFalse(policies.find(new PolicySetRef(new StableId("policy-version-gap"), 2)).isPresent());
            assertEquals(0, countPolicy(database, "policy_sets", "org-policy-a",
                    "policy-version-gap"));

            assertEquals(201, post(client, port,
                    "/api/v1/organizations/org-policy-a/policy-bindings", session.token(),
                    "policy-binding", "{\"organizationId\":\"org-policy-a\","
                            + "\"bindingId\":\"binding-canonical-first\","
                            + "\"policySetId\":\"policy-canonical-first\","
                            + "\"policyVersion\":1}").statusCode());
            assertEquals(200, post(client, port,
                    "/api/v1/organizations/org-policy-a/policy-bindings", session.token(),
                    "policy-binding-retry", "{\"organizationId\":\"org-policy-a\","
                            + "\"bindingId\":\"binding-canonical-first\","
                            + "\"policySetId\":\"policy-canonical-first\","
                            + "\"policyVersion\":1}").statusCode());
            assertEquals(1, countPolicy(database, "policy_version_bindings", "org-policy-a",
                    "policy-canonical-first"));
            assertEquals(1, countPolicy(database, "policy_bindings", "org-policy-a",
                    "policy-canonical-first"));
            assertEquals(201, post(client, port,
                    "/api/v1/organizations/org-policy-a/missions", session.token(),
                    "policy-mission", "{\"missionId\":\"mission-canonical-first\","
                            + "\"organizationId\":\"org-policy-a\","
                            + "\"resourceSpaceId\":\"space-policy-a\","
                            + "\"policySetId\":\"policy-canonical-first\","
                            + "\"policyVersion\":1,\"goal\":\"policy route binding\","
                            + "\"artifactContract\":[\"text\"],"
                            + "\"acceptanceConditions\":[\"stored\"]}").statusCode());
            assertEquals(201, post(client, port,
                    "/api/v1/missions/mission-canonical-first/plans", session.token(),
                    "policy-plan", "{\"action\":\"PUBLISH\",\"planVersion\":1,"
                            + "\"source\":\"TEMPLATE\",\"nodes\":[{\"nodeId\":\"node-policy\","
                            + "\"kind\":\"read\",\"description\":\"read\",\"dependencies\":[]}]}").statusCode());
            assertEquals(200, post(client, port,
                    "/api/v1/missions/mission-canonical-first/plans", session.token(),
                    "policy-plan-confirm", "{\"action\":\"CONFIRM\",\"planVersion\":1}").statusCode());
            HttpResponse<String> started = post(client, port,
                    "/api/v1/missions/mission-canonical-first/runs", session.token(),
                    "policy-run", "{\"planVersion\":1}");
            assertEquals(201, started.statusCode(), started.body());
            String runId = JsonParser.parseString(started.body()).getAsJsonObject()
                    .get("runId").getAsString();
            assertEquals(policyRef, policies.findRunBinding(new StableId(runId)).orElseThrow().policySet());
        } finally {
            server.stop();
        }
    }

    private static void createResourceSpace(HttpClient client, int port, String token,
                                             String organizationId, String resourceSpaceId,
                                             String key) throws Exception {
        HttpResponse<String> response = post(client, port,
                "/api/v1/organizations/" + organizationId + "/resource-spaces", token, key,
                "{\"organizationId\":\"" + organizationId + "\","
                        + "\"resourceSpaceId\":\"" + resourceSpaceId + "\","
                        + "\"connectorType\":\"file\",\"rootLocator\":\"resource://"
                        + resourceSpaceId + "\",\"readOnly\":true,\"writeAllowed\":false,"
                        + "\"prohibitedRanges\":[],\"retentionPolicy\":\"test\"}");
        assertEquals(201, response.statusCode(), response.body());
    }

    private static String policyBody(String organizationId, String policySetId,
                                     String resourceSpaceId, String operation) {
        return policyBodyWithVersion(organizationId, policySetId, 1, resourceSpaceId, operation);
    }

    private static String policyBodyWithVersion(String organizationId, String policySetId,
                                                long version, String resourceSpaceId,
                                                String operation) {
        return "{\"organizationId\":\"" + organizationId + "\","
                + "\"policySetId\":\"" + policySetId + "\",\"policyVersion\":" + version
                + ",\"allowedOperations\":[\"" + operation + "\"],"
                + "\"resourceSpaceIds\":[\"" + resourceSpaceId + "\"]}";
    }

    private static HttpResponse<String> post(HttpClient client, int port, String path,
                                             String token, String key, String body) throws Exception {
        return client.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + path))
                        .header("Cookie", LocalSessionManager.COOKIE_NAME + "=" + token)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static long countPolicy(SqliteConnectionFactory database, String table,
                                    String organizationId, String policySetId) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + table
                            + " WHERE organization_id = ? AND policy_set_id = ?")) {
                statement.setString(1, organizationId);
                statement.setString(2, policySetId);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    private static final class NoopPublisher implements DomainEventPublisher {
        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "test");
        }
    }
}
