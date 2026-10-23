package com.ouisani.aios.core.team;

import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.util.Objects;

/**
 * Application port for delivering a canonical team shutdown request.
 *
 * <p>The old request API only carried a team name, a legacy agent id and
 * prose.  This port accepts the already-built QUESTION envelope so the
 * canonical message service remains responsible for Run, Organization,
 * AgentInstance and Delegation authorization.</p>
 */
@FunctionalInterface
public interface TeamShutdownRequestMessageSender {

    DeliveryResult deliver(TeamManager.TeamState team,
                           String requesterId,
                           AgentMessageEnvelope message);

    record DeliveryResult(Status status, String reasonCode) {
        public DeliveryResult {
            status = Objects.requireNonNull(status,
                    "shutdown request delivery status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode,
                    "shutdown request delivery reason must not be null");
        }

        public boolean accepted() {
            return status == Status.ACCEPTED;
        }

        public static DeliveryResult acceptedResult() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_REQUEST_DELIVERED");
        }

        public static DeliveryResult idempotent() {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_SHUTDOWN_REQUEST_IDEMPOTENT");
        }

        public static DeliveryResult rejected(String reasonCode) {
            return new DeliveryResult(Status.REJECTED, reasonCode);
        }
    }

    enum Status { ACCEPTED, REJECTED }
}
