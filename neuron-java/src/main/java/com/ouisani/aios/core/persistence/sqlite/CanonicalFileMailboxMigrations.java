package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v31 records the durable admission boundary for canonical file-mailbox projection. */
public final class CanonicalFileMailboxMigrations {

    private CanonicalFileMailboxMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(31, "canonical_file_mailbox_projection", List.of(
                """
                CREATE TABLE canonical_file_mailbox_projections (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    receiver_id TEXT NOT NULL,
                    state TEXT NOT NULL CHECK (state IN
                        ('PENDING', 'PUBLISHED', 'CONSUMED', 'FAILED')),
                    attempt_count INTEGER NOT NULL CHECK (attempt_count >= 0),
                    reason_code TEXT NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 128),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (message_id) REFERENCES agent_messages(message_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    UNIQUE (message_id, receiver_id)
                )
                """,
                "CREATE INDEX idx_file_mailbox_projection_scope ON "
                        + "canonical_file_mailbox_projections(organization_id, run_id, receiver_id)",
                "CREATE INDEX idx_file_mailbox_projection_state ON "
                        + "canonical_file_mailbox_projections(state, updated_at)")));
    }
}
