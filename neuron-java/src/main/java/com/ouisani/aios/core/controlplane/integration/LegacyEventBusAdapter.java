package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.network.EventBus;
import com.google.gson.Gson;

import java.time.Instant;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Compatibility publisher from the typed Domain event contract to old
 * string-channel EventBus consumers. It owns no Domain state or lifecycle.
 */
public final class LegacyEventBusAdapter implements DomainEventPublisher {

    private final EventBus eventBus;
    private final Map<ControlPlaneEvent.Type, String> channelByType;
    private final Map<StableId, String> publishedJsonById = new HashMap<>();
    private final Map<StableId, Long> lastSequenceByRun = new HashMap<>();
    private final Gson gson = new Gson();
    private static final Type STRING_MAP_TYPE = new TypeToken<Map<String, String>>() { }.getType();

    public LegacyEventBusAdapter(EventBus eventBus,
                                 Map<ControlPlaneEvent.Type, String> channelByType) {
        this.eventBus = Objects.requireNonNull(eventBus, "event bus must not be null");
        if (channelByType == null || channelByType.isEmpty()) {
            throw new IllegalArgumentException("legacy channel mapping must not be empty");
        }
        Map<ControlPlaneEvent.Type, String> copy = new LinkedHashMap<>();
        channelByType.forEach((type, channel) -> {
            Objects.requireNonNull(type, "legacy mapping type must not be null");
            if (channel == null || channel.isBlank() || !channel.equals(channel.trim())) {
                throw new IllegalArgumentException("legacy channel must be non-blank and unpadded");
            }
            copy.put(type, channel);
        });
        this.channelByType = Collections.unmodifiableMap(copy);
    }

    public static LegacyEventBusAdapter using(EventBus eventBus,
                                              Map<ControlPlaneEvent.Type, String> channelByType) {
        return new LegacyEventBusAdapter(eventBus, channelByType);
    }

    @Override
    public synchronized PublishResult publish(ControlPlaneEvent event) {
        if (event == null || event.envelope() == null) {
            return rejected(null, "missing_event_envelope");
        }
        EventEnvelope envelope = event.envelope();
        StableId eventId = envelope.eventId();
        String channel = channelByType.get(envelope.type());
        if (channel == null) return rejected(eventId, "legacy_channel_mapping_missing");

        String json = serialize(envelope);
        String previousJson = publishedJsonById.get(eventId);
        if (previousJson != null) {
            return previousJson.equals(json)
                    ? new PublishResult(Outcome.DUPLICATE, eventId, "event_id_already_published")
                    : rejected(eventId, "event_id_conflict");
        }

        if (envelope.runId() != null) {
            long previousSequence = lastSequenceByRun.getOrDefault(envelope.runId(), 0L);
            if (envelope.sequence() <= previousSequence) {
                return rejected(eventId, "run_sequence_not_monotonic");
            }
        }

        try {
            // The adapter is synchronous; EventBus retains its existing delivery semantics.
            eventBus.broadcast(channel, json);
            publishedJsonById.put(eventId, json);
            if (envelope.runId() != null) {
                lastSequenceByRun.put(envelope.runId(), envelope.sequence());
            }
            return new PublishResult(Outcome.PUBLISHED, eventId, "published_to_legacy_event_bus");
        } catch (RuntimeException e) {
            return rejected(eventId, "legacy_event_bus_publish_failed");
        }
    }

    /** Stable DTO JSON used by legacy consumers; no internal class or Throwable is serialized. */
    public String serialize(EventEnvelope envelope) {
        Objects.requireNonNull(envelope, "event envelope must not be null");
        ensureCompatible(envelope.schemaVersion());
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", envelope.schemaVersion().toString());
        root.addProperty("eventId", envelope.eventId().value());
        root.addProperty("type", envelope.type().name());
        root.addProperty("sequence", envelope.sequence());
        root.addProperty("timestamp", envelope.timestamp().toEpochMilli());
        if (envelope.traceId() != null) root.addProperty("traceId", envelope.traceId());
        addId(root, "organizationId", envelope.organizationId());
        addId(root, "executorId", envelope.executorId());
        addId(root, "agentProfileId", envelope.agentProfileId());
        addId(root, "agentInstanceId", envelope.agentInstanceId());
        addId(root, "resourceSpaceId", envelope.resourceSpaceId());
        addId(root, "missionId", envelope.missionId());
        addId(root, "runId", envelope.runId());
        addId(root, "nodeId", envelope.nodeId());
        addId(root, "policySetId", envelope.policySetId());

        JsonObject payload = new JsonObject();
        payload.addProperty("kind", envelope.payload().kind());
        payload.add("fields", gson.toJsonTree(envelope.payload().fields()));
        if (envelope.payload() instanceof EventPayload.Error error) {
            payload.addProperty("code", error.code());
            payload.addProperty("message", error.message());
            payload.addProperty("retryable", error.retryable());
            payload.add("details", gson.toJsonTree(error.details()));
        }
        root.add("payload", payload);
        return gson.toJson(root);
    }

