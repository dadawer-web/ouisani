package com.ouisani.aios.operator.tools;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolMessageContext;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TeamTool send_message must use the canonical message boundary. */
class TeamToolCanonicalBoundaryTest {

    @Test
    void teamSendWithoutCanonicalContextIsDenied() {
        ToolOutput result = new TeamTool().call(input("agent-target", "message"),
                new ToolContext("agent-source", null, "/tmp"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_CONTEXT_MISSING"));
    }

    @Test
    void teamSendUsesStructuredEnvelopeForOneStableRecipient() {
        AtomicReference<AgentMessageEnvelope> sent = new AtomicReference<>();
        ToolContext context = new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(new ToolMessageContext(
                        new StableId("message-team-tool"),
                        new StableId("org-team-tool"),
                        new StableId("run-team-tool"),
                        new StableId("plan:team-tool:v1"),
                        new StableId("agent-source"),
                        new StableId("correlation-team-tool"),
                        null,
                        null,
                        1,
                        Instant.now(),
                        message -> {
                            sent.set(message);
                            return new ToolMessageContext.SendResult(
                                    ToolMessageContext.Outcome.SENT, "MESSAGE_PUBLISHED");
                        }));

        ToolOutput result = new TeamTool().call(input("agent-target", "message"), context);

        assertTrue(result.success());
        assertEquals(new StableId("agent-target"), sent.get().toAgentInstanceId());
        assertEquals(new StableId("agent-source"), sent.get().fromAgentInstanceId());
    }

    @Test
    void teamWildcardDoesNotRecreateLegacyBroadcast() {
        ToolContext context = new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(new ToolMessageContext(
                        new StableId("message-team-wildcard"),
                        new StableId("org-team-tool"),
                        new StableId("run-team-tool"),
                        new StableId("plan:team-tool:v1"),
                        new StableId("agent-source"),
                        new StableId("correlation-team-tool"),
                        null,
                        null,
                        1,
                        Instant.now(),
                        message -> new ToolMessageContext.SendResult(
                                ToolMessageContext.Outcome.SENT, "MESSAGE_PUBLISHED")));

        ToolOutput result = new TeamTool().call(input("*", "message"), context);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_BROADCAST_SCOPE_MISSING"));
    }

    @Test
    void assignedTaskWithoutCanonicalContextIsDeniedBeforeLegacyMailbox() {
        String team = unique("team-task-missing-context");
        ToolOutput result = new TeamTool().call(taskInput(team, "assignable task", "agent-target"),
                new ToolContext("agent-source", null, "/tmp"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("TASK_ASSIGNMENT_CONTEXT_MISSING"));
    }

    @Test
    void assignedTaskUsesStructuredHandoffAndStableTaskId() {
        String team = unique("team-task-canonical");
        TeamManager.instance().createTeam(new TeamManager.TeamSpec(
                team, "agent-source", List.of("agent-target"), "canonical task test"));
        AtomicReference<AgentMessageEnvelope> sent = new AtomicReference<>();
        ToolContext context = taskContext("message-team-task", message -> {
            sent.set(message);
            return new ToolMessageContext.SendResult(
                    ToolMessageContext.Outcome.SENT, "MESSAGE_PUBLISHED");
        });

        ToolOutput result = new TeamTool().call(
                taskInput(team, "Collect the signed report", "agent-target"), context);

        assertTrue(result.success());
        assertNotNull(sent.get());
        assertTrue(sent.get().payload() instanceof TaskHandoffPayload);
        TaskHandoffPayload payload = (TaskHandoffPayload) sent.get().payload();
        assertEquals("Collect the signed report", payload.taskDescription());
        TaskHandoffPayload decoded = (TaskHandoffPayload) AgentMessageCodec
                .decode(AgentMessageCodec.encode(sent.get())).payload();
        assertEquals("Collect the signed report", decoded.taskDescription());
        assertEquals("task_message-team-task",
                TeamManager.instance().getTeamState(team).tasks().get(0).taskId());
        assertEquals(1, TeamManager.instance().getTeamState(team).tasks().size());
    }

    @Test
    void canonicalAssignmentRejectionDoesNotCreateLegacyTask() {
        String team = unique("team-task-rejected");
        TeamManager.instance().createTeam(new TeamManager.TeamSpec(
                team, "agent-source", List.of("agent-target"), "canonical task rejection test"));
        ToolContext context = taskContext("message-team-rejected", message ->
                new ToolMessageContext.SendResult(
                        ToolMessageContext.Outcome.REJECTED, "MESSAGE_POLICY_DENIED"));

        ToolOutput result = new TeamTool().call(
                taskInput(team, "Do not deliver", "agent-target"), context);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MESSAGE_POLICY_DENIED"));
        assertTrue(TeamManager.instance().getTeamState(team).tasks().isEmpty());
    }

    @Test
    void repeatedCanonicalTaskCreateIsIdempotent() {
        String team = unique("team-task-duplicate");
        TeamManager.instance().createTeam(new TeamManager.TeamSpec(
                team, "agent-source", List.of("agent-target"), "canonical duplicate test"));
        AtomicReference<AgentMessageEnvelope> sent = new AtomicReference<>();
        AtomicInteger deliveries = new AtomicInteger();
        ToolMessageContext messageContext = baseTaskMessageContext("message-team-duplicate", message -> {
            sent.set(message);
            deliveries.incrementAndGet();
            return new ToolMessageContext.SendResult(
                    deliveries.get() == 1 ? ToolMessageContext.Outcome.SENT :
                            ToolMessageContext.Outcome.DUPLICATE,
                    "MESSAGE_IDEMPOTENT");
        });
        ToolContext context = new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(messageContext);
        TeamTool.Input input = taskInput(team, "Repeatable task", "agent-target");

        ToolOutput first = new TeamTool().call(input, context);
        ToolOutput second = new TeamTool().call(input, context);

        assertTrue(first.success());
        assertTrue(second.success());
        assertEquals(1, deliveries.get());
        assertEquals(1, TeamManager.instance().getTeamState(team).tasks().size());
        assertTrue(second.toText().contains("task_message-team-duplicate"));
    }

    private static ToolContext taskContext(String messageId,
                                           ToolMessageContext.StructuredMessageSender sender) {
        return new ToolContext("agent-source", null, "/tmp")
                .withMessageContext(baseTaskMessageContext(messageId, sender));
    }

    private static ToolMessageContext baseTaskMessageContext(
            String messageId, ToolMessageContext.StructuredMessageSender sender) {
        return new ToolMessageContext(
                new StableId(messageId),
                new StableId("org-team-task"),
                new StableId("run-team-task"),
                new StableId("plan:team-task:v1"),
                new StableId("agent-source"),
                new StableId("correlation-team-task"),
                null,
                new StableId("delegation-team-task"),
                1,
                Instant.now(),
                sender,
                new ToolMessageContext.HandoffScope(
                        "Task completed and returned with a structured result",
                        List.of(),
                        Set.of("resource.read"),
                        new DelegationResourceScope(
                                new ResourceSpaceRef(new StableId("space-team-task")),
                                Set.of("path:reports")),
                        Instant.now().plusSeconds(60)));
    }

    private static TeamTool.Input taskInput(String team, String description, String assignee) {
        return new TeamTool.Input(
                "task_create", team, "agent-source", null,
                null, null, null, null, description, assignee, null, null);
    }

    private static String unique(String prefix) {
        return prefix + "-" + System.nanoTime();
    }

    private static TeamTool.Input input(String target, String message) {
        return new TeamTool.Input(
                "send_message", "team-1", "agent-source", target,
                null, null, message, null, null, null, null, null);
    }
}
