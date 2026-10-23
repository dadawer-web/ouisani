package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/**
 * v32 establishes the Runtime Run/Node state facts.
 *
 * <p>The older status columns remain as a compatibility projection for
 * Stage 1 readers.  New Runtime state writes use these tables as their sole
 * mutable state source; the migration copies the existing snapshot once and
 * does not copy any user payload.</p>
 */
public final class RuntimeStateMigrations {

    private RuntimeStateMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(32, "runtime_state_facts", List.of(
                """
                CREATE TABLE runtime_run_state_facts (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'SUBMITTED', 'RUNNING', 'PAUSING', 'PAUSED', 'INTERRUPTED',
                        'BLOCKED', 'CANCELLING', 'CANCELLED', 'SUCCEEDED', 'FAILED',
                        'IN_DOUBT')),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    last_event_sequence INTEGER NOT NULL CHECK (last_event_sequence >= 0),
                    reason_code TEXT,
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, run_id),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE runtime_node_state_facts (
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'PENDING', 'NOT_STARTED', 'RUNNING', 'FAILED_SAFE_TO_RETRY',
                        'INTERRUPTED', 'BLOCKED', 'SUCCEEDED', 'FAILED', 'CANCELLED',
                        'IN_DOUBT')),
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
                INSERT INTO runtime_run_state_facts(
                    run_id, organization_id, status, version, last_event_sequence,
                    reason_code, updated_at)
                SELECT run.run_id, run.organization_id,
                       COALESCE(status_row.status, run.status),
                       0,
                       COALESCE((SELECT MAX(event.sequence)
                                   FROM timeline_events event
                                  WHERE event.organization_id = run.organization_id
                                    AND event.run_id = run.run_id), 0),
                       NULL,
                       run.updated_at
                  FROM control_plane_runs run
                  LEFT JOIN control_plane_run_status status_row
                    ON status_row.run_id = run.run_id
                """,
                """
                INSERT INTO runtime_node_state_facts(
                    organization_id, run_id, node_id, status, version,
                    last_event_sequence, reason_code, updated_at)
                SELECT run.organization_id, node.run_id, node.node_id,
                       node.status,
                       0,
                       COALESCE((SELECT MAX(event.sequence)
                                   FROM timeline_events event
                                  WHERE event.organization_id = run.organization_id
                                    AND event.run_id = node.run_id), 0),
                       NULL,
                       node.updated_at
                  FROM run_nodes node
                  JOIN control_plane_runs run ON run.run_id = node.run_id
                """,
                "CREATE INDEX idx_runtime_run_state_org_status ON runtime_run_state_facts"
                        + "(organization_id, status, updated_at, run_id)",
                "CREATE INDEX idx_runtime_node_state_scope ON runtime_node_state_facts"
                        + "(organization_id, run_id, status, node_id)")));
    }
}
