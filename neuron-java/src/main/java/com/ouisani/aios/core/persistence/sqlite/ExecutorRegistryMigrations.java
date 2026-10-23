package com.ouisani.aios.core.persistence.sqlite;

import java.util.ArrayList;
import java.util.List;

/** Schema owned by the P1-02 Executor Registry application service. */
public final class ExecutorRegistryMigrations {

    private ExecutorRegistryMigrations() {
    }

    /** Returns only the registry migration; P0-08 baseline migrations stay immutable. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(4, "executor_registry", List.of(
                """
                CREATE TABLE executor_registry (
                    executor_id TEXT PRIMARY KEY NOT NULL,
                    adapter_type TEXT NOT NULL,
                    protocol_major INTEGER NOT NULL CHECK (protocol_major >= 1),
                    protocol_minor INTEGER NOT NULL CHECK (protocol_minor >= 0),
                    status TEXT NOT NULL CHECK (status IN
                        ('REGISTERING', 'AVAILABLE', 'DEGRADED', 'QUARANTINED', 'OFFLINE', 'DISABLED')),
                    governance_level TEXT NOT NULL CHECK (governance_level IN
                        ('CONNECTED', 'OBSERVED', 'MANAGED', 'GOVERNED', 'RECOVERABLE')),
                    registration_key TEXT NOT NULL UNIQUE,
                    registration_fingerprint TEXT NOT NULL,
                    observed_at INTEGER NOT NULL CHECK (observed_at >= 0),
                    registered_at INTEGER NOT NULL CHECK (registered_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0)
                )
                """,
                """
                CREATE TABLE executor_capabilities (
                    executor_id TEXT NOT NULL,
                    capability_id TEXT NOT NULL,
                    capability_name TEXT NOT NULL,
                    schema_major INTEGER NOT NULL CHECK (schema_major >= 1),
                    schema_minor INTEGER NOT NULL CHECK (schema_minor >= 0),
                    operations_json TEXT NOT NULL,
                    minimum_governance TEXT NOT NULL CHECK (minimum_governance IN
                        ('CONNECTED', 'OBSERVED', 'MANAGED', 'GOVERNED', 'RECOVERABLE')),
                    PRIMARY KEY (executor_id, capability_id),
                    FOREIGN KEY (executor_id) REFERENCES executor_registry(executor_id)
                        ON DELETE CASCADE
                )
                """,
                "CREATE INDEX idx_executor_registry_status ON executor_registry(status)",
                "CREATE INDEX idx_executor_capabilities_capability ON executor_capabilities(capability_id)")));
    }

    /** Ordered P0 baseline plus P1-02 migration for startup wiring and tests. */
    public static List<SqliteMigration> withBaseline() {
        List<SqliteMigration> result = new ArrayList<>(SqliteBaselineMigrations.all());
        result.addAll(all());
        return List.copyOf(result);
    }
}
