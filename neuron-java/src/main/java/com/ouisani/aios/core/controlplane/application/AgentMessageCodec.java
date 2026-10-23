package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePayload;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import com.google.gson.Gson;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Stable JSON codec for AgentMessageEnvelope v1; it never serializes Java class names. */
public final class AgentMessageCodec {

    private static final Gson JSON = new Gson();

    private AgentMessageCodec() {
    }

    public static String encode(AgentMessageEnvelope message) {
        Objects.requireNonNull(message, "message must not be null");
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", message.schemaVersion().toString());
        id(root, "messageId", message.messageId());
        id(root, "organizationId", message.organizationId());
        id(root, "runId", message.runId());
        id(root, "planVersionId", message.planVersionId());
        id(root, "fromAgentInstanceId", message.fromAgentInstanceId());
        id(root, "toRole", message.toRole());
        id(root, "toAgentInstanceId", message.toAgentInstanceId());
        root.addProperty("messageType", message.messageType().name());
        id(root, "causationId", message.causationId());
        id(root, "correlationId", message.correlationId());
        root.addProperty("sequence", message.sequence());
        root.addProperty("createdAt", message.createdAt().toEpochMilli());
        root.addProperty("payloadType", message.payloadType());
        root.add("artifactRefs", ids(message.artifactRefs()));
        root.add("memoryRefs", ids(message.memoryRefs()));
        id(root, "delegationId", message.delegationId());
        root.add("payload", payload(message.payload()));
        return JSON.toJson(root);
    }

