package com.ouisani.aios.core.controlplane.adapter;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Golden and structural checks for the public Adapter Protocol v1 schema. */
class AgentAdapterV1SchemaTest {

    private static final String ROOT = "/contracts/agent-adapter/v1/";
    private static final List<String> GOLDEN = List.of(
            "describe-response.json",
            "start-request.json",
            "events-response.json",
            "cancel-request.json",
            "unsupported-checkpoint-response.json",
            "result-response.json");

    @Test
    void schemaDeclaresStableEnvelopeAndAllOperations() {
        JsonObject schema = read(ROOT + "agent-adapter-v1.schema.json");

        assertEquals("https://json-schema.org/draft/2020-12/schema",
                schema.get("$schema").getAsString());
        assertEquals("https://neuron.local/contracts/agent-adapter/v1/agent-adapter-v1.schema.json",
                schema.get("$id").getAsString());
        assertEquals("1.0", schema.getAsJsonObject("properties")
                .getAsJsonObject("schemaVersion").get("const").getAsString());

        JsonArray types = schema.getAsJsonObject("properties")
                .getAsJsonObject("messageType").getAsJsonArray("enum");
        assertEquals(16, types.size());
        assertTrue(types.asList().stream().map(value -> value.getAsString())
                .anyMatch("start.request"::equals));
        assertTrue(types.asList().stream().map(value -> value.getAsString())
                .anyMatch("resume.response"::equals));

        JsonObject definitions = schema.getAsJsonObject("$defs");
        for (String definition : List.of("governance", "semantics", "structuredError",
                "event", "actionRequest", "canonicalGovernanceContext", "startRequest", "eventsResponse",
                "operationResponse", "resultResponse")) {
            assertTrue(definitions.has(definition), "missing public definition: " + definition);
        }
        JsonObject context = definitions.getAsJsonObject("canonicalGovernanceContext");
        assertEquals(List.of("schemaVersion", "actionId", "actionDigest", "delegationId",
                "policyDecisionId", "approvalId"),
                context.getAsJsonArray("required").asList().stream()
                        .map(value -> value.getAsString()).toList());
        assertTrue(schema.getAsJsonObject("$defs").getAsJsonObject("startRequest")
                .getAsJsonObject("properties").has("governanceContext"));
        assertTrue(schema.get("description").getAsString().contains("Unknown fields"));
    }

    @Test
    void goldenMessagesAreVersionedAndUseOnlyPublicNames() {
        for (String fixture : GOLDEN) {
            JsonObject message = read(ROOT + "golden/" + fixture);
            assertEquals("1.0", message.get("schemaVersion").getAsString(), fixture);
            assertNotNull(message.get("messageType"), fixture);
            JsonObject payload = message.getAsJsonObject("payload");
            assertNotNull(payload, fixture);
            assertTrue(payload.has("requestId"), fixture + " must carry requestId");

            String serialized = message.toString();
            for (String forbidden : List.of("com.ouisani", "sqlite", "QueryEngine",
                    "Throwable", "OpenAI", "AIOS-SUPER-SECRET-KEY", "?token=")) {
                assertFalse(serialized.contains(forbidden), fixture + " contains " + forbidden);
            }
        }
    }

    @Test
    void mutatingOperationsCarryIdempotencyAndStructuredErrors() {
        for (String fixture : List.of("start-request.json", "cancel-request.json")) {
            assertTrue(read(ROOT + "golden/" + fixture).getAsJsonObject("payload")
                    .has("idempotencyKey"), fixture);
        }
        JsonObject unsupported = read(ROOT + "golden/unsupported-checkpoint-response.json")
                .getAsJsonObject("payload");
        assertEquals("REJECTED", unsupported.get("status").getAsString());
        assertFalse(unsupported.get("capabilitySupported").getAsBoolean());
        assertEquals("UNSUPPORTED_CAPABILITY", unsupported.getAsJsonObject("error")
                .get("code").getAsString());
        assertTrue(unsupported.getAsJsonObject("error").has("traceId"));
    }

    @Test
    void eventGoldenCarriesRunScopedOrderingAndIdentity() {
        JsonObject event = read(ROOT + "golden/events-response.json")
                .getAsJsonObject("payload").getAsJsonArray("events").get(0).getAsJsonObject();
        for (String field : List.of("schemaVersion", "eventId", "type", "sequence",
                "timestamp", "traceId", "organizationId", "executorId", "runId",
                "payload")) {
            assertTrue(event.has(field), "missing event field: " + field);
        }
        assertEquals(1, event.get("sequence").getAsInt());
        assertEquals("STARTED", event.getAsJsonObject("payload").get("kind").getAsString());
    }

    @Test
    void governanceDeclarationCannotBeConfusedWithVerification() {
        JsonObject governance = read(ROOT + "golden/describe-response.json")
                .getAsJsonObject("payload").getAsJsonObject("governance");
        assertEquals("MANAGED", governance.get("declaredLevel").getAsString());
        assertEquals("UNVERIFIED", governance.get("verificationStatus").getAsString());
        assertEquals("NONE", governance.get("verificationMethod").getAsString());
        assertTrue(governance.getAsJsonArray("evidenceCodes").asList().stream()
                .map(value -> value.getAsString()).anyMatch("LEASE_ENFORCED"::equals));
        assertEquals(0, governance.getAsJsonArray("evidenceRefs").size());
    }

    private static JsonObject read(String resource) {
        try (InputStream stream = AgentAdapterV1SchemaTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream, "missing contract resource: " + resource);
            try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (java.io.IOException failure) {
            throw new AssertionError("cannot read contract resource " + resource, failure);
        }
    }
}
