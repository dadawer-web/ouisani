package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v46 durable, metadata-only index projection for governed Memory. */
public final class MemoryIndexMigrations {

    private MemoryIndexMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(46, "memory_index_facts", List.of(
                """
                CREATE TABLE memory_index_facts (
                    organization_id TEXT NOT NULL,
                    memory_id TEXT NOT NULL,
                    version INTEGER NOT NULL CHECK (version >= 1),
                    scope TEXT NOT NULL,
                    owner_id TEXT,
                    subject_id TEXT,
                    source_refs_json TEXT NOT NULL,
                    content_ref TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    classification TEXT NOT NULL,
                    status TEXT NOT NULL,
                    expires_at INTEGER,
                    indexed_at INTEGER NOT NULL CHECK (indexed_at >= 0),
                    PRIMARY KEY (organization_id, memory_id, version),
                    FOREIGN KEY (memory_id, version)
                        REFERENCES governed_memory_records(memory_id, version)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_memory_index_scope ON memory_index_facts"
                        + "(organization_id, classification, indexed_at DESC)")));
    }
}
