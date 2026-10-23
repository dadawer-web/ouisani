package com.ouisani.aios.core.persistence.sqlite;

import java.util.ArrayList;
import java.util.List;

/** Schema owned by the P1-07 ResourceSpace and Policy Binding slice. */
public final class ResourcePolicyMigrations {

    private ResourcePolicyMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(6, "resource_policy", List.of(
                """
                CREATE TABLE resource_spaces (
                    resource_space_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    connector_type TEXT NOT NULL,
                    root_locator TEXT NOT NULL,
                    read_only INTEGER NOT NULL CHECK (read_only IN (0, 1)),
                    write_allowed INTEGER NOT NULL CHECK (write_allowed IN (0, 1)),
                    prohibited_ranges_json TEXT NOT NULL,
                    secret_ref TEXT,
                    retention_policy TEXT NOT NULL,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE policy_sets (
                    policy_set_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    allowed_operations_json TEXT NOT NULL,
                    resource_space_ids_json TEXT NOT NULL,
                    default_decision TEXT NOT NULL CHECK (default_decision = 'DENY'),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    PRIMARY KEY (policy_set_id, policy_version),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE policy_bindings (
                    binding_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    agent_profile_id TEXT,
                    mission_id TEXT,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_sets(policy_set_id, policy_version)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_profile_id) REFERENCES agent_profiles(agent_profile_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE policy_leases (
                    lease_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    allowed_operations_json TEXT NOT NULL,
                    issued_at INTEGER NOT NULL CHECK (issued_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > issued_at),
                    decision TEXT NOT NULL CHECK (decision IN ('DENY', 'ALLOW')),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (resource_space_id) REFERENCES resource_spaces(resource_space_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_sets(policy_set_id, policy_version)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_resource_spaces_organization ON resource_spaces(organization_id)",
                "CREATE INDEX idx_policy_bindings_profile ON policy_bindings(agent_profile_id)",
                "CREATE INDEX idx_policy_leases_run ON policy_leases(run_id)")));
    }

    public static List<SqliteMigration> withBaseline() {
        return ControlPlaneMigrations.all();
    }
}
