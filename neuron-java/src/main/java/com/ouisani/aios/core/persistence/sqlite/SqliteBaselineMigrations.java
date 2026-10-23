package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** Versioned, intentionally minimal control-plane schema. */
public final class SqliteBaselineMigrations {

    private SqliteBaselineMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(
                new SqliteMigration(1, "database_metadata", List.of(
                        """
                        CREATE TABLE database_metadata (
                            metadata_key TEXT PRIMARY KEY NOT NULL,
                            metadata_value TEXT NOT NULL,
                            updated_at INTEGER NOT NULL
                        )
                        """,
                        """
                        INSERT INTO database_metadata(metadata_key, metadata_value, updated_at)
                        VALUES ('schema_contract', 'control-plane-baseline', CAST(strftime('%s','now') AS INTEGER))
                        """)),
                new SqliteMigration(2, "timeline_events", List.of(
                        """
                        CREATE TABLE timeline_events (
                            event_id TEXT PRIMARY KEY NOT NULL,
                            schema_version TEXT NOT NULL,
                            event_type TEXT NOT NULL,
                            sequence INTEGER NOT NULL CHECK (sequence >= 0),
                            event_timestamp INTEGER NOT NULL,
                            trace_id TEXT,
                            organization_id TEXT,
                            executor_id TEXT,
                            agent_profile_id TEXT,
                            agent_instance_id TEXT,
                            resource_space_id TEXT,
                            mission_id TEXT,
                            run_id TEXT,
                            node_id TEXT,
                            policy_set_id TEXT,
                            payload_json TEXT NOT NULL,
                            created_at INTEGER NOT NULL,
                            UNIQUE (run_id, sequence),
                            CHECK ((run_id IS NULL AND sequence = 0)
                                OR (run_id IS NOT NULL AND sequence > 0))
                        )
                        """,
                        "CREATE INDEX idx_timeline_events_run_sequence ON timeline_events(run_id, sequence)",
                        "CREATE INDEX idx_timeline_events_created_at ON timeline_events(created_at)")),
                new SqliteMigration(3, "transactional_outbox", List.of(
                        """
                        CREATE TABLE transactional_outbox (
                            outbox_id TEXT PRIMARY KEY NOT NULL,
                            event_id TEXT NOT NULL UNIQUE,
                            channel TEXT NOT NULL,
                            payload_json TEXT NOT NULL,
                            created_at INTEGER NOT NULL,
                            published_at INTEGER,
                            attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
                            status TEXT NOT NULL DEFAULT 'PENDING'
                                CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
                            FOREIGN KEY (event_id) REFERENCES timeline_events(event_id)
                                ON DELETE RESTRICT
                        )
                        """,
                        "CREATE INDEX idx_outbox_status_created ON transactional_outbox(status, created_at)"))
        );
    }
}
