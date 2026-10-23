package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v35 durable heartbeat observations; registration remains owned by v4. */
public final class ExecutorHealthMigrations {

    private ExecutorHealthMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(35, "executor_health_facts", List.of(
                """
                CREATE TABLE executor_health_facts (
                    executor_id TEXT PRIMARY KEY NOT NULL,
                    health_state TEXT NOT NULL CHECK (health_state IN ('HEALTHY', 'SUSPECT', 'OFFLINE')),
                    last_observed_monotonic INTEGER NOT NULL,
                    last_heartbeat_wall_clock INTEGER NOT NULL CHECK (last_heartbeat_wall_clock >= 0),
                    clock_domain_id TEXT NOT NULL,
                    reason_code TEXT,
                    state_changed_at INTEGER NOT NULL CHECK (state_changed_at >= 0),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    FOREIGN KEY (executor_id) REFERENCES executor_registry(executor_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_executor_health_state ON executor_health_facts"
                        + "(health_state, updated_at, executor_id)")));
    }
}
