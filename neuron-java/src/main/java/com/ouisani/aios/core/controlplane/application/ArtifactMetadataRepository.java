package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite repository for metadata only; artifact bytes never cross this boundary. */
public final class ArtifactMetadataRepository {

    private final SqliteConnectionFactory database;

    public ArtifactMetadataRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public ArtifactRecord insert(ArtifactMetadata metadata, EvidenceStatus status,
                                 String verificationCode) {
        Objects.requireNonNull(metadata, "artifact metadata must not be null");
        Objects.requireNonNull(status, "artifact status must not be null");
        String code = requiredCode(verificationCode);
        return SqliteTransaction.execute(database, connection -> {
            validateRunScope(connection, metadata.organizationId(), metadata.runId());
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO artifact_metadata(
                        artifact_id, organization_id, run_id, producer_agent_id,
                        producer_executor_id, media_type, schema_version, location_ref,
                        content_digest, size_bytes, created_at, verification_status,
                        verification_code, input_refs_json, resource_space_id,
                        retention_policy)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, metadata.artifactId().value());
                statement.setString(2, metadata.organizationId().value());
                statement.setString(3, metadata.runId().value());
                nullable(statement, 4, metadata.producerAgentId());
                nullable(statement, 5, metadata.producerExecutorId());
                statement.setString(6, metadata.mediaType());
                statement.setString(7, metadata.schemaVersion().toString());
                statement.setString(8, metadata.locationRef());
                statement.setString(9, metadata.contentDigest());
                statement.setLong(10, metadata.size());
                statement.setLong(11, metadata.createdAt().toEpochMilli());
                statement.setString(12, status.name());
                statement.setString(13, code);
                statement.setString(14, refsJson(metadata.inputRefs()));
                nullable(statement, 15, metadata.resourceSpaceId());
                statement.setString(16, metadata.retentionPolicy());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("ARTIFACT_CONFLICT",
                        "artifact metadata write was rejected");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO artifact_lineage(artifact_id, input_ref_id, position)
                    VALUES (?, ?, ?)
                    """)) {
                int position = 0;
                for (StableId input : metadata.inputRefs()) {
                    statement.setString(1, metadata.artifactId().value());
                    statement.setString(2, input.value());
                    statement.setInt(3, position++);
                    statement.addBatch();
                }
                statement.executeBatch();
            } catch (SQLException failure) {
                throw new RepositoryException("ARTIFACT_LINEAGE_WRITE_FAILED",
                        "artifact lineage write was rejected");
            }
            return new ArtifactRecord(metadata, status, code);
        });
    }

    public Optional<ArtifactRecord> find(StableId organizationId, StableId artifactId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(artifactId, "artifact id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, organizationId, artifactId)));
    }

    /** Used only by the application boundary to turn a cross-organization read into a denial. */
    public Optional<ArtifactRecord> findAny(StableId artifactId) {
        Objects.requireNonNull(artifactId, "artifact id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findAny(connection, artifactId)));
    }

    public List<ArtifactRecord> findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<ArtifactRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT artifact_id, organization_id, run_id, producer_agent_id,
                           producer_executor_id, media_type, schema_version, location_ref,
                           content_digest, size_bytes, created_at, verification_status,
                           verification_code, input_refs_json, resource_space_id,
                           retention_policy
                      FROM artifact_metadata
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at ASC, artifact_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(record(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public List<StableId> lineageRefs(StableId organizationId, StableId artifactId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(artifactId, "artifact id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            ArtifactRecord root = find(connection, organizationId, artifactId);
            if (root == null) throw new RepositoryException("ARTIFACT_NOT_FOUND",
                    "artifact metadata is not found");
            List<StableId> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT input_ref_id FROM artifact_lineage
                     WHERE artifact_id = ? ORDER BY position
                    """)) {
                statement.setString(1, artifactId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(new StableId(rows.getString(1)));
                }
            }
            return List.copyOf(result);
        });
    }

    public boolean artifactExistsInRun(Connection connection, StableId organizationId,
                                       StableId runId, StableId artifactId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM artifact_metadata
                 WHERE artifact_id = ? AND organization_id = ? AND run_id = ?
                """)) {
            statement.setString(1, artifactId.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static ArtifactRecord find(Connection connection, StableId organizationId,
                                       StableId artifactId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT artifact_id, organization_id, run_id, producer_agent_id,
                       producer_executor_id, media_type, schema_version, location_ref,
                       content_digest, size_bytes, created_at, verification_status,
                       verification_code, input_refs_json, resource_space_id,
                       retention_policy
                  FROM artifact_metadata
                 WHERE artifact_id = ? AND organization_id = ?
                """)) {
            statement.setString(1, artifactId.value());
            statement.setString(2, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? record(rows) : null;
            }
        }
    }

    private static ArtifactRecord findAny(Connection connection, StableId artifactId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT artifact_id, organization_id, run_id, producer_agent_id,
                   producer_executor_id, media_type, schema_version, location_ref,
                   content_digest, size_bytes, created_at, verification_status,
                   verification_code, input_refs_json, resource_space_id,
                   retention_policy
                  FROM artifact_metadata WHERE artifact_id = ?
                """)) {
            statement.setString(1, artifactId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? record(rows) : null;
            }
        }
    }

    private static ArtifactRecord record(ResultSet rows) throws SQLException {
        return new ArtifactRecord(new ArtifactMetadata(
                new StableId(rows.getString("artifact_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                nullableId(rows.getString("producer_agent_id")),
                nullableId(rows.getString("producer_executor_id")),
                rows.getString("media_type"), SchemaVersion.parse(rows.getString("schema_version")),
                rows.getString("location_ref"), rows.getString("content_digest"),
                rows.getLong("size_bytes"), Instant.ofEpochMilli(rows.getLong("created_at")),
                parseRefs(rows.getString("input_refs_json")),
                nullableId(rows.getString("resource_space_id")),
                rows.getString("retention_policy")),
                EvidenceStatus.valueOf(rows.getString("verification_status")),
                rows.getString("verification_code"));
    }

    private static void validateRunScope(Connection connection, StableId organizationId,
                                         StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT organization_id FROM control_plane_runs WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new RepositoryException("RUN_NOT_FOUND",
                        "run is not found");
                if (!organizationId.value().equals(rows.getString(1))) {
                    throw new RepositoryException("ORGANIZATION_SCOPE_DENIED",
                            "organization and run scope do not match");
                }
            }
        }
    }

    private static String refsJson(List<StableId> refs) {
        JsonArray array = new JsonArray();
        refs.forEach(ref -> array.add(ref.value()));
        return array.toString();
    }

    private static List<StableId> parseRefs(String json) {
        if (json == null || json.isBlank()) return List.of();
        List<StableId> result = new ArrayList<>();
        for (var element : JsonParser.parseString(json).getAsJsonArray()) {
            result.add(new StableId(element.getAsString()));
        }
        return List.copyOf(result);
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static String requiredCode(String value) {
        String result = Objects.requireNonNull(value, "verification code must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException("verification code must not be blank or padded");
        }
        return result;
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code);
        }

        public String code() {
            return code;
        }
    }
}
