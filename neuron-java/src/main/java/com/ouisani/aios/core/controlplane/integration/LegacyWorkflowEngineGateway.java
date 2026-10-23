package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.WorkflowEnginePort;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;
import com.ouisani.aios.user.apps.omnifactory.WorkflowEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;

/**
 * Explicit compatibility adapter for the old DAG engine.
 *
 * <p>This class is the only new control-plane integration point that knows
 * the legacy WorkflowEngine.  It receives already-resolved assignments and
 * emits a deprecation warning; it does not perform selection or global
 * fallback.  Moving legacy workflow execution behind this adapter lets the
 * HTTP gateway use the same routing boundary as future AgentAdapters.</p>
 */
@Deprecated(forRemoval = false)
public final class LegacyWorkflowEngineGateway implements WorkflowEnginePort {

    private static final Logger log = LoggerFactory.getLogger(LegacyWorkflowEngineGateway.class);
    private final WorkflowEngine engine;

    public LegacyWorkflowEngineGateway(WorkflowEngine engine) {
        this.engine = Objects.requireNonNull(engine, "workflow engine must not be null");
    }

    public static LegacyWorkflowEngineGateway instance() {
        return new LegacyWorkflowEngineGateway(WorkflowEngine.getInstance());
    }

    /** Installs the composition-owned canonical task sender into the legacy engine. */
    public void installCanonicalTaskSender(WorkflowTaskMessageSender sender) {
        engine.installCanonicalTaskSender(Objects.requireNonNull(sender,
                "workflow task sender must not be null"));
    }

    public void clearCanonicalTaskSender(WorkflowTaskMessageSender sender) {
        engine.clearCanonicalTaskSender(sender);
    }

    /** Installs the composition-owned canonical lifecycle control sender. */
    public void installCanonicalControlSender(WorkflowControlMessageSender sender) {
        engine.installCanonicalControlSender(Objects.requireNonNull(sender,
                "workflow control sender must not be null"));
    }

    public void clearCanonicalControlSender(WorkflowControlMessageSender sender) {
        engine.clearCanonicalControlSender(sender);
    }

    @Override
    public ExecutionResult execute(CanonicalRunManifest manifest,
                                   Map<StableId, ExecutorRouter.RouteDecision> assignments) {
        return execute(manifest, assignments, null);
    }

    @Override
    public ExecutionResult execute(CanonicalRunManifest manifest,
                                   Map<StableId, ExecutorRouter.RouteDecision> assignments,
                                   WorkflowEnginePort.CanonicalExecutionContext context) {
        Objects.requireNonNull(manifest, "canonical run manifest must not be null");
        Map<StableId, ExecutorRouter.RouteDecision> resolved =
                WorkflowEnginePort.immutableAssignments(assignments);
        if (resolved.size() != manifest.nodes().size()
                || !resolved.keySet().containsAll(manifest.nodes().stream()
                .map(com.ouisani.aios.core.controlplane.domain.mission.RunNode::nodeId).toList())) {
            return ExecutionResult.rejected("ASSIGNMENT_RESOLUTION_REQUIRED",
                    "legacy workflow requires one resolved assignment per run node");
        }
        log.warn("[ControlPlane] legacy WorkflowEngine compatibility path used for runId={} nodes={}; "
                        + "migrate to an AgentAdapter execution port",
                manifest.runId().value(), resolved.size());
        try {
            if (context == null) {
                engine.executeCanonical(manifest, resolved);
            } else {
                engine.executeCanonical(manifest, resolved, context);
            }
            return ExecutionResult.acceptedResult();
        } catch (RuntimeException failure) {
            // Keep failure structure stable and never expose the old engine's
            // exception text or internal object graph to the HTTP response.
            log.error("[ControlPlane] legacy WorkflowEngine rejected canonical runId={}",
                    manifest.runId().value());
            return ExecutionResult.rejected("LEGACY_WORKFLOW_REJECTED",
                    "legacy workflow compatibility execution was rejected");
        }
    }
}
