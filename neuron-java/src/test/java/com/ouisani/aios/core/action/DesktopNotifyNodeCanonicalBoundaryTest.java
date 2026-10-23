package com.ouisani.aios.core.action;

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
import com.ouisani.aios.vfs.DesktopNotifyNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The desktop notification Process leaf must not be reachable through raw VFS writes. */
class DesktopNotifyNodeCanonicalBoundaryTest {

    @Test
    void legacyWriteCannotParseOrStartAHostNotification() {
        AtomicInteger hostCalls = new AtomicInteger();
        DesktopNotifyNode node = new DesktopNotifyNode("/dev/host/notify",
                (title, message, level) -> {
                    hostCalls.incrementAndGet();
                    return true;
                });

        assertFalse(node.write("{\"title\":\"must-not-send\",\"message\":\"no\"}"));
        assertEquals(0, hostCalls.get());
        assertEquals(0, node.totalNotifications());
        assertEquals(0, node.successCount());
    }

    @Test
    void governedWriteRequiresAnActionBoundOneShotMarker() {
        AtomicInteger hostCalls = new AtomicInteger();
        AtomicReference<String> title = new AtomicReference<>();
        DesktopNotifyNode node = new DesktopNotifyNode("/dev/host/notify",
                (receivedTitle, message, level) -> {
                    hostCalls.incrementAndGet();
                    title.set(receivedTitle);
                    return true;
                });
        String payload = "{\"title\":\"governed\",\"message\":\"safe\",\"level\":\"info\"}";
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-desktop-notify", "workflow-desktop-notify", "run-desktop-notify",
                "trace-desktop-notify", "agent-desktop-notify", null, null,
                "node-desktop-notify", 1, "desktop_notify", "execute",
                "/dev/host/notify", payload);
        GovernedExecutionToken token = GovernedExecutionToken.issue(action);

        assertFalse(node.writeGoverned(payload, null));
        assertTrue(token.matches(action));
        assertTrue(node.writeGoverned(payload, token));
        assertFalse(node.writeGoverned(payload, token), "a completed action marker is one-shot");

        assertEquals(1, hostCalls.get());
        assertEquals("governed", title.get());
        assertEquals(1, node.totalNotifications());
        assertEquals(1, node.successCount());
    }

    @Test
    void durableGovernedWriteUsesCanonicalLedgerAndDoesNotRepeatNotification(@TempDir Path directory)
            throws Exception {
        AtomicInteger hostCalls = new AtomicInteger();
        DesktopNotifyNode node = new DesktopNotifyNode("/dev/host/notify",
                (title, message, level) -> {
                    hostCalls.incrementAndGet();
                    assertEquals("durable", title);
                    assertEquals(DesktopNotifyNode.NotifyLevel.INFO, level);
                    return true;
                });
        String payload = "{\"title\":\"durable\",\"message\":\"safe\",\"level\":\"info\"}";
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-desktop-notify", "workflow-desktop-notify", "run-desktop-notify",
                "trace-desktop-notify-durable", "agent-desktop-notify", null,
                "delegation-desktop-notify", "node-desktop-notify", 1,
                "desktop_notify", "execute", "/dev/host/notify", payload,
                "action-desktop-notify", "key-desktop-notify", "executor-desktop-notify",
                "policy-desktop-notify", "approval-desktop-notify");
        Tool<NotifyInput> tool = notificationTool(node);
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, tool, new NotifyInput(payload),
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-desktop-notify"), new StableId("run-desktop-notify"),
                "action-desktop-notify").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-desktop-notify", stored.organizationId().value());
        assertEquals("run-desktop-notify", stored.runId().value());
        assertEquals("node-desktop-notify", stored.nodeRunId().value());
        assertEquals("agent-desktop-notify", stored.agentInstanceId().value());
        assertEquals("executor-desktop-notify", stored.executorId().value());
        assertEquals("delegation-desktop-notify", stored.delegationId().value());
        assertEquals("policy-desktop-notify", stored.policyDecisionId().value());
        assertEquals("approval-desktop-notify", stored.approvalId().value());
        assertTrue(stored.resultRef() != null && !stored.resultRef().isBlank());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, tool, new NotifyInput(payload),
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, hostCalls.get(), "completed notification action must not notify twice");
        assertEquals(1, node.totalNotifications());
        assertEquals(1, node.successCount());
    }

    @Test
    void malformedGovernedPayloadCannotReachHost() {
        AtomicInteger hostCalls = new AtomicInteger();
        DesktopNotifyNode node = new DesktopNotifyNode("/dev/host/notify",
                (title, message, level) -> {
                    hostCalls.incrementAndGet();
                    return true;
                });
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-desktop-notify", "workflow-desktop-notify", "run-desktop-notify",
                "trace-desktop-notify-2", "agent-desktop-notify", null, null,
                "node-desktop-notify", 1, "desktop_notify", "execute",
                "/dev/host/notify", "{}");

        assertFalse(node.writeGoverned("{}", GovernedExecutionToken.issue(action)));
        assertEquals(0, hostCalls.get());
        assertEquals(1, node.totalNotifications());
        assertEquals(1, node.failCount());
    }

    private static Tool<NotifyInput> notificationTool(DesktopNotifyNode node) {
        return new Tool<>() {
            @Override public String name() { return "desktop_notify"; }
            @Override public String description() { return "desktop notification boundary fixture"; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(NotifyInput input, ToolContext context) {
                boolean sent = node.writeGoverned(input.payload(),
                        context == null ? null : context.governedExecutionToken());
                return sent ? ToolOutput.ok("notification sent")
                        : ToolOutput.fail("desktop_notification_failed");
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

    private record NotifyInput(String payload) implements ToolInput {
        @Override
        public String toJson() {
            return payload;
        }
    }
}
