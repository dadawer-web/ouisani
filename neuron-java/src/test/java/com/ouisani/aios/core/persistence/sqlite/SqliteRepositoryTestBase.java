package com.ouisani.aios.core.persistence.sqlite;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

/** Minimal isolated database fixture for future SQLite repositories. */
abstract class SqliteRepositoryTestBase {

    @TempDir
    protected Path tempDir;

    protected SqliteConnectionFactory factory;

    @BeforeEach
    void migrateFreshDatabase() {
        factory = factory("repository.sqlite3");
        new SqliteMigrationRunner(factory).migrate();
    }

    protected SqliteConnectionFactory factory(String fileName) {
        return new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve(fileName)));
    }
}
