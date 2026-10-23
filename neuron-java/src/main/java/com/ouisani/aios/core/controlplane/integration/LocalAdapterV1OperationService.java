package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.Gson;
import com.ouisani.aios.core.controlplane.application.AdapterOperationLedgerRepository;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Application service for the local Agent Adapter Protocol v1 operation
 * boundary. Registration/health and protocol operations share one injected
 * composition, while operation/run/event facts are read from the durable
 * operation ledger. This boundary remains deterministic and does not invoke a
 * Tool, LLM, MCP client or remote endpoint.
 */
public final class LocalAdapterV1OperationService {

    private static final Gson JSON = new Gson();

    private final ExecutorRegistry registry;
    private final AdapterOperationLedgerRepository ledger;
    private final Clock clock;
    private final Object lock = new Object();

    public LocalAdapterV1OperationService(ControlPlaneGatewayComposition composition) {
        this(composition, Clock.systemUTC());
    }

    public LocalAdapterV1OperationService(ControlPlaneGatewayComposition composition, Clock clock) {
        Objects.requireNonNull(composition, "control-plane composition must not be null");
        this.registry = Objects.requireNonNull(composition.executorRegistry(),
                "executor registry must not be null");
        this.ledger = Objects.requireNonNull(composition.adapterOperationLedger(),
                "adapter operation ledger must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Compatibility no-op retained for callers of the former in-memory fixture. */
    public void recordOperation(String operation) {
        Objects.requireNonNull(operation, "operation must not be null");
    }

    /** Records a successful non-mutating protocol exchange durably. */
    public void recordExchange(String operation, Map<String, Object> request,
                               Map<String, Object> response) {
        Objects.requireNonNull(operation, "operation must not be null");
        Objects.requireNonNull(request, "operation request must not be null");
        Objects.requireNonNull(response, "operation response must not be null");
        try {
            ledger.recordExchange(new AdapterOperationLedgerRepository.ExchangeCommand(
                    operation, id(request, "requestId"), id(request, "traceId"),
                    optionalId(request.get("organizationId"), "organizationId"),
                    optionalId(request.get("runId"), "runId"),
                    optionalId(request.get("executorId"), "executorId"),
                    semanticDigest(request), response, clock.instant()));
        } catch (AdapterOperationLedgerRepository.Rejected failure) {
            throw translate(failure);
        }
    }

    public Map<String, Object> start(Map<String, Object> payload) {
        synchronized (lock) {
            String organizationId = id(payload, "organizationId");
            String runId = id(payload, "runId");
            String executorId = id(payload, "executorId");
            String idempotencyKey = id(payload, "idempotencyKey");
            String nodeId = id(payload, "nodeId");
            String profileId = id(payload, "agentProfileId");
            String instanceId = id(payload, "agentInstanceId");
            StableId resourceSpaceId = resourceSpace(payload);
            StableId policySetId = policySet(payload);
            StableId assignmentId = assignmentId(payload);
            StableId leaseId = leaseId(payload);
            CanonicalGovernanceContext governance = governanceContext(payload);
            String digest = semanticDigest(payload);

            // A retry of a durable start must replay even if health changed
            // after the original request. Only a new Run requires availability.
            boolean known = false;
            try {
                ledger.findRun(new StableId(organizationId), new StableId(runId),
                        new StableId(executorId));
                known = true;
            } catch (AdapterOperationLedgerRepository.Rejected failure) {
                if (!"RUN_NOT_FOUND".equals(failure.code())) throw translate(failure);
            }
            if (!known) requireAvailable(executorId);

            boolean cancelMode = "CANCEL".equalsIgnoreCase(optionalText(payload, "mode"))
                    || runId.endsWith("-cancel");
            Map<String, Object> startResponse = new LinkedHashMap<>();
            startResponse.put("status", "ACCEPTED");
            startResponse.put("runId", runId);
            startResponse.put("organizationId", organizationId);
            startResponse.put("executorId", executorId);
            startResponse.put("state", cancelMode ? "RUNNING" : "SUCCEEDED");
            startResponse.put("governanceContextStatus",
                    governance == null ? "NOT_SUPPLIED" : "VERIFIED");
            if (governance != null) {
                Map<String, Object> context = new LinkedHashMap<>();
                context.put("schemaVersion", CanonicalGovernanceContext.SCHEMA_VERSION);
                context.put("actionId", governance.actionId().value());
                context.put("actionDigest", governance.actionDigest());
                context.put("delegationId", governance.delegationId().value());
                context.put("policyDecisionId", governance.policyDecisionId().value());
                context.put("approvalId", governance.approvalId().value());
                startResponse.put("governanceContext", context);
            }

            Map<String, Object> result = cancelMode ? null
                    : result(organizationId, executorId, runId, "SUCCEEDED");
            List<AdapterOperationLedgerRepository.EventSpec> events = new ArrayList<>();
            events.add(new AdapterOperationLedgerRepository.EventSpec(
                    "STARTED", "RUNNING", "adapter operation accepted"));
            if (!cancelMode) {
                events.add(new AdapterOperationLedgerRepository.EventSpec(
                        "PROGRESS", "RUNNING", "deterministic conformance progress"));
                events.add(new AdapterOperationLedgerRepository.EventSpec(
                        "RESULT", "SUCCEEDED", "deterministic conformance result"));
            }
            try {
                return ledger.start(new AdapterOperationLedgerRepository.StartCommand(
                        new StableId(organizationId), new StableId(runId), new StableId(executorId),
                        new StableId(nodeId), new StableId(profileId), new StableId(instanceId),
                        assignmentId, leaseId, resourceSpaceId, policySetId,
                        id(payload, "requestId"), id(payload, "traceId"), idempotencyKey, digest,
                        cancelMode, startResponse, result, events, clock.instant(), governance)).response();
            } catch (AdapterOperationLedgerRepository.Rejected failure) {
                throw translate(failure);
            }
        }
    }

    public Map<String, Object> events(Map<String, Object> payload) {
        synchronized (lock) {
            String organizationId = id(payload, "organizationId");
            String runId = id(payload, "runId");
            String executorId = id(payload, "executorId");
            requireRegistered(executorId);
            try {
                long cursor = cursor(payload);
                AdapterOperationLedgerRepository.EventPage page = ledger.events(
                        new StableId(organizationId), new StableId(runId),
                        new StableId(executorId), cursor);
                Map<String, Object> next = new LinkedHashMap<>();
                next.put("sequence", page.nextSequence());
                next.put("token", "cursor-" + digest(organizationId + "|" + runId + "|"
                        + page.nextSequence()).substring(7, 23));
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("organizationId", organizationId);
                response.put("executorId", executorId);
                response.put("runId", runId);
                response.put("events", page.events());
                response.put("nextCursor", next);
                return response;
            } catch (AdapterOperationLedgerRepository.Rejected failure) {
                throw translate(failure);
            }
        }
    }

    public Map<String, Object> cancel(Map<String, Object> payload) {
        synchronized (lock) {
            String organizationId = id(payload, "organizationId");
            String runId = id(payload, "runId");
            String executorId = id(payload, "executorId");
            String idempotencyKey = id(payload, "idempotencyKey");
            requireRegistered(executorId);
            String digest = semanticDigest(payload);
            try {
                AdapterOperationLedgerRepository.RunSnapshot run = ledger.findRun(
                        new StableId(organizationId), new StableId(runId), new StableId(executorId));
                boolean terminal = "SUCCEEDED".equals(run.status()) || "CANCELLED".equals(run.status());
                Map<String, Object> response = response(terminal ? "ALREADY_DONE" : "CONFIRMED",
                        organizationId, executorId, runId);
                if (!terminal) response.put("confirmed", true);
                return ledger.cancel(new AdapterOperationLedgerRepository.CancelCommand(
                        new StableId(organizationId), new StableId(runId), new StableId(executorId),
                        id(payload, "requestId"), id(payload, "traceId"), idempotencyKey, digest,
                        response, result(organizationId, executorId, runId,
                                terminal ? run.status() : "CANCELLED"), clock.instant())).response();
            } catch (AdapterOperationLedgerRepository.Rejected failure) {
                throw translate(failure);
            }
        }
    }

    public Map<String, Object> result(Map<String, Object> payload) {
        synchronized (lock) {
            String organizationId = id(payload, "organizationId");
            String runId = id(payload, "runId");
            String executorId = id(payload, "executorId");
            requireRegistered(executorId);
            try {
                AdapterOperationLedgerRepository.RunSnapshot run = ledger.findRun(
                        new StableId(organizationId), new StableId(runId), new StableId(executorId));
                return run.result() == null
                        ? result(organizationId, executorId, runId, run.status())
                        : copy(run.result());
            } catch (AdapterOperationLedgerRepository.Rejected failure) {
                throw translate(failure);
            }
        }
    }

    public Map<String, Object> metrics() {
        synchronized (lock) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("transportScope", "local-control-plane");
            result.put("boundHost", "127.0.0.1");
            result.put("registered", registry.findAll().stream()
                    .map(snapshot -> snapshot.registration().executorId().value())
                    .sorted().toList());
            result.put("operations", new TreeMap<>(ledger.operationCounts()));
            result.put("knownRuns", ledger.knownRunCount());
            result.put("durableLedger", true);
            result.put("canonicalBridge", "LINKED_WHEN_RUN_EXISTS");
            return result;
        }
    }

    private void requireAvailable(String executorId) {
        ExecutorRegistry.ExecutorSnapshot snapshot = registry.find(new StableId(executorId)).orElse(null);
        if (snapshot == null) throw rejected(404, "EXECUTOR_NOT_REGISTERED", "executor is not registered");
        if (snapshot.registration().status() != ExecutorStatus.AVAILABLE) {
            throw rejected(503, "EXECUTOR_NOT_AVAILABLE",
                    "executor is not available for a new start");
        }
    }

    private void requireRegistered(String executorId) {
        if (registry.find(new StableId(executorId)).isEmpty()) {
            throw rejected(404, "EXECUTOR_NOT_REGISTERED", "executor is not registered");
        }
    }

    private static StableId resourceSpace(Map<String, Object> payload) {
        Object raw = payload.get("resourceScope");
        if (!(raw instanceof Map<?, ?> map)) {
            throw rejected(422, "INVALID_RESOURCE_SCOPE", "resource scope is required");
        }
        return new StableId(idValue(map.get("resourceSpaceId"), "resourceSpaceId"));
    }

    private static StableId policySet(Map<String, Object> payload) {
        Object raw = payload.get("resourceScope");
        if (!(raw instanceof Map<?, ?> map)) {
            throw rejected(422, "INVALID_RESOURCE_SCOPE", "resource scope is required");
        }
        return new StableId(idValue(map.get("policySetId"), "policySetId"));
    }

    private static StableId assignmentId(Map<String, Object> payload) {
        Object raw = payload.get("assignment");
        if (!(raw instanceof Map<?, ?> map)) {
            throw rejected(422, "INVALID_ASSIGNMENT", "assignment is required");
        }
        return new StableId(idValue(map.get("assignmentId"), "assignmentId"));
    }

    private static StableId leaseId(Map<String, Object> payload) {
        Object raw = payload.get("lease");
        if (!(raw instanceof Map<?, ?> map)) {
            throw rejected(422, "INVALID_LEASE", "lease is required");
        }
        return new StableId(idValue(map.get("leaseId"), "leaseId"));
    }

    /**
     * Parses only references.  The repository resolves every reference in
     * the same SQLite transaction and will reject a context that is absent,
     * out of scope, expired, or no longer authorized.
     */
    private static CanonicalGovernanceContext governanceContext(Map<String, Object> payload) {
        Object raw = payload.get("governanceContext");
        if (raw == null) return null;
        if (!(raw instanceof Map<?, ?> map)) {
            throw rejected(400, "INVALID_GOVERNANCE_CONTEXT",
                    "governanceContext must be an object");
        }
        String schemaVersion = contextText(map, "schemaVersion");
        if (!CanonicalGovernanceContext.SCHEMA_VERSION.equals(schemaVersion)) {
            throw rejected(422, "UNSUPPORTED_GOVERNANCE_CONTEXT_VERSION",
                    "governanceContext schemaVersion is not supported");
        }
        String actionId = contextId(map, "actionId");
        String actionDigest = contextText(map, "actionDigest");
        String delegationId = contextId(map, "delegationId");
        String policyDecisionId = contextId(map, "policyDecisionId");
        String approvalId = contextId(map, "approvalId");
        try {
            return new CanonicalGovernanceContext(new StableId(actionId), actionDigest,
                    new StableId(delegationId), new StableId(policyDecisionId),
                    new StableId(approvalId));
        } catch (IllegalArgumentException failure) {
            throw rejected(400, "INVALID_GOVERNANCE_CONTEXT",
                    "governanceContext contains an invalid field");
        }
    }

    private static String contextId(Map<?, ?> map, String name) {
        return idValue(map.get(name), "governanceContext." + name);
    }

    private static String contextText(Map<?, ?> map, String name) {
        Object value = map.get(name);
        if (!(value instanceof String text) || text.isBlank() || !text.equals(text.trim())
                || text.length() > 256) {
            throw rejected(400, "INVALID_GOVERNANCE_CONTEXT",
                    "governanceContext." + name + " is invalid");
        }
        return text;
    }

    private static long cursor(Map<String, Object> payload) {
        Object raw = payload.get("cursor");
        if (raw == null) return 0L;
        if (!(raw instanceof Map<?, ?> map)) throw rejected(400, "INVALID_CURSOR",
                "cursor must be an object");
        return number(map.containsKey("sequence") ? map.get("sequence") : 0, "cursor sequence");
    }

    private static String id(Map<String, Object> payload, String name) {
        return idValue(payload.get(name), name);
    }

    private static StableId optionalId(Object value, String name) {
        return value == null ? null : new StableId(idValue(value, name));
    }

    private static String idValue(Object value, String name) {
        if (!(value instanceof String text) || !text.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
            throw rejected(400, "INVALID_" + name.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(),
                    name + " is invalid");
        }
        return text;
    }

    private static String optionalText(Map<String, Object> payload, String name) {
        Object value = payload.get(name);
        return value instanceof String text ? text : "";
    }

    private static long number(Object value, String name) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                || number.doubleValue() < 0 || number.doubleValue() != Math.rint(number.doubleValue())) {
            throw rejected(400, "INVALID_" + name.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(),
                    name + " is invalid");
        }
        return number.longValue();
    }

    private static String semanticDigest(Map<String, Object> payload) {
        Map<String, Object> semantic = new LinkedHashMap<>(payload);
        semantic.remove("requestId");
        semantic.remove("traceId");
        return digest(canonical(semantic));
    }

    private static String digest(Object value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(JSON.toJson(canonical(value)).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("sha256:");
            for (byte item : hash) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static Map<String, Object> result(String organizationId, String executorId,
                                              String runId, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("organizationId", organizationId);
        result.put("executorId", executorId);
        result.put("runId", runId);
        result.put("status", status);
        result.put("summary", "deterministic local adapter conformance result");
        List<Map<String, Object>> artifacts = new ArrayList<>();
        List<Map<String, Object>> evidence = new ArrayList<>();
        if ("SUCCEEDED".equals(status)) {
            String value = digest(organizationId + "|" + runId + "|artifact");
            Map<String, Object> artifact = new LinkedHashMap<>();
            artifact.put("artifactId", "artifact-" + value.substring(7));
            artifact.put("mediaType", "text/plain");
            artifact.put("locationRef", "adapter-conformance://" + runId);
            artifact.put("contentDigest", value);
            artifact.put("size", 0L);
            artifacts.add(artifact);
            String evidenceDigest = digest(organizationId + "|" + runId + "|evidence");
            Map<String, Object> evidenceRef = new LinkedHashMap<>();
            evidenceRef.put("evidenceId", "evidence-" + evidenceDigest.substring(7));
            evidenceRef.put("kind", "ADAPTER_CONFORMANCE");
            evidenceRef.put("digest", evidenceDigest);
            evidence.add(evidenceRef);
        }
        result.put("artifacts", artifacts);
        result.put("evidence", evidence);
        return result;
    }

    private static Map<String, Object> response(String status, String organizationId,
                                                String executorId, String runId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("organizationId", organizationId);
        result.put("executorId", executorId);
        result.put("runId", runId);
        return result;
    }

    private static Object canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key) sorted.put(key, canonical(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) return list.stream()
                .map(LocalAdapterV1OperationService::canonical).toList();
        return value;
    }

    private static Map<String, Object> copy(Map<String, Object> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : value.entrySet()) {
            Object item = entry.getValue();
            if (item instanceof Map<?, ?> map) result.put(entry.getKey(), copy(stringMap(map)));
            else if (item instanceof List<?> list) {
                List<Object> nested = new ArrayList<>();
                for (Object child : list) nested.add(child instanceof Map<?, ?> mapChild
                        ? copy(stringMap(mapChild)) : child);
                result.put(entry.getKey(), List.copyOf(nested));
            } else result.put(entry.getKey(), item);
        }
        return result;
    }

    private static Map<String, Object> stringMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() instanceof String key) result.put(key, entry.getValue());
        }
        return result;
    }

    private static Rejected translate(AdapterOperationLedgerRepository.Rejected failure) {
        return rejected(failure.status(), failure.code(), failure.getMessage());
    }

    private static Rejected rejected(int status, String code, String message) {
        return new Rejected(status, code, message);
    }

    public static final class Rejected extends RuntimeException {
        private final int status;
        private final String code;

        private Rejected(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }
}
