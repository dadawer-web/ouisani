package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v25 durable one-time consumption facts for Resume leases. */
public final class RunResumeLeaseConsumptionMigrations {

    private RunResumeLeaseConsumptionMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(25, "run_resume_lease_consumptions", List.of(
                """
                CREATE TABLE run_resume_lease_consumptions (
                    consumption_id TEXT PRIMARY KEY NOT NULL,
                    resume_lease_id TEXT NOT NULL,
                    authorization_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    idempotency_key TEXT NOT NULL,
                    consumed_by TEXT NOT NULL,
                    consumed_at INTEGER NOT NULL CHECK (consumed_at >= 0),
                    checksum TEXT NOT NULL,
                    UNIQUE (resume_lease_id),
                    UNIQUE (organization_id, run_id, idempotency_key),
                    FOREIGN KEY (resume_lease_id) REFERENCES run_resume_leases(resume_lease_id)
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
                "CREATE INDEX idx_run_resume_consumptions_scope "
                        + "ON run_resume_lease_consumptions(organization_id, run_id, consumed_at)")));
    }
}
