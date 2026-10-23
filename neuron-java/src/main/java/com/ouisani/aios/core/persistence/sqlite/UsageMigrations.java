package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v17 provider-reported usage and run budget facts. */
public final class UsageMigrations {

    private UsageMigrations() {
    }

    /**
     * Usage is append-only and keyed by the terminal result.  Budget is a
     * latest-snapshot fact scoped to one run; neither table stores prompts,
     * credentials, or provider response bodies.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(17, "usage_facts", List.of(
                """
                CREATE TABLE control_plane_usage_facts (
                    usage_fact_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    action_id TEXT NOT NULL,
                    result_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    input_tokens INTEGER NOT NULL CHECK (input_tokens >= 0),
                    output_tokens INTEGER NOT NULL CHECK (output_tokens >= 0),
                    cost TEXT NOT NULL,
                    currency TEXT NOT NULL,
                    observed_at INTEGER NOT NULL CHECK (observed_at >= 0),
                    UNIQUE (organization_id, run_id, result_id),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (result_id) REFERENCES execution_result_facts(result_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE control_plane_budget_facts (
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    used_actions INTEGER NOT NULL CHECK (used_actions >= 0),
                    action_limit INTEGER NOT NULL CHECK (action_limit >= 0),
                    currency TEXT NOT NULL,
                    observed_at INTEGER NOT NULL CHECK (observed_at >= 0),
                    PRIMARY KEY (organization_id, run_id),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_control_plane_usage_scope ON control_plane_usage_facts"
                        + "(organization_id, run_id, observed_at)",
                "CREATE INDEX idx_control_plane_budget_scope ON control_plane_budget_facts"
                        + "(organization_id, run_id, observed_at)")));
    }
}
