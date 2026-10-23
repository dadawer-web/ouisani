package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v28 explicit operator resolutions for an unacknowledged Adapter dispatch. */
public final class RunResumeAdapterResolutionMigrations {

    private RunResumeAdapterResolutionMigrations() {
    }

    /**
     * Resolution is append-only and separate from the v27 dispatch row.  This
     * avoids rewriting a published dispatch fact while making a restart or
     * uncertain external outcome visible and non-retryable.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(28, "run_resume_adapter_dispatch_resolutions", List.of(
                """
                CREATE TABLE run_resume_adapter_dispatch_resolutions (
                    resolution_id TEXT PRIMARY KEY NOT NULL,
                    dispatch_id TEXT NOT NULL UNIQUE,
                    result_id TEXT NOT NULL,
                    resume_lease_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('IN_DOUBT')),
                    reason TEXT NOT NULL CHECK (length(reason) BETWEEN 1 AND 1000),
                    resolved_by TEXT NOT NULL CHECK (length(resolved_by) BETWEEN 1 AND 512),
                    resolved_at INTEGER NOT NULL CHECK (resolved_at >= 0),
                    checksum TEXT NOT NULL,
                    FOREIGN KEY (dispatch_id)
                        REFERENCES run_resume_adapter_dispatches(dispatch_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_adapter_resolutions_scope ON"
                        + " run_resume_adapter_dispatch_resolutions(organization_id, run_id, resolved_at)")));
    }
}
