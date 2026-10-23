package com.ouisani.aios.core.action;

import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.tool.DelegationGuard;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * The single governed leaf for a tool invocation.
 *
 * <p>The executor deliberately accepts a fixed tool instance. Tool lookup is
 * a caller concern, so a missing local tool cannot silently resolve through a
 * global registry at execution time.</p>
 *
 * <p>The order inside one first execution is fixed:</p>
 * <ol>
 *     <li>identity and delegation binding</li>
 *     <li>fixed-tool binding</li>
 *     <li>policy and {@link ActionGate}</li>
 *     <li>approval (inside the gate)</li>
 *     <li>second digest validation</li>
 *     <li>the invocation callback, whose default implementation is the tool leaf</li>
 *     <li>execution audit</li>
 * </ol>
 *
 * <p>The optional {@link ActionLedgerRepository} is the durable boundary for
 * production composition.  The no-ledger constructors remain a compatibility
 * facade for legacy callers and retain their process-local behavior.</p>
 */
public final class GovernedToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(GovernedToolExecutor.class);

    private final ActionGate actionGate;
    private final DelegationLeaseService delegationLeases;
    private final ActionLedgerRepository actionLedger;
    private final String defaultExecutorId;
    private final ConcurrentMap<IdempotencyKey, CompletableFuture<ExecutionResult>> executions =
            new ConcurrentHashMap<>();

    /**
     * Inject the gate so tests and future application composition do not need
     * a second global execution singleton.
     */
    public GovernedToolExecutor(ActionGate actionGate) {
        this(actionGate, null, null, null);
    }

    /** Inject the persistent lease validator for control-plane actions. */
    public GovernedToolExecutor(ActionGate actionGate,
                                DelegationLeaseService delegationLeases) {
        this(actionGate, delegationLeases, null);
    }

    /** Injects the durable Action Ledger for restart-safe side-effect claims. */
    public GovernedToolExecutor(ActionGate actionGate,
                                ActionLedgerRepository actionLedger) {
        this(actionGate, null, actionLedger, null);
    }

    /** Full control-plane composition: delegation validation plus durable claims. */
    public GovernedToolExecutor(ActionGate actionGate,
                                DelegationLeaseService delegationLeases,
                                ActionLedgerRepository actionLedger) {
        this(actionGate, delegationLeases, actionLedger, null);
    }

    /** Full composition with a fixed executor identity for legacy envelopes. */
    public GovernedToolExecutor(ActionGate actionGate,
                                ActionLedgerRepository actionLedger,
                                String defaultExecutorId) {
        this(actionGate, null, actionLedger, defaultExecutorId);
    }

    private GovernedToolExecutor(ActionGate actionGate,
                                 DelegationLeaseService delegationLeases,
                                 ActionLedgerRepository actionLedger,
                                 String defaultExecutorId) {
        this.actionGate = Objects.requireNonNull(actionGate, "actionGate");
        this.delegationLeases = delegationLeases;
        this.actionLedger = actionLedger;
        this.defaultExecutorId = defaultExecutorId == null || defaultExecutorId.isBlank()
                ? null : defaultExecutorId.trim();
    }

    /**
     * Execute a fixed tool with a minimal legacy context and checker.
     * Production callers that have a richer context should use the overload
     * accepting {@link ToolContext}, {@link PermissionChecker}, and an
     * invocation callback.
     */
    public <I extends ToolInput> ExecutionResult execute(ActionEnvelope envelope,
                                                          Tool<I> tool,
                                                          I input) {
        String agentId = envelope == null ? null : envelope.agentId();
        ToolContext context = new ToolContext(agentId, null, "");
        return execute(envelope, tool, input, context, new PermissionChecker());
    }

    /** Execute the fixed tool leaf after governance, without custom middleware. */
    public <I extends ToolInput> ExecutionResult execute(ActionEnvelope envelope,
                                                          Tool<I> tool,
                                                          I input,
                                                          ToolContext context,
                                                          PermissionChecker checker) {
        return executeWithInvocation(envelope, tool, input, context, checker,
                (fixedTool, fixedInput, fixedContext) ->
                        invokeFixedTool(fixedTool, fixedInput, fixedContext));
    }

    /**
     * Execute after governance while preserving a caller's existing middleware
     * order. The callback is reached only after the gate and second digest
     * check, so middleware cannot create a pre-gate bypass. The callback only
     * receives a leaf thunk; it cannot call the fixed tool directly.
     */
    public <I extends ToolInput> ExecutionResult execute(ActionEnvelope envelope,
                                                          Tool<I> tool,
                                                          I input,
                                                          ToolContext context,
                                                          PermissionChecker checker,
                                                          InvocationDecorator decorator) {
        return executeWithInvocation(envelope, tool, input, context, checker,
                (fixedTool, fixedInput, fixedContext) -> decorator.invoke(
                        () -> invokeFixedTool(fixedTool, fixedInput, fixedContext)), null);
    }

    /** Execute a control-plane action with an explicit delegation context. */
    public <I extends ToolInput> ExecutionResult execute(ActionEnvelope envelope,
                                                          Tool<I> tool,
                                                          I input,
                                                          ToolContext context,
                                                          PermissionChecker checker,
                                                          DelegationLeaseService.ActionContext delegationContext) {
        return executeWithInvocation(envelope, tool, input, context, checker,
                (fixedTool, fixedInput, fixedContext) ->
                        invokeFixedTool(fixedTool, fixedInput, fixedContext), delegationContext);
    }

    /** Control-plane execution with both a delegation context and middleware. */
    public <I extends ToolInput> ExecutionResult execute(ActionEnvelope envelope,
                                                          Tool<I> tool,
                                                          I input,
                                                          ToolContext context,
                                                          PermissionChecker checker,
                                                          DelegationLeaseService.ActionContext delegationContext,
                                                          InvocationDecorator decorator) {
        return executeWithInvocation(envelope, tool, input, context, checker,
                (fixedTool, fixedInput, fixedContext) -> decorator.invoke(
                        () -> invokeFixedTool(fixedTool, fixedInput, fixedContext)), delegationContext);
    }

    /**
     * Lower-level injection seam for tests and non-middleware adapters. Normal
     * callers should use {@link #execute(ActionEnvelope, Tool, ToolInput,
     * ToolContext, PermissionChecker, InvocationDecorator)} so the leaf stays
     * inside this facade.
     */
    <I extends ToolInput> ExecutionResult executeWithInvocation(ActionEnvelope envelope,
                                                                 Tool<I> tool,
                                                                 I input,
                                                                 ToolContext context,
                                                                 PermissionChecker checker,
                                                                 ToolInvocation<I> invocation) {
        return executeWithInvocation(envelope, tool, input, context, checker, invocation, null);
    }

    <I extends ToolInput> ExecutionResult executeWithInvocation(ActionEnvelope envelope,
                                                                 Tool<I> tool,
                                                                 I input,
                                                                 ToolContext context,
                                                                 PermissionChecker checker,
                                                                 ToolInvocation<I> invocation,
                                                                 DelegationLeaseService.ActionContext delegationContext) {
        ExecutionResult structuralFailure = validateBinding(envelope, tool, input, context, invocation);
        if (structuralFailure != null) return structuralFailure;

        String currentParameters;
        try {
            currentParameters = input.toJson();
        } catch (RuntimeException e) {
            return rejected("input_serialization_failed", "input serialization failed");
        }

        IdempotencyKey key = IdempotencyKey.from(envelope);
        CompletableFuture<ExecutionResult> existing = executions.get(key);
        if (existing != null) {
            // A changed payload must not turn an existing action id into a new
            // side effect. Validate it before returning the cached result.
            if (!actionGate.validateDigest(envelope, currentParameters)) {
                return rejected("action_digest_changed", "action digest changed");
            }
            return duplicate(await(existing));
        }

        // A fresh process has no in-memory promise.  Inspect the durable
        // ledger before authorization so replaying a settled action cannot
        // consume a delegation budget or otherwise create a second decision.
        // A lookup failure is fail-closed; the caller must never proceed to a
        // real leaf without knowing whether this idempotency scope is settled.
        if (actionLedger != null) {
            ExecutionResult durableReplay = replayExistingLedger(envelope, tool,
                    currentParameters);
            if (durableReplay != null) return durableReplay;
        }

        ActionGate.GateResult gate;
        try {
            PermissionChecker effectiveChecker = checker == null ? new PermissionChecker() : checker;
            if (delegationLeases == null) {
                gate = actionGate.authorize(envelope, tool, input, context, effectiveChecker);
            } else {
                gate = actionGate.authorize(envelope, tool, input, context, effectiveChecker,
                        com.ouisani.aios.core.recovery.RecoveryAuthorizationManager.instance(),
                        delegationLeases, delegationContext);
            }
        } catch (RuntimeException e) {
            log.warn("[GovernedToolExecutor] reason=action_gate_exception tool={} class={}",
                    safeToolName(tool), e.getClass().getSimpleName());
            ExecutionResult failed = rejected("action_gate_exception", "action gate failed");
            return cache(key, failed);
        }

        if (gate == null || gate.denied()) {
            String code = gate == null ? "action_gate_denied" : reasonCode(gate.reason());
            ExecutionResult denied = rejected(code, code, gate);
            return cache(key, denied);
        }
        if (!gate.allowed()) {
            ExecutionResult denied = rejected("approval_required", "approval required", gate);
            return cache(key, denied);
        }

        // This is intentionally after authorize: it is the second digest
        // boundary that protects the approved action from input mutation.
        if (!actionGate.validateDigest(envelope, currentParameters)) {
            ExecutionResult changed = rejected("action_digest_changed", "action digest changed", gate);
            return cache(key, changed);
        }

        CompletableFuture<ExecutionResult> promise = new CompletableFuture<>();
        existing = executions.putIfAbsent(key, promise);
        if (existing != null) {
            // Another thread won the same action id while this thread was
            // authorizing. Do not invoke the tool twice.
            return duplicate(await(existing));
        }

        if (actionLedger != null) {
            ExecutionResult durable = executeDurably(envelope, tool, input, context, invocation,
                    gate);
            promise.complete(durable);
            return durable;
        }

        ExecutionResult result;
        long started = System.currentTimeMillis();
        try {
            ToolContext invocationContext = context == null
                    ? new ToolContext(envelope.agentId(), null, "") : context;
            GovernedExecutionToken executionToken = GovernedExecutionToken.issue(envelope);
            ToolContext governedContext = invocationContext
                    .withGovernedExecutionToken(executionToken)
                    .withBackend(
                    GovernedFileBackend.afterApproval(
                            invocationContext.backend(),
                            envelope,
                            executionToken,
                            () -> actionGate.validateDigest(envelope, envelope.parametersJson())));
            ToolOutput output = invocation.invoke(tool, input, governedContext);
            if (output == null) {
                output = ToolOutput.fail("tool_returned_null");
                result = new ExecutionResult(output, "tool_returned_null",
                        "tool returned no output", true, false,
                        elapsed(started), gate);
            } else {
                result = new ExecutionResult(output, null, null, true, false,
                        elapsed(started), gate);
            }
        } catch (Exception e) {
            // Do not surface exception text: tool errors can contain paths,
            // command arguments, or other sensitive input material.
            log.warn("[GovernedToolExecutor] reason=tool_execution_failed tool={} class={}",
                    safeToolName(tool), e.getClass().getSimpleName());
            result = new ExecutionResult(ToolOutput.fail("tool_execution_failed"),
                    "tool_execution_failed", "tool execution failed", true,
                    false, elapsed(started), gate);
        }

        actionGate.recordExecution(envelope, result.output(), result.durationMs());
        promise.complete(result);
        return result;
    }

    private <I extends ToolInput> ExecutionResult executeDurably(
            ActionEnvelope envelope, Tool<I> tool, I input, ToolContext context,
            ToolInvocation<I> invocation, ActionGate.GateResult gate) {
        ActionLedgerRepository.ClaimResult claim;
        try {
            claim = actionLedger.claim(new ActionLedgerRepository.ClaimCommand(
                    envelope.actionId(), envelope.idempotencyKey(), envelope.actionDigest(),
                    requiredId(envelope.tenantId(), "organizationId"),
                    requiredId(envelope.runId(), "runId"),
                    requiredId(envelope.nodeId(), "nodeRunId"),
                    requiredId(envelope.agentId(), "agentInstanceId"),
                    optionalId(envelope.executorId() == null
                            ? defaultExecutorId : envelope.executorId()),
                    optionalId(envelope.delegationId()),
                    optionalId(envelope.policyDecisionId()), optionalId(envelope.approvalId()),
                    tool.name(), tool.name(), envelope.target(), Math.max(1, envelope.attempt()),
                    Instant.now()));
        } catch (RuntimeException failure) {
            log.warn("[GovernedToolExecutor] reason=action_ledger_claim_failed tool={} class={}",
                    safeToolName(tool), failure.getClass().getSimpleName());
            return rejected("action_ledger_claim_failed", "action ledger claim failed", gate);
        }

        if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.REPLAY) {
            return replay(claim.record(), gate, tool);
        }
        if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.IN_FLIGHT) {
            return rejected("action_already_executing", "action is already executing", gate);
        }
        if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.IN_DOUBT) {
            return rejected("action_in_doubt", "action requires reconciliation", gate);
        }
        if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.CONFLICT) {
            return rejected(claim.reasonCode().toLowerCase(java.util.Locale.ROOT),
                    "action idempotency conflict", gate);
        }
        if (claim.record() == null) {
            return rejected("action_ledger_claim_failed", "action ledger claim failed", gate);
        }

        ActionRecordClaim owned = new ActionRecordClaim(claim.record().actionId(),
                claim.record().organizationId(), claim.record().runId(),
                claim.record().version(), claim.record().ownerToken());
        long started = System.currentTimeMillis();
        ExecutionResult result;
        try {
            ToolContext invocationContext = context == null
                    ? new ToolContext(envelope.agentId(), null, "") : context;
            GovernedExecutionToken executionToken = GovernedExecutionToken.issue(envelope);
            ToolContext governedContext = invocationContext
                    .withGovernedExecutionToken(executionToken)
                    .withBackend(
                    GovernedFileBackend.afterApproval(
                            invocationContext.backend(), envelope, executionToken,
                            () -> actionGate.validateDigest(envelope, envelope.parametersJson())));
            ToolOutput output = invocation.invoke(tool, input, governedContext);
            if (output == null) {
                output = ToolOutput.fail("tool_returned_null");
                result = new ExecutionResult(output, "tool_returned_null",
                        "tool returned no output", true, false, elapsed(started), gate);
                finishKnownFailure(owned, "tool_returned_null", result, envelope);
            } else if (output.success()) {
                result = new ExecutionResult(output, null, null, true, false,
                        elapsed(started), gate);
                finishSuccess(owned, output, envelope);
            } else {
                result = new ExecutionResult(output, "tool_output_failed",
                        "tool reported failure", true, false, elapsed(started), gate);
                finishKnownFailure(owned, "tool_output_failed", result, envelope);
            }
        } catch (Exception failure) {
            // Entering the leaf means the external side effect may have happened;
            // an exception is therefore IN_DOUBT, never an automatic retry signal.
            log.warn("[GovernedToolExecutor] reason=tool_execution_in_doubt tool={} class={}",
                    safeToolName(tool), failure.getClass().getSimpleName());
            markInDoubtQuietly(owned, "TOOL_INVOCATION_EXCEPTION");
            result = new ExecutionResult(ToolOutput.fail("action_in_doubt"),
                    "action_in_doubt", "action requires reconciliation", true,
                    false, elapsed(started), gate);
        }

        actionGate.recordExecution(envelope, result.output(), result.durationMs());
        return result;
    }

    private <I extends ToolInput> ExecutionResult replayExistingLedger(
            ActionEnvelope envelope, Tool<I> tool, String currentParameters) {
        if (envelope.tenantId() == null || envelope.tenantId().isBlank()
                || envelope.runId() == null || envelope.runId().isBlank()
                || envelope.idempotencyKey() == null || envelope.idempotencyKey().isBlank()) {
            // The durable claim below will return a structured missing-context
            // rejection.  Do not change that compatibility error here.
            return null;
        }
        if (!actionGate.validateDigest(envelope, currentParameters)) {
            return null;
        }
        try {
            java.util.Optional<com.ouisani.aios.core.controlplane.domain.action.ActionRecord> existing = actionLedger.find(
                    new StableId(envelope.tenantId()), new StableId(envelope.runId()),
                    envelope.idempotencyKey());
            if (existing.isEmpty()) return null;
            com.ouisani.aios.core.controlplane.domain.action.ActionRecord record = existing.get();
            if (!record.actionDigest().equals(envelope.actionDigest())) {
                return rejected("action_digest_conflict", "action digest conflicts with ledger");
            }
            if (!sameDurableContext(record, envelope, tool)) {
                return rejected("action_context_conflict", "action context conflicts with ledger");
            }
            return switch (record.state()) {
                case COMPLETED, FAILED, CANCELLED -> replay(record, null, tool);
                case EXECUTING -> rejected("action_already_executing",
                        "action is already executing");
                case IN_DOUBT, UNKNOWN -> rejected("action_in_doubt",
                        "action requires reconciliation");
            };
        } catch (RuntimeException failure) {
            log.warn("[GovernedToolExecutor] reason=action_ledger_lookup_failed tool={} class={}",
                    safeToolName(tool), failure.getClass().getSimpleName());
            return rejected("action_ledger_lookup_failed", "action ledger lookup failed");
        }
    }

    private StableId effectiveExecutorId(ActionEnvelope envelope) {
        return optionalId(envelope.executorId() == null ? defaultExecutorId : envelope.executorId());
    }

    private boolean sameDurableContext(
            com.ouisani.aios.core.controlplane.domain.action.ActionRecord record,
            ActionEnvelope envelope, Tool<?> tool) {
        return record.actionId().equals(envelope.actionId())
                && record.nodeRunId().value().equals(envelope.nodeId())
                && record.agentInstanceId().value().equals(envelope.agentId())
                && Objects.equals(record.executorId(), effectiveExecutorId(envelope))
                && Objects.equals(record.delegationId(), optionalId(envelope.delegationId()))
                && Objects.equals(record.policyDecisionId(), optionalId(envelope.policyDecisionId()))
                && Objects.equals(record.approvalId(), optionalId(envelope.approvalId()))
                && record.tool().equals(tool.name())
                && record.capability().equals(tool.name())
                && record.target().equals(envelope.target());
    }

    private void finishSuccess(ActionRecordClaim owned, ToolOutput output,
                               ActionEnvelope envelope) {
        try {
            actionLedger.complete(new ActionLedgerRepository.ActionCompletion(
                    owned.organizationId(), owned.runId(), owned.actionId(), owned.ownerToken(),
                    owned.version(), "ledger-result:" + owned.actionId(), safeOutputSummary(output),
                    Instant.now()));
        } catch (RuntimeException failure) {
            log.warn("[GovernedToolExecutor] reason=action_result_persistence_failed class={}",
                    failure.getClass().getSimpleName());
            markInDoubtQuietly(owned, "RESULT_PERSISTENCE_FAILED");
            throw new DurableResultPersistenceException();
        }
    }

    private void finishKnownFailure(ActionRecordClaim owned, String reason,
                                    ExecutionResult result, ActionEnvelope envelope) {
        try {
            actionLedger.fail(new ActionLedgerRepository.ActionFailure(
                    owned.organizationId(), owned.runId(), owned.actionId(), owned.ownerToken(),
                    owned.version(), reason + ";" + safeOutputSummary(result.output()), Instant.now()));
        } catch (RuntimeException failure) {
            log.warn("[GovernedToolExecutor] reason=action_result_persistence_failed class={}",
                    failure.getClass().getSimpleName());
            markInDoubtQuietly(owned, "RESULT_PERSISTENCE_FAILED");
            throw new DurableResultPersistenceException();
        }
    }

    private void markInDoubtQuietly(ActionRecordClaim owned, String reason) {
        try {
            actionLedger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(
                    owned.organizationId(), owned.runId(), owned.actionId(), owned.ownerToken(),
                    owned.version(), reason, Instant.now()));
        } catch (RuntimeException failure) {
            log.warn("[GovernedToolExecutor] reason=action_in_doubt_persistence_failed class={}",
                    failure.getClass().getSimpleName());
        }
    }

    private static ExecutionResult replay(
            com.ouisani.aios.core.controlplane.domain.action.ActionRecord record,
            ActionGate.GateResult gate, Tool<?> tool) {
        if (record == null) return rejected("action_replay_missing", "action replay is unavailable", gate);
        if (record.state() == ActionLedgerState.COMPLETED) {
            if (tool != null && !tool.replayableOutput()) {
                return rejected("sensitive_result_not_replayable",
                        "completed result is not replayable after restart", gate);
            }
            String summary = record.resultSummary() == null ? "action already completed" : record.resultSummary();
            return new ExecutionResult(ToolOutput.ok(summary), null,
                    "action result replayed", false, true, 0L, gate);
        }
        String error = record.error() == null ? "action was not successful" : record.error();
        return new ExecutionResult(ToolOutput.fail("action_replayed_failed"),
                "action_replayed_failed", error, false, true, 0L, gate);
    }

    private static String safeOutputSummary(ToolOutput output) {
        if (output == null) return "output omitted";
        if (output.sensitive()) return "sensitive_output_omitted";
        String text;
        try {
            text = output.toText();
        } catch (RuntimeException ignored) {
            return "output omitted";
        }
        String sanitized = ActionLedgerRepository.sanitize(text);
        return sanitized == null || sanitized.isBlank() ? "output omitted" : sanitized;
    }

    private static StableId requiredId(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is missing");
        return new StableId(value);
    }

    private static StableId optionalId(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private record ActionRecordClaim(String actionId, StableId organizationId, StableId runId,
                                     long version, String ownerToken) {
    }

    private static final class DurableResultPersistenceException extends RuntimeException {
    }

    /** Number of action results retained by this process-local ledger. */
    public int inProcessLedgerSize() {
        return executions.size();
    }

    private <I extends ToolInput> ExecutionResult validateBinding(ActionEnvelope envelope,
                                                                    Tool<I> tool,
                                                                    I input,
                                                                    ToolContext context,
                                                                    ToolInvocation<I> invocation) {
        if (envelope == null) return rejected("missing_action_envelope", "missing action envelope");
        if (tool == null) return rejected("tool_not_in_fixed_tool_set", "tool not in fixed tool set");
        if (input == null) return rejected("missing_tool_input", "missing tool input");
        if (invocation == null) return rejected("missing_tool_invocation", "missing tool invocation");
        if (!envelope.toolName().equals(tool.name())) {
            return rejected("tool_binding_mismatch", "tool binding mismatch");
        }
        if (context != null && context.agentId() != null
                && !envelope.agentId().equals(context.agentId())) {
            return rejected("agent_identity_mismatch", "agent identity mismatch");
        }
        String delegationDenial = DelegationGuard.checkToolAllowed(tool.name());
        if (delegationDenial != null) {
            log.warn("[GovernedToolExecutor] reason=delegation_denied tool={}", safeToolName(tool));
            return rejected("delegation_denied", "delegation denied");
        }
        return null;
    }

    private ExecutionResult cache(IdempotencyKey key, ExecutionResult result) {
        CompletableFuture<ExecutionResult> completed = CompletableFuture.completedFuture(result);
        CompletableFuture<ExecutionResult> prior = executions.putIfAbsent(key, completed);
        return prior == null ? result : duplicate(await(prior));
    }

    private static ExecutionResult await(CompletableFuture<ExecutionResult> future) {
        try {
            return future.join();
        } catch (CompletionException e) {
            return rejected("idempotency_ledger_failure", "idempotency ledger failure");
        }
    }

    private static ExecutionResult duplicate(ExecutionResult result) {
        return new ExecutionResult(result.output(), result.errorCode(), result.errorMessage(),
                result.executed(), true, result.durationMs(), result.gateResult());
    }

    private static ExecutionResult rejected(String code, String message) {
        return rejected(code, message, null);
    }

    private static ExecutionResult rejected(String code, String message, ActionGate.GateResult gate) {
        return new ExecutionResult(ToolOutput.fail(code), code, message,
                false, false, 0L, gate);
    }

    private static long elapsed(long started) {
        return Math.max(0L, System.currentTimeMillis() - started);
    }

    private static String safeToolName(Tool<?> tool) {
        return tool == null || tool.name() == null ? "<unknown>" : tool.name();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ToolOutput invokeFixedTool(Tool tool, ToolInput input, ToolContext context) {
        return ((Tool) tool).call(input, context);
    }

    /** Map human-readable gate text to a stable, non-sensitive reason code. */
    private static String reasonCode(String reason) {
        if (reason == null || reason.isBlank()) return "action_gate_denied";
        String normalized = reason.trim().toLowerCase(java.util.Locale.ROOT);
        if (normalized.matches("[a-z0-9_:-]+")) return normalized;
        if (normalized.contains("changed")) return "action_digest_changed";
        if (normalized.contains("approval") || normalized.contains("human")) return "approval_denied";
        if (normalized.contains("delegat")) return "delegation_denied";
        return "policy_denied";
    }

    @FunctionalInterface
    interface ToolInvocation<I extends ToolInput> {
        ToolOutput invoke(Tool<I> tool, I input, ToolContext context) throws Exception;
    }

    @FunctionalInterface
    public interface InvocationDecorator {
        ToolOutput invoke(ToolLeaf leaf) throws Exception;
    }

    @FunctionalInterface
    public interface ToolLeaf {
        ToolOutput invoke() throws Exception;
    }

    /** Structured result consumed by QueryEngine and tests; no raw input is retained. */
    public record ExecutionResult(ToolOutput output,
                                  String errorCode,
                                  String errorMessage,
                                  boolean executed,
                                  boolean duplicate,
                                  long durationMs,
                                  ActionGate.GateResult gateResult) {
        public boolean success() {
            return errorCode == null && output != null && output.success();
        }
    }

    /**
     * Derived action identity. The digest is deliberately not part of the key:
     * changing parameters under the same action identity must be rejected,
     * never treated as a second permitted side effect.
     */
    private record IdempotencyKey(String organizationId, String runId, String actionId,
                                  String idempotencyKey, String toolName, String actionDigest) {
        static IdempotencyKey from(ActionEnvelope envelope) {
            return new IdempotencyKey(stable(envelope.tenantId()), stable(envelope.runId()),
                    stable(envelope.actionId()), stable(envelope.idempotencyKey()),
                    envelope.toolName(), stable(envelope.actionDigest()));
        }

        private static String stable(String value) {
            return value == null || value.isBlank() ? "<none>" : value;
        }
    }
}
