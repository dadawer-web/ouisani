package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable at-most-once boundary for the optional canonical file transport.
 *
 * <p>The table is a projection ledger only.  The immutable
 * {@code agent_messages} row remains the message fact source; this repository
 * records whether a canonical message has been published to, or claimed by,
 * a file-transport consumer.  A restart never blindly replays a CONSUMED
 * message.</p>
 */
public final class CanonicalFileMailboxProjectionRepository {

    private final SqliteConnectionFactory database;

    public CanonicalFileMailboxProjectionRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Claims or reclaims a publication attempt after canonical admission. */
    public Claim claimPublication(StableId messageId, StableId organizationId,
                                  StableId runId, String receiverId, Instant now) {
        requireScope(messageId, organizationId, runId, receiverId, now);
        long timestamp = now.toEpochMilli();
        return SqliteTransaction.execute(database, connection -> {
            CanonicalScope canonical = canonicalScope(connection, messageId);
            if (canonical == null) return Claim.rejected(messageId, "CANONICAL_MESSAGE_NOT_FOUND");
            if (!canonical.organizationId().equals(organizationId.value())
                    || !canonical.runId().equals(runId.value())) {
                return Claim.rejected(messageId, "CANONICAL_MESSAGE_SCOPE_DENIED");
            }

            Existing existing = existing(connection, messageId);
            if (existing == null) {
                insertPending(connection, messageId, organizationId, runId, receiverId, timestamp);
                return new Claim(Status.CLAIMED, messageId, "FILE_MAILBOX_PUBLICATION_CLAIMED");
            }
            if (!existing.organizationId().equals(organizationId.value())
                    || !existing.runId().equals(runId.value())
                    || !existing.receiverId().equals(receiverId)) {
                return Claim.conflict(messageId, "FILE_MAILBOX_SCOPE_CONFLICT");
            }
            return switch (existing.state()) {
                case "PUBLISHED", "CONSUMED" ->
                        new Claim(Status.DUPLICATE, messageId, "FILE_MAILBOX_ALREADY_PUBLISHED");
                case "PENDING", "FAILED" -> {
                    retryPublication(connection, messageId, timestamp);
                    yield new Claim(Status.RETRY, messageId, "FILE_MAILBOX_PUBLICATION_RETRY");
                }
                default -> Claim.conflict(messageId, "FILE_MAILBOX_STATE_INVALID");
            };
        });
    }

