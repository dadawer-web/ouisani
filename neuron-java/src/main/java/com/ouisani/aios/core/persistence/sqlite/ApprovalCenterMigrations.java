package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v15 additive schema for the global Approval Center.
 *
 * <p>The v8 status check is intentionally left immutable.  A revoked request
 * is stored as a denied row with explicit revocation metadata and is mapped to
 * {@code REVOKED} at the domain boundary.  This preserves old databases while
 * making revocation distinguishable and fail-closed.</p>
 */
public final class ApprovalCenterMigrations {

    private ApprovalCenterMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(15, "approval_center", List.of(
                "ALTER TABLE policy_decisions ADD COLUMN identity_chain TEXT NOT NULL DEFAULT 'legacy'",
                "ALTER TABLE policy_decisions ADD COLUMN resource_target TEXT NOT NULL DEFAULT 'legacy.unknown'",
                "ALTER TABLE policy_decisions ADD COLUMN requester TEXT NOT NULL DEFAULT 'legacy.unknown'",
                "ALTER TABLE policy_decisions ADD COLUMN required_approver_role TEXT NOT NULL DEFAULT 'local-owner'",
                "ALTER TABLE approval_requests ADD COLUMN identity_chain TEXT NOT NULL DEFAULT 'legacy'",
                "ALTER TABLE approval_requests ADD COLUMN capability TEXT NOT NULL DEFAULT 'legacy.unknown'",
                "ALTER TABLE approval_requests ADD COLUMN resource_target TEXT NOT NULL DEFAULT 'legacy.unknown'",
                "ALTER TABLE approval_requests ADD COLUMN policy_set_id TEXT",
                "ALTER TABLE approval_requests ADD COLUMN policy_version INTEGER",
                "ALTER TABLE approval_requests ADD COLUMN rule_id TEXT",
                "ALTER TABLE approval_requests ADD COLUMN requester TEXT NOT NULL DEFAULT 'legacy.unknown'",
                "ALTER TABLE approval_requests ADD COLUMN required_approver_role TEXT NOT NULL DEFAULT 'local-owner'",
                "ALTER TABLE approval_requests ADD COLUMN revoked_at INTEGER",
                "ALTER TABLE approval_requests ADD COLUMN revoked_by TEXT",
                "ALTER TABLE approval_requests ADD COLUMN revocation_reason TEXT",
                "UPDATE approval_requests SET policy_set_id = (SELECT policy_set_id FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "policy_version = (SELECT policy_version FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "rule_id = (SELECT rule_id FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "identity_chain = (SELECT identity_chain FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "resource_target = (SELECT resource_target FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "requester = (SELECT requester FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "required_approver_role = (SELECT required_approver_role FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id),\n"
                        + "capability = (SELECT capability FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id)\n"
                        + "WHERE EXISTS (SELECT 1 FROM policy_decisions d WHERE d.decision_id = approval_requests.decision_id)",
                "CREATE INDEX idx_approval_center_filters ON approval_requests(organization_id, run_id, risk, status, expires_at)",
                "CREATE INDEX idx_approval_center_revoked ON approval_requests(revoked_at, revoked_by)")));
    }
}
