package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/**
 * v37 adds the versioned Run snapshot columns and the durable explicit
 * continuation owner boundary.  The v22 checkpoint definition is never
 * edited: existing databases receive only additive columns in this
 * migration.
 */
public final class RunContinuationMigrations {

    private RunContinuationMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(37, "run_checkpoint_continuation", List.of(
                "ALTER TABLE run_checkpoints ADD COLUMN schema_version TEXT NOT NULL DEFAULT '1.0'",
                "ALTER TABLE run_checkpoints ADD COLUMN plan_version_id TEXT",
                "ALTER TABLE run_checkpoints ADD COLUMN organization_version_id TEXT",
                "ALTER TABLE run_checkpoints ADD COLUMN node_states_json TEXT NOT NULL DEFAULT '{}'",
                "ALTER TABLE run_checkpoints ADD COLUMN artifact_refs_json TEXT NOT NULL DEFAULT '[]'",
                "ALTER TABLE run_checkpoints ADD COLUMN memory_refs_json TEXT NOT NULL DEFAULT '[]'",
                "ALTER TABLE run_checkpoints ADD COLUMN last_event_sequence INTEGER NOT NULL DEFAULT 0 CHECK (last_event_sequence >= 0)",
                "ALTER TABLE run_checkpoints ADD COLUMN pending_action_refs_json TEXT NOT NULL DEFAULT '[]'",
                """
                CREATE TABLE run_continuation_operations (
                    operation_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    checkpoint_id TEXT NOT NULL,
                    idempotency_key TEXT NOT NULL,
                    request_fingerprint TEXT NOT NULL,
                    owner_token TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('CLAIMED', 'COMPLETED', 'REJECTED')),
                    result_json TEXT,
                    reason_code TEXT,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= created_at),
                    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
                    UNIQUE (organization_id, run_id, idempotency_key),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (checkpoint_id) REFERENCES run_checkpoints(checkpoint_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_continuation_scope ON run_continuation_operations"
                        + "(organization_id, run_id, created_at)",
                "CREATE INDEX idx_run_checkpoint_version_refs ON run_checkpoints"
                        + "(organization_id, run_id, plan_version_id, organization_version_id)")));
    }
}
