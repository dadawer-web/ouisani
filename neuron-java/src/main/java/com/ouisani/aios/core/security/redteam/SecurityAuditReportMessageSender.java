package com.ouisani.aios.core.security.redteam;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

/**
 * Explicit delivery port for a structured security-audit result.
 *
 * <p>The red-team agent is an experimental producer.  It must be given a
 * canonical Run/identity/delegation context before a report can cross the
 * compatibility mailbox projection.  There is deliberately no overload for
 * a free-text recipient or {@code MailMessage}.</p>
 */
public interface SecurityAuditReportMessageSender {

    DeliveryResult send(AgentMessageEnvelope reportMessage);

    enum Outcome { SENT, DUPLICATE, REJECTED, EVIDENCE_GAP, DELIVERY_FAILED }

    record DeliveryResult(Outcome outcome,
                          StableId messageId,
                          StableId evidenceId,
                          String reasonCode) {
        public DeliveryResult {
            outcome = java.util.Objects.requireNonNull(outcome,
                    "security report outcome must not be null");
            reasonCode = java.util.Objects.requireNonNull(reasonCode,
                    "security report reason must not be null");
        }

        public boolean accepted() {
            return outcome == Outcome.SENT || outcome == Outcome.DUPLICATE;
        }

        public static DeliveryResult rejected(String reasonCode) {
            return new DeliveryResult(Outcome.REJECTED, null, null,
                    reasonCode == null || reasonCode.isBlank()
                            ? "SECURITY_REPORT_REJECTED" : reasonCode);
        }
    }
}
