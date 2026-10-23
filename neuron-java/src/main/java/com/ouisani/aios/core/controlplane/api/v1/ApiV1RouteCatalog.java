package com.ouisani.aios.core.controlplane.api.v1;

import java.util.List;
import java.util.Objects;

/**
 * Frozen route vocabulary for P1-10.  This is a pure contract: it does not
 * register Javalin handlers or decide how an Application Service is wired.
 */
public final class ApiV1RouteCatalog {
    public static final String PREFIX = "/api/v1";

    private static final List<RouteSpec> ROUTES = List.of(
            route("EXECUTORS", "GET", "/api/v1/executors", false, false, null),
            route("EXECUTORS", "POST", "/api/v1/executors", true, false, null),
            route("CAPABILITIES", "GET", "/api/v1/executors/{executorId}/capabilities", false, false, null),
            route("ORGANIZATIONS", "GET", "/api/v1/organizations", false, false, null),
            route("ORGANIZATIONS", "POST", "/api/v1/organizations", true, false, null),
            route("ROLES", "GET", "/api/v1/organizations/{organizationId}/roles", false, false, null),
            route("ROLES", "POST", "/api/v1/organizations/{organizationId}/roles", true, false, null),
            route("AGENT_PROFILES", "GET", "/api/v1/organizations/{organizationId}/agent-profiles", false, false, null),
            route("AGENT_PROFILES", "POST", "/api/v1/organizations/{organizationId}/agent-profiles", true, false, null),
            route("EXECUTOR_ASSIGNMENTS", "GET", "/api/v1/organizations/{organizationId}/executor-assignments", false, false, null),
            route("EXECUTOR_ASSIGNMENTS", "POST", "/api/v1/organizations/{organizationId}/executor-assignments", true, false, null),
            route("RESOURCE_SPACES", "GET", "/api/v1/organizations/{organizationId}/resource-spaces", false, false, null),
            route("RESOURCE_SPACES", "POST", "/api/v1/organizations/{organizationId}/resource-spaces", true, false, null),
            route("POLICIES", "GET", "/api/v1/organizations/{organizationId}/policies", false, false, null),
            route("POLICIES", "POST", "/api/v1/organizations/{organizationId}/policies", true, false, null),
            route("POLICY_BINDINGS", "POST", "/api/v1/organizations/{organizationId}/policy-bindings", true, false, null),
            route("MISSIONS", "GET", "/api/v1/organizations/{organizationId}/missions", false, false, "/api/missions"),
            route("MISSIONS", "POST", "/api/v1/organizations/{organizationId}/missions", true, false, null),
            route("PLANS", "GET", "/api/v1/missions/{missionId}/plans", false, false, null),
            route("PLANS", "POST", "/api/v1/missions/{missionId}/plans", true, false, null),
            route("RUNS", "GET", "/api/v1/missions/{missionId}/runs", false, false, "/api/runs"),
            route("RUNS", "POST", "/api/v1/missions/{missionId}/runs", true, false, null),
            route("RUNS", "GET", "/api/v1/runs/{runId}", false, false, "/api/runs/{runId}"),
            route("EVENTS", "GET", "/api/v1/runs/{runId}/events", false, true, "/api/runs/{runId}/timeline"),
            route("RUN_NODES", "POST", "/api/v1/runs/{runId}/nodes/{nodeId}/route", true, false, null),
            route("APPROVALS", "GET", "/api/v1/runs/{runId}/approvals", false, true, null),
            route("APPROVALS", "POST", "/api/v1/runs/{runId}/approvals", true, false, null),
            route("APPROVALS", "POST", "/api/v1/runs/{runId}/approvals/{approvalId}/revoke", true, false, null),
            route("POLICY_LEASES", "POST", "/api/v1/runs/{runId}/policy-leases", true, false, null),
            route("ARTIFACTS", "GET", "/api/v1/runs/{runId}/artifacts", false, true, "/api/artifacts/{runId}"),
            route("ARTIFACTS", "POST", "/api/v1/runs/{runId}/artifacts", true, false, null));

    private ApiV1RouteCatalog() {
    }

    public static List<RouteSpec> routes() {
        return ROUTES;
    }

    public static List<RouteSpec> routesFor(String resource) {
        String normalized = Objects.requireNonNull(resource, "resource must not be null");
        return ROUTES.stream().filter(route -> route.resource().equals(normalized)).toList();
    }

    private static RouteSpec route(String resource, String method, String path,
                                   boolean command, boolean cursor, String legacyPath) {
        return new RouteSpec(resource, method, path, command, cursor, legacyPath);
    }

    public record RouteSpec(String resource, String method, String path,
                            boolean command, boolean cursor, String legacyPath) {
        public RouteSpec {
            resource = ApiV1Text.required(resource, "route resource", 80);
            method = ApiV1Text.required(method, "route method", 8).toUpperCase();
            if (!List.of("GET", "POST", "PATCH", "DELETE").contains(method)) {
                throw new IllegalArgumentException("unsupported route method");
            }
            path = ApiV1Text.required(path, "route path", 256);
            if (!path.startsWith(PREFIX + "/") || path.contains("//")) {
                throw new IllegalArgumentException("route path must be under /api/v1");
            }
            legacyPath = ApiV1Text.optional(legacyPath, "legacy path", 256);
            if (command && !List.of("POST", "PATCH", "DELETE").contains(method)) {
                throw new IllegalArgumentException("only mutating routes may require idempotency");
            }
        }
    }
}
