package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/**
 * v38 extends the published v36 Incident facts without changing its
 * checksum.  The table is rebuilt because SQLite cannot remove the original
 * table-level UNIQUE(incident_key) constraint in place.
 */
public final class IncidentRuntimeScopeMigrations {

    private IncidentRuntimeScopeMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(38, "incident_runtime_scope", List.of(
                """
                CREATE TABLE incidents_v38 (
                    incident_id TEXT PRIMARY KEY NOT NULL,
                    incident_key TEXT NOT NULL,
                    type TEXT NOT NULL CHECK (type IN (
                        'EXECUTOR_HEARTBEAT_MISSED', 'EXECUTOR_OFFLINE',
                        'NODE_WAITING_RECOVERY', 'ACTION_IN_DOUBT')),
                    severity TEXT NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
                    status TEXT NOT NULL CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
                    organization_id TEXT,
                    run_id TEXT,
                    executor_id TEXT,
                    node_id TEXT,
                    agent_instance_id TEXT,
                    lease_id TEXT,
                    current_action TEXT,
                    evidence_refs_json TEXT NOT NULL,
                    recommended_action TEXT NOT NULL,
                    first_observed_at INTEGER NOT NULL CHECK (first_observed_at >= 0),
                    last_observed_at INTEGER NOT NULL CHECK (last_observed_at >= first_observed_at),
                    acknowledged_by TEXT,
                    acknowledged_at INTEGER,
                    resolved_at INTEGER,
                    occurrence_count INTEGER NOT NULL DEFAULT 1
                        CHECK (occurrence_count > 0),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    CHECK ((status <> 'ACKNOWLEDGED') OR
                           (acknowledged_by IS NOT NULL AND acknowledged_at IS NOT NULL)),
                    CHECK ((status <> 'RESOLVED') OR resolved_at IS NOT NULL),
                    CHECK (run_id IS NULL OR organization_id IS NOT NULL),
                    CHECK (node_id IS NULL OR run_id IS NOT NULL),
                    CHECK (agent_instance_id IS NULL OR run_id IS NOT NULL),
                    CHECK (lease_id IS NULL OR
                           (run_id IS NOT NULL AND agent_instance_id IS NOT NULL)),
                    UNIQUE (incident_id)
                )
                """,
                """
                INSERT INTO incidents_v38(
                    incident_id, incident_key, type, severity, status,
                    organization_id, run_id, executor_id, node_id,
                    agent_instance_id, lease_id, current_action, evidence_refs_json,
                    recommended_action, first_observed_at, last_observed_at,
                    acknowledged_by, acknowledged_at, resolved_at, occurrence_count,
                    version, updated_at)
                SELECT incident_id, incident_key, type, severity, status,
                       organization_id, run_id, executor_id, node_id,
                       NULL, NULL, current_action, evidence_refs_json,
                       recommended_action, first_observed_at, last_observed_at,
                       acknowledged_by, acknowledged_at, resolved_at, 1, version, updated_at
                  FROM incidents
                """,
                "DROP TABLE incidents",
                "ALTER TABLE incidents_v38 RENAME TO incidents",
                "CREATE UNIQUE INDEX idx_incidents_scope_key ON incidents"
                        + "(COALESCE(organization_id, ''), incident_key)",
                "CREATE INDEX idx_incidents_org_status ON incidents"
                        + "(organization_id, status, last_observed_at, incident_id)",
                "CREATE INDEX idx_incidents_executor_status ON incidents"
                        + "(executor_id, status, last_observed_at)",
                "CREATE INDEX idx_incidents_run_scope ON incidents"
                        + "(organization_id, run_id, node_id, lease_id, incident_id)")));
    }
}
