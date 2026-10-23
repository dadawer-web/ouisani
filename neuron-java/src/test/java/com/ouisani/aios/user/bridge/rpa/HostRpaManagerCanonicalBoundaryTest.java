package com.ouisani.aios.user.bridge.rpa;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exact boundary proof for the host window Process leaf. */
class HostRpaManagerCanonicalBoundaryTest {

    private HostRpaManager manager;
    private SecurityToken issuedToken;

    @AfterEach
    void revokeTestToken() {
        if (manager != null && issuedToken != null) {
            manager.revokeToken(issuedToken);
        }
    }

    @Test
    void legacyCloseWindowDoesNotInvokeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        manager = testManager(hostCommands);

        assertFalse(manager.closeWindow(null, "must-not-close"));
        assertEquals(0, hostCommands.get());
    }

    @Test
    void governedCloseRequiresMarkerBeforeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        manager = testManager(hostCommands);
        issuedToken = manager.issueSysAdminToken("rpa-boundary-test");

        assertFalse(manager.closeWindowGoverned(issuedToken, "must-not-close", null));
        assertEquals(0, hostCommands.get());

        assertFalse(manager.closeWindowGoverned(issuedToken, "   ", null));
        assertEquals(0, hostCommands.get());
    }

    @Test
    void governedCloseStillRequiresTheExistingSysAdminToken() {
        AtomicInteger hostCommands = new AtomicInteger();
        manager = testManager(hostCommands);

        assertThrows(PermissionDeniedException.class,
                () -> manager.closeWindowGoverned(
                        new SecurityToken("rpa-user", SecurityToken.Capability.USER),
                        "must-not-close", null));
        assertEquals(0, hostCommands.get());
    }

    @Test
    void durableGovernedCloseUsesCanonicalLedgerAndDoesNotRepeatProcess(@TempDir Path directory)
            throws Exception {
        AtomicInteger processStarts = new AtomicInteger();
        manager = new HostRpaManager(null, null, null, null, null, command -> {
            processStarts.incrementAndGet();
            assertEquals(List.of("wmctrl", "-c", "Editor"), command);
            return new FinishedProcess(0);
        }, false);
        issuedToken = manager.issueSysAdminToken("rpa-durable-boundary-test");

        CloseInput input = new CloseInput("Editor");
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-rpa", "workflow-rpa", "run-rpa", "trace-rpa", "agent-rpa", null,
                "delegation-rpa", "node-rpa", 1, "computer_use", "execute",
                "window://editor", input.toJson(), "action-rpa", "key-rpa",
                "executor-rpa", "policy-rpa", "approval-rpa");
        Tool<CloseInput> tool = closeTool(action);
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-rpa"), new StableId("run-rpa"), "action-rpa").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-rpa", stored.organizationId().value());
        assertEquals("run-rpa", stored.runId().value());
        assertEquals("node-rpa", stored.nodeRunId().value());
        assertEquals("agent-rpa", stored.agentInstanceId().value());
        assertEquals("executor-rpa", stored.executorId().value());
        assertEquals("delegation-rpa", stored.delegationId().value());
        assertEquals("policy-rpa", stored.policyDecisionId().value());
        assertEquals("approval-rpa", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, processStarts.get(), "completed close action must not run wmctrl twice");
    }

    @Test
    void legacyActivateWindowDoesNotInvokeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands);

        assertFalse(manager.activateWindow(null, "must-not-activate"));
        assertEquals(0, activationCommands.get());
    }

    @Test
    void governedActivateRequiresMarkerBeforeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands);
        issuedToken = manager.issueSysAdminToken("rpa-activate-boundary-test");

        assertFalse(manager.activateWindowGoverned(issuedToken, "must-not-activate", null));
        assertEquals(0, activationCommands.get());

        assertFalse(manager.activateWindowGoverned(issuedToken, "   ", null));
        assertEquals(0, activationCommands.get());
    }

    @Test
    void durableGovernedActivateUsesCanonicalLedgerAndDoesNotRepeatProcess(@TempDir Path directory)
            throws Exception {
        AtomicInteger processStarts = new AtomicInteger();
        manager = new HostRpaManager(null, null, null, null, null, command -> {
            processStarts.incrementAndGet();
            assertEquals(List.of("wmctrl", "-a", "Editor"), command);
            return new FinishedProcess(0);
        }, false);
        issuedToken = manager.issueSysAdminToken("rpa-activate-durable-boundary-test");

        ActivateInput input = new ActivateInput("Editor");
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-rpa", "workflow-rpa", "run-rpa-activate", "trace-rpa-activate",
                "agent-rpa-activate", null, "delegation-rpa-activate", "node-rpa-activate", 1,
                "computer_use", "execute", "window://editor", input.toJson(),
                "action-rpa-activate", "key-rpa-activate", "executor-rpa-activate",
                "policy-rpa-activate", "approval-rpa-activate");
        Tool<ActivateInput> tool = activateTool();
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-rpa"), new StableId("run-rpa-activate"),
                "action-rpa-activate").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-rpa", stored.organizationId().value());
        assertEquals("run-rpa-activate", stored.runId().value());
        assertEquals("node-rpa-activate", stored.nodeRunId().value());
        assertEquals("agent-rpa-activate", stored.agentInstanceId().value());
        assertEquals("executor-rpa-activate", stored.executorId().value());
        assertEquals("delegation-rpa-activate", stored.delegationId().value());
        assertEquals("policy-rpa-activate", stored.policyDecisionId().value());
        assertEquals("approval-rpa-activate", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, processStarts.get(), "completed activation must not run wmctrl twice");
    }

    @Test
    void legacyListWindowsDoesNotInvokeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands);

        assertTrue(manager.listWindows(null).contains("governance_context_required"));
        assertEquals(0, listCommands.get());
    }

    @Test
    void governedListWindowsRequiresMarkerBeforeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands);
        issuedToken = manager.issueSysAdminToken("rpa-list-boundary-test");

        assertTrue(manager.listWindowsGoverned(issuedToken, null)
                .contains("governance_token_missing_or_reused"));
        assertEquals(0, listCommands.get());
    }

    @Test
    void durableGovernedListUsesCanonicalLedgerAndDoesNotRepeatProcess(@TempDir Path directory)
            throws Exception {
        AtomicInteger processStarts = new AtomicInteger();
        manager = new HostRpaManager(null, null, null, null, null, command -> {
            processStarts.incrementAndGet();
            assertEquals(List.of("wmctrl", "-l", "-p"), command);
            return new FinishedProcess(0);
        }, false);
        issuedToken = manager.issueSysAdminToken("rpa-list-durable-boundary-test");

        ListInput input = new ListInput();
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-rpa", "workflow-rpa", "run-rpa-list", "trace-rpa-list", "agent-rpa-list", null,
                "delegation-rpa-list", "node-rpa-list", 1, "computer_use", "execute",
                "desktop://windows", input.toJson(), "action-rpa-list", "key-rpa-list",
                "executor-rpa-list", "policy-rpa-list", "approval-rpa-list");
        Tool<ListInput> tool = listTool();
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-rpa"), new StableId("run-rpa-list"), "action-rpa-list").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-rpa", stored.organizationId().value());
        assertEquals("run-rpa-list", stored.runId().value());
        assertEquals("node-rpa-list", stored.nodeRunId().value());
        assertEquals("agent-rpa-list", stored.agentInstanceId().value());
        assertEquals("executor-rpa-list", stored.executorId().value());
        assertEquals("delegation-rpa-list", stored.delegationId().value());
        assertEquals("policy-rpa-list", stored.policyDecisionId().value());
        assertEquals("approval-rpa-list", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, processStarts.get(), "completed window-list action must not run wmctrl twice");
    }

    @Test
    void legacyMinimizeWindowDoesNotInvokeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        AtomicInteger minimizeCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands, minimizeCommands);

        assertFalse(manager.minimizeWindow(null, "must-not-minimize"));
        assertEquals(0, minimizeCommands.get());
    }

    @Test
    void governedMinimizeRequiresMarkerBeforeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        AtomicInteger minimizeCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands, minimizeCommands);
        issuedToken = manager.issueSysAdminToken("rpa-minimize-boundary-test");

        assertFalse(manager.minimizeWindowGoverned(issuedToken, "must-not-minimize", null));
        assertEquals(0, minimizeCommands.get());
    }

    @Test
    void durableGovernedMinimizeUsesCanonicalLedgerAndDoesNotRepeatProcess(@TempDir Path directory)
            throws Exception {
        AtomicInteger processStarts = new AtomicInteger();
        manager = new HostRpaManager(null, null, null, null, null, command -> {
            processStarts.incrementAndGet();
            assertEquals(List.of("xdotool", "search", "--name", "Editor", "windowminimize"), command);
            return new FinishedProcess(0);
        }, false);
        issuedToken = manager.issueSysAdminToken("rpa-minimize-durable-boundary-test");

        MinimizeInput input = new MinimizeInput("Editor");
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-rpa", "workflow-rpa", "run-rpa-minimize", "trace-rpa-minimize",
                "agent-rpa-minimize", null, "delegation-rpa-minimize", "node-rpa-minimize", 1,
                "computer_use", "execute", "window://editor", input.toJson(),
                "action-rpa-minimize", "key-rpa-minimize", "executor-rpa-minimize",
                "policy-rpa-minimize", "approval-rpa-minimize");
        Tool<MinimizeInput> tool = minimizeTool();
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-rpa"), new StableId("run-rpa-minimize"),
                "action-rpa-minimize").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-rpa", stored.organizationId().value());
        assertEquals("run-rpa-minimize", stored.runId().value());
        assertEquals("node-rpa-minimize", stored.nodeRunId().value());
        assertEquals("agent-rpa-minimize", stored.agentInstanceId().value());
        assertEquals("executor-rpa-minimize", stored.executorId().value());
        assertEquals("delegation-rpa-minimize", stored.delegationId().value());
        assertEquals("policy-rpa-minimize", stored.policyDecisionId().value());
        assertEquals("approval-rpa-minimize", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, processStarts.get(), "completed minimize action must not run xdotool twice");
    }

    @Test
    void durableGovernedMaximizeUsesCanonicalLedgerAndDoesNotRepeatProcess(@TempDir Path directory)
            throws Exception {
        AtomicInteger processStarts = new AtomicInteger();
        manager = new HostRpaManager(null, null, null, null, null, command -> {
            processStarts.incrementAndGet();
            assertEquals(List.of("wmctrl", "-r", "Editor", "-b",
                    "add,maximized_vert,maximized_horz"), command);
            return new FinishedProcess(0);
        }, false);
        issuedToken = manager.issueSysAdminToken("rpa-maximize-durable-boundary-test");

        MaximizeInput input = new MaximizeInput("Editor");
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-rpa", "workflow-rpa", "run-rpa-maximize", "trace-rpa-maximize",
                "agent-rpa-maximize", null, "delegation-rpa-maximize", "node-rpa-maximize", 1,
                "computer_use", "execute", "window://editor", input.toJson(),
                "action-rpa-maximize", "key-rpa-maximize", "executor-rpa-maximize",
                "policy-rpa-maximize", "approval-rpa-maximize");
        Tool<MaximizeInput> tool = maximizeTool();
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-rpa"), new StableId("run-rpa-maximize"),
                "action-rpa-maximize").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-rpa", stored.organizationId().value());
        assertEquals("run-rpa-maximize", stored.runId().value());
        assertEquals("node-rpa-maximize", stored.nodeRunId().value());
        assertEquals("agent-rpa-maximize", stored.agentInstanceId().value());
        assertEquals("executor-rpa-maximize", stored.executorId().value());
        assertEquals("delegation-rpa-maximize", stored.delegationId().value());
        assertEquals("policy-rpa-maximize", stored.policyDecisionId().value());
        assertEquals("approval-rpa-maximize", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, processStarts.get(), "completed maximize action must not run wmctrl twice");
    }

    @Test
    void legacyMaximizeWindowDoesNotInvokeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        AtomicInteger minimizeCommands = new AtomicInteger();
        AtomicInteger maximizeCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands,
                minimizeCommands, maximizeCommands);

        assertFalse(manager.maximizeWindow(null, "must-not-maximize"));
        assertEquals(0, maximizeCommands.get());
    }

    @Test
    void governedMaximizeRequiresMarkerBeforeHostCommand() {
        AtomicInteger hostCommands = new AtomicInteger();
        AtomicInteger activationCommands = new AtomicInteger();
        AtomicInteger listCommands = new AtomicInteger();
        AtomicInteger minimizeCommands = new AtomicInteger();
        AtomicInteger maximizeCommands = new AtomicInteger();
        manager = testManager(hostCommands, activationCommands, listCommands,
                minimizeCommands, maximizeCommands);
        issuedToken = manager.issueSysAdminToken("rpa-maximize-boundary-test");

        assertFalse(manager.maximizeWindowGoverned(issuedToken, "must-not-maximize", null));
        assertEquals(0, maximizeCommands.get());
    }

    @Test
    void sourceKeepsLegacyMethodSeparateFromOneShotGovernedLeaf() throws Exception {
        Path source = Path.of("src", "main", "java", "com", "ouisani", "aios",
                "user", "bridge", "rpa", "HostRpaManager.java");
        String text = Files.readString(source, StandardCharsets.UTF_8);

        assertTrue(text.contains("governanceToken.consume()"));
        assertTrue(text.contains("executeCloseWindowCommandAfterGovernance"));
        assertTrue(text.contains("executeActivateWindowCommandAfterGovernance"));
        assertTrue(text.contains("executeListWindowsCommandAfterGovernance"));
        assertTrue(text.contains("executeMinimizeWindowCommandAfterGovernance"));
        assertTrue(text.contains("executeMaximizeWindowCommandAfterGovernance"));
        assertTrue(text.contains("startNativeProcess"));
        assertTrue(text.contains("reason=governance_context_required operation=close_window"));
        assertTrue(text.contains("reason=governance_context_required operation=activate_window"));
        assertTrue(text.contains("reason=governance_context_required operation=minimize_window"));
        assertTrue(text.contains("reason=governance_context_required operation=maximize_window"));
        assertFalse(text.contains("public boolean closeWindow(SecurityToken token, String windowTitle) {\n"
                + "        requireSysAdmin(token);"));
        assertFalse(text.contains("public boolean activateWindow(SecurityToken token, String windowTitle) {\n"
                + "        requireSysAdmin(token);"));
    }

    private static HostRpaManager testManager(AtomicInteger hostCommands) {
        return testManager(hostCommands, new AtomicInteger());
    }

    private static HostRpaManager testManager(AtomicInteger hostCommands,
                                              AtomicInteger activationCommands) {
        return testManager(hostCommands, activationCommands, new AtomicInteger());
    }

    private static HostRpaManager testManager(AtomicInteger hostCommands,
                                              AtomicInteger activationCommands,
                                              AtomicInteger listCommands) {
        return testManager(hostCommands, activationCommands, listCommands, new AtomicInteger());
    }

    private static HostRpaManager testManager(AtomicInteger hostCommands,
                                              AtomicInteger activationCommands,
                                              AtomicInteger listCommands,
                                              AtomicInteger minimizeCommands) {
        return testManager(hostCommands, activationCommands, listCommands,
                minimizeCommands, new AtomicInteger());
    }

    private static HostRpaManager testManager(AtomicInteger hostCommands,
                                              AtomicInteger activationCommands,
                                              AtomicInteger listCommands,
                                              AtomicInteger minimizeCommands,
                                              AtomicInteger maximizeCommands) {
        return new HostRpaManager(title -> {
            hostCommands.incrementAndGet();
            return true;
        }, title -> {
            activationCommands.incrementAndGet();
            return true;
        }, () -> {
            listCommands.incrementAndGet();
            return "fake-window";
        }, title -> {
            minimizeCommands.incrementAndGet();
            return true;
        }, title -> {
                maximizeCommands.incrementAndGet();
            return true;
        }, false);
    }

    private Tool<CloseInput> closeTool(ActionEnvelope action) {
        return new Tool<>() {
            @Override public String name() { return "computer_use"; }
            @Override public String description() { return "close window boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(CloseInput input, ToolContext context) {
                boolean closed = manager.closeWindowGoverned(issuedToken, input.title(),
                        context == null ? null : context.governedExecutionToken());
                return closed ? ToolOutput.ok("window closed") : ToolOutput.fail("window_close_failed");
            }
        };
    }

    private Tool<ListInput> listTool() {
        return new Tool<>() {
            @Override public String name() { return "computer_use"; }
            @Override public String description() { return "list windows boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(ListInput input, ToolContext context) {
                String windows = manager.listWindowsGoverned(issuedToken,
                        context == null ? null : context.governedExecutionToken());
                return ToolOutput.ok(windows);
            }
        };
    }

    private Tool<ActivateInput> activateTool() {
        return new Tool<>() {
            @Override public String name() { return "computer_use"; }
            @Override public String description() { return "activate window boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(ActivateInput input, ToolContext context) {
                boolean activated = manager.activateWindowGoverned(issuedToken, input.title(),
                        context == null ? null : context.governedExecutionToken());
                return activated ? ToolOutput.ok("window activated") : ToolOutput.fail("window_activate_failed");
            }
        };
    }

    private Tool<MinimizeInput> minimizeTool() {
        return new Tool<>() {
            @Override public String name() { return "computer_use"; }
            @Override public String description() { return "minimize window boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(MinimizeInput input, ToolContext context) {
                boolean minimized = manager.minimizeWindowGoverned(issuedToken, input.title(),
                        context == null ? null : context.governedExecutionToken());
                return minimized ? ToolOutput.ok("window minimized") : ToolOutput.fail("window_minimize_failed");
            }
        };
    }

    private Tool<MaximizeInput> maximizeTool() {
        return new Tool<>() {
            @Override public String name() { return "computer_use"; }
            @Override public String description() { return "maximize window boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(MaximizeInput input, ToolContext context) {
                boolean maximized = manager.maximizeWindowGoverned(issuedToken, input.title(),
                        context == null ? null : context.governedExecutionToken());
                return maximized ? ToolOutput.ok("window maximized") : ToolOutput.fail("window_maximize_failed");
            }
        };
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("test fixture", "test");
            }
        };
    }

    private record CloseInput(String title) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"action\":\"close_window\",\"text\":\""
                    + title.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        }
    }

    private record ListInput() implements ToolInput {
        @Override
        public String toJson() {
            return "{}";
        }
    }

    private record ActivateInput(String title) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"action\":\"activate_window\",\"text\":\""
                    + title.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        }
    }

    private record MinimizeInput(String title) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"action\":\"minimize_window\",\"text\":\""
                    + title.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        }
    }

    private record MaximizeInput(String title) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"action\":\"maximize_window\",\"text\":\""
                    + title.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        }
    }

    private static final class FinishedProcess extends Process {
        private final int exitCode;

        private FinishedProcess(int exitCode) {
            this.exitCode = exitCode;
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() { }
        @Override public Process destroyForcibly() { return this; }
        @Override public boolean isAlive() { return false; }
    }
}
