package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v42 additive facts for artifact storage context and export audit. */
public final class EvidenceReplayMigrations {

    private EvidenceReplayMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(42, "evidence_replay_facts", List.of(
                "ALTER TABLE artifact_metadata ADD COLUMN resource_space_id TEXT",
                "ALTER TABLE artifact_metadata ADD COLUMN retention_policy TEXT",
                "CREATE INDEX idx_artifact_metadata_resource_space ON artifact_metadata"
                        + "(organization_id, resource_space_id, run_id)",
                """
                CREATE TABLE evidence_export_audit (
                    export_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    operator_id TEXT NOT NULL CHECK (length(operator_id) BETWEEN 1 AND 256),
                    export_scope TEXT NOT NULL CHECK (length(export_scope) BETWEEN 1 AND 256),
                    manifest_digest TEXT NOT NULL CHECK (manifest_digest GLOB 'sha256:*'),
                    item_count INTEGER NOT NULL CHECK (item_count >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_evidence_export_audit_scope ON evidence_export_audit"
                        + "(organization_id, run_id, created_at, export_id)")));
    }
}
