package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Persistence boundary for ResourceSpace, PolicySet, Binding and Lease. */
public final class ResourceSpaceRepository {

    private final SqliteConnectionFactory database;

    public ResourceSpaceRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public VersionedResourceSpace insertResourceSpace(ResourceSpace value, long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                    """)) {
                statement.setString(1, value.resourceSpaceId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.connectorType());
                statement.setString(4, value.rootLocator());
                statement.setInt(5, value.readOnly() ? 1 : 0);
                statement.setInt(6, value.writeAllowed() ? 1 : 0);
                statement.setString(7, stringsJson(value.prohibitedRanges()));
                if (value.secretRef() == null) statement.setNull(8, java.sql.Types.VARCHAR);
                else statement.setString(8, value.secretRef().key());
                statement.setString(9, value.retentionPolicy());
                statement.setLong(10, now);
                statement.setLong(11, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new ResourceRepositoryException("RESOURCE_SPACE_CREATE_FAILED",
                        "resource space write was rejected");
            }
            return findResourceRequired(connection, value.resourceSpaceId());
        });
    }

    public VersionedPolicySet insertPolicySet(PolicySet value, long now) {
        return SqliteTransaction.execute(database, connection -> insertPolicySet(connection, value, now));
    }

    /** Inserts a P1 projection on a caller-owned transaction. */
    VersionedPolicySet insertPolicySet(Connection connection, PolicySet value, long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES (?, ?, ?, ?, ?, 'DENY', ?)
                """)) {
            statement.setString(1, value.policySet().policySetId().value());
            statement.setString(2, value.organizationId().value());
            statement.setLong(3, value.policySet().version());
            statement.setString(4, stringsJson(value.allowedOperations()));
            statement.setString(5, idsJson(value.resourceSpaceIds()));
            statement.setLong(6, now);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new ResourceRepositoryException("POLICY_SET_CREATE_FAILED",
                    "policy set write was rejected", failure);
        }
        return findPolicyRequired(connection, value.policySet());
    }

    public PolicyBinding insertBinding(PolicyBinding value, long now) {
        return SqliteTransaction.execute(database, connection -> {
            return insertBinding(connection, value, now);
        });
    }

    /** Inserts a P1 binding projection on a caller-owned transaction. */
    PolicyBinding insertBinding(Connection connection, PolicyBinding value, long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO policy_bindings(binding_id, organization_id, policy_set_id,
                                            policy_version, agent_profile_id, mission_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, value.bindingId().value());
            statement.setString(2, value.organizationId().value());
            statement.setString(3, value.policySet().policySetId().value());
            statement.setLong(4, value.policySet().version());
            nullable(statement, 5, value.agentProfileId());
            nullable(statement, 6, value.missionId());
            statement.setLong(7, now);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new ResourceRepositoryException("POLICY_BINDING_CREATE_FAILED",
                    "policy binding write was rejected", failure);
        }
        return findBindingRequired(connection, value.bindingId());
    }

    public PolicyLease insertLease(PolicyLease value) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO policy_leases(lease_id, organization_id, run_id, resource_space_id,
                                              policy_set_id, policy_version, allowed_operations_json,
                                              issued_at, expires_at, decision)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.leaseId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.runId().value());
                statement.setString(4, value.resourceSpace().resourceSpaceId().value());
                statement.setString(5, value.policySet().policySetId().value());
                statement.setLong(6, value.policySet().version());
                statement.setString(7, stringsJson(value.allowedOperations()));
                statement.setLong(8, value.issuedAt().toEpochMilli());
                statement.setLong(9, value.expiresAt().toEpochMilli());
                statement.setString(10, value.decision().name());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new ResourceRepositoryException("POLICY_LEASE_CREATE_FAILED",
                        "policy lease write was rejected");
            }
            return value;
        });
    }

    public Optional<VersionedResourceSpace> findResourceSpace(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findResource(connection, id)));
    }

    public List<VersionedResourceSpace> findResourceSpaces(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedResourceSpace> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT resource_space_id FROM resource_spaces
                     WHERE organization_id = ? ORDER BY resource_space_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedResourceSpace value = findResource(connection,
                                new StableId(rows.getString("resource_space_id")));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<VersionedPolicySet> findPolicySet(PolicySetRef ref) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findPolicy(connection, ref)));
    }

    public List<VersionedPolicySet> findPolicySets(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedPolicySet> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT policy_set_id, policy_version FROM policy_sets
                     WHERE organization_id = ?
                     ORDER BY policy_set_id ASC, policy_version DESC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedPolicySet value = findPolicy(connection,
                                new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                        rows.getLong("policy_version")));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<PolicyBinding> findBinding(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findBindingInternal(connection, id)));
    }

    static PolicyBinding findBinding(Connection connection, StableId id) throws SQLException {
        return findBindingInternal(connection, id);
    }

    public Optional<PolicyLease> findLease(StableId id) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findLeaseInternal(connection, id)));
    }

    private static VersionedResourceSpace findResourceRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedResourceSpace value = findResource(connection, id);
        if (value == null) throw new ResourceRepositoryException("RESOURCE_SPACE_NOT_FOUND",
                "resource space is not found");
        return value;
    }

    private static VersionedPolicySet findPolicyRequired(Connection connection, PolicySetRef ref)
            throws SQLException {
        VersionedPolicySet value = findPolicy(connection, ref);
        if (value == null) throw new ResourceRepositoryException("POLICY_SET_NOT_FOUND",
                "policy set is not found");
        return value;
    }

    private static PolicyBinding findBindingRequired(Connection connection, StableId id)
            throws SQLException {
        PolicyBinding value = findBindingInternal(connection, id);
        if (value == null) throw new ResourceRepositoryException("POLICY_BINDING_NOT_FOUND",
                "policy binding is not found");
        return value;
    }

    static VersionedResourceSpace findResource(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT resource_space_id, organization_id, connector_type, root_locator,
                       read_only, write_allowed, prohibited_ranges_json, secret_ref,
                       retention_policy, version
                  FROM resource_spaces WHERE resource_space_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String secret = rows.getString("secret_ref");
                return new VersionedResourceSpace(new ResourceSpace(
                        new StableId(rows.getString("resource_space_id")),
                        new StableId(rows.getString("organization_id")), rows.getString("connector_type"),
                        rows.getString("root_locator"), rows.getInt("read_only") == 1,
                        rows.getInt("write_allowed") == 1,
                        parseStrings(rows.getString("prohibited_ranges_json")),
                        secret == null ? null : new SecretRef(secret),
                        rows.getString("retention_policy")), rows.getLong("version"));
            }
        }
    }

    static VersionedPolicySet findPolicy(Connection connection, PolicySetRef ref)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT policy_set_id, organization_id, policy_version,
                       allowed_operations_json, resource_space_ids_json
                  FROM policy_sets WHERE policy_set_id = ? AND policy_version = ?
                """)) {
            statement.setString(1, ref.policySetId().value());
            statement.setLong(2, ref.version());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new VersionedPolicySet(new PolicySet(
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        new StableId(rows.getString("organization_id")),
                        Set.copyOf(parseStrings(rows.getString("allowed_operations_json"))),
                        parseIds(rows.getString("resource_space_ids_json"))),
                        rows.getLong("policy_version"));
            }
        }
    }

    private static PolicyBinding findBindingInternal(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT binding_id, organization_id, policy_set_id, policy_version,
                       agent_profile_id, mission_id
                  FROM policy_bindings WHERE binding_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String profile = rows.getString("agent_profile_id");
                String mission = rows.getString("mission_id");
                return new PolicyBinding(new StableId(rows.getString("binding_id")),
                        new StableId(rows.getString("organization_id")),
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        profile == null ? null : new StableId(profile),
                        mission == null ? null : new StableId(mission));
            }
        }
    }

    private static PolicyLease findLeaseInternal(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT lease_id, organization_id, run_id, resource_space_id,
                       policy_set_id, policy_version, allowed_operations_json,
                       issued_at, expires_at, decision
                  FROM policy_leases WHERE lease_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new PolicyLease(new StableId(rows.getString("lease_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        new ResourceSpaceRef(new StableId(rows.getString("resource_space_id"))),
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        Set.copyOf(parseStrings(rows.getString("allowed_operations_json"))),
                        Instant.ofEpochMilli(rows.getLong("issued_at")),
                        Instant.ofEpochMilli(rows.getLong("expires_at")),
                        PolicyDecision.valueOf(rows.getString("decision")));
            }
        }
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static String stringsJson(Iterable<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array.toString();
    }

    private static String idsJson(Set<StableId> values) {
        JsonArray array = new JsonArray();
        values.stream().map(StableId::value).sorted().forEach(array::add);
        return array.toString();
    }

    private static List<String> parseStrings(String json) {
        List<String> result = new ArrayList<>();
        if (json == null || json.isBlank()) return result;
        for (JsonElementWrapper element : JsonElementWrapper.values(json)) result.add(element.value());
        return List.copyOf(result);
    }

    private static Set<StableId> parseIds(String json) {
        Set<StableId> result = new LinkedHashSet<>();
        for (String value : parseStrings(json)) result.add(new StableId(value));
        return Set.copyOf(result);
    }

    public record VersionedResourceSpace(ResourceSpace value, long version) {
        public VersionedResourceSpace {
            value = Objects.requireNonNull(value);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record VersionedPolicySet(PolicySet value, long version) {
        public VersionedPolicySet {
            value = Objects.requireNonNull(value);
            if (version < 1) throw new IllegalArgumentException("policy version must be positive");
        }
    }

    private record JsonElementWrapper(String value) {
        private static List<JsonElementWrapper> values(String json) {
            List<JsonElementWrapper> result = new ArrayList<>();
            for (var element : JsonParser.parseString(json).getAsJsonArray()) {
                result.add(new JsonElementWrapper(element.getAsString()));
            }
            return result;
        }
    }

    public static final class ResourceRepositoryException extends IllegalStateException {
        private final String code;

        public ResourceRepositoryException(String code, String message) {
            super(message);
            this.code = code;
        }

        public ResourceRepositoryException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
