package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Transport adapter for an external Agent that implements the Preview HTTP
 * contract.  The adapter owns no provider-specific logic: identity, lease,
 * schema and event ordering are checked here before anything is exposed to
 * the control plane.
 *
 * <p>External actions cannot be intercepted by this class.  Consequently the
 * highest honest governance level is {@link GovernanceLevel#MANAGED}; callers
 * cannot construct a GOVERNED or RECOVERABLE instance.  Credentials are
 * resolved from a {@link SecretRef} only when a request is sent and are never
 * placed in a URL, event, result or error.</p>
 */
public final class HttpAgentAdapter implements AgentAdapter, AutoCloseable {

    public static final String ADAPTER_TYPE = "http-agent";
    private static final Gson JSON = new Gson();
    private static final int MAX_TEXT_LENGTH = 2_000;
    private static final int MAX_DETAIL_LENGTH = 512;

    private final StableId executorId;
    private final StableId nodeId;
    private final URI endpoint;
    private final SecretRef secretRef;
    private final SecretResolver secretResolver;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final Duration taskTimeout;
    private final int maxRetries;
    private final AdapterLimits limits;
    private final List<CapabilityDescriptor> capabilities;
    private final Map<StableId, CapabilityDescriptor> capabilitiesById;
    private final AdapterDescription description;
    private final ConcurrentHashMap<StableId, RunContext> runs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<StableId, StartRecord> starts = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<AdapterEvent> eventStream = new CopyOnWriteArrayList<>();
    private final AtomicLong localCursor = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    public HttpAgentAdapter(
            StableId executorId,
            StableId nodeId,
            URI endpoint,
            SecretRef secretRef,
            SecretResolver secretResolver,
            List<CapabilityDescriptor> capabilities,
            GovernanceLevel governanceLevel,
            AdapterLimits limits,
            Duration connectTimeout,
            Duration requestTimeout,
            Duration taskTimeout,
            int maxRetries) {
        this.executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        this.nodeId = Objects.requireNonNull(nodeId, "node id must not be null");
        this.endpoint = validateEndpoint(endpoint);
        this.secretRef = Objects.requireNonNull(secretRef, "secret ref must not be null");
        this.secretResolver = Objects.requireNonNull(secretResolver,
                "secret resolver must not be null");
        this.requestTimeout = positive(requestTimeout, "request timeout");
        this.taskTimeout = positive(taskTimeout, "task timeout");
        Duration connect = positive(connectTimeout, "connect timeout");
        if (maxRetries < 0 || maxRetries > 3) {
            throw new IllegalArgumentException("max retries must be between 0 and 3");
        }
        this.maxRetries = maxRetries;
        this.limits = Objects.requireNonNull(limits, "adapter limits must not be null");
        this.capabilities = immutableCapabilities(capabilities);
        this.capabilitiesById = indexCapabilities(this.capabilities);
        GovernanceLevel level = Objects.requireNonNull(governanceLevel,
                "governance level must not be null");
        if (level.atLeast(GovernanceLevel.GOVERNED)) {
            throw new IllegalArgumentException(
                    "HTTP Agent actions are not intercepted; level cannot exceed MANAGED");
        }
        this.description = new AdapterDescription(executorId, ADAPTER_TYPE, PREVIEW_VERSION,
                this.capabilities, Set.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL),
                this.limits, level);
        this.client = HttpClient.newBuilder()
                .connectTimeout(connect)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public AdapterDescription describe() {
        return description;
    }

    @Override
    public AdapterHealth health(Instant observedAt) {
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        if (closed.get()) return new AdapterHealth(HealthState.OFFLINE, 0, observedAt, "closed");
        try {
            WireResponse response = send("GET", endpoint("health"), "", null, false);
            if (!isSuccess(response.status())) {
                return new AdapterHealth(healthState(response.status()), 0, observedAt,
                        statusCode(response.status()));
            }
            JsonObject root = object(response.body());
            validateOptionalSchema(root);
            validateOptionalIdentity(root, "executorId", executorId);
            HealthState state = enumValue(root, "state", HealthState.class, HealthState.AVAILABLE);
            double load = number(root, "load", 0d);
            String message = safeText(string(root, "message", ""));
            return new AdapterHealth(state, Math.max(0d, Math.min(1d, load)), observedAt, message);
        } catch (WireFailure failure) {
            return new AdapterHealth(failure.retryable() ? HealthState.DEGRADED : HealthState.OFFLINE,
                    0, observedAt, failure.code());
        } catch (RuntimeException failure) {
            return new AdapterHealth(HealthState.DEGRADED, 0, observedAt, "invalid_health_response");
        }
    }

    @Override
    public synchronized StartResult start(StartRequest request) {
        Objects.requireNonNull(request, "start request must not be null");
        if (closed.get()) return rejectedStart(request.runId(), "adapter_closed", false);
        StartResult validation = validateStart(request);
        if (validation != null) return validation;

        StartRecord previous = starts.get(request.idempotencyKey());
        if (previous != null) {
            if (previous.runId().equals(request.runId()) && previous.request().equals(request)) {
                return previous.result();
            }
            return new StartResult(OperationStatus.CONFLICT, request.runId(),
                    AdapterRunState.REJECTED, error("start_idempotency_conflict",
                    "start idempotency key belongs to another request", false));
        }
        long active = runs.values().stream()
                .filter(run -> !run.state().terminal()).count();
        if (active >= limits.maxConcurrentRuns()) {
            return rejectedStart(request.runId(), "adapter_capacity_exceeded", true);
        }

        Instant deadline = Instant.now().plusMillis(Math.min(
                request.budget().maxDurationMillis(), taskTimeout.toMillis()));
        try {
            WireResponse response = send("POST", endpoint("runs"), startBody(request, nodeId), null, true,
                    request.idempotencyKey());
            StartResult result = parseStartResponse(response, request);
            starts.put(request.idempotencyKey(), new StartRecord(request.runId(), request, result));
            if (result.accepted()) {
                runs.put(request.runId(), new RunContext(request, deadline, result.state()));
            }
            return result;
        } catch (WireFailure failure) {
            StartResult result = rejectedStart(request.runId(), failure.code(), failure.retryable());
            starts.put(request.idempotencyKey(), new StartRecord(request.runId(), request, result));
            return result;
        } catch (RuntimeException failure) {
            StartResult result = rejectedStart(request.runId(), "invalid_start_response", false);
            starts.put(request.idempotencyKey(), new StartRecord(request.runId(), request, result));
            return result;
        }
    }

    @Override
    public List<AdapterEvent> events(EventCursor cursor) {
        EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
        return eventStream.stream()
                .filter(event -> event.cursor().sequence() > effective.sequence())
                .sorted(Comparator.comparingLong(event -> event.cursor().sequence()))
                .limit(limits.maxEventBatch())
                .toList();
    }

    @Override
    public List<AdapterEvent> events(StableId runId, EventCursor cursor) {
        Objects.requireNonNull(runId, "event run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) return List.of();
        if (context.result() == null && !context.state().terminal()
                && Instant.now().isAfter(context.deadline())) {
            return List.of(fail(context, "task_timeout", "remote task exceeded its timeout", true));
        }
        try {
            WireResponse response = send("GET", endpoint("runs/" + path(runId) + "/events"), "",
                    context, false, null);
            if (!isSuccess(response.status())) {
                return List.of(fail(context, statusError(response.status()),
                        "remote event request failed", retryableStatus(response.status())));
            }
            JsonArray array = eventsArray(response.body());
            if (array.size() > limits.maxEventBatch()) {
                return List.of(fail(context, "event_batch_too_large",
                        "remote event batch exceeds the adapter limit", false));
            }
            List<AdapterEvent> accepted = new ArrayList<>();
            for (JsonElement element : array) {
                AdapterEvent event = acceptEvent(context, element.getAsJsonObject());
                if (event != null) accepted.add(event);
            }
            EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
            return accepted.stream()
                    .filter(event -> event.cursor().sequence() > effective.sequence())
                    .limit(limits.maxEventBatch())
                    .toList();
        } catch (WireFailure failure) {
            return List.of(fail(context, failure.code(), "remote event request failed",
                    failure.retryable()));
        } catch (RuntimeException failure) {
            return List.of(fail(context, protocolCode(failure),
                    "remote event response was rejected", false));
        }
    }

    @Override
    public synchronized CancelResult cancel(CancelRequest request) {
        Objects.requireNonNull(request, "cancel request must not be null");
        RunContext context = runs.get(request.runId());
        if (context == null) {
            return new CancelResult(OperationStatus.NOT_FOUND, request.runId(), false,
                    error("run_not_found", "run is not known to this adapter", false));
        }
        OperationStatus prior = context.cancelKeys().get(request.idempotencyKey());
        if (prior != null) {
            return new CancelResult(OperationStatus.ALREADY_DONE, request.runId(),
                    context.state() == AdapterRunState.CANCELLED, null);
        }
        if (!context.request().lease().isValidAt(Instant.now())) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("lease_expired", "assignment lease is no longer valid", false));
        }
        if (context.state().terminal()) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("run_terminal", "run is already terminal", false));
        }
        context.cancelKeys().put(request.idempotencyKey(), OperationStatus.ACCEPTED);
        try {
            WireResponse response = send("POST",
                    endpoint("runs/" + path(request.runId()) + "/cancel"),
                    cancelBody(request), context, true, request.idempotencyKey());
            if (!isSuccess(response.status())) {
                context.cancelKeys().remove(request.idempotencyKey());
                return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                        error(statusError(response.status()), "remote cancel request failed",
                                retryableStatus(response.status())));
            }
            JsonObject root = object(response.body());
            validateCallbackIdentity(root, context);
            OperationStatus status = enumValue(root, "status", OperationStatus.class,
                    OperationStatus.ACCEPTED);
            boolean confirmed = bool(root, "confirmed", status == OperationStatus.CONFIRMED);
            if (confirmed) context.state = AdapterRunState.CANCELLED;
            else context.state = AdapterRunState.CANCELLING;
            return new CancelResult(status, request.runId(), confirmed,
                    parseError(root, "error", null));
        } catch (WireFailure failure) {
            context.cancelKeys().remove(request.idempotencyKey());
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error(failure.code(), "remote cancel request failed", failure.retryable()));
        } catch (RuntimeException failure) {
            context.cancelKeys().remove(request.idempotencyKey());
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("invalid_cancel_response", "remote cancel response was rejected", false));
        }
    }

    @Override
    public OperationResult checkpoint(CheckpointRequest request) {
        Objects.requireNonNull(request, "checkpoint request must not be null");
        return unsupported(request.runId(), "checkpoint_unsupported");
    }

    @Override
    public OperationResult resume(ResumeRequest request) {
        Objects.requireNonNull(request, "resume request must not be null");
        return unsupported(request.runId(), "resume_unsupported");
    }

    @Override
    public AdapterResult result(StableId runId) {
        Objects.requireNonNull(runId, "run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) {
            return new AdapterResult(runId, ResultStatus.REJECTED, "", List.of(), List.of(),
                    error("run_not_found", "run is not known to this adapter", false));
        }
        AdapterResult cached = context.result();
        if (cached != null) return cached;
        if (Instant.now().isAfter(context.deadline())) {
            fail(context, "task_timeout", "remote task exceeded its timeout", true);
            return context.result();
        }
        try {
            WireResponse response = send("GET",
                    endpoint("runs/" + path(runId) + "/result"), "", context, false, null);
            if (!isSuccess(response.status())) {
                fail(context, statusError(response.status()), "remote result request failed",
                        retryableStatus(response.status()));
                return context.result();
            }
            AdapterResult parsed = parseResult(response.body(), context);
            context.result = parsed;
            context.state = stateForResult(parsed.status());
            return parsed;
        } catch (WireFailure failure) {
            fail(context, failure.code(), "remote result request failed", failure.retryable());
            return context.result();
        } catch (RuntimeException failure) {
            fail(context, protocolCode(failure), "remote result response was rejected", false);
            return context.result();
        }
    }

    @Override
    public void close() {
        closed.set(true);
    }

    private StartResult parseStartResponse(WireResponse response, StartRequest request) {
        if (!isSuccess(response.status())) {
            return rejectedStart(request.runId(), statusError(response.status()),
                    retryableStatus(response.status()));
        }
        JsonObject root = object(response.body());
        validateOptionalSchema(root);
        requireIdentity(root, "executorId", executorId);
        requireIdentity(root, "nodeId", nodeId);
        requireIdentity(root, "leaseId", request.lease().leaseId());
        StableId remoteRun = id(root, "runId", request.runId());
        if (!remoteRun.equals(request.runId())) {
            return rejectedStart(request.runId(), "run_identity_mismatch", false);
        }
        OperationStatus status = enumValue(root, "status", OperationStatus.class,
                OperationStatus.ACCEPTED);
        AdapterRunState state = enumValue(root, "state", AdapterRunState.class,
                status == OperationStatus.REJECTED ? AdapterRunState.REJECTED
                        : AdapterRunState.STARTING);
        StructuredError parsedError = parseError(root, "error", null);
        if ((status == OperationStatus.REJECTED || status == OperationStatus.CONFLICT)
                && parsedError == null) {
            parsedError = error("remote_rejected", "remote start was rejected", false);
        }
        return new StartResult(status, request.runId(), state, parsedError);
    }

    private AdapterEvent acceptEvent(RunContext context, JsonObject root) {
        SchemaVersion schema = SchemaVersion.parse(required(root, "schemaVersion"));
        if (!PREVIEW_VERSION.equals(schema)) {
            throw new ProtocolFailure("schema_version_unsupported");
        }
        StableId eventId = new StableId(required(root, "eventId"));
        requireIdentity(root, "executorId", executorId);
        requireIdentity(root, "runId", context.request().runId());
        requireIdentity(root, "nodeId", nodeId);
        requireIdentity(root, "leaseId", context.request().lease().leaseId());
        if (context.seenEventIds.contains(eventId)) return null;

        ControlPlaneEvent.Type type = ControlPlaneEvent.Type.fromValue(required(root, "type"));
        long sequence = longValue(root, "sequence", -1);
        if (sequence < 1 || sequence <= context.lastRemoteSequence) {
            throw new ProtocolFailure("event_sequence_out_of_order");
        }
        Instant timestamp = instant(root, "timestamp");
        AdapterRunState state = enumValue(root, "state", AdapterRunState.class, null);
        if (state == null) throw new ProtocolFailure("event_state_missing");

        StableId organizationId = context.request().assignment().organizationId();
        StableId agentProfileId = context.request().assignment().agentProfileId();
        StableId agentInstanceId = context.request().agentInstance().agentInstanceId();
        StableId resourceSpaceId = context.request().resourceScope().resourceSpace().resourceSpaceId();
        validateOptionalIdentity(root, "organizationId", organizationId);
        validateOptionalIdentity(root, "agentProfileId", agentProfileId);
        validateOptionalIdentity(root, "agentInstanceId", agentInstanceId);
        validateOptionalIdentity(root, "resourceSpaceId", resourceSpaceId);
        StableId missionId = optionalId(root, "missionId");
        StableId policySetId = optionalId(root, "policySetId");
        EventPayload payload = payload(root, type);
        ActionRequest action = action(root, context);
        EventEnvelope envelope = new EventEnvelope(PREVIEW_VERSION, eventId, type, sequence,
                timestamp, safeText(string(root, "traceId", "")), payload, organizationId,
                executorId, agentProfileId, agentInstanceId, resourceSpaceId, missionId,
                context.request().runId(), null, policySetId);
        AdapterEvent event = new AdapterEvent(
                new EventCursor(localCursor.incrementAndGet(), eventId.value()), envelope,
                state, safeText(string(root, "message", "")), action);
        context.seenEventIds.add(eventId);
        context.lastRemoteSequence = sequence;
        context.state = state;
        context.events.add(event);
        eventStream.add(event);
        return event;
    }

    private AdapterResult parseResult(String body, RunContext context) {
        JsonObject root = object(body);
        validateCallbackIdentity(root, context);
        ResultStatus status = enumValue(root, "status", ResultStatus.class, null);
        if (status == null) throw new ProtocolFailure("result_status_missing");
        List<ArtifactRef> artifacts = parseArtifacts(root.get("artifacts"));
        List<EvidenceRef> evidence = parseEvidence(root.get("evidence"));
        StructuredError failure = parseError(root, "error", null);
        UsageReport usage = parseUsage(root.get("usage"));
        BudgetReport budget = parseBudget(root.get("budget"));
        return new AdapterResult(context.request().runId(), status,
                safeText(string(root, "summary", "")), artifacts, evidence, failure,
                usage, budget);
    }

    private EventPayload payload(JsonObject root, ControlPlaneEvent.Type type) {
        JsonObject value = objectOrNull(root, "payload");
        if (value == null) return new EventPayload.Data("agent." + type.name().toLowerCase(), Map.of());
        String kind = safeText(string(value, "kind", "agent.event"));
        Map<String, String> fields = stringMap(value.get("fields"));
        if ("ERROR".equalsIgnoreCase(kind)) {
            String code = safeCode(fields.getOrDefault("code", "remote_error"));
            String message = safeText(fields.getOrDefault("message", "remote agent reported an error"));
            return new EventPayload.Error(code, message, boolValue(fields.get("retryable"), false), fields);
        }
        return new EventPayload.Data(kind, fields);
    }

    private ActionRequest action(JsonObject root, RunContext context) {
        JsonObject value = objectOrNull(root, "actionRequest");
        if (value == null) return null;
        StableId capabilityId = new StableId(required(value, "capabilityId"));
        CapabilityDescriptor capability = capabilitiesById.get(capabilityId);
        String operation = required(value, "operation");
        if (capability == null || !capability.supportsOperation(operation)) {
            throw new ProtocolFailure("action_capability_not_declared");
        }
        String digest = required(value, "actionDigest");
        StableId actionId = new StableId(required(value, "actionId"));
        StableId idempotencyKey = new StableId(required(value, "idempotencyKey"));
        return new ActionRequest(actionId, idempotencyKey, capabilityId, operation, digest,
                stringMap(value.get("inputSummary")));
    }

    private AdapterEvent fail(RunContext context, String code, String message, boolean retryable) {
        if (context.result() != null) return new AdapterEvent(
                new EventCursor(localCursor.incrementAndGet(), "failure-" + code),
                failureEnvelope(context, code, message, retryable), context.state(),
                safeText(message), null);
        context.state = AdapterRunState.FAILED;
        StructuredError failure = error(code, message, retryable);
        context.result = new AdapterResult(context.request().runId(), ResultStatus.FAILED,
                "", List.of(), List.of(), failure);
        EventEnvelope envelope = failureEnvelope(context, code, message, retryable);
        AdapterEvent event = new AdapterEvent(
                new EventCursor(localCursor.incrementAndGet(), envelope.eventId().value()),
                envelope, AdapterRunState.FAILED, safeText(message), null);
        context.events.add(event);
        eventStream.add(event);
        return event;
    }

    private EventEnvelope failureEnvelope(RunContext context, String code, String message,
                                          boolean retryable) {
        long sequence = Math.max(context.lastRemoteSequence, context.localSequence) + 1;
        context.localSequence = sequence;
        return new EventEnvelope(PREVIEW_VERSION, new StableId("http-error-" + localCursor.incrementAndGet()),
                ControlPlaneEvent.Type.ERROR, sequence, Instant.now(),
                "http-" + executorId.value(), new EventPayload.Error(safeCode(code),
                safeText(message), retryable, Map.of()),
                context.request().assignment().organizationId(), executorId,
                context.request().assignment().agentProfileId(),
                context.request().agentInstance().agentInstanceId(),
                context.request().resourceScope().resourceSpace().resourceSpaceId(), null,
                context.request().runId(), null,
                context.request().resourceScope().policySet().policySetId());
    }

    private WireResponse send(String method, URI uri, String body, RunContext context,
                              boolean retry) throws WireFailure {
        return send(method, uri, body, context, retry, null);
    }

    private WireResponse send(String method, URI uri, String body, RunContext context,
                              boolean retry, StableId idempotencyKey) throws WireFailure {
        if (closed.get()) throw new WireFailure("adapter_closed", false);
        String secret;
        try {
            secret = secretResolver.resolve(secretRef);
        } catch (RuntimeException failure) {
            throw new WireFailure("credential_unavailable", false);
        }
        if (secret == null || secret.isBlank()) throw new WireFailure("credential_unavailable", false);

        int attempts = retry ? maxRetries + 1 : 1;
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                        .timeout(requestTimeout)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("X-Protocol-Version", PREVIEW_VERSION.toString())
                        .header("X-Executor-Id", executorId.value())
                        .header("X-Node-Id", nodeId.value())
                        .header("Authorization", "Bearer " + secret);
                if (context != null) {
                    builder.header("X-Run-Id", context.request().runId().value())
                            .header("X-Lease-Id", context.request().lease().leaseId().value())
                            .header("X-Cursor-Sequence", Long.toString(context.lastRemoteSequence))
                            .header("X-Max-Events", Integer.toString(limits.maxEventBatch()));
                }
                if (idempotencyKey != null) {
                    builder.header("Idempotency-Key", idempotencyKey.value());
                }
                if ("GET".equals(method)) builder.GET();
                else if ("POST".equals(method)) builder.POST(HttpRequest.BodyPublishers.ofString(
                        body == null ? "" : body, StandardCharsets.UTF_8));
                else throw new WireFailure("unsupported_http_method", false);
                HttpResponse<String> response = client.send(builder.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (retry && retryableStatus(response.statusCode()) && attempt + 1 < attempts) {
                    pauseBeforeRetry(attempt);
                    continue;
                }
                return new WireResponse(response.statusCode(), response.body());
            } catch (HttpTimeoutException failure) {
                if (attempt + 1 < attempts) {
                    pauseBeforeRetry(attempt);
                    continue;
                }
                throw new WireFailure("transport_timeout", true);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new WireFailure("transport_interrupted", false);
            } catch (IOException failure) {
                if (attempt + 1 < attempts) {
                    pauseBeforeRetry(attempt);
                    continue;
                }
                throw new WireFailure("transport_io_failure", true);
            }
        }
        throw new WireFailure("transport_retry_exhausted", true);
    }

    private static void pauseBeforeRetry(int attempt) throws WireFailure {
        try {
            Thread.sleep(Math.min(100L * (attempt + 1), 250L));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new WireFailure("transport_interrupted", false);
        }
    }

    private static String startBody(StartRequest request, StableId nodeId) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", PREVIEW_VERSION.toString());
        root.addProperty("requestId", request.idempotencyKey().value());
        root.addProperty("idempotencyKey", request.idempotencyKey().value());
        root.addProperty("requestedAt", request.requestedAt().toString());
        root.addProperty("runId", request.runId().value());
        root.addProperty("executorId", request.assignment().executorId().value());
        root.addProperty("nodeId", nodeId.value());
        root.addProperty("leaseId", request.lease().leaseId().value());
        root.addProperty("assignmentId", request.assignment().assignmentId().value());
        root.addProperty("organizationId", request.assignment().organizationId().value());
        root.addProperty("agentProfileId", request.assignment().agentProfileId().value());
        root.addProperty("agentInstanceId", request.agentInstance().agentInstanceId().value());
        root.addProperty("resourceSpaceId",
                request.resourceScope().resourceSpace().resourceSpaceId().value());
        root.addProperty("policySetId", request.resourceScope().policySet().policySetId().value());
        root.add("inputs", JSON.toJsonTree(request.inputs()));

        // Keep the complete v1 nested shape as well as the historical flat
        // fields above.  Independent Python/Java workers consume the nested
        // contract; old Preview workers may still read the flat aliases.
        JsonObject assignment = new JsonObject();
        assignment.addProperty("assignmentId", request.assignment().assignmentId().value());
        assignment.addProperty("organizationId", request.assignment().organizationId().value());
        assignment.addProperty("agentProfileId", request.assignment().agentProfileId().value());
        assignment.addProperty("roleId", request.agentInstance().roleId().value());
        assignment.addProperty("executorId", request.assignment().executorId().value());
        assignment.addProperty("priority", request.assignment().priority());
        assignment.addProperty("validFrom", request.assignment().validFrom().toString());
        if (request.assignment().validUntil() != null) {
            assignment.addProperty("validUntil", request.assignment().validUntil().toString());
        }
        root.add("assignment", assignment);

        JsonObject lease = new JsonObject();
        lease.addProperty("leaseId", request.lease().leaseId().value());
        lease.addProperty("assignmentId", request.lease().assignmentId().value());
        lease.addProperty("organizationId", request.assignment().organizationId().value());
        lease.addProperty("runId", request.lease().runId().value());
        lease.addProperty("issuedAt", request.lease().issuedAt().toString());
        lease.addProperty("expiresAt", request.lease().expiresAt().toString());
        lease.addProperty("status", request.lease().isRevoked() ? "REVOKED" : "ACTIVE");
        root.add("lease", lease);

        JsonObject budget = new JsonObject();
        budget.addProperty("maxDurationMillis", request.budget().maxDurationMillis());
        budget.addProperty("maxActions", request.budget().maxActions());
        budget.addProperty("maxOutputBytes", request.budget().maxOutputBytes());
        root.add("budget", budget);
        JsonObject resourceScope = new JsonObject();
        resourceScope.addProperty("resourceSpaceId",
                request.resourceScope().resourceSpace().resourceSpaceId().value());
        resourceScope.addProperty("policySetId",
                request.resourceScope().policySet().policySetId().value());
        resourceScope.addProperty("policyVersion",
                request.resourceScope().policySet().version());
        resourceScope.add("permissions", JSON.toJsonTree(request.resourceScope().permissions()));
        root.add("resourceScope", resourceScope);
        return JSON.toJson(root);
    }

    private static String cancelBody(CancelRequest request) {
        JsonObject root = new JsonObject();
        root.addProperty("runId", request.runId().value());
        root.addProperty("reason", safeReason(request.reason()));
        root.addProperty("requestedAt", request.requestedAt().toString());
        return JSON.toJson(root);
    }

    private StartResult validateStart(StartRequest request) {
        ExecutorAssignment assignment = request.assignment();
        AssignmentLease lease = request.lease();
        Instant at = request.requestedAt();
        if (!executorId.equals(assignment.executorId())
                || !executorId.equals(request.agentInstance().executorId())) {
            return rejectedStart(request.runId(), "executor_identity_mismatch", false);
        }
        if (!request.runId().equals(lease.runId())
                || !assignment.assignmentId().equals(lease.assignmentId())) {
            return rejectedStart(request.runId(), "assignment_lease_mismatch", false);
        }
        if (!request.runId().equals(request.agentInstance().runId())) {
            return rejectedStart(request.runId(), "agent_instance_run_mismatch", false);
        }
        if (!assignment.isValidAt(at)) return rejectedStart(request.runId(), "assignment_expired", false);
        if (!lease.isValidAt(at)) return rejectedStart(request.runId(), "lease_expired", false);
        return null;
    }

    private static StartResult rejectedStart(StableId runId, String code, boolean retryable) {
        return new StartResult(OperationStatus.REJECTED, runId, AdapterRunState.REJECTED,
                error(code, code.replace('_', ' '), retryable));
    }

    private static OperationResult unsupported(StableId runId, String code) {
        return new OperationResult(OperationStatus.REJECTED, runId, null,
                error(code, "operation is not supported by HttpAgentAdapter", false));
    }

    private static StructuredError parseError(JsonObject root, String field,
                                              StructuredError fallback) {
        JsonObject value = objectOrNull(root, field);
        if (value == null) return fallback;
        return error(safeCode(string(value, "code", "remote_error")),
                safeText(string(value, "message", "remote agent reported an error")),
                bool(value, "retryable", false));
    }

    private static UsageReport parseUsage(JsonElement value) {
        if (value == null || !value.isJsonObject()) return null;
        JsonObject root = value.getAsJsonObject();
        try {
            return new UsageReport(longValue(root, "inputTokens", -1),
                    longValue(root, "outputTokens", -1),
                    new BigDecimal(required(root, "cost")),
                    safeText(required(root, "currency")));
        } catch (RuntimeException failure) {
            throw new ProtocolFailure("usage_invalid");
        }
    }

    private static BudgetReport parseBudget(JsonElement value) {
        if (value == null || !value.isJsonObject()) return null;
        JsonObject root = value.getAsJsonObject();
        try {
            return new BudgetReport(longValue(root, "usedActions", -1),
                    longValue(root, "actionLimit", -1),
                    safeText(required(root, "currency")));
        } catch (RuntimeException failure) {
            throw new ProtocolFailure("budget_invalid");
        }
    }

    private static StructuredError error(String code, String message, boolean retryable) {
        return new StructuredError(safeCode(code), safeText(message), retryable, Map.of());
    }

    private static List<ArtifactRef> parseArtifacts(JsonElement value) {
        if (value == null || !value.isJsonArray()) return List.of();
        List<ArtifactRef> result = new ArrayList<>();
        for (JsonElement element : value.getAsJsonArray()) {
            JsonObject root = element.getAsJsonObject();
            // v1 uses mediaType/locationRef/contentDigest; the deprecated
            // Preview peer used kind/locator/digest.  Accept both wire names
            // at this transport boundary without changing the public DTO.
            result.add(new ArtifactRef(new StableId(required(root, "artifactId")),
                    safeText(requiredAny(root, "kind", "mediaType")),
                    safeText(requiredAny(root, "locator", "locationRef")),
                    safeText(requiredAny(root, "digest", "contentDigest")),
                    longValue(root, "size", -1L)));
        }
        return List.copyOf(result);
    }

    private static List<EvidenceRef> parseEvidence(JsonElement value) {
        if (value == null || !value.isJsonArray()) return List.of();
        List<EvidenceRef> result = new ArrayList<>();
        for (JsonElement element : value.getAsJsonArray()) {
            JsonObject root = element.getAsJsonObject();
            result.add(new EvidenceRef(new StableId(required(root, "evidenceId")),
                    safeText(requiredAny(root, "kind", "evidenceType")),
                    safeText(requiredAny(root, "digest", "contentDigest"))));
        }
        return List.copyOf(result);
    }

    private static JsonArray eventsArray(String body) {
        JsonElement parsed = JsonParser.parseString(body == null || body.isBlank() ? "[]" : body);
        if (parsed.isJsonArray()) return parsed.getAsJsonArray();
        if (parsed.isJsonObject()) {
            JsonElement value = parsed.getAsJsonObject().get("events");
            if (value != null && value.isJsonArray()) return value.getAsJsonArray();
        }
        throw new ProtocolFailure("events_payload_invalid");
    }

    private static JsonObject object(String body) {
        JsonElement parsed = JsonParser.parseString(body == null || body.isBlank() ? "{}" : body);
        if (!parsed.isJsonObject()) throw new ProtocolFailure("json_object_required");
        return parsed.getAsJsonObject();
    }

    private static JsonObject objectOrNull(JsonObject root, String field) {
        JsonElement value = root == null ? null : root.get(field);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String required(JsonObject root, String field) {
        String value = string(root, field, null);
        if (value == null || value.isBlank()) throw new ProtocolFailure(field + "_missing");
        return value;
    }

    private static String requiredAny(JsonObject root, String... fields) {
        for (String field : fields) {
            String value = string(root, field, null);
            if (value != null && !value.isBlank()) return value;
        }
        throw new ProtocolFailure(fields[0] + "_missing");
    }

    private static String string(JsonObject root, String field, String fallback) {
        if (root == null || !root.has(field) || root.get(field).isJsonNull()) return fallback;
        try {
            return root.get(field).getAsString();
        } catch (RuntimeException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static StableId id(JsonObject root, String field, StableId fallback) {
        String value = string(root, field, null);
        return value == null || value.isBlank() ? fallback : new StableId(value);
    }

    private static StableId optionalId(JsonObject root, String field) {
        String value = string(root, field, null);
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static void requireIdentity(JsonObject root, String field, StableId expected) {
        String actual = required(root, field);
        if (!expected.value().equals(actual)) throw new ProtocolFailure(field + "_mismatch");
    }

    private static void validateOptionalIdentity(JsonObject root, String field, StableId expected) {
        String actual = string(root, field, null);
        if (actual != null && !expected.value().equals(actual)) {
            throw new ProtocolFailure(field + "_mismatch");
        }
    }

    private void validateCallbackIdentity(JsonObject root, RunContext context) {
        validateOptionalSchema(root);
        requireIdentity(root, "executorId", context.request().assignment().executorId());
        requireIdentity(root, "runId", context.request().runId());
        requireIdentity(root, "nodeId", nodeId);
        requireIdentity(root, "leaseId", context.request().lease().leaseId());
    }

    private static void validateOptionalSchema(JsonObject root) {
        String value = string(root, "schemaVersion", null);
        if (value == null) throw new ProtocolFailure("schema_version_missing");
        if (!PREVIEW_VERSION.equals(SchemaVersion.parse(value))) {
            throw new ProtocolFailure("schema_version_unsupported");
        }
    }

    private static Instant instant(JsonObject root, String field) {
        try {
            return Instant.parse(required(root, field));
        } catch (RuntimeException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static long longValue(JsonObject root, String field, long fallback) {
        if (!root.has(field) || root.get(field).isJsonNull()) return fallback;
        try {
            return root.get(field).getAsLong();
        } catch (RuntimeException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static double number(JsonObject root, String field, double fallback) {
        if (!root.has(field) || root.get(field).isJsonNull()) return fallback;
        try {
            return root.get(field).getAsDouble();
        } catch (RuntimeException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static boolean bool(JsonObject root, String field, boolean fallback) {
        if (!root.has(field) || root.get(field).isJsonNull()) return fallback;
        try {
            return root.get(field).getAsBoolean();
        } catch (RuntimeException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static boolean boolValue(String value, boolean fallback) {
        if (value == null) return fallback;
        return "true".equalsIgnoreCase(value) ? true
                : "false".equalsIgnoreCase(value) ? false : fallback;
    }

    private static <T extends Enum<T>> T enumValue(JsonObject root, String field,
                                                   Class<T> type, T fallback) {
        String value = string(root, field, null);
        if (value == null || value.isBlank()) return fallback;
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new ProtocolFailure(field + "_invalid");
        }
    }

    private static Map<String, String> stringMap(JsonElement value) {
        if (value == null || !value.isJsonObject()) return Map.of();
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
            String key = safeText(entry.getKey());
            if (isSensitiveKey(key)) result.put(key, "[REDACTED]");
            else result.put(key, safeText(entry.getValue().isJsonNull()
                    ? "" : entry.getValue().getAsString()));
        }
        return Map.copyOf(result);
    }

    private static List<CapabilityDescriptor> immutableCapabilities(
            List<CapabilityDescriptor> values) {
        if (values == null) throw new NullPointerException("capabilities must not be null");
        List<CapabilityDescriptor> copy = List.copyOf(values);
        copy.forEach(value -> Objects.requireNonNull(value, "capability must not be null"));
        return copy;
    }

    private static Map<StableId, CapabilityDescriptor> indexCapabilities(
            List<CapabilityDescriptor> values) {
        Map<StableId, CapabilityDescriptor> result = new HashMap<>();
        for (CapabilityDescriptor value : values) {
            if (result.put(value.capabilityId(), value) != null) {
                throw new IllegalArgumentException("duplicate capability id");
            }
        }
        return Map.copyOf(result);
    }

    private static URI validateEndpoint(URI value) {
        URI uri = Objects.requireNonNull(value, "endpoint must not be null");
        if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("endpoint must use http or https");
        }
        if (uri.getHost() == null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("endpoint must have a host and no query or fragment");
        }
        String text = uri.toString();
        return URI.create(text.endsWith("/") ? text : text + "/");
    }

    private URI endpoint(String path) {
        return endpoint.resolve(path);
    }

    private static String path(StableId id) {
        return URLEncoder.encode(id.value(), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static Duration positive(Duration value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(field + " must be positive");
        return value;
    }

    private static boolean isSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private static boolean retryableStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static HealthState healthState(int status) {
        return status == 401 || status == 403 ? HealthState.QUARANTINED : HealthState.DEGRADED;
    }

    private static String statusError(int status) {
        return switch (status) {
            case 401 -> "remote_unauthorized";
            case 403 -> "remote_forbidden";
            case 404 -> "remote_not_found";
            case 408 -> "remote_timeout";
            case 429 -> "remote_rate_limited";
            default -> status >= 500 ? "remote_unavailable" : "remote_http_error";
        };
    }

    private static String statusCode(int status) {
        return status > 0 ? "http_" + status : "transport_failure";
    }

    private static AdapterRunState stateForResult(ResultStatus status) {
        return switch (status) {
            case RUNNING -> AdapterRunState.RUNNING;
            case SUCCEEDED -> AdapterRunState.SUCCEEDED;
            case CANCELLED -> AdapterRunState.CANCELLED;
            case FAILED -> AdapterRunState.FAILED;
            case REJECTED -> AdapterRunState.REJECTED;
        };
    }

    private static String protocolCode(RuntimeException failure) {
        return failure instanceof ProtocolFailure protocol ? protocol.code() : "invalid_remote_response";
    }

    private static String safeCode(String value) {
        if (value == null || value.isBlank()) return "remote_error";
        String safe = value.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._:-]", "_");
        return safe.isBlank() ? "remote_error" : safe.substring(0, Math.min(80, safe.length()));
    }

    private static String safeReason(String value) {
        return safeText(value).replaceAll("[^A-Za-z0-9._:-]", "_");
    }

    private static String safeText(String value) {
        if (value == null) return "";
        String safe = value
                .replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+", "Bearer [REDACTED]")
                .replaceAll("(?i)(token|secret|password|api[_-]?key)\\s*[:=]\\s*[^\\s,;]+",
                        "$1=[REDACTED]");
        return safe.length() <= MAX_TEXT_LENGTH ? safe : safe.substring(0, MAX_TEXT_LENGTH);
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("secret") || lower.contains("token") || lower.contains("password")
                || lower.contains("authorization") || lower.contains("api_key")
                || lower.contains("apikey");
    }

    public record SecretRef(String key) {
        public SecretRef {
            if (key == null || key.isBlank() || !key.equals(key.trim())) {
                throw new IllegalArgumentException("secret ref key must be non-blank");
            }
        }
    }

    @FunctionalInterface
    public interface SecretResolver {
        String resolve(SecretRef ref);
    }

    private record WireResponse(int status, String body) { }

    private record StartRecord(StableId runId, StartRequest request, StartResult result) { }

    private static final class RunContext {
        private final StartRequest request;
        private final Instant deadline;
        private final Set<StableId> seenEventIds = ConcurrentHashMap.newKeySet();
        private final ConcurrentHashMap<StableId, OperationStatus> cancelKeys = new ConcurrentHashMap<>();
        private final CopyOnWriteArrayList<AdapterEvent> events = new CopyOnWriteArrayList<>();
        private volatile long lastRemoteSequence;
        private volatile long localSequence;
        private volatile AdapterRunState state;
        private volatile AdapterResult result;

        private RunContext(StartRequest request, Instant deadline, AdapterRunState state) {
            this.request = request;
            this.deadline = deadline;
            this.state = state;
        }

        private StartRequest request() { return request; }
        private Instant deadline() { return deadline; }
        private AdapterRunState state() { return state; }
        private AdapterResult result() { return result; }
        private Map<StableId, OperationStatus> cancelKeys() { return cancelKeys; }
    }

    private static final class WireFailure extends Exception {
        private final String code;
        private final boolean retryable;

        private WireFailure(String code, boolean retryable) {
            super(safeCode(code));
            this.code = safeCode(code);
            this.retryable = retryable;
        }

        private String code() { return code; }
        private boolean retryable() { return retryable; }
    }

    private static final class ProtocolFailure extends RuntimeException {
        private final String code;

        private ProtocolFailure(String code) {
            this.code = safeCode(code);
        }

        private String code() { return code; }
    }
}
