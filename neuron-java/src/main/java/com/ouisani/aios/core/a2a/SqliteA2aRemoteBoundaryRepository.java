package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable trust and delivery boundary for remote A2A traffic.
 *
 * <p>Only the node endpoint and a SecretRef-like trust-anchor reference are
 * stored.  Resolved credentials and message payloads never enter this
 * repository.  Event rows are first PENDING and are finalized after the
 * canonical AgentMessage service returns; a process crash can therefore retry
 * the same tuple without creating a second canonical delivery.</p>
 */
public final class SqliteA2aRemoteBoundaryRepository {

    private final SqliteConnectionFactory database;

    public SqliteA2aRemoteBoundaryRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public RegistrationResult register(A2aNodeDescriptor descriptor, Instant now) {
        Objects.requireNonNull(descriptor, "node descriptor must not be null");
        Objects.requireNonNull(now, "registration time must not be null");
        validateNode(descriptor);
        long timestamp = epochMillis(now, "registration time");
        return SqliteTransaction.execute(database, connection -> {
            ExistingNode existing = existingNode(connection, descriptor.getNodeId());
            if (existing != null) {
                if (existing.endpoint().equals(descriptor.getEndpoint())
                        && existing.trustAnchorRef().equals(descriptor.getTrustAnchorRef())) {
                    if (!"ACTIVE".equals(existing.status())) {
                        return new RegistrationResult(Status.REJECTED, descriptor.getNodeId(),
                                "A2A_NODE_REVOKED");
                    }
                    return new RegistrationResult(Status.DUPLICATE, descriptor.getNodeId(),
                            "A2A_NODE_IDEMPOTENT");
                }
                return new RegistrationResult(Status.REJECTED, descriptor.getNodeId(),
                        "A2A_NODE_TRUST_CONFLICT");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO a2a_remote_nodes(
                        node_id, endpoint, trust_anchor_ref, status, registered_at, updated_at)
                    VALUES (?, ?, ?, 'ACTIVE', ?, ?)
                    """)) {
                statement.setString(1, descriptor.getNodeId());
                statement.setString(2, descriptor.getEndpoint());
                statement.setString(3, descriptor.getTrustAnchorRef());
                statement.setLong(4, timestamp);
                statement.setLong(5, timestamp);
                statement.executeUpdate();
            }
            return new RegistrationResult(Status.ACCEPTED, descriptor.getNodeId(),
                    "A2A_NODE_TRUST_ANCHORED");
        });
    }

    public List<A2aNodeDescriptor> activeNodes() {
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT node_id, endpoint, trust_anchor_ref
                       FROM a2a_remote_nodes
                      WHERE status = 'ACTIVE'
                      ORDER BY node_id ASC
                     """)) {
            List<A2aNodeDescriptor> result = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new A2aNodeDescriptor(rows.getString(1), rows.getString(2),
                            rows.getString(3)));
                }
            }
            return List.copyOf(result);
        } catch (SQLException failure) {
            throw new BoundaryRepositoryException("A2A_NODE_READ_FAILED", failure);
        }
    }

    public RevocationResult revoke(String nodeId, Instant now) {
        String safeNodeId = safeId(nodeId, "node id");
        long timestamp = epochMillis(Objects.requireNonNull(now, "revocation time must not be null"),
                "revocation time");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE a2a_remote_nodes
                       SET status = 'REVOKED', updated_at = ?
                     WHERE node_id = ? AND status = 'ACTIVE'
                    """)) {
                statement.setLong(1, timestamp);
                statement.setString(2, safeNodeId);
                int changed = statement.executeUpdate();
                return changed == 1
                        ? new RevocationResult(Status.REVOKED, safeNodeId, "A2A_NODE_REVOKED")
                        : new RevocationResult(Status.NOT_FOUND, safeNodeId, "A2A_NODE_NOT_FOUND");
            }
        });
    }

    public EventClaim beginEvent(String eventId, String sourceNodeId, String runId,
                                 String messageId, Instant now) {
        String safeEventId = safeId(eventId, "event id");
        String safeSource = safeId(sourceNodeId, "source node id");
        String safeRun = safeId(runId, "run id");
        String safeMessage = safeId(messageId, "message id");
        long timestamp = epochMillis(Objects.requireNonNull(now, "event time must not be null"),
                "event time");
        return SqliteTransaction.execute(database, connection -> {
            ExistingEvent existing = existingEvent(connection, safeEventId);
            if (existing != null) {
                if (!existing.sourceNodeId().equals(safeSource)
                        || !existing.runId().equals(safeRun)
                        || !existing.messageId().equals(safeMessage)) {
                    return new EventClaim(Status.CONFLICT, safeEventId,
                            "A2A_EVENT_ID_REUSED_ACROSS_SCOPE");
                }
                return switch (existing.state()) {
                    case "PENDING" -> new EventClaim(Status.RETRY, safeEventId,
                            "A2A_EVENT_RETRY_ALLOWED");
                    case "ACCEPTED" -> new EventClaim(Status.DUPLICATE, safeEventId,
                            "A2A_EVENT_DUPLICATE");
                    case "REJECTED" -> new EventClaim(Status.REJECTED, safeEventId,
                            existing.reasonCode());
                    default -> new EventClaim(Status.CONFLICT, safeEventId,
                            "A2A_EVENT_STATE_INVALID");
                };
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO a2a_remote_events(
                        event_id, source_node_id, run_id, message_id, state,
                        reason_code, received_at, updated_at)
                    VALUES (?, ?, ?, ?, 'PENDING', 'A2A_EVENT_PENDING', ?, ?)
                    """)) {
                statement.setString(1, safeEventId);
                statement.setString(2, safeSource);
                statement.setString(3, safeRun);
                statement.setString(4, safeMessage);
                statement.setLong(5, timestamp);
                statement.setLong(6, timestamp);
                statement.executeUpdate();
            }
            return new EventClaim(Status.ACCEPTED_FOR_PROCESSING, safeEventId,
                    "A2A_EVENT_CLAIMED");
        });
    }

    public CompletionResult finishEvent(String eventId, String sourceNodeId, String runId,
                                        String messageId, EventState state, String reasonCode,
                                        Instant now) {
        String safeEventId = safeId(eventId, "event id");
        String safeSource = safeId(sourceNodeId, "source node id");
        String safeRun = safeId(runId, "run id");
        String safeMessage = safeId(messageId, "message id");
        Objects.requireNonNull(state, "event state must not be null");
        String safeReason = safeReason(reasonCode);
        long timestamp = epochMillis(Objects.requireNonNull(now, "event completion time must not be null"),
                "event completion time");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE a2a_remote_events
                       SET state = ?, reason_code = ?, updated_at = ?
                     WHERE event_id = ? AND source_node_id = ? AND run_id = ?
                       AND message_id = ? AND state = 'PENDING'
                    """)) {
                statement.setString(1, state.name());
                statement.setString(2, safeReason);
                statement.setLong(3, timestamp);
                statement.setString(4, safeEventId);
                statement.setString(5, safeSource);
                statement.setString(6, safeRun);
                statement.setString(7, safeMessage);
                int changed = statement.executeUpdate();
                return changed == 1
                        ? new CompletionResult(Status.COMPLETED, safeEventId, safeReason)
                        : new CompletionResult(Status.NOT_FOUND, safeEventId,
                                "A2A_EVENT_NOT_PENDING");
            }
        });
    }

    public Optional<EventRecord> findEvent(String eventId) {
        String safeEventId = safeId(eventId, "event id");
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT event_id, source_node_id, run_id, message_id, state,
                            reason_code, received_at, updated_at
                       FROM a2a_remote_events
                      WHERE event_id = ?
                     """)) {
            statement.setString(1, safeEventId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new EventRecord(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), EventState.valueOf(rows.getString(5)),
                        rows.getString(6), rows.getLong(7), rows.getLong(8)));
            }
        } catch (SQLException failure) {
            throw new BoundaryRepositoryException("A2A_EVENT_READ_FAILED", failure);
        }
    }

    private static ExistingNode existingNode(Connection connection, String nodeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT endpoint, trust_anchor_ref, status
                  FROM a2a_remote_nodes WHERE node_id = ?
                """)) {
            statement.setString(1, nodeId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new ExistingNode(rows.getString(1), rows.getString(2),
                        rows.getString(3)) : null;
            }
        }
    }

    private static ExistingEvent existingEvent(Connection connection, String eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT source_node_id, run_id, message_id, state, reason_code
                  FROM a2a_remote_events WHERE event_id = ?
                """)) {
            statement.setString(1, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new ExistingEvent(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), rows.getString(5)) : null;
            }
        }
    }

    private static void validateNode(A2aNodeDescriptor descriptor) {
        safeId(descriptor.getNodeId(), "node id");
        String endpoint = Objects.requireNonNull(descriptor.getEndpoint(), "endpoint must not be null");
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("A2A_ENDPOINT_INVALID", failure);
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("A2A_ENDPOINT_INVALID");
        }
        safeRef(descriptor.getTrustAnchorRef());
    }

    private static String safeRef(String value) {
        if (value == null || value.isBlank() || !value.equals(value.trim())
                || value.length() > 256 || !value.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("A2A_TRUST_ANCHOR_REQUIRED");
        }
        return value;
    }

    private static String safeId(String value, String field) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new IllegalArgumentException("A2A_" + field.toUpperCase().replace(' ', '_') + "_INVALID");
        }
        return value;
    }

    private static String safeReason(String value) {
        if (value == null || value.isBlank()) return "A2A_EVENT_COMPLETED";
        String safe = value.trim().toUpperCase(java.util.Locale.ROOT);
        return safe.matches("[A-Z0-9_:-]{1,128}") ? safe : "A2A_EVENT_COMPLETED";
    }

    private static long epochMillis(Instant value, String field) {
        try {
            return value.toEpochMilli();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException(field + " is out of range", failure);
        }
    }

    private record ExistingNode(String endpoint, String trustAnchorRef, String status) {
    }

    private record ExistingEvent(String sourceNodeId, String runId, String messageId,
                                 String state, String reasonCode) {
    }

    public enum Status { ACCEPTED, DUPLICATE, REJECTED, CONFLICT, RETRY, ACCEPTED_FOR_PROCESSING,
        REVOKED,
        COMPLETED, NOT_FOUND }

    public enum EventState { PENDING, ACCEPTED, REJECTED }

    public record RegistrationResult(Status status, String nodeId, String reasonCode) {
        public RegistrationResult {
            status = Objects.requireNonNull(status);
            nodeId = Objects.requireNonNull(nodeId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record RevocationResult(Status status, String nodeId, String reasonCode) {
        public RevocationResult {
            status = Objects.requireNonNull(status);
            nodeId = Objects.requireNonNull(nodeId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record EventClaim(Status status, String eventId, String reasonCode) {
        public EventClaim {
            status = Objects.requireNonNull(status);
            eventId = Objects.requireNonNull(eventId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record CompletionResult(Status status, String eventId, String reasonCode) {
        public CompletionResult {
            status = Objects.requireNonNull(status);
            eventId = Objects.requireNonNull(eventId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record EventRecord(String eventId, String sourceNodeId, String runId,
                              String messageId, EventState state, String reasonCode,
                              long receivedAt, long updatedAt) {
    }

    public static final class BoundaryRepositoryException extends IllegalStateException {
        private final String code;

        public BoundaryRepositoryException(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
