package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonObject;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import com.google.gson.Gson;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** SQLite repository for immutable AgentMessage envelopes and delivery facts. */
public final class AgentMessageRepository {

    private static final Gson JSON = new Gson();
    private final SqliteConnectionFactory database;

    public AgentMessageRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /**
     * Persists the message, its run timeline event and its outbox row in one
     * transaction.  The repository also checks all run/organization/agent
     * relationships so a caller cannot use the domain record as a scope token.
     */
    public AppendResult append(AgentMessageEnvelope message) {
        return append(message, "AgentMessageService");
    }

    /**
     * Persists a message and records the stable caller boundary in audit.
     * Source is metadata only; it is normalized to a safe code and never
     * stores message text, credentials, or exception bodies.
     */
    public AppendResult append(AgentMessageEnvelope message, String source) {
        Objects.requireNonNull(message, "message must not be null");
        String encoded = AgentMessageCodec.encode(message);
        long now = message.createdAt().toEpochMilli();
        String auditSource = safeSource(source);
        return SqliteTransaction.execute(database, connection -> appendInTransaction(
                connection, message, encoded, now, auditSource));
    }

    public Optional<StoredMessage> find(StableId messageId) {
        Objects.requireNonNull(messageId, "message id must not be null");
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT m.payload_json, d.status, d.reason_code, d.attempt_count, d.delivered_at
                       FROM agent_messages m
                       JOIN agent_message_deliveries d ON d.message_id = m.message_id
                      WHERE m.message_id = ?
                     """)) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(stored(rows));
            }
        } catch (SQLException failure) {
            throw new RepositoryException("MESSAGE_READ_FAILED", "message could not be read", failure);
        }
    }

    public List<StoredMessage> findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT m.payload_json, d.status, d.reason_code, d.attempt_count, d.delivered_at
                       FROM agent_messages m
                       JOIN agent_message_deliveries d ON d.message_id = m.message_id
                      WHERE m.organization_id = ? AND m.run_id = ?
                      ORDER BY m.sequence ASC, m.created_at ASC, m.message_id ASC
                     """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            List<StoredMessage> result = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(stored(rows));
            }
            return List.copyOf(result);
        } catch (SQLException failure) {
            throw new RepositoryException("MESSAGE_RUN_READ_FAILED", "messages could not be read", failure);
        }
    }

    /** Updates delivery facts without changing the immutable message envelope. */
    public DeliveryResult markDelivery(StableId messageId, DeliveryStatus status, String reasonCode) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(status, "delivery status must not be null");
        String reason = safeReason(reasonCode);
        return SqliteTransaction.execute(database, connection -> {
            String outcome = status == DeliveryStatus.PUBLISHED ? "PUBLISHED"
                    : status == DeliveryStatus.DUPLICATE ? "DUPLICATE" : "DELIVERY_FAILED";
            int changed;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE agent_message_deliveries
                       SET status = ?, reason_code = ?, attempt_count = attempt_count + 1,
                           delivered_at = ?
                     WHERE message_id = ?
                    """)) {
                statement.setString(1, status.name());
                statement.setString(2, reason);
                if (status == DeliveryStatus.FAILED) statement.setNull(3, java.sql.Types.INTEGER);
                else statement.setLong(3, System.currentTimeMillis());
                statement.setString(4, messageId.value());
                changed = statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("MESSAGE_DELIVERY_WRITE_FAILED",
                        "message delivery could not be updated", failure);
            }
            if (changed != 1) return new DeliveryResult(DeliveryOutcome.NOT_FOUND, messageId, "MESSAGE_NOT_FOUND");
            StoredScope scope = scope(connection, messageId);
            insertAudit(connection, messageId, scope, outcome, reason, "AgentMessageService",
                    System.currentTimeMillis(), "{}");
            return new DeliveryResult(DeliveryOutcome.UPDATED, messageId, reason);
        });
    }

    /** Records the stable conversion boundary used by a compatibility publisher. */
    public void recordConversion(StableId messageId, String source) {
        Objects.requireNonNull(messageId, "message id must not be null");
        SqliteTransaction.execute(database, connection -> {
            StoredScope scope = scope(connection, messageId);
            if (scope == null) return null;
            insertAudit(connection, messageId, scope, "CONVERTED", "MESSAGE_CONVERTED",
                    source == null || source.isBlank() ? "agent_message_publisher" : source,
                    System.currentTimeMillis(), "{}");
            return null;
        });
    }

    /**
     * Records the at-most-once boundary for a legacy compatibility
     * projection.  The canonical envelope remains immutable; the audit row
     * makes a claimed/accepted projection visible across a process restart.
     */
    public void recordCompatibilityProjection(StableId messageId,
                                               ProjectionOutcome outcome,
                                               String reasonCode,
                                               String source) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(outcome, "projection outcome must not be null");
        SqliteTransaction.execute(database, connection -> {
            StoredScope scope = scope(connection, messageId);
            if (scope == null) return null;
            String reason = safeReason(reasonCode);
            insertAudit(connection, messageId, scope, outcome.auditOutcome(), reason,
                    source == null || source.isBlank() ? "AgentMessageRepository" : source,
                    System.currentTimeMillis(), "{}");
            return null;
        });
    }

    public enum ProjectionOutcome {
        CLAIMED("CONVERTED"),
        ACCEPTED("CONVERTED"),
        FAILED("CONVERTED");

        private final String auditOutcome;

        ProjectionOutcome(String auditOutcome) {
            this.auditOutcome = auditOutcome;
        }

        String auditOutcome() {
            return auditOutcome;
        }
    }

    public List<AuditRecord> findAudit(StableId messageId) {
        Objects.requireNonNull(messageId, "message id must not be null");
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT audit_id, message_id, organization_id, run_id, outcome,
                            reason_code, source, created_at, details_json
                       FROM agent_message_audit
                      WHERE message_id = ?
                      ORDER BY audit_id ASC
                     """)) {
            statement.setString(1, messageId.value());
            List<AuditRecord> result = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(audit(rows));
            }
            return List.copyOf(result);
        } catch (SQLException failure) {
            throw new RepositoryException("MESSAGE_AUDIT_READ_FAILED", "message audit could not be read", failure);
        }
    }

    /** Exposes the caller-owned database to explicitly composed projections. */
    public SqliteConnectionFactory database() {
        return database;
    }

    /** Records a rejected message before it is eligible for persistence. */
    public void recordRejection(AgentMessageEnvelope message, String reasonCode, String source) {
        String reason = safeReason(reasonCode);
        long now = System.currentTimeMillis();
        SqliteTransaction.execute(database, connection -> {
            insertAudit(connection, message == null ? null : message.messageId(),
                    message == null ? null : new StoredScope(message.organizationId(), message.runId()),
                    "REJECTED", reason, source == null ? "AgentMessageService" : source,
                    now, "{}");
            return null;
        });
    }

    private AppendResult appendInTransaction(Connection connection, AgentMessageEnvelope message,
                                             String encoded, long now, String source) throws SQLException {
        Existing existing = existing(connection, message.messageId());
        if (existing != null) {
            if (existing.payloadJson().equals(encoded)) {
                insertAudit(connection, message.messageId(),
                        new StoredScope(message.organizationId(), message.runId()),
                        "DUPLICATE", "MESSAGE_IDEMPOTENT", "AgentMessageRepository", now, "{}");
                return new AppendResult(Outcome.DUPLICATE, message.messageId(),
                        "MESSAGE_IDEMPOTENT", null);
            }
            insertAudit(connection, message.messageId(),
                    new StoredScope(message.organizationId(), message.runId()),
                    "CONFLICT", "MESSAGE_ID_CONFLICT", "AgentMessageRepository", now, "{}");
            return new AppendResult(Outcome.CONFLICT, message.messageId(),
                    "MESSAGE_ID_CONFLICT", null);
        }

        String scopeError = validateScope(connection, message);
        if (scopeError != null) {
            insertAudit(connection, message.messageId(),
                    new StoredScope(message.organizationId(), message.runId()),
                    "REJECTED", scopeError, "AgentMessageRepository", now, "{}");
            return new AppendResult(Outcome.REJECTED, message.messageId(), scopeError, null);
        }
        long previousSequence = lastMessageSequence(connection, message);
        if (message.sequence() <= previousSequence) {
            String reason = "MESSAGE_SEQUENCE_NOT_MONOTONIC";
            insertAudit(connection, message.messageId(),
                    new StoredScope(message.organizationId(), message.runId()),
                    "REJECTED", reason, "AgentMessageRepository", now, "{}");
            return new AppendResult(Outcome.REJECTED, message.messageId(), reason, null);
        }

        long eventSequence = nextTimelineSequence(connection, message.runId());
        EventEnvelope event = eventFor(message, eventSequence);
        insertMessage(connection, message, encoded);
        insertTimeline(connection, event, now);
        insertOutbox(connection, event, now);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO agent_message_deliveries(message_id, status, reason_code, attempt_count)
                VALUES (?, 'PENDING', 'MESSAGE_ACCEPTED', 0)
                """)) {
            statement.setString(1, message.messageId().value());
            statement.executeUpdate();
        }
        insertAudit(connection, message.messageId(),
                new StoredScope(message.organizationId(), message.runId()),
                "ACCEPTED", "MESSAGE_ACCEPTED", source, now, "{}");
        return new AppendResult(Outcome.ACCEPTED, message.messageId(), "MESSAGE_ACCEPTED",
                new StoredMessage(message, DeliveryStatus.PENDING, "MESSAGE_ACCEPTED", 0, null));
    }

    private static String validateScope(Connection connection, AgentMessageEnvelope message)
            throws SQLException {
        if (!exists(connection, """
                SELECT 1 FROM control_plane_runs
                 WHERE run_id = ? AND organization_id = ?
                   AND ('plan:' || mission_id || ':v' || plan_version) = ?
                """, message.runId().value(), message.organizationId().value(),
                message.planVersionId().value())) return "MESSAGE_RUN_SCOPE_DENIED";
        if (!exists(connection, """
                SELECT 1 FROM agent_instances ai
                 JOIN control_plane_runs r ON r.run_id = ai.run_id
                WHERE ai.agent_instance_id = ? AND ai.run_id = ? AND r.organization_id = ?
                """, message.fromAgentInstanceId().value(), message.runId().value(),
                message.organizationId().value())) return "MESSAGE_SOURCE_SCOPE_DENIED";
        if (message.toAgentInstanceId() != null && !exists(connection, """
                SELECT 1 FROM agent_instances ai
                 JOIN control_plane_runs r ON r.run_id = ai.run_id
                WHERE ai.agent_instance_id = ? AND ai.run_id = ? AND r.organization_id = ?
                """, message.toAgentInstanceId().value(), message.runId().value(),
                message.organizationId().value())) return "MESSAGE_TARGET_SCOPE_DENIED";
        if (message.toRole() != null && !exists(connection, """
                SELECT 1 FROM role_definitions
                 WHERE role_id = ? AND organization_id = ?
                """, message.toRole().value(), message.organizationId().value())) {
            return "MESSAGE_ROLE_SCOPE_DENIED";
        }
        if (message.delegationId() != null && !exists(connection, """
                SELECT 1 FROM delegation_leases
                 WHERE delegation_id = ? AND organization_id = ? AND run_id = ?
                   AND delegatee_agent_instance_id = ?
                """, message.delegationId().value(), message.organizationId().value(),
                message.runId().value(), message.fromAgentInstanceId().value())) {
            return "MESSAGE_DELEGATION_SCOPE_DENIED";
        }
        return null;
    }

    private static long lastMessageSequence(Connection connection, AgentMessageEnvelope message)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COALESCE(MAX(sequence), 0) FROM agent_messages
                 WHERE run_id = ? AND from_agent_instance_id = ?
                """)) {
            statement.setString(1, message.runId().value());
            statement.setString(2, message.fromAgentInstanceId().value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    private static long nextTimelineSequence(Connection connection, StableId runId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) + 1 FROM timeline_events WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("timeline sequence query returned no row");
                return rows.getLong(1);
            }
        }
    }

    private static EventEnvelope eventFor(AgentMessageEnvelope message, long sequence) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("messageId", message.messageId().value());
        fields.put("messageType", message.messageType().name());
        fields.put("messageSequence", Long.toString(message.sequence()));
        fields.put("planVersionId", message.planVersionId().value());
        if (message.toRole() != null) fields.put("toRole", message.toRole().value());
        if (message.toAgentInstanceId() != null) fields.put("toAgentInstanceId",
                message.toAgentInstanceId().value());
        if (message.delegationId() != null) fields.put("delegationId", message.delegationId().value());
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("message-event-" + message.messageId().value()),
                ControlPlaneEvent.Type.AGENT_MESSAGE, sequence, message.createdAt(),
                message.correlationId().value(), new EventPayload.Data("AGENT_MESSAGE", fields),
                message.organizationId(), null, null, message.fromAgentInstanceId(), null,
                null, message.runId(), null, null);
    }

    private static void insertMessage(Connection connection, AgentMessageEnvelope message,
                                      String encoded) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO agent_messages(
                    message_id, schema_version, organization_id, run_id, plan_version_id,
                    from_agent_instance_id, to_role_id, to_agent_instance_id, message_type,
                    causation_id, correlation_id, sequence, created_at, payload_type,
                    payload_json, artifact_refs_json, memory_refs_json, delegation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            int index = 1;
            statement.setString(index++, message.messageId().value());
            statement.setString(index++, message.schemaVersion().toString());
            statement.setString(index++, message.organizationId().value());
            statement.setString(index++, message.runId().value());
            statement.setString(index++, message.planVersionId().value());
            statement.setString(index++, message.fromAgentInstanceId().value());
            nullable(statement, index++, message.toRole());
            nullable(statement, index++, message.toAgentInstanceId());
            statement.setString(index++, message.messageType().name());
            nullable(statement, index++, message.causationId());
            statement.setString(index++, message.correlationId().value());
            statement.setLong(index++, message.sequence());
            statement.setLong(index++, message.createdAt().toEpochMilli());
            statement.setString(index++, message.payloadType());
            statement.setString(index++, encoded);
            statement.setString(index++, JSON.toJson(message.artifactRefs().stream()
                    .map(StableId::value).sorted().toList()));
            statement.setString(index++, JSON.toJson(message.memoryRefs().stream()
                    .map(StableId::value).sorted().toList()));
            nullable(statement, index, message.delegationId());
            statement.executeUpdate();
        }
    }

    private static void insertTimeline(Connection connection, EventEnvelope event, long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp, trace_id,
                    organization_id, executor_id, agent_profile_id, agent_instance_id,
                    resource_space_id, mission_id, run_id, node_id, policy_set_id,
                    payload_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            int index = 1;
            statement.setString(index++, event.eventId().value());
            statement.setString(index++, event.schemaVersion().toString());
            statement.setString(index++, event.type().name());
            statement.setLong(index++, event.sequence());
            statement.setLong(index++, event.timestamp().toEpochMilli());
            nullableText(statement, index++, event.traceId());
            nullable(statement, index++, event.organizationId());
            nullable(statement, index++, event.executorId());
            nullable(statement, index++, event.agentProfileId());
            nullable(statement, index++, event.agentInstanceId());
            nullable(statement, index++, event.resourceSpaceId());
            nullable(statement, index++, event.missionId());
            nullable(statement, index++, event.runId());
            nullable(statement, index++, event.nodeId());
            nullable(statement, index++, event.policySetId());
            statement.setString(index++, eventPayloadJson(event));
            statement.setLong(index, now);
            statement.executeUpdate();
        }
    }

    private static void insertOutbox(Connection connection, EventEnvelope event, long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json,
                                                 created_at, status)
                VALUES (?, ?, 'controlplane.agent_message', ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "outbox-message-" + event.eventId().value());
            statement.setString(2, event.eventId().value());
            statement.setString(3, eventPayloadJson(event));
            statement.setLong(4, now);
            statement.executeUpdate();
        }
    }

    private static String eventPayloadJson(EventEnvelope event) {
        JsonObject result = new JsonObject();
        result.addProperty("kind", event.payload().kind());
        result.add("fields", JSON.toJsonTree(event.payload().fields()));
        return JSON.toJson(result);
    }

    private static Existing existing(Connection connection, StableId messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT payload_json FROM agent_messages WHERE message_id = ?")) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new Existing(rows.getString(1)) : null;
            }
        }
    }

    private static boolean exists(Connection connection, String sql, String... values)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setString(index + 1, values[index]);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static StoredScope scope(Connection connection, StableId messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT organization_id, run_id FROM agent_messages WHERE message_id = ?")) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new StoredScope(new StableId(rows.getString(1)),
                        new StableId(rows.getString(2))) : null;
            }
        }
    }

    private static void insertAudit(Connection connection, StableId messageId, StoredScope scope,
                                    String outcome, String reason, String source, long now,
                                    String details) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO agent_message_audit(
                    message_id, organization_id, run_id, outcome, reason_code, source,
                    created_at, details_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            nullable(statement, 1, messageId);
            if (scope == null) {
                statement.setNull(2, java.sql.Types.VARCHAR);
                statement.setNull(3, java.sql.Types.VARCHAR);
            } else {
                nullable(statement, 2, scope.organizationId());
                nullable(statement, 3, scope.runId());
            }
            statement.setString(4, outcome);
            statement.setString(5, safeReason(reason));
            statement.setString(6, source == null || source.isBlank() ? "AgentMessageRepository" : source);
            statement.setLong(7, now);
            statement.setString(8, details == null ? "{}" : details);
            statement.executeUpdate();
        }
    }

    private static StoredMessage stored(ResultSet rows) throws SQLException {
        return new StoredMessage(AgentMessageCodec.decode(rows.getString(1)),
                DeliveryStatus.valueOf(rows.getString(2)), rows.getString(3),
                rows.getInt(4), rows.getObject(5) == null ? null
                        : Instant.ofEpochMilli(rows.getLong(5)));
    }

    private static AuditRecord audit(ResultSet rows) throws SQLException {
        return new AuditRecord(rows.getLong(1), optionalId(rows, 2), optionalId(rows, 3),
                optionalId(rows, 4), rows.getString(5), rows.getString(6), rows.getString(7),
                Instant.ofEpochMilli(rows.getLong(8)), rows.getString(9));
    }

    private static StableId optionalId(ResultSet rows, int index) throws SQLException {
        String value = rows.getString(index);
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullableText(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static String safeReason(String reason) {
        if (reason == null || reason.isBlank()) return "MESSAGE_REJECTED";
        String value = reason.trim();
        return value.matches("[A-Z0-9_:-]{1,128}") ? value : "MESSAGE_REJECTED";
    }

    private static String safeSource(String source) {
        if (source == null || source.isBlank()) return "AgentMessageService";
        String value = source.trim();
        return value.matches("[A-Za-z0-9_.:-]{1,128}") ? value : "AgentMessageService";
    }

    public enum Outcome { ACCEPTED, DUPLICATE, CONFLICT, REJECTED }

    public enum DeliveryStatus { PENDING, PUBLISHED, DUPLICATE, FAILED }

    public record AppendResult(Outcome outcome, StableId messageId, String reasonCode,
                               StoredMessage value) {
        public AppendResult {
            outcome = Objects.requireNonNull(outcome);
            messageId = Objects.requireNonNull(messageId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record DeliveryResult(DeliveryOutcome outcome, StableId messageId, String reasonCode) {
        public DeliveryResult {
            outcome = Objects.requireNonNull(outcome);
            messageId = Objects.requireNonNull(messageId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public enum DeliveryOutcome { UPDATED, NOT_FOUND }

    public record StoredMessage(AgentMessageEnvelope message, DeliveryStatus deliveryStatus,
                                String deliveryReason, int attemptCount, Instant deliveredAt) {
        public StoredMessage {
            message = Objects.requireNonNull(message);
            deliveryStatus = Objects.requireNonNull(deliveryStatus);
            deliveryReason = Objects.requireNonNull(deliveryReason);
            if (attemptCount < 0) throw new IllegalArgumentException("attempt count must not be negative");
        }
    }

    public record AuditRecord(long auditId, StableId messageId, StableId organizationId,
                              StableId runId, String outcome, String reasonCode, String source,
                              Instant createdAt, String detailsJson) {
        public AuditRecord {
            if (auditId < 1) throw new IllegalArgumentException("audit id must be positive");
            outcome = Objects.requireNonNull(outcome);
            reasonCode = Objects.requireNonNull(reasonCode);
            source = Objects.requireNonNull(source);
            createdAt = Objects.requireNonNull(createdAt);
            detailsJson = Objects.requireNonNull(detailsJson);
        }
    }

    private record Existing(String payloadJson) {
    }

    private record StoredScope(StableId organizationId, StableId runId) {
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = code;
        }

        public RepositoryException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