    public static AgentMessageEnvelope decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("message JSON is blank");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(encoded);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("message JSON is invalid", failure);
        }
        if (!parsed.isJsonObject()) throw new IllegalArgumentException("message JSON must be an object");
        JsonObject root = parsed.getAsJsonObject();
        String payloadType = required(root, "payloadType");
        JsonObject payloadObject = object(root, "payload");
        AgentMessagePayload payload = decodePayload(payloadType, payloadObject);
        return new AgentMessageEnvelope(
                SchemaVersion.parse(required(root, "schemaVersion")),
                id(root, "messageId"), id(root, "organizationId"), id(root, "runId"),
                id(root, "planVersionId"), id(root, "fromAgentInstanceId"),
                optionalId(root, "toRole"), optionalId(root, "toAgentInstanceId"),
                AgentMessageType.valueOf(required(root, "messageType")),
                optionalId(root, "causationId"), id(root, "correlationId"),
                requiredLong(root, "sequence"), Instant.ofEpochMilli(requiredLong(root, "createdAt")),
                payloadType, payload, ids(root, "artifactRefs"), ids(root, "memoryRefs"),
                optionalId(root, "delegationId"));
    }

    private static JsonObject payload(AgentMessagePayload value) {
        JsonObject result = new JsonObject();
        result.addProperty("payloadType", value.payloadType());
        switch (value) {
            case TaskHandoffPayload handoff -> {
                result.addProperty("acceptance", handoff.acceptance());
                result.add("inputRefs", ids(handoff.inputRefs()));
                result.add("allowedCapabilities", strings(handoff.allowedCapabilities()));
                result.addProperty("resourceSpaceId",
                        handoff.resourceScope().resourceSpace().resourceSpaceId().value());
                result.add("resourceGrants", strings(handoff.resourceScope().grants()));
                result.addProperty("expiresAt", handoff.expiresAt().toEpochMilli());
                if (!handoff.taskDescription().isBlank()) {
                    result.addProperty("taskDescription", handoff.taskDescription());
                }
            }
            case ResultPayload resultPayload -> {
                result.addProperty("status", resultPayload.status());
                result.addProperty("summary", resultPayload.summary());
                result.add("artifactRefs", ids(resultPayload.artifactRefs()));
                result.add("memoryRefs", ids(resultPayload.memoryRefs()));
            }
            case QuestionPayload question -> {
                result.addProperty("question", question.question());
                result.add("contextRefs", ids(question.contextRefs()));
            }
            case AnswerPayload answer -> {
                result.addProperty("answer", answer.answer());
                result.add("artifactRefs", ids(answer.artifactRefs()));
                result.add("memoryRefs", ids(answer.memoryRefs()));
            }
            case ControlPayload control -> {
                result.addProperty("command", control.command());
                result.addProperty("reason", control.reason());
            }
        }
        return result;
    }

    private static AgentMessagePayload decodePayload(String payloadType, JsonObject value) {
        if (!payloadType.equals(required(value, "payloadType"))) {
            throw new IllegalArgumentException("payload type mismatch");
        }
        return switch (payloadType) {
            case TaskHandoffPayload.TYPE -> new TaskHandoffPayload(
                    required(value, "acceptance"), ids(value, "inputRefs"),
                    new LinkedHashSet<>(strings(value, "allowedCapabilities")),
                    new DelegationResourceScope(
                            new ResourceSpaceRef(id(value, "resourceSpaceId")),
                            new LinkedHashSet<>(strings(value, "resourceGrants"))),
                    Instant.ofEpochMilli(requiredLong(value, "expiresAt")),
                    optional(value, "taskDescription"));
            case ResultPayload.TYPE -> new ResultPayload(required(value, "status"),
                    required(value, "summary"), ids(value, "artifactRefs"), ids(value, "memoryRefs"));
            case QuestionPayload.TYPE -> new QuestionPayload(required(value, "question"),
                    ids(value, "contextRefs"));
            case AnswerPayload.TYPE -> new AnswerPayload(required(value, "answer"),
                    ids(value, "artifactRefs"), ids(value, "memoryRefs"));
            case ControlPayload.TYPE -> new ControlPayload(required(value, "command"),
                    required(value, "reason"));
            default -> throw new IllegalArgumentException("unsupported AgentMessage payload type");
        };
    }

    private static JsonArray ids(List<StableId> values) {
        JsonArray result = new JsonArray();
        values.stream().map(StableId::value).forEach(result::add);
        return result;
    }

    private static List<StableId> ids(JsonObject root, String field) {
        JsonArray values = array(root, field);
        List<StableId> result = new ArrayList<>();
        for (JsonElement value : values) result.add(new StableId(value.getAsString()));
        return List.copyOf(result);
    }

    private static JsonArray strings(Set<String> values) {
        JsonArray result = new JsonArray();
        values.stream().sorted(Comparator.naturalOrder()).forEach(result::add);
        return result;
    }

    private static List<String> strings(JsonObject root, String field) {
        JsonArray values = array(root, field);
        List<String> result = new ArrayList<>();
        for (JsonElement value : values) result.add(value.getAsString());
        return List.copyOf(result);
    }

    private static JsonArray array(JsonObject root, String field) {
        if (!root.has(field) || !root.get(field).isJsonArray()) {
            throw new IllegalArgumentException("message field must be an array: " + field);
        }
        return root.getAsJsonArray(field);
    }

    private static JsonObject object(JsonObject root, String field) {
        if (!root.has(field) || !root.get(field).isJsonObject()) {
            throw new IllegalArgumentException("message field must be an object: " + field);
        }
        return root.getAsJsonObject(field);
    }

    private static void id(JsonObject root, String field, StableId value) {
        if (value != null) root.addProperty(field, value.value());
    }

    private static StableId id(JsonObject root, String field) {
        return new StableId(required(root, field));
    }

    private static StableId optionalId(JsonObject root, String field) {
        return root.has(field) && !root.get(field).isJsonNull()
                ? new StableId(root.get(field).getAsString()) : null;
    }

    private static String required(JsonObject root, String field) {
        if (!root.has(field) || root.get(field).isJsonNull()
                || !(root.get(field) instanceof JsonPrimitive)) {
            throw new IllegalArgumentException("message field is missing: " + field);
        }
        String value = root.get(field).getAsString();
        if (value.isBlank()) throw new IllegalArgumentException("message field is blank: " + field);
        return value;
    }

    private static String optional(JsonObject root, String field) {
        if (!root.has(field) || root.get(field).isJsonNull()) return "";
        if (!root.get(field).isJsonPrimitive()) {
            throw new IllegalArgumentException("message field must be a string: " + field);
        }
        return root.get(field).getAsString();
    }

    private static long requiredLong(JsonObject root, String field) {
        if (!root.has(field) || !root.get(field).isJsonPrimitive()
                || !root.get(field).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("message numeric field is missing: " + field);
        }
        return root.get(field).getAsLong();
    }
}
