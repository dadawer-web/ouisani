package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v19 keeps provider token facts when a provider does not report billing cost. */
public final class UsageCostOptionalMigrations {

    private UsageCostOptionalMigrations() {
    }

    /** Additive repair; v17 remains unchanged for existing migration checksums. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(19, "usage_cost_optional", List.of(
                """
                CREATE TABLE control_plane_usage_facts_v19 (
                    usage_fact_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    action_id TEXT NOT NULL,
                    result_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    input_tokens INTEGER NOT NULL CHECK (input_tokens >= 0),
                    output_tokens INTEGER NOT NULL CHECK (output_tokens >= 0),
                    cost TEXT,
                    currency TEXT,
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
                INSERT INTO control_plane_usage_facts_v19(
                    usage_fact_id, organization_id, run_id, action_id, result_id,
                    agent_instance_id, executor_id, input_tokens, output_tokens,
                    cost, currency, observed_at)
                SELECT usage_fact_id, organization_id, run_id, action_id, result_id,
                       agent_instance_id, executor_id, input_tokens, output_tokens,
                       cost, currency, observed_at
                  FROM control_plane_usage_facts
                """,
                "DROP TABLE control_plane_usage_facts",
                "ALTER TABLE control_plane_usage_facts_v19 RENAME TO control_plane_usage_facts",
                "CREATE INDEX idx_control_plane_usage_scope ON control_plane_usage_facts"
                        + "(organization_id, run_id, observed_at)")));
    }
}
