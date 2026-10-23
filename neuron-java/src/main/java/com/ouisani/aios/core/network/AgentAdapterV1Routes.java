package com.ouisani.aios.core.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.application.ExecutorHealthService;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import com.ouisani.aios.core.controlplane.integration.LocalAdapterV1OperationService;
import com.ouisani.aios.core.controlplane.integration.LangGraphToolActionOperationService;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Type;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Real Neuron attachment point for the public Agent Adapter Protocol v1.
 *
 * <p>The route is deliberately separate from the resource REST routes: SDK
 * workers speak the same versioned envelope, while the route delegates
 * registration and health to the running control-plane composition.  The
 * operation state is a durable protocol ledger.  It remains deliberately
 * separate from canonical Mission/Run facts until a caller supplies and the
 * repository verifies an existing Run context; unlinked SDK conformance rows
 * are never promoted to user-visible Runs.  It never executes a Tool, LLM or
 * remote call.</p>
 */
public final class AgentAdapterV1Routes {

    private static final Logger LOG = LoggerFactory.getLogger(AgentAdapterV1Routes.class);
    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() { }.getType();
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String V1 = "1.0";
    private static final String ID_REGEX = "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}";
    private static final Set<String> OPERATIONS = Set.of(
            "describe", "register", "health", "start", "events", "cancel", "result", "action");

    private final ControlPlaneGatewayComposition composition;
    private final LocalAdapterV1OperationService operations;
    private final LangGraphToolActionOperationService actions;
    private final Clock clock;

    private AgentAdapterV1Routes(ControlPlaneGatewayComposition composition, Clock clock) {
        this.composition = Objects.requireNonNull(composition,
                "control-plane composition must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.operations = new LocalAdapterV1OperationService(composition, clock);
        this.actions = new LangGraphToolActionOperationService(composition, clock);
    }

    /**
     * Mounts the route only when the caller explicitly owns a composition.
     * SyscallServer uses this method for LOCAL/TEST profiles after adapter
     * composition has been fixed; no global adapter registry is consulted.
     */
    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        attachTo(app, composition, Clock.systemUTC());
    }

    static void attachTo(Javalin app, ControlPlaneGatewayComposition composition, Clock clock) {
        Objects.requireNonNull(app, "Javalin app must not be null");
        AgentAdapterV1Routes routes = new AgentAdapterV1Routes(composition, clock);
        app.post("/api/v1/adapter/{operation}", routes::handle);
        // Diagnostic data is intentionally outside the operation envelope and
        // is local-only; it contains no credentials or request bodies.
        app.get("/api/v1/adapter/__metrics", routes::metrics);
    }

    private void handle(Context context) {
        String operation = context.pathParam("operation");
        if (!OPERATIONS.contains(operation)) {
            sendError(context, 404, "UNKNOWN_OPERATION", safeTrace(context),
                    "adapter operation is not supported", false);
            return;
        }
        if (!AuthManager.instance().verifyContext(context)) {
            sendError(context, 401, "SESSION_INVALID", safeTrace(context),
                    "会话失效", false);
            return;
        }

        String requestId = safeRequestId(context);
        String traceId = safeTrace(context);
        try {
            WireRequest request = readRequest(context, operation);
            requestId = request.requestId();
            traceId = request.traceId();
            Map<String, Object> payload = new LinkedHashMap<>(dispatch(operation, request.payload(),
                    context.header("Idempotency-Key")));
            payload.put("requestId", requestId);
            payload.put("traceId", traceId);
            if (!"start".equals(operation) && !"cancel".equals(operation)
                    && !"action".equals(operation)) {
                operations.recordExchange(operation, request.payload(), payload);
            }
            send(context, 200, operation + ".response", payload);
        } catch (BoundaryRejected rejected) {
            sendError(context, rejected.status(), rejected.code(), traceId,
                    rejected.getMessage(), rejected.retryable());
        } catch (LocalAdapterV1OperationService.Rejected rejected) {
            sendError(context, rejected.status(), rejected.code(), traceId,
                    rejected.getMessage(), rejected.status() >= 500);
        } catch (IllegalArgumentException | JsonParseException invalid) {
            sendError(context, 400, "INVALID_REQUEST", traceId,
                    "adapter request is invalid", false);
        } catch (RuntimeException failure) {
            // Do not expose implementation class names, stack traces, request
            // bodies or credentials at a public boundary.
            LOG.warn("[AdapterV1] operation failed operation={} requestId={} reasonCode={} "
                            + "failureType={} reason={}", operation, requestId,
                    "ADAPTER_OPERATION_FAILED", failure.getClass().getSimpleName(),
                    safeFailureReason(failure));
            sendError(context, 500, "ADAPTER_OPERATION_FAILED", traceId,
                    "adapter operation failed", true);
        }
    }

