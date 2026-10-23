package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v34 durable idempotency and side-effect claim facts. */
public final class ActionLedgerMigrations {

    private ActionLedgerMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(34, "action_ledger", List.of(
                """
                CREATE TABLE action_ledger (
                    action_id TEXT PRIMARY KEY NOT NULL,
                    idempotency_key TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    node_run_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    executor_id TEXT,
                    delegation_id TEXT,
                    policy_decision_id TEXT,
                    approval_id TEXT,
                    tool TEXT NOT NULL,
                    capability TEXT NOT NULL,
                    target TEXT NOT NULL,
                    state TEXT NOT NULL CHECK (state IN (
                        'EXECUTING', 'COMPLETED', 'FAILED', 'IN_DOUBT',
                        'CANCELLED', 'UNKNOWN')),
                    attempt INTEGER NOT NULL CHECK (attempt >= 1),
                    started_at INTEGER NOT NULL CHECK (started_at >= 0),
                    finished_at INTEGER,
                    result_ref TEXT,
                    result_summary TEXT,
                    error TEXT,
                    version INTEGER NOT NULL CHECK (version >= 0),
                    owner_token TEXT NOT NULL,
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
                    UNIQUE (organization_id, run_id, idempotency_key),
                    CHECK (finished_at IS NULL OR finished_at >= started_at)
                )
                """,
                "CREATE INDEX idx_action_ledger_scope ON action_ledger"
                        + "(organization_id, run_id, state, updated_at)",
                "CREATE INDEX idx_action_ledger_digest ON action_ledger"
                        + "(organization_id, run_id, action_digest)")));
    }
}
