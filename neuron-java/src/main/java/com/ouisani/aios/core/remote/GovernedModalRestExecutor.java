package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;

import java.util.Objects;

/**
 * Governed application facade for the Modal REST remote leaf.
 *
 * <p>The injected {@link ModalRestExecutor} is a fixed transport.  It is not
 * looked up from a registry at execution time.  The only call to that
 * transport is made by a Tool leaf reached through {@link GovernedToolExecutor},
 * so identity, delegation, policy, approval, digest re-check and the process
 * durable Action Ledger all remain in one order.</p>
 *
 * <p>A complete canonical evidence context is required before the remote
 * request is sent.  The context is deliberately caller supplied: this facade
 * never invents organization, route, delegation, policy, approval or result
 * identifiers for a legacy caller.</p>
 */
public final class GovernedModalRestExecutor {

    public static final String TOOL_NAME = "remote_modal_rest";

    private final ModalRestExecutor transport;
    private final GovernedToolExecutor governedTools;
    private final ActionLedgerRepository actionLedger;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Tool<RemoteCommandInput> fixedTool;

    public GovernedModalRestExecutor(ModalRestExecutor transport,
                                      ActionGate actionGate,
                                      DelegationLeaseService delegationLeases,
                                      AdapterExecutionEvidenceRepository evidence) {
        this(transport, actionGate, delegationLeases,
                new ActionLedgerRepository(Objects.requireNonNull(evidence,
                        "remote execution evidence must not be null").connectionFactory()), evidence);
    }

    /**
     * Explicit durable composition for the migrated Modal REST leaf.  The
     * ledger must use the same SQLite database as the evidence facts so a
     * fresh process can replay a completed result without contacting Modal.
     */
    public GovernedModalRestExecutor(ModalRestExecutor transport,
                                     ActionGate actionGate,
                                     DelegationLeaseService delegationLeases,
                                     ActionLedgerRepository actionLedger,
                                     AdapterExecutionEvidenceRepository evidence) {
        this(transport,
                new GovernedToolExecutor(actionGate, delegationLeases,
                        Objects.requireNonNull(actionLedger,
                                "durable action ledger must not be null")),
                actionLedger, evidence);
    }

    private GovernedModalRestExecutor(ModalRestExecutor transport,
                                      GovernedToolExecutor governedTools,
                                      ActionLedgerRepository actionLedger,
                                      AdapterExecutionEvidenceRepository evidence) {
        this.transport = Objects.requireNonNull(transport, "remote transport must not be null");
        this.governedTools = Objects.requireNonNull(governedTools,
                "governed tool executor must not be null");
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "durable action ledger must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "remote execution evidence repository must not be null");
        this.fixedTool = new ModalRestTool();
    }

    /**
     * Execute one fixed Modal REST leaf.  Missing context, missing evidence or
     * an invalid binding returns a structured rejection and never contacts the
     * endpoint.
     */
    public ExecutionResult execute(ActionEnvelope envelope,
                                   RemoteExecutorConfig config,
                                   String command,
                                   String workingDir,
                                   ToolContext context,
                                   PermissionChecker checker,
                                   DelegationLeaseService.ActionContext delegationContext,
                                   RemoteExecutionEvidenceContext evidenceContext) {
        String structuralFailure = validateRequest(envelope, config, command, context,
                delegationContext, evidenceContext);
        if (structuralFailure != null) return rejected(structuralFailure);

        RemoteCommandInput input = new RemoteCommandInput(config, command, workingDir);
        if (!envelope.actionDigest().equals(envelope.recomputeDigest(input.toJson()))) {
            return rejected("action_digest_invalid");
        }

        try {
            evidence.recordRoute(evidenceContext.route());
            evidence.recordAction(evidenceContext.action());
        } catch (RuntimeException failure) {
            return rejected("evidence_precondition_failed");
        }

        GovernedToolExecutor.ExecutionResult governed;
        try {
            governed = governedTools.execute(envelope, fixedTool, input, context,
                    checker == null ? new PermissionChecker() : checker, delegationContext);
        } catch (RuntimeException failure) {
            return rejected("governed_execution_failed");
        }

        RemoteResult remote = remoteResult(governed);
        String evidenceError = recordResult(evidenceContext, remote, governed);
        if (evidenceError != null) {
            return new ExecutionResult(remote, governed, evidenceError, true);
        }
        return new ExecutionResult(remote, governed,
                governed.success() ? "REMOTE_EXECUTED" : safeGovernanceCode(governed), false);
    }

