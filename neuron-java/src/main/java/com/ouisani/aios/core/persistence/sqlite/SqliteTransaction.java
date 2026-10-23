package com.ouisani.aios.core.persistence.sqlite;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** Explicit transaction boundary with rollback-on-failure semantics. */
public final class SqliteTransaction {

    private SqliteTransaction() {
    }

    @FunctionalInterface
    public interface Work<T> {
        T apply(Connection connection) throws Exception;
    }

    public static <T> T execute(SqliteConnectionFactory factory, Work<T> work) {
        Objects.requireNonNull(factory, "SQLite connection factory must not be null");
        Objects.requireNonNull(work, "transaction work must not be null");
        try (Connection connection = factory.open()) {
            connection.setAutoCommit(false);
            try {
                T result = work.apply(connection);
                connection.commit();
                return result;
            } catch (RuntimeException failure) {
                rollback(connection, failure);
                throw failure;
            } catch (Exception failure) {
                rollback(connection, failure);
                throw new IllegalStateException("SQLite transaction rolled back", failure);
            } catch (Error failure) {
                rollback(connection, failure);
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("SQLite transaction could not open or commit", failure);
        }
    }

    private static void rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }
}
