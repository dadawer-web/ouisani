package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline proof for the governed Slurm submission boundary.  No sbatch,
 * Slurm cluster, SSH host, network or provider is contacted.
 */
class SlurmExecutorCanonicalBoundaryTest {

    @Test
    void legacyExecuteAndSubmitFailClosedBeforeRunner(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);

        RemoteResult execute = executor.execute(
                config(), "echo must-not-run", tempDir.getAbsolutePath());

        assertFalse(execute.success());
        assertTrue(execute.errorMessage().contains("slurm_requires_governed_executor"));
        assertThrows(RemoteJobException.class,
                () -> executor.submit(config(), "echo must-not-run", tempDir.getAbsolutePath()));
        assertEquals(0, runner.starts.get());
        assertTrue(runner.commands.isEmpty());
    }

    @Test
    void governedSubmitUsesFixedSbatchArgvAndConsumesTokenOnce(@TempDir File tempDir)
            throws Exception {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmSubmitTool.Input input = new GovernedSlurmSubmitTool.Input(
                config(), "python worker.py --epochs 2", tempDir.getAbsolutePath());
        ActionEnvelope action = action(input, "action-slurm", "key-slurm");

        GovernedToolExecutor.ExecutionResult result = governed(executor, action, input);

        assertTrue(result.success());
        assertTrue(result.executed());
        assertTrue(result.output() instanceof GovernedSlurmSubmitTool.Output);
        assertEquals(1, runner.starts.get());
        assertEquals("sbatch", runner.commands.getFirst().getFirst());
        assertEquals("--parsable", runner.commands.getFirst().get(1));
        assertEquals(3, runner.commands.getFirst().size());
        assertTrue(runner.scriptExistedDuringRun, "script exists while runner is invoked");
        assertTrue(runner.capturedScript.contains("#SBATCH --partition=gpu"));
        assertTrue(runner.capturedScript.trim().endsWith("python worker.py --epochs 2"));
        assertTrue(result.output().toText().contains("\"jobId\":\"12345\""));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.commands.getFirst(), null, null, 60, runner.lastToken.get());
        assertEquals("slurm_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void serializedInputContainsFingerprintsNotScriptPathsOrEnvironmentSecrets(@TempDir File tempDir) {
        GovernedSlurmSubmitTool.Input input = new GovernedSlurmSubmitTool.Input(
                new RemoteExecutorConfig(
                        "slurm", null, 22, null, "/private/key", "/known/hosts",
                        "login.cluster", "gpu", 30, 4, 1, "/remote/work",
                        null, null, null, "slurm-secret", "team", 60,
                        Map.of("PRIVATE_TOKEN", "secret-value")),
                "python private-worker.py --token secret-value", tempDir.getAbsolutePath());

        String json = input.toJson();

        assertTrue(json.contains("configDigest"));
        assertTrue(json.contains("commandDigest"));
        assertTrue(json.contains("workingDirDigest"));
        assertFalse(json.contains("private-worker.py"));
        assertFalse(json.contains(tempDir.getAbsolutePath()));
        assertFalse(json.contains("/private/key"));
        assertFalse(json.contains("secret-value"));
    }

    @Test
    void remoteSubmitUsesGovernedSshBoundary(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmSubmitTool.Input input = new GovernedSlurmSubmitTool.Input(
                remoteConfig(), "echo remote-slurm", tempDir.getAbsolutePath());
        ActionEnvelope action = action(input, "action-slurm-remote", "key-slurm-remote");

        GovernedToolExecutor.ExecutionResult result = governed(executor, action, input);

        assertTrue(result.success());
        assertEquals(1, runner.starts.get());
        List<String> command = runner.commands.getFirst();
        assertEquals("ssh", command.getFirst());
        assertTrue(command.getLast().contains("sbatch --parsable"));
        assertTrue(command.getLast().contains("echo remote-slurm"));
        assertTrue(command.contains("-i"));
    }

    @Test
    void legacyPollFailsClosedBeforeSacct() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        RemoteJobSnapshot snapshot = executor.poll(
                config(), new RemoteJobHandle("12345", "slurm", 1L));

        assertEquals(RemoteJobStatus.UNKNOWN, snapshot.status());
        assertEquals("slurm_requires_governed_executor", snapshot.stderr());
        assertEquals(0, runner.starts.get());
    }

    @Test
    void governedPollUsesFixedJobIdArgvAndConsumesTokenOnce() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmPollTool.Input input = new GovernedSlurmPollTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L));
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-slurm", "workflow-slurm", "run-slurm", "trace-slurm", "agent-slurm",
                "parent-slurm", "delegation-slurm", "node-slurm", 1, "slurm_poll", "read",
                "slurm://job/12345", input.toJson(), "action-slurm-poll", "key-slurm-poll",
                "executor-slurm", "policy-slurm", "approval-slurm");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmPollTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output() instanceof GovernedSlurmPollTool.Output);
        assertEquals(RemoteJobStatus.RUNNING,
                ((GovernedSlurmPollTool.Output) result.output()).snapshot().status());
        assertEquals(1, runner.starts.get());
        assertEquals("sh", runner.commands.getFirst().getFirst());
        assertTrue(runner.commands.getFirst().get(2).contains("sacct -j 12345"));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.commands.getFirst(), null, null, 60, runner.lastToken.get());
        assertEquals("slurm_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void legacyCancelFailsClosedBeforeScancel() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);

        RemoteResult result = executor.cancel(
                config(), new RemoteJobHandle("12345", "slurm", 1L));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("slurm_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
        assertTrue(runner.commands.isEmpty());
    }

    @Test
    void governedCancelUsesFixedScancelArgvAndConsumesTokenOnce(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmCancelTool.Input input = new GovernedSlurmCancelTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-cancel", "key-slurm-cancel",
                "slurm_cancel", "slurm://job/12345");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCancelTool(executor), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output() instanceof GovernedSlurmCancelTool.Output);
        assertTrue(result.output().success());
        assertEquals(1, runner.starts.get());
        assertEquals(List.of("scancel", "12345"), runner.commands.getFirst());
        assertTrue(result.output().toText().contains("\"cancelled\":true"));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.commands.getFirst(), null, null, 30, runner.lastToken.get());
        assertEquals("slurm_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void invalidCancelJobIdIsRejectedBeforeRunnerAndInputIsRedacted() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        String maliciousJobId = "12345; touch should-not-run";
        GovernedSlurmCancelTool.Input input = new GovernedSlurmCancelTool.Input(
                config(), new RemoteJobHandle(maliciousJobId, "slurm", 1L),
                "C:\\private\\slurm-work");
        String inputJson = input.toJson();
        assertFalse(inputJson.contains(maliciousJobId));
        assertFalse(inputJson.contains("should-not-run"));

        ActionEnvelope action = action(inputJson, "action-slurm-cancel-invalid",
                "key-slurm-cancel-invalid", "slurm_cancel", "slurm://job/invalid");
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCancelTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertFalse(result.success());
        assertFalse(result.output().success());
        assertEquals(0, runner.starts.get());
    }

    @Test
    void governedRemoteCancelUsesSshBoundaryAndDoesNotExposeCredential() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmCancelTool.Input input = new GovernedSlurmCancelTool.Input(
                remoteConfig(), new RemoteJobHandle("12345", "slurm", 1L),
                "/remote/work");
        String inputJson = input.toJson();
        ActionEnvelope action = action(inputJson, "action-slurm-cancel-remote",
                "key-slurm-cancel-remote", "slurm_cancel", "slurm://job/12345");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCancelTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output().success());
        assertEquals(1, runner.starts.get());
        List<String> command = runner.commands.getFirst();
        assertEquals("ssh", command.getFirst());
        assertTrue(command.getLast().contains("scancel 12345"));
        assertTrue(command.contains("-i"));
        assertFalse(inputJson.contains("/private/key"));
        assertFalse(inputJson.contains("known/hosts"));
    }

    @Test
    void legacyRetrieveFailsClosedBeforeOutputReadOrCleanup() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);

        RemoteResult result = executor.retrieve(
                config(), new RemoteJobHandle("12345", "slurm", 1L));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("slurm_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
        assertTrue(runner.commands.isEmpty());
    }

    @Test
    void governedOutputUsesOneFixedReadCommandAndReturnsImmediateSensitiveBody(
            @TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmOutputTool.Input input = new GovernedSlurmOutputTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-output", "key-slurm-output",
                "slurm_output", "slurm://job/12345");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmOutputTool(executor), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output() instanceof GovernedSlurmOutputTool.Output);
        assertTrue(result.output().success());
        assertTrue(result.output().sensitive());
        assertEquals(1, runner.starts.get(), "stdout/stderr must share one token boundary");
        List<String> command = runner.commands.getFirst();
        assertEquals("sh", command.getFirst());
        assertTrue(command.get(2).contains("cat slurm-12345.out"));
        assertTrue(command.get(2).contains("cat slurm-12345.err"));
        assertTrue(command.get(2).contains("AIOS_SLURM_OUTPUT_SEPARATOR"));
        assertTrue(result.output().toText().contains("sensitive-slurm-output"));
        assertTrue(result.output().toText().contains("sensitive-slurm-error"));
    }

    @Test
    void invalidOutputJobIdIsRejectedBeforeRunnerAndInputIsRedacted() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        String maliciousJobId = "12345; touch should-not-run";
        GovernedSlurmOutputTool.Input input = new GovernedSlurmOutputTool.Input(
                config(), new RemoteJobHandle(maliciousJobId, "slurm", 1L),
                "C:\\private\\slurm-work");
        String inputJson = input.toJson();
        assertFalse(inputJson.contains(maliciousJobId));
        assertFalse(inputJson.contains("should-not-run"));

        ActionEnvelope action = action(inputJson, "action-slurm-output-invalid",
                "key-slurm-output-invalid", "slurm_output", "slurm://job/invalid");
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmOutputTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertFalse(result.success());
        assertFalse(result.output().success());
        assertEquals(0, runner.starts.get());
    }

    @Test
    void durableLedgerOmitsOutputBodyAndRejectsSensitiveReplayAfterRestart(@TempDir File tempDir) {
        File database = tempDir.toPath().resolve("control-slurm-output.db").toFile();
        GovernedSlurmOutputTool.Input input = new GovernedSlurmOutputTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-output-durable",
                "key-slurm-output-durable", "slurm_output", "slurm://job/12345");

        CapturingRunner firstRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmOutputTool(new SlurmExecutor(firstRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        ActionLedgerRepository firstLedger = ledger(database);
        var stored = firstLedger.findByActionId(
                new StableId("org-slurm"), new StableId("run-slurm"),
                "action-slurm-output-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-slurm", stored.organizationId().value());
        assertEquals("run-slurm", stored.runId().value());
        assertEquals("node-slurm", stored.nodeRunId().value());
        assertEquals("agent-slurm", stored.agentInstanceId().value());
        assertEquals("executor-slurm", stored.executorId().value());
        assertEquals("delegation-slurm", stored.delegationId().value());
        assertEquals("policy-slurm", stored.policyDecisionId().value());
        assertEquals("approval-slurm", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        CapturingRunner restartedRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmOutputTool(new SlurmExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertFalse(replay.executed());
        assertEquals(0, restartedRunner.starts.get());
    }

    @Test
    void legacyCleanupFailsClosedBeforeFileOrRemoteDeletion() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);

        RemoteResult result = executor.cleanup(
                config(), new RemoteJobHandle("12345", "slurm", 1L));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("slurm_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
        assertTrue(runner.commands.isEmpty());
    }

    @Test
    void governedCleanupUsesOneFixedDeleteCommandAndConsumesTokenOnce(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmCleanupTool.Input input = new GovernedSlurmCleanupTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-cleanup", "key-slurm-cleanup",
                "slurm_cleanup", "slurm://job/12345");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCleanupTool(executor), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output() instanceof GovernedSlurmCleanupTool.Output);
        assertTrue(result.output().success());
        assertEquals(1, runner.starts.get());
        assertEquals("sh", runner.commands.getFirst().getFirst());
        assertTrue(runner.commands.getFirst().get(2)
                .contains("rm -f slurm-12345.out slurm-12345.err"));
        assertTrue(result.output().toText().contains("\"cleaned\":true"));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.commands.getFirst(), null, null, 30, runner.lastToken.get());
        assertEquals("slurm_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void invalidCleanupJobIdIsRejectedBeforeRunnerAndInputIsRedacted() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        String maliciousJobId = "12345; touch should-not-run";
        GovernedSlurmCleanupTool.Input input = new GovernedSlurmCleanupTool.Input(
                config(), new RemoteJobHandle(maliciousJobId, "slurm", 1L),
                "C:\\private\\slurm-work");
        String inputJson = input.toJson();
        assertFalse(inputJson.contains(maliciousJobId));
        assertFalse(inputJson.contains("should-not-run"));

        ActionEnvelope action = action(inputJson, "action-slurm-cleanup-invalid",
                "key-slurm-cleanup-invalid", "slurm_cleanup", "slurm://job/invalid");
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCleanupTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertFalse(result.success());
        assertFalse(result.output().success());
        assertEquals(0, runner.starts.get());
    }

    @Test
    void governedRemoteCleanupUsesSshBoundary() {
        CapturingRunner runner = new CapturingRunner();
        SlurmExecutor executor = new SlurmExecutor(runner);
        GovernedSlurmCleanupTool.Input input = new GovernedSlurmCleanupTool.Input(
                remoteConfig(), new RemoteJobHandle("12345", "slurm", 1L),
                "/remote/work");
        ActionEnvelope action = action(input.toJson(), "action-slurm-cleanup-remote",
                "key-slurm-cleanup-remote", "slurm_cleanup", "slurm://job/12345");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(
                        action, new GovernedSlurmCleanupTool(executor), input,
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.output().success());
        assertEquals(1, runner.starts.get());
        List<String> command = runner.commands.getFirst();
        assertEquals("ssh", command.getFirst());
        assertTrue(command.getLast().contains("rm -f slurm-12345.out slurm-12345.err"));
        assertTrue(command.contains("-i"));
    }

    @Test
    void durableLedgerReplaysCleanupAckAndPreservesCanonicalReferences(@TempDir File tempDir) {
        File database = tempDir.toPath().resolve("control-slurm-cleanup.db").toFile();
        GovernedSlurmCleanupTool.Input input = new GovernedSlurmCleanupTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-cleanup-durable",
                "key-slurm-cleanup-durable", "slurm_cleanup", "slurm://job/12345");

        CapturingRunner firstRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmCleanupTool(new SlurmExecutor(firstRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        ActionLedgerRepository firstLedger = ledger(database);
        var stored = firstLedger.findByActionId(
                new StableId("org-slurm"), new StableId("run-slurm"),
                "action-slurm-cleanup-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-slurm", stored.organizationId().value());
        assertEquals("run-slurm", stored.runId().value());
        assertEquals("node-slurm", stored.nodeRunId().value());
        assertEquals("agent-slurm", stored.agentInstanceId().value());
        assertEquals("executor-slurm", stored.executorId().value());
        assertEquals("delegation-slurm", stored.delegationId().value());
        assertEquals("policy-slurm", stored.policyDecisionId().value());
        assertEquals("approval-slurm", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertTrue(stored.resultSummary().contains("12345"));

        CapturingRunner restartedRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmCleanupTool(new SlurmExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertTrue(replay.output().toText().contains("12345"));
        assertEquals(0, restartedRunner.starts.get());
    }

    @Test
    void durableLedgerReplaysCancelAndPreservesCanonicalReferences(@TempDir File tempDir) {
        File database = tempDir.toPath().resolve("control-slurm-cancel.db").toFile();
        GovernedSlurmCancelTool.Input input = new GovernedSlurmCancelTool.Input(
                config(), new RemoteJobHandle("12345", "slurm", 1L),
                tempDir.getAbsolutePath());
        ActionEnvelope action = action(input.toJson(), "action-slurm-cancel-durable",
                "key-slurm-cancel-durable", "slurm_cancel", "slurm://job/12345");

        CapturingRunner firstRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmCancelTool(new SlurmExecutor(firstRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        ActionLedgerRepository firstLedger = ledger(database);
        var stored = firstLedger.findByActionId(
                new StableId("org-slurm"), new StableId("run-slurm"),
                "action-slurm-cancel-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-slurm", stored.organizationId().value());
        assertEquals("run-slurm", stored.runId().value());
        assertEquals("node-slurm", stored.nodeRunId().value());
        assertEquals("agent-slurm", stored.agentInstanceId().value());
        assertEquals("executor-slurm", stored.executorId().value());
        assertEquals("delegation-slurm", stored.delegationId().value());
        assertEquals("policy-slurm", stored.policyDecisionId().value());
        assertEquals("approval-slurm", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertTrue(stored.resultSummary().contains("12345"));

        CapturingRunner restartedRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmCancelTool(new SlurmExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertTrue(replay.output().toText().contains("12345"));
        assertEquals(0, restartedRunner.starts.get());
    }

    @Test
    void durableLedgerKeepsCanonicalReferencesAndReplaysJobReferenceWithoutSecondSubmit(
            @TempDir File tempDir) {
        File database = tempDir.toPath().resolve("control-slurm.db").toFile();
        GovernedSlurmSubmitTool.Input input = new GovernedSlurmSubmitTool.Input(
                config(), "python durable.py", tempDir.getAbsolutePath());
        ActionEnvelope action = action(input, "action-slurm-durable", "key-slurm-durable");

        CapturingRunner firstRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmSubmitTool(new SlurmExecutor(firstRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        ActionLedgerRepository firstLedger = ledger(database);
        var stored = firstLedger.findByActionId(
                new StableId("org-slurm"), new StableId("run-slurm"),
                "action-slurm-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-slurm", stored.organizationId().value());
        assertEquals("run-slurm", stored.runId().value());
        assertEquals("node-slurm", stored.nodeRunId().value());
        assertEquals("agent-slurm", stored.agentInstanceId().value());
        assertEquals("executor-slurm", stored.executorId().value());
        assertEquals("delegation-slurm", stored.delegationId().value());
        assertEquals("policy-slurm", stored.policyDecisionId().value());
        assertEquals("approval-slurm", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertTrue(stored.resultSummary().contains("12345"));

        CapturingRunner restartedRunner = new CapturingRunner();
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), ledger(database)).execute(
                        action, new GovernedSlurmSubmitTool(new SlurmExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertTrue(replay.output().toText().contains("12345"));
        assertEquals(0, restartedRunner.starts.get());
    }

    private static RemoteExecutorConfig config() {
        return new RemoteExecutorConfig(
                "slurm", null, 22, null, null, null,
                null, "gpu", 30, 4, 1, "/work",
                null, null, null, null, null, 60,
                Map.of("SAFE_FLAG", "enabled"));
    }

    private static RemoteExecutorConfig remoteConfig() {
        return new RemoteExecutorConfig(
                "slurm", null, 2222, "researcher", "/private/key", "/known/hosts",
                "login.cluster", "gpu", 30, 4, 1, "/remote/work",
                null, null, null, null, null, 60,
                Map.of("SAFE_FLAG", "enabled"));
    }

    private static ActionEnvelope action(GovernedSlurmSubmitTool.Input input,
                                         String actionId, String idempotencyKey) {
        return action(input.toJson(), actionId, idempotencyKey, "slurm_submit", "slurm://configured");
    }

    private static ActionEnvelope action(String parametersJson, String actionId,
                                         String idempotencyKey, String toolName, String target) {
        return ActionEnvelope.forTool(
                "org-slurm", "workflow-slurm", "run-slurm", "trace-slurm", "agent-slurm",
                "parent-slurm", "delegation-slurm", "node-slurm", 1, toolName, "execute",
                target, parametersJson, actionId, idempotencyKey,
                "executor-slurm", "policy-slurm", "approval-slurm");
    }

    private static GovernedToolExecutor.ExecutionResult governed(
            SlurmExecutor executor, ActionEnvelope action, GovernedSlurmSubmitTool.Input input) {
        return new GovernedToolExecutor(ActionGate.instance()).execute(
                action, new GovernedSlurmSubmitTool(executor), input,
                new ToolContext(action.agentId(), null, input.workingDir()), allowingChecker());
    }

    private static ActionLedgerRepository ledger(File database) {
        return new ActionLedgerRepository(new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(database.toPath())));
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("slurm boundary fixture", "test");
            }
        };
    }

    private static final class CapturingRunner implements GovernedCommandRunner {
        private final AtomicInteger starts = new AtomicInteger();
        private final List<List<String>> commands = new ArrayList<>();
        private final AtomicReference<GovernedExecutionToken> lastToken = new AtomicReference<>();
        private String capturedScript = "";
        private java.nio.file.Path scriptPath;
        private boolean scriptExistedDuringRun;

        @Override
        public CommandResult run(List<String> command, Map<String, String> env,
                                 File workingDir, long timeoutSeconds) {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            if (!command.isEmpty() && "sbatch".equals(command.getFirst()) && command.size() >= 3) {
                scriptPath = java.nio.file.Path.of(command.get(2));
                scriptExistedDuringRun = Files.exists(scriptPath);
                try {
                    capturedScript = Files.readString(scriptPath);
                } catch (Exception ignored) {
                    capturedScript = "";
                }
            }
            if (!command.isEmpty() && "sh".equals(command.getFirst())
                    && command.size() >= 3 && command.get(2).contains("sacct")) {
                return CommandResult.ok("12345\n");
            }
            if (!command.isEmpty() && "sh".equals(command.getFirst())
                    && command.size() >= 3
                    && command.get(2).contains("AIOS_SLURM_OUTPUT_SEPARATOR")) {
                return CommandResult.ok(
                        "sensitive-slurm-output\nAIOS_SLURM_OUTPUT_SEPARATOR\n"
                                + "sensitive-slurm-error\n");
            }
            return CommandResult.ok("12345\n");
        }

        @Override
        public CommandResult runGoverned(List<String> command, Map<String, String> env,
                                         File workingDir, long timeoutSeconds,
                                         GovernedExecutionToken token) {
            lastToken.set(token);
            if (token == null || !token.consume()) {
                return new CommandResult(-1, "", "slurm_requires_governed_executor", false);
            }
            return run(command, env, workingDir, timeoutSeconds);
        }
    }
}
