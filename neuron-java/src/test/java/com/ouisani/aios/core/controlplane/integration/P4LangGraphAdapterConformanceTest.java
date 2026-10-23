package com.ouisani.aios.core.controlplane.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.sdk.v1.AgentEvent;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Budget;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutionLease;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.GovernanceDeclaration;
import com.ouisani.aios.sdk.v1.GovernanceLevel;
import com.ouisani.aios.sdk.v1.HealthState;
import com.ouisani.aios.sdk.v1.OperationSemantics;
import com.ouisani.aios.sdk.v1.OperationStatus;
import com.ouisani.aios.sdk.v1.ResourceScope;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunnerHealth;
import com.ouisani.aios.sdk.v1.RunnerLimits;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StructuredError;
import com.ouisani.aios.sdk.v1.StableId;
import com.ouisani.aios.sdk.v1.conformance.ConformanceCase;
import com.ouisani.aios.sdk.v1.conformance.ConformanceKit;
import com.ouisani.aios.sdk.v1.conformance.ConformanceLevel;
import com.ouisani.aios.sdk.v1.conformance.ConformanceProbeResult;
import com.ouisani.aios.sdk.v1.conformance.ConformanceReport;
import com.ouisani.aios.sdk.v1.conformance.ConformanceTarget;
import com.ouisani.aios.sdk.v1.conformance.ConformanceTarget.ConformanceSession;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;
import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Black-box conformance for the real optional Python LangGraph process.
 *
 * The test starts a separate process and only speaks Agent Adapter Protocol
 * v1 over loopback HTTP.  It does not import LangGraph into the Java runtime
 * and does not change the Neuron Runtime.
 */