    private void metrics(Context context) {
        if (!AuthManager.instance().verifyContext(context)) {
            sendError(context, 401, "SESSION_INVALID", safeTrace(context),
                    "会话失效", false);
            return;
        }
        context.status(200);
        context.contentType("application/json");
        context.result(JSON.toJson(operations.metrics()));
    }

    private Map<String, Object> dispatch(String operation, Map<String, Object> payload,
                                         String idempotencyKey) {
        return switch (operation) {
            case "describe" -> describe(payload);
            case "register" -> register(payload, idempotencyKey);
            case "health" -> health(payload);
            case "start" -> start(payload);
            case "events" -> operations.events(payload);
            case "cancel" -> operations.cancel(payload);
            case "result" -> operations.result(payload);
            case "action" -> actions.execute(payload);
            default -> throw new BoundaryRejected(404, "UNKNOWN_OPERATION",
                    "adapter operation is not supported", false);
        };
    }

    private Map<String, Object> describe(Map<String, Object> payload) {
        Descriptor descriptor = descriptor(payload);
        Map<String, Object> response = deepCopy(descriptor.wire());
        response.put("accepted", true);
        response.put("protocolStatus", "SUPPORTED");
        return response;
    }

    private Map<String, Object> register(Map<String, Object> payload, String idempotencyKey) {
        Descriptor descriptor = descriptor(payload);
        String registrationKey = idempotencyKey == null || idempotencyKey.isBlank()
                ? "sdk-register-" + descriptor.executorId().value() : idempotencyKey.trim();
        if (!registrationKey.matches(ID_REGEX)) {
            throw new BoundaryRejected(400, "INVALID_IDEMPOTENCY_KEY",
                    "registration idempotency key is invalid", false);
        }
        ExecutorRegistry.RegistrationResult result = composition.executorRegistry().register(
                new ExecutorRegistry.RegistrationRequest(
                        descriptor.executorId(), descriptor.adapterType(), descriptor.protocolVersion(),
                        descriptor.governanceLevel(), descriptor.capabilities(), registrationKey));
        if (!result.accepted()) {
            String code = result.error() == null ? "EXECUTOR_REGISTRATION_REJECTED"
                    : result.error().code();
            String message = result.error() == null ? "executor registration was rejected"
                    : result.error().message();
            throw new BoundaryRejected(statusFor(code), code, message, false);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("executorId", descriptor.executorId().value());
        response.put("adapterType", descriptor.adapterType());
        response.put("protocolVersion", descriptor.protocolVersion().toString());
        response.put("status", result.snapshot().registration().status().name());
        response.put("registration", result.outcome().name());
        response.put("governanceLevel", descriptor.governanceLevel().name());
        return response;
    }

    private Map<String, Object> health(Map<String, Object> payload) {
        String executorId = requiredId(payload, "executorId");
        ExecutorStatus status = parseHealthStatus(requiredText(payload, "state"));
        Instant observedAt = parseInstant(payload, "observedAt");
        double load = number(payload.get("load"), "load");
        if (!Double.isFinite(load) || load < 0 || load > 1) {
            throw new BoundaryRejected(400, "INVALID_HEALTH", "health load is invalid", false);
        }
        String reasonCode = optionalCode(payload, "reasonCode");
        long monotonic = Math.max(0L, observedAt.toEpochMilli());
        ExecutorHealthService.HeartbeatResult result = composition.executorHealth().heartbeat(
                new ExecutorHealthService.HeartbeatRequest(new StableId(executorId), monotonic,
                        observedAt, "sdk-" + executorId, status, reasonCode));
        if (!result.accepted() && result.outcome() != ExecutorHealthService.Outcome.STALE) {
            String code = result.reasonCode().isBlank() ? "HEALTH_REJECTED" : result.reasonCode();
            throw new BoundaryRejected(statusFor(code), code,
                    "executor health update was rejected", false);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("executorId", executorId);
        response.put("state", status.name());
        response.put("load", load);
        response.put("observedAt", observedAt.toString());
        response.put("status", result.outcome() == ExecutorHealthService.Outcome.STALE
                ? "STALE" : "ACCEPTED");
        return response;
    }

    private Map<String, Object> start(Map<String, Object> payload) {
        validateStart(payload);
        return operations.start(payload);
    }

    private Descriptor descriptor(Map<String, Object> payload) {
        StableId executorId = new StableId(requiredId(payload, "executorId"));
        String adapterType = requiredText(payload, "adapterType");
        SchemaVersion protocolVersion = parseSchema(payload, "protocolVersion");
        if (protocolVersion.major() != 1) {
            throw new BoundaryRejected(422, "UNSUPPORTED_SCHEMA_VERSION",
                    "only Agent Adapter v1 is supported", false);
        }
        Map<String, Object> governance = object(payload, "governance");
        GovernanceLevel declared = GovernanceLevel.fromValue(requiredText(governance, "declaredLevel"));
        validateGovernanceEvidence(declared, governance);
        List<CapabilityDescriptor> capabilities = new ArrayList<>();
        for (Map<String, Object> capability : objectList(payload, "capabilities")) {
            String capabilityId = requiredId(capability, "capabilityId");
            String name = optionalText(capability, "name");
            if (name == null) name = capabilityId;
            SchemaVersion version = parseSchema(capability, "schemaVersion");
            Set<String> capabilityOperations = new LinkedHashSet<>();
            for (Object item : list(capability, "operations")) {
                if (!(item instanceof String value) || value.isBlank() || !value.equals(value.trim())) {
                    throw new BoundaryRejected(400, "INVALID_CAPABILITY", "capability operation is invalid", false);
                }
                capabilityOperations.add(value);
            }
            if (capabilityOperations.isEmpty()) {
                throw new BoundaryRejected(400, "INVALID_CAPABILITY", "capability operations are required", false);
            }
            String minimumValue = optionalText(capability, "minimumGovernance");
            GovernanceLevel minimum = minimumValue == null
                    ? declared : GovernanceLevel.fromValue(minimumValue);
            capabilities.add(new CapabilityDescriptor(new StableId(capabilityId), name, version,
                    capabilityOperations, minimum));
        }
        if (capabilities.isEmpty()) {
            throw new BoundaryRejected(400, "INVALID_CAPABILITY", "at least one capability is required", false);
        }
        object(payload, "limits");
        // Python SDK v1 intentionally omits the optional operation-semantics
        // map; Java SDK v1 includes it.  The wire contract treats it as an
        // optional capability description and does not reject the otherwise
        // equivalent descriptor.
        if (payload.containsKey("semantics") && payload.get("semantics") != null) {
            object(payload, "semantics");
        }
        return new Descriptor(executorId, adapterType, protocolVersion, capabilities, declared,
                deepCopy(payload));
    }

    private static void validateGovernanceEvidence(GovernanceLevel level,
                                                   Map<String, Object> governance) {
        String verificationStatus = optionalText(governance, "verificationStatus");
        if (verificationStatus == null) verificationStatus = "UNVERIFIED";
        verificationStatus = verificationStatus.toUpperCase(Locale.ROOT);
        if (!Set.of("VERIFIED", "UNVERIFIED", "REJECTED").contains(verificationStatus)) {
            throw new BoundaryRejected(400, "INVALID_GOVERNANCE", "verification status is invalid", false);
        }
        if (level.ordinal() >= GovernanceLevel.GOVERNED.ordinal()
                && !"VERIFIED".equals(verificationStatus)) {
            throw new BoundaryRejected(422, "GOVERNANCE_NOT_PROVEN",
                    "GOVERNED or RECOVERABLE requires verification evidence", false);
        }
        if ("VERIFIED".equals(verificationStatus)
                && optionalText(governance, "verificationMethod") == null) {
            throw new BoundaryRejected(422, "GOVERNANCE_EVIDENCE_MISSING",
                    "verified governance requires a verification method", false);
        }
    }

    private void validateStart(Map<String, Object> payload) {
        String organizationId = requiredId(payload, "organizationId");
        String runId = requiredId(payload, "runId");
        String executorId = requiredId(payload, "executorId");
        requiredId(payload, "idempotencyKey");
        requiredId(payload, "nodeId");
        String profileId = requiredId(payload, "agentProfileId");
        requiredId(payload, "agentInstanceId");
        parseInstant(payload, "requestedAt");

        Map<String, Object> assignment = object(payload, "assignment");
        String assignmentExecutor = requiredId(assignment, "executorId");
        if (!executorId.equals(assignmentExecutor)
                || !profileId.equals(requiredId(assignment, "agentProfileId"))) {
            throw new BoundaryRejected(422, "ASSIGNMENT_SCOPE_MISMATCH",
                    "assignment identity does not match start scope", false);
        }
        requiredId(assignment, "assignmentId");
        requiredId(assignment, "roleId");
        if (assignment.containsKey("organizationId")
                && !organizationId.equals(requiredId(assignment, "organizationId"))) {
            throw new BoundaryRejected(422, "ASSIGNMENT_SCOPE_MISMATCH",
                    "assignment organization does not match start scope", false);
        }
        if (assignment.containsKey("priority")) nonNegativeNumber(assignment.get("priority"), "priority");
        Instant validFrom = optionalInstant(assignment, "validFrom");
        Instant validUntil = optionalInstant(assignment, "validUntil");
        if ((validFrom == null) != (validUntil == null)
                || validFrom != null && !validUntil.isAfter(validFrom)) {
            throw new BoundaryRejected(422, "INVALID_ASSIGNMENT", "assignment validity is invalid", false);
        }

        Map<String, Object> lease = object(payload, "lease");
        requiredId(lease, "leaseId");
        if (!runId.equals(requiredId(lease, "runId"))) {
            throw new BoundaryRejected(422, "LEASE_SCOPE_MISMATCH",
                    "lease run does not match start scope", false);
        }
        if (lease.containsKey("assignmentId")
                && !requiredId(assignment, "assignmentId").equals(requiredId(lease, "assignmentId"))) {
            throw new BoundaryRejected(422, "LEASE_SCOPE_MISMATCH",
                    "lease assignment does not match start scope", false);
        }
        if (lease.containsKey("organizationId")
                && !organizationId.equals(requiredId(lease, "organizationId"))) {
            throw new BoundaryRejected(422, "LEASE_SCOPE_MISMATCH",
                    "lease organization does not match start scope", false);
        }
        if (!"ACTIVE".equals(requiredText(lease, "status"))) {
            throw new BoundaryRejected(422, "LEASE_NOT_ACTIVE", "lease is not active", false);
        }
        Instant issuedAt = parseInstant(lease, "issuedAt");
        Instant expiresAt = parseInstant(lease, "expiresAt");
        if (!expiresAt.isAfter(issuedAt) || !clock.instant().isBefore(expiresAt)
                || clock.instant().isBefore(issuedAt)) {
            throw new BoundaryRejected(422, "LEASE_EXPIRED", "lease is not valid at the operation boundary", false);
        }

        Map<String, Object> budget = object(payload, "budget");
        positiveNumber(budget, "maxDurationMillis");
        positiveNumber(budget, "maxActions");
        positiveNumber(budget, "maxOutputBytes");
        Map<String, Object> resource = object(payload, "resourceScope");
        requiredId(resource, "resourceSpaceId");
        requiredId(resource, "policySetId");
        positiveNumber(resource, "policyVersion");
        for (Object permission : list(resource, "permissions")) {
            if (!(permission instanceof String value) || value.isBlank() || !value.equals(value.trim())) {
                throw new BoundaryRejected(400, "INVALID_RESOURCE_SCOPE", "resource permission is invalid", false);
            }
        }
        if (payload.containsKey("governanceContext") && payload.get("governanceContext") != null) {
            Map<String, Object> governance = object(payload, "governanceContext");
            if (!"1.0".equals(requiredText(governance, "schemaVersion"))) {
                throw new BoundaryRejected(422, "UNSUPPORTED_GOVERNANCE_CONTEXT_VERSION",
                        "governance context schema version is not supported", false);
            }
            requiredId(governance, "actionId");
            String actionDigest = requiredText(governance, "actionDigest");
            if (!actionDigest.matches("sha256:[0-9a-fA-F]{16,128}")) {
                throw new BoundaryRejected(400, "INVALID_GOVERNANCE_CONTEXT",
                        "governance context action digest is invalid", false);
            }
            requiredId(governance, "delegationId");
            requiredId(governance, "policyDecisionId");
            requiredId(governance, "approvalId");
        }
        if (payload.containsKey("inputs") && !(payload.get("inputs") instanceof Map<?, ?>)) {
            throw new BoundaryRejected(400, "INVALID_INPUTS", "inputs must be an object", false);
        }
    }

    private WireRequest readRequest(Context context, String operation) {
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(context.body() == null ? "" : context.body());
            if (!parsed.isJsonObject()) throw new BoundaryRejected(400, "INVALID_ENVELOPE",
                    "request envelope must be an object", false);
            root = parsed.getAsJsonObject();
        } catch (JsonParseException invalid) {
            throw new BoundaryRejected(400, "INVALID_ENVELOPE", "request envelope is invalid", false);
        }
        String version = requiredJsonText(root, "schemaVersion");
        if (!version.startsWith("1.")) {
            throw new BoundaryRejected(422, "UNSUPPORTED_SCHEMA_VERSION",
                    "only Agent Adapter v1 is supported", false);
        }
        String messageType = requiredJsonText(root, "messageType");
        if (!(operation + ".request").equals(messageType)) {
            throw new BoundaryRejected(400, "MESSAGE_TYPE_MISMATCH",
                    "message type does not match operation", false);
        }
        JsonElement rawPayload = root.get("payload");
        if (rawPayload == null || !rawPayload.isJsonObject()) {
            throw new BoundaryRejected(400, "INVALID_PAYLOAD", "payload must be an object", false);
        }
        Map<String, Object> payload = JSON.fromJson(rawPayload, MAP_TYPE);
        String requestId = requiredId(payload, "requestId");
        String traceId = requiredId(payload, "traceId");
        if (!requestId.equals(requiredHeaderId(context, "X-Request-Id"))
                || !traceId.equals(requiredHeaderId(context, "X-Trace-Id"))) {
            throw new BoundaryRejected(400, "CORRELATION_MISMATCH",
                    "request and trace identifiers must match headers", false);
        }
        return new WireRequest(requestId, traceId, payload);
    }

    private static ExecutorStatus parseHealthStatus(String value) {
        String normalized = value.toUpperCase(Locale.ROOT);
        if ("STARTING".equals(normalized) || "DISABLED".equals(normalized)
                || "REGISTERING".equals(normalized)) {
            throw new BoundaryRejected(422, "INVALID_HEALTH", "health state is not reportable", false);
        }
        try {
            return ExecutorStatus.fromValue(normalized);
        } catch (IllegalArgumentException error) {
            throw new BoundaryRejected(400, "INVALID_HEALTH", "health state is invalid", false);
        }
    }

    private static String requiredJsonText(JsonObject object, String field) {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new BoundaryRejected(400, "INVALID_ENVELOPE", "envelope field is invalid", false);
        }
        String text = value.getAsString();
        if (text.isBlank() || !text.equals(text.trim())) {
            throw new BoundaryRejected(400, "INVALID_ENVELOPE", "envelope field is invalid", false);
        }
        return text;
    }

