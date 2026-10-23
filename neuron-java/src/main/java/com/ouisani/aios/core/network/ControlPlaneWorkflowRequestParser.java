package com.ouisani.aios.core.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;
import com.ouisani.aios.core.controlplane.domain.mission.RunNode;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Parses only the versioned canonical workflow request; legacy DAG JSON is not upgraded implicitly. */
public final class ControlPlaneWorkflowRequestParser {

    private ControlPlaneWorkflowRequestParser() {
    }

    public static CanonicalRunManifest parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw error("CONTROL_PLANE_CONTEXT_REQUIRED", "canonical workflow payload is required");
        }
        final JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) throw new IllegalArgumentException("payload is not an object");
            root = parsed.getAsJsonObject();
        } catch (RuntimeException failure) {
            throw error("WORKFLOW_PAYLOAD_INVALID", "workflow payload is not valid JSON");
        }

        try {
            StableId idempotencyKey = id(root, "idempotencyKey");
            StableId organizationId = id(root, "organizationId");
            StableId missionId = id(root, "missionId");
            StableId runId = id(root, "runId");
            long planVersion = positiveLong(root, "planVersion");
            StableId profileId = id(root, "agentProfileId");
            StableId resourceSpaceId = id(root, "resourceSpaceId");
            StableId policySetId = id(root, "policySetId");
            long policyVersion = positiveLong(root, "policyVersion");
            StableId policyBindingId = id(root, "policyBindingId");
            SchemaVersion protocolVersion = SchemaVersion.parse(required(root, "protocolVersion"));
            Duration leaseDuration = duration(root, "leaseDurationMillis");
            Duration budget = duration(root, "budgetMillis");
            String traceId = required(root, "traceId");
            String goal = firstText(root, "goal", "workflowName");
            List<RunNode> nodes = nodes(root);
            Map<String, String> inputs = inputs(root);
            return new CanonicalRunManifest(idempotencyKey, organizationId, missionId, runId,
                    planVersion, profileId, resourceSpaceId,
                    new PolicySetRef(policySetId, policyVersion), policyBindingId,
                    protocolVersion, leaseDuration, budget, traceId, goal, nodes, inputs);
        } catch (RequestException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw error("WORKFLOW_PAYLOAD_INVALID", "canonical workflow payload failed validation");
        }
    }

    private static List<RunNode> nodes(JsonObject root) {
        JsonArray array = root.has("nodes") && root.get("nodes").isJsonArray()
                ? root.getAsJsonArray("nodes") : null;
        if (array == null || array.isEmpty()) {
            throw error("RUN_NODES_REQUIRED", "canonical workflow must contain nodes");
        }
        List<RunNode> nodes = new ArrayList<>();
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                throw error("RUN_NODE_INVALID", "run node must be an object");
            }
            JsonObject node = element.getAsJsonObject();
            StableId nodeId = id(node, "nodeId", "instanceId");
            StableId roleId = id(node, "roleId");
            String kind = firstText(node, "kind", "blueprintId");
            String description = firstText(node, "description", "kind");
            List<StableId> dependencies = ids(node, "dependencies");
            List<CapabilityRequirement> requirements = requirements(node);
            String operation = node.has("resourceOperation")
                    ? required(node, "resourceOperation") : "read";
            nodes.add(new RunNode(nodeId, roleId, kind, description, dependencies,
                    requirements, operation));
        }
        return nodes;
    }

    private static List<CapabilityRequirement> requirements(JsonObject node) {
        if (!node.has("capabilityRequirements") || node.get("capabilityRequirements").isJsonNull()) {
            return List.of();
        }
        if (!node.get("capabilityRequirements").isJsonArray()) {
            throw error("CAPABILITY_REQUIREMENTS_INVALID", "capability requirements must be an array");
        }
        List<CapabilityRequirement> values = new ArrayList<>();
        for (JsonElement element : node.getAsJsonArray("capabilityRequirements")) {
            if (!element.isJsonObject()) {
                throw error("CAPABILITY_REQUIREMENT_INVALID", "capability requirement must be an object");
            }
            JsonObject value = element.getAsJsonObject();
            StableId capabilityId = id(value, "capabilityId");
            SchemaVersion schemaVersion = SchemaVersion.parse(required(value, "schemaVersion"));
            Set<String> operations = strings(value, "requiredOperations");
            GovernanceLevel governance = GovernanceLevel.fromValue(
                    value.has("minimumGovernance")
                            ? required(value, "minimumGovernance") : "OBSERVED");
            values.add(new CapabilityRequirement(capabilityId, schemaVersion, operations, governance));
        }
        return values;
    }

    private static Map<String, String> inputs(JsonObject root) {
        if (!root.has("inputs") || root.get("inputs").isJsonNull()) return Map.of();
        if (!root.get("inputs").isJsonObject()) {
            throw error("RUN_INPUTS_INVALID", "run inputs must be an object");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("inputs").entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) {
                throw error("RUN_INPUT_INVALID", "run input values must be scalar");
            }
            values.put(entry.getKey(), entry.getValue().getAsString());
        }
        return values;
    }

    private static List<StableId> ids(JsonObject object, String field) {
        if (!object.has(field) || object.get(field).isJsonNull()) return List.of();
        if (!object.get(field).isJsonArray()) {
            throw error("RUN_DEPENDENCIES_INVALID", "node dependencies must be an array");
        }
        List<StableId> values = new ArrayList<>();
        for (JsonElement value : object.getAsJsonArray(field)) {
            if (!value.isJsonPrimitive()) {
                throw error("RUN_DEPENDENCY_INVALID", "node dependency must be a stable id");
            }
            values.add(new StableId(value.getAsString()));
        }
        return values;
    }

    private static Set<String> strings(JsonObject object, String field) {
        if (!object.has(field) || object.get(field).isJsonNull()) return Set.of();
        if (!object.get(field).isJsonArray()) {
            throw error("CAPABILITY_OPERATIONS_INVALID", "capability operations must be an array");
        }
        java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
        for (JsonElement value : object.getAsJsonArray(field)) {
            if (!value.isJsonPrimitive()) {
                throw error("CAPABILITY_OPERATION_INVALID", "capability operation must be text");
            }
            values.add(value.getAsString());
        }
        return Set.copyOf(values);
    }

    private static Duration duration(JsonObject object, String field) {
        long value = positiveLong(object, field);
        try {
            return Duration.ofMillis(value);
        } catch (ArithmeticException failure) {
            throw error("DURATION_INVALID", "duration is outside the supported range");
        }
    }

    private static long positiveLong(JsonObject object, String field) {
        String raw = required(object, field);
        try {
            long value = Long.parseLong(raw);
            if (value < 1) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException failure) {
            throw error("FIELD_INVALID", field + " must be a positive integer");
        }
    }

    private static StableId id(JsonObject object, String... fields) {
        String value = firstText(object, fields);
        try {
            return new StableId(value);
        } catch (RuntimeException failure) {
            throw error("ID_INVALID", fields[0] + " must be a stable id");
        }
    }

    private static String firstText(JsonObject object, String... fields) {
        for (String field : fields) {
            if (object.has(field) && !object.get(field).isJsonNull()) {
                String value = object.get(field).getAsString();
                if (!value.isBlank()) return value;
            }
        }
        throw error("CONTROL_PLANE_CONTEXT_REQUIRED", fields[0] + " is required");
    }

    private static String required(JsonObject object, String field) {
        if (!object.has(field) || object.get(field).isJsonNull()) {
            throw error("CONTROL_PLANE_CONTEXT_REQUIRED", field + " is required");
        }
        try {
            String value = object.get(field).getAsString();
            if (value == null || value.isBlank()) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException failure) {
            throw error("FIELD_INVALID", field + " must be text");
        }
    }

    private static RequestException error(String code, String message) {
        return new RequestException(code, message);
    }

    public static final class RequestException extends IllegalArgumentException {
        private final String code;

        public RequestException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code, "request error code must not be null");
        }

        public String code() {
            return code;
        }
    }
}
