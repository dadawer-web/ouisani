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
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** SQLite repository for the P1-06 organization model. */
public final class OrganizationRepository {

    private final SqliteConnectionFactory database;

    public OrganizationRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public VersionedOrganization insertOrganization(Organization value, long now) {
        Objects.requireNonNull(value, "organization must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                               version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 0, ?, ?)
                    """)) {
                statement.setString(1, value.organizationId().value());
                statement.setString(2, value.name());
                statement.setString(3, value.status().name());
                setNullable(statement, 4, value.policySetId());
                statement.setLong(5, now);
                statement.setLong(6, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "organization_create_failed");
            }
            return findOrganizationRequired(connection, value.organizationId());
        });
    }

    public VersionedRole insertRole(RoleDefinition value, long now) {
        Objects.requireNonNull(value, "role must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 0, ?, ?)
                    """)) {
                statement.setString(1, value.roleId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.name());
                statement.setString(4, value.description());
                statement.setString(5, requirementsJson(value.capabilityRequirements()));
                statement.setLong(6, now);
                statement.setLong(7, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "role_create_failed");
            }
            return findRoleRequired(connection, value.roleId());
        });
    }

    public VersionedProfile insertProfile(AgentProfile value, long now) {
        Objects.requireNonNull(value, "agent profile must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                    """)) {
                bindProfile(statement, value);
                statement.setLong(8, now);
                statement.setLong(9, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "agent_profile_create_failed");
            }
            return findProfileRequired(connection, value.agentProfileId());
        });
    }

    public VersionedAssignment insertAssignment(ExecutorAssignment value, long now) {
        Objects.requireNonNull(value, "assignment must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO executor_assignments(assignment_id, organization_id,
                                                     agent_profile_id, executor_id, priority,
                                                     valid_from, valid_until, version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                    """)) {
                bindAssignment(statement, value);
                statement.setLong(8, now);
                statement.setLong(9, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "assignment_create_failed");
            }
            return findAssignmentRequired(connection, value.assignmentId());
        });
    }

    public VersionedOrganization updateOrganization(Organization value, long expectedVersion,
                                                     long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE organizations
                       SET name = ?, status = ?, policy_set_id = ?, version = version + 1,
                           updated_at = ?
                     WHERE organization_id = ? AND version = ?
                    """)) {
                statement.setString(1, value.name());
                statement.setString(2, value.status().name());
                setNullable(statement, 3, value.policySetId());
                statement.setLong(4, now);
                statement.setString(5, value.organizationId().value());
                statement.setLong(6, expectedVersion);
                requireUpdated(statement.executeUpdate(), connection,
                        "organization", value.organizationId());
            }
            return findOrganizationRequired(connection, value.organizationId());
        });
    }

    public VersionedRole updateRole(RoleDefinition value, long expectedVersion, long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE role_definitions
                       SET name = ?, description = ?, capability_requirements_json = ?,
                           version = version + 1, updated_at = ?
                     WHERE role_id = ? AND version = ?
                    """)) {
                statement.setString(1, value.name());
                statement.setString(2, value.description());
                statement.setString(3, requirementsJson(value.capabilityRequirements()));
                statement.setLong(4, now);
                statement.setString(5, value.roleId().value());
                statement.setLong(6, expectedVersion);
                requireUpdated(statement.executeUpdate(), connection, "role", value.roleId());
            }
            return findRoleRequired(connection, value.roleId());
        });
    }

    public VersionedProfile updateProfile(AgentProfile value, long expectedVersion, long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE agent_profiles
                       SET role_id = ?, display_name = ?, instructions = ?, memory_scope = ?,
                           active = ?, version = version + 1, updated_at = ?
                     WHERE agent_profile_id = ? AND version = ?
                    """)) {
                statement.setString(1, value.roleId().value());
                statement.setString(2, value.displayName());
                statement.setString(3, value.instructions());
                statement.setString(4, value.memoryScope());
                statement.setInt(5, value.active() ? 1 : 0);
                statement.setLong(6, now);
                statement.setString(7, value.agentProfileId().value());
                statement.setLong(8, expectedVersion);
                requireUpdated(statement.executeUpdate(), connection,
                        "agent_profile", value.agentProfileId());
            }
            return findProfileRequired(connection, value.agentProfileId());
        });
    }

    public VersionedAssignment updateAssignment(ExecutorAssignment value, long expectedVersion,
                                                long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE executor_assignments
                       SET priority = ?, valid_from = ?, valid_until = ?, version = version + 1,
                           updated_at = ?
                     WHERE assignment_id = ? AND version = ?
                    """)) {
                statement.setInt(1, value.priority());
                statement.setLong(2, value.validFrom().toEpochMilli());
                if (value.validUntil() == null) statement.setNull(3, java.sql.Types.INTEGER);
                else statement.setLong(3, value.validUntil().toEpochMilli());
                statement.setLong(4, now);
                statement.setString(5, value.assignmentId().value());
                statement.setLong(6, expectedVersion);
                requireUpdated(statement.executeUpdate(), connection,
                        "assignment", value.assignmentId());
            }
            return findAssignmentRequired(connection, value.assignmentId());
        });
    }

    public Optional<VersionedOrganization> findOrganization(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findOrganization(connection, id)));
    }

    public List<VersionedOrganization> findOrganizations() {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedOrganization> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT organization_id FROM organizations ORDER BY organization_id ASC");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    VersionedOrganization value = findOrganization(connection,
                            new StableId(rows.getString("organization_id")));
                    if (value != null) result.add(value);
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<VersionedRole> findRole(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findRole(connection, id)));
    }

    public List<VersionedRole> findRoles(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedRole> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT role_id FROM role_definitions
                     WHERE organization_id = ? ORDER BY role_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedRole value = findRole(connection,
                                new StableId(rows.getString("role_id")));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<VersionedProfile> findProfile(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findProfile(connection, id)));
    }

    public List<VersionedProfile> findProfiles(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedProfile> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT agent_profile_id FROM agent_profiles
                     WHERE organization_id = ? ORDER BY agent_profile_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedProfile value = findProfile(connection,
                                new StableId(rows.getString("agent_profile_id")));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<VersionedAssignment> findAssignment(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findAssignment(connection, id)));
    }

    public List<VersionedAssignment> findAssignments(StableId organizationId,
                                                       StableId agentProfileId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedAssignment> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT assignment_id
                      FROM executor_assignments
                     WHERE organization_id = ? AND agent_profile_id = ?
                     ORDER BY priority ASC, assignment_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, agentProfileId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedAssignment assignment = findAssignment(connection,
                                new StableId(rows.getString("assignment_id")));
                        if (assignment != null) result.add(assignment);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public List<VersionedAssignment> findAssignments(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedAssignment> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT assignment_id FROM executor_assignments
                     WHERE organization_id = ? ORDER BY priority ASC, assignment_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedAssignment value = findAssignment(connection,
                                new StableId(rows.getString("assignment_id")));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }


    public ImpactCounts impact(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            if (findOrganization(connection, organizationId) == null) {
                throw new RepositoryException("ORGANIZATION_NOT_FOUND", "organization is not found");
            }
            return new ImpactCounts(organizationId,
                    count(connection, "role_definitions", "organization_id", organizationId),
                    count(connection, "agent_profiles", "organization_id", organizationId),
                    count(connection, "executor_assignments", "organization_id", organizationId),
                    true);
        });
    }

    public ProfileImpact impactProfile(StableId profileId) {
        return SqliteTransaction.execute(database, connection -> {
            if (!exists(connection, "agent_profile", profileId)) {
                throw new RepositoryException("AGENT_PROFILE_NOT_FOUND", "agent profile is not found");
            }
            return new ProfileImpact(profileId,
                    count(connection, "executor_assignments", "agent_profile_id", profileId), true);
        });
    }

    public AssignmentImpact impactAssignment(StableId assignmentId) {
        return SqliteTransaction.execute(database, connection -> {
            if (!exists(connection, "assignment", assignmentId)) {
                throw new RepositoryException("ASSIGNMENT_NOT_FOUND", "assignment is not found");
            }
            return new AssignmentImpact(assignmentId, true);
        });
    }

    private static int count(Connection connection, String table, String column, StableId value)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?")) {
            statement.setString(1, value.value());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private static void bindProfile(PreparedStatement statement, AgentProfile value)
            throws SQLException {
        statement.setString(1, value.agentProfileId().value());
        statement.setString(2, value.organizationId().value());
        statement.setString(3, value.roleId().value());
        statement.setString(4, value.displayName());
        statement.setString(5, value.instructions());
        statement.setString(6, value.memoryScope());
        statement.setInt(7, value.active() ? 1 : 0);
    }

    private static void bindAssignment(PreparedStatement statement, ExecutorAssignment value)
            throws SQLException {
        statement.setString(1, value.assignmentId().value());
        statement.setString(2, value.organizationId().value());
        statement.setString(3, value.agentProfileId().value());
        statement.setString(4, value.executorId().value());
        statement.setInt(5, value.priority());
        statement.setLong(6, value.validFrom().toEpochMilli());
        if (value.validUntil() == null) statement.setNull(7, java.sql.Types.INTEGER);
        else statement.setLong(7, value.validUntil().toEpochMilli());
    }

    private static void setNullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void requireUpdated(int updated, Connection connection, String type, StableId id)
            throws SQLException {
        if (updated == 1) return;
        if (!exists(connection, type, id)) {
            throw new RepositoryException(type.toUpperCase() + "_NOT_FOUND", type + " is not found");
        }
        throw new RepositoryException("VERSION_CONFLICT", type + " version is stale");
    }

    private static boolean exists(Connection connection, String type, StableId id) throws SQLException {
        String table = switch (type) {
            case "organization" -> "organizations";
            case "role" -> "role_definitions";
            case "agent_profile" -> "agent_profiles";
            case "assignment" -> "executor_assignments";
            default -> throw new IllegalArgumentException("unknown repository type");
        };
        String key = switch (type) {
            case "organization" -> "organization_id";
            case "role" -> "role_id";
            case "agent_profile" -> "agent_profile_id";
            case "assignment" -> "assignment_id";
            default -> throw new IllegalArgumentException("unknown repository type");
        };
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM " + table + " WHERE " + key + " = ?")) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static RepositoryException duplicateOrConstraint(SQLException failure, String fallback) {
        String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase();
        return new RepositoryException(message.contains("unique")
                ? "DUPLICATE_ID" : fallback, "organization model write was rejected");
    }

    private static VersionedOrganization findOrganizationRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedOrganization value = findOrganization(connection, id);
        if (value == null) throw new RepositoryException("ORGANIZATION_NOT_FOUND", "organization is not found");
        return value;
    }

    private static VersionedRole findRoleRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedRole value = findRole(connection, id);
        if (value == null) throw new RepositoryException("ROLE_NOT_FOUND", "role is not found");
        return value;
    }

    private static VersionedProfile findProfileRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedProfile value = findProfile(connection, id);
        if (value == null) throw new RepositoryException("AGENT_PROFILE_NOT_FOUND", "agent profile is not found");
        return value;
    }

    private static VersionedAssignment findAssignmentRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedAssignment value = findAssignment(connection, id);
        if (value == null) throw new RepositoryException("ASSIGNMENT_NOT_FOUND", "assignment is not found");
        return value;
    }

    private static VersionedOrganization findOrganization(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, name, status, policy_set_id, version
                  FROM organizations WHERE organization_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String policy = rows.getString("policy_set_id");
                return new VersionedOrganization(new Organization(new StableId(rows.getString("organization_id")),
                        rows.getString("name"), OrganizationStatus.fromValue(rows.getString("status")),
                        policy == null ? null : new StableId(policy)), rows.getLong("version"));
            }
        }
    }

    private static VersionedRole findRole(Connection connection, StableId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT role_id, organization_id, name, description,
                       capability_requirements_json, version
                  FROM role_definitions WHERE role_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new VersionedRole(new RoleDefinition(new StableId(rows.getString("role_id")),
                        new StableId(rows.getString("organization_id")), rows.getString("name"),
                        rows.getString("description"), parseRequirements(
                                rows.getString("capability_requirements_json"))), rows.getLong("version"));
            }
        }
    }

    private static VersionedProfile findProfile(Connection connection, StableId id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT agent_profile_id, organization_id, role_id, display_name, instructions,
                       memory_scope, active, version
                  FROM agent_profiles WHERE agent_profile_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new VersionedProfile(new AgentProfile(new StableId(rows.getString("agent_profile_id")),
                        new StableId(rows.getString("organization_id")), new StableId(rows.getString("role_id")),
                        rows.getString("display_name"), rows.getString("instructions"),
                        rows.getString("memory_scope"), rows.getInt("active") == 1), rows.getLong("version"));
            }
        }
    }

    private static VersionedAssignment findAssignment(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT assignment_id, organization_id, agent_profile_id, executor_id, priority,
                       valid_from, valid_until, version
                  FROM executor_assignments WHERE assignment_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                long validUntil = rows.getLong("valid_until");
                boolean hasValidUntil = !rows.wasNull();
                return new VersionedAssignment(new ExecutorAssignment(
                        new StableId(rows.getString("assignment_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("agent_profile_id")),
                        new StableId(rows.getString("executor_id")), rows.getInt("priority"),
                        Instant.ofEpochMilli(rows.getLong("valid_from")),
                        hasValidUntil ? Instant.ofEpochMilli(validUntil) : null), rows.getLong("version"));
            }
        }
    }

    private static String requirementsJson(List<CapabilityRequirement> values) {
        JsonArray array = new JsonArray();
        for (CapabilityRequirement value : values) {
            JsonObject object = new JsonObject();
            object.addProperty("capabilityId", value.capabilityId().value());
            object.addProperty("schemaMajor", value.schemaVersion().major());
            object.addProperty("schemaMinor", value.schemaVersion().minor());
            object.addProperty("minimumGovernance", value.minimumGovernance().name());
            JsonArray operations = new JsonArray();
            value.requiredOperations().forEach(operations::add);
            object.add("requiredOperations", operations);
            array.add(object);
        }
        return array.toString();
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
                            object.get("schemaMinor").getAsInt()),
                    Set.copyOf(operations), GovernanceLevel.fromValue(
                            object.get("minimumGovernance").getAsString())));
        }
        return List.copyOf(result);
    }

    public record VersionedOrganization(Organization value, long version) {
        public VersionedOrganization {
            value = Objects.requireNonNull(value, "organization value must not be null");
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record VersionedRole(RoleDefinition value, long version) {
        public VersionedRole {
            value = Objects.requireNonNull(value, "role value must not be null");
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record VersionedProfile(AgentProfile value, long version) {
        public VersionedProfile {
            value = Objects.requireNonNull(value, "profile value must not be null");
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record VersionedAssignment(ExecutorAssignment value, long version) {
        public VersionedAssignment {
            value = Objects.requireNonNull(value, "assignment value must not be null");
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record ImpactCounts(StableId organizationId, int roleCount, int profileCount,
                               int assignmentCount, boolean evidenceReferencesPreserved) {
        public ImpactCounts {
            organizationId = Objects.requireNonNull(organizationId);
            if (roleCount < 0 || profileCount < 0 || assignmentCount < 0) {
                throw new IllegalArgumentException("impact counts must not be negative");
            }
        }
    }

    public record ProfileImpact(StableId profileId, int assignmentCount,
                                boolean evidenceReferencesPreserved) {
        public ProfileImpact {
            profileId = Objects.requireNonNull(profileId);
            if (assignmentCount < 0) throw new IllegalArgumentException("assignment count must not be negative");
        }
    }

    public record AssignmentImpact(StableId assignmentId, boolean evidenceReferencesPreserved) {
        public AssignmentImpact {
            assignmentId = Objects.requireNonNull(assignmentId);
        }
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
