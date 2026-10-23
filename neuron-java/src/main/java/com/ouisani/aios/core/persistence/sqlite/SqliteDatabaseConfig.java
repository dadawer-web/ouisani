package com.ouisani.aios.core.persistence.sqlite;

import com.ouisani.aios.core.config.NeuronConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Immutable SQLite connection settings.  Production callers derive this from
 * the one already-loaded {@link NeuronConfig}; tests may point it at a temp
 * file without changing process configuration.
 */
public record SqliteDatabaseConfig(Path databasePath, int busyTimeoutMillis) {

    public static final int DEFAULT_BUSY_TIMEOUT_MILLIS = 5_000;

    public SqliteDatabaseConfig {
        databasePath = Objects.requireNonNull(databasePath, "database path must not be null")
                .toAbsolutePath().normalize();
        if (databasePath.getFileName() == null) {
            throw new IllegalArgumentException("database path must name a file");
        }
        if (Files.exists(databasePath) && Files.isDirectory(databasePath)) {
            throw new IllegalArgumentException("database path must be a file: " + databasePath);
        }
        if (busyTimeoutMillis <= 0) {
            throw new IllegalArgumentException("busy timeout must be positive");
        }
    }

    public static SqliteDatabaseConfig from(NeuronConfig config) {
        Objects.requireNonNull(config, "NeuronConfig must not be null");
        return new SqliteDatabaseConfig(config.databasePath(), DEFAULT_BUSY_TIMEOUT_MILLIS);
    }

    public static SqliteDatabaseConfig forPath(Path databasePath) {
        return new SqliteDatabaseConfig(databasePath, DEFAULT_BUSY_TIMEOUT_MILLIS);
    }

    public String jdbcUrl() {
        return "jdbc:sqlite:" + databasePath;
    }
}
