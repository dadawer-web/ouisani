package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** P2-01 append-only schema for versioned Organization configuration. */
public final class OrganizationVersionMigrations {

    private OrganizationVersionMigrations() {
    }

    /** v11 is independent and does not modify the published v1-v10 definitions. */
    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(11, "organization_versions", List.of(
                """
                CREATE TABLE organization_versions (
                    organization_version_id TEXT PRIMARY KEY NOT NULL,
                    organization_id TEXT NOT NULL,
                    revision INTEGER NOT NULL CHECK (revision >= 1),
                    status TEXT NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
                    created_at INTEGER NOT NULL CHECK (created_at >= 0),
                    created_by TEXT NOT NULL CHECK (length(created_by) BETWEEN 1 AND 256),
                    source_version_id TEXT,
                    snapshot_json TEXT NOT NULL CHECK (length(snapshot_json) > 0),
                    version INTEGER NOT NULL CHECK (version >= 0),
                    UNIQUE (organization_id, revision),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (source_version_id)
                        REFERENCES organization_versions(organization_version_id)
                        ON DELETE RESTRICT
                )
                """,
                """
                CREATE TABLE organization_version_migration_markers (
                    organization_id TEXT PRIMARY KEY NOT NULL,
                    organization_version_id TEXT NOT NULL,
                    migrated_at INTEGER NOT NULL CHECK (migrated_at >= 0),
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_version_id)
                        REFERENCES organization_versions(organization_version_id)
                        ON DELETE RESTRICT
                )
                """,
                "ALTER TABLE control_plane_runs ADD COLUMN organization_version_id TEXT REFERENCES organization_versions(organization_version_id)",
                "CREATE INDEX idx_organization_versions_org_revision ON organization_versions(organization_id, revision)",
                "CREATE INDEX idx_organization_versions_status ON organization_versions(organization_id, status)",
                "CREATE INDEX idx_runs_organization_version ON control_plane_runs(organization_version_id)")));
    }
}
