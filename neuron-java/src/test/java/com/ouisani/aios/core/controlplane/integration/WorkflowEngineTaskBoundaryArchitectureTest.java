package com.ouisani.aios.core.controlplane.integration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Static guard for the migrated WorkflowEngine task-assignment leaf. */
class WorkflowEngineTaskBoundaryArchitectureTest {

    @Test
    void taskAssignmentUsesCanonicalContextAndSenderOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java"));

        assertTrue(source.contains("WorkflowTaskMessageSender.SendResult sent = sender.send"));
        assertTrue(source.contains("WORKFLOW_CANONICAL_TASK_CONTEXT_REQUIRED"));
        assertTrue(source.contains("AgentMessageEnvelope"));
        assertTrue(source.contains("TaskHandoffPayload"));
        assertTrue(source.contains("String canonicalAgentId = routeDecision.instance().agentInstanceId().value()"));
        assertTrue(source.contains("new OmniMotherAgent(node, context, canonicalAgentId)"));
        assertTrue(source.contains("WorkflowControlMessageSender.SendResult terminated = controlSender == null"));
        assertTrue(source.contains("controlSender.sendPoisonPill(message, taskAgent.getAgentId()"));
        assertFalse(source.contains("MailMessage.MessageType.TASK_ASSIGN"),
                "WorkflowEngine must not construct a legacy TASK_ASSIGN directly");
        assertFalse(source.contains("MailMessage.MessageType.POISON_PILL"),
                "WorkflowEngine must not construct a legacy POISON_PILL directly");
        assertFalse(source.contains("TeamRegistry.getInstance().dispatch(mail)"),
                "WorkflowEngine must not bypass the canonical sender");
        assertFalse(source.contains("TeamRegistry.getInstance().unregister"),
                "WorkflowEngine must not trigger a second implicit POISON_PILL");
    }
}
