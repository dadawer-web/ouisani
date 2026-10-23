package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.McpTool;
import com.ouisani.aios.core.tool.ToolContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * The application boundary for MCP discovery and execution.
 *
 * <p>The gateway deliberately has no Registry lookup, retry loop, prompt
 * integration, or credential value.  A fixed discovery port produces a
 * versioned capability manifest.  A fixed call port receives a fully
 * materialised {@link ActionEnvelope} and is responsible for invoking the
 * existing ActionGate/Action Ledger facade.  This keeps discovery useful as a
 * capability source without making an MCP server an authority.</p>
 */
public final class GovernedMcpGateway {
    public static final String GATEWAY_SCHEMA_VERSION = "1.0";

    private final String serverIdentity;
    private final String serverName;
    private final String protocolVersion;
    private final SecretRef credentialRef;
    private final DiscoveryPort discoveryPort;
    private final CallPort callPort;
    private final ReadOnlyVerifier readOnlyVerifier;
    private final Clock clock;
    private final AtomicReference<McpCapabilityManifest> activeManifest = new AtomicReference<>();
    private final Set<String> responseIds = ConcurrentHashMap.newKeySet();

    public GovernedMcpGateway(String serverIdentity,
                              String serverName,
                              String protocolVersion,
                              SecretRef credentialRef,
                              DiscoveryPort discoveryPort,
                              CallPort callPort,
                              ReadOnlyVerifier readOnlyVerifier,
                              Clock clock) {
        this.serverIdentity = required(serverIdentity, "serverIdentity");
        this.serverName = required(serverName, "serverName");
        this.protocolVersion = required(protocolVersion, "protocolVersion");
        this.credentialRef = credentialRef;
        this.discoveryPort = Objects.requireNonNull(discoveryPort,
                "MCP discovery port must not be null");
        this.callPort = Objects.requireNonNull(callPort, "MCP call port must not be null");
        this.readOnlyVerifier = Objects.requireNonNull(readOnlyVerifier,
                "MCP read-only verifier must not be null");
        this.clock = Objects.requireNonNull(clock, "MCP gateway clock must not be null");
    }

    /**
     * Discover and freeze one server capability snapshot.  A changed manifest
     * is rejected until an operator explicitly creates a new gateway binding;
     * stale capabilities never silently change an approval surface.
     */
    public DiscoveryResult discover(McpDiscoveryExecutionContext context) {
        String invalid = validateDiscoveryContext(context);
        if (invalid != null) return DiscoveryResult.rejected(invalid);
        if (!discoveryPort.connected()) return DiscoveryResult.rejected("mcp_connection_unavailable");

        DiscoveryResponse response;
        try {
            response = discoveryPort.discover(context);
        } catch (RuntimeException failure) {
            return DiscoveryResult.rejected("mcp_discovery_failed");
        }
        if (response == null || !response.success() || !response.connected()) {
            return DiscoveryResult.rejected(safeReason(response == null ? null : response.reasonCode()));
        }
        if (response.serverIdentity() != null
                && !serverIdentity.equals(response.serverIdentity())) {
            return DiscoveryResult.rejected("mcp_server_identity_mismatch");
        }
        if (response.protocolVersion() != null
                && !protocolVersion.equals(response.protocolVersion())) {
            return DiscoveryResult.rejected("mcp_protocol_version_mismatch");
        }

        List<McpCapabilityDescriptor> descriptors;
        try {
            descriptors = descriptors(response.json());
        } catch (RuntimeException failure) {
            return DiscoveryResult.rejected(safeReason(failure.getMessage()));
        }
        String manifestDigest = McpCapabilityManifest.computeDigest(
                serverIdentity, protocolVersion, descriptors);
        McpCapabilityManifest candidate;
        try {
            candidate = new McpCapabilityManifest(
                    McpCapabilityManifest.CURRENT_SCHEMA_VERSION,
                    serverIdentity, protocolVersion, manifestDigest, descriptors,
                    credentialRef, clock.instant());
        } catch (RuntimeException failure) {
            return DiscoveryResult.rejected("mcp_capability_manifest_invalid");
        }

        McpCapabilityManifest previous = activeManifest.get();
        if (previous != null && !previous.manifestDigest().equals(candidate.manifestDigest())) {
            return DiscoveryResult.rejected("mcp_schema_changed");
        }
        activeManifest.compareAndSet(null, candidate);
        return DiscoveryResult.accepted(activeManifest.get());
    }

