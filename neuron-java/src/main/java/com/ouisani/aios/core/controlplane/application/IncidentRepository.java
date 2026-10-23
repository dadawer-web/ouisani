package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentStatus;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** Durable, scope-aware Incident lifecycle with incident-key deduplication. */
public final class IncidentRepository {

    private static final Gson JSON = new Gson();
    private static final Type ID_LIST_TYPE = new TypeToken<List<String>>() { }.getType();

    private final SqliteConnectionFactory database;
    private final WriteFailureInjector failureInjector;

    public IncidentRepository(SqliteConnectionFactory database) {
        this(database, WriteFailureInjector.NONE);
    }

    /** Package-private fault-injection boundary used by transaction rollback tests. */
    IncidentRepository(SqliteConnectionFactory database, WriteFailureInjector failureInjector) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.failureInjector = Objects.requireNonNull(failureInjector,
                "incident failure injector must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /**
     * Compatibility lookup. New application code should call the explicit
     * scoped or global method so an unscoped read is visible in code review.
     */
    @Deprecated(forRemoval = false)
    public Optional<Incident> find(StableId organizationId, StableId incidentId) {
        return organizationId == null ? findGlobal(incidentId) : findScoped(organizationId, incidentId);
    }

    /** Reads an Incident only inside the caller's organization scope. */
    public Optional<Incident> findScoped(StableId organizationId, StableId incidentId) {
        Objects.requireNonNull(organizationId, "organization scope must not be null");
        Objects.requireNonNull(incidentId, "incident id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            String sql = "SELECT " + COLUMNS + " FROM incidents WHERE incident_id = ?"
                    + " AND organization_id = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, incidentId.value());
                statement.setString(2, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(read(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Explicit system/operator lookup for organization-less incidents. */
    public Optional<Incident> findGlobal(StableId incidentId) {
        Objects.requireNonNull(incidentId, "incident id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM incidents"
                            + " WHERE incident_id = ? AND organization_id IS NULL")) {
                statement.setString(1, incidentId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(read(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Compatibility query; null means the explicitly authorized global view. */
    @Deprecated(forRemoval = false)
    public List<Incident> findAll(StableId organizationId) {
        return organizationId == null ? findAllGlobal() : findAllScoped(organizationId);
    }

    /** Queries only the requested organization; null is never accepted. */
    public List<Incident> findAllScoped(StableId organizationId) {
        Objects.requireNonNull(organizationId, "organization scope must not be null");
        return SqliteTransaction.execute(database, connection -> {
            String sql = "SELECT " + COLUMNS + " FROM incidents WHERE organization_id = ?"
                    + " ORDER BY last_observed_at DESC, incident_id ASC";
            List<Incident> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Explicit system/operator query for organization-less incidents. */
    public List<Incident> findAllGlobal() {
        return SqliteTransaction.execute(database, connection -> {
            List<Incident> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM incidents WHERE organization_id IS NULL"
                            + " ORDER BY last_observed_at DESC, incident_id ASC")) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Returns incidents for one Run, always requiring its organization scope. */
    public List<Incident> findAllForRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization scope must not be null");
        Objects.requireNonNull(runId, "run scope must not be null");
        return findByScope("run_id = ?", List.of(organizationId.value(), runId.value()));
    }

    /** Returns incidents for one Node inside one scoped Run. */
    public List<Incident> findAllForNode(StableId organizationId, StableId runId,
                                         StableId nodeId) {
        Objects.requireNonNull(organizationId, "organization scope must not be null");
        Objects.requireNonNull(runId, "run scope must not be null");
        Objects.requireNonNull(nodeId, "node scope must not be null");
        return findByScope("run_id = ? AND node_id = ?",
                List.of(organizationId.value(), runId.value(), nodeId.value()));
    }

    /** Returns incidents for one ExecutionLease inside one scoped Run. */
    public List<Incident> findAllForLease(StableId organizationId, StableId runId,
                                          StableId leaseId) {
        Objects.requireNonNull(organizationId, "organization scope must not be null");
        Objects.requireNonNull(runId, "run scope must not be null");
        Objects.requireNonNull(leaseId, "lease scope must not be null");
        return findByScope("run_id = ? AND lease_id = ?",
                List.of(organizationId.value(), runId.value(), leaseId.value()));
    }

    private List<Incident> findByScope(String predicate, List<String> values) {
        return SqliteTransaction.execute(database, connection -> {
            List<Incident> result = new ArrayList<>();
            String sql = "SELECT " + COLUMNS + " FROM incidents WHERE organization_id = ? AND "
                    + predicate + " ORDER BY last_observed_at DESC, incident_id ASC";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < values.size(); index++) {
                    statement.setString(index + 1, values.get(index));
                }
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Opens or updates an incident, atomically merging duplicate alerts by incidentKey. */
    public MutationResult openOrUpdate(OpenCommand command) {
        Objects.requireNonNull(command, "incident open command must not be null");
        return SqliteTransaction.execute(database, connection -> openOrUpdateOnConnection(connection,
                command));
    }

    public MutationResult acknowledge(AcknowledgeCommand command) {
        Objects.requireNonNull(command, "incident acknowledge command must not be null");
        return SqliteTransaction.execute(database, connection -> {
            Incident current = findOnConnection(connection, command.incidentId());
            if (current == null || !inScope(current, command.organizationId())) {
                return rejected(Outcome.NOT_FOUND, "INCIDENT_NOT_FOUND");
            }
            if (command.expectedVersion() != null
                    && current.version() != command.expectedVersion()) {
                return rejected(Outcome.CONFLICT, "INCIDENT_VERSION_CONFLICT");
            }
            if (current.status() == IncidentStatus.RESOLVED) {
                return rejected(Outcome.REJECTED, "INCIDENT_ALREADY_RESOLVED");
            }
            if (current.status() == IncidentStatus.ACKNOWLEDGED) {
                return new MutationResult(Outcome.IDEMPOTENT, current, "");
            }
            if (!current.status().canTransitionTo(IncidentStatus.ACKNOWLEDGED)) {
                return rejected(Outcome.REJECTED, "INCIDENT_STATUS_TRANSITION_REJECTED");
            }
            Instant acknowledgedAt = command.acknowledgedAt();
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE incidents
                       SET status = 'ACKNOWLEDGED', acknowledged_by = ?, acknowledged_at = ?,
                           version = version + 1, updated_at = ?
                     WHERE incident_id = ? AND version = ?
                    """)) {
                statement.setString(1, command.acknowledgedBy());
                statement.setLong(2, acknowledgedAt.toEpochMilli());
                statement.setLong(3, acknowledgedAt.toEpochMilli());
                statement.setString(4, current.incidentId().value());
                statement.setLong(5, current.version());
                if (statement.executeUpdate() != 1) {
                    return rejected(Outcome.CONFLICT, "INCIDENT_VERSION_CONFLICT");
                }
            }
            Incident updated = findOnConnection(connection, command.incidentId());
            failureInjector.afterFactMutation("INCIDENT_ACKNOWLEDGED", updated);
            persistLifecycleEvent(connection, updated, ControlPlaneEvent.Type.INCIDENT_ACKNOWLEDGED,
                    acknowledgedAt);
            return new MutationResult(Outcome.UPDATED, updated, "");
        });
    }

    public MutationResult resolve(ResolveCommand command) {
        Objects.requireNonNull(command, "incident resolve command must not be null");
        return SqliteTransaction.execute(database, connection -> {
            Incident current = findOnConnection(connection, command.incidentId());
            if (current == null || !inScope(current, command.organizationId())) {
                return rejected(Outcome.NOT_FOUND, "INCIDENT_NOT_FOUND");
            }
            if (command.expectedVersion() != null
                    && current.version() != command.expectedVersion()) {
                return rejected(Outcome.CONFLICT, "INCIDENT_VERSION_CONFLICT");
            }
            if (current.status() == IncidentStatus.RESOLVED) {
                return new MutationResult(Outcome.IDEMPOTENT, current, "");
            }
            if (!current.status().canTransitionTo(IncidentStatus.RESOLVED)) {
                return rejected(Outcome.REJECTED, "INCIDENT_STATUS_TRANSITION_REJECTED");
            }
            Instant resolvedAt = command.resolvedAt();
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE incidents
                       SET status = 'RESOLVED', resolved_at = ?, version = version + 1,
                           updated_at = ?
                     WHERE incident_id = ? AND version = ?
                    """)) {
                statement.setLong(1, resolvedAt.toEpochMilli());
                statement.setLong(2, resolvedAt.toEpochMilli());
                statement.setString(3, current.incidentId().value());
                statement.setLong(4, current.version());
                if (statement.executeUpdate() != 1) {
                    return rejected(Outcome.CONFLICT, "INCIDENT_VERSION_CONFLICT");
                }
            }
            Incident updated = findOnConnection(connection, command.incidentId());
            failureInjector.afterFactMutation("INCIDENT_RESOLVED", updated);
            persistLifecycleEvent(connection, updated, ControlPlaneEvent.Type.INCIDENT_RESOLVED,
                    resolvedAt);
            return new MutationResult(Outcome.UPDATED, updated, "");
        });
    }

    private MutationResult openOrUpdateOnConnection(Connection connection, OpenCommand command)
            throws SQLException {
        Incident current = findByKeyOnConnection(connection, command.incidentKey(),
                command.impact().organizationId());
        if (current == null) {
            // A second process can win the scoped incident-key race.  A
            // conflict-free insert keeps that race a deduplicated update
            // instead of an opaque constraint error.
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO incidents(
                        incident_id, incident_key, type, severity, status,
                        organization_id, run_id, executor_id, node_id,
                        agent_instance_id, lease_id, provider_key, current_action,
                    evidence_refs_json, recommended_action, first_observed_at,
                    last_observed_at, acknowledged_by, acknowledged_at, resolved_at,
                    occurrence_count, version, updated_at)
                    VALUES (?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL, 1, 0, ?)
                    ON CONFLICT DO NOTHING
                    """)) {
                bindOpen(statement, command);
                if (statement.executeUpdate() == 1) {
                    Incident created = findByKeyOnConnection(connection, command.incidentKey(),
                            command.impact().organizationId());
                    failureInjector.afterFactMutation("INCIDENT_OPENED", created);
                    persistLifecycleEvent(connection, created, ControlPlaneEvent.Type.INCIDENT_OPENED,
                            command.observedAt());
                    return new MutationResult(Outcome.CREATED, created, "");
                }
            }
            current = findByKeyOnConnection(connection, command.incidentKey(),
                    command.impact().organizationId());
        }
        if (current == null) return rejected(Outcome.CONFLICT, "INCIDENT_KEY_RACE");
        IncidentStatus nextStatus = current.status() == IncidentStatus.RESOLVED
                ? IncidentStatus.OPEN : current.status();
        String acknowledgedBy = nextStatus == IncidentStatus.OPEN
                ? null : current.acknowledgedBy();
        Instant acknowledgedAt = nextStatus == IncidentStatus.OPEN
                ? null : current.acknowledgedAt();
        long occurrenceCount = command.observedAt().isAfter(current.lastObservedAt())
                ? current.occurrenceCount() + 1 : current.occurrenceCount();
        Incident candidate = new Incident(current.incidentId(), current.incidentKey(), command.type(),
                stronger(current.severity(), command.severity()), nextStatus, command.impact(),
                current.firstObservedAt(), later(current.lastObservedAt(), command.observedAt()),
                mergeRefs(current.evidenceRefs(), command.evidenceRefs()),
                command.recommendedAction(), acknowledgedBy, acknowledgedAt, null,
                occurrenceCount, current.version());
        if (!materiallyChanged(current, candidate)
                && !candidate.lastObservedAt().isAfter(current.lastObservedAt())) {
            return new MutationResult(Outcome.IDEMPOTENT, current, "", false);
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE incidents
                   SET type = ?, severity = ?, status = ?, organization_id = ?, run_id = ?,
                       executor_id = ?, node_id = ?, agent_instance_id = ?, lease_id = ?,
                       provider_key = ?, current_action = ?, evidence_refs_json = ?, recommended_action = ?,
                       last_observed_at = ?, acknowledged_by = ?, acknowledged_at = ?,
                       resolved_at = ?, occurrence_count = ?, version = version + 1, updated_at = ?
                 WHERE incident_id = ? AND version = ?
                """)) {
            bindUpdate(statement, candidate, command.observedAt());
            statement.setString(20, current.incidentId().value());
            statement.setLong(21, current.version());
            if (statement.executeUpdate() != 1) {
                return rejected(Outcome.CONFLICT, "INCIDENT_VERSION_CONFLICT");
            }
        }
        Incident updated = findByKeyOnConnection(connection, command.incidentKey(),
                command.impact().organizationId());
        boolean lifecycleChanged = materiallyChanged(current, updated);
        if (lifecycleChanged) {
            failureInjector.afterFactMutation("INCIDENT_UPDATED", updated);
            persistLifecycleEvent(connection, updated, ControlPlaneEvent.Type.INCIDENT_UPDATED,
                    command.observedAt());
        }
        return new MutationResult(Outcome.UPDATED, updated, "", lifecycleChanged);
    }

    private static void bindOpen(PreparedStatement statement, OpenCommand command)
            throws SQLException {
        IncidentImpact impact = command.impact();
        statement.setString(1, command.incidentId().value());
        statement.setString(2, command.incidentKey());
        statement.setString(3, command.type().name());
        statement.setString(4, command.severity().name());
        nullable(statement, 5, impact.organizationId());
        nullable(statement, 6, impact.runId());
        nullable(statement, 7, impact.executorId());
        nullable(statement, 8, impact.nodeId());
        nullable(statement, 9, impact.agentInstanceId());
        nullable(statement, 10, impact.leaseId());
        nullable(statement, 11, impact.providerKey());
        nullable(statement, 12, impact.currentAction());
        statement.setString(13, idsJson(command.evidenceRefs()));
        statement.setString(14, command.recommendedAction());
        statement.setLong(15, command.observedAt().toEpochMilli());
        statement.setLong(16, command.observedAt().toEpochMilli());
        statement.setLong(17, command.observedAt().toEpochMilli());
    }

    private static void bindUpdate(PreparedStatement statement, Incident value,
                                   Instant updatedAt) throws SQLException {
        IncidentImpact impact = value.impact();
        statement.setString(1, value.type().name());
        statement.setString(2, value.severity().name());
        statement.setString(3, value.status().name());
        nullable(statement, 4, impact.organizationId());
        nullable(statement, 5, impact.runId());
        nullable(statement, 6, impact.executorId());
        nullable(statement, 7, impact.nodeId());
        nullable(statement, 8, impact.agentInstanceId());
        nullable(statement, 9, impact.leaseId());
        nullable(statement, 10, impact.providerKey());
        nullable(statement, 11, impact.currentAction());
        statement.setString(12, idsJson(value.evidenceRefs()));
        statement.setString(13, value.recommendedAction());
        statement.setLong(14, value.lastObservedAt().toEpochMilli());
        nullable(statement, 15, value.acknowledgedBy());
        nullable(statement, 16, value.acknowledgedAt());
        nullable(statement, 17, value.resolvedAt());
        statement.setLong(18, value.occurrenceCount());
        statement.setLong(19, updatedAt.toEpochMilli());
    }

    private static Incident findOnConnection(Connection connection, StableId incidentId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM incidents WHERE incident_id = ?")) {
            statement.setString(1, incidentId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static Incident findByKeyOnConnection(Connection connection, String incidentKey,
                                                   StableId organizationId)
            throws SQLException {
        String sql = organizationId == null
                ? "SELECT " + COLUMNS + " FROM incidents WHERE incident_key = ?"
                        + " AND organization_id IS NULL"
                : "SELECT " + COLUMNS + " FROM incidents WHERE incident_key = ?"
                        + " AND organization_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, incidentKey);
            if (organizationId != null) statement.setString(2, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static Incident read(ResultSet rows) throws SQLException {
        List<String> references = JSON.fromJson(rows.getString("evidence_refs_json"), ID_LIST_TYPE);
        if (references == null) references = List.of();
        return new Incident(
                new StableId(rows.getString("incident_id")),
                rows.getString("incident_key"),
                IncidentType.valueOf(rows.getString("type")),
                IncidentSeverity.valueOf(rows.getString("severity")),
                IncidentStatus.valueOf(rows.getString("status")),
                new IncidentImpact(nullableId(rows.getString("organization_id")),
                        nullableId(rows.getString("run_id")), nullableId(rows.getString("executor_id")),
                        nullableId(rows.getString("node_id")),
                        nullableId(rows.getString("agent_instance_id")),
                        nullableId(rows.getString("lease_id")), rows.getString("current_action"),
                        rows.getString("provider_key")),
                Instant.ofEpochMilli(rows.getLong("first_observed_at")),
                Instant.ofEpochMilli(rows.getLong("last_observed_at")),
                references.stream().map(StableId::new).toList(),
                rows.getString("recommended_action"), rows.getString("acknowledged_by"),
                nullableInstant(rows.getLong("acknowledged_at"), rows.wasNull()),
                nullableInstant(rows.getLong("resolved_at"), rows.wasNull()),
                rows.getLong("occurrence_count"),
                rows.getLong("version"));
    }

    private static boolean inScope(Incident incident, StableId organizationId) {
        StableId actual = incident.impact().organizationId();
        return Objects.equals(actual, organizationId);
    }

    private static IncidentSeverity stronger(IncidentSeverity left, IncidentSeverity right) {
        return left.atLeast(right) ? left : right;
    }

    private static Instant later(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }

    private static List<StableId> mergeRefs(List<StableId> existing, List<StableId> incoming) {
        LinkedHashSet<StableId> merged = new LinkedHashSet<>(existing);
        merged.addAll(incoming == null ? List.of() : incoming);
        return merged.stream().limit(64).toList();
    }

    private static boolean materiallyChanged(Incident before, Incident after) {
        return before.type() != after.type()
                || before.severity() != after.severity()
                || before.status() != after.status()
                || !Objects.equals(before.impact(), after.impact())
                || !Objects.equals(before.evidenceRefs(), after.evidenceRefs())
                || !Objects.equals(before.recommendedAction(), after.recommendedAction())
                || !Objects.equals(before.acknowledgedBy(), after.acknowledgedBy())
                || !Objects.equals(before.acknowledgedAt(), after.acknowledgedAt())
                || !Objects.equals(before.resolvedAt(), after.resolvedAt());
    }

    private static String idsJson(List<StableId> values) {
        return JSON.toJson((values == null ? List.<StableId>of() : values).stream()
                .map(StableId::value).distinct().limit(64).toList());
    }

    private static MutationResult rejected(Outcome outcome, String reason) {
        return new MutationResult(outcome, null, reason);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static void nullable(PreparedStatement statement, int index, Instant value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.INTEGER);
        else statement.setLong(index, value.toEpochMilli());
    }

    private static StableId nullableId(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static Instant nullableInstant(long value, boolean wasNull) {
        return wasNull ? null : Instant.ofEpochMilli(value);
    }

    /**
     * Writes the durable timeline fact and retryable outbox entry while the
     * Incident row transaction is still open.  No transport subscriber is
     * called here: publication is a separate, recoverable concern.
     */
    private static void persistLifecycleEvent(Connection connection, Incident incident,
                                               ControlPlaneEvent.Type type, Instant eventAt)
            throws SQLException {
        Objects.requireNonNull(incident, "incident event fact must not be null");
        Objects.requireNonNull(type, "incident event type must not be null");
        Objects.requireNonNull(eventAt, "incident event time must not be null");
        long sequence = nextSequence(connection, incident.impact().runId());
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                eventId(incident, type), type, sequence, eventAt,
                "incident-" + digest(incident.incidentId().value()),
                new EventPayload.Data("incident.lifecycle", eventFields(incident)),
                incident.impact().organizationId(), incident.impact().executorId(), null,
                incident.impact().agentInstanceId(), null, null, incident.impact().runId(),
                incident.impact().nodeId(), null);
        String payload = payloadJson(event);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp, trace_id,
                    organization_id, executor_id, agent_profile_id, agent_instance_id,
                    resource_space_id, mission_id, run_id, node_id, policy_set_id,
                    payload_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, event.eventId().value());
            statement.setString(2, event.schemaVersion().toString());
            statement.setString(3, event.type().name());
            statement.setLong(4, event.sequence());
            statement.setLong(5, event.timestamp().toEpochMilli());
            nullable(statement, 6, event.traceId());
            nullable(statement, 7, event.organizationId());
            nullable(statement, 8, event.executorId());
            nullable(statement, 9, event.agentProfileId());
            nullable(statement, 10, event.agentInstanceId());
            nullable(statement, 11, event.resourceSpaceId());
            nullable(statement, 12, event.missionId());
            nullable(statement, 13, event.runId());
            nullable(statement, 14, event.nodeId());
            nullable(statement, 15, event.policySetId());
            statement.setString(16, payload);
            statement.setLong(17, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(
                    outbox_id, event_id, channel, payload_json, created_at, status)
                VALUES (?, ?, ?, ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "outbox-" + event.eventId().value());
            statement.setString(2, event.eventId().value());
            statement.setString(3, "controlplane." + type.name().toLowerCase(Locale.ROOT));
            statement.setString(4, payload);
            statement.setLong(5, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
    }

    private static long nextSequence(Connection connection, StableId runId) throws SQLException {
        if (runId == null) return 0;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) FROM timeline_events WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return 1;
                long current = rows.getLong(1);
                if (current == Long.MAX_VALUE) {
                    throw new SQLException("run timeline sequence exhausted");
                }
                return Math.max(1, current + 1);
            }
        }
    }

    private static StableId eventId(Incident incident, ControlPlaneEvent.Type type) {
        return new StableId("incident-event-" + digest(incident.incidentId().value()
                + ":" + incident.version() + ":" + type.name()));
    }

    private static java.util.Map<String, String> eventFields(Incident incident) {
        IncidentImpact impact = incident.impact();
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("incidentId", incident.incidentId().value());
        fields.put("incidentKey", incident.incidentKey());
        fields.put("type", incident.type().name());
        fields.put("severity", incident.severity().name());
        fields.put("status", incident.status().name());
        fields.put("version", Long.toString(incident.version()));
        put(fields, "organizationId", impact.organizationId());
        put(fields, "runId", impact.runId());
        put(fields, "executorId", impact.executorId());
        put(fields, "nodeId", impact.nodeId());
        put(fields, "agentInstanceId", impact.agentInstanceId());
        put(fields, "leaseId", impact.leaseId());
        if (impact.providerKey() != null) fields.put("providerKey", impact.providerKey());
        if (impact.currentAction() != null) fields.put("currentAction", impact.currentAction());
        fields.put("evidenceRefs", idsJson(incident.evidenceRefs()));
        fields.put("recommendedAction", incident.recommendedAction());
        fields.put("occurrenceCount", Long.toString(incident.occurrenceCount()));
        return fields;
    }

    private static void put(java.util.Map<String, String> fields, String name, StableId value) {
        if (value != null) fields.put(name, value.value());
    }

    private static String payloadJson(EventEnvelope event) {
        JsonObject result = new JsonObject();
        result.addProperty("kind", event.payload().kind());
        JsonObject fields = new JsonObject();
        event.payload().fields().forEach(fields::addProperty);
        result.add("fields", fields);
        return JSON.toJson(result);
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes, 0, 16);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required for incident event IDs", failure);
        }
    }

    private static final String COLUMNS = "incident_id, incident_key, type, severity, status, "
            + "organization_id, run_id, executor_id, node_id, agent_instance_id, lease_id, "
            + "provider_key, current_action, evidence_refs_json, "
            + "recommended_action, first_observed_at, last_observed_at, acknowledged_by, "
            + "acknowledged_at, resolved_at, occurrence_count, version";

    @FunctionalInterface
    interface WriteFailureInjector {
        WriteFailureInjector NONE = (operation, incident) -> { };

        void afterFactMutation(String operation, Incident incident);
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        IDEMPOTENT,
        NOT_FOUND,
        CONFLICT,
        REJECTED
    }

    public record MutationResult(Outcome outcome, Incident value, String reasonCode,
                                 boolean eventPersisted) {
        public MutationResult(Outcome outcome, Incident value, String reasonCode) {
            this(outcome, value, reasonCode,
                    outcome == Outcome.CREATED || outcome == Outcome.UPDATED);
        }

        public MutationResult {
            outcome = Objects.requireNonNull(outcome, "incident outcome must not be null");
            reasonCode = reasonCode == null ? "" : reasonCode;
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.IDEMPOTENT;
        }
    }

    public record OpenCommand(
            StableId incidentId,
            String incidentKey,
            IncidentType type,
            IncidentSeverity severity,
            IncidentImpact impact,
            List<StableId> evidenceRefs,
            String recommendedAction,
            Instant observedAt
    ) {
        public OpenCommand {
            incidentId = Objects.requireNonNull(incidentId, "incident id must not be null");
            incidentKey = required(incidentKey, "incident key");
            type = Objects.requireNonNull(type, "incident type must not be null");
            severity = Objects.requireNonNull(severity, "incident severity must not be null");
            impact = Objects.requireNonNull(impact, "incident impact must not be null");
            evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
            recommendedAction = required(recommendedAction, "recommended action");
            observedAt = Objects.requireNonNull(observedAt, "incident observedAt must not be null");
            if (observedAt.toEpochMilli() < 0) {
                throw new IllegalArgumentException("incident observedAt must not be negative");
            }
        }
    }

    public record AcknowledgeCommand(StableId organizationId, StableId incidentId,
                                     String acknowledgedBy, Instant acknowledgedAt,
                                     Long expectedVersion) {
        public AcknowledgeCommand(StableId organizationId, StableId incidentId,
                                  String acknowledgedBy, Instant acknowledgedAt) {
            this(organizationId, incidentId, acknowledgedBy, acknowledgedAt, null);
        }

        public AcknowledgeCommand {
            incidentId = Objects.requireNonNull(incidentId, "incident id must not be null");
            acknowledgedBy = required(acknowledgedBy, "acknowledgedBy");
            acknowledgedAt = checkedTime(acknowledgedAt, "acknowledgedAt");
            if (expectedVersion != null && expectedVersion < 0) {
                throw new IllegalArgumentException("expected incident version must not be negative");
            }
        }
    }

    public record ResolveCommand(StableId organizationId, StableId incidentId,
                                 Instant resolvedAt, Long expectedVersion) {
        public ResolveCommand(StableId organizationId, StableId incidentId, Instant resolvedAt) {
            this(organizationId, incidentId, resolvedAt, null);
        }

        public ResolveCommand {
            incidentId = Objects.requireNonNull(incidentId, "incident id must not be null");
            resolvedAt = checkedTime(resolvedAt, "resolvedAt");
            if (expectedVersion != null && expectedVersion < 0) {
                throw new IllegalArgumentException("expected incident version must not be negative");
            }
        }
    }

    private static String required(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > 2000) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    private static Instant checkedTime(Instant value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.toEpochMilli() < 0) throw new IllegalArgumentException(field + " must not be negative");
        return value;
    }
}