    private static String requiredHeaderId(Context context, String header) {
        String value = context.header(header);
        if (value == null || !value.matches(ID_REGEX)) {
            throw new BoundaryRejected(400, "INVALID_CORRELATION", "correlation header is invalid", false);
        }
        return value;
    }

    private static String safeRequestId(Context context) {
        String value = context.header("X-Request-Id");
        return value != null && value.matches(ID_REGEX) ? value : "request-error";
    }

    private static String safeTrace(Context context) {
        String value = context.header("X-Trace-Id");
        return value != null && value.matches(ID_REGEX) ? value : "trace-error";
    }

    private static String safeFailureReason(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return "<no-message>";
        String redacted = message.replaceAll("(?i)bearer\\s+[^\\s,;]+", "bearer <redacted>")
                .replaceAll("(?i)(secret|token|password|api[_-]?key)\\s*[=:]\\s*[^\\s,;]+",
                        "$1=<redacted>");
        return redacted.length() > 240 ? redacted.substring(0, 240) : redacted;
    }

    private static String requiredId(Map<String, Object> object, String field) {
        Object value = object.get(field);
        if (!(value instanceof String text) || !text.matches(ID_REGEX)) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field),
                    field + " is invalid", false);
        }
        return text;
    }

    private static String requiredText(Map<String, Object> object, String field) {
        Object value = object.get(field);
        if (!(value instanceof String text) || text.isBlank() || !text.equals(text.trim())) {
            throw new BoundaryRejected(400, "INVALID_REQUEST", "request field is invalid", false);
        }
        return text;
    }

    private static String optionalText(Map<String, Object> object, String field) {
        Object value = object.get(field);
        if (value == null) return null;
        if (!(value instanceof String text) || text.isBlank() || !text.equals(text.trim())) {
            throw new BoundaryRejected(400, "INVALID_REQUEST", "request field is invalid", false);
        }
        return text;
    }

    private static String optionalCode(Map<String, Object> object, String field) {
        String value = optionalText(object, field);
        if (value == null) return null;
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new BoundaryRejected(400, "INVALID_REQUEST", "reason code is invalid", false);
        }
        return value;
    }

    private static SchemaVersion parseSchema(Map<String, Object> object, String field) {
        try {
            return SchemaVersion.parse(requiredText(object, field));
        } catch (IllegalArgumentException invalid) {
            throw new BoundaryRejected(422, "INVALID_SCHEMA_VERSION",
                    "schema version is invalid", false);
        }
    }

    private static Instant parseInstant(Map<String, Object> object, String field) {
        String value = requiredText(object, field);
        try {
            Instant result = Instant.parse(value);
            if (result.toEpochMilli() < 0) throw new DateTimeParseException("negative", value, 0);
            return result;
        } catch (DateTimeParseException invalid) {
            throw new BoundaryRejected(400, "INVALID_TIMESTAMP", "timestamp is invalid", false);
        }
    }

    private static Instant optionalInstant(Map<String, Object> object, String field) {
        if (!object.containsKey(field) || object.get(field) == null) return null;
        return parseInstant(object, field);
    }

    private static Map<String, Object> object(Map<String, Object> parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Map<?, ?> raw)) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field),
                    field + " must be an object", false);
        }
        return stringMap(raw, field);
    }

    private static List<Map<String, Object>> objectList(Map<String, Object> parent, String field) {
        List<Object> values = list(parent, field);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> raw)) {
                throw new BoundaryRejected(400, "INVALID_CAPABILITY", "capability must be an object", false);
            }
            result.add(stringMap(raw, field));
        }
        return result;
    }

    private static List<Object> list(Map<String, Object> parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof List<?> raw)) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field),
                    field + " must be an array", false);
        }
        return new ArrayList<>(raw);
    }

    private static Map<String, Object> stringMap(Map<?, ?> raw, String field) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new BoundaryRejected(400, "INVALID_REQUEST", field + " has an invalid key", false);
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static double number(Object value, String field) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field), field + " is invalid", false);
        }
        return number.doubleValue();
    }

    private static void positiveNumber(Map<String, Object> object, String field) {
        double value = number(object.get(field), field);
        if (value < 1 || value != Math.rint(value)) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field), field + " is invalid", false);
        }
    }

    private static void nonNegativeNumber(Object raw, String field) {
        double value = number(raw, field);
        if (value < 0 || value != Math.rint(value)) {
            throw new BoundaryRejected(400, "INVALID_" + codeField(field), field + " is invalid", false);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> map) {
                result.put(entry.getKey(), deepCopy(stringMap(map, entry.getKey())));
            } else if (value instanceof List<?> list) {
                List<Object> copy = new ArrayList<>();
                for (Object item : list) {
                    copy.add(item instanceof Map<?, ?> map
                            ? deepCopy(stringMap(map, entry.getKey())) : item);
                }
                result.put(entry.getKey(), copy);
            } else {
                result.put(entry.getKey(), value);
            }
        }
        return result;
    }

    private static String codeField(String field) {
        return field.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT);
    }

    private static int statusFor(String code) {
        if (code == null) return 422;
        if (code.contains("NOT_FOUND")) return 404;
        if (code.contains("CONFLICT") || code.contains("ALREADY")) return 409;
        if (code.contains("NOT_AVAILABLE")) return 503;
        return 422;
    }

    private static void send(Context context, int status, String messageType,
                             Map<String, Object> payload) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("schemaVersion", V1);
        response.put("messageType", messageType);
        response.put("payload", payload);
        context.status(status);
        context.contentType("application/json");
        context.result(JSON.toJson(response));
    }

    private static void sendError(Context context, int status, String code, String traceId,
                                  String message, boolean retryable) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code == null ? "ADAPTER_ERROR" : code);
        error.put("message", message == null ? "adapter request failed" : message);
        error.put("retryable", retryable);
        error.put("traceId", traceId == null ? "trace-error" : traceId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", safeRequestId(context));
        payload.put("traceId", traceId == null ? "trace-error" : traceId);
        payload.put("error", error);
        send(context, status, "error", payload);
    }

    private record WireRequest(String requestId, String traceId, Map<String, Object> payload) {
    }

    private record Descriptor(StableId executorId, String adapterType,
                              SchemaVersion protocolVersion,
                              List<CapabilityDescriptor> capabilities,
                              GovernanceLevel governanceLevel,
                              Map<String, Object> wire) {
    }

    private static final class BoundaryRejected extends RuntimeException {
        private final int status;
        private final String code;
        private final boolean retryable;

        private BoundaryRejected(int status, String code, String message, boolean retryable) {
            super(message);
            this.status = status;
            this.code = code;
            this.retryable = retryable;
        }

        private int status() {
            return status;
        }

        private String code() {
            return code;
        }

        private boolean retryable() {
            return retryable;
        }
    }
}
