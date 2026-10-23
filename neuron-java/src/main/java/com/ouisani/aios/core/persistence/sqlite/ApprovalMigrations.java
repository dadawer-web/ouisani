package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v8 schema for the single persistent approval and policy-decision boundary. */
public final class ApprovalMigrations {

    private ApprovalMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(8, "approval_policy_decision", List.of(
                """
                CREATE TABLE policy_decisions (
                    decision_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    delegation_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    rule_id TEXT NOT NULL,
                    capability TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    effect TEXT NOT NULL CHECK (effect IN ('DENY', 'ALLOW_ONCE')),
                    reason TEXT NOT NULL,
                    human_principal TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > created_at),
                    decided_at INTEGER,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_sets(policy_set_id, policy_version)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (resource_space_id) REFERENCES resource_spaces(resource_space_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE approval_requests (
                    decision_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    action_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    parameter_summary TEXT NOT NULL,
                    risk TEXT NOT NULL CHECK (risk IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
                    status TEXT NOT NULL CHECK (status IN ('WAITING', 'ALLOWED_ONCE',
                                                           'DENIED', 'EXPIRED', 'CONSUMED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > created_at),
                    consumed_at INTEGER,
                    FOREIGN KEY (decision_id) REFERENCES policy_decisions(decision_id)
                        ON DELETE RESTRICT,
                    UNIQUE (organization_id, run_id, action_id, action_digest)
                )
                """,
                "CREATE INDEX idx_policy_decisions_run ON policy_decisions(organization_id, run_id)",
                "CREATE INDEX idx_policy_decisions_digest ON policy_decisions(action_digest)",
                "CREATE INDEX idx_approval_requests_status ON approval_requests(status, expires_at)")));
    }
}
