package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Durable marker boundary for one-way legacy Mission imports. */
public final class LegacyMissionMigrationRepository {

    private final SqliteConnectionFactory database;

    public LegacyMissionMigrationRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<MigrationRecord> find(StableId legacyMissionId) {
        Objects.requireNonNull(legacyMissionId, "legacy mission id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT legacy_mission_id, canonical_mission_id, source_backup_ref,
                           operator, status, imported_at
                      FROM legacy_mission_migration_markers
                     WHERE legacy_mission_id = ?
                    """)) {
                statement.setString(1, legacyMissionId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(read(rows)) : Optional.empty();
                }
            }
        });
    }

    /**
     * Records a marker only after the canonical mission, plan, and events are
     * durable.  A repeated identical marker is idempotent; a conflicting
     * source or canonical identity is rejected.
     */
    public boolean record(MigrationRecord value) {
        Objects.requireNonNull(value, "migration marker must not be null");
        Optional<MigrationRecord> existing = find(value.legacyMissionId());
        if (existing.isPresent()) {
            if (existing.get().equals(value)) return false;
            throw new MigrationRepositoryException("LEGACY_MISSION_MARKER_CONFLICT",
                    "legacy mission already points to a different canonical import");
        }
        try {
            return SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO legacy_mission_migration_markers(
                            legacy_mission_id, canonical_mission_id, source_backup_ref,
                            operator, status, imported_at)
                        VALUES (?, ?, ?, ?, 'MIGRATED', ?)
                        """)) {
                    statement.setString(1, value.legacyMissionId().value());
                    statement.setString(2, value.canonicalMissionId().value());
                    statement.setString(3, value.sourceBackupRef());
                    statement.setString(4, value.operator());
                    statement.setLong(5, value.importedAt().toEpochMilli());
                    statement.executeUpdate();
                    return true;
                } catch (SQLException failure) {
                    throw new MigrationRepositoryException("LEGACY_MISSION_MARKER_WRITE_FAILED",
                            "legacy mission migration marker was rejected", failure);
                }
            });
        } catch (MigrationRepositoryException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new MigrationRepositoryException("LEGACY_MISSION_MARKER_WRITE_FAILED",
                    "legacy mission migration marker was rejected", failure);
        }
    }

    private static MigrationRecord read(ResultSet rows) throws SQLException {
        return new MigrationRecord(new StableId(rows.getString("legacy_mission_id")),
                new StableId(rows.getString("canonical_mission_id")),
                rows.getString("source_backup_ref"), rows.getString("operator"),
                Instant.ofEpochMilli(rows.getLong("imported_at")));
    }

    public record MigrationRecord(StableId legacyMissionId, StableId canonicalMissionId,
                                  String sourceBackupRef, String operator, Instant importedAt) {
        public MigrationRecord {
            legacyMissionId = Objects.requireNonNull(legacyMissionId,
                    "legacy mission id must not be null");
            canonicalMissionId = Objects.requireNonNull(canonicalMissionId,
                    "canonical mission id must not be null");
            sourceBackupRef = safeText(sourceBackupRef, "source backup reference", 512);
            operator = safeText(operator, "migration operator", 256);
            importedAt = Objects.requireNonNull(importedAt, "imported at must not be null");
            if (importedAt.isBefore(Instant.EPOCH)) {
                throw new IllegalArgumentException("imported at must not be negative");
            }
        }

        private static String safeText(String value, String field, int maxLength) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength
                    || result.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return result;
        }
    }

    public static final class MigrationRepositoryException extends IllegalStateException {
        private final String code;

        public MigrationRepositoryException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code, "error code must not be null");
        }

        public MigrationRepositoryException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = Objects.requireNonNull(code, "error code must not be null");
        }

        public String code() {
            return code;
        }
    }
}
