package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v10 read-model for durable Local Alpha run-control status. */
public final class RunControlStatusMigrations {

    private RunControlStatusMigrations() {
    }

    /**
     * Keeps the immutable v7 Mission/Run table intact while allowing the
     * control-plane journal to expose PAUSED/INTERRUPTED after a restart.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(10, "run_control_status", List.of(
                """
                CREATE TABLE control_plane_run_status (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'SUBMITTED', 'RUNNING', 'PAUSED', 'INTERRUPTED',
                        'SUCCEEDED', 'FAILED', 'CANCELLED', 'BLOCKED')),
                    reason_code TEXT,
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_control_plane_run_status_status "
                        + "ON control_plane_run_status(status, updated_at)")));
    }
}
