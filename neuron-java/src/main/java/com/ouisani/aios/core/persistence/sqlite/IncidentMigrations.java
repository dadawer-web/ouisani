package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v36 durable, deduplicated Incident facts. */
public final class IncidentMigrations {

    private IncidentMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(36, "incident_facts", List.of(
                """
                CREATE TABLE incidents (
                    incident_id TEXT PRIMARY KEY NOT NULL,
                    incident_key TEXT NOT NULL UNIQUE,
                    type TEXT NOT NULL CHECK (type IN (
                        'EXECUTOR_HEARTBEAT_MISSED', 'EXECUTOR_OFFLINE',
                        'NODE_WAITING_RECOVERY', 'ACTION_IN_DOUBT')),
                    severity TEXT NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
                    status TEXT NOT NULL CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
                    organization_id TEXT,
                    run_id TEXT,
                    executor_id TEXT,
                    node_id TEXT,
                    current_action TEXT,
                    evidence_refs_json TEXT NOT NULL,
                    recommended_action TEXT NOT NULL,
                    first_observed_at INTEGER NOT NULL CHECK (first_observed_at >= 0),
                    last_observed_at INTEGER NOT NULL CHECK (last_observed_at >= first_observed_at),
                    acknowledged_by TEXT,
                    acknowledged_at INTEGER,
                    resolved_at INTEGER,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    CHECK (status <> 'ACKNOWLEDGED' OR
                           (acknowledged_by IS NOT NULL AND acknowledged_at IS NOT NULL)),
                    CHECK (status <> 'RESOLVED' OR resolved_at IS NOT NULL)
                )
                """,
                "CREATE INDEX idx_incidents_org_status ON incidents"
                        + "(organization_id, status, last_observed_at, incident_id)",
                "CREATE INDEX idx_incidents_executor_status ON incidents"
                        + "(executor_id, status, last_observed_at)")));
    }
}