    /** The exact fixed tool binding exposed to architecture and contract tests. */
    public String fixedToolName() {
        return fixedTool.name();
    }

    /** The durable ledger bound to this exact remote execution leaf. */
    public ActionLedgerRepository actionLedger() {
        return actionLedger;
    }

    private String validateRequest(ActionEnvelope envelope,
                                   RemoteExecutorConfig config,
                                   String command,
                                   ToolContext context,
                                   DelegationLeaseService.ActionContext delegationContext,
                                   RemoteExecutionEvidenceContext evidenceContext) {
        if (envelope == null) return "missing_action_envelope";
        if (config == null || !"modal-rest".equals(config.type())) {
            return "remote_executor_binding_mismatch";
        }
        if (command == null || command.isBlank()) return "remote_command_missing";
        if (context == null || !envelope.agentId().equals(context.agentId())) {
            return "remote_identity_missing_or_mismatched";
        }
        if (!TOOL_NAME.equals(envelope.toolName())) return "remote_tool_binding_mismatch";
        if (delegationContext == null) return "delegation_context_missing";
        if (evidenceContext == null || !evidenceContext.matches(envelope)) {
            return "evidence_context_missing_or_mismatched";
        }
        return null;
    }

    private String recordResult(RemoteExecutionEvidenceContext context,
                                RemoteResult remote,
                                GovernedToolExecutor.ExecutionResult governed) {
        String status;
        if (governed.duplicate()) {
            status = remote.success() ? "SUCCEEDED" : "FAILED";
        } else if (!governed.executed()) {
            status = "REJECTED";
        } else if (remote.success()) {
            status = "SUCCEEDED";
        } else {
            status = "FAILED";
        }
        String summary = remote.success()
                ? "modal-rest remote execution completed"
                : EvidenceSanitizer.redact("modal-rest remote execution " + status);
        AdapterExecutionEvidenceRepository.ActionFact action = context.action();
        AdapterExecutionEvidenceRepository.RouteFact route = context.route();
        try {
            evidence.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(
                    context.resultId(), action.organizationId(), action.runId(), action.nodeId(),
                    route.routeDecisionId(), action.delegationId(), action.policyDecisionId(),
                    action.approvalId(), action.actionId(), action.agentInstanceId(),
                    route.executorId(), status, summary, java.time.Instant.now()));
            return null;
        } catch (RuntimeException failure) {
            // The remote side effect may already have happened.  Do not hide
            // this as an ordinary remote failure; callers must surface the
            // explicit evidence gap and avoid automatic replay.
            return "evidence_result_write_failed";
        }
    }

    private static RemoteResult remoteResult(GovernedToolExecutor.ExecutionResult governed) {
        if (governed == null) return RemoteResult.configError("remote_execution_rejected");
        if (governed.output() instanceof RemoteToolOutput output) return output.result();
        if (governed.duplicate() && governed.success()) {
            return RemoteResult.success("remote result replayed", 0L);
        }
        String code = governed.errorCode() == null ? "remote_execution_rejected" : governed.errorCode();
        return RemoteResult.configError(code);
    }

    private static String safeGovernanceCode(GovernedToolExecutor.ExecutionResult result) {
        String code = result.errorCode();
        if (code == null || code.isBlank() || !code.matches("[a-z0-9_:-]{1,128}")) {
            return "remote_execution_rejected";
        }
        return code;
    }

    private static ExecutionResult rejected(String code) {
        String safe = code == null || !code.matches("[a-z0-9_:-]{1,128}")
                ? "remote_execution_rejected" : code;
        return new ExecutionResult(RemoteResult.configError(safe), null, safe, false);
    }

    /** Stable, reference-only evidence context required by this remote leaf. */
    public record RemoteExecutionEvidenceContext(
            AdapterExecutionEvidenceRepository.RouteFact route,
            AdapterExecutionEvidenceRepository.ActionFact action,
            StableId resultId) {
        public RemoteExecutionEvidenceContext {
            route = Objects.requireNonNull(route, "remote route evidence must not be null");
            action = Objects.requireNonNull(action, "remote action evidence must not be null");
            resultId = Objects.requireNonNull(resultId, "remote result evidence must not be null");
            if (!route.organizationId().equals(action.organizationId())
                    || !route.runId().equals(action.runId())
                    || !route.routeDecisionId().equals(action.routeDecisionId())
                    || !route.agentInstanceId().equals(action.agentInstanceId())) {
                throw new IllegalArgumentException("remote evidence scope is inconsistent");
            }
        }

        boolean matches(ActionEnvelope envelope) {
            return envelope.tenantId() != null
                    && envelope.tenantId().equals(action.organizationId().value())
                    && envelope.runId() != null
                    && envelope.runId().equals(action.runId().value())
                    && envelope.actionId() != null
                    && envelope.actionId().equals(action.actionId().value())
                    && envelope.delegationId() != null
                    && envelope.delegationId().equals(action.delegationId().value())
                    && envelope.executorId() != null
                    && envelope.executorId().equals(route.executorId().value())
                    && envelope.policyDecisionId() != null
                    && envelope.policyDecisionId().equals(action.policyDecisionId().value())
                    && Objects.equals(envelope.approvalId(),
                    action.approvalId() == null ? null : action.approvalId().value())
                    && envelope.actionDigest().equals(action.actionDigest())
                    && envelope.agentId().equals(action.agentInstanceId().value());
        }
    }

    /** Input is immutable and its JSON deliberately excludes all SecretRef values. */
    public record RemoteCommandInput(RemoteExecutorConfig config,
                                     String command,
                                     String workingDir) implements ToolInput {
        public RemoteCommandInput {
            config = Objects.requireNonNull(config, "remote config must not be null");
            command = Objects.requireNonNull(command, "remote command must not be null");
            if (command.isBlank()) throw new IllegalArgumentException("remote command must not be blank");
            workingDir = workingDir == null ? "" : workingDir;
        }

        @Override
        public String toJson() {
            return "{\"executorType\":\"modal-rest\",\"command\":\""
                    + escape(command) + "\",\"workingDir\":\"" + escape(workingDir) + "\"}";
        }

        private static String escape(String value) {
            return value.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\r", "\\r").replace("\n", "\\n");
        }
    }

    public record ExecutionResult(RemoteResult remoteResult,
                                  GovernedToolExecutor.ExecutionResult governance,
                                  String reasonCode,
                                  boolean evidenceGap) {
        public ExecutionResult {
            remoteResult = Objects.requireNonNull(remoteResult, "remote result must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "remote reason code must not be null");
        }

        public boolean success() {
            return !evidenceGap && remoteResult.success()
                    && governance != null && governance.success();
        }

        public boolean executed() {
            return governance != null && governance.executed();
        }

        public boolean duplicate() {
            return governance != null && governance.duplicate();
        }
    }

    private final class ModalRestTool implements Tool<RemoteCommandInput> {
        @Override public String name() { return TOOL_NAME; }
        @Override public String description() { return "Governed Modal REST remote execution"; }
        @Override public String inputSchema() {
            return "{\"type\":\"object\",\"required\":[\"command\"]}";
        }

        @Override
        public ToolOutput call(RemoteCommandInput input, ToolContext context) {
            return new RemoteToolOutput(transport.executeTransport(
                    input.config(), input.command(), input.workingDir()));
        }
    }

    private record RemoteToolOutput(RemoteResult result) implements ToolOutput {
        @Override public boolean success() { return result.success(); }

        @Override
        public String toText() {
            return result.success() ? "remote execution completed" : "remote execution failed";
        }
    }
}
