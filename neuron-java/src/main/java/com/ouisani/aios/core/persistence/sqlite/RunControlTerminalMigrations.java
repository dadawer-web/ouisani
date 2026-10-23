package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v18 extends the published run status read model with IN_DOUBT. */
public final class RunControlTerminalMigrations {

    private RunControlTerminalMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(18, "run_control_terminal_status", List.of(
                "ALTER TABLE control_plane_run_status RENAME TO control_plane_run_status_v10",
                """
                CREATE TABLE control_plane_run_status (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'SUBMITTED', 'RUNNING', 'PAUSED', 'INTERRUPTED',
                        'SUCCEEDED', 'FAILED', 'CANCELLED', 'BLOCKED', 'IN_DOUBT')),
                    reason_code TEXT,
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "INSERT INTO control_plane_run_status(run_id, status, reason_code, updated_at) "
                        + "SELECT run_id, status, reason_code, updated_at "
                        + "FROM control_plane_run_status_v10",
                "DROP TABLE control_plane_run_status_v10",
                "CREATE INDEX idx_control_plane_run_status_status "
                        + "ON control_plane_run_status(status, updated_at)")));
    }
}