    /**
     * Execute one tool from the frozen manifest.  Parameters are normalised
     * and schema checked before the ActionEnvelope is materialised.  The call
     * port receives no raw credential and no unscoped action.
     */
    public ExecutionResult execute(ExecutionRequest request) {
        String invalid = validateRequest(request);
        if (invalid != null) return ExecutionResult.rejected(invalid);

        McpCapabilityManifest manifest = activeManifest.get();
        if (manifest == null) return ExecutionResult.rejected("mcp_capability_manifest_required");
        Optional<McpCapabilityDescriptor> descriptor = manifest.find(request.toolName());
        if (descriptor.isEmpty()) return ExecutionResult.rejected("mcp_unknown_tool");
        McpCapabilityDescriptor capability = descriptor.get();
        if (request.expectedSchemaDigest() == null
                || !capability.schemaDigest().equals(request.expectedSchemaDigest())) {
            return ExecutionResult.rejected("mcp_schema_digest_mismatch");
        }
        if (!callPort.connected()) return ExecutionResult.rejected("mcp_connection_unavailable");
        if (!capability.readOnly() && !callPort.hasCanonicalGovernance()) {
            return ExecutionResult.rejected("mcp_action_boundary_required");
        }

        JsonNode arguments;
        String normalizedArguments;
        try {
            arguments = McpJsonCanonicalizer.parse(request.argumentsJson(), "MCP arguments");
            String schemaFailure = McpSchemaValidator.validateArguments(
                    McpJsonCanonicalizer.parse(capability.inputSchema(), "MCP input schema"), arguments);
            if (schemaFailure != null) return ExecutionResult.rejected(schemaFailure);
            if (McpJsonCanonicalizer.containsSensitiveText(arguments)) {
                return ExecutionResult.rejected("mcp_secret_in_arguments_use_secret_ref");
            }
            normalizedArguments = McpJsonCanonicalizer.canonicalize(arguments);
        } catch (RuntimeException failure) {
            return ExecutionResult.rejected("mcp_arguments_invalid");
        }

        String message;
        ActionEnvelope action;
        try {
            message = McpTool.toJsonRpcMessage(
                    new McpTool.Input(serverName, request.toolName(), normalizedArguments),
                    request.actionTemplate().actionId());
            String actionParameters = new GovernedMcpHttpTransport.McpMessageInput(message).toJson();
            action = request.actionTemplate().materialize(
                    "mcp://" + serverName + "/" + request.toolName(), actionParameters);
        } catch (RuntimeException failure) {
            return ExecutionResult.rejected("mcp_action_materialization_failed");
        }

        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidence;
        try {
            evidence = request.evidenceFactory().create(action);
            if (evidence == null || !evidence.matches(action)) {
                return ExecutionResult.rejected("mcp_evidence_context_mismatch");
            }
            if (!delegationMatches(action, request.delegationContext())
                    || request.toolContext().agentId() == null
                    || !action.agentId().equals(request.toolContext().agentId())) {
                return ExecutionResult.rejected("mcp_identity_or_delegation_mismatch");
            }
        } catch (RuntimeException failure) {
            return ExecutionResult.rejected("mcp_evidence_context_invalid");
        }

        CallResponse response;
        try {
            response = callPort.call(new CallRequest(
                    action, message, request.toolContext(), request.permissionChecker(),
                    request.delegationContext(), evidence, credentialRef,
                    request.timeout(), capability.schemaDigest()));
        } catch (RuntimeException failure) {
            return ExecutionResult.rejected("mcp_call_failed");
        }
        if (response == null) return ExecutionResult.rejected("mcp_response_missing");
        if (!response.connected()) return ExecutionResult.rejected("mcp_connection_lost");
        if (response.timedOut()) return ExecutionResult.rejected("mcp_call_timeout");
        if (response.observedSchemaDigest() == null
                || !capability.schemaDigest().equals(response.observedSchemaDigest())) {
            return ExecutionResult.rejected("mcp_schema_changed");
        }
        if (!response.success()) {
            return ExecutionResult.failure(safeReason(response.reasonCode()), capability,
                    response.duplicate());
        }
        if (!response.duplicate()) {
            if (response.responseId() == null || response.responseId().isBlank()) {
                return ExecutionResult.rejected("mcp_response_id_missing");
            }
            if (!responseIds.add(response.responseId())) {
                return ExecutionResult.rejected("mcp_duplicate_response");
            }
        }
        String summary = EvidenceSanitizer.redact(
                response.resultSummary() == null ? "mcp call completed" : response.resultSummary());
        return ExecutionResult.success(capability, response.duplicate(), summary);
    }

