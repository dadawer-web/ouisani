package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.message.AgentMessageDelegationAuthorizer;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;

import java.util.Objects;

/** Application adapter that reuses P2-02's complete chain validator. */
public final class DelegationLeaseAgentMessageAuthorizer
        implements AgentMessageDelegationAuthorizer {

    private final DelegationLeaseService leases;

    public DelegationLeaseAgentMessageAuthorizer(DelegationLeaseService leases) {
        this.leases = Objects.requireNonNull(leases, "delegation lease service must not be null");
    }

    @Override
    public Decision authorize(AgentMessageEnvelope message) {
        if (message.delegationId() == null) {
            return message.messageType() == AgentMessageType.TASK_HANDOFF
                    ? denied("MESSAGE_DELEGATION_REQUIRED")
                    : allowed("MESSAGE_DELEGATION_NOT_REQUIRED");
        }
        if (message.messageType() == AgentMessageType.TASK_HANDOFF) {
            TaskHandoffPayload handoff = (TaskHandoffPayload) message.payload();
            DelegationLeaseService.ValidationResult handoffExpiry = leases.validateHandoff(
                    message.organizationId(), message.runId(), message.fromAgentInstanceId(),
                    message.delegationId(), handoff.expiresAt());
            if (!handoffExpiry.allowed()) return denied(handoffExpiry.reasonCode());
            for (String capability : handoff.allowedCapabilities()) {
                DelegationLeaseService.ValidationResult result = leases.validateAction(
                        new DelegationLeaseService.ActionContext(
                                message.organizationId(), message.runId(),
                                message.fromAgentInstanceId(), message.delegationId(), capability,
                                handoff.resourceScope()));
                if (!result.allowed()) return denied(result.reasonCode());
            }
            return allowed("DELEGATION_CHAIN_VALID");
        }
        DelegationLeaseService.ValidationResult result = leases.validateDelegationReference(
                message.organizationId(), message.runId(), message.fromAgentInstanceId(),
                message.delegationId());
        return result.allowed() ? allowed(result.reasonCode()) : denied(result.reasonCode());
    }

    private static Decision allowed(String code) {
        return new Decision(AgentMessageDelegationAuthorizer.Outcome.ALLOWED, code);
    }

    private static Decision denied(String code) {
        return new Decision(AgentMessageDelegationAuthorizer.Outcome.DENIED, code);
    }
}
