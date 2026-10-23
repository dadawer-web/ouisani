package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** P2-03 append-only schema for structured AgentMessage envelopes and delivery audit. */
public final class AgentMessageMigrations {

    private AgentMessageMigrations() {
    }

    /** v13 is independent of the already published v1-v12 definitions. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(13, "agent_messages", List.of(
                """
                CREATE TABLE agent_messages (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    schema_version TEXT NOT NULL CHECK (schema_version = '1.0'),
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    plan_version_id TEXT NOT NULL,
                    from_agent_instance_id TEXT NOT NULL,
                    to_role_id TEXT,
                    to_agent_instance_id TEXT,
                    message_type TEXT NOT NULL CHECK (message_type IN
                        ('TASK_HANDOFF', 'RESULT', 'QUESTION', 'ANSWER', 'CONTROL')),
                    causation_id TEXT,
                    correlation_id TEXT NOT NULL,
                    sequence INTEGER NOT NULL CHECK (sequence >= 1),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    payload_type TEXT NOT NULL CHECK (length(payload_type) BETWEEN 1 AND 128),
                    payload_json TEXT NOT NULL CHECK (length(payload_json) > 0),
                    artifact_refs_json TEXT NOT NULL,
                    memory_refs_json TEXT NOT NULL,
                    delegation_id TEXT,
                    UNIQUE (run_id, from_agent_instance_id, sequence),
                    CHECK ((to_role_id IS NULL) <> (to_agent_instance_id IS NULL)),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (from_agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (to_role_id) REFERENCES role_definitions(role_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (to_agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (delegation_id) REFERENCES delegation_leases(delegation_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE agent_message_deliveries (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    status TEXT NOT NULL CHECK (status IN
                        ('PENDING', 'PUBLISHED', 'DUPLICATE', 'FAILED')),
                    reason_code TEXT NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 128),
                    attempt_count INTEGER NOT NULL CHECK (attempt_count >= 0),
                    delivered_at INTEGER,
                    FOREIGN KEY (message_id) REFERENCES agent_messages(message_id)
                        ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE agent_message_audit (
                    audit_id INTEGER PRIMARY KEY AUTOINCREMENT,
                    message_id TEXT,
                    organization_id TEXT,
                    run_id TEXT,
                    outcome TEXT NOT NULL CHECK (outcome IN
                        ('ACCEPTED', 'DUPLICATE', 'CONFLICT', 'REJECTED',
                         'PUBLISHED', 'DELIVERY_FAILED', 'CONVERTED')),
                    reason_code TEXT NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 128),
                    source TEXT NOT NULL CHECK (length(source) BETWEEN 1 AND 128),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    details_json TEXT NOT NULL
                )
                """,
                "CREATE INDEX idx_agent_messages_run ON agent_messages(organization_id, run_id, sequence)",
                "CREATE INDEX idx_agent_messages_sender ON agent_messages(run_id, from_agent_instance_id, sequence)",
                "CREATE INDEX idx_agent_messages_target_agent ON agent_messages(to_agent_instance_id, created_at)",
                "CREATE INDEX idx_agent_messages_target_role ON agent_messages(to_role_id, created_at)",
                "CREATE INDEX idx_agent_message_audit_message ON agent_message_audit(message_id, created_at)")));
    }
}
