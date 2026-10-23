package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v44/v45 additive references from v1 operations to canonical governance facts. */
public final class AdapterOperationGovernanceMigrations {

    private AdapterOperationGovernanceMigrations() {
    }

    /**
     * The v43 operation ledger remains immutable.  These columns make the
     * verification result and the four canonical references durable without
     * rewriting existing SDK-only or evidence-gap rows.
     */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(44, "adapter_operation_governance", List.of(
                "ALTER TABLE adapter_operation_ledger ADD COLUMN governance_context_status TEXT NOT NULL DEFAULT 'NOT_SUPPLIED' CHECK (governance_context_status IN ('NOT_SUPPLIED', 'VERIFIED', 'EVIDENCE_GAP'))",
                "ALTER TABLE adapter_operation_ledger ADD COLUMN action_id TEXT",
                "ALTER TABLE adapter_operation_ledger ADD COLUMN delegation_id TEXT",
                "ALTER TABLE adapter_operation_ledger ADD COLUMN policy_decision_id TEXT",
                "ALTER TABLE adapter_operation_ledger ADD COLUMN approval_id TEXT",
                "ALTER TABLE adapter_operation_ledger ADD COLUMN governance_context_digest TEXT",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN governance_context_status TEXT NOT NULL DEFAULT 'NOT_SUPPLIED' CHECK (governance_context_status IN ('NOT_SUPPLIED', 'VERIFIED', 'EVIDENCE_GAP'))",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN action_id TEXT",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN delegation_id TEXT",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN policy_decision_id TEXT",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN approval_id TEXT",
                "ALTER TABLE adapter_operation_run_facts ADD COLUMN governance_context_digest TEXT",
                "CREATE INDEX idx_adapter_operation_governance_refs ON adapter_operation_ledger(organization_id, run_id, action_id, delegation_id, policy_decision_id, approval_id)",
                "CREATE INDEX idx_adapter_operation_governance_status ON adapter_operation_ledger(organization_id, run_id, governance_context_status)",
                "CREATE INDEX idx_adapter_operation_run_governance_refs ON adapter_operation_run_facts(organization_id, run_id, action_id, delegation_id, policy_decision_id, approval_id)")),
                new SqliteMigration(45, "adapter_operation_action_digest", List.of(
                        "ALTER TABLE adapter_operation_ledger ADD COLUMN action_digest TEXT",
                        "ALTER TABLE adapter_operation_run_facts ADD COLUMN action_digest TEXT")));
    }
}
