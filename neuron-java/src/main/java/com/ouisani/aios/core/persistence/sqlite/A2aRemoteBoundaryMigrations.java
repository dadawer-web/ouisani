package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** P2-10 remote A2A trust anchors and durable event-delivery boundary. */
public final class A2aRemoteBoundaryMigrations {

    private A2aRemoteBoundaryMigrations() {
    }

    /** v30 is appended after the published control-plane migrations. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(30, "a2a_remote_boundary", List.of(
                """
                CREATE TABLE a2a_remote_nodes (
                    node_id TEXT PRIMARY KEY NOT NULL,
                    endpoint TEXT NOT NULL CHECK (length(endpoint) BETWEEN 1 AND 2048),
                    trust_anchor_ref TEXT NOT NULL CHECK (
                        length(trust_anchor_ref) BETWEEN 1 AND 256),
                    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED')),
                    registered_at INTEGER NOT NULL CHECK (registered_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0)
                )
                """,
                "CREATE INDEX idx_a2a_remote_nodes_status ON a2a_remote_nodes(status, node_id)",
                """
                CREATE TABLE a2a_remote_events (
                    event_id TEXT PRIMARY KEY NOT NULL,
                    source_node_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    message_id TEXT NOT NULL,
                    state TEXT NOT NULL CHECK (state IN ('PENDING', 'ACCEPTED', 'REJECTED')),
                    reason_code TEXT NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 128),
                    received_at INTEGER NOT NULL CHECK (received_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (source_node_id, run_id, event_id)
                )
                """,
                "CREATE INDEX idx_a2a_remote_events_run ON a2a_remote_events(source_node_id, run_id, received_at)",
                "CREATE INDEX idx_a2a_remote_events_state ON a2a_remote_events(state, updated_at)")));
    }
}
