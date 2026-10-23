package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Host operation for the independent LangGraph worker's governed Action node.
 *
 * <p>This is intentionally a narrow process boundary, not a generic remote
 * tool proxy.  Only the fixed read-only {@code langgraph.safe_action} leaf is
 * exposed.  The operation resolves the supplied references against Neuron's
 * SQLite facts, validates the actual delegation chain, then delegates the
 * final authorization, Action Ledger claim and Evidence write to the same
 * gateway used by in-process adapters.</p>
 */
public final class LangGraphToolActionOperationService {

    public static final String TOOL_NAME = "langgraph.safe_action";
    /** Stable host binding id for the one governed LangGraph Tool leaf. */
    public static final String HOST_BINDING_ID = "neuron.langgraph.safe-action.v1";
    public static final String TOOL_SCHEMA_DIGEST =
            "sha256:51da7ceec6376f5f1caac4b422cfa832718adde8bb2de8fda7940d2aff2b043f";
    private static final String ACTION_TYPE = "read";
    private static final String TARGET = "resource://langgraph-safe";

    private final ControlPlaneGatewayComposition composition;
    private final SqliteConnectionFactory database;
    private final Clock clock;
    private final LangGraphToolGateway gateway;
    private final Tool<SafeActionInput> fixedTool = new SafeActionTool();
    private final PermissionChecker canonicalApproval = new CanonicalApprovalChecker();

    public LangGraphToolActionOperationService(ControlPlaneGatewayComposition composition,
                                               Clock clock) {
        this.composition = Objects.requireNonNull(composition,
                "control-plane composition must not be null");
        this.database = composition.artifacts().executionEvidenceRepository().connectionFactory();
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.gateway = composition.langGraphToolGateway();
    }

    /** Execute one versioned operation payload without exposing raw exceptions. */
    public Map<String, Object> execute(Map<String, Object> payload) {
        try {
            Request request = Request.parse(payload);
            verifyCanonicalFacts(request);

            DelegationResourceScope scope = new DelegationResourceScope(
                    new ResourceSpaceRef(request.resourceSpaceId), request.permissions);
            DelegationLeaseService.ActionContext delegationContext =
                    new DelegationLeaseService.ActionContext(
                            request.organizationId, request.runId, request.agentInstanceId,
                            request.delegationId, TOOL_NAME, scope);

            ActionEnvelope envelope = new ActionEnvelope(
                    request.organizationId.value(), request.workflowId,
                    request.runId.value(), request.traceId,
                    request.agentInstanceId.value(), request.parentAgentId,
                    request.delegationId.value(), request.nodeId.value(), 1,
                    TOOL_NAME, ACTION_TYPE, TARGET, "{}", request.actionDigest,
                    request.requestedAt.toEpochMilli(), request.expiresAt.toEpochMilli(),
                    request.actionId.value(), request.idempotencyKey,
                    request.executorId.value(), request.policyDecisionId.value(),
                    request.approvalId.value());

            AdapterExecutionEvidenceRepository.RouteFact route =
                    new AdapterExecutionEvidenceRepository.RouteFact(
                            stable("route-" + request.actionId.value()),
                            request.organizationId, request.runId, request.nodeId,
                            request.agentProfileId, request.agentInstanceId,
                            request.executorId, request.assignmentId,
                            stable("policy-lease-" + request.actionId.value()),
                            request.policySetId, request.policyVersion,
                            request.resourceSpaceId, "policy.v1", request.traceId,
                            request.requestedAt);
            AdapterExecutionEvidenceRepository.ActionFact action =
                    new AdapterExecutionEvidenceRepository.ActionFact(
                            request.actionId, request.organizationId, request.runId,
                            request.nodeId, route.routeDecisionId(), request.delegationId,
                            request.policyDecisionId, request.approvalId,
                            request.agentInstanceId, TOOL_NAME, ACTION_TYPE,
                            request.actionDigest, "LangGraph input summary redacted",
                            request.requestedAt);
            LangGraphToolGateway.EvidenceContext evidence =
                    new LangGraphToolGateway.EvidenceContext(route, action,
                            stable("result-" + request.actionId.value()));

            LangGraphToolGateway.Result result = gateway.request(
                    new LangGraphToolGateway.Request<>(
                            envelope, fixedTool, new SafeActionInput(),
                            new ToolContext(request.agentInstanceId.value(), null, "",
                                    null, request.organizationId.value()),
                            canonicalApproval, delegationContext, evidence));
            return response(request, result);
        } catch (Rejected rejected) {
            return rejectedResponse(rejected.code);
        } catch (RuntimeException failure) {
            // The boundary never returns SQL/class/credential details to an
            // external worker.  The route logs only its stable reason code.
            return rejectedResponse("ACTION_OPERATION_FAILED");
        }
    }

