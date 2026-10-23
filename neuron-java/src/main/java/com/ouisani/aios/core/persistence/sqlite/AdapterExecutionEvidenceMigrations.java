package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v16 durable facts used to resolve adapter execution evidence references. */
public final class AdapterExecutionEvidenceMigrations {

    private AdapterExecutionEvidenceMigrations() {
    }

    /**
     * This migration is append-only.  The v9 evidence schema remains the
     * published baseline; result lineage is added here so old databases can
     * upgrade without rewriting historical rows.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(16, "adapter_execution_evidence", List.of(
                "ALTER TABLE evidence_records ADD COLUMN result_id TEXT",
                """
                CREATE TABLE execution_route_facts (
                    route_decision_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_profile_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    policy_lease_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    resource_space_id TEXT NOT NULL,
                    rules_version TEXT NOT NULL,
                    trace_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE execution_action_facts (
                    action_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    route_decision_id TEXT NOT NULL,
                    delegation_id TEXT NOT NULL,
                    policy_decision_id TEXT NOT NULL,
                    approval_id TEXT,
                    agent_instance_id TEXT NOT NULL,
                    capability TEXT NOT NULL,
                    operation TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    parameter_summary TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE execution_result_facts (
                    result_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    route_decision_id TEXT NOT NULL,
                    delegation_id TEXT NOT NULL,
                    policy_decision_id TEXT NOT NULL,
                    approval_id TEXT,
                    action_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    result_status TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    observed_at INTEGER NOT NULL CHECK (observed_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_execution_route_facts_scope ON execution_route_facts(organization_id, run_id)",
                "CREATE INDEX idx_execution_action_facts_scope ON execution_action_facts(organization_id, run_id)",
                "CREATE INDEX idx_execution_result_facts_scope ON execution_result_facts(organization_id, run_id)",
                "CREATE INDEX idx_evidence_records_result ON evidence_records(result_id, created_at)")));
    }
}
