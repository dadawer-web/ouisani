package com.ouisani.aios.user.bin;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.BashTool;
import com.ouisani.aios.core.tool.ToolContext;

import java.util.Objects;
import java.util.function.Function;

/**
 * Explicit application-entrypoint adapter backed by the canonical governed
 * tool executor.  The caller must construct an ActionEnvelope and ToolContext
 * for each exact request; this class never invents authorization facts.
 */
public final class GovernedAppExecutionBoundary implements AppExecutionBoundary {

    private final GovernedToolExecutor executor;
    private final Function<Request, ActionEnvelope> actionFactory;
    private final Function<Request, ToolContext> contextFactory;
    private final PermissionChecker permissionChecker;
    private final BashTool bashTool = new BashTool();

    public GovernedAppExecutionBoundary(
            GovernedToolExecutor executor,
            Function<Request, ActionEnvelope> actionFactory,
            Function<Request, ToolContext> contextFactory,
            PermissionChecker permissionChecker) {
        this.executor = Objects.requireNonNull(executor, "app executor must not be null");
        this.actionFactory = Objects.requireNonNull(actionFactory, "action factory must not be null");
        this.contextFactory = Objects.requireNonNull(contextFactory, "context factory must not be null");
        this.permissionChecker = permissionChecker == null ? new PermissionChecker() : permissionChecker;
    }

    @Override
    public ExecutionResult preflight(Request request) {
        Validation validation = validate(request);
        return validation.errorCode() == null
                ? ExecutionResult.success("")
                : ExecutionResult.denied(validation.errorCode());
    }

    @Override
    public ExecutionResult execute(Request request) {
        Validation validation = validate(request);
        if (validation.errorCode() != null) {
            return ExecutionResult.denied(validation.errorCode());
        }

        GovernedToolExecutor.ExecutionResult result = executor.execute(
                validation.action(), bashTool, validation.input(), validation.context(), permissionChecker);
        if (result == null) return ExecutionResult.denied("APP_EXECUTION_RESULT_MISSING");
        if (!result.success()) {
            return ExecutionResult.denied(safeReason(result.errorCode()));
        }
        return ExecutionResult.success(result.output() == null ? "" : result.output().toText());
    }

    private Validation validate(Request request) {
        if (request == null) return Validation.invalid("APP_EXECUTION_REQUEST_REQUIRED");

        final ActionEnvelope action;
        final ToolContext context;
        try {
            action = actionFactory.apply(request);
            context = contextFactory.apply(request);
        } catch (RuntimeException invalidContext) {
            return Validation.invalid("APP_CANONICAL_CONTEXT_INVALID");
        }
        if (action == null || context == null) {
            return Validation.invalid("APP_CANONICAL_CONTEXT_REQUIRED");
        }

        final BashTool.Input input;
        try {
            input = new BashTool.Input(request.command());
        } catch (RuntimeException invalidInput) {
            return Validation.invalid("APP_EXECUTION_INPUT_INVALID");
        }
        if (!"bash".equals(action.toolName())
                || !request.agentId().equals(action.agentId())
                || !input.toJson().equals(action.parametersJson())) {
            return Validation.invalid("APP_ACTION_BINDING_MISMATCH");
        }
        return Validation.valid(action, context, input);
    }

    private record Validation(ActionEnvelope action, ToolContext context,
                              BashTool.Input input, String errorCode) {
        static Validation valid(ActionEnvelope action, ToolContext context, BashTool.Input input) {
            return new Validation(action, context, input, null);
        }

        static Validation invalid(String errorCode) {
            return new Validation(null, null, null, errorCode);
        }
    }

    private static String safeReason(String reason) {
        return reason != null && reason.matches("[A-Za-z0-9_:-]{1,128}")
                ? reason : "APP_EXECUTION_REJECTED";
    }
}
