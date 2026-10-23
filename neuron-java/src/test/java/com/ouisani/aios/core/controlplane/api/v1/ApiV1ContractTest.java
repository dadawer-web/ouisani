package com.ouisani.aios.core.controlplane.api.v1;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ApiV1ContractTest {

    @Test
    void catalogFreezesFirstBatchResourcesAndMutationHeaders() {
        List<ApiV1RouteCatalog.RouteSpec> routes = ApiV1RouteCatalog.routes();
        assertTrue(routes.size() >= 25);
        assertTrue(routes.stream().allMatch(route -> route.path().startsWith("/api/v1/")));
        Set<String> resources = routes.stream().map(ApiV1RouteCatalog.RouteSpec::resource).collect(
                java.util.stream.Collectors.toSet());
        assertTrue(resources.containsAll(Set.of("EXECUTORS", "CAPABILITIES", "ORGANIZATIONS",
                "ROLES", "AGENT_PROFILES", "EXECUTOR_ASSIGNMENTS", "RESOURCE_SPACES",
                "POLICIES", "MISSIONS", "PLANS", "RUNS", "EVENTS", "APPROVALS", "ARTIFACTS")));
        assertTrue(routes.stream().filter(ApiV1RouteCatalog.RouteSpec::command)
                .allMatch(route -> List.of("POST", "PATCH", "DELETE").contains(route.method())));
        assertTrue(routes.stream().anyMatch(route -> route.resource().equals("EVENTS")
                && route.cursor() && route.method().equals("GET")));
        assertTrue(routes.stream().anyMatch(route -> route.legacyPath() != null));
    }

    @Test
    void commonDtosValidateAndRemainImmutable() {
        ApiCommandMetadata metadata = new ApiCommandMetadata("cmd-1", "trace-1");
        assertEquals("cmd-1", metadata.idempotencyKey());
        assertEquals("0", ApiCursor.initial().value());
        assertThrows(IllegalArgumentException.class, () -> new ApiCursor("page 2"));
        assertThrows(IllegalArgumentException.class, () -> new ApiPage<>(List.of("x"), null, true));
        assertThrows(NullPointerException.class, () -> new ApiEventDto(
                "event-1", "1.0", "RUN_PROGRESS", 1, null, "trace-1", "org-1", null,
                null, null, "space-1", "mission-1", "run-1", null, "policy-1",
                "run.progress", Map.of()));

        Map<String, String> details = new java.util.HashMap<>();
        details.put("authorization", "Bearer secret-value");
        ApiError error = new ApiError("invalid_scope", "bad token=super-secret", false,
                "trace-1", details);
        assertEquals("INVALID_SCOPE", error.code());
        assertFalse(error.message().contains("super-secret"));
        assertFalse(error.details().get("authorization").contains("secret-value"));
        assertThrows(UnsupportedOperationException.class,
                () -> error.details().put("x", "y"));

        Map<String, String> payload = new java.util.HashMap<>();
        payload.put("state", "RUNNING");
        ApiEventDto event = new ApiEventDto("event-1", "1.0", "RUN_PROGRESS", 1,
                java.time.Instant.parse("2026-01-01T00:00:00Z"), "trace-1", "org-1", null,
                null, null, "space-1", "mission-1", "run-1", null, "policy-1",
                "run.progress", payload);
        payload.put("state", "MUTATED");
        assertEquals("RUNNING", event.payload().get("state"));
    }

    @Test
    void resourceDtosUseOnlyStableApiScalars() {
        ApiV1ResourceDtos.Capability capability = new ApiV1ResourceDtos.Capability(
                "cap-1", "inspect", "1.0", Set.of("read"), "MANAGED");
        ApiV1ResourceDtos.Executor executor = new ApiV1ResourceDtos.Executor(
                "executor-1", "http", "1.0", "AVAILABLE", "MANAGED",
                List.of(capability), null);
        assertEquals("executor-1", executor.executorId());
        assertEquals("read", executor.capabilities().get(0).operations().iterator().next());
        assertThrows(UnsupportedOperationException.class,
                () -> executor.capabilities().add(capability));
        assertThrows(IllegalArgumentException.class, () -> new ApiV1ResourceDtos.Run(
                "run-1", "org-1", "mission-1", 0, "RUNNING", null, null));
    }

    @Test
    void apiPackageHasNoTransportPersistenceOrDomainImplementationDependency() throws Exception {
        Path sourceRoot = Path.of("src/main/java/com/ouisani/aios/core/controlplane/api/v1");
        List<Path> sources;
        try (var stream = Files.walk(sourceRoot)) {
            sources = stream.filter(path -> path.toString().endsWith(".java")).toList();
        }
        assertFalse(sources.isEmpty());
        for (Path source : sources) {
            String text = Files.readString(source);
            assertFalse(text.contains("io.javalin"), source.toString());
            assertFalse(text.contains("com.google.gson"), source.toString());
            assertFalse(text.contains("com.fasterxml.jackson"), source.toString());
            assertFalse(text.contains("sqlite"), source.toString().toLowerCase());
            assertFalse(text.contains("QueryEngine"), source.toString());
            assertFalse(text.contains("WorkflowEngine"), source.toString());
            assertFalse(text.contains("Thread.startVirtualThread"), source.toString());
        }
    }
}