    private void verifyCanonicalFacts(Request request) {
        DelegationLeaseService.ValidationResult delegation =
                composition.delegations().validateAction(new DelegationLeaseService.ActionContext(
                        request.organizationId, request.runId, request.agentInstanceId,
                        request.delegationId, TOOL_NAME,
                        new DelegationResourceScope(new ResourceSpaceRef(request.resourceSpaceId),
                                request.permissions)));
        if (!delegation.allowed()) throw new Rejected(delegation.reasonCode());

        SqliteTransaction.execute(database, connection -> {
            verifyRunNodeAgent(connection, request);
            verifyPolicyAndApproval(connection, request);
            return null;
        });
    }

    private static void verifyRunNodeAgent(Connection connection, Request request)
            throws SQLException {
        if (!exists(connection, """
                SELECT 1 FROM control_plane_runs
                 WHERE run_id = ? AND organization_id = ?
                """, request.runId.value(), request.organizationId.value())) {
            throw new Rejected("RUN_SCOPE_NOT_FOUND");
        }
        if (!exists(connection, """
                SELECT 1 FROM run_nodes
                 WHERE run_id = ? AND node_id = ?
                """, request.runId.value(), request.nodeId.value())) {
            throw new Rejected("NODE_SCOPE_NOT_FOUND");
        }
        if (!exists(connection, """
                SELECT 1 FROM agent_instances
                 WHERE agent_instance_id = ? AND run_id = ? AND node_id = ?
                   AND agent_profile_id = ? AND executor_id = ?
                   AND status NOT IN ('CANCELLED', 'FAILED', 'BLOCKED')
                """, request.agentInstanceId.value(), request.runId.value(),
                request.nodeId.value(), request.agentProfileId.value(),
                request.executorId.value())) {
            throw new Rejected("AGENT_IDENTITY_NOT_FOUND");
        }
        if (!exists(connection, """
                SELECT 1 FROM executor_registry
                 WHERE executor_id = ? AND status IN ('AVAILABLE', 'DEGRADED')
                """, request.executorId.value())) {
            throw new Rejected("EXECUTOR_NOT_AVAILABLE");
        }
        if (!exists(connection, """
                SELECT 1 FROM resource_spaces
                 WHERE resource_space_id = ? AND organization_id = ?
                """, request.resourceSpaceId.value(), request.organizationId.value())) {
            throw new Rejected("RESOURCE_SCOPE_NOT_FOUND");
        }
        if (!exists(connection, """
                SELECT 1 FROM policy_sets
                 WHERE policy_set_id = ? AND organization_id = ? AND policy_version = ?
                """, request.policySetId.value(), request.organizationId.value(),
                request.policyVersion)) {
            throw new Rejected("POLICY_VERSION_NOT_FOUND");
        }
    }

