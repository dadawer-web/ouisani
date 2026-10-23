package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v20 records explicit, retry-safe imports from the legacy Mission JSON view. */
public final class LegacyMissionMigrations {

    private LegacyMissionMigrations() {
    }

    /**
     * The marker stores a source reference, never a copy of the legacy JSON.
     * The old file remains an explicitly read-only compatibility source until
     * the remaining legacy callers are migrated.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(20, "legacy_mission_migration", List.of(
                """
                CREATE TABLE legacy_mission_migration_markers (
                    legacy_mission_id TEXT PRIMARY KEY NOT NULL,
                    canonical_mission_id TEXT NOT NULL UNIQUE,
                    source_backup_ref TEXT NOT NULL CHECK (length(source_backup_ref) BETWEEN 1 AND 512),
                    operator TEXT NOT NULL CHECK (length(operator) BETWEEN 1 AND 256),
                    status TEXT NOT NULL CHECK (status = 'MIGRATED'),
                    imported_at INTEGER NOT NULL CHECK (imported_at >= 0),
                    FOREIGN KEY (canonical_mission_id) REFERENCES mission_specs(mission_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_legacy_mission_migration_canonical "
                        + "ON legacy_mission_migration_markers(canonical_mission_id)")));
    }
}
