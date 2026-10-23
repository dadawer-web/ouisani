package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v26 append-only facts for an admitted read-only Resume result. */
public final class RunResumeResultMigrations {

    private RunResumeResultMigrations() {
    }

    /**
     * A result is deliberately separate from the normal adapter result table:
     * it records a bounded, read-only continuation fact and cannot be mistaken
     * for a new side-effect execution.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(26, "run_resume_result_facts", List.of(
                """
                CREATE TABLE run_resume_result_facts (
                    result_id TEXT PRIMARY KEY NOT NULL,
                    resume_lease_id TEXT NOT NULL UNIQUE,
                    authorization_id TEXT NOT NULL,
                    checkpoint_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    action_id TEXT,
                    agent_instance_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    result_status TEXT NOT NULL CHECK (result_status IN ('SUCCEEDED', 'FAILED')),
                    summary TEXT NOT NULL CHECK (length(summary) BETWEEN 1 AND 2000),
                    artifact_refs_json TEXT NOT NULL,
                    observed_at INTEGER NOT NULL CHECK (observed_at >= 0),
                    recorded_by TEXT NOT NULL CHECK (length(recorded_by) BETWEEN 1 AND 512),
                    event_sequence INTEGER NOT NULL CHECK (event_sequence > 0),
                    checksum TEXT NOT NULL,
                    FOREIGN KEY (resume_lease_id) REFERENCES run_resume_leases(resume_lease_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (authorization_id)
                        REFERENCES run_resume_authorizations(authorization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (checkpoint_id) REFERENCES run_checkpoints(checkpoint_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_results_scope ON run_resume_result_facts"
                        + "(organization_id, run_id, observed_at)",
                "CREATE INDEX idx_run_resume_results_checkpoint ON run_resume_result_facts"
                        + "(checkpoint_id, event_sequence)")));
    }
}
