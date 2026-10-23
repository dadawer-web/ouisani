package com.ouisani.aios.core.controlplane.integration;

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
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * Proves that the production HTTP adapter speaks to an independent Python
 * process, rather than only to the in-JVM HttpServer fixture.  The worker is
 * a deterministic local protocol peer and never contacts a provider or the
 * public network.
 */
class HttpAgentAdapterPythonProcessConformanceTest {

    private static final StableId EXECUTOR = new StableId("python-langgraph");
    private static final StableId NODE = new StableId("node-python-process");
    private static final StableId ORGANIZATION = new StableId("org-python-process");
    private static final StableId PROFILE = new StableId("profile-python-process");
    private static final StableId ROLE = new StableId("role-python-process");
    private static final StableId RUN = new StableId("run-python-process");
    private static final StableId ASSIGNMENT = new StableId("assignment-python-process");
    private static final StableId LEASE = new StableId("lease-python-process");
    private static final StableId INSTANCE = new StableId("instance-python-process");
    private static final StableId SPACE = new StableId("space-python-process");
    private static final StableId POLICY = new StableId("policy-python-process");

    @TempDir
    Path tempDir;

    private Process worker;
    private HttpAgentAdapter adapter;
    private String token;

    @AfterEach
    void stopWorker() throws Exception {
        if (adapter != null) adapter.close();
        if (worker != null) {
            worker.destroy();
            if (!worker.waitFor(5, TimeUnit.SECONDS)) {
                worker.destroyForcibly();
                worker.waitFor(5, TimeUnit.SECONDS);
            }
            Path stderr = tempDir.resolve("python-worker.stderr");
            if (token != null && Files.exists(stderr)) {
                assertFalse(Files.readString(stderr).contains(token),
                        "worker diagnostics must not contain the bearer credential");
            }
        }
    }

    @Test
    void productionAdapterCompletesAgainstIndependentPythonProcess() throws Exception {
        Path repository = repositoryRoot();
        Path pythonRoot = repository.resolve("aios-sdk-python");
        Path script = pythonRoot.resolve("tests/langgraph_adapter_server.py");
        assertTrue(Files.isRegularFile(script), "independent Python worker is required");

        token = "python-process-token-" + UUID.randomUUID();
        Path stderr = tempDir.resolve("python-worker.stderr");
        worker = startWorker(pythonRoot, script, stderr);
        JsonObject ready = readReady(worker);
        int port = ready.get("port").getAsInt();
        assertEquals(EXECUTOR.value(), ready.get("executorId").getAsString());

        adapter = new HttpAgentAdapter(
                EXECUTOR, NODE, URI.create("http://127.0.0.1:" + port + "/"),
                new HttpAgentAdapter.SecretRef("test:python-process"),
                ignored -> token,
                List.of(new CapabilityDescriptor(
                        new StableId("data.process"), "structured data processing",
                        SchemaVersion.V1_0, Set.of("process"), GovernanceLevel.MANAGED)),
                GovernanceLevel.MANAGED,
                new AgentAdapter.AdapterLimits(2, 64, 60_000L),
                Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(30), 0);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        AgentAdapter.AdapterHealth health = adapter.health(now);
        assertEquals(AgentAdapter.HealthState.AVAILABLE, health.state(), health.message());

        AgentAdapter.StartRequest request = request(now);
        AgentAdapter.StartResult first = adapter.start(request);
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, first.status());
        assertEquals(first, adapter.start(request), "start must be idempotent in the client");

        List<AgentAdapter.AdapterEvent> started = adapter.events(RUN,
                AgentAdapter.EventCursor.initial());
        assertFalse(started.isEmpty(), "the independent worker must publish a started event");
        assertEquals(RUN, started.getFirst().envelope().runId());
        assertEquals(EXECUTOR, started.getFirst().envelope().executorId());
        assertEquals(ORGANIZATION, started.getFirst().envelope().organizationId());
        assertEquals(PROFILE, started.getFirst().envelope().agentProfileId());

        AgentAdapter.AdapterResult result = adapter.result(RUN);
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, result.status(),
                result.error() == null ? "" : result.error().code());
        assertFalse(result.artifacts().isEmpty(), "Python worker must return an Artifact reference");
        assertFalse(result.evidence().isEmpty(), "Python worker must return an Evidence reference");
        assertEquals(result, adapter.result(RUN), "result reads must be idempotent");

        List<AgentAdapter.AdapterEvent> completed = adapter.events(RUN,
                new AgentAdapter.EventCursor(started.getLast().cursor().sequence(), ""));
        assertTrue(completed.stream().anyMatch(value ->
                        value.state() == AgentAdapter.AdapterRunState.SUCCEEDED),
                "the independent process result must be observable as a structured event");
        assertTrue(completed.stream().allMatch(value -> RUN.equals(value.envelope().runId())));
        assertTrue(completed.stream().allMatch(value ->
                        value.envelope().traceId() != null && !value.envelope().traceId().isBlank()));
    }

    private Process startWorker(Path pythonRoot, Path script, Path stderr) throws IOException {
        String python = System.getenv("PYTHON");
        if (python == null || python.isBlank()) python = "python";
        ProcessBuilder builder = new ProcessBuilder(python, script.toString(),
                "--port", "0", "--token", token);
        builder.directory(pythonRoot.toFile());
        builder.redirectError(stderr.toFile());
        return builder.start();
    }

    private static JsonObject readReady(Process process) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            assertNotNull(line, "Python worker did not publish a ready line");
            return JsonParser.parseString(line).getAsJsonObject();
        }
    }

    private static AgentAdapter.StartRequest request(Instant now) {
        ExecutorAssignment assignment = new ExecutorAssignment(ASSIGNMENT, ORGANIZATION, PROFILE,
                EXECUTOR, 1, now.minusSeconds(30), now.plus(Duration.ofMinutes(5)));
        AssignmentLease lease = new AssignmentLease(LEASE, ASSIGNMENT, RUN,
                now.minusSeconds(1), now.plus(Duration.ofMinutes(5)), null);
        AgentInstanceRef instance = new AgentInstanceRef(INSTANCE, RUN, PROFILE, ROLE, EXECUTOR);
        return new AgentAdapter.StartRequest(new StableId("start-python-process"), RUN, assignment,
                lease, instance, new AgentAdapter.Budget(30_000L, 4, 1_048_576L),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef(SPACE),
                        new PolicySetRef(POLICY, 1), Set.of("resource.read")),
                Map.of("taskType", "data-processing", "records", "alpha;beta"), now, NODE);
    }

    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("aios-sdk-python"))) return current;
            current = current.getParent();
        }
        throw new IllegalStateException("repository root with aios-sdk-python was not found");
    }
}