    public Optional<McpCapabilityManifest> activeManifest() {
        return Optional.ofNullable(activeManifest.get());
    }

    public String serverIdentity() {
        return serverIdentity;
    }

    public String serverName() {
        return serverName;
    }

    private List<McpCapabilityDescriptor> descriptors(String json) {
        JsonNode root = McpJsonCanonicalizer.parse(json, "MCP tools/list response");
        if (!root.isObject() || !root.path("tools").isArray()) {
            throw new IllegalArgumentException("mcp_discovery_tools_missing");
        }
        List<McpCapabilityDescriptor> result = new ArrayList<>();
        for (JsonNode tool : root.path("tools")) {
            if (tool == null || !tool.isObject()
                    || !tool.path("name").isTextual()
                    || tool.path("name").asText().isBlank()
                    || !tool.has("inputSchema")) {
                throw new IllegalArgumentException("mcp_capability_descriptor_invalid");
            }
            String toolName = tool.path("name").asText();
            JsonNode schema = tool.get("inputSchema");
            String schemaFailure = McpSchemaValidator.validateSchema(schema);
            if (schemaFailure != null) throw new IllegalArgumentException(schemaFailure);
            if (McpJsonCanonicalizer.containsSensitiveText(schema)) {
                throw new IllegalArgumentException("mcp_schema_contains_secret");
            }
            String canonicalSchema = McpJsonCanonicalizer.canonicalize(schema);
            boolean readOnly = readOnlyVerifier.isVerifiedReadOnly(
                    serverIdentity, toolName, schema);
            McpGovernanceBoundary boundary = readOnly
                    ? McpGovernanceBoundary.VERIFIED_READ_ONLY
                    : McpGovernanceBoundary.SERVER_SIDE_EFFECTS_UNINTERCEPTED;
            GovernanceLevel level = readOnly && callPort.hasCanonicalGovernance()
                    ? GovernanceLevel.GOVERNED
                    : readOnly ? GovernanceLevel.OBSERVED : GovernanceLevel.MANAGED;
            result.add(new McpCapabilityDescriptor(
                    McpCapabilityDescriptor.CURRENT_SCHEMA_VERSION,
                    new com.ouisani.aios.core.controlplane.domain.common.StableId(
                            "mcp-" + safeId(serverName) + "-" + safeId(toolName)),
                    serverIdentity, serverName, protocolVersion, toolName,
                    safeDescription(tool.path("description").asText("")), canonicalSchema,
                    McpJsonCanonicalizer.sha256(canonicalSchema), readOnly, boundary, level,
                    credentialRef, clock.instant()));
        }
        result.sort(Comparator.comparing(McpCapabilityDescriptor::toolName));
        return List.copyOf(result);
    }

    private String validateDiscoveryContext(McpDiscoveryExecutionContext context) {
        if (context == null) return "mcp_discovery_context_required";
        return serverName.equals(context.serverName()) ? null : "mcp_server_context_mismatch";
    }

    private String validateRequest(ExecutionRequest request) {
        if (request == null) return "mcp_execution_request_required";
        if (!serverName.equals(request.serverName())) return "mcp_server_context_mismatch";
        if (request.toolName() == null || request.toolName().isBlank()) return "mcp_tool_required";
        if (request.argumentsJson() == null || request.argumentsJson().isBlank()) {
            return "mcp_arguments_required";
        }
        if (request.actionTemplate() == null || request.permissionChecker() == null
                || request.toolContext() == null || request.delegationContext() == null
                || request.evidenceFactory() == null) {
            return "mcp_canonical_context_required";
        }
        if (request.expectedSchemaDigest() == null || request.expectedSchemaDigest().isBlank()) {
            return "mcp_schema_digest_required";
        }
        if (request.timeout() == null || request.timeout().isZero() || request.timeout().isNegative()) {
            return "mcp_timeout_invalid";
        }
        if (request.actionTemplate().delegationId() == null
                || request.actionTemplate().policyDecisionId() == null) {
            return "mcp_authorization_context_incomplete";
        }
        return null;
    }

    private static boolean delegationMatches(ActionEnvelope action,
                                             DelegationLeaseService.ActionContext delegation) {
        return action.tenantId() != null && action.tenantId().equals(delegation.organizationId().value())
                && action.runId() != null && action.runId().equals(delegation.runId().value())
                && action.agentId().equals(delegation.agentInstanceId().value())
                && action.delegationId() != null
                && action.delegationId().equals(delegation.delegationId().value());
    }

