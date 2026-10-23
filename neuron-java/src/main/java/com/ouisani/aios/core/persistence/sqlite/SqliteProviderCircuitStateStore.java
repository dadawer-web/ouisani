package com.ouisani.aios.core.persistence.sqlite;

import com.ouisani.aios.core.llm.ProviderCircuitKey;
import com.ouisani.aios.core.llm.ProviderCircuitSnapshot;
import com.ouisani.aios.core.llm.ProviderCircuitState;
import com.ouisani.aios.core.llm.ProviderCircuitStateStore;
import com.ouisani.aios.core.llm.ProviderFailureCategory;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite-backed provider circuit state; it contains only non-secret metadata. */
public final class SqliteProviderCircuitStateStore implements ProviderCircuitStateStore {
    private final SqliteConnectionFactory database;

    public SqliteProviderCircuitStateStore(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    @Override
    public Optional<ProviderCircuitSnapshot> load(ProviderCircuitKey key) {
        Objects.requireNonNull(key, "provider circuit key must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM provider_circuit_states WHERE provider_key = ?")) {
                statement.setString(1, key.stableValue());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(read(rows)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public List<ProviderCircuitSnapshot> loadAll() {
        return SqliteTransaction.execute(database, connection -> {
            List<ProviderCircuitSnapshot> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM provider_circuit_states ORDER BY provider_key")) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    @Override
    public void save(ProviderCircuitSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "provider circuit snapshot must not be null");
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO provider_circuit_states(
                        provider_key, provider_name, account_ref, model, state,
                        opened_at, retry_at, consecutive_failures, probes_in_flight,
                        last_failure_category, last_provider_request_id, last_reason_code,
                        updated_at, version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(provider_key) DO UPDATE SET
                        provider_name = excluded.provider_name,
                        account_ref = excluded.account_ref,
                        model = excluded.model,
                        state = excluded.state,
                        opened_at = excluded.opened_at,
                        retry_at = excluded.retry_at,
                        consecutive_failures = excluded.consecutive_failures,
                        probes_in_flight = excluded.probes_in_flight,
                        last_failure_category = excluded.last_failure_category,
                        last_provider_request_id = excluded.last_provider_request_id,
                        last_reason_code = excluded.last_reason_code,
                        updated_at = excluded.updated_at,
                        version = excluded.version
                    """)) {
                statement.setString(1, snapshot.key().stableValue());
                statement.setString(2, snapshot.key().provider());
                statement.setString(3, snapshot.key().accountRef());
                statement.setString(4, snapshot.key().model());
                statement.setString(5, snapshot.state().name());
                nullable(statement, 6, snapshot.openedAt());
                nullable(statement, 7, snapshot.retryAt());
                statement.setInt(8, snapshot.consecutiveFailures());
                statement.setInt(9, snapshot.probesInFlight());
                nullable(statement, 10, snapshot.lastFailureCategory() == null
                        ? null : snapshot.lastFailureCategory().name());
                nullable(statement, 11, snapshot.lastProviderRequestId());
                nullable(statement, 12, snapshot.lastReasonCode());
                statement.setLong(13, snapshot.updatedAt().toEpochMilli());
                statement.setLong(14, snapshot.version());
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public void clear() {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM provider_circuit_states")) {
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static ProviderCircuitSnapshot read(ResultSet rows) throws Exception {
        String category = rows.getString("last_failure_category");
        return new ProviderCircuitSnapshot(
                new ProviderCircuitKey(rows.getString("provider_name"),
                        rows.getString("account_ref"), rows.getString("model")),
                ProviderCircuitState.valueOf(rows.getString("state")),
                nullableInstant(rows, "opened_at"), nullableInstant(rows, "retry_at"),
                rows.getInt("consecutive_failures"), rows.getInt("probes_in_flight"),
                category == null ? null : ProviderFailureCategory.valueOf(category),
                rows.getString("last_provider_request_id"), rows.getString("last_reason_code"),
                Instant.ofEpochMilli(rows.getLong("updated_at")), rows.getLong("version"));
    }

    private static Instant nullableInstant(ResultSet rows, String column) throws Exception {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static void nullable(PreparedStatement statement, int index, Instant value)
            throws Exception {
        if (value == null) statement.setNull(index, Types.INTEGER);
        else statement.setLong(index, value.toEpochMilli());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws Exception {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static final String COLUMNS = "provider_key, provider_name, account_ref, model, state, "
            + "opened_at, retry_at, consecutive_failures, probes_in_flight, "
            + "last_failure_category, last_provider_request_id, last_reason_code, "
            + "updated_at, version";
}
