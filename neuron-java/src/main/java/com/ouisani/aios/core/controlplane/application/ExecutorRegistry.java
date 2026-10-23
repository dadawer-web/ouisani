package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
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
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Application service for registering Executors and tracking their latest
 * health state.  It has no adapter, tool, HTTP or UI lifecycle of its own.
 * Every write is performed through the injected SQLite boundary and every
 * event is sent through the injected DomainEventPublisher port.
 */
public final class ExecutorRegistry {

    private static final Gson GSON = new Gson();
    private static final Type OPERATION_LIST_TYPE = new TypeToken<List<String>>() { }.getType();

    private final SqliteConnectionFactory database;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object writeLock = new Object();

    public ExecutorRegistry(SqliteConnectionFactory database, DomainEventPublisher publisher) {
        this(database, publisher, Clock.systemUTC());
    }

    public ExecutorRegistry(SqliteConnectionFactory database,
                            DomainEventPublisher publisher,
                            Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        // Startup owns migration execution.  The runner is idempotent and the
        // P0-08 baseline definitions are passed through unchanged.
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Registers an Executor or returns a deterministic idempotent/conflict result. */
    public RegistrationResult register(RegistrationRequest request) {
        Objects.requireNonNull(request, "registration request must not be null");
        synchronized (writeLock) {
            String fingerprint = fingerprint(request);
            PendingMutation<RegistrationResult> pending = SqliteTransaction.execute(
                    database, connection -> registerInTransaction(request, fingerprint, connection));
            return publish(pending);
        }
    }

    /**
     * Records only the latest heartbeat in the registry row.  Equal or older
     * observedAt values are stale and cannot overwrite a newer state.
     */
    public HealthResult heartbeat(HealthUpdate update) {
        Objects.requireNonNull(update, "health update must not be null");
        synchronized (writeLock) {
            PendingMutation<HealthResult> pending = SqliteTransaction.execute(
                    database, connection -> heartbeatInTransaction(update, connection));
            return publish(pending);
        }
    }

    public HealthResult quarantine(StableId executorId, long observedAt, String reasonCode) {
        return heartbeat(new HealthUpdate(executorId, observedAt,
                ExecutorStatus.QUARANTINED, reasonCode));
    }

    public Optional<ExecutorSnapshot> find(StableId executorId) {
        Objects.requireNonNull(executorId, "executor id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(readSnapshot(connection, executorId)));
    }

    /** Returns a stable, id-sorted snapshot for read-only control-plane projections. */
    public List<ExecutorSnapshot> findAll() {
        return SqliteTransaction.execute(database, connection -> {
            List<ExecutorSnapshot> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT executor_id FROM executor_registry ORDER BY executor_id ASC");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    ExecutorSnapshot snapshot = readSnapshot(connection,
                            new StableId(rows.getString("executor_id")));
                    if (snapshot != null) result.add(snapshot);
                }
            }
            return List.copyOf(result);
        });
    }

    /** Only AVAILABLE Executors may receive a new Assignment. */
    public boolean isAssignable(StableId executorId) {
        return find(executorId).map(snapshot -> snapshot.registration().isAvailable())
                .orElse(false);
    }

    private RegistrationMutation registerInTransaction(RegistrationRequest request,
                                                       String fingerprint,
                                                       Connection connection) throws SQLException {
        ExecutorRow byKey = readRowByRegistrationKey(connection, request.idempotencyKey());
        if (byKey != null) {
            if (fingerprint.equals(byKey.registrationFingerprint())) {
                return new RegistrationMutation(
                        new RegistrationResult(Outcome.IDEMPOTENT, toSnapshot(connection, byKey),
                                null, null), null);
            }
            return new RegistrationMutation(RegistrationResult.conflict(
                    "IDEMPOTENCY_KEY_CONFLICT", "registration idempotency key is already used"), null);
        }

        ExecutorRow existing = readRow(connection, request.executorId());
        if (existing != null) {
            if (!existing.protocolVersion().equals(request.protocolVersion())) {
                return new RegistrationMutation(RegistrationResult.conflict(
                        "PROTOCOL_VERSION_CONFLICT",
                        "executor is already registered with another protocol version"), null);
            }
            return new RegistrationMutation(RegistrationResult.conflict(
                    "EXECUTOR_ALREADY_REGISTERED", "executor id is already registered"), null);
        }

        long now = checkedNow();
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO executor_registry(
                    executor_id, adapter_type, protocol_major, protocol_minor, status,
                    governance_level, registration_key, registration_fingerprint,
                    observed_at, registered_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                """)) {
            statement.setString(1, request.executorId().value());
            statement.setString(2, request.adapterType());
            statement.setInt(3, request.protocolVersion().major());
            statement.setInt(4, request.protocolVersion().minor());
            statement.setString(5, ExecutorStatus.REGISTERING.name());
            statement.setString(6, request.governanceLevel().name());
            statement.setString(7, request.idempotencyKey());
            statement.setString(8, fingerprint);
            statement.setLong(9, now);
            statement.setLong(10, now);
            statement.executeUpdate();
        }
        insertCapabilities(connection, request.executorId(), request.capabilities());
        ExecutorSnapshot snapshot = readSnapshotRequired(connection, request.executorId());
        EventEnvelope event = event(ControlPlaneEvent.Type.EXECUTOR_REGISTERED,
                "executor.registered", request.executorId(), Map.of(
                        "adapterType", request.adapterType(),
                        "protocolVersion", request.protocolVersion().toString(),
                        "status", ExecutorStatus.REGISTERING.name(),
                        "governanceLevel", request.governanceLevel().name(),
                        "capabilityCount", Integer.toString(request.capabilities().size())));
        return new RegistrationMutation(
                new RegistrationResult(Outcome.CREATED, snapshot, null, null), event);
    }

    private HealthMutation heartbeatInTransaction(HealthUpdate update,
                                                  Connection connection) throws SQLException {
        ExecutorRow current = readRow(connection, update.executorId());
        if (current == null) {
            return new HealthMutation(HealthResult.failure(Outcome.NOT_FOUND,
                    "EXECUTOR_NOT_FOUND", "executor is not registered"), null);
        }
        if (update.observedAt() <= current.observedAt()) {
            return new HealthMutation(new HealthResult(Outcome.STALE,
                    toSnapshot(connection, current), null, null), null);
        }
        ExecutorStatus previous = current.status();
        if (update.status() != previous && !previous.canTransitionTo(update.status())) {
            return new HealthMutation(HealthResult.failure(Outcome.REJECTED,
                    "ILLEGAL_STATUS_TRANSITION", "executor status transition is not allowed"), null);
        }

        long now = checkedNow();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE executor_registry
                   SET status = ?, observed_at = ?, updated_at = ?
                 WHERE executor_id = ? AND observed_at < ?
                """)) {
            statement.setString(1, update.status().name());
            statement.setLong(2, update.observedAt());
            statement.setLong(3, now);
            statement.setString(4, update.executorId().value());
            statement.setLong(5, update.observedAt());
            if (statement.executeUpdate() != 1) {
                // The write lock protects this process; the predicate also
                // protects against a newer persisted heartbeat from another instance.
                ExecutorSnapshot latest = readSnapshotRequired(connection, update.executorId());
                return new HealthMutation(new HealthResult(Outcome.STALE, latest, null, null), null);
            }
        }
        ExecutorSnapshot snapshot = readSnapshotRequired(connection, update.executorId());
        if (update.status() == previous) {
            // High-frequency samples update only the current row; they are not
            // emitted as domain history records.
            return new HealthMutation(new HealthResult(Outcome.UPDATED, snapshot, null, null), null);
        }

        ControlPlaneEvent.Type type = update.status() == ExecutorStatus.QUARANTINED
                ? ControlPlaneEvent.Type.EXECUTOR_QUARANTINED
                : ControlPlaneEvent.Type.EXECUTOR_HEALTH_CHANGED;
        String kind = update.status() == ExecutorStatus.QUARANTINED
                ? "executor.quarantined" : "executor.health_changed";
        Map<String, String> fields = new HashMap<>();
        fields.put("previousStatus", previous.name());
        fields.put("status", update.status().name());
        fields.put("observedAt", Long.toString(update.observedAt()));
        if (update.reasonCode() != null) fields.put("reasonCode", update.reasonCode());
        EventEnvelope event = event(type, kind, update.executorId(), fields);
        return new HealthMutation(new HealthResult(Outcome.UPDATED, snapshot, null, null), event);
    }

    private EventEnvelope event(ControlPlaneEvent.Type type, String kind, StableId executorId,
                                Map<String, String> fields) {
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + UUID.randomUUID()), type, 0,
                Instant.ofEpochMilli(checkedNow()), "executor-registry",
                new EventPayload.Data(kind, fields), null, executorId,
                null, null, null, null, null, null, null);
    }

    private <T> T publish(PendingMutation<T> pending) {
        if (pending.event() == null) return pending.result();
        DomainEventPublisher.PublishResult result;
        try {
            result = publisher.publish(pending.event());
            if (result == null) {
                result = new DomainEventPublisher.PublishResult(
                        DomainEventPublisher.Outcome.REJECTED,
                        pending.event().eventId(), "publisher_returned_null");
            }
        } catch (RuntimeException failure) {
            result = new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED,
                    pending.event().eventId(), "publisher_exception");
        }
        if (pending.result() instanceof RegistrationResult registration) {
            @SuppressWarnings("unchecked")
            T typed = (T) registration.withEventResult(result);
            return typed;
        }
        if (pending.result() instanceof HealthResult health) {
            @SuppressWarnings("unchecked")
            T typed = (T) health.withEventResult(result);
            return typed;
        }
        throw new IllegalStateException("unsupported registry mutation result");
    }

    private static void insertCapabilities(Connection connection, StableId executorId,
                                           List<CapabilityDescriptor> capabilities)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO executor_capabilities(
                    executor_id, capability_id, capability_name, schema_major, schema_minor,
                    operations_json, minimum_governance)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (CapabilityDescriptor capability : capabilities) {
                statement.setString(1, executorId.value());
                statement.setString(2, capability.capabilityId().value());
                statement.setString(3, capability.name());
                statement.setInt(4, capability.schemaVersion().major());
                statement.setInt(5, capability.schemaVersion().minor());
                statement.setString(6, GSON.toJson(capability.operations().stream()
                        .sorted().toList()));
                statement.setString(7, capability.minimumGovernance().name());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private ExecutorSnapshot readSnapshotRequired(Connection connection, StableId executorId)
            throws SQLException {
        ExecutorSnapshot snapshot = readSnapshot(connection, executorId);
        if (snapshot == null) throw new IllegalStateException("executor row disappeared");
        return snapshot;
    }

    private ExecutorSnapshot readSnapshot(Connection connection, StableId executorId)
            throws SQLException {
        ExecutorRow row = readRow(connection, executorId);
        return row == null ? null : toSnapshot(connection, row);
    }

    private static ExecutorRow readRowByRegistrationKey(Connection connection, String key)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM executor_registry WHERE registration_key = ?")) {
            statement.setString(1, key);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRow(rows) : null;
            }
        }
    }

    private static ExecutorRow readRow(Connection connection, StableId executorId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM executor_registry WHERE executor_id = ?")) {
            statement.setString(1, executorId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRow(rows) : null;
            }
        }
    }

    private static ExecutorRow readRow(ResultSet rows) throws SQLException {
        return new ExecutorRow(
                new StableId(rows.getString("executor_id")),
                rows.getString("adapter_type"),
                new SchemaVersion(rows.getInt("protocol_major"), rows.getInt("protocol_minor")),
                ExecutorStatus.fromValue(rows.getString("status")),
                GovernanceLevel.fromValue(rows.getString("governance_level")),
                rows.getString("registration_key"),
                rows.getString("registration_fingerprint"),
                rows.getLong("observed_at"), rows.getLong("registered_at"),
                rows.getLong("updated_at"));
    }

    private static ExecutorSnapshot toSnapshot(Connection connection, ExecutorRow row)
            throws SQLException {
        List<CapabilityDescriptor> capabilities = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT capability_id, capability_name, schema_major, schema_minor,
                       operations_json, minimum_governance
                  FROM executor_capabilities
                 WHERE executor_id = ?
                 ORDER BY capability_id
                """)) {
            statement.setString(1, row.executorId().value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    List<String> operations = GSON.fromJson(
                            rows.getString("operations_json"), OPERATION_LIST_TYPE);
                    capabilities.add(new CapabilityDescriptor(
                            new StableId(rows.getString("capability_id")),
                            rows.getString("capability_name"),
                            new SchemaVersion(rows.getInt("schema_major"),
                                    rows.getInt("schema_minor")),
                            operations == null ? Set.of() : Set.copyOf(operations),
                            GovernanceLevel.fromValue(rows.getString("minimum_governance"))));
                }
            }
        }
        return new ExecutorSnapshot(new ExecutorRegistration(row.executorId(), row.adapterType(),
                row.protocolVersion(), row.status(), row.governanceLevel(), capabilities),
                row.observedAt(), row.registeredAt());
    }

    private long checkedNow() {
        long now = clock.millis();
        if (now < 0) throw new IllegalStateException("clock returned a negative timestamp");
        return now;
    }

    private static String fingerprint(RegistrationRequest request) {
        String canonicalCapabilities = request.capabilities().stream()
                .sorted(Comparator.comparing(capability -> capability.capabilityId().value()))
                .map(capability -> capability.capabilityId().value() + "|"
                        + capability.name() + "|" + capability.schemaVersion() + "|"
                        + capability.operations().stream().sorted().collect(Collectors.joining(","))
                        + "|" + capability.minimumGovernance().name())
                .collect(Collectors.joining(";"));
        String canonical = request.executorId().value() + "|" + request.adapterType() + "|"
                + request.protocolVersion() + "|" + request.governanceLevel().name()
                + "|" + canonicalCapabilities;
        try {
            return "sha256:" + java.util.HexFormat.of().formatHex(MessageDigest
                    .getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private record ExecutorRow(
            StableId executorId,
            String adapterType,
            SchemaVersion protocolVersion,
            ExecutorStatus status,
            GovernanceLevel governanceLevel,
            String registrationKey,
            String registrationFingerprint,
            long observedAt,
            long registeredAt,
            long updatedAt
    ) {
    }

    private record RegistrationMutation(RegistrationResult result, EventEnvelope event)
            implements PendingMutation<RegistrationResult> {
        @Override
        public RegistrationResult result() {
            return result;
        }

        @Override
        public EventEnvelope event() {
            return event;
        }
    }

    private record HealthMutation(HealthResult result, EventEnvelope event)
            implements PendingMutation<HealthResult> {
        @Override
        public HealthResult result() {
            return result;
        }

        @Override
        public EventEnvelope event() {
            return event;
        }
    }

    private interface PendingMutation<T> {
        T result();

        EventEnvelope event();
    }

    public enum Outcome {
        CREATED,
        IDEMPOTENT,
        UPDATED,
        STALE,
        CONFLICT,
        NOT_FOUND,
        REJECTED
    }

    public record RegistryError(String code, String message) {
        public RegistryError {
            code = requireCode(code);
            message = requireText(message, "error message");
        }
    }

    public record RegistrationRequest(
            StableId executorId,
            String adapterType,
            SchemaVersion protocolVersion,
            GovernanceLevel governanceLevel,
            List<CapabilityDescriptor> capabilities,
            String idempotencyKey
    ) {
        public RegistrationRequest {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            protocolVersion = Objects.requireNonNull(protocolVersion,
                    "protocol version must not be null");
            governanceLevel = Objects.requireNonNull(governanceLevel,
                    "governance level must not be null");
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            idempotencyKey = requireKey(idempotencyKey);
            // Reuse the domain invariant checks at the application boundary.
            new ExecutorRegistration(executorId, adapterType, protocolVersion,
                    ExecutorStatus.REGISTERING, governanceLevel, capabilities);
        }

        public RegistrationRequest(String executorId, String adapterType,
                                    SchemaVersion protocolVersion,
                                    GovernanceLevel governanceLevel,
                                    List<CapabilityDescriptor> capabilities,
                                    String idempotencyKey) {
            this(new StableId(executorId), adapterType, protocolVersion, governanceLevel,
                    capabilities, idempotencyKey);
        }
    }

    public record HealthUpdate(
            StableId executorId,
            long observedAt,
            ExecutorStatus status,
            String reasonCode
    ) {
        public HealthUpdate {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            if (observedAt < 0) throw new IllegalArgumentException("observedAt must not be negative");
            status = Objects.requireNonNull(status, "health status must not be null");
            if (status == ExecutorStatus.REGISTERING) {
                throw new IllegalArgumentException("heartbeat cannot move an executor to REGISTERING");
            }
            reasonCode = reasonCode == null || reasonCode.isBlank()
                    ? null : requireCode(reasonCode);
        }
    }

    public record ExecutorSnapshot(
            ExecutorRegistration registration,
            long observedAt,
            long registeredAt
    ) {
        public ExecutorSnapshot {
            registration = Objects.requireNonNull(registration, "registration must not be null");
            if (observedAt < 0 || registeredAt < 0) {
                throw new IllegalArgumentException("snapshot timestamps must not be negative");
            }
        }
    }

    public record RegistrationResult(
            Outcome outcome,
            ExecutorSnapshot snapshot,
            RegistryError error,
            DomainEventPublisher.PublishResult eventResult
    ) {
        public RegistrationResult {
            outcome = Objects.requireNonNull(outcome, "outcome must not be null");
            if ((outcome == Outcome.CREATED || outcome == Outcome.IDEMPOTENT)
                    && snapshot == null) {
                throw new IllegalArgumentException("accepted registration needs a snapshot");
            }
            if (outcome == Outcome.CONFLICT && error == null) {
                throw new IllegalArgumentException("conflict needs a structured error");
            }
        }

        private static RegistrationResult conflict(String code, String message) {
            return new RegistrationResult(Outcome.CONFLICT, null,
                    new RegistryError(code, message), null);
        }

        private RegistrationResult withEventResult(DomainEventPublisher.PublishResult result) {
            return new RegistrationResult(outcome, snapshot, error, result);
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.IDEMPOTENT;
        }
    }

    public record HealthResult(
            Outcome outcome,
            ExecutorSnapshot snapshot,
            RegistryError error,
            DomainEventPublisher.PublishResult eventResult
    ) {
        public HealthResult {
            outcome = Objects.requireNonNull(outcome, "outcome must not be null");
            if ((outcome == Outcome.UPDATED || outcome == Outcome.STALE)
                    && snapshot == null) {
                throw new IllegalArgumentException("health result needs a snapshot");
            }
        }

        private static HealthResult failure(Outcome outcome, String code, String message) {
            return new HealthResult(outcome, null, new RegistryError(code, message), null);
        }

        private HealthResult withEventResult(DomainEventPublisher.PublishResult result) {
            return new HealthResult(outcome, snapshot, error, result);
        }

        public boolean accepted() {
            return outcome == Outcome.UPDATED || outcome == Outcome.STALE;
        }
    }

    private static String requireKey(String value) {
        return requireCode(value, "idempotency key");
    }

    private static String requireCode(String value) {
        return requireCode(value, "code");
    }

    private static String requireCode(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value)
                || !result.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