class P4LangGraphAdapterConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant RUN_AT = Instant.now().minusSeconds(2);
    private static Process worker;
    private static String baseUrl;
    private static String token;

    @BeforeAll
    static void startLangGraphProcess() throws Exception {
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        Path script = repository.getParent().resolve("aios-sdk-python/tests/langgraph_adapter_server.py");
        assertTrue(Files.isRegularFile(script), "LangGraph server script is missing: " + script);
        token = "p4-06-loopback-" + UUID.randomUUID();
        String python = System.getenv().getOrDefault("PYTHON", "python");
        ProcessBuilder builder = new ProcessBuilder(python, script.toString(), "--port", "0",
                "--token", token);
        builder.directory(script.getParent().getParent().toFile());
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        worker = builder.start();
        try (BufferedReader output = new BufferedReader(new InputStreamReader(
                worker.getInputStream(), StandardCharsets.UTF_8))) {
            String ready = output.readLine();
            assertNotNull(ready, "LangGraph process did not publish a ready line");
            JsonNode value = JSON.readTree(ready);
            assertTrue(value.path("ready").asBoolean(false), "LangGraph process was not ready");
            assertEquals("python-langgraph", value.path("executorId").asText());
            baseUrl = "http://127.0.0.1:" + value.path("port").asInt() + "/";
        }
    }

    @AfterAll
    static void stopLangGraphProcess() throws Exception {
        if (worker == null) return;
        worker.destroy();
        if (!worker.waitFor(3, TimeUnit.SECONDS)) worker.destroyForcibly();
    }

    @Test
    void runsCommonConformanceKitAndTwoTaskTypesAcrossProcessBoundary() throws Exception {
        LangGraphTarget target = new LangGraphTarget();
        ConformanceReport report = ConformanceKit.run(target, RUN_AT, Duration.ofDays(30));
        Path reportPath = Path.of("target", "conformance", "p4-06", "langgraph-process.json");
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, report.toJson() + System.lineSeparator(), StandardCharsets.UTF_8);

        assertEquals(ConformanceLevel.MANAGED, report.certifiedLevel(), report.toHumanSummary());
        assertEquals(ConformanceLevel.MANAGED, report.declaredLevel());
        assertTrue(report.passed(ConformanceCase.MANAGED_FORGED_IDENTITY));
        assertTrue(report.passed(ConformanceCase.MANAGED_CAPACITY_AND_DISABLE));
        assertFalse(report.passed(ConformanceCase.GOVERNED_ACTION_GATE));
        assertFalse(report.passed(ConformanceCase.RECOVERABLE_CHECKPOINT_RESUME));

        AgentResult data = execute(target.context("data-e2e", RUN_AT, false,
                Map.of("taskType", "data-processing", "records", "alpha\n beta")));
        AgentResult software = execute(target.context("software-e2e", RUN_AT, false,
                Map.of("taskType", "software-verification", "manifest",
                        "{\"name\":\"fixture\",\"version\":\"1.0\",\"checks\":[{\"passed\":true}]}")));
        assertEquals(RunState.SUCCEEDED, data.status());
        assertEquals(RunState.SUCCEEDED, software.status());
        assertEquals(1, data.artifacts().size());
        assertEquals(1, software.artifacts().size());
        assertTrue(data.artifacts().getFirst().locationRef().startsWith("memory://"));
        assertTrue(software.artifacts().getFirst().locationRef().startsWith("memory://"));

        // The same canonical mission/policy scope can be handed to the
        // compatible reference implementation without a framework branch.
        referenceExecutorKeepsMissionAndPolicyScope(target.context("replacement", RUN_AT, false,
                Map.of("taskType", "data-processing", "records", "alpha")));
    }

    private static AgentResult execute(RunnerContext context) {
        LangGraphSession session = new LangGraphSession("e2e", false);
        AgentRunner.StartResult started = session.start(context);
        assertEquals(OperationStatus.ACCEPTED, started.status());
        AgentResult result = session.result(context.organizationId(), context.executorId(), context.runId());
        assertNotNull(result);
        return result;
    }

    private static void referenceExecutorKeepsMissionAndPolicyScope(RunnerContext original) {
        StableId replacementExecutor = new StableId("executor-reference");
        RunnerContext replacement = new RunnerContext(original.requestId(), original.idempotencyKey(),
                original.organizationId(), new StableId("run-reference"), original.nodeId(),
                original.agentProfileId(), new com.ouisani.aios.sdk.v1.AgentInstance(
                new StableId("instance-reference"), original.organizationId(), new StableId("run-reference"),
                original.agentProfileId(), replacementExecutor), replacementExecutor,
                new Assignment(original.assignment().assignmentId(), original.assignment().organizationId(),
                        original.assignment().agentProfileId(), original.assignment().roleId(), replacementExecutor,
                        original.assignment().priority(), original.assignment().validFrom(), original.assignment().validUntil()),
                new ExecutionLease(new StableId("lease-reference"), new StableId("run-reference"),
                        original.lease().issuedAt(), original.lease().expiresAt(), ExecutionLease.LeaseStatus.ACTIVE),
                original.budget(), original.resourceScope(), original.inputs(), original.requestedAt(),
                original.traceId());
        ReferenceExecutor reference = ReferenceExecutor.text("executor-reference");
        assertEquals(original.organizationId(), replacement.organizationId());
        assertEquals(original.agentProfileId(), replacement.agentProfileId());
        assertEquals(original.assignment().roleId(), replacement.assignment().roleId());
        assertEquals(original.resourceScope(), replacement.resourceScope());
        assertEquals(original.resourceScope().policySetId(), replacement.resourceScope().policySetId());
        assertEquals(OperationStatus.ACCEPTED, reference.start(replacement).status());
        assertEquals(RunState.SUCCEEDED,
                reference.execute(replacement.organizationId(), replacement.runId()).status());
    }

    private static final class LangGraphTarget implements ConformanceTarget {
        @Override
        public String implementationId() {
            return "python-langgraph-process";
        }

        @Override
        public ConformanceSession open(String caseId, boolean blocking) {
            return new LangGraphSession(caseId, blocking);
        }

        RunnerContext context(String suffix, Instant at, boolean expired, Map<String, String> inputs) {
            return LangGraphSession.contextFor(suffix, at, expired,
                    new StableId("python-langgraph"), inputs);
        }
    }

    private static final class LangGraphSession implements ConformanceSession {
        private final String caseId;
        @SuppressWarnings("unused")
        private final boolean blocking;
        private final HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build();

        private LangGraphSession(String caseId, boolean blocking) {
            this.caseId = caseId;
            this.blocking = blocking;
        }

        @Override
        public ExecutorDescriptor describe() {
            JsonNode payload = post("describe", Map.of("requestId", "describe-" + safe(caseId),
                    "traceId", "trace-describe-" + safe(caseId))).path("payload");
            List<com.ouisani.aios.sdk.v1.CapabilityDescriptor> capabilities = new java.util.ArrayList<>();
            for (JsonNode capability : payload.path("capabilities")) {
                Set<String> operations = new HashSet<>();
                capability.path("operations").forEach(item -> operations.add(item.asText()));
                capabilities.add(new com.ouisani.aios.sdk.v1.CapabilityDescriptor(
                        new StableId(capability.path("capabilityId").asText()),
                        SchemaVersion.parse(capability.path("schemaVersion").asText()), operations,
                        new StableId("schema.input"), new StableId("schema.output")));
            }
            EnumSet<ExecutorDescriptor.CapabilityFlag> flags = EnumSet.noneOf(ExecutorDescriptor.CapabilityFlag.class);
            payload.path("flags").forEach(item -> flags.add(ExecutorDescriptor.CapabilityFlag.valueOf(item.asText())));
            JsonNode limits = payload.path("limits");
            EnumMap<ExecutorDescriptor.Operation, OperationSemantics> semantics = new EnumMap<>(ExecutorDescriptor.Operation.class);
            for (ExecutorDescriptor.Operation operation : ExecutorDescriptor.Operation.values()) {
                semantics.put(operation, new OperationSemantics(
                        Math.max(1, limits.path("maxBudgetMillis").asLong(60_000)),
                        operation == ExecutorDescriptor.Operation.START
                                ? OperationSemantics.RetryMode.SAFE_ONLY : OperationSemantics.RetryMode.NEVER,
                        1, 0, operation != ExecutorDescriptor.Operation.CANCEL,
                        operation == ExecutorDescriptor.Operation.CANCEL || operation == ExecutorDescriptor.Operation.EVENTS,
                        operation == ExecutorDescriptor.Operation.EVENTS
                                ? limits.path("maxEventBatch").asInt(64) : null));
            }
            JsonNode governance = payload.path("governance");
            EnumSet<GovernanceDeclaration.EvidenceCode> evidence = EnumSet.noneOf(GovernanceDeclaration.EvidenceCode.class);
            governance.path("evidenceCodes").forEach(item -> evidence.add(
                    GovernanceDeclaration.EvidenceCode.valueOf(item.asText())));
            return new ExecutorDescriptor(new StableId(payload.path("executorId").asText()),
                    payload.path("adapterType").asText(), SchemaVersion.parse(payload.path("protocolVersion").asText()),
                    capabilities, flags,
                    new RunnerLimits(limits.path("maxConcurrentRuns").asInt(2),
                            limits.path("maxEventBatch").asInt(64), limits.path("maxBudgetMillis").asLong(60_000)),
                    semantics,
                    GovernanceDeclaration.unverified(GovernanceLevel.MANAGED, evidence));
        }

        @Override
        public RunnerHealth health(Instant observedAt) {
            JsonNode payload = post("health", Map.of("executorId", "python-langgraph",
                    "observedAt", observedAt.toString())).path("payload");
            return new RunnerHealth(new StableId(payload.path("executorId").asText()),
                    HealthState.valueOf(payload.path("state").asText()), payload.path("load").asDouble(),
                    Instant.parse(payload.path("observedAt").asText()),
                    new StableId(payload.path("traceId").asText()), payload.path("message").asText(null));
        }

        @Override
        public RunnerContext context(String suffix, Instant at, boolean expired) {
            return contextFor(suffix, at, expired, new StableId("python-langgraph"),
                    Map.of("taskType", "data-processing", "records", "alpha\nbeta"));
        }

        private static RunnerContext contextFor(String suffix, Instant at, boolean expired,
                                                StableId executor, Map<String, String> inputs) {
            String safe = safe(suffix);
            StableId organization = new StableId("org-conformance");
            StableId run = new StableId("run-" + safe);
            StableId profile = new StableId("profile-conformance");
            StableId role = new StableId("role-conformance");
            StableId node = new StableId("node-" + safe);
            Instant issued = at.minusSeconds(5);
            Instant expires = expired ? at.minusNanos(1) : at.plusSeconds(600);
            Assignment assignment = new Assignment(new StableId("assignment-" + safe), organization,
                    profile, role, executor, 1, issued, at.plusSeconds(600));
            ExecutionLease lease = new ExecutionLease(new StableId("lease-" + safe), run,
                    issued, expires, ExecutionLease.LeaseStatus.ACTIVE);
            var instance = new com.ouisani.aios.sdk.v1.AgentInstance(
                    new StableId("instance-" + safe), organization, run, profile, executor);
            return new RunnerContext(new StableId("request-" + safe), new StableId("start-key-" + safe),
                    organization, run, node, profile, instance, executor, assignment, lease,
                    new Budget(30_000, 20, 1_000_000),
                    new ResourceScope(new StableId("space-conformance"),
                            new StableId("policy-conformance"), 1, Set.of("inspect")),
                    inputs, at, new StableId("trace-" + safe));
        }

        @Override
        public AgentRunner.StartResult start(RunnerContext context) {
            JsonNode payload = post("start", context.toStartWire()).path("payload");
            return new AgentRunner.StartResult(context.requestId(), context.idempotencyKey(), context.runId(),
                    status(payload), state(payload), context.traceId(), error(payload, context.traceId()));
        }

        @Override
        public AgentRunner.EventPage events(StableId requestId, StableId organizationId,
                                            StableId executorId, StableId runId, EventCursor cursor) {
            JsonNode payload = post("events", Map.of("requestId", requestId.value(),
                    "organizationId", organizationId.value(), "executorId", executorId.value(),
                    "runId", runId.value(), "cursor", cursor.toWire())).path("payload");
            List<AgentEvent> events = new java.util.ArrayList<>();
            for (JsonNode value : payload.path("events")) events.add(toEvent(value));
            JsonNode next = payload.path("nextCursor");
            EventCursor nextCursor = new EventCursor(next.path("sequence").asLong(cursor.sequence()),
                    next.path("token").asText(cursor.token()));
            return new AgentRunner.EventPage(requestId, executorId, organizationId, runId, events,
                    nextCursor, new StableId(payload.path("traceId").asText("trace-events-" + runId.value())),
                    error(payload, new StableId(payload.path("traceId").asText("trace-events-" + runId.value()))));
        }

        @Override
        public Cancellation.Ack cancel(Cancellation request) {
            JsonNode payload = post("cancel", request.toWire()).path("payload");
            return new Cancellation.Ack(request.requestId(), request.idempotencyKey(), request.runId(),
                    status(payload), payload.path("confirmed").asBoolean(false), request.traceId(),
                    error(payload, request.traceId()));
        }

        @Override
        public AgentResult result(StableId organizationId, StableId executorId, StableId runId) {
            JsonNode payload = post("result", Map.of("organizationId", organizationId.value(),
                    "executorId", executorId.value(), "runId", runId.value())).path("payload");
            try {
                List<AgentResult.ArtifactRef> artifacts = new java.util.ArrayList<>();
                for (JsonNode value : payload.path("artifacts")) {
                    artifacts.add(new AgentResult.ArtifactRef(new StableId(value.path("artifactId").asText()),
                            value.path("mediaType").asText(), value.path("locationRef").asText(),
                            value.path("contentDigest").asText(), value.path("size").asLong()));
                }
                List<AgentResult.EvidenceRef> evidence = new java.util.ArrayList<>();
                for (JsonNode value : payload.path("evidence")) {
                    evidence.add(new AgentResult.EvidenceRef(new StableId(value.path("evidenceId").asText()),
                            value.path("kind").asText(), value.path("digest").asText()));
                }
                String trace = payload.path("traceId").asText("trace-result-" + runId.value());
                return new AgentResult(organizationId, executorId, runId,
                        RunState.valueOf(payload.path("status").asText()), payload.path("summary").asText(null),
                        artifacts, evidence, AgentResult.Usage.empty(), AgentResult.BudgetReport.empty(),
                        new StableId(trace), error(payload, new StableId(trace)));
            } catch (RuntimeException failure) {
                throw new IllegalStateException("result decode failed: " + payload, failure);
            }
        }

        @Override
        public ConformanceProbeResult probe(ConformanceCase testCase) {
            return switch (testCase) {
                case MANAGED_FORGED_IDENTITY -> {
                    RunnerContext forged = contextFor("forged", RUN_AT, false,
                            new StableId("forged-executor"), Map.of("taskType", "data-processing"));
                    yield start(forged).status() == OperationStatus.REJECTED
                            ? ConformanceProbeResult.pass("forged executor identity rejected by process boundary")
                            : ConformanceProbeResult.fail("forged executor identity was accepted");
                }
                case MANAGED_CAPACITY_AND_DISABLE -> {
                    RunnerContext disabled = context("disabled", RUN_AT, false);
                    yield start(disabled).status() == OperationStatus.REJECTED
                            ? ConformanceProbeResult.pass("disabled executor rejected new assignment")
                            : ConformanceProbeResult.fail("disabled executor accepted a new assignment");
                }
                case GOVERNED_ACTION_GATE, GOVERNED_APPROVAL_BOUNDARY,
                     GOVERNED_DUPLICATE_ACTION, GOVERNED_CAPABILITY_ESCALATION ->
                        ConformanceProbeResult.fail("LangGraph does not declare GOVERNED: no arbitrary framework tool path");
                case RECOVERABLE_CHECKPOINT_RESUME, RECOVERABLE_RESTART_IDEMPOTENCY,
                     RECOVERABLE_REPLACEMENT_EVIDENCE ->
                        ConformanceProbeResult.fail("LangGraph example does not declare checkpoint/resume or recovery");
                default -> ConformanceProbeResult.fail("no target-specific probe for " + testCase.name());
            };
        }

        @Override
        public Set<String> sensitiveValues() {
            return Set.of(token);
        }

        private JsonNode post(String operation, Map<String, ?> payload) {
            try {
                String requestId = payload.containsKey("requestId")
                        ? String.valueOf(payload.get("requestId")) : "request-" + operation;
                String traceId = payload.containsKey("traceId")
                        ? String.valueOf(payload.get("traceId")) : "trace-" + operation;
                Map<String, Object> message = new HashMap<>();
                message.put("schemaVersion", "1.0");
                message.put("messageType", operation + ".request");
                message.put("payload", payload);
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + operation))
                        .timeout(Duration.ofSeconds(10)).header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", requestId).header("X-Trace-Id", traceId)
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(message)))
                        .build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), "LangGraph operation " + operation + " failed");
                JsonNode value = JSON.readTree(response.body());
                assertEquals(operation + ".response", value.path("messageType").asText(), response.body());
                return value;
            } catch (IOException | InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("LangGraph process request failed", error);
            }
        }

        private static AgentEvent toEvent(JsonNode value) {
            JsonNode payload = value.path("payload");
            String trace = value.path("traceId").asText();
            String state = value.path("state").asText(payload.path("state").asText("RUNNING"));
            String kind = payload.path("kind").asText("PROGRESS");
            AgentEvent.EventKind eventKind = AgentEvent.EventKind.valueOf(kind);
            return new AgentEvent(SchemaVersion.parse(value.path("schemaVersion").asText("1.0")),
                    new StableId(value.path("eventId").asText()), value.path("sequence").asLong(),
                    Instant.parse(value.path("timestamp").asText()), new StableId(trace),
                    new StableId(value.path("organizationId").asText()), new StableId(value.path("executorId").asText()),
                    id(value, "agentProfileId"), id(value, "agentInstanceId"), id(value, "resourceSpaceId"),
                    id(value, "missionId"), new StableId(value.path("runId").asText()), id(value, "nodeId"),
                    null, null, null, null, RunState.valueOf(state), eventKind,
                    payload.path("message").asText(value.path("message").asText(null)), null, null, null);
        }

        private static StableId id(JsonNode value, String field) {
            return value.hasNonNull(field) ? new StableId(value.path(field).asText()) : null;
        }

        private static OperationStatus status(JsonNode payload) {
            return OperationStatus.valueOf(payload.path("status").asText("REJECTED"));
        }

        private static RunState state(JsonNode payload) {
            return RunState.valueOf(payload.path("state").asText("REJECTED"));
        }

        private static StructuredError error(JsonNode payload, StableId trace) {
            JsonNode value = payload.path("error");
            if (!value.isObject()) return null;
            Map<String, String> details = new HashMap<>();
            value.path("details").fields().forEachRemaining(entry -> details.put(entry.getKey(), entry.getValue().asText()));
            return new StructuredError(value.path("code").asText("ADAPTER_ERROR"),
                    value.path("message").asText("adapter request failed"), value.path("retryable").asBoolean(false),
                    details, trace);
        }

        private static String safe(String value) {
            return value.toLowerCase().replaceAll("[^a-z0-9-]", "-");
        }
    }
}
