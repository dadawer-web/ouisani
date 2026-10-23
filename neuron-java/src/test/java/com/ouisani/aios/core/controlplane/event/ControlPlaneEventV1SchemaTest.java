package com.ouisani.aios.core.controlplane.event;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Golden and structural checks for the public ControlPlaneEvent v1 schema. */
class ControlPlaneEventV1SchemaTest {

    private static final String ROOT = "/contracts/control-plane-event/v1/";
    private static final List<String> GOLDEN = List.of(
            "executor-registered.json", "run-progress.json", "error.json");

    @Test
    void schemaFreezesEnvelopeTypesAndForwardCompatibility() {
        JsonObject schema = read(ROOT + "control-plane-event-v1.schema.json");
        assertEquals("https://json-schema.org/draft/2020-12/schema",
                schema.get("$schema").getAsString());
        assertEquals("1.0", schema.getAsJsonObject("properties")
                .getAsJsonObject("schemaVersion").get("const").getAsString());
        assertTrue(schema.get("additionalProperties").getAsBoolean(),
                "v1 consumers must tolerate optional future fields");

        JsonArray types = schema.getAsJsonObject("properties").getAsJsonObject("type")
                .getAsJsonArray("enum");
        Set<String> schemaTypes = types.asList().stream()
                .map(value -> value.getAsString()).collect(Collectors.toSet());
        Set<String> javaTypes = Set.of(ControlPlaneEvent.Type.values()).stream()
                .map(Enum::name).collect(Collectors.toSet());
        assertEquals(javaTypes, schemaTypes);

        JsonArray associationFields = schema.getAsJsonArray("x-associationFields");
        assertEquals(Set.of("organizationId", "executorId", "agentProfileId",
                        "agentInstanceId", "resourceSpaceId", "missionId", "runId",
                        "nodeId", "policySetId"), associationFields.asList().stream()
                .map(value -> value.getAsString()).collect(Collectors.toSet()));
        assertTrue(schema.get("x-sequenceRule").getAsString().contains("eventId"));
        assertTrue(schema.get("x-compatibilityRule").getAsString().contains("v2"));
    }

    @Test
    void schemaMatrixMatchesThePureJavaAssociationContract() {
        JsonObject schema = read(ROOT + "control-plane-event-v1.schema.json");
        JsonObject matrix = schema.getAsJsonObject("x-associationMatrix");
        assertEquals(ControlPlaneEvent.Type.values().length, matrix.size());
        for (ControlPlaneEvent.Type type : ControlPlaneEvent.Type.values()) {
            JsonObject entry = matrix.getAsJsonObject(type.name());
            assertNotNull(entry, "missing association matrix entry for " + type.name());
            Set<String> required = entry.getAsJsonArray("required").asList().stream()
                    .map(value -> value.getAsString()).collect(Collectors.toSet());
            Set<String> expected = type.requiredAssociations().stream()
                    .map(ControlPlaneEvent.Association::fieldName).collect(Collectors.toSet());
            assertEquals(expected, required, type.name());
            assertTrue(required.stream().allMatch(field ->
                    Set.of("organizationId", "executorId", "agentProfileId", "agentInstanceId",
                            "resourceSpaceId", "missionId", "runId", "nodeId", "policySetId")
                            .contains(field)));
        }
    }

    @Test
    void goldenEventsCarryIdentityOrderingAndNoInternalOrSecretValues() {
        for (String fixture : GOLDEN) {
            JsonObject event = read(ROOT + "golden/" + fixture);
            for (String field : List.of("schemaVersion", "eventId", "type", "sequence",
                    "timestamp", "traceId", "payload")) {
                assertTrue(event.has(field), fixture + " missing " + field);
            }
            assertEquals("1.0", event.get("schemaVersion").getAsString(), fixture);
            JsonObject payload = event.getAsJsonObject("payload");
            assertTrue(payload.has("kind"), fixture);
            assertTrue(payload.has("fields"), fixture);
            String serialized = event.toString();
            for (String forbidden : List.of("com.ouisani", "sqlite", "QueryEngine",
                    "Throwable", "AIOS-SUPER-SECRET-KEY", "?token=", "Bearer ")) {
                assertFalse(serialized.contains(forbidden), fixture + " contains " + forbidden);
            }
        }
    }

    @Test
    void associationMatrixDoesNotRequireFakeSystemIds() {
        JsonObject registered = read(ROOT + "golden/executor-registered.json");
        assertFalse(registered.has("organizationId"));
        assertFalse(registered.has("runId"));
        assertEquals(0, registered.get("sequence").getAsInt());

        JsonObject progress = read(ROOT + "golden/run-progress.json");
        assertTrue(progress.has("organizationId"));
        assertTrue(progress.has("runId"));
        assertTrue(progress.get("sequence").getAsInt() > 0);
    }

    private static JsonObject read(String resource) {
        try (InputStream stream = ControlPlaneEventV1SchemaTest.class
                .getResourceAsStream(resource)) {
            assertNotNull(stream, "missing contract resource: " + resource);
            try (InputStreamReader reader = new InputStreamReader(stream,
                    StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (IOException failure) {
            throw new AssertionError("cannot read contract resource " + resource, failure);
        }
    }
}
