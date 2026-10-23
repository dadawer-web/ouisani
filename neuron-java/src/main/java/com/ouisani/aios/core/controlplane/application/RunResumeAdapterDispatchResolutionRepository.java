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

/** SQLite source of truth for explicit IN_DOUBT dispatch handling. */
public final class RunResumeAdapterDispatchResolutionRepository {

    private final SqliteConnectionFactory database;

    public RunResumeAdapterDispatchResolutionRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeAdapterDispatchResolutionFact> findByDispatch(
            StableId organizationId, StableId runId, StableId dispatchId) {
        Objects.requireNonNull(organizationId, "resolution organization id must not be null");
        Objects.requireNonNull(runId, "resolution run id must not be null");
        Objects.requireNonNull(dispatchId, "resolution dispatch id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND dispatch_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, dispatchId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Returns explicit operator resolutions in stable order for one run scope. */
    public List<RunResumeAdapterDispatchResolutionFact> findByRun(StableId organizationId,
                                                                   StableId runId) {
        Objects.requireNonNull(organizationId, "resolution organization id must not be null");
        Objects.requireNonNull(runId, "resolution run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunResumeAdapterDispatchResolutionFact> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ?"
                    + " ORDER BY resolved_at, resolution_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readVerified(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Inserts an append-only resolution as part of the journal transaction. */
    static RunControlJournal.AppendResult insertOnConnection(
            Connection connection, RunResumeAdapterDispatchResolutionFact resolution,
            long eventSequence) throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_RESOLUTION_EVENT_SEQUENCE_INVALID");
        }
        if (!resolution.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_RESOLUTION_CHECKSUM_MISMATCH");
        }
        RunResumeAdapterDispatchResolutionFact byId = findByIdOnConnection(connection,
                resolution.resolutionId());
        if (byId != null) {
            return byId.equals(resolution)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_RESOLUTION_CONFLICT");
        }
        RunResumeAdapterDispatchResolutionFact byDispatch = findByDispatchOnConnection(
                connection, resolution.organizationId(), resolution.runId(), resolution.dispatchId());
        if (byDispatch != null) {
            return byDispatch.equals(resolution)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_RESOLUTION_DISPATCH_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT result_id, resume_lease_id, organization_id, run_id, status
                  FROM run_resume_adapter_dispatches
                 WHERE dispatch_id = ?
                """)) {
            statement.setString(1, resolution.dispatchId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_DISPATCH_NOT_FOUND");
                }
                if (!resolution.resultId().value().equals(rows.getString("result_id"))
                        || !resolution.resumeLeaseId().value().equals(rows.getString("resume_lease_id"))
                        || !resolution.organizationId().value().equals(rows.getString("organization_id"))
                        || !resolution.runId().value().equals(rows.getString("run_id"))) {
                    return RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_RESOLUTION_BINDING_MISMATCH");
                }
                if (!"DISPATCHED".equals(rows.getString("status"))) {
                    return RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_DISPATCH_ALREADY_ACKNOWLEDGED");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_adapter_dispatch_resolutions(
                    resolution_id, dispatch_id, result_id, resume_lease_id,
                    organization_id, run_id, status, reason, resolved_by, resolved_at, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, resolution.resolutionId().value());
            statement.setString(2, resolution.dispatchId().value());
            statement.setString(3, resolution.resultId().value());
            statement.setString(4, resolution.resumeLeaseId().value());
            statement.setString(5, resolution.organizationId().value());
            statement.setString(6, resolution.runId().value());
            statement.setString(7, resolution.status().name());
            statement.setString(8, resolution.reason());
            statement.setString(9, resolution.resolvedBy());
            statement.setLong(10, resolution.resolvedAt().toEpochMilli());
            statement.setString(11, resolution.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_RESOLUTION_WRITE_REJECTED");
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    private static RunResumeAdapterDispatchResolutionFact findByIdOnConnection(
            Connection connection, StableId resolutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE resolution_id = ?")) {
            statement.setString(1, resolutionId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeAdapterDispatchResolutionFact findByDispatchOnConnection(
            Connection connection, StableId organizationId, StableId runId, StableId dispatchId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE organization_id = ? AND run_id = ? AND dispatch_id = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, dispatchId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT resolution_id, dispatch_id, result_id, resume_lease_id,
                       organization_id, run_id, status, reason, resolved_by, resolved_at, checksum
                  FROM run_resume_adapter_dispatch_resolutions
                """;
    }

    private static RunResumeAdapterDispatchResolutionFact readVerified(ResultSet rows)
            throws SQLException {
        RunResumeAdapterDispatchResolutionFact fact =
                new RunResumeAdapterDispatchResolutionFact(
                        new StableId(rows.getString("resolution_id")),
                        new StableId(rows.getString("dispatch_id")),
                        new StableId(rows.getString("result_id")),
                        new StableId(rows.getString("resume_lease_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        RunResumeAdapterDispatchResolutionFact.Status.valueOf(
                                rows.getString("status")),
                        rows.getString("reason"), rows.getString("resolved_by"),
                        Instant.ofEpochMilli(rows.getLong("resolved_at")),
                        rows.getString("checksum"));
        if (!fact.checksumMatches()) {
            throw new RepositoryException("RESUME_ADAPTER_RESOLUTION_CHECKSUM_MISMATCH");
        }
        return fact;
    }

    private static final class RepositoryException extends IllegalStateException {
        private RepositoryException(String code) {
            super(code);
        }
    }
}
