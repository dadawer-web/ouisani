package com.ouisani.aios.core.controlplane.adapter;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compatibility facade from the internal Preview port to Agent Adapter v1.
 *
 * <p>The facade does not replace or mutate the Preview interface.  It adds
 * request identifiers, stable wire-shaped DTOs and an explicit deprecation
 * notice while delegating all lifecycle decisions to the existing adapter.
 * Exceptions and adapter error details are converted to bounded structured
 * errors; no exception class, secret or raw credential is exposed.</p>
 */
public final class PreviewToV1Adapter {

    public static final String V1_SCHEMA_VERSION = "1.0";
    private static final Pattern FIXED_SECRET = Pattern.compile(
            "(?i)AIOS-SUPER-SECRET-KEY|(?:sk|key)-[A-Za-z0-9_-]{16,}");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)(\\b(?:authorization\\s*:\\s*bearer|bearer)\\s+)[^\\s,;]+");
    private static final Pattern QUERY_SECRET = Pattern.compile(
            "(?i)([?&](?:token|secret|api[_-]?key|password)=)[^&\\s]+");
    private static final Pattern ASSIGNMENT_SECRET = Pattern.compile(
            "(?i)(\\b(?:token|secret|password|api[_-]?key)\\s*[:=]\\s*)[^\\s,;]+");
    private static final DeprecationNotice DEPRECATION = new DeprecationNotice(
            "PREVIEW_PROTOCOL_DEPRECATED",
            "Preview protocol is deprecated; use Agent Adapter Protocol v1",
            "AGENT_ADAPTER_V1",
            "unscheduled");

    private final AgentAdapter preview;

    public PreviewToV1Adapter(AgentAdapter preview) {
        this.preview = Objects.requireNonNull(preview, "preview adapter must not be null");
    }

    public V1Message<DescriptionPayload> describe(String requestId) {
        String request = id(requestId, "requestId");
        try {
            return message("describe.response", request, description(preview.describe()));
        } catch (RuntimeException failure) {
            return message("describe.response", request,
                    new DescriptionPayload(null, null, null, List.of(), Set.of(), null, null,
                            failure(failure)));
        }
    }

    public V1Message<HealthPayload> health(String requestId, Instant observedAt) {
        String request = id(requestId, "requestId");
        try {
            AgentAdapter.AdapterHealth health = preview.health(
                    Objects.requireNonNull(observedAt, "observedAt must not be null"));
            return message("health.response", request, new HealthPayload(
                    health.state().name(), health.load(), health.observedAt(), redact(health.message()),
                    null));
        } catch (RuntimeException failure) {
            return message("health.response", request,
                    new HealthPayload(null, 0, observedAt, null, failure(failure)));
        }
    }

    public V1Message<StartPayload> start(String requestId, AgentAdapter.StartRequest request) {
        String requestValue = id(requestId, "requestId");
        Objects.requireNonNull(request, "start request must not be null");
        try {
            AgentAdapter.StartResult result = preview.start(request);
            return message("start.response", requestValue, new StartPayload(
                    result.status().name(), result.runId().value(), result.state().name(),
                    error(result.error())));
        } catch (RuntimeException failure) {
            return message("start.response", requestValue, new StartPayload(
                    AgentAdapter.OperationStatus.REJECTED.name(), request.runId().value(),
                    AgentAdapter.AdapterRunState.REJECTED.name(), failure(failure)));
        }
    }

    /**
     * Run-scoped events require explicit organization and executor context;
     * the compatibility layer never invents either association.
     */
    public V1Message<EventPage> events(String requestId, String organizationId,
                                       String executorId, String runId,
                                       AgentAdapter.EventCursor cursor) {
        String request = id(requestId, "requestId");
        StableId organization = stable(organizationId, "organizationId");
        StableId executor = stable(executorId, "executorId");
        StableId run = stable(runId, "runId");
        AgentAdapter.EventCursor effective = cursor == null
                ? AgentAdapter.EventCursor.initial() : cursor;
        try {
            requireExecutor(executor);
            List<AgentAdapter.AdapterEvent> values = preview.events(run, effective);
            List<V1Event> mapped = values.stream()
                    .map(value -> event(value, organization, executor, run))
                    .toList();
            AgentAdapter.EventCursor next = mapped.isEmpty()
                    ? effective : values.get(values.size() - 1).cursor();
            return message("events.response", request, new EventPage(
                    executor.value(), organization.value(), run.value(), mapped,
                    new Cursor(next.sequence(), next.token()), null));
        } catch (RuntimeException failure) {
            return message("events.response", request, new EventPage(
                    executor.value(), organization.value(), run.value(), List.of(),
                    new Cursor(effective.sequence(), effective.token()), failure(failure)));
        }
    }

    public V1Message<CancelPayload> cancel(String requestId, String organizationId,
                                           String executorId, AgentAdapter.CancelRequest request) {
        String requestValue = id(requestId, "requestId");
        StableId organization = stable(organizationId, "organizationId");
        StableId executor = stable(executorId, "executorId");
        Objects.requireNonNull(request, "cancel request must not be null");
        try {
            requireExecutor(executor);
            AgentAdapter.CancelResult result = preview.cancel(request);
            return message("cancel.response", requestValue, new CancelPayload(
                    result.status().name(), result.runId().value(), result.confirmed(),
                    error(result.error())));
        } catch (RuntimeException failure) {
            return message("cancel.response", requestValue, new CancelPayload(
                    AgentAdapter.OperationStatus.REJECTED.name(), request.runId().value(), false,
                    failure(failure, organization.value())));
        }
    }

    public V1Message<OperationPayload> checkpoint(String requestId, String organizationId,
                                                  String executorId,
                                                  AgentAdapter.CheckpointRequest request) {
        return operation("checkpoint", requestId, organizationId, executorId,
                request == null ? null : request.runId(),
                request == null ? null : request.checkpointId(),
                () -> preview.checkpoint(Objects.requireNonNull(request,
                        "checkpoint request must not be null")),
                preview.describe().flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));
    }

    public V1Message<OperationPayload> resume(String requestId, String organizationId,
                                              String executorId, AgentAdapter.ResumeRequest request) {
        return operation("resume", requestId, organizationId, executorId,
                request == null ? null : request.runId(),
                request == null ? null : request.checkpointId(),
                () -> preview.resume(Objects.requireNonNull(request,
                        "resume request must not be null")),
                preview.describe().flags().contains(AgentAdapter.CapabilityFlag.RESUME));
    }

    public V1Message<ResultPayload> result(String requestId, String organizationId,
                                           String executorId, String runId) {
        String request = id(requestId, "requestId");
        StableId organization = stable(organizationId, "organizationId");
        StableId executor = stable(executorId, "executorId");
        StableId run = stable(runId, "runId");
        try {
            requireExecutor(executor);
            AgentAdapter.AdapterResult result = preview.result(run);
            return message("result.response", request, result(result));
        } catch (RuntimeException failure) {
            return message("result.response", request, new ResultPayload(
                    run.value(), AgentAdapter.ResultStatus.REJECTED.name(), "", List.of(),
                    List.of(), null, null, failure(failure, organization.value())));
        }
    }

    private V1Message<OperationPayload> operation(String operation, String requestId,
                                                   String organizationId, String executorId,
                                                   StableId runId, StableId referenceId,
                                                   OperationCall call, boolean capabilitySupported) {
        String request = id(requestId, "requestId");
        StableId organization = stable(organizationId, "organizationId");
        StableId executor = stable(executorId, "executorId");
        String run = runId == null ? null : runId.value();
        String reference = referenceId == null ? null : referenceId.value();
        try {
            requireExecutor(executor);
            if (!capabilitySupported) {
                return message(operation + ".response", request, new OperationPayload(
                        AgentAdapter.OperationStatus.REJECTED.name(), run, reference, false,
                        new ResponseError("UNSUPPORTED_CAPABILITY",
                                "adapter did not declare this capability", false, Map.of())));
            }
            AgentAdapter.OperationResult result = call.call();
            return message(operation + ".response", request, new OperationPayload(
                    result.status().name(), result.runId().value(),
                    result.referenceId() == null ? null : result.referenceId().value(), true,
                    error(result.error())));
        } catch (RuntimeException failure) {
            return message(operation + ".response", request, new OperationPayload(
                    AgentAdapter.OperationStatus.REJECTED.name(), run, reference, true,
                    failure(failure, organization.value())));
        }
    }

    private DescriptionPayload description(AgentAdapter.AdapterDescription value) {
        List<V1Capability> capabilities = value.capabilities().stream()
                .map(PreviewToV1Adapter::capability).toList();
        return new DescriptionPayload(value.executorId().value(), value.adapterType(),
                value.protocolVersion().toString(), capabilities,
                value.flags().stream().map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet()),
                new Limits(value.limits().maxConcurrentRuns(), value.limits().maxEventBatch(),
                        value.limits().maxBudgetMillis()),
                new GovernanceDeclaration(value.governanceLevel(), VerificationStatus.UNVERIFIED,
                        VerificationMethod.NONE, Set.of(), List.of()), null);
    }

    private ResultPayload result(AgentAdapter.AdapterResult value) {
        List<V1Artifact> artifacts = value.artifacts().stream().map(artifact ->
                new V1Artifact(artifact.artifactId().value(), artifact.kind(),
                        redact(artifact.locator()), redact(artifact.digest()))).toList();
        List<V1Evidence> evidence = value.evidence().stream().map(ref ->
                new V1Evidence(ref.evidenceId().value(), ref.kind(), redact(ref.digest()))).toList();
        Usage usage = value.usage() == null ? null : new Usage(value.usage().inputTokens(),
                value.usage().outputTokens(), value.usage().cost(), value.usage().currency());
        Budget budget = value.budget() == null ? null : new Budget(value.budget().usedActions(),
                value.budget().actionLimit(), value.budget().currency());
        return new ResultPayload(value.runId().value(), value.status().name(), redact(value.summary()),
                artifacts, evidence, usage, budget, error(value.error()));
    }

    private V1Event event(AgentAdapter.AdapterEvent value, StableId organization,
                          StableId executor, StableId run) {
        if (!organization.equals(value.envelope().organizationId())
                || !executor.equals(value.envelope().executorId())
                || !run.equals(value.envelope().runId())) {
            throw new IllegalArgumentException("event scope does not match requested context");
        }
        if (value.envelope().schemaVersion().major() != 1) {
            throw new IllegalArgumentException("event schema version is incompatible");
        }
        Map<String, String> payload = new LinkedHashMap<>();
        value.envelope().payload().fields().forEach((key, field) -> payload.put(key, redact(field)));
        AgentAdapter.ActionRequest action = value.actionRequest();
        Action actionPayload = action == null ? null : new Action(action.actionId().value(),
                action.idempotencyKey().value(), action.capabilityId().value(), action.operation(),
                redact(action.actionDigest()), redactMap(action.inputSummary()));
        return new V1Event(value.envelope().eventId().value(),
                value.envelope().schemaVersion().toString(), value.envelope().type().name(),
                value.envelope().sequence(), value.envelope().timestamp(),
                value.envelope().traceId(), organization.value(), executor.value(),
                value.envelope().agentProfileId() == null ? null
                        : value.envelope().agentProfileId().value(),
                value.envelope().agentInstanceId() == null ? null
                        : value.envelope().agentInstanceId().value(),
                value.envelope().resourceSpaceId() == null ? null
                        : value.envelope().resourceSpaceId().value(),
                value.envelope().missionId() == null ? null : value.envelope().missionId().value(),
                run.value(), value.envelope().nodeId() == null ? null
                        : value.envelope().nodeId().value(), value.envelope().payload().kind(),
                Map.copyOf(payload), value.state().name(), redact(value.message()), actionPayload);
    }

    private void requireExecutor(StableId executorId) {
        if (!preview.describe().executorId().equals(executorId)) {
            throw new IllegalArgumentException("executor context does not match adapter");
        }
    }

    private static V1Capability capability(CapabilityDescriptor value) {
        return new V1Capability(value.capabilityId().value(), value.name(),
                value.schemaVersion().toString(), value.operations(), value.minimumGovernance());
    }

    private static <T> V1Message<T> message(String type, String requestId, T payload) {
        return new V1Message<>(V1_SCHEMA_VERSION, type, requestId, payload, DEPRECATION);
    }

    private static ResponseError error(AgentAdapter.StructuredError value) {
        if (value == null) return null;
        return new ResponseError(value.code(), redact(value.message()), value.retryable(),
                redactMap(value.details()));
    }

    private static ResponseError failure(RuntimeException failure) {
        return failure(failure, null);
    }

    private static ResponseError failure(RuntimeException failure, String organizationId) {
        Map<String, String> details = organizationId == null
                ? Map.of() : Map.of("organizationId", organizationId);
        String message = failure.getMessage();
        if (message == null || message.isBlank()) message = "adapter operation failed";
        return new ResponseError("ADAPTER_OPERATION_FAILED", redact(message), false, details);
    }

    private static String stableId(String value, String field) {
        return stable(value, field).value();
    }

    private static StableId stable(String value, String field) {
        return new StableId(Objects.requireNonNull(value, field + " must not be null"));
    }

    private static String id(String value, String field) {
        return stableId(value, field);
    }

    private static Map<String, String> redactMap(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> safe = new LinkedHashMap<>();
        values.forEach((key, value) -> safe.put(redact(key), redact(value)));
        return Map.copyOf(safe);
    }

    private static String redact(String value) {
        if (value == null) return null;
        String result = FIXED_SECRET.matcher(value).replaceAll("[REDACTED]");
        result = BEARER.matcher(result).replaceAll("$1[REDACTED]");
        result = QUERY_SECRET.matcher(result).replaceAll("$1[REDACTED]");
        return ASSIGNMENT_SECRET.matcher(result).replaceAll("$1[REDACTED]");
    }

    @FunctionalInterface
    private interface OperationCall {
        AgentAdapter.OperationResult call();
    }

    public enum VerificationStatus { VERIFIED, UNVERIFIED, REJECTED }

    public enum VerificationMethod { NONE, NEURON_CONFORMANCE_V1 }

    public record DeprecationNotice(String code, String message, String replacement,
                                    String sunset) {
        public DeprecationNotice {
            code = Objects.requireNonNull(code);
            message = Objects.requireNonNull(message);
            replacement = Objects.requireNonNull(replacement);
            sunset = Objects.requireNonNull(sunset);
        }
    }

    public record V1Message<T>(String schemaVersion, String messageType, String requestId,
                               T payload, DeprecationNotice deprecation) {
        public V1Message {
            schemaVersion = Objects.requireNonNull(schemaVersion);
            messageType = Objects.requireNonNull(messageType);
            requestId = Objects.requireNonNull(requestId);
            payload = Objects.requireNonNull(payload);
            deprecation = Objects.requireNonNull(deprecation);
        }
    }

    public record DescriptionPayload(String executorId, String adapterType, String protocolVersion,
                                     List<V1Capability> capabilities, Set<String> flags,
                                     Limits limits, GovernanceDeclaration governance,
                                     ResponseError error) {
        public DescriptionPayload {
            capabilities = List.copyOf(capabilities == null ? List.of() : capabilities);
            flags = Set.copyOf(flags == null ? Set.of() : flags);
        }
    }

    public record V1Capability(String capabilityId, String name, String schemaVersion,
                               Set<String> operations, GovernanceLevel minimumGovernance) {
        public V1Capability {
            operations = Set.copyOf(operations == null ? Set.of() : operations);
        }
    }

    public record Limits(int maxConcurrentRuns, int maxEventBatch, long maxBudgetMillis) {
    }

    public record GovernanceDeclaration(GovernanceLevel declaredLevel,
                                        VerificationStatus verificationStatus,
                                        VerificationMethod verificationMethod,
                                        Set<String> evidenceCodes, List<String> evidenceRefs) {
        public GovernanceDeclaration {
            declaredLevel = Objects.requireNonNull(declaredLevel);
            verificationStatus = Objects.requireNonNull(verificationStatus);
            verificationMethod = Objects.requireNonNull(verificationMethod);
            evidenceCodes = Set.copyOf(evidenceCodes == null ? Set.of() : evidenceCodes);
            evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
        }
    }

    public record HealthPayload(String state, double load, Instant observedAt, String message,
                                ResponseError error) {
    }

    public record StartPayload(String status, String runId, String state, ResponseError error) {
    }

    public record EventPage(String executorId, String organizationId, String runId,
                            List<V1Event> events, Cursor nextCursor, ResponseError error) {
        public EventPage {
            events = List.copyOf(events == null ? List.of() : events);
        }
    }

    public record Cursor(long sequence, String token) {
        public Cursor {
            if (sequence < 0) throw new IllegalArgumentException("cursor sequence must not be negative");
            token = token == null ? "" : token;
        }

        public AgentAdapter.EventCursor toPreview() {
            return new AgentAdapter.EventCursor(sequence, token);
        }
    }

    public record V1Event(String eventId, String schemaVersion, String type, long sequence,
                          Instant timestamp, String traceId, String organizationId,
                          String executorId, String agentProfileId, String agentInstanceId,
                          String resourceSpaceId, String missionId, String runId, String nodeId,
                          String payloadType, Map<String, String> payload, String state,
                          String message, Action actionRequest) {
        public V1Event {
            payload = Map.copyOf(payload == null ? Map.of() : payload);
        }
    }

    public record Action(String actionId, String idempotencyKey, String capabilityId,
                         String operation, String actionDigest, Map<String, String> inputSummary) {
        public Action {
            inputSummary = Map.copyOf(inputSummary == null ? Map.of() : inputSummary);
        }
    }

    public record CancelPayload(String status, String runId, boolean confirmed,
                                ResponseError error) {
    }

    public record OperationPayload(String status, String runId, String referenceId,
                                   boolean capabilitySupported, ResponseError error) {
    }

    public record ResultPayload(String runId, String status, String summary,
                                List<V1Artifact> artifacts, List<V1Evidence> evidence,
                                Usage usage, Budget budget, ResponseError error) {
        public ResultPayload {
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
            evidence = List.copyOf(evidence == null ? List.of() : evidence);
        }
    }

    public record V1Artifact(String artifactId, String kind, String locator, String digest) {
    }

    public record V1Evidence(String evidenceId, String kind, String digest) {
    }

    public record Usage(long inputTokens, long outputTokens, BigDecimal cost, String currency) {
    }

    public record Budget(long usedActions, long actionLimit, String currency) {
    }

    public record ResponseError(String code, String message, boolean retryable,
                                Map<String, String> details) {
        public ResponseError {
            details = Map.copyOf(details == null ? Map.of() : details);
        }
    }
}
