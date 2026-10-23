package com.ouisani.aios.core.persistence.sqlite;

import java.util.ArrayList;
import java.util.List;

/** Schema owned by the P1-06 organization/profile/assignment service. */
public final class OrganizationMigrations {

    private OrganizationMigrations() {
    }

    /** P1-06 owns v5; P0-08 v1-v3 and P1-02 v4 remain unchanged. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(5, "organization_control_plane", List.of(
                """
                CREATE TABLE organizations (
                    organization_id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED')),
                    policy_set_id TEXT,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0)
                )
                """,
                """
                CREATE TABLE role_definitions (
                    role_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL,
                    capability_requirements_json TEXT NOT NULL,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, name),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE agent_profiles (
                    agent_profile_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    role_id TEXT NOT NULL,
                    display_name TEXT NOT NULL,
                    instructions TEXT NOT NULL,
                    memory_scope TEXT NOT NULL,
                    active INTEGER NOT NULL CHECK (active IN (0, 1)),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, display_name),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (role_id) REFERENCES role_definitions(role_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE executor_assignments (
                    assignment_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    agent_profile_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    priority INTEGER NOT NULL CHECK (priority >= 0),
                    valid_from INTEGER NOT NULL CHECK (valid_from >= 0),
                    valid_until INTEGER,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_profile_id) REFERENCES agent_profiles(agent_profile_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (executor_id) REFERENCES executor_registry(executor_id)
                        ON DELETE RESTRICT,
                    CHECK (valid_until IS NULL OR valid_until > valid_from)
                )
                """,
                "CREATE INDEX idx_roles_organization ON role_definitions(organization_id)",
                "CREATE INDEX idx_profiles_organization ON agent_profiles(organization_id)",
                "CREATE INDEX idx_assignments_profile ON executor_assignments(agent_profile_id)",
                "CREATE INDEX idx_assignments_executor ON executor_assignments(executor_id)")));
    }

    /** Ordered baseline plus registry and P1-06 migration for tests/startup. */
    public static List<SqliteMigration> withBaseline() {
        List<SqliteMigration> result = new ArrayList<>(ExecutorRegistryMigrations.withBaseline());
        result.addAll(all());
        return List.copyOf(result);
    }
}
