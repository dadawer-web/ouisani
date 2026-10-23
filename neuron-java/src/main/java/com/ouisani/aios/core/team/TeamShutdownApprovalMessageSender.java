package com.ouisani.aios.core.team;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.util.Objects;

/**
 * Application port for approving a canonical team shutdown request.
 *
 * <p>The legacy approval method carried only a team name and a display agent
 * id.  This port requires the durable request message id and a structured
 * answer envelope, so a lead cannot approve an unknown, cross-run, or
 * otherwise unbound shutdown request.</p>
 */
@FunctionalInterface
public interface TeamShutdownApprovalMessageSender {

    DeliveryResult approve(TeamManager.TeamState team,
                           String leadId,
                           StableId requestMessageId,
                           AgentMessageEnvelope approvalMessage);

    record DeliveryResult(Status status, String reasonCode) {
        public DeliveryResult {
            status = Objects.requireNonNull(status,
                    "shutdown approval delivery status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode,
                    "shutdown approval delivery reason must not be null");
        }

        public boolean accepted() {
            return status == Status.ACCEPTED;
        }

        public static DeliveryResult acceptedResult() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_APPROVED");
        }

        public static DeliveryResult idempotent() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_APPROVAL_IDEMPOTENT");
        }

        public static DeliveryResult rejected(String reasonCode) {
            return new DeliveryResult(Status.REJECTED, reasonCode);
        }
    }

    enum Status { ACCEPTED, REJECTED }
}
