package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v7 schema for the new Mission -> PlanVersion -> Run application boundary. */
public final class MissionPlanMigrations {

    private MissionPlanMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(7, "mission_plan_run", List.of(
                """
                CREATE TABLE mission_specs (
                    mission_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    goal TEXT NOT NULL,
                    artifact_contract_json TEXT NOT NULL,
                    acceptance_conditions_json TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('DRAFT', 'CONFIRMED', 'COMPLETED', 'BLOCKED')),
                    latest_plan_version INTEGER,
                    confirmed_plan_version INTEGER,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (resource_space_id) REFERENCES resource_spaces(resource_space_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_sets(policy_set_id, policy_version)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE plan_versions (
                    mission_id TEXT NOT NULL,
                    plan_version INTEGER NOT NULL CHECK (plan_version >= 1),
                    source TEXT NOT NULL CHECK (source IN ('TEMPLATE', 'IMPORTED', 'PLANNER')),
                    nodes_json TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    PRIMARY KEY (mission_id, plan_version),
                    FOREIGN KEY (mission_id) REFERENCES mission_specs(mission_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE control_plane_runs (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    mission_id TEXT NOT NULL,
                    plan_version INTEGER NOT NULL CHECK (plan_version >= 1),
                    idempotency_key TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('SUBMITTED', 'RUNNING', 'SUCCEEDED',
                                                            'FAILED', 'CANCELLED', 'BLOCKED')),
                    submitted_at INTEGER NOT NULL CHECK (submitted_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, mission_id, idempotency_key),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (mission_id, plan_version)
                        REFERENCES plan_versions(mission_id, plan_version)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE run_nodes (
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED',
                                                            'FAILED', 'CANCELLED', 'BLOCKED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    PRIMARY KEY (run_id, node_id),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE agent_instances (
                    agent_instance_id TEXT PRIMARY KEY NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_profile_id TEXT,
                    executor_id TEXT,
                    status TEXT NOT NULL CHECK (status IN ('CREATED', 'RUNNING', 'SUCCEEDED',
                                                            'FAILED', 'CANCELLED', 'BLOCKED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_profile_id) REFERENCES agent_profiles(agent_profile_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (executor_id) REFERENCES executor_registry(executor_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_mission_specs_organization ON mission_specs(organization_id)",
                "CREATE INDEX idx_plan_versions_mission ON plan_versions(mission_id, plan_version)",
                "CREATE INDEX idx_control_plane_runs_mission ON control_plane_runs(mission_id, submitted_at)",
                "CREATE INDEX idx_run_nodes_status ON run_nodes(run_id, status)",
                "CREATE INDEX idx_agent_instances_run ON agent_instances(run_id, status)")));
    }
}
