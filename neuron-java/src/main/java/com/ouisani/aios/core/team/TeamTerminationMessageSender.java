package com.ouisani.aios.core.team;

import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Application port for terminating the members of a legacy team.
 *
 * <p>The port deliberately accepts already-built canonical envelopes.  A
 * team name and a legacy agent id are not enough authority to create a
 * control message: the caller must supply the Organization/Run/AgentInstance
 * and Delegation context that will be validated by the canonical message
 * service.</p>
 */
@FunctionalInterface
public interface TeamTerminationMessageSender {

    DeliveryResult deliver(TeamManager.TeamState team,
                           String requesterId,
                           CanonicalTerminationContext context);

    /**
     * Immutable per-member canonical termination messages.  The map key is
     * intentionally repeated in the envelope target so a display-name or
     * accidental map entry cannot redirect a termination signal.
     */
    record CanonicalTerminationContext(Map<String, AgentMessageEnvelope> messages) {
        public CanonicalTerminationContext {
            if (messages == null || messages.isEmpty()) {
                throw new IllegalArgumentException("canonical termination messages are required");
            }
            LinkedHashMap<String, AgentMessageEnvelope> copy = new LinkedHashMap<>();
            for (Map.Entry<String, AgentMessageEnvelope> entry : messages.entrySet()) {
                String target = Objects.requireNonNull(entry.getKey(),
                        "termination target must not be null");
                if (target.isBlank() || !target.equals(target.trim())) {
                    throw new IllegalArgumentException("termination target is invalid");
                }
                AgentMessageEnvelope message = Objects.requireNonNull(entry.getValue(),
                        "termination message must not be null");
                if (message.toAgentInstanceId() == null
                        || !target.equals(message.toAgentInstanceId().value())) {
                    throw new IllegalArgumentException("termination target does not match message");
                }
                copy.put(target, message);
            }
            messages = Map.copyOf(copy);
        }

        public Set<String> targetIds() {
            return messages.keySet();
        }

        public AgentMessageEnvelope messageFor(String targetId) {
            return messages.get(targetId);
        }
    }

    record DeliveryResult(Status status, String reasonCode, int acceptedCount) {
        public DeliveryResult {
            status = Objects.requireNonNull(status, "termination delivery status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode,
                    "termination delivery reason must not be null");
            if (acceptedCount < 0) {
                throw new IllegalArgumentException("accepted termination count must not be negative");
            }
            if (status == Status.ACCEPTED && acceptedCount == 0) {
                throw new IllegalArgumentException("accepted termination needs one message");
            }
        }

        public boolean accepted() {
            return status == Status.ACCEPTED;
        }

        public static DeliveryResult accepted(int count) {
            return new DeliveryResult(Status.ACCEPTED, "TEAM_TERMINATION_DELIVERED", count);
        }

        public static DeliveryResult rejected(String reasonCode, int acceptedCount) {
            return new DeliveryResult(acceptedCount == 0 ? Status.REJECTED : Status.PARTIAL,
                    reasonCode, acceptedCount);
        }
    }

    enum Status { ACCEPTED, REJECTED, PARTIAL }
}
