package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.ToolContext;

import java.util.Objects;

/**
 * Adapter that connects {@link ExternalAgentRunner} to the canonical
 * {@link GovernedToolExecutor}.  It is intentionally explicit: callers must
 * supply one ActionEnvelope whose digest was calculated from the exact Tool
 * input and whose references identify the persisted authorization facts.
 */
public final class GovernedExternalAgentExecutionBoundary
        implements ExternalAgentExecutionBoundary {

    private final GovernedToolExecutor executor;
    private final GovernedExternalAgentTool tool;
    private final ActionEnvelope action;
    private final ToolContext context;
    private final PermissionChecker permissionChecker;

    public GovernedExternalAgentExecutionBoundary(GovernedToolExecutor executor,
                                                  ActionEnvelope action,
                                                  ToolContext context,
                                                  PermissionChecker permissionChecker) {
        this(executor, new GovernedExternalAgentTool(), action, context, permissionChecker);
    }

    /** Offline/controlled composition seam with a fixed Tool instance. */
    public GovernedExternalAgentExecutionBoundary(GovernedToolExecutor executor,
                                                  GovernedExternalAgentTool tool,
                                                  ActionEnvelope action,
                                                  ToolContext context,
                                                  PermissionChecker permissionChecker) {
        this.executor = Objects.requireNonNull(executor,
                "external agent governed executor must not be null");
        this.tool = Objects.requireNonNull(tool, "external agent tool must not be null");
        this.action = requireCanonicalAction(action);
        this.context = Objects.requireNonNull(context,
                "external agent ToolContext must not be null");
        this.permissionChecker = permissionChecker == null
                ? new PermissionChecker() : permissionChecker;
        if (context.agentId() != null && !action.agentId().equals(context.agentId())) {
            throw new IllegalArgumentException("external agent action/context identity mismatch");
        }
    }

    @Override
    public String execute(Request request) {
        GovernedExternalAgentTool.Input input =
                GovernedExternalAgentTool.Input.from(request);
        GovernedToolExecutor.ExecutionResult result = executor.execute(
                action, tool, input, context, permissionChecker);
        if (result == null || !result.success()) {
            String code = result == null || result.errorCode() == null
                    ? "external_agent_governance_rejected" : result.errorCode();
            throw new IllegalStateException(safeReason(code));
        }
        if (!(result.output() instanceof GovernedExternalAgentTool.Output output)) {
            throw new IllegalStateException("external_agent_result_invalid");
        }
        return output.text();
    }

    private static ActionEnvelope requireCanonicalAction(ActionEnvelope action) {
        ActionEnvelope value = Objects.requireNonNull(action,
                "external agent action envelope must not be null");
        require(value.tenantId(), "organizationId");
        require(value.workflowId(), "workflowId");
        require(value.runId(), "runId");
        require(value.traceId(), "traceId");
        require(value.agentId(), "agentInstanceId");
        require(value.delegationId(), "delegationId");
        require(value.nodeId(), "nodeRunId");
        require(value.executorId(), "executorId");
        require(value.policyDecisionId(), "policyDecisionId");
        require(value.approvalId(), "approvalId");
        require(value.actionId(), "actionId");
        require(value.idempotencyKey(), "idempotencyKey");
        if (!"external_agent".equals(value.toolName())) {
            throw new IllegalArgumentException("external agent action tool binding mismatch");
        }
        return value;
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException("external agent " + field + " is required");
        }
    }

    private static String safeReason(String value) {
        return value != null && value.matches("[A-Za-z0-9_:-]{1,128}")
                ? value : "external_agent_governance_rejected";
    }
}
