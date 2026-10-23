package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** P2-02 append-only schema for persisted delegation leases. */
public final class DelegationLeaseMigrations {

    private DelegationLeaseMigrations() {
    }

    /** v12 is independent of the already-published v1-v11 definitions. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(12, "delegation_leases", List.of(
                """
                CREATE TABLE delegation_leases (
                    delegation_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    parent_delegation_id TEXT,
                    delegator_agent_instance_id TEXT NOT NULL,
                    delegatee_agent_instance_id TEXT NOT NULL,
                    capability_set_json TEXT NOT NULL CHECK (length(capability_set_json) > 2),
                    resource_space_id TEXT NOT NULL,
                    resource_grants_json TEXT NOT NULL CHECK (length(resource_grants_json) > 2),
                    max_actions INTEGER NOT NULL CHECK (max_actions > 0),
                    used_actions INTEGER NOT NULL CHECK (used_actions >= 0 AND used_actions <= max_actions),
                    issued_at INTEGER NOT NULL CHECK (issued_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > issued_at),
                    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED')),
                    reason TEXT NOT NULL CHECK (length(reason) BETWEEN 1 AND 512),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (parent_delegation_id) REFERENCES delegation_leases(delegation_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (delegator_agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (delegatee_agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (resource_space_id) REFERENCES resource_spaces(resource_space_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_delegation_leases_run ON delegation_leases(organization_id, run_id)",
                "CREATE INDEX idx_delegation_leases_parent ON delegation_leases(parent_delegation_id)",
                "CREATE INDEX idx_delegation_leases_status ON delegation_leases(status, expires_at)")));
    }
}