    /** Decode only the stable DTO emitted by {@link #serialize(EventEnvelope)}. */
    public EventEnvelope deserialize(String json) {
        if (json == null || json.isBlank()) throw new IllegalArgumentException("event JSON is blank");
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonObject payload = root.getAsJsonObject("payload");
        String kind = requiredString(payload, "kind");
        Map<String, String> fields = readStringMap(payload, "fields");
        EventPayload eventPayload;
        if ("ERROR".equals(kind)) {
            Map<String, String> details = payload.has("details")
                    ? readStringMap(payload, "details") : withoutErrorMetadata(fields);
            eventPayload = new EventPayload.Error(requiredString(payload, "code"),
                    requiredString(payload, "message"),
                    payload.has("retryable") && payload.get("retryable").getAsBoolean(),
                    details);
        } else {
            eventPayload = new EventPayload.Data(kind, fields);
        }
        SchemaVersion schemaVersion = SchemaVersion.parse(requiredString(root, "schemaVersion"));
        ensureCompatible(schemaVersion);
        return new EventEnvelope(
                schemaVersion,
                new StableId(requiredString(root, "eventId")),
                ControlPlaneEvent.Type.fromValue(requiredString(root, "type")),
                root.get("sequence").getAsLong(),
                Instant.ofEpochMilli(root.get("timestamp").getAsLong()),
                optionalString(root, "traceId"), eventPayload,
                optionalId(root, "organizationId"), optionalId(root, "executorId"),
                optionalId(root, "agentProfileId"), optionalId(root, "agentInstanceId"),
                optionalId(root, "resourceSpaceId"), optionalId(root, "missionId"),
                optionalId(root, "runId"), optionalId(root, "nodeId"),
                optionalId(root, "policySetId"));
    }

    private static PublishResult rejected(StableId eventId, String reason) {
        return new PublishResult(Outcome.REJECTED, eventId, reason);
    }

    private static void addId(JsonObject root, String name, StableId value) {
        if (value != null) root.addProperty(name, value.value());
    }

    private static StableId optionalId(JsonObject root, String name) {
        return root.has(name) && !root.get(name).isJsonNull()
                ? new StableId(root.get(name).getAsString()) : null;
    }

    private static String optionalString(JsonObject root, String name) {
        return root.has(name) && !root.get(name).isJsonNull()
                ? root.get(name).getAsString() : null;
    }

    private static String requiredString(JsonObject root, String name) {
        if (!root.has(name) || root.get(name).isJsonNull()) {
            throw new IllegalArgumentException("missing event JSON field: " + name);
        }
        return root.get(name).getAsString();
    }

    private Map<String, String> readStringMap(JsonObject root, String name) {
        if (!root.has(name) || root.get(name).isJsonNull()) return Map.of();
        Map<String, String> values = gson.fromJson(root.get(name), STRING_MAP_TYPE);
        return values == null ? Map.of() : values;
    }

    private static Map<String, String> withoutErrorMetadata(Map<String, String> fields) {
        Map<String, String> details = new LinkedHashMap<>(fields);
        details.remove("code");
        details.remove("message");
        details.remove("retryable");
        return details;
    }

    private static void ensureCompatible(SchemaVersion schemaVersion) {
        if (!schemaVersion.isCompatibleWith(SchemaVersion.V1_0)) {
            throw new IllegalArgumentException("unsupported control-plane event schema version: "
                    + schemaVersion);
        }
    }
}
