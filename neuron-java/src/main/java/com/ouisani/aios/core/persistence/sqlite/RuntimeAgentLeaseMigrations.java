package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v33 durable AgentInstance and ExecutionLease runtime facts. */
public final class RuntimeAgentLeaseMigrations {

    private RuntimeAgentLeaseMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(33, "runtime_agent_execution_facts", List.of(
                """
                CREATE TABLE runtime_agent_instance_state_facts (
                    agent_instance_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_profile_id TEXT,
                    role_id TEXT,
                    executor_id TEXT,
                    parent_agent_instance_id TEXT,
                    status TEXT NOT NULL CHECK (status IN (
                        'CREATED', 'RUNNING', 'FAILED_SAFE_TO_RETRY', 'FAILED',
                        'BLOCKED', 'INTERRUPTED', 'CANCELLED', 'SUCCEEDED',
                        'IN_DOUBT', 'ORPHANED')),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    last_event_sequence INTEGER NOT NULL CHECK (last_event_sequence >= 0),
                    reason_code TEXT,
                    identity_gap_code TEXT,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, run_id, node_id, agent_instance_id),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_profile_id) REFERENCES agent_profiles(agent_profile_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (role_id) REFERENCES role_definitions(role_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (executor_id) REFERENCES executor_registry(executor_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (parent_agent_instance_id)
                        REFERENCES runtime_agent_instance_state_facts(agent_instance_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                INSERT INTO runtime_agent_instance_state_facts(
                    agent_instance_id, organization_id, run_id, node_id,
                    agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                    status, version, last_event_sequence, reason_code, identity_gap_code,
                    created_at, updated_at)
                SELECT old.agent_instance_id, run.organization_id, old.run_id, old.node_id,
                       CASE WHEN profile.organization_id = run.organization_id
                            THEN old.agent_profile_id ELSE NULL END,
                       CASE WHEN profile.organization_id = run.organization_id
                            THEN profile.role_id ELSE NULL END,
                       CASE WHEN EXISTS (SELECT 1 FROM executor_registry executor
                                          WHERE executor.executor_id = old.executor_id)
                            THEN old.executor_id ELSE NULL END,
                       NULL,
                       old.status, 0,
                       COALESCE((SELECT MAX(event.sequence)
                                   FROM timeline_events event
                                  WHERE event.organization_id = run.organization_id
                                    AND event.run_id = old.run_id), 0),
                       NULL,
                       CASE WHEN old.agent_profile_id IS NULL
                                  OR profile.organization_id IS NULL
                                  OR profile.organization_id <> run.organization_id
                                  OR profile.role_id IS NULL
                                  OR old.executor_id IS NULL
                                  OR NOT EXISTS (SELECT 1 FROM executor_registry executor
                                                   WHERE executor.executor_id = old.executor_id)
                            THEN 'LEGACY_IDENTITY_INCOMPLETE' ELSE NULL END,
                       old.created_at, old.updated_at
                  FROM agent_instances old
                  JOIN control_plane_runs run ON run.run_id = old.run_id
                  LEFT JOIN agent_profiles profile
                    ON profile.agent_profile_id = old.agent_profile_id
                """,
                """
                CREATE TABLE runtime_execution_lease_facts (
                    lease_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    assignment_id TEXT NOT NULL,
                    policy_lease_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'ISSUED', 'ACTIVE', 'EXPIRED', 'REVOKED', 'RELEASED', 'IN_DOUBT')),
                    issued_at INTEGER NOT NULL CHECK (issued_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > issued_at),
                    revoked_at INTEGER,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    last_event_sequence INTEGER NOT NULL CHECK (last_event_sequence >= 0),
                    reason_code TEXT,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, run_id, node_id, lease_id),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_instance_id)
                        REFERENCES runtime_agent_instance_state_facts(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (assignment_id) REFERENCES executor_assignments(assignment_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_lease_id) REFERENCES policy_leases(lease_id)
                        ON DELETE RESTRICT,
                    CHECK (revoked_at IS NULL OR revoked_at >= issued_at)
                )
                """,
                "CREATE INDEX idx_runtime_agent_instance_scope ON "
                        + "runtime_agent_instance_state_facts(organization_id, run_id, node_id, status)",
                "CREATE INDEX idx_runtime_agent_instance_executor ON "
                        + "runtime_agent_instance_state_facts(executor_id, status)",
                "CREATE INDEX idx_runtime_execution_lease_scope ON "
                        + "runtime_execution_lease_facts(organization_id, run_id, node_id, status)",
                "CREATE INDEX idx_runtime_execution_lease_expiry ON "
                        + "runtime_execution_lease_facts(status, expires_at)",
                "CREATE UNIQUE INDEX uq_runtime_execution_lease_active_node ON "
                        + "runtime_execution_lease_facts(organization_id, run_id, node_id) "
                        + "WHERE status IN ('ISSUED', 'ACTIVE')")));
    }
}
