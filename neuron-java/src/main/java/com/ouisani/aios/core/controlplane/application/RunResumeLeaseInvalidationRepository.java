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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite source of truth for process-boundary Resume lease invalidation. */
public final class RunResumeLeaseInvalidationRepository {

    private final SqliteConnectionFactory database;

    public RunResumeLeaseInvalidationRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeLeaseInvalidationFact> find(StableId organizationId, StableId runId,
                                                          StableId resumeLeaseId) {
        Objects.requireNonNull(organizationId, "invalidation organization id must not be null");
        Objects.requireNonNull(runId, "invalidation run id must not be null");
        Objects.requireNonNull(resumeLeaseId, "invalidation lease id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND resume_lease_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resumeLeaseId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public List<RunResumeLeaseInvalidationFact> findByRun(StableId organizationId,
                                                           StableId runId) {
        Objects.requireNonNull(organizationId, "invalidation organization id must not be null");
        Objects.requireNonNull(runId, "invalidation run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunResumeLeaseInvalidationFact> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ?"
                    + " ORDER BY invalidated_at, invalidation_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readVerified(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Writes an invalidation fact on the caller-owned recovery transaction. */
    static RunControlJournal.AppendResult insertOnConnection(
            Connection connection, RunResumeLeaseInvalidationFact fact) throws SQLException {
        if (!fact.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_LEASE_INVALIDATION_CHECKSUM_MISMATCH");
        }
        RunResumeLeaseInvalidationFact existing = findByIdOnConnection(connection,
                fact.invalidationId());
        if (existing != null) {
            return existing.equals(fact)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_LEASE_INVALIDATION_CONFLICT");
        }
        RunResumeLeaseInvalidationFact byLease = findByLeaseOnConnection(connection,
                fact.resumeLeaseId());
        if (byLease != null) {
            return byLease.equals(fact)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_LEASE_INVALIDATION_LEASE_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_lease_invalidations(
                    invalidation_id, resume_lease_id, authorization_id, organization_id, run_id,
                    agent_instance_id, assignment_lease_id, previous_assignment_lease_id,
                    previous_status, effective_status, reason_code, invalidated_at, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, fact.invalidationId().value());
            statement.setString(2, fact.resumeLeaseId().value());
            statement.setString(3, fact.authorizationId().value());
            statement.setString(4, fact.organizationId().value());
            statement.setString(5, fact.runId().value());
            statement.setString(6, fact.agentInstanceId().value());
            statement.setString(7, fact.assignmentLeaseId().value());
            statement.setString(8, fact.previousAssignmentLeaseId().value());
            statement.setString(9, fact.previousStatus().name());
            statement.setString(10, fact.effectiveStatus().name());
            statement.setString(11, fact.reasonCode());
            statement.setLong(12, fact.invalidatedAt().toEpochMilli());
            statement.setString(13, fact.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_LEASE_INVALIDATION_WRITE_REJECTED");
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    private static RunResumeLeaseInvalidationFact findByIdOnConnection(
            Connection connection, StableId invalidationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE invalidation_id = ?")) {
            statement.setString(1, invalidationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeLeaseInvalidationFact findByLeaseOnConnection(
            Connection connection, StableId resumeLeaseId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE resume_lease_id = ?")) {
            statement.setString(1, resumeLeaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT invalidation_id, resume_lease_id, authorization_id, organization_id, run_id,
                       agent_instance_id, assignment_lease_id, previous_assignment_lease_id,
                       previous_status, effective_status, reason_code, invalidated_at, checksum
                  FROM run_resume_lease_invalidations
                """;
    }

    private static RunResumeLeaseInvalidationFact readVerified(ResultSet rows) throws SQLException {
        RunResumeLeaseInvalidationFact fact = new RunResumeLeaseInvalidationFact(
                new StableId(rows.getString("invalidation_id")),
                new StableId(rows.getString("resume_lease_id")),
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("assignment_lease_id")),
                new StableId(rows.getString("previous_assignment_lease_id")),
                RunResumeLease.Status.valueOf(rows.getString("previous_status")),
                RunResumeLease.Status.valueOf(rows.getString("effective_status")),
                rows.getString("reason_code"), Instant.ofEpochMilli(rows.getLong("invalidated_at")),
                rows.getString("checksum"));
        if (!fact.checksumMatches()) {
            throw new RepositoryException("RESUME_LEASE_INVALIDATION_CHECKSUM_MISMATCH");
        }
        return fact;
    }

    private static final class RepositoryException extends IllegalStateException {
        private RepositoryException(String code) {
            super(code);
        }
    }
}
