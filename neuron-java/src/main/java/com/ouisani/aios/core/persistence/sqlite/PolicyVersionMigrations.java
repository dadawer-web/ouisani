package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** P2-05 append-only schema for rule-based PolicyVersion facts and bindings. */
public final class PolicyVersionMigrations {

    private PolicyVersionMigrations() {
    }

    /** v14 is additive; historical v1-v13 migration definitions remain unchanged. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(14, "policy_versions", List.of(
                """
                CREATE TABLE policy_versions (
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    organization_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    created_by TEXT NOT NULL CHECK (length(created_by) BETWEEN 1 AND 256),
                    source_policy_set_id TEXT,
                    source_policy_version INTEGER,
                    rules_json TEXT NOT NULL CHECK (length(rules_json) > 0),
                    validation_digest TEXT NOT NULL CHECK (length(validation_digest) IN (0, 64)),
                    effective_scope TEXT NOT NULL CHECK (length(effective_scope) BETWEEN 1 AND 512),
                    lock_version INTEGER NOT NULL CHECK (lock_version >= 0),
                    published_by TEXT,
                    published_at INTEGER CHECK (published_at IS NULL OR published_at >= 0),
                    PRIMARY KEY (policy_set_id, policy_version),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (source_policy_set_id, source_policy_version)
                        REFERENCES policy_versions(policy_set_id, policy_version)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE policy_version_bindings (
                    binding_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL,
                    subject_scope TEXT NOT NULL CHECK (length(subject_scope) BETWEEN 1 AND 256),
                    resource_scope TEXT NOT NULL CHECK (length(resource_scope) BETWEEN 1 AND 1024),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    created_by TEXT NOT NULL CHECK (length(created_by) BETWEEN 1 AND 256),
                    source_policy_set_id TEXT,
                    source_policy_version INTEGER,
                    validation_digest TEXT NOT NULL CHECK (length(validation_digest) = 64),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_versions(policy_set_id, policy_version)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (source_policy_set_id, source_policy_version)
                        REFERENCES policy_versions(policy_set_id, policy_version)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE run_policy_version_bindings (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL,
                    binding_id TEXT NOT NULL,
                    bound_at INTEGER NOT NULL CHECK (bound_at >= 0),
                    bound_by TEXT NOT NULL CHECK (length(bound_by) BETWEEN 1 AND 256),
                    validation_digest TEXT NOT NULL CHECK (length(validation_digest) = 64),
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_set_id, policy_version)
                        REFERENCES policy_versions(policy_set_id, policy_version)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (binding_id) REFERENCES policy_version_bindings(binding_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_policy_versions_org ON policy_versions(organization_id, policy_set_id, policy_version)",
                "CREATE UNIQUE INDEX idx_policy_versions_one_draft ON policy_versions(organization_id, policy_set_id) WHERE status = 'DRAFT'",
                "CREATE INDEX idx_policy_version_bindings_policy ON policy_version_bindings(policy_set_id, policy_version)",
                "CREATE INDEX idx_run_policy_version_bindings_org ON run_policy_version_bindings(organization_id, policy_set_id, policy_version)")));
    }
}
