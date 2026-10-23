package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v43 durable operation boundary facts for Agent Adapter Protocol v1. */
public final class AdapterOperationLedgerMigrations {

    private AdapterOperationLedgerMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(43, "adapter_operation_ledger", List.of(
                """
                CREATE TABLE adapter_operation_ledger (
                    operation_id TEXT PRIMARY KEY NOT NULL,
                    operation TEXT NOT NULL CHECK (operation IN (
                        'describe', 'register', 'health', 'start', 'events', 'cancel', 'result')),
                    request_id TEXT NOT NULL,
                    trace_id TEXT,
                    organization_id TEXT,
                    run_id TEXT,
                    executor_id TEXT,
                    node_id TEXT,
                    agent_profile_id TEXT,
                    agent_instance_id TEXT,
                    assignment_id TEXT,
                    lease_id TEXT,
                    idempotency_key TEXT,
                    semantic_digest TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN (
                        'RECORDED', 'COMPLETED', 'CANCELLED', 'REJECTED')),
                    response_json TEXT,
                    canonical_link_status TEXT NOT NULL CHECK (canonical_link_status IN (
                        'NOT_APPLICABLE', 'UNLINKED', 'LINKED')),
                    canonical_run_id TEXT,
                    canonical_node_id TEXT,
                    canonical_mission_id TEXT,
                    canonical_evidence_id TEXT,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    CHECK (canonical_run_id IS NULL OR canonical_link_status = 'LINKED'),
                    CHECK (canonical_link_status <> 'LINKED' OR canonical_run_id IS NOT NULL)
                )
                """,
                """
                CREATE UNIQUE INDEX uq_adapter_operation_idempotency
                    ON adapter_operation_ledger(operation, organization_id, run_id, idempotency_key)
                    WHERE idempotency_key IS NOT NULL
                """,
                """
                CREATE TABLE adapter_operation_run_facts (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    agent_profile_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    assignment_id TEXT NOT NULL,
                    lease_id TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    start_operation_id TEXT NOT NULL UNIQUE,
                    start_digest TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'CANCELLED')),
                    start_response_json TEXT NOT NULL,
                    result_json TEXT,
                    canonical_link_status TEXT NOT NULL CHECK (canonical_link_status IN (
                        'UNLINKED', 'LINKED')),
                    canonical_run_id TEXT,
                    canonical_node_id TEXT,
                    canonical_mission_id TEXT,
                    canonical_evidence_id TEXT,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    CHECK (canonical_run_id IS NULL OR canonical_link_status = 'LINKED'),
                    CHECK (canonical_link_status <> 'LINKED' OR canonical_run_id IS NOT NULL)
                )
                """,
                """
                CREATE TABLE adapter_operation_event_facts (
                    event_id TEXT PRIMARY KEY NOT NULL,
                    operation_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    sequence INTEGER NOT NULL CHECK (sequence > 0),
                    event_json TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    UNIQUE (run_id, sequence),
                    FOREIGN KEY (operation_id) REFERENCES adapter_operation_ledger(operation_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES adapter_operation_run_facts(run_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE adapter_operation_evidence_links (
                    operation_id TEXT NOT NULL,
                    evidence_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    link_type TEXT NOT NULL CHECK (link_type IN ('OPERATION', 'RESULT')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    PRIMARY KEY (operation_id, evidence_id, link_type),
                    FOREIGN KEY (operation_id) REFERENCES adapter_operation_ledger(operation_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (evidence_id) REFERENCES evidence_records(evidence_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_adapter_operation_scope ON adapter_operation_ledger"
                        + "(organization_id, run_id, created_at)",
                "CREATE INDEX idx_adapter_operation_events_scope ON adapter_operation_event_facts"
                        + "(organization_id, run_id, sequence)",
                "CREATE INDEX idx_adapter_operation_evidence ON adapter_operation_evidence_links"
                        + "(organization_id, run_id, evidence_id)")));
    }
}
