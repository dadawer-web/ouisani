package com.ouisani.aios.core.controlplane.api.v1;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Structural/golden checks for the generated REST v1 OpenAPI contract. */
class RestV1OpenApiContractTest {

    private static final String RESOURCE = "/contracts/rest/v1/openapi.json";

    @Test
    void documentFreezesVersionSecurityErrorsAndCompatibilityRules() {
        JsonObject document = read();
        assertEquals("3.1.0", document.get("openapi").getAsString());
        assertEquals("1.0.0", document.getAsJsonObject("info").get("version").getAsString());
        assertEquals("1.0", document.get("x-contractVersion").getAsString());
        assertTrue(document.getAsJsonObject("components").getAsJsonObject("securitySchemes")
                .has("bearerAuth"));
        JsonObject compatibility = document.getAsJsonObject("x-compatibility");
        assertEquals("ignore", compatibility.get("unknownFields").getAsString());
        assertEquals("requires-v2", compatibility.get("removedOrRenamedField").getAsString());
        assertTrue(compatibility.get("idempotency").getAsString().contains("conflict"));
        assertTrue(compatibility.get("cursor").getAsString().contains("eventId"));
        assertTrue(compatibility.get("errors").getAsString().contains("traceId"));
    }

    @Test
    void everyFrozenCatalogRouteIsRepresentedWithScopeAndStructuredErrors() {
        JsonObject paths = read().getAsJsonObject("paths");
        assertEquals(49, paths.size(), "the public inventory must include all current route modules");
        for (ApiV1RouteCatalog.RouteSpec route : ApiV1RouteCatalog.routes()) {
            assertTrue(paths.has(route.path()), "missing catalog path " + route.path());
            JsonObject operation = paths.getAsJsonObject(route.path())
                    .getAsJsonObject(route.method().toLowerCase());
            assertNotNull(operation, "missing catalog method " + route.method() + " " + route.path());
            assertTrue(operation.getAsJsonArray("security").size() > 0, route.path());
            JsonObject responses = operation.getAsJsonObject("responses");
            for (String status : List.of("401", "403", "409")) {
                assertTrue(responses.has(status), route.method() + " " + route.path());
                assertTrue(responses.getAsJsonObject(status).getAsJsonObject("content")
                        .getAsJsonObject("application/json").getAsJsonObject("schema")
                        .get("$ref").getAsString().endsWith("/ErrorResponse"));
            }
            if (route.command()) {
                assertTrue(operation.getAsJsonArray("parameters").asList().stream()
                        .map(value -> value.getAsJsonObject().get("name").getAsString())
                        .anyMatch("Idempotency-Key"::equals), route.path());
            }
            if (route.cursor()) {
                assertTrue(operation.getAsJsonArray("parameters").asList().stream()
                        .map(value -> value.getAsJsonObject().get("name").getAsString())
                        .anyMatch("cursor"::equals), route.path());
            }
        }
    }

    @Test
    void publicSchemasDoNotExposeInternalImplementationNames() {
        String serialized = read().toString();
        for (String forbidden : List.of("com.ouisani", "sqlite", "QueryEngine", "WorkflowEngine",
                "Throwable", "OpenAI", "AIOS-SUPER-SECRET-KEY", "?token=")) {
            assertFalse(serialized.contains(forbidden), forbidden);
        }
        JsonObject schemas = read().getAsJsonObject("components").getAsJsonObject("schemas");
        for (String schemaName : List.of("ErrorResponse", "Event", "Executor", "Organization",
                "Mission", "Run", "Approval", "Artifact")) {
            assertTrue(schemas.has(schemaName), "missing public schema " + schemaName);
        }
    }

    @Test
    void generatedDocumentHasNoDuplicateMethodDefinitions() {
        JsonObject paths = read().getAsJsonObject("paths");
        for (Map.Entry<String, com.google.gson.JsonElement> entry : paths.entrySet()) {
            assertTrue(entry.getValue().getAsJsonObject().entrySet().stream()
                    .map(Map.Entry::getKey)
                    .allMatch(key -> List.of("get", "post", "put", "patch", "delete", "head", "options", "trace")
                            .contains(key)), "non-operation key in " + entry.getKey());
        }
    }

    private static JsonObject read() {
        try (InputStream stream = RestV1OpenApiContractTest.class.getResourceAsStream(RESOURCE)) {
            assertNotNull(stream, "missing generated REST contract");
            try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (IOException failure) {
            throw new AssertionError("cannot read " + RESOURCE, failure);
        }
    }
}
