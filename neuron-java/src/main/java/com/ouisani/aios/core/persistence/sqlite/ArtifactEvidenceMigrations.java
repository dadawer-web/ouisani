package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v9 schema for metadata-only Artifact and Evidence facts. */
public final class ArtifactEvidenceMigrations {

    private ArtifactEvidenceMigrations() {
    }

    /** Independent migration; v1-v8 definitions remain immutable. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(9, "artifact_evidence_metadata", List.of(
                """
                CREATE TABLE artifact_metadata (
                    artifact_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    producer_agent_id TEXT,
                    producer_executor_id TEXT,
                    media_type TEXT NOT NULL CHECK (length(media_type) BETWEEN 1 AND 512),
                    schema_version TEXT NOT NULL,
                    location_ref TEXT NOT NULL CHECK (length(location_ref) BETWEEN 1 AND 2048),
                    content_digest TEXT NOT NULL CHECK (content_digest GLOB 'sha256:*'),
                    size_bytes INTEGER NOT NULL CHECK (size_bytes >= 0),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    verification_status TEXT NOT NULL CHECK
                        (verification_status IN ('VERIFIED', 'EVIDENCE_GAP')),
                    verification_code TEXT NOT NULL CHECK (length(verification_code) BETWEEN 1 AND 80),
                    input_refs_json TEXT NOT NULL,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE artifact_lineage (
                    artifact_id TEXT NOT NULL,
                    input_ref_id TEXT NOT NULL,
                    position INTEGER NOT NULL CHECK (position >= 0),
                    PRIMARY KEY (artifact_id, position),
                    UNIQUE (artifact_id, input_ref_id),
                    FOREIGN KEY (artifact_id) REFERENCES artifact_metadata(artifact_id)
                        ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE evidence_records (
                    evidence_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    artifact_id TEXT,
                    route_decision_id TEXT,
                    delegation_id TEXT,
                    policy_decision_id TEXT,
                    approval_id TEXT,
                    action_id TEXT,
                    agent_message_id TEXT,
                    memory_ref_id TEXT,
                    kind TEXT NOT NULL CHECK (length(kind) BETWEEN 1 AND 256),
                    summary TEXT NOT NULL CHECK (length(summary) <= 2000),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    status TEXT NOT NULL CHECK (status IN ('VERIFIED', 'EVIDENCE_GAP')),
                    gap_code TEXT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id) REFERENCES control_plane_runs(run_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (artifact_id) REFERENCES artifact_metadata(artifact_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (policy_decision_id) REFERENCES policy_decisions(decision_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (approval_id) REFERENCES approval_requests(decision_id)
                        ON DELETE RESTRICT,
                    CHECK ((status = 'VERIFIED' AND gap_code IS NULL)
                        OR (status = 'EVIDENCE_GAP' AND gap_code IS NOT NULL))
                )
                """,
                "CREATE INDEX idx_artifact_metadata_run ON artifact_metadata(organization_id, run_id)",
                "CREATE INDEX idx_artifact_metadata_digest ON artifact_metadata(content_digest)",
                "CREATE INDEX idx_artifact_lineage_input ON artifact_lineage(input_ref_id)",
                "CREATE INDEX idx_evidence_records_run ON evidence_records(organization_id, run_id)",
                "CREATE INDEX idx_evidence_records_artifact ON evidence_records(artifact_id, created_at)")));
    }
}