    private static String safeDescription(String value) {
        return EvidenceSanitizer.redact(value == null ? "" : value);
    }

    private static String safeId(String value) {
        return value.replaceAll("[^A-Za-z0-9._:-]", "-");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }

    private static String safeReason(String value) {
        return value != null && value.matches("[A-Za-z0-9_:-]{1,128}")
                ? value : "mcp_operation_rejected";
    }

    @FunctionalInterface
    public interface ReadOnlyVerifier {
        boolean isVerifiedReadOnly(String serverIdentity, String toolName, JsonNode inputSchema);
    }

    @FunctionalInterface
    public interface EvidenceFactory {
        GovernedMcpHttpTransport.McpExecutionEvidenceContext create(ActionEnvelope action);
    }

    public interface DiscoveryPort {
        boolean connected();

        DiscoveryResponse discover(McpDiscoveryExecutionContext context);

        static DiscoveryPort governed(GovernedMcpToolDiscovery discovery) {
            GovernedMcpToolDiscovery fixed = Objects.requireNonNull(discovery,
                    "MCP discovery facade must not be null");
            return new DiscoveryPort() {
                @Override public boolean connected() { return true; }

                @Override public DiscoveryResponse discover(McpDiscoveryExecutionContext context) {
                    GovernedMcpToolDiscovery.DiscoveryResult result = fixed.execute(context);
                    return new DiscoveryResponse(result.success(), result.json(), result.reasonCode(), true,
                            null, null);
                }
            };
        }
    }

    public interface CallPort {
        boolean connected();

        /** True only when the port is bound to host ActionGate and Ledger. */
        boolean hasCanonicalGovernance();

        CallResponse call(CallRequest request);

        static CallPort governed(GovernedMcpHttpTransport transport,
                                 BooleanSupplier connected,
                                 Function<CallRequest, String> observedSchemaDigest) {
            GovernedMcpHttpTransport fixed = Objects.requireNonNull(transport,
                    "MCP governed transport must not be null");
            BooleanSupplier status = connected == null ? () -> true : connected;
            // A transport which cannot report the schema it observed at the
            // call boundary must fail closed.  Repeating the expected digest
            // here would only prove the caller's stale manifest, not the
            // server's current schema.
            Function<CallRequest, String> digest = observedSchemaDigest == null
                    ? request -> null : observedSchemaDigest;
            return new CallPort() {
                @Override public boolean connected() { return status.getAsBoolean(); }

                @Override public boolean hasCanonicalGovernance() { return true; }

                @Override public CallResponse call(CallRequest request) {
                    if (!connected()) return CallResponse.disconnected();
                    GovernedMcpHttpTransport.ExecutionResult result = fixed.execute(
                            request.action(), request.jsonMessage(), request.toolContext(),
                            request.permissionChecker(), request.delegationContext(),
                            request.evidenceContext());
                    return new CallResponse(result.success(), result.duplicate(),
                            result.success() ? request.action().actionId() : null,
                            result.mcpResult().message(), digest.apply(request), false,
                            connected(), result.reasonCode());
                }
            };
        }
    }

    public record DiscoveryResponse(boolean success, String json, String reasonCode,
                                    boolean connected, String serverIdentity,
                                    String protocolVersion) {
    }

    public record CallRequest(ActionEnvelope action,
                              String jsonMessage,
                              ToolContext toolContext,
                              PermissionChecker permissionChecker,
                              DelegationLeaseService.ActionContext delegationContext,
                              GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext,
                              SecretRef credentialRef,
                              Duration timeout,
                              String expectedSchemaDigest) {
        public CallRequest {
            action = Objects.requireNonNull(action, "MCP call action must not be null");
            jsonMessage = Objects.requireNonNull(jsonMessage, "MCP call message must not be null");
            timeout = Objects.requireNonNull(timeout, "MCP call timeout must not be null");
            expectedSchemaDigest = Objects.requireNonNull(expectedSchemaDigest,
                    "MCP expected schema digest must not be null");
        }
    }

    public record DiscoveryResult(boolean success, String reasonCode,
                                  McpCapabilityManifest manifest) {
        public DiscoveryResult {
            reasonCode = Objects.requireNonNull(reasonCode, "MCP discovery reason must not be null");
        }

        static DiscoveryResult accepted(McpCapabilityManifest manifest) {
            return new DiscoveryResult(true, "mcp_discovery_completed", manifest);
        }

        static DiscoveryResult rejected(String reason) {
            return new DiscoveryResult(false, safeReason(reason), null);
        }
    }

