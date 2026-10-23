package com.ouisani.aios.core.team;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.util.Objects;

/** Canonical application port for rejecting a persisted team shutdown request. */
@FunctionalInterface
public interface TeamShutdownRejectionMessageSender {

    DeliveryResult reject(TeamManager.TeamState team,
                          String leadId,
                          StableId requestMessageId,
                          AgentMessageEnvelope rejectionMessage);

    record DeliveryResult(Status status, String reasonCode) {
        public DeliveryResult {
            status = Objects.requireNonNull(status,
                    "shutdown rejection delivery status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode,
                    "shutdown rejection delivery reason must not be null");
        }

        public boolean accepted() {
            return status == Status.ACCEPTED;
        }

        public static DeliveryResult acceptedResult() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_REJECTED");
        }

        public static DeliveryResult idempotent() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_REJECTION_IDEMPOTENT");
        }

        public static DeliveryResult rejected(String reasonCode) {
            return new DeliveryResult(Status.REJECTED, reasonCode);
        }
    }

    enum Status { ACCEPTED, REJECTED }
}
