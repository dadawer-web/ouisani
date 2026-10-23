package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/**
 * Port for one explicitly requested external status observation.  It is a
 * query boundary only: implementations must not start work, retry in the
 * background, or turn UNKNOWN into a successful result.
 */
public interface RunExternalStatusPort {

    StatusResult query(StatusQuery query);

    record StatusQuery(
            StableId organizationId,
            StableId runId,
            StableId dispatchId,
            StableId resumeLeaseId,
            StableId executorId,
            String idempotencyKey,
            Instant requestedAt) {
        public StatusQuery {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            dispatchId = Objects.requireNonNull(dispatchId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            executorId = Objects.requireNonNull(executorId);
            idempotencyKey = requiredText(idempotencyKey, "idempotencyKey", 256);
            requestedAt = Objects.requireNonNull(requestedAt);
        }
    }

    record StatusResult(
            Status status,
            StableId organizationId,
            StableId runId,
            StableId dispatchId,
            StableId resumeLeaseId,
            StableId executorId,
            Instant observedAt,
            String errorCode) {
        public StatusResult {
            status = Objects.requireNonNull(status);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            dispatchId = Objects.requireNonNull(dispatchId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            executorId = Objects.requireNonNull(executorId);
            observedAt = Objects.requireNonNull(observedAt);
            if (errorCode != null && (errorCode.isBlank() || !errorCode.equals(errorCode.trim())
                    || errorCode.length() > 128)) {
                throw new IllegalArgumentException("errorCode is invalid");
            }
            if ((status == Status.CONFIRMED || status == Status.FAILED) && errorCode != null) {
                throw new IllegalArgumentException("terminal status cannot carry an error code");
            }
            if ((status == Status.UNKNOWN || status == Status.REJECTED) && errorCode == null) {
                throw new IllegalArgumentException("uncertain status needs an error code");
            }
        }
    }

    enum Status {
        CONFIRMED,
        FAILED,
        UNKNOWN,
        REJECTED
    }

    private static String requiredText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }
}
