package com.ouisani.aios.core.controlplane.domain.incident;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Immutable durable Incident projection and operator lifecycle fact. */
public record Incident(
        StableId incidentId,
        String incidentKey,
        IncidentType type,
        IncidentSeverity severity,
        IncidentStatus status,
        IncidentImpact impact,
        Instant firstObservedAt,
        Instant lastObservedAt,
        List<StableId> evidenceRefs,
        String recommendedAction,
        String acknowledgedBy,
        Instant acknowledgedAt,
        Instant resolvedAt,
        long occurrenceCount,
        long version
) {
    /** Compatibility constructor for the pre-v38 Incident shape. */
    public Incident(StableId incidentId, String incidentKey, IncidentType type,
                    IncidentSeverity severity, IncidentStatus status, IncidentImpact impact,
                    Instant firstObservedAt, Instant lastObservedAt, List<StableId> evidenceRefs,
                    String recommendedAction, String acknowledgedBy, Instant acknowledgedAt,
                    Instant resolvedAt, long version) {
        this(incidentId, incidentKey, type, severity, status, impact, firstObservedAt,
                lastObservedAt, evidenceRefs, recommendedAction, acknowledgedBy, acknowledgedAt,
                resolvedAt, 1, version);
    }

    public Incident {
        incidentId = Objects.requireNonNull(incidentId, "incident id must not be null");
        incidentKey = required(incidentKey, "incident key", 256);
        type = Objects.requireNonNull(type, "incident type must not be null");
        severity = Objects.requireNonNull(severity, "incident severity must not be null");
        status = Objects.requireNonNull(status, "incident status must not be null");
        impact = Objects.requireNonNull(impact, "incident impact must not be null");
        firstObservedAt = Objects.requireNonNull(firstObservedAt, "first observed time must not be null");
        lastObservedAt = Objects.requireNonNull(lastObservedAt, "last observed time must not be null");
        if (lastObservedAt.isBefore(firstObservedAt)) {
            throw new IllegalArgumentException("incident observed times must be ordered");
        }
        evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
        recommendedAction = required(recommendedAction, "recommended action", 2000);
        acknowledgedBy = normalize(acknowledgedBy, "acknowledgedBy", 256);
        if (status == IncidentStatus.ACKNOWLEDGED
                && (acknowledgedBy == null || acknowledgedAt == null)) {
            throw new IllegalArgumentException("acknowledged incident needs operator and time");
        }
        resolvedAt = status == IncidentStatus.RESOLVED
                ? Objects.requireNonNull(resolvedAt, "resolved incident needs resolvedAt")
                : resolvedAt;
        if (status != IncidentStatus.RESOLVED && resolvedAt != null) {
            throw new IllegalArgumentException("unresolved incident must not have resolvedAt");
        }
        if (occurrenceCount <= 0) {
            throw new IllegalArgumentException("incident occurrence count must be positive");
        }
        if (version < 0) throw new IllegalArgumentException("incident version must not be negative");
    }

    private static String required(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return EvidenceSanitizer.redact(result);
    }

    private static String normalize(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.equals(value) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
