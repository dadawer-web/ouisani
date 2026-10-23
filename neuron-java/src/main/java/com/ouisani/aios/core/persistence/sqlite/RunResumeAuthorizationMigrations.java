package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v23 stores explicit, human-authorized continuation gates. */
public final class RunResumeAuthorizationMigrations {

    private RunResumeAuthorizationMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(23, "run_resume_authorizations", List.of(
                """
                CREATE TABLE run_resume_authorizations (
                    authorization_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    checkpoint_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    action_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    delegation_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version > 0),
                    capability TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    approval_id TEXT NOT NULL,
                    replayability TEXT NOT NULL CHECK (replayability IN (
                        'READ_ONLY_REUSABLE', 'SIDE_EFFECT_RETAINED', 'REAUTH_REQUIRED')),
                    authorized_by TEXT NOT NULL,
                    issued_at INTEGER NOT NULL CHECK (issued_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > issued_at),
                    event_sequence INTEGER NOT NULL CHECK (event_sequence > 0),
                    checksum TEXT NOT NULL,
                    UNIQUE (approval_id),
                    UNIQUE (run_id, checkpoint_id, action_digest),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (checkpoint_id) REFERENCES run_checkpoints(checkpoint_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_authorizations_scope "
                        + "ON run_resume_authorizations(organization_id, run_id, issued_at)")));
    }
}