    /** Marks a claimed file as visible to the receiver. */
    public Completion markPublished(StableId messageId, Instant now) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(now, "publication time must not be null");
        return updatePublication(messageId, "PUBLISHED", "FILE_MAILBOX_PUBLISHED", now,
                "PENDING");
    }

    /** Records a failed publication without making the message eligible for an automatic replay. */
    public Completion markPublicationFailed(StableId messageId, String reasonCode, Instant now) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(now, "failure time must not be null");
        return updatePublication(messageId, "FAILED", safeReason(reasonCode), now, "PENDING");
    }

    /**
     * Atomically claims a visible file for one consumer.  CONSUMED is set
     * before the caller invokes an adapter or legacy projection, so a crash
     * after hand-off cannot cause an automatic duplicate side effect.
     */
    public Claim claimConsumption(StableId messageId, StableId organizationId,
                                  StableId runId, String receiverId, Instant now) {
        requireScope(messageId, organizationId, runId, receiverId, now);
        long timestamp = now.toEpochMilli();
        return SqliteTransaction.execute(database, connection -> {
            Existing existing = existing(connection, messageId);
            if (existing == null) return Claim.rejected(messageId, "FILE_MAILBOX_PROJECTION_NOT_FOUND");
            if (!existing.organizationId().equals(organizationId.value())
                    || !existing.runId().equals(runId.value())
                    || !existing.receiverId().equals(receiverId)) {
                return Claim.conflict(messageId, "FILE_MAILBOX_SCOPE_CONFLICT");
            }
            return switch (existing.state()) {
                case "PUBLISHED" -> {
                    int changed;
                    try (PreparedStatement statement = connection.prepareStatement("""
                            UPDATE canonical_file_mailbox_projections
                               SET state='CONSUMED', attempt_count=attempt_count+1,
                                   reason_code='FILE_MAILBOX_CONSUMPTION_CLAIMED', updated_at=?
                             WHERE message_id=? AND state='PUBLISHED'
                            """)) {
                        statement.setLong(1, timestamp);
                        statement.setString(2, messageId.value());
                        changed = statement.executeUpdate();
                    }
                    yield changed == 1
                            ? new Claim(Status.CLAIMED, messageId,
                            "FILE_MAILBOX_CONSUMPTION_CLAIMED")
                            : Claim.retry(messageId, "FILE_MAILBOX_CONSUMPTION_RACE");
                }
                case "CONSUMED" -> Claim.duplicate(messageId, "FILE_MAILBOX_CONSUMED");
                case "PENDING" -> Claim.retry(messageId, "FILE_MAILBOX_NOT_PUBLISHED");
                case "FAILED" -> Claim.rejected(messageId, "FILE_MAILBOX_PROJECTION_FAILED");
                default -> Claim.conflict(messageId, "FILE_MAILBOX_STATE_INVALID");
            };
        });
    }

    /** Records a failed consumer callback; this state is never auto-replayed. */
    public Completion markConsumptionFailed(StableId messageId, String reasonCode, Instant now) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(now, "failure time must not be null");
        return updatePublication(messageId, "FAILED", safeReason(reasonCode), now, "CONSUMED");
    }

    public Optional<Projection> find(StableId messageId) {
        Objects.requireNonNull(messageId, "message id must not be null");
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT message_id, organization_id, run_id, receiver_id, state,
                            attempt_count, reason_code, created_at, updated_at
                       FROM canonical_file_mailbox_projections
                      WHERE message_id=?
                     """)) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(read(rows));
            }
        } catch (SQLException failure) {
            throw new RepositoryException("FILE_MAILBOX_PROJECTION_READ_FAILED", failure);
        }
    }

    private Completion updatePublication(StableId messageId, String state, String reason,
                                         Instant now, String expectedState) {
        long timestamp = now.toEpochMilli();
        return SqliteTransaction.execute(database, connection -> {
            int changed;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE canonical_file_mailbox_projections
                       SET state=?, reason_code=?, updated_at=?
                     WHERE message_id=? AND state=?
                    """)) {
                statement.setString(1, state);
                statement.setString(2, safeReason(reason));
                statement.setLong(3, timestamp);
                statement.setString(4, messageId.value());
                statement.setString(5, expectedState);
                changed = statement.executeUpdate();
            }
            return changed == 1
                    ? new Completion(Status.UPDATED, messageId, safeReason(reason))
                    : new Completion(Status.NOT_UPDATED, messageId, "FILE_MAILBOX_STATE_NOT_UPDATED");
        });
    }

    private static void insertPending(Connection connection, StableId messageId,
                                      StableId organizationId, StableId runId,
                                      String receiverId, long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO canonical_file_mailbox_projections(
                    message_id, organization_id, run_id, receiver_id, state,
                    attempt_count, reason_code, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'PENDING', 1, 'FILE_MAILBOX_PUBLICATION_CLAIMED', ?, ?)
                """)) {
            statement.setString(1, messageId.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            statement.setString(4, receiverId);
            statement.setLong(5, timestamp);
            statement.setLong(6, timestamp);
            statement.executeUpdate();
        }
    }

    private static void retryPublication(Connection connection, StableId messageId,
                                         long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE canonical_file_mailbox_projections
                   SET state='PENDING', attempt_count=attempt_count+1,
                       reason_code='FILE_MAILBOX_PUBLICATION_RETRY', updated_at=?
                 WHERE message_id=? AND state IN ('PENDING', 'FAILED')
                """)) {
            statement.setLong(1, timestamp);
            statement.setString(2, messageId.value());
            statement.executeUpdate();
        }
    }

    private static CanonicalScope canonicalScope(Connection connection, StableId messageId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT organization_id, run_id FROM agent_messages WHERE message_id=?")) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new CanonicalScope(rows.getString(1), rows.getString(2)) : null;
            }
        }
    }

    private static Existing existing(Connection connection, StableId messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, receiver_id, state
                  FROM canonical_file_mailbox_projections
                 WHERE message_id=?
                """)) {
            statement.setString(1, messageId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new Existing(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4)) : null;
            }
        }
    }

    private static Projection read(ResultSet rows) throws SQLException {
        return new Projection(new StableId(rows.getString(1)), new StableId(rows.getString(2)),
                new StableId(rows.getString(3)), rows.getString(4), State.valueOf(rows.getString(5)),
                rows.getInt(6), rows.getString(7), Instant.ofEpochMilli(rows.getLong(8)),
                Instant.ofEpochMilli(rows.getLong(9)));
    }

    private static void requireScope(StableId messageId, StableId organizationId, StableId runId,
                                     String receiverId, Instant now) {
        Objects.requireNonNull(messageId, "message id must not be null");
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Objects.requireNonNull(now, "projection time must not be null");
        if (now.isBefore(Instant.EPOCH)) throw new IllegalArgumentException("projection time invalid");
        if (receiverId == null || !receiverId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("FILE_MAILBOX_RECEIVER_INVALID");
        }
    }

    private static String safeReason(String value) {
        if (value == null || value.isBlank()) return "FILE_MAILBOX_PROJECTION_FAILED";
        String result = value.trim().toUpperCase(java.util.Locale.ROOT);
        return result.matches("[A-Z0-9_:-]{1,128}")
                ? result : "FILE_MAILBOX_PROJECTION_FAILED";
    }

    public enum Status { CLAIMED, RETRY, DUPLICATE, REJECTED, CONFLICT, UPDATED, NOT_UPDATED }

    public enum State { PENDING, PUBLISHED, CONSUMED, FAILED }

    public record Claim(Status status, StableId messageId, String reasonCode) {
        public Claim {
            status = Objects.requireNonNull(status);
            messageId = Objects.requireNonNull(messageId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }

        static Claim retry(StableId id, String reason) {
            return new Claim(Status.RETRY, id, reason);
        }

        static Claim duplicate(StableId id, String reason) {
            return new Claim(Status.DUPLICATE, id, reason);
        }

        static Claim rejected(StableId id, String reason) {
            return new Claim(Status.REJECTED, id, reason);
        }

        static Claim conflict(StableId id, String reason) {
            return new Claim(Status.CONFLICT, id, reason);
        }
    }

    public record Completion(Status status, StableId messageId, String reasonCode) {
        public Completion {
            status = Objects.requireNonNull(status);
            messageId = Objects.requireNonNull(messageId);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record Projection(StableId messageId, StableId organizationId, StableId runId,
                             String receiverId, State state, int attemptCount, String reasonCode,
                             Instant createdAt, Instant updatedAt) {
        public Projection {
            Objects.requireNonNull(messageId);
            Objects.requireNonNull(organizationId);
            Objects.requireNonNull(runId);
            if (receiverId == null || receiverId.isBlank()) throw new IllegalArgumentException("receiver id");
            Objects.requireNonNull(state);
            if (attemptCount < 0) throw new IllegalArgumentException("attempt count");
            Objects.requireNonNull(reasonCode);
            Objects.requireNonNull(createdAt);
            Objects.requireNonNull(updatedAt);
        }
    }

    private record CanonicalScope(String organizationId, String runId) { }

    private record Existing(String organizationId, String runId, String receiverId, String state) { }

    public static final class RepositoryException extends IllegalStateException {
        public RepositoryException(String code, Throwable cause) {
            super(code, cause);
        }
    }
}