    private void verifyPolicyAndApproval(Connection connection, Request request)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, agent_instance_id, delegation_id,
                       policy_set_id, policy_version, resource_space_id, action_digest,
                       effect, expires_at
                  FROM policy_decisions
                 WHERE decision_id = ?
                """)) {
            statement.setString(1, request.policyDecisionId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !request.organizationId.value().equals(rows.getString("organization_id"))
                        || !request.runId.value().equals(rows.getString("run_id"))
                        || !request.agentInstanceId.value().equals(rows.getString("agent_instance_id"))
                        || !request.delegationId.value().equals(rows.getString("delegation_id"))
                        || !request.policySetId.value().equals(rows.getString("policy_set_id"))
                        || request.policyVersion != rows.getLong("policy_version")
                        || !request.resourceSpaceId.value().equals(rows.getString("resource_space_id"))
                        || !request.actionDigest.equals(rows.getString("action_digest"))
                        || !"ALLOW_ONCE".equals(rows.getString("effect"))
                        || rows.getLong("expires_at") <= clockMillis(request)) {
                    throw new Rejected("POLICY_DECISION_INVALID");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, agent_instance_id, action_id,
                       action_digest, status, expires_at
                  FROM approval_requests
                 WHERE decision_id = ?
                """)) {
            statement.setString(1, request.approvalId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !request.organizationId.value().equals(rows.getString("organization_id"))
                        || !request.runId.value().equals(rows.getString("run_id"))
                        || !request.agentInstanceId.value().equals(rows.getString("agent_instance_id"))
                        || !request.actionId.value().equals(rows.getString("action_id"))
                        || !request.actionDigest.equals(rows.getString("action_digest"))
                        || !("ALLOWED_ONCE".equals(rows.getString("status"))
                            || "CONSUMED".equals(rows.getString("status")))
                        || rows.getLong("expires_at") <= clockMillis(request)) {
                    throw new Rejected("APPROVAL_INVALID");
                }
            }
        }
    }

    private long clockMillis(Request request) {
        return Math.max(clock.millis(), request.requestedAt.toEpochMilli());
    }

    private static boolean exists(Connection connection, String sql, Object... values)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                Object value = values[index];
                if (value instanceof Long number) statement.setLong(index + 1, number);
                else statement.setString(index + 1, String.valueOf(value));
            }
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static Map<String, Object> response(Request request,
                                                 LangGraphToolGateway.Result result) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("status", result.success() ? "SUCCEEDED" : "REJECTED");
        value.put("actionId", request.actionId.value());
        value.put("actionDigest", request.actionDigest);
        value.put("duplicate", result.duplicate());
        value.put("reasonCode", result.reasonCode());
        List<Map<String, Object>> refs = new ArrayList<>();
        if (result.evidence() != null) {
            refs.add(Map.of("evidenceId", result.evidence().result().resultId().value(),
                    "kind", "LANGGRAPH_ACTION_RESULT", "digest", request.actionDigest));
        }
        value.put("evidence", refs);
        return value;
    }

    private static Map<String, Object> rejectedResponse(String code) {
        return Map.of("status", "REJECTED", "duplicate", false, "reasonCode", code);
    }

    private static StableId stable(String value) {
        return new StableId(value.length() > 128 ? value.substring(0, 128) : value);
    }

    private static final class SafeActionInput implements ToolInput {
        @Override public String toJson() { return "{}"; }
    }

    private static final class SafeActionTool implements Tool<SafeActionInput> {
        @Override public String name() { return TOOL_NAME; }
        @Override public String description() { return "fixed read-only process conformance action"; }
        @Override public String inputSchema() { return "{\"type\":\"object\",\"additionalProperties\":false}"; }
        @Override public ToolOutput call(SafeActionInput input, ToolContext context) {
            return ToolOutput.ok("langgraph canonical read acknowledged");
        }
        @Override public boolean readOnly() { return true; }
    }

    private static final class CanonicalApprovalChecker extends PermissionChecker {
        @Override
        public <I extends ToolInput> PermissionDecision checkPermission(
                Tool<I> tool, I input, ToolContext context) {
            return PermissionDecision.allow("canonical policy and approval verified", "canonical");
        }
    }

    private static final class Rejected extends RuntimeException {
        private final String code;
        private Rejected(String code) {
            super(code);
            this.code = code;
        }
    }

    private record Request(
            StableId organizationId, StableId runId, StableId nodeId,
            StableId agentProfileId, StableId agentInstanceId, StableId executorId,
            String parentAgentId, String workflowId, String traceId,
            StableId assignmentId, Instant requestedAt, Instant expiresAt,
            StableId resourceSpaceId, StableId policySetId, long policyVersion,
            Set<String> permissions, StableId actionId, String idempotencyKey,
            String actionDigest, StableId delegationId, StableId policyDecisionId,
            StableId approvalId, String hostBindingId, String toolSchemaDigest) {

        private static Request parse(Map<String, Object> payload) {
            if (payload == null) throw new Rejected("ACTION_PAYLOAD_REQUIRED");
            Map<String, Object> assignment = object(payload, "assignment");
            Map<String, Object> lease = object(payload, "lease");
            Map<String, Object> scope = object(payload, "resourceScope");
            Map<String, Object> action = object(payload, "action");
            Map<String, Object> governance = object(payload, "governanceContext");
            StableId org = id(payload, "organizationId");
            StableId run = id(payload, "runId");
            StableId node = id(payload, "nodeId");
            StableId profile = id(payload, "agentProfileId");
            StableId instance = id(payload, "agentInstanceId");
            StableId executor = id(payload, "executorId");
            StableId assignmentId = id(assignment, "assignmentId");
            if (!assignmentId.value().equals(text(lease, "assignmentId"))) {
                throw new Rejected("ASSIGNMENT_LEASE_MISMATCH");
            }
            if (!org.value().equals(text(lease, "organizationId"))
                    || !run.value().equals(text(lease, "runId"))
                    || !"ACTIVE".equals(text(lease, "status"))) {
                throw new Rejected("LEASE_SCOPE_INVALID");
            }
            Instant requestedAt = instant(payload, "requestedAt");
            Instant expiresAt = instant(lease, "expiresAt");
            if (!instant(lease, "issuedAt").isBefore(expiresAt)
                    || !requestedAt.isBefore(expiresAt)) {
                throw new Rejected("LEASE_EXPIRED");
            }
            StableId actionId = id(action, "actionId");
            String digest = text(action, "actionDigest");
            if (!actionId.value().equals(text(governance, "actionId"))
                    || !digest.equals(text(governance, "actionDigest"))) {
                throw new Rejected("ACTION_CONTEXT_MISMATCH");
            }
            if (!TOOL_NAME.equals(text(action, "capabilityId"))
                    || !ACTION_TYPE.equals(text(action, "operation"))) {
                throw new Rejected("ACTION_NOT_SUPPORTED");
            }
            if (!HOST_BINDING_ID.equals(requiredIdText(payload, "hostBindingId"))
                    || !TOOL_SCHEMA_DIGEST.equals(requiredIdText(payload, "toolSchemaDigest"))) {
                throw new Rejected("HOST_TOOL_BINDING_MISMATCH");
            }
            Object summary = action.get("inputSummary");
            if (summary != null && !(summary instanceof Map<?, ?> map && map.isEmpty())) {
                throw new Rejected("ACTION_INPUT_NOT_ALLOWED");
            }
            Set<String> permissions = strings(scope, "permissions");
            if (!permissions.contains(TOOL_NAME)) throw new Rejected("CAPABILITY_NOT_DELEGATED");
            return new Request(org, run, node, profile, instance, executor,
                    requiredIdText(payload, "parentAgentId"),
                    requiredIdText(payload, "workflowId"),
                    requiredIdText(payload, "traceId"), assignmentId, requestedAt, expiresAt,
                    id(scope, "resourceSpaceId"), id(scope, "policySetId"),
                    number(scope, "policyVersion"), permissions, actionId,
                    requiredIdText(payload, "idempotencyKey"), digest,
                    id(governance, "delegationId"), id(governance, "policyDecisionId"),
                    id(governance, "approvalId"), HOST_BINDING_ID, TOOL_SCHEMA_DIGEST);
        }

        private static Map<String, Object> object(Map<String, Object> parent, String key) {
            Object value = parent.get(key);
            if (!(value instanceof Map<?, ?> raw)) throw new Rejected("INVALID_" + key.toUpperCase());
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (!(entry.getKey() instanceof String name)) throw new Rejected("INVALID_" + key.toUpperCase());
                result.put(name, entry.getValue());
            }
            return result;
        }

        private static StableId id(Map<String, Object> object, String key) {
            return new StableId(text(object, key));
        }

        private static String requiredIdText(Map<String, Object> object, String key) {
            String value = text(object, key);
            if (!value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
                throw new Rejected("INVALID_" + key.toUpperCase());
            }
            return value;
        }

        private static String text(Map<String, Object> object, String key) {
            Object value = object.get(key);
            if (!(value instanceof String result) || result.isBlank() || !result.equals(result.trim())) {
                throw new Rejected("INVALID_" + key.toUpperCase());
            }
            return result;
        }

        private static Instant instant(Map<String, Object> object, String key) {
            try { return Instant.parse(text(object, key)); }
            catch (RuntimeException failure) { throw new Rejected("INVALID_" + key.toUpperCase()); }
        }

        private static long number(Map<String, Object> object, String key) {
            Object value = object.get(key);
            if (!(value instanceof Number number) || number.longValue() < 1
                    || number.doubleValue() != number.longValue()) {
                throw new Rejected("INVALID_" + key.toUpperCase());
            }
            return number.longValue();
        }

        private static Set<String> strings(Map<String, Object> object, String key) {
            Object value = object.get(key);
            if (!(value instanceof List<?> values) || values.isEmpty()) {
                throw new Rejected("INVALID_" + key.toUpperCase());
            }
            java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
            for (Object item : values) {
                if (!(item instanceof String text) || text.isBlank()) throw new Rejected("INVALID_" + key.toUpperCase());
                result.add(text);
            }
            return Set.copyOf(result);
        }
    }
}
