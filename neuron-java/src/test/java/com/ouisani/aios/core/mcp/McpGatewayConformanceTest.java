package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.ToolContext;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline P4-05 contract tests.  The fake server is deliberately hostile;
 * it is used to prove the gateway fails closed, not to stand in for a real
 * MCP provider in a product certification claim.
 */
class McpGatewayConformanceTest {
    private static final Instant NOW = Instant.parse("2026-09-05T00:00:00Z");
    private static final StableId ORG = new StableId("org-mcp-gateway");
    private static final StableId RUN = new StableId("run-mcp-gateway");
    private static final StableId NODE = new StableId("node-mcp-gateway");
    private static final StableId AGENT = new StableId("agent-mcp-gateway");
    private static final StableId PARENT = new StableId("parent-mcp-gateway");
    private static final StableId DELEGATION = new StableId("delegation-mcp-gateway");
    private static final StableId EXECUTOR = new StableId("executor-mcp-gateway");
    private static final StableId ROUTE = new StableId("route-mcp-gateway");
    private static final StableId POLICY = new StableId("policy-mcp-gateway");
    private static final StableId SPACE = new StableId("space-mcp-gateway");
    private static final String SERVER = "fixture-server";
    private static final String IDENTITY = "mcp-fixture-identity-v1";
    private static final SecretRef SECRET_REF = new SecretRef("env:mcp:FIXTURE_TOKEN");

