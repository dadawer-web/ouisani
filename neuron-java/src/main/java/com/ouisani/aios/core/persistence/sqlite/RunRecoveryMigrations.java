package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v21 records the durable process-boundary decision for an interrupted Run. */
public final class RunRecoveryMigrations {

    private RunRecoveryMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(21, "run_recovery_boundaries", List.of(
                """
                CREATE TABLE run_recovery_boundaries (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    recovery_id TEXT NOT NULL UNIQUE,
                    previous_status TEXT NOT NULL CHECK (previous_status IN ('SUBMITTED', 'RUNNING')),
                    effective_status TEXT NOT NULL CHECK (effective_status IN ('INTERRUPTED', 'PAUSED')),
                    reason_code TEXT NOT NULL,
                    recovered_at INTEGER NOT NULL CHECK (recovered_at >= 0),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_recovery_boundaries_org_status "
                        + "ON run_recovery_boundaries(organization_id, effective_status, recovered_at)")));
    }
}
