package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v22 stores append-only, checksummed canonical Run checkpoint facts. */
public final class RunCheckpointMigrations {

    private RunCheckpointMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(22, "run_checkpoints", List.of(
                """
                CREATE TABLE run_checkpoints (
                    checkpoint_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    event_sequence INTEGER NOT NULL CHECK (event_sequence > 0),
                    action_id TEXT,
                    action_digest TEXT,
                    resource_operation TEXT NOT NULL,
                    node_state TEXT NOT NULL,
                    replayability TEXT NOT NULL CHECK (replayability IN (
                        'READ_ONLY_REUSABLE', 'SIDE_EFFECT_RETAINED', 'REAUTH_REQUIRED')),
                    summary TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    checksum TEXT NOT NULL,
                    UNIQUE (run_id, event_sequence),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_checkpoints_run_sequence "
                        + "ON run_checkpoints(organization_id, run_id, event_sequence)")));
    }
}