    @Test
    void discoveryCreatesVersionedDescriptorsAndHonestLevels() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, true);

        GovernedMcpGateway.DiscoveryResult result = gateway.discover(discoveryContext());

        assertTrue(result.success(), result.reasonCode());
        assertNotNull(result.manifest());
        assertEquals(2, result.manifest().capabilities().size());
        McpCapabilityDescriptor read = result.manifest().find("read_value").orElseThrow();
        McpCapabilityDescriptor write = result.manifest().find("write_value").orElseThrow();
        assertEquals("1.0", read.schemaVersion());
        assertEquals(GovernanceLevel.GOVERNED, read.verifiedGovernance());
        assertEquals(GovernanceLevel.MANAGED, write.verifiedGovernance());
        assertEquals(SECRET_REF.key(), read.toWire().get("credentialRef"));
        assertFalse(read.toWire().toString().contains("Bearer raw-fixture-secret"));
    }

    @Test
    void parametersAreNormalizedBeforeActionDigestAndCall() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, true);
        GovernedMcpGateway.DiscoveryResult discovered = gateway.discover(discoveryContext());
        String schemaDigest = discovered.manifest().find("read_value").orElseThrow().schemaDigest();

        GovernedMcpGateway.ExecutionResult result = gateway.execute(request(
                "read_value", "{\"value\":\"safe\",\"query\":\"x\"}", schemaDigest,
                "action-mcp-gateway-normalize", "idempotency-mcp-gateway-normalize"));

        assertTrue(result.success(), result.reasonCode());
        assertEquals(1, server.calls.get());
        assertTrue(server.lastCall.jsonMessage().contains("\"query\":\"x\""));
        assertTrue(server.lastCall.action().actionDigest().startsWith("sha256:"));
        assertTrue(server.lastCall.action().parametersJson().contains("mcpMessage"));
    }

    @Test
    void unknownToolInvalidArgumentsAndSchemaChangesAreFailClosed() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, true);
        GovernedMcpGateway.DiscoveryResult discovered = gateway.discover(discoveryContext());
        String digest = discovered.manifest().find("read_value").orElseThrow().schemaDigest();

        GovernedMcpGateway.ExecutionResult unknown = gateway.execute(request(
                "not_discovered", "{}", digest, "action-unknown", "idem-unknown"));
        GovernedMcpGateway.ExecutionResult invalid = gateway.execute(request(
                "read_value", "{\"query\":7,\"value\":\"safe\"}", digest,
                "action-invalid", "idem-invalid"));
        assertFalse(unknown.success());
        assertEquals("mcp_unknown_tool", unknown.reasonCode());
        assertFalse(invalid.success());
        assertEquals(0, server.calls.get());

        server.discoveryJson = changedDiscoveryJson();
        GovernedMcpGateway.DiscoveryResult changed = gateway.discover(discoveryContext());
        assertFalse(changed.success());
        assertEquals("mcp_schema_changed", changed.reasonCode());
        assertEquals(discovered.manifest().manifestDigest(), gateway.activeManifest().orElseThrow().manifestDigest());
    }

    @Test
    void incompatibleFakeServerIdentityAndSchemaAreRejectedBeforeProjection() {
        RecordingServer malformed = new RecordingServer(
                "{\"tools\":[{\"name\":\"bad\",\"inputSchema\":{\"type\":\"string\"}}]}");
        GovernedMcpGateway malformedGateway = gateway(malformed, true);
        GovernedMcpGateway.DiscoveryResult malformedResult = malformedGateway.discover(discoveryContext());
        assertFalse(malformedResult.success());
        assertEquals("mcp_schema_root_must_be_object", malformedResult.reasonCode());
        assertTrue(malformedGateway.activeManifest().isEmpty());

        RecordingServer spoofed = new RecordingServer(discoveryJson());
        spoofed.serverIdentity = "spoofed-server-identity";
        GovernedMcpGateway spoofedGateway = gateway(spoofed, true);
        GovernedMcpGateway.DiscoveryResult spoofedResult = spoofedGateway.discover(discoveryContext());
        assertFalse(spoofedResult.success());
        assertEquals("mcp_server_identity_mismatch", spoofedResult.reasonCode());
        assertTrue(spoofedGateway.activeManifest().isEmpty());
    }

    @Test
    void callerMustPresentCurrentSchemaDigestAndUseSecretRefForCredentials() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, true);
        String digest = gateway.discover(discoveryContext()).manifest()
                .find("read_value").orElseThrow().schemaDigest();

        GovernedMcpGateway.ExecutionResult stale = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}",
                "sha256:caller-supplied-stale", "action-stale-digest", "idem-stale-digest"));
        GovernedMcpGateway.ExecutionResult secret = gateway.execute(request(
                "read_value", "{\"query\":\"Bearer raw-fixture-secret\",\"value\":\"safe\"}",
                digest, "action-secret-argument", "idem-secret-argument"));
        assertFalse(stale.success());
        assertEquals("mcp_schema_digest_mismatch", stale.reasonCode());
        assertFalse(secret.success());
        assertEquals("mcp_secret_in_arguments_use_secret_ref", secret.reasonCode());
        assertEquals(0, server.calls.get());
    }

    @Test
    void disconnectTimeoutAndDuplicateResponseNeverBecomeSuccess() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, true);
        String digest = gateway.discover(discoveryContext()).manifest()
                .find("read_value").orElseThrow().schemaDigest();

        server.connected = false;
        GovernedMcpGateway.ExecutionResult disconnected = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-disconnected", "idem-disconnected"));
        assertFalse(disconnected.success());
        assertEquals("mcp_connection_unavailable", disconnected.reasonCode());

        server.connected = true;
        server.timedOut = true;
        GovernedMcpGateway.ExecutionResult timedOut = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-timeout", "idem-timeout"));
        assertFalse(timedOut.success());
        assertEquals("mcp_call_timeout", timedOut.reasonCode());

        server.timedOut = false;
        server.observedSchemaDigest = "sha256:stale-schema";
        GovernedMcpGateway.ExecutionResult schemaChanged = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-schema-changed", "idem-schema-changed"));
        assertFalse(schemaChanged.success());
        assertEquals("mcp_schema_changed", schemaChanged.reasonCode());

        server.observedSchemaDigest = null;
        server.fixedResponseId = "response-reused";
        GovernedMcpGateway.ExecutionResult first = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-first", "idem-first"));
        GovernedMcpGateway.ExecutionResult duplicate = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-second", "idem-second"));
        assertTrue(first.success(), first.reasonCode());
        assertFalse(duplicate.success());
        assertEquals("mcp_duplicate_response", duplicate.reasonCode());
    }

    @Test
    void unverifiedServerSideEffectsCannotClaimGovernedAndSecretsAreRedacted() {
        RecordingServer server = new RecordingServer(discoveryJson());
        GovernedMcpGateway gateway = gateway(server, false);
        GovernedMcpGateway.DiscoveryResult discovered = gateway.discover(discoveryContext());
        String digest = discovered.manifest().find("write_value").orElseThrow().schemaDigest();
        assertEquals(GovernanceLevel.MANAGED,
                discovered.manifest().find("write_value").orElseThrow().verifiedGovernance());

        GovernedMcpGateway.ExecutionResult rejected = gateway.execute(request(
                "write_value", "{\"value\":\"safe\"}", digest,
                "action-write-unmanaged", "idem-write-unmanaged"));
        assertFalse(rejected.success());
        assertEquals("mcp_action_boundary_required", rejected.reasonCode());
        assertEquals(0, server.calls.get());

        server = new RecordingServer(discoveryJson());
        gateway = gateway(server, true);
        digest = gateway.discover(discoveryContext()).manifest()
                .find("read_value").orElseThrow().schemaDigest();
        server.resultSummary = "Authorization: Bearer raw-fixture-secret";
        GovernedMcpGateway.ExecutionResult safe = gateway.execute(request(
                "read_value", "{\"query\":\"x\",\"value\":\"safe\"}", digest,
                "action-secret-output", "idem-secret-output"));
        assertTrue(safe.success(), safe.reasonCode());
        assertFalse(safe.resultSummary().contains("raw-fixture-secret"));
        assertTrue(safe.resultSummary().contains("[REDACTED]"));
    }

    private GovernedMcpGateway gateway(RecordingServer server, boolean canonical) {
        return new GovernedMcpGateway(IDENTITY, SERVER, "2024-11-05", SECRET_REF,
                server, server.withCanonical(canonical),
                (identity, tool, schema) -> "read_value".equals(tool),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private GovernedMcpGateway.ExecutionRequest request(String tool, String arguments,
                                                        String schemaDigest, String actionId,
                                                        String idempotencyKey) {
        GovernedMcpGateway.ActionTemplate template = new GovernedMcpGateway.ActionTemplate(
                ORG.value(), "workflow-mcp-gateway", RUN.value(), "trace-mcp-gateway",
                AGENT.value(), PARENT.value(), DELEGATION.value(), NODE.value(), 1,
                "execute", actionId, idempotencyKey, EXECUTOR.value(), POLICY.value(), null,
                NOW.toEpochMilli(), 0L);
        DelegationLeaseService.ActionContext delegation = new DelegationLeaseService.ActionContext(
                ORG, RUN, AGENT, DELEGATION, "mcp.call",
                new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("mcp.call")));
        return new GovernedMcpGateway.ExecutionRequest(SERVER, tool, arguments, template,
                new ToolContext(AGENT.value(), null, "/work"), new PermissionChecker(),
                delegation, this::evidenceFor, schemaDigest, Duration.ofSeconds(2));
    }

    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceFor(ActionEnvelope action) {
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, new StableId("profile-mcp-gateway"), AGENT,
                        EXECUTOR, new StableId("assignment-mcp-gateway"),
                        new StableId("policy-lease-mcp-gateway"), POLICY, 1, SPACE,
                        "rules-v1", action.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        new StableId(action.actionId()), ORG, RUN, NODE, ROUTE, DELEGATION,
                        POLICY, null, AGENT, "mcp.call", action.actionType(),
                        action.actionDigest(), "normalized MCP parameters", NOW);
        return new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                route, actionFact, new StableId("result-" + action.actionId()));
    }

    private McpDiscoveryExecutionContext discoveryContext() {
        ActionEnvelope action = ActionEnvelope.forTool(
                ORG.value(), "workflow-mcp-gateway", RUN.value(), "trace-mcp-discovery",
                AGENT.value(), PARENT.value(), DELEGATION.value(), NODE.value(), 1,
                McpDiscoveryExecutionContext.DISCOVERY_TOOL_NAME, "read",
                "mcp://" + SERVER + "/tools/list", "{\"serverName\":\"" + SERVER + "\"}",
                "action-mcp-discovery", "idem-mcp-discovery", EXECUTOR.value(), POLICY.value(), null);
        DelegationLeaseService.ActionContext delegation = new DelegationLeaseService.ActionContext(
                ORG, RUN, AGENT, DELEGATION, "mcp.discovery",
                new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("mcp.discovery")));
        return new McpDiscoveryExecutionContext(action, new PermissionChecker(), delegation,
                evidenceFor(action));
    }

    private static String discoveryJson() {
        return "{\"tools\":["
                + "{\"name\":\"read_value\",\"description\":\"read only; Bearer raw-fixture-secret\","
                + "\"inputSchema\":{\"type\":\"object\",\"properties\":{"
                + "\"query\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"}},"
                + "\"required\":[\"query\",\"value\"],\"additionalProperties\":false}},"
                + "{\"name\":\"write_value\",\"description\":\"writes remote state\","
                + "\"inputSchema\":{\"type\":\"object\",\"properties\":{"
                + "\"value\":{\"type\":\"string\"}},\"required\":[\"value\"],"
                + "\"additionalProperties\":false}}]}";
    }

    private static String changedDiscoveryJson() {
        return discoveryJson().replace("\"query\":{\"type\":\"string\"}",
                "\"query\":{\"type\":\"integer\"}");
    }

    private static final class RecordingServer implements GovernedMcpGateway.DiscoveryPort {
        private volatile String discoveryJson;
        private volatile boolean connected = true;
        private volatile boolean timedOut;
        private volatile String fixedResponseId;
        private volatile String serverIdentity = IDENTITY;
        private volatile String observedSchemaDigest;
        private volatile String resultSummary = "deterministic result";
        private final AtomicInteger calls = new AtomicInteger();
        private CallRequestSnapshot lastCall;

        private RecordingServer(String discoveryJson) {
            this.discoveryJson = discoveryJson;
        }

        @Override public boolean connected() { return connected; }

        @Override public GovernedMcpGateway.DiscoveryResponse discover(McpDiscoveryExecutionContext context) {
            return new GovernedMcpGateway.DiscoveryResponse(true, discoveryJson,
                    "mcp_discovery_completed", connected, serverIdentity, "2024-11-05");
        }

        private GovernedMcpGateway.CallPort withCanonical(boolean canonical) {
            RecordingServer owner = this;
            return new GovernedMcpGateway.CallPort() {
                @Override public boolean connected() { return owner.connected; }

                @Override public boolean hasCanonicalGovernance() { return canonical; }

                @Override public GovernedMcpGateway.CallResponse call(
                        GovernedMcpGateway.CallRequest request) {
                    owner.calls.incrementAndGet();
                    owner.lastCall = new CallRequestSnapshot(request.action(), request.jsonMessage());
                    if (owner.timedOut) {
                        return new GovernedMcpGateway.CallResponse(false, false, null, "", 
                                request.expectedSchemaDigest(), true, owner.connected,
                                "mcp_call_timeout");
                    }
                    return new GovernedMcpGateway.CallResponse(true, false,
                            owner.fixedResponseId == null ? request.action().actionId() : owner.fixedResponseId,
                            owner.resultSummary, owner.observedSchemaDigest == null
                                    ? request.expectedSchemaDigest() : owner.observedSchemaDigest, false,
                            owner.connected, "mcp_call_completed");
                }
            };
        }
    }

    private record CallRequestSnapshot(ActionEnvelope action, String jsonMessage) {
    }
}
