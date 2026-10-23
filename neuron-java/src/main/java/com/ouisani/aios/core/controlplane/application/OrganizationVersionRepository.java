package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersionStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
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
import java.util.Set;

/** SQLite repository for immutable Organization configuration snapshots. */
public final class OrganizationVersionRepository {

    private final SqliteConnectionFactory database;

    public OrganizationVersionRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        migrateLegacyOrganizations();
    }

    /**
     * Imports the existing P1 normalized organization rows exactly once after
     * v11 is installed.  The import is deliberately owned by this repository:
     * startup does not depend on a user opening a Mission or version screen.
     */
    public int migrateLegacyOrganizations() {
        return SqliteTransaction.execute(database, connection -> {
            List<StableId> organizationIds = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT organization_id FROM organizations ORDER BY organization_id ASC");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) organizationIds.add(new StableId(rows.getString(1)));
            }

            int migrated = 0;
            for (StableId organizationId : organizationIds) {
                if (hasAnyVersion(connection, organizationId)) continue;
                OrganizationVersion legacy = legacyVersion(connection, organizationId);
                insertVersion(connection, legacy);
                insertMigrationMarker(connection, legacy);
                bindUnversionedRuns(connection, legacy.organizationId(),
                        legacy.organizationVersionId());
                migrated++;
            }
            return migrated;
        });
    }

    public Optional<OrganizationVersion> find(StableId organizationVersionId) {
        Objects.requireNonNull(organizationVersionId);
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, organizationVersionId)));
    }

    public Optional<OrganizationVersion> findPublished(StableId organizationId) {
        Objects.requireNonNull(organizationId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT organization_version_id
                      FROM organization_versions
                     WHERE organization_id = ? AND status = 'PUBLISHED'
                     ORDER BY revision DESC
                     LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next()
                            ? Optional.ofNullable(find(connection,
                            new StableId(rows.getString(1))))
                            : Optional.empty();
                }
            }
        });
    }

    public Optional<OrganizationVersion> findDraft(StableId organizationId) {
        Objects.requireNonNull(organizationId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT organization_version_id
                      FROM organization_versions
                     WHERE organization_id = ? AND status = 'DRAFT'
                     ORDER BY revision DESC
                     LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next()
                            ? Optional.ofNullable(find(connection,
                            new StableId(rows.getString(1))))
                            : Optional.empty();
                }
            }
        });
    }

    public List<OrganizationVersion> findAll(StableId organizationId) {
        Objects.requireNonNull(organizationId);
        return SqliteTransaction.execute(database, connection -> {
            List<OrganizationVersion> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT organization_version_id
                      FROM organization_versions
                     WHERE organization_id = ?
                     ORDER BY revision ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        OrganizationVersion value = find(connection,
                                new StableId(rows.getString(1)));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public long latestRevision(StableId organizationId) {
        Objects.requireNonNull(organizationId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COALESCE(MAX(revision), 0) FROM organization_versions WHERE organization_id = ?")) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    public OrganizationVersion insertDraft(OrganizationVersion value) {
        Objects.requireNonNull(value);
        if (value.status() != OrganizationVersionStatus.DRAFT) {
            throw new RepositoryException("VERSION_STATUS_INVALID", "only a draft can be inserted");
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO organization_versions(
                        organization_version_id, organization_id, revision, status,
                        created_at, created_by, source_version_id, snapshot_json, version)
                    VALUES (?, ?, ?, 'DRAFT', ?, ?, ?, ?, 0)
                    """)) {
                bind(statement, value);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "ORGANIZATION_VERSION_CREATE_FAILED");
            }
            return findRequired(connection, value.organizationVersionId());
        });
    }

    /** Creates the first published snapshot while importing the P1 organization rows. */
    public OrganizationVersion insertLegacyPublished(OrganizationVersion value) {
        Objects.requireNonNull(value);
        if (value.status() != OrganizationVersionStatus.PUBLISHED) {
            throw new RepositoryException("VERSION_STATUS_INVALID",
                    "legacy organization import must create a published version");
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO organization_versions(
                        organization_version_id, organization_id, revision, status,
                        created_at, created_by, source_version_id, snapshot_json, version)
                    VALUES (?, ?, ?, 'PUBLISHED', ?, ?, ?, ?, 0)
                    """)) {
                bind(statement, value);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "ORGANIZATION_VERSION_CREATE_FAILED");
            }
            try (PreparedStatement marker = connection.prepareStatement("""
                    INSERT INTO organization_version_migration_markers(
                        organization_id, organization_version_id, migrated_at)
                    VALUES (?, ?, ?)
                    ON CONFLICT(organization_id) DO NOTHING
                    """)) {
                marker.setString(1, value.organizationId().value());
                marker.setString(2, value.organizationVersionId().value());
                marker.setLong(3, value.createdAt().toEpochMilli());
                marker.executeUpdate();
            }
            return findRequired(connection, value.organizationVersionId());
        });
    }

    public OrganizationVersion updateDraft(OrganizationVersion value, long expectedVersion) {
        Objects.requireNonNull(value);
        if (value.status() != OrganizationVersionStatus.DRAFT) {
            throw new RepositoryException("VERSION_NOT_EDITABLE", "published organization versions are immutable");
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE organization_versions
                       SET snapshot_json = ?, version = version + 1
                     WHERE organization_version_id = ? AND status = 'DRAFT' AND version = ?
                    """)) {
                statement.setString(1, snapshotJson(value));
                statement.setString(2, value.organizationVersionId().value());
                statement.setLong(3, expectedVersion);
                int updated = statement.executeUpdate();
                if (updated != 1) requireVersionConflict(connection,
                        value.organizationVersionId());
            } catch (SQLException failure) {
                throw new RepositoryException("ORGANIZATION_VERSION_UPDATE_FAILED",
                        "organization version update was rejected");
            }
            return findRequired(connection, value.organizationVersionId());
        });
    }

    /** Publishes a draft and retires the previous published snapshot atomically. */
    public OrganizationVersion publishDraft(StableId organizationVersionId,
                                            long expectedVersion) {
        Objects.requireNonNull(organizationVersionId);
        return SqliteTransaction.execute(database, connection -> {
            OrganizationVersion draft = findRequired(connection, organizationVersionId);
            if (draft.status() == OrganizationVersionStatus.PUBLISHED) return draft;
            if (draft.status() != OrganizationVersionStatus.DRAFT) {
                throw new RepositoryException("VERSION_NOT_EDITABLE",
                        "only a draft organization version can be published");
            }
            try (PreparedStatement retire = connection.prepareStatement("""
                    UPDATE organization_versions
                       SET status = 'RETIRED', version = version + 1
                     WHERE organization_id = ? AND status = 'PUBLISHED'
                    """)) {
                retire.setString(1, draft.organizationId().value());
                retire.executeUpdate();
            }
            try (PreparedStatement publish = connection.prepareStatement("""
                    UPDATE organization_versions
                       SET status = 'PUBLISHED', version = version + 1
                     WHERE organization_version_id = ? AND status = 'DRAFT' AND version = ?
                    """)) {
                publish.setString(1, organizationVersionId.value());
                publish.setLong(2, expectedVersion);
                if (publish.executeUpdate() != 1) {
                    throw new RepositoryException("VERSION_CONFLICT",
                            "organization version is stale");
                }
            }
            return findRequired(connection, organizationVersionId);
        });
    }

    /** Binds pre-P2-01 runs to the first published version without rewriting facts. */
    public int bindUnversionedRuns(StableId organizationId, StableId organizationVersionId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE control_plane_runs
                       SET organization_version_id = ?
                     WHERE organization_id = ? AND organization_version_id IS NULL
                    """)) {
                statement.setString(1, organizationVersionId.value());
                statement.setString(2, organizationId.value());
                return statement.executeUpdate();
            }
        });
    }

    public boolean hasRunReferences(StableId organizationVersionId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM control_plane_runs WHERE organization_version_id = ? LIMIT 1")) {
                statement.setString(1, organizationVersionId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    private static boolean hasAnyVersion(Connection connection, StableId organizationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM organization_versions WHERE organization_id = ? LIMIT 1")) {
            statement.setString(1, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static OrganizationVersion legacyVersion(Connection connection, StableId organizationId)
            throws SQLException {
        long createdAt;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT created_at FROM organizations WHERE organization_id = ?")) {
            statement.setString(1, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new RepositoryException("ORGANIZATION_NOT_FOUND",
                            "organization is not found during legacy version migration");
                }
                createdAt = rows.getLong(1);
            }
        }

        List<RoleDefinition> roles = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT role_id, organization_id, name, description,
                       capability_requirements_json
                  FROM role_definitions
                 WHERE organization_id = ? ORDER BY role_id ASC
                """)) {
            statement.setString(1, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    roles.add(new RoleDefinition(new StableId(rows.getString("role_id")),
                            new StableId(rows.getString("organization_id")),
                            rows.getString("name"), rows.getString("description"),
                            parseRequirements(rows.getString("capability_requirements_json"))));
                }
            }
        }

        List<AgentProfile> profiles = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT agent_profile_id, organization_id, role_id, display_name,
                       instructions, memory_scope, active
                  FROM agent_profiles
                 WHERE organization_id = ? ORDER BY agent_profile_id ASC
                """)) {
            statement.setString(1, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    profiles.add(new AgentProfile(new StableId(rows.getString("agent_profile_id")),
                            new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("role_id")), rows.getString("display_name"),
                            rows.getString("instructions"), rows.getString("memory_scope"),
                            rows.getInt("active") == 1));
                }
            }
        }

        List<ExecutorAssignment> assignments = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT assignment_id, organization_id, agent_profile_id, executor_id,
                       priority, valid_from, valid_until
                  FROM executor_assignments
                 WHERE organization_id = ? ORDER BY priority ASC, assignment_id ASC
                """)) {
            statement.setString(1, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    long validUntil = rows.getLong("valid_until");
                    assignments.add(new ExecutorAssignment(
                            new StableId(rows.getString("assignment_id")), organizationId,
                            new StableId(rows.getString("agent_profile_id")),
                            new StableId(rows.getString("executor_id")), rows.getInt("priority"),
                            Instant.ofEpochMilli(rows.getLong("valid_from")),
                            rows.wasNull() ? null : Instant.ofEpochMilli(validUntil)));
                }
            }
        }

        return new OrganizationVersion(
                new StableId("org-version-" + organizationId.value() + "-r1"), organizationId,
                1, OrganizationVersionStatus.PUBLISHED, Instant.ofEpochMilli(createdAt),
                "legacy-p1-migration", null, roles, profiles, assignments, 0);
    }

    private static void insertVersion(Connection connection, OrganizationVersion value)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO organization_versions(
                    organization_version_id, organization_id, revision, status,
                    created_at, created_by, source_version_id, snapshot_json, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)
                """)) {
            statement.setString(1, value.organizationVersionId().value());
            statement.setString(2, value.organizationId().value());
            statement.setLong(3, value.revision());
            statement.setString(4, value.status().name());
            statement.setLong(5, value.createdAt().toEpochMilli());
            statement.setString(6, value.createdBy());
            if (value.sourceVersionId() == null) statement.setNull(7, Types.VARCHAR);
            else statement.setString(7, value.sourceVersionId().value());
            statement.setString(8, snapshotJson(value));
            statement.executeUpdate();
        }
    }

    private static void insertMigrationMarker(Connection connection, OrganizationVersion value)
            throws SQLException {
        try (PreparedStatement marker = connection.prepareStatement("""
                INSERT INTO organization_version_migration_markers(
                    organization_id, organization_version_id, migrated_at)
                VALUES (?, ?, ?)
                ON CONFLICT(organization_id) DO NOTHING
                """)) {
            marker.setString(1, value.organizationId().value());
            marker.setString(2, value.organizationVersionId().value());
            marker.setLong(3, value.createdAt().toEpochMilli());
            marker.executeUpdate();
        }
    }

    private static void bindUnversionedRuns(Connection connection, StableId organizationId,
                                             StableId organizationVersionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE control_plane_runs
                   SET organization_version_id = ?
                 WHERE organization_id = ? AND organization_version_id IS NULL
                """)) {
            statement.setString(1, organizationVersionId.value());
            statement.setString(2, organizationId.value());
            statement.executeUpdate();
        }
    }

    private static OrganizationVersion find(Connection connection, StableId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_version_id, organization_id, revision, status,
                       created_at, created_by, source_version_id, snapshot_json, version
                  FROM organization_versions
                 WHERE organization_version_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return fromRow(rows);
            }
        }
    }

    private static OrganizationVersion findRequired(Connection connection, StableId id)
            throws SQLException {
        OrganizationVersion value = find(connection, id);
        if (value == null) throw new RepositoryException("ORGANIZATION_VERSION_NOT_FOUND",
                "organization version is not found");
        return value;
    }

    private static OrganizationVersion fromRow(ResultSet rows) throws SQLException {
        String source = rows.getString("source_version_id");
        return fromSnapshot(new StableId(rows.getString("organization_version_id")),
                new StableId(rows.getString("organization_id")), rows.getLong("revision"),
                OrganizationVersionStatus.valueOf(rows.getString("status")),
                Instant.ofEpochMilli(rows.getLong("created_at")), rows.getString("created_by"),
                source == null ? null : new StableId(source), rows.getString("snapshot_json"),
                rows.getLong("version"));
    }

    private static OrganizationVersion fromSnapshot(StableId versionId, StableId organizationId,
                                                    long revision, OrganizationVersionStatus status,
                                                    Instant createdAt, String createdBy,
                                                    StableId sourceVersionId, String json,
                                                    long version) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        List<RoleDefinition> roles = new ArrayList<>();
        for (var element : root.getAsJsonArray("roles")) roles.add(role(element.getAsJsonObject()));
        List<AgentProfile> profiles = new ArrayList<>();
        for (var element : root.getAsJsonArray("profiles")) profiles.add(profile(element.getAsJsonObject()));
        List<ExecutorAssignment> assignments = new ArrayList<>();
        for (var element : root.getAsJsonArray("assignments")) {
            assignments.add(assignment(element.getAsJsonObject()));
        }
        return new OrganizationVersion(versionId, organizationId, revision, status, createdAt,
                createdBy, sourceVersionId, roles, profiles, assignments, version);
    }

    private static void bind(PreparedStatement statement, OrganizationVersion value)
            throws SQLException {
        statement.setString(1, value.organizationVersionId().value());
        statement.setString(2, value.organizationId().value());
        statement.setLong(3, value.revision());
        statement.setLong(4, value.createdAt().toEpochMilli());
        statement.setString(5, value.createdBy());
        if (value.sourceVersionId() == null) statement.setNull(6, Types.VARCHAR);
        else statement.setString(6, value.sourceVersionId().value());
        statement.setString(7, snapshotJson(value));
    }

    private static String snapshotJson(OrganizationVersion value) {
        JsonObject root = new JsonObject();
        JsonArray roles = new JsonArray();
        value.roles().forEach(role -> roles.add(roleJson(role)));
        JsonArray profiles = new JsonArray();
        value.profiles().forEach(profile -> profiles.add(profileJson(profile)));
        JsonArray assignments = new JsonArray();
        value.assignments().forEach(assignment -> assignments.add(assignmentJson(assignment)));
        root.add("roles", roles);
        root.add("profiles", profiles);
        root.add("assignments", assignments);
        return root.toString();
    }

    private static JsonObject roleJson(RoleDefinition value) {
        JsonObject result = new JsonObject();
        result.addProperty("roleId", value.roleId().value());
        result.addProperty("organizationId", value.organizationId().value());
        result.addProperty("name", value.name());
        result.addProperty("description", value.description());
        JsonArray requirements = new JsonArray();
        value.capabilityRequirements().forEach(requirement -> {
            JsonObject item = new JsonObject();
            item.addProperty("capabilityId", requirement.capabilityId().value());
            item.addProperty("schemaMajor", requirement.schemaVersion().major());
            item.addProperty("schemaMinor", requirement.schemaVersion().minor());
            item.addProperty("minimumGovernance", requirement.minimumGovernance().name());
            JsonArray operations = new JsonArray();
            requirement.requiredOperations().stream().sorted().forEach(operations::add);
            item.add("requiredOperations", operations);
            requirements.add(item);
        });
        result.add("capabilityRequirements", requirements);
        return result;
    }

    private static JsonObject profileJson(AgentProfile value) {
        JsonObject result = new JsonObject();
        result.addProperty("agentProfileId", value.agentProfileId().value());
        result.addProperty("organizationId", value.organizationId().value());
        result.addProperty("roleId", value.roleId().value());
        result.addProperty("displayName", value.displayName());
        result.addProperty("instructions", value.instructions());
        result.addProperty("memoryScope", value.memoryScope());
        result.addProperty("active", value.active());
        return result;
    }

    private static JsonObject assignmentJson(ExecutorAssignment value) {
        JsonObject result = new JsonObject();
        result.addProperty("assignmentId", value.assignmentId().value());
        result.addProperty("organizationId", value.organizationId().value());
        result.addProperty("agentProfileId", value.agentProfileId().value());
        result.addProperty("executorId", value.executorId().value());
        result.addProperty("priority", value.priority());
        result.addProperty("validFrom", value.validFrom().toEpochMilli());
        if (value.validUntil() != null) result.addProperty("validUntil", value.validUntil().toEpochMilli());
        return result;
    }

    private static RoleDefinition role(JsonObject value) {
        List<CapabilityRequirement> requirements = new ArrayList<>();
        for (var element : value.getAsJsonArray("capabilityRequirements")) {
            JsonObject item = element.getAsJsonObject();
            List<String> operations = new ArrayList<>();
            for (var operation : item.getAsJsonArray("requiredOperations")) {
                operations.add(operation.getAsString());
            }
            requirements.add(new CapabilityRequirement(
                    new StableId(item.get("capabilityId").getAsString()),
                    new SchemaVersion(item.get("schemaMajor").getAsInt(),
                            item.get("schemaMinor").getAsInt()), Set.copyOf(operations),
                    GovernanceLevel.fromValue(item.get("minimumGovernance").getAsString())));
        }
        return new RoleDefinition(new StableId(value.get("roleId").getAsString()),
                new StableId(value.get("organizationId").getAsString()), value.get("name").getAsString(),
                value.get("description").getAsString(), requirements);
    }

    private static AgentProfile profile(JsonObject value) {
        return new AgentProfile(new StableId(value.get("agentProfileId").getAsString()),
                new StableId(value.get("organizationId").getAsString()),
                new StableId(value.get("roleId").getAsString()), value.get("displayName").getAsString(),
                value.get("instructions").getAsString(), value.get("memoryScope").getAsString(),
                value.get("active").getAsBoolean());
    }

    private static ExecutorAssignment assignment(JsonObject value) {
        Long validUntil = value.has("validUntil") ? value.get("validUntil").getAsLong() : null;
        return new ExecutorAssignment(new StableId(value.get("assignmentId").getAsString()),
                new StableId(value.get("organizationId").getAsString()),
                new StableId(value.get("agentProfileId").getAsString()),
                new StableId(value.get("executorId").getAsString()), value.get("priority").getAsInt(),
                Instant.ofEpochMilli(value.get("validFrom").getAsLong()),
                validUntil == null ? null : Instant.ofEpochMilli(validUntil));
    }

    private static List<CapabilityRequirement> parseRequirements(String json) {
        if (json == null || json.isBlank()) return List.of();
        List<CapabilityRequirement> result = new ArrayList<>();
        for (var element : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject object = element.getAsJsonObject();
            List<String> operations = new ArrayList<>();
            for (var operation : object.getAsJsonArray("requiredOperations")) {
                operations.add(operation.getAsString());
            }
            result.add(new CapabilityRequirement(new StableId(object.get("capabilityId").getAsString()),
                    new SchemaVersion(object.get("schemaMajor").getAsInt(),
                            object.get("schemaMinor").getAsInt()), Set.copyOf(operations),
                    GovernanceLevel.fromValue(object.get("minimumGovernance").getAsString())));
        }
        return List.copyOf(result);
    }

    private static void requireVersionConflict(Connection connection, StableId id)
            throws SQLException {
        if (find(connection, id) == null) {
            throw new RepositoryException("ORGANIZATION_VERSION_NOT_FOUND",
                    "organization version is not found");
        }
        throw new RepositoryException("VERSION_CONFLICT", "organization version is stale");
    }

    private static RepositoryException duplicateOrConstraint(SQLException failure, String fallback) {
        String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase();
        return new RepositoryException(message.contains("unique") ? "DUPLICATE_ID" : fallback,
                "organization version write was rejected");
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
