package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v41 canonical governed-memory metadata, conflict and audit facts. */
public final class MemoryGovernanceMigrations {

    private MemoryGovernanceMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(41, "governed_memory_facts", List.of(
                """
                CREATE TABLE governed_memory_records (
                    memory_id TEXT NOT NULL,
                    version INTEGER NOT NULL CHECK (version >= 1),
                    organization_id TEXT NOT NULL,
                    scope TEXT NOT NULL CHECK (scope IN ('PRIVATE', 'ROLE', 'ORGANIZATION', 'RUN')),
                    owner_id TEXT,
                    subject_id TEXT,
                    source_refs_json TEXT NOT NULL,
                    content_ref TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    classification TEXT NOT NULL,
                    created_by_agent_instance_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    expires_at INTEGER,
                    status TEXT NOT NULL CHECK (status IN (
                        'CANDIDATE', 'ACTIVE', 'CONFLICTED', 'SUPERSEDED',
                        'EXPIRED', 'TOMBSTONED', 'TOMBSTONE_INDEX_PENDING')),
                    supersedes_memory_id TEXT,
                    confidence REAL NOT NULL CHECK (confidence >= 0.0 AND confidence <= 1.0),
                    index_state TEXT NOT NULL CHECK (index_state IN (
                        'NOT_INDEXED', 'INDEXED', 'DELETE_PENDING', 'DELETED', 'FAILED')),
                    content_provider TEXT NOT NULL,
                    index_provider TEXT NOT NULL,
                    PRIMARY KEY (memory_id, version),
                    CHECK (expires_at IS NULL OR expires_at > created_at),
                    CHECK (scope <> 'PRIVATE' OR owner_id IS NOT NULL),
                    CHECK (scope NOT IN ('ROLE', 'RUN') OR subject_id IS NOT NULL)
                )
                """,
                "CREATE INDEX idx_governed_memory_org_current ON governed_memory_records"
                        + "(organization_id, memory_id, version DESC)",
                "CREATE INDEX idx_governed_memory_org_classification ON governed_memory_records"
                        + "(organization_id, classification, status, created_at DESC)",
                """
                CREATE TABLE memory_resolution_tasks (
                    task_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    memory_id TEXT NOT NULL,
                    left_version INTEGER NOT NULL CHECK (left_version >= 1),
                    right_version INTEGER NOT NULL CHECK (right_version >= 1),
                    status TEXT NOT NULL CHECK (status IN ('OPEN', 'RESOLVED', 'CANCELLED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    resolved_by TEXT,
                    selected_version INTEGER,
                    CHECK (left_version <> right_version),
                    CHECK (selected_version IS NULL OR selected_version >= 1),
                    FOREIGN KEY (memory_id, left_version)
                        REFERENCES governed_memory_records(memory_id, version)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (memory_id, right_version)
                        REFERENCES governed_memory_records(memory_id, version)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_memory_resolution_org_status ON memory_resolution_tasks"
                        + "(organization_id, status, created_at, task_id)",
                """
                CREATE TABLE memory_governance_audit (
                    audit_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    memory_id TEXT NOT NULL,
                    version INTEGER NOT NULL CHECK (version >= 1),
                    event_type TEXT NOT NULL,
                    actor_id TEXT NOT NULL,
                    decision_id TEXT,
                    detail TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    FOREIGN KEY (memory_id, version)
                        REFERENCES governed_memory_records(memory_id, version)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_memory_audit_scope ON memory_governance_audit"
                        + "(organization_id, memory_id, version, created_at, audit_id)")));
    }
}
