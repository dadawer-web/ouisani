package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v29 records the process-boundary invalidation of an unconsumed Resume lease. */
public final class RunResumeLeaseInvalidationMigrations {

    private RunResumeLeaseInvalidationMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(29, "run_resume_lease_invalidations", List.of(
                """
                CREATE TABLE run_resume_lease_invalidations (
                    invalidation_id TEXT PRIMARY KEY NOT NULL,
                    resume_lease_id TEXT NOT NULL UNIQUE,
                    authorization_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    previous_assignment_lease_id TEXT NOT NULL,
                    previous_status TEXT NOT NULL CHECK (previous_status = 'ISSUED'),
                    effective_status TEXT NOT NULL CHECK (effective_status = 'REVOKED'),
                    reason_code TEXT NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 128),
                    invalidated_at INTEGER NOT NULL CHECK (invalidated_at >= 0),
                    checksum TEXT NOT NULL,
                    FOREIGN KEY (resume_lease_id)
                        REFERENCES run_resume_leases(resume_lease_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (authorization_id)
                        REFERENCES run_resume_authorizations(authorization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_lease_invalidations_scope "
                        + "ON run_resume_lease_invalidations(organization_id, run_id, invalidated_at)")));
    }
}
