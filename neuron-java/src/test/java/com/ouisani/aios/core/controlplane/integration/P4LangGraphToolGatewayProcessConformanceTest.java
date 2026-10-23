package com.ouisani.aios.core.controlplane.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.conformance.ConformanceCase;
import com.ouisani.aios.sdk.v1.conformance.ConformanceLevel;
import com.ouisani.aios.sdk.v1.conformance.ConformanceReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Process conformance for the explicit LangGraph governed-tool operation.
 *
 * <p>The Python worker is a separate process and the Java side is the real
 * shaded Neuron application.  The only action leaf exposed by this fixture is
 * a deterministic read acknowledgement; all authorization, idempotency and
 * evidence facts are owned by the Neuron process and its temporary SQLite
 * database.</p>
 */
class P4LangGraphToolGatewayProcessConformanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ORG = "org-langgraph-process";
    private static final String RUN = "run-langgraph-process";
    private static final String NODE = "node-langgraph-process";
    private static final String PROFILE = "profile-langgraph-process";
    private static final String ROLE = "role-langgraph-process";
    private static final String PARENT = "instance-langgraph-process-parent";
    private static final String CHILD = "instance-langgraph-process-child";
    private static final String LEAF = "instance-langgraph-process-leaf";
    private static final String EXECUTOR = "executor-langgraph-process";
    private static final String DELEGATION_ROOT = "delegation-langgraph-process-root";
    private static final String DELEGATION = "delegation-langgraph-process";
    private static final String ASSIGNMENT = "assignment-langgraph-process";
    private static final String SPACE = "space-langgraph-process";
    private static final String POLICY_SET = "policy-langgraph-process";
    private static final String DECISION = "decision-langgraph-process";
    private static final String ACTION = "action-langgraph-process-read";
    private static final String IDEMPOTENCY = "idem-langgraph-process-read";
    private static final String TOOL = "langgraph.safe_action";
    private static final String WORKFLOW = "workflow-langgraph-process";
    private static final String TRACE = "trace-action-" + RUN;
    private static final String TARGET = "resource://langgraph-safe";

    @TempDir
    Path tempDir;

    private Process server;
    private Path serverLog;
    private String secret;
    private int port;
    private Path dataRoot;
    private SqliteConnectionFactory database;
    private Instant requestedAt;

    @Test
    void independentPythonWorkerUsesRealNeuronActionLedgerAndEvidenceBoundary()
            throws Exception {
        assertEquals(21, Runtime.version().feature(),
                "process conformance must run on Java 21");

        Path repository = repositoryRoot();
        Path runtimeClasses = repository.resolve("neuron-java/target/classes");
        Path worker = repository.resolve("aios-sdk-python/tests/langgraph_tool_process_worker.py");
        // Launch the just-compiled application class path.  Surefire does
        // not rebuild the shaded release jar, so requiring target/aios.jar
        // here could exercise stale production code from a prior build.
        assertTrue(Files.isDirectory(runtimeClasses), "compile Neuron before this test");
        assertTrue(Files.isRegularFile(worker), "LangGraph process worker is missing");

        requestedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        secret = "langgraph-process-" + UUID.randomUUID();
        port = freePort();
        dataRoot = tempDir.resolve("neuron-data");
        serverLog = tempDir.resolve("neuron-process.log");

        startServer(runtimeClasses);
        Path databasePath = dataRoot.resolve("var/db/memory/aios-memory.sqlite3");
        database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath));
        // Startup owns migration.  This call only verifies the same database
        // can be opened by a second process participant; it does not create a
        // second schema or a test-only database.
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedCanonicalFacts();

        WorkerResult first = runWorker(worker, null);
        assertWorkerSucceeded(first, "governed action completed");
        assertLedgerAndEvidence();

        WorkerResult duplicate = runWorker(worker, null);
        assertWorkerSucceeded(duplicate, "governed action replayed");
        assertEquals("governed action replayed", duplicate.json().path("summary").asText());
        assertLedgerAndEvidence();

        // The host binding is also exercised against the two negative
        // governed probes that a generic framework adapter cannot satisfy:
        // an expired approval and a capability/Tool substitution.
        expireApproval();
        WorkerResult expiredApproval = runWorker(worker, null);
        assertEquals(0, expiredApproval.exitCode(), expiredApproval.output());
        assertEquals("REJECTED", expiredApproval.json().path("status").asText());
        assertEquals("APPROVAL_INVALID", expiredApproval.json().path("reasonCode").asText());
        assertEquals(0, expiredApproval.json().path("evidenceCount").asInt());
        assertLedgerAndEvidence();

        WorkerResult bindingTampered = runWorker(worker, null, null,
                "neuron.langgraph.unbound.v1", null);
        assertEquals(0, bindingTampered.exitCode(), bindingTampered.output());
        assertEquals("REJECTED", bindingTampered.json().path("status").asText());
        assertEquals("HOST_TOOL_BINDING_MISMATCH", bindingTampered.json().path("reasonCode").asText());
        assertLedgerAndEvidence();

        writeGovernedBindingReport(requestedAt);

        // A real process restart must retain the completed Ledger and Evidence
        // rows, but the startup boundary invalidates old Delegation/Approval
        // grants.  Reusing the old request therefore fails closed and cannot
        // execute or fabricate a new result.
        restartServer(runtimeClasses);
        assertLedgerAndEvidence();
        WorkerResult staleAuthorization = runWorker(worker, null);
        assertEquals(0, staleAuthorization.exitCode(), staleAuthorization.output());
        assertEquals("REJECTED", staleAuthorization.json().path("status").asText());
        assertTrue(staleAuthorization.json().path("summary").asText()
                .contains("rejected"), staleAuthorization.output());
        assertEquals(0, staleAuthorization.json().path("evidenceCount").asInt());
        assertLedgerAndEvidence();

        // A caller-controlled digest cannot turn the old approval into a new
        // action.  This request is rejected before the host records Action or
        // Result facts, and the process output remains redacted.
        WorkerResult tampered = runWorker(worker, "sha256:" + "0".repeat(64));
        assertEquals(0, tampered.exitCode(), tampered.output());
        assertEquals("REJECTED", tampered.json().path("status").asText());
        assertEquals(0, tampered.json().path("evidenceCount").asInt());
        assertFalse(tampered.output().contains(secret));
        assertFalse(readServerLog().contains(secret));
        assertLedgerAndEvidence();
    }

    @AfterEach
    void stopServer() throws Exception {
        if (server == null || !server.isAlive()) return;
        if (server.getOutputStream() != null) {
            try {
                server.getOutputStream().write("exit\n".getBytes(StandardCharsets.UTF_8));
                server.getOutputStream().flush();
            } catch (IOException ignored) {
                // The process may already have stopped after a failed startup.
            }
        }
        if (!server.waitFor(12, TimeUnit.SECONDS)) {
            server.destroy();
            if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly();
        }
        assertFalse(readServerLog().contains(secret == null ? "\u0000" : secret),
                "process log must not contain the loopback credential");
    }

    private void startServer(Path runtimeClasses) throws Exception {
        Files.createDirectories(dataRoot);
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin",
                isWindows() ? "java.exe" : "java").toString();
        // Surefire's modular launcher may omit the application output from
        // java.class.path.  Put the freshly compiled classes first and retain
        // Surefire's dependency class path after them.
        String surefireClassPath = System.getProperty("surefire.test.class.path");
        if (surefireClassPath == null || surefireClassPath.isBlank()) {
            surefireClassPath = System.getProperty("java.class.path");
        }
        String modulePath = System.getProperty("jdk.module.path", "");
        String classpath = runtimeClasses.toAbsolutePath().normalize()
                + java.io.File.pathSeparator + modulePath
                + java.io.File.pathSeparator + surefireClassPath;
        Path applicationRoot = runtimeClasses.getParent().getParent();
        ProcessBuilder builder = new ProcessBuilder(
                javaExecutable, "--add-modules", "java.net.http,jdk.httpserver", "-cp", classpath,
                "com.ouisani.aios.user.cli.AiosShell", "--profile=local", "--auth-mode=token",
                "--bind-address=127.0.0.1", "--port", Integer.toString(port),
                "--data-root", dataRoot.toString());
        builder.directory(applicationRoot.toFile());
        builder.environment().put("AIOS_GATEWAY_SECRET", secret);
        builder.environment().put("OPENAI_API_KEY", "");
        builder.environment().put("MULTIMODAL_API_KEY", "");
        builder.environment().put("SERPER_API_KEY", "");
        builder.redirectErrorStream(true).redirectOutput(serverLog.toFile());
        server = builder.start();
        waitForHealth();
    }

    private void restartServer(Path runtimeClasses) throws Exception {
        stopServer();
        serverLog = tempDir.resolve("neuron-process-restart.log");
        startServer(runtimeClasses);
    }

    private void waitForHealth() throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI health = URI.create("http://127.0.0.1:" + port + "/api/health");
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        String lastFailure = "not started";
        while (System.nanoTime() < deadline) {
            if (server == null || !server.isAlive()) {
                throw new AssertionError("Neuron exited before health check: " + safeLogTail());
            }
            try {
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(health)
                                .header("Authorization", "Bearer " + secret)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                JsonNode body = JSON.readTree(response.body());
                if (response.statusCode() == 200 && "ok".equals(body.path("status").asText())) {
                    return;
                }
                lastFailure = "HTTP " + response.statusCode();
            } catch (IOException | InterruptedException | RuntimeException failure) {
                lastFailure = failure.getClass().getSimpleName();
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Neuron health timeout (" + lastFailure + "): " + safeLogTail());
    }

    private WorkerResult runWorker(Path worker, String digestOverride) throws Exception {
        return runWorker(worker, digestOverride, null, null, null);
    }

    private WorkerResult runWorker(Path worker, String digestOverride,
                                   String capabilityOverride, String bindingOverride,
                                   String schemaDigestOverride) throws Exception {
        String python = findPython();
        ProcessBuilder builder = new ProcessBuilder(
                python, worker.toString(),
                "http://127.0.0.1:" + port + "/api/v1/adapter/", EXECUTOR);
        builder.directory(worker.getParent().getParent().toFile());
        builder.environment().put("NEURON_LOOPBACK_SECRET", secret);
        builder.environment().put("NEURON_LOOPBACK_REQUESTED_AT",
                requestedAt.toString().replace("+00:00", "Z"));
        if (digestOverride == null) builder.environment().remove("NEURON_LANGGRAPH_ACTION_DIGEST_OVERRIDE");
        else builder.environment().put("NEURON_LANGGRAPH_ACTION_DIGEST_OVERRIDE", digestOverride);
        if (capabilityOverride == null) builder.environment().remove("NEURON_LANGGRAPH_CAPABILITY_OVERRIDE");
        else builder.environment().put("NEURON_LANGGRAPH_CAPABILITY_OVERRIDE", capabilityOverride);
        if (bindingOverride == null) builder.environment().remove("NEURON_LANGGRAPH_BINDING_OVERRIDE");
        else builder.environment().put("NEURON_LANGGRAPH_BINDING_OVERRIDE", bindingOverride);
        if (schemaDigestOverride == null) builder.environment().remove("NEURON_LANGGRAPH_SCHEMA_DIGEST_OVERRIDE");
        else builder.environment().put("NEURON_LANGGRAPH_SCHEMA_DIGEST_OVERRIDE", schemaDigestOverride);
        String currentPythonPath = builder.environment().get("PYTHONPATH");
        String sdkRoot = worker.getParent().getParent().toString();
        builder.environment().put("PYTHONPATH", sdkRoot + (currentPythonPath == null
                ? "" : java.io.File.pathSeparator + currentPythonPath));
        Process process = builder.redirectErrorStream(true).start();
        boolean finished = process.waitFor(90, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
            return new WorkerResult(-1, "worker timeout");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode json = lastJsonLine(output);
        return new WorkerResult(process.exitValue(), output, json);
    }

    private void expireApproval() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE approval_requests SET expires_at = "
                        // Keep the row valid for SQLite's expires_at > created_at
                        // constraint while making it expired at the request time.
                        + (requestedAt.minusMillis(500).toEpochMilli())
                        + " WHERE decision_id = '" + DECISION + "'");
            }
            return null;
        });
    }

    private void writeGovernedBindingReport(Instant runAt) throws IOException {
        List<ConformanceReport.CaseResult> cases = List.of(
                new ConformanceReport.CaseResult(ConformanceCase.GOVERNED_ACTION_GATE, true,
                        "fixed LangGraph host binding reached the real Neuron Action Gate",
                        List.of(new com.ouisani.aios.sdk.v1.StableId("evidence-langgraph-process-read"))),
                new ConformanceReport.CaseResult(ConformanceCase.GOVERNED_APPROVAL_BOUNDARY, true,
                        "expired Approval was rejected before a new Action or Result fact",
                        List.of(new com.ouisani.aios.sdk.v1.StableId("evidence-langgraph-process-approval"))),
                new ConformanceReport.CaseResult(ConformanceCase.GOVERNED_DUPLICATE_ACTION, true,
                        "same action digest replayed the durable Ledger result once",
                        List.of(new com.ouisani.aios.sdk.v1.StableId("evidence-langgraph-process-read"))),
                new ConformanceReport.CaseResult(ConformanceCase.GOVERNED_CAPABILITY_ESCALATION, true,
                        "capability substitution was rejected at the fixed host binding",
                        List.of(new com.ouisani.aios.sdk.v1.StableId("evidence-langgraph-process-binding")))
        );
        ConformanceReport report = new ConformanceReport(
                "python-langgraph-safe-action-host-binding", SchemaVersion.V1_0,
                runAt, runAt.plus(30, ChronoUnit.DAYS), ConformanceLevel.GOVERNED,
                ConformanceLevel.GOVERNED, cases);
        Path reportPath = Path.of("target", "conformance", "p4-06", "langgraph-safe-action.json");
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, report.toJson() + System.lineSeparator(), StandardCharsets.UTF_8);
        assertEquals(ConformanceLevel.GOVERNED, report.certifiedLevel(), report.toHumanSummary());
    }

    private void assertWorkerSucceeded(WorkerResult result, String expectedSummary) {
        String evidence = result.output() + System.lineSeparator() + safeLogTail();
        assertEquals(0, result.exitCode(), evidence);
        assertEquals("SUCCEEDED", result.json().path("status").asText(), evidence);
        assertEquals(expectedSummary, result.json().path("summary").asText());
        assertTrue(result.json().path("evidenceCount").asInt() > 0, evidence);
        assertEquals(EXECUTOR, result.json().path("executor").asText());
        assertFalse(result.output().contains(secret));
    }

    private void assertLedgerAndEvidence() {
        ActionLedgerRepository ledger = new ActionLedgerRepository(database, false);
        var record = ledger.findByActionId(new StableId(ORG), new StableId(RUN), ACTION)
                .orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, record.state());
        assertEquals(1, ledger.findAll(new StableId(ORG), new StableId(RUN)).size());
        AdapterExecutionEvidenceRepository evidence = new AdapterExecutionEvidenceRepository(database);
        var reverse = evidence.findExecutionEvidenceByAction(new StableId(ORG), new StableId(RUN),
                new StableId(ACTION)).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId().value());
        assertEquals(DELEGATION, reverse.action().delegationId().value());
        assertEquals(DECISION, reverse.action().policyDecisionId().value());
        assertEquals(DECISION, reverse.action().approvalId().value());
        assertEquals(ACTION, reverse.result().actionId().value());
        assertEquals(EXECUTOR, reverse.result().executorId().value());
        assertEquals("SUCCEEDED", reverse.result().resultStatus());
    }

    private void seedCanonicalFacts() {
        String digest = ActionEnvelope.digestOf(ORG, WORKFLOW, RUN, TRACE, LEAF, PARENT,
                DELEGATION, NODE, 1, TOOL, "read", TARGET, "{}");
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                long now = requestedAt.toEpochMilli();
                statement.executeUpdate("INSERT INTO organizations(" +
                        "organization_id,name,status,policy_set_id,version,created_at,updated_at) VALUES " +
                        "('" + ORG + "','LangGraph process','ACTIVE','" + POLICY_SET + "',0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO executor_registry(" +
                        "executor_id,adapter_type,protocol_major,protocol_minor,status,governance_level," +
                        "registration_key,registration_fingerprint,observed_at,registered_at,updated_at) VALUES " +
                        "('" + EXECUTOR + "','python-langgraph',1,0,'AVAILABLE','GOVERNED'," +
                        "'registration-langgraph-process','fingerprint-langgraph-process'," + now + "," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO executor_capabilities(" +
                        "executor_id,capability_id,capability_name,schema_major,schema_minor,operations_json,minimum_governance) VALUES " +
                        "('" + EXECUTOR + "','" + TOOL + "','LangGraph safe action',1,0,'[\"read\"]','GOVERNED')");
                statement.executeUpdate("INSERT INTO role_definitions(" +
                        "role_id,organization_id,name,description,capability_requirements_json,version,created_at,updated_at) VALUES " +
                        "('" + ROLE + "','" + ORG + "','LangGraph process role','process conformance','[]',0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO agent_profiles(" +
                        "agent_profile_id,organization_id,role_id,display_name,instructions,memory_scope,active,version,created_at,updated_at) VALUES " +
                        "('" + PROFILE + "','" + ORG + "','" + ROLE + "','LangGraph process profile','test','local',1,0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO executor_assignments(" +
                        "assignment_id,organization_id,agent_profile_id,executor_id,priority,valid_from,valid_until,version,created_at,updated_at) VALUES " +
                        "('" + ASSIGNMENT + "','" + ORG + "','" + PROFILE + "','" + EXECUTOR + "',1," +
                        (now - 60_000) + "," + (now + 3_600_000) + ",0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO resource_spaces(" +
                        "resource_space_id,organization_id,connector_type,root_locator,read_only,write_allowed," +
                        "prohibited_ranges_json,secret_ref,retention_policy,version,created_at,updated_at) VALUES " +
                        "('" + SPACE + "','" + ORG + "','file','" + sql(tempDir.resolve("resource")) +
                        "',1,0,'[]',NULL,'test-retain',0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO policy_sets(" +
                        "policy_set_id,organization_id,policy_version,allowed_operations_json,resource_space_ids_json," +
                        "default_decision,created_at) VALUES ('" + POLICY_SET + "','" + ORG + "',1," +
                        "'[\"" + TOOL + "\"]','[\"" + SPACE + "\"]','DENY'," + now + ")");
                statement.executeUpdate("INSERT INTO mission_specs(" +
                        "mission_id,organization_id,resource_space_id,policy_set_id,policy_version,goal," +
                        "artifact_contract_json,acceptance_conditions_json,status,latest_plan_version," +
                        "confirmed_plan_version,version,created_at,updated_at) VALUES " +
                        "('mission-langgraph-process','" + ORG + "','" + SPACE + "','" + POLICY_SET + "',1," +
                        "'LangGraph governed process','[]','[]','CONFIRMED',1,1,0," + now + "," + now + ")");
                statement.executeUpdate("INSERT INTO plan_versions(mission_id,plan_version,source,nodes_json,created_at) VALUES " +
                        "('mission-langgraph-process',1,'TEMPLATE','[]'," + now + ")");
                statement.executeUpdate("INSERT INTO control_plane_runs(" +
                        "run_id,organization_id,mission_id,plan_version,idempotency_key,status,submitted_at,updated_at) VALUES " +
                        "('" + RUN + "','" + ORG + "','mission-langgraph-process',1,'start-langgraph-process','RUNNING'," +
                        now + "," + now + ")");
                statement.executeUpdate("INSERT INTO run_nodes(run_id,node_id,status,created_at,updated_at) VALUES " +
                        "('" + RUN + "','" + NODE + "','RUNNING'," + now + "," + now + ")");
                for (String instance : List.of(PARENT, CHILD, LEAF)) {
                    statement.executeUpdate("INSERT INTO agent_instances(" +
                            "agent_instance_id,run_id,node_id,agent_profile_id,executor_id,status,created_at,updated_at) VALUES " +
                            "('" + instance + "','" + RUN + "','" + NODE + "','" + PROFILE + "','" +
                            EXECUTOR + "','RUNNING'," + now + "," + now + ")");
                }
            }
            return null;
        });
        issueDelegations();
        seedApprovalFacts(digest);
    }

    private void seedApprovalFacts(String digest) {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                long now = requestedAt.toEpochMilli();
                long expiry = requestedAt.plusSeconds(600).toEpochMilli();
                statement.executeUpdate("INSERT INTO policy_decisions(" +
                        "decision_id,organization_id,run_id,agent_instance_id,delegation_id,policy_set_id," +
                        "policy_version,rule_id,capability,resource_space_id,action_digest,effect,reason," +
                        "human_principal,created_at,expires_at,decided_at) VALUES " +
                        "('" + DECISION + "','" + ORG + "','" + RUN + "','" + LEAF + "','" + DELEGATION + "','" +
                        POLICY_SET + "',1,'rule-langgraph-process','" + TOOL + "','" + SPACE + "','" + digest +
                        "','ALLOW_ONCE','process conformance approval','local-owner'," + (now - 1_000) + "," + expiry + "," + now + ")");
                statement.executeUpdate("INSERT INTO approval_requests(" +
                        "decision_id,organization_id,run_id,agent_instance_id,action_id,action_digest," +
                        "parameter_summary,risk,status,created_at,expires_at,consumed_at) VALUES " +
                        "('" + DECISION + "','" + ORG + "','" + RUN + "','" + LEAF + "','" + ACTION + "','" + digest +
                        "','LangGraph input summary redacted','LOW','ALLOWED_ONCE'," + (now - 1_000) + "," + expiry + ",NULL)");
            }
            return null;
        });
    }

    private void issueDelegations() {
        DelegationLeaseService service = new DelegationLeaseService(database,
                java.time.Clock.systemUTC());
        DelegationResourceScope scope = new DelegationResourceScope(
                new ResourceSpaceRef(new StableId(SPACE)), Set.of(TOOL));
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(new DelegationLeaseService.RootRequest(
                        new StableId(DELEGATION_ROOT), new StableId(ORG), new StableId(RUN),
                        null, new StableId(PARENT), new StableId(CHILD), Set.of(TOOL), scope,
                        DelegationBudget.of(20), requestedAt.minusSeconds(1),
                        requestedAt.plusSeconds(900), "LangGraph process root")).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(new DelegationLeaseService.ChildRequest(
                        new StableId(DELEGATION), new StableId(ORG), new StableId(RUN),
                        new StableId(DELEGATION_ROOT), new StableId(CHILD), new StableId(LEAF),
                        Set.of(TOOL), scope, DelegationBudget.of(10), requestedAt.minusSeconds(1),
                        requestedAt.plusSeconds(600), "LangGraph process child")).outcome());
    }

    private Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isDirectory(current.resolve("aios-sdk-python"))) return current;
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    private String findPython() throws Exception {
        List<String> candidates = List.of(
                System.getenv().getOrDefault("PYTHON", ""), "python", "python3");
        for (String candidate : candidates) {
            if (candidate.isBlank()) continue;
            try {
                Process probe = new ProcessBuilder(candidate, "--version")
                        .redirectErrorStream(true).start();
                if (probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0) return candidate;
            } catch (IOException ignored) {
                // Try the next supported launcher.
            }
        }
        throw new IllegalStateException("Python 3 is required for LangGraph process conformance");
    }

    private int freePort() throws IOException {
        try (java.net.ServerSocket listener = new java.net.ServerSocket(0)) {
            listener.setReuseAddress(true);
            return listener.getLocalPort();
        }
    }

    private JsonNode lastJsonLine(String output) throws IOException {
        String[] lines = output.trim().split("\\R");
        for (int index = lines.length - 1; index >= 0; index--) {
            String line = lines[index].trim();
            if (!line.isBlank() && line.startsWith("{")) return JSON.readTree(line);
        }
        throw new AssertionError("worker did not print a JSON result: " + output);
    }

    private String readServerLog() {
        try {
            return Files.exists(serverLog) ? Files.readString(serverLog) : "";
        } catch (IOException failure) {
            return "<log unavailable>";
        }
    }

    private String safeLogTail() {
        String log = readServerLog();
        if (secret != null && !secret.isBlank()) log = log.replace(secret, "[REDACTED]");
        String[] lines = log.split("\\R");
        int from = Math.max(0, lines.length - 15);
        return String.join(System.lineSeparator(), java.util.Arrays.copyOfRange(lines, from, lines.length));
    }

    private static String sql(Path value) {
        return value.toAbsolutePath().normalize().toString().replace("'", "''");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private record WorkerResult(int exitCode, String output, JsonNode json) {
        private WorkerResult(int exitCode, String output) throws IOException {
            this(exitCode, output, JSON.readTree("{}"));
        }
    }
}
