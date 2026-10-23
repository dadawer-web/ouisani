package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v39-v40 provider circuit facts and the provider-scoped Incident extension. */
public final class ProviderCircuitMigrations {
    private ProviderCircuitMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(39, "provider_circuit_breaker", List.of(
                """
                CREATE TABLE provider_circuit_states (
                    provider_key TEXT PRIMARY KEY NOT NULL,
                    provider_name TEXT NOT NULL,
                    account_ref TEXT NOT NULL,
                    model TEXT NOT NULL,
                    state TEXT NOT NULL CHECK (state IN ('CLOSED', 'OPEN', 'HALF_OPEN')),
                    opened_at INTEGER,
                    retry_at INTEGER,
                    consecutive_failures INTEGER NOT NULL CHECK (consecutive_failures >= 0),
                    probes_in_flight INTEGER NOT NULL CHECK (probes_in_flight >= 0),
                    last_failure_category TEXT CHECK (last_failure_category IS NULL OR
                        last_failure_category IN (
                            'RATE_LIMITED', 'QUOTA_EXHAUSTED', 'AUTH_FAILED',
                            'TRANSIENT', 'PERMANENT')),
                    last_provider_request_id TEXT,
                    last_reason_code TEXT,
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    CHECK (state = 'CLOSED' OR retry_at IS NOT NULL)
                )
                """,
                """
                CREATE TABLE incidents_v39 (
                    incident_id TEXT PRIMARY KEY NOT NULL,
                    incident_key TEXT NOT NULL,
                    type TEXT NOT NULL CHECK (type IN (
                        'EXECUTOR_HEARTBEAT_MISSED', 'EXECUTOR_OFFLINE',
                        'NODE_WAITING_RECOVERY', 'ACTION_IN_DOUBT',
                        'PROVIDER_CIRCUIT_OPEN')),
                    severity TEXT NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
                    status TEXT NOT NULL CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
                    organization_id TEXT,
                    run_id TEXT,
                    executor_id TEXT,
                    node_id TEXT,
                    agent_instance_id TEXT,
                    lease_id TEXT,
                    provider_key TEXT,
                    current_action TEXT,
                    evidence_refs_json TEXT NOT NULL,
                    recommended_action TEXT NOT NULL,
                    first_observed_at INTEGER NOT NULL CHECK (first_observed_at >= 0),
                    last_observed_at INTEGER NOT NULL CHECK (last_observed_at >= first_observed_at),
                    acknowledged_by TEXT,
                    acknowledged_at INTEGER,
                    resolved_at INTEGER,
                    occurrence_count INTEGER NOT NULL DEFAULT 1 CHECK (occurrence_count > 0),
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
                    CHECK (provider_key IS NOT NULL OR organization_id IS NOT NULL
                           OR run_id IS NOT NULL OR executor_id IS NOT NULL OR node_id IS NOT NULL),
                    UNIQUE (incident_id)
                )
                """,
                """
                INSERT INTO incidents_v39(
                    incident_id, incident_key, type, severity, status,
                    organization_id, run_id, executor_id, node_id,
                    agent_instance_id, lease_id, provider_key, current_action,
                    evidence_refs_json, recommended_action, first_observed_at,
                    last_observed_at, acknowledged_by, acknowledged_at, resolved_at,
                    occurrence_count, version, updated_at)
                SELECT incident_id, incident_key, type, severity, status,
                       organization_id, run_id, executor_id, node_id,
                       agent_instance_id, lease_id, NULL, current_action,
                       evidence_refs_json, recommended_action, first_observed_at,
                       last_observed_at, acknowledged_by, acknowledged_at, resolved_at,
                       occurrence_count, version, updated_at
                  FROM incidents
                """,
                "DROP TABLE incidents",
                "ALTER TABLE incidents_v39 RENAME TO incidents",
                "CREATE UNIQUE INDEX idx_incidents_scope_key ON incidents"
                        + "(COALESCE(organization_id, ''), incident_key)",
                "CREATE INDEX idx_incidents_org_status ON incidents"
                        + "(organization_id, status, last_observed_at, incident_id)",
                "CREATE INDEX idx_incidents_executor_status ON incidents"
                        + "(executor_id, status, last_observed_at)",
                "CREATE INDEX idx_incidents_run_scope ON incidents"
                        + "(organization_id, run_id, node_id, lease_id, incident_id)")),
                new SqliteMigration(40, "provider_waiting_node_state", List.of(
                        """
                        CREATE TABLE runtime_node_state_facts_v40 (
                            organization_id TEXT NOT NULL,
                            run_id TEXT NOT NULL,
                            node_id TEXT NOT NULL,
                            status TEXT NOT NULL CHECK (status IN (
                                'PENDING', 'NOT_STARTED', 'RUNNING', 'WAITING_PROVIDER',
                                'FAILED_SAFE_TO_RETRY', 'INTERRUPTED', 'BLOCKED', 'SUCCEEDED',
                                'FAILED', 'CANCELLED', 'IN_DOUBT')),
                            version INTEGER NOT NULL CHECK (version >= 0),
                            last_event_sequence INTEGER NOT NULL CHECK (last_event_sequence >= 0),
                            reason_code TEXT,
                            updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                            PRIMARY KEY (organization_id, run_id, node_id),
                            FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                                ON DELETE RESTRICT,
                            FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                                ON DELETE RESTRICT
                        )
                        """,
                        """
                        INSERT INTO runtime_node_state_facts_v40(
                            organization_id, run_id, node_id, status, version,
                            last_event_sequence, reason_code, updated_at)
                        SELECT organization_id, run_id, node_id, status, version,
                               last_event_sequence, reason_code, updated_at
                          FROM runtime_node_state_facts
                        """,
                        "DROP TABLE runtime_node_state_facts",
                        "ALTER TABLE runtime_node_state_facts_v40 RENAME TO runtime_node_state_facts",
                        "CREATE INDEX idx_runtime_node_state_scope ON runtime_node_state_facts"
                                + "(organization_id, run_id, status, node_id)")));
    }
}
