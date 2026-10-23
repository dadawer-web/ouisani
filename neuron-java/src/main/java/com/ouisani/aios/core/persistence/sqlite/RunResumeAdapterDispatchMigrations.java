package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v27 durable reservation facts for explicitly requested read-only Adapter calls. */
public final class RunResumeAdapterDispatchMigrations {

    private RunResumeAdapterDispatchMigrations() {
    }

    /**
     * A dispatch reservation is written before an external Adapter call.  It
     * is deliberately separate from the result fact so a restart can tell the
     * difference between "not dispatched" and "dispatched but not acknowledged".
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(27, "run_resume_adapter_dispatches", List.of(
                """
                CREATE TABLE run_resume_adapter_dispatches (
                    dispatch_id TEXT PRIMARY KEY NOT NULL,
                    result_id TEXT NOT NULL UNIQUE,
                    resume_lease_id TEXT NOT NULL UNIQUE,
                    authorization_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    checkpoint_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    action_id TEXT,
                    agent_instance_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    adapter_type TEXT NOT NULL CHECK (length(adapter_type) BETWEEN 1 AND 256),
                    action_digest TEXT NOT NULL,
                    idempotency_key TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('DISPATCHED', 'ACKNOWLEDGED')),
                    dispatched_at INTEGER NOT NULL CHECK (dispatched_at >= 0),
                    acknowledged_result_id TEXT,
                    acknowledged_at INTEGER,
                    checksum TEXT NOT NULL,
                    FOREIGN KEY (resume_lease_id) REFERENCES run_resume_leases(resume_lease_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (authorization_id)
                        REFERENCES run_resume_authorizations(authorization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (checkpoint_id) REFERENCES run_checkpoints(checkpoint_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (acknowledged_result_id)
                        REFERENCES run_resume_result_facts(result_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_dispatch_scope ON run_resume_adapter_dispatches"
                        + "(organization_id, run_id, dispatched_at)",
                "CREATE INDEX idx_run_resume_dispatch_status ON run_resume_adapter_dispatches"
                        + "(status, dispatched_at)")));
    }
}