    public record CallResponse(boolean success, boolean duplicate, String responseId,
                               String resultSummary, String observedSchemaDigest,
                               boolean timedOut, boolean connected, String reasonCode) {
        public CallResponse {
            reasonCode = reasonCode == null ? "mcp_operation_rejected" : safeReason(reasonCode);
        }

        public static CallResponse disconnected() {
            return new CallResponse(false, false, null, "", null, false, false,
                    "mcp_connection_lost");
        }
    }

    public record ExecutionRequest(String serverName,
                                   String toolName,
                                   String argumentsJson,
                                   ActionTemplate actionTemplate,
                                   ToolContext toolContext,
                                   PermissionChecker permissionChecker,
                                   DelegationLeaseService.ActionContext delegationContext,
                                   EvidenceFactory evidenceFactory,
                                   String expectedSchemaDigest,
                                   Duration timeout) {
    }

    /** Identity-only action material used before the normalised MCP payload exists. */
    public record ActionTemplate(String organizationId,
                                 String workflowId,
                                 String runId,
                                 String traceId,
                                 String agentId,
                                 String parentAgentId,
                                 String delegationId,
                                 String nodeId,
                                 int attempt,
                                 String actionType,
                                 String actionId,
                                 String idempotencyKey,
                                 String executorId,
                                 String policyDecisionId,
                                 String approvalId,
                                 long createdAtMs,
                                 long expiresAtMs) {
        public ActionTemplate {
            organizationId = required(organizationId, "organizationId");
            workflowId = required(workflowId, "workflowId");
            runId = required(runId, "runId");
            traceId = required(traceId, "traceId");
            agentId = required(agentId, "agentId");
            delegationId = required(delegationId, "delegationId");
            nodeId = required(nodeId, "nodeId");
            actionType = actionType == null || actionType.isBlank() ? "execute" : actionType;
            actionId = required(actionId, "actionId");
            idempotencyKey = required(idempotencyKey, "idempotencyKey");
            executorId = required(executorId, "executorId");
            policyDecisionId = required(policyDecisionId, "policyDecisionId");
            if (attempt < 0) throw new IllegalArgumentException("attempt must not be negative");
            if (createdAtMs <= 0) throw new IllegalArgumentException("createdAtMs must be positive");
        }

        public static ActionTemplate from(ActionEnvelope action) {
            Objects.requireNonNull(action, "action must not be null");
            return new ActionTemplate(action.tenantId(), action.workflowId(), action.runId(),
                    action.traceId(), action.agentId(), action.parentAgentId(), action.delegationId(),
                    action.nodeId(), action.attempt(), action.actionType(), action.actionId(),
                    action.idempotencyKey(), action.executorId(), action.policyDecisionId(),
                    action.approvalId(), action.createdAtMs(), action.expiresAtMs());
        }

        ActionEnvelope materialize(String target, String parametersJson) {
            return new ActionEnvelope(organizationId, workflowId, runId, traceId, agentId,
                    parentAgentId, delegationId, nodeId, attempt,
                    GovernedMcpHttpTransport.TOOL_NAME, actionType, target, parametersJson,
                    null, createdAtMs, expiresAtMs, actionId, idempotencyKey, executorId,
                    policyDecisionId, approvalId);
        }

        private static String required(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }

    public record ExecutionResult(boolean success, boolean duplicate, String reasonCode,
                                  String resultSummary, McpCapabilityDescriptor capability) {
        public ExecutionResult {
            reasonCode = Objects.requireNonNull(reasonCode, "MCP execution reason must not be null");
            resultSummary = EvidenceSanitizer.redact(resultSummary == null ? "" : resultSummary);
        }

        static ExecutionResult success(McpCapabilityDescriptor capability,
                                       boolean duplicate, String summary) {
            return new ExecutionResult(true, duplicate,
                    duplicate ? "mcp_result_replayed" : "mcp_call_completed", summary, capability);
        }

        static ExecutionResult failure(String reason, McpCapabilityDescriptor capability,
                                       boolean duplicate) {
            return new ExecutionResult(false, duplicate, safeReason(reason), "", capability);
        }

        static ExecutionResult rejected(String reason) {
            return new ExecutionResult(false, false, safeReason(reason), "", null);
        }
    }
}
