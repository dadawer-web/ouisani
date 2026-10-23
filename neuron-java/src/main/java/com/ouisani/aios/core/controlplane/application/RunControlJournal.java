package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Explicit write boundary for Run control facts.  Implementations persist the
 * same structured event and redacted evidence record; the service never writes
 * a timeline or evidence table directly.
 */
public interface RunControlJournal {

    long nextSequence(StableId organizationId, StableId runId);

    AppendResult append(EventEnvelope event, EvidenceRecord evidence);

    /**
     * Appends a control event and its optional checkpoint atomically when the
     * journal supports durable checkpoints.  Legacy/in-memory journals keep
     * their existing behavior and may ignore the additional fact.
     */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunCheckpoint checkpoint) {
        return append(event, evidence);
    }

    /** Appends a human continuation authorization with the control event atomically when supported. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeAuthorization authorization) {
        return append(event, evidence);
    }

    /** Appends a newly issued manual-Resume lease atomically when supported. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeLease lease) {
        return append(event, evidence);
    }

    /** Consumes one Resume lease and its control event atomically when supported. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeLeaseConsumption consumption) {
        return append(event, evidence);
    }

    /** Records one result returned by an admitted read-only Resume callback. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeResultFact result) {
        return append(event, evidence);
    }

    /** Persists the reservation made before an external read-only Adapter call. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeAdapterDispatchFact dispatch) {
        return append(event, evidence);
    }

    /** Records an explicit operator resolution for an ambiguous dispatch. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeAdapterDispatchResolutionFact resolution) {
        return append(event, evidence);
    }

    /** Writes a result and acknowledges its prior Adapter dispatch atomically when supported. */
    default AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                RunResumeResultFact result,
                                RunResumeAdapterDispatchFact dispatch) {
        return append(event, evidence, result);
    }

    /** Returns a durable restart status when the implementation has one. */
    default Optional<String> currentStatus(StableId organizationId, StableId runId) {
        return Optional.empty();
    }

    /**
     * Optional durable callback check.  Legacy/in-memory journals return empty
     * and retain their source-compatible behavior; SQLite compositions use
     * the AgentInstance/ExecutionLease fact source.
     */
    default Optional<RuntimeAgentLeaseRepository.CallbackValidation> validateRuntimeCallback(
            RuntimeAgentLeaseRepository.Callback callback) {
        return Optional.empty();
    }

    /** Marks non-terminal runs interrupted at an explicit process boundary. */
    default void recoverAfterStartup() {
        // In-memory and test journals have no durable process boundary.
    }

    default List<EventEnvelope> events(StableId organizationId, StableId runId) {
        return List.of();
    }

    record AppendResult(boolean accepted, String reasonCode) {
        public AppendResult {
            reasonCode = reasonCode == null ? "" : reasonCode;
        }

        public static AppendResult acceptedResult() {
            return new AppendResult(true, "");
        }

        public static AppendResult rejectedResult(String reasonCode) {
            return new AppendResult(false, Objects.requireNonNull(reasonCode));
        }
    }
}
