package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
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
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** SQLite source of truth for DelegationLease state and consumption. */
public final class DelegationLeaseRepository {

    private final SqliteConnectionFactory database;

    public DelegationLeaseRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /**
     * Restored ACTIVE leases are never implicitly reusable.  A new process
     * must issue a fresh lease; this operation is deliberately explicit and
     * only touches the delegation table.
     */
    public int invalidateActiveLeasesAtStartup() {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE delegation_leases
                       SET status = 'REVOKED',
                           reason = 'PROCESS_RESTART_REQUIRES_REISSUE',
                           version = version + 1
                     WHERE status = 'ACTIVE'
                    """)) {
                return statement.executeUpdate();
            }
        });
    }

    public void insert(DelegationLease lease) {
        Objects.requireNonNull(lease, "delegation lease must not be null");
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO delegation_leases(
                        delegation_id, organization_id, run_id, parent_delegation_id,
                        delegator_agent_instance_id, delegatee_agent_instance_id,
                        capability_set_json, resource_space_id, resource_grants_json,
                        max_actions, used_actions, issued_at, expires_at, status, reason, version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, lease.delegationId().value());
                statement.setString(2, lease.organizationId().value());
                statement.setString(3, lease.runId().value());
                if (lease.parentDelegationId() == null) {
                    statement.setNull(4, Types.VARCHAR);
                } else {
                    statement.setString(4, lease.parentDelegationId().value());
                }
                statement.setString(5, lease.delegatorAgentInstanceId().value());
                statement.setString(6, lease.delegateeAgentInstanceId().value());
                statement.setString(7, jsonSet(lease.capabilitySet()));
                statement.setString(8, lease.resourceScope().resourceSpace().resourceSpaceId().value());
                statement.setString(9, jsonSet(lease.resourceScope().grants()));
                statement.setLong(10, lease.budget().maxActions());
                statement.setLong(11, lease.budget().usedActions());
                statement.setLong(12, lease.issuedAt().toEpochMilli());
                statement.setLong(13, lease.expiresAt().toEpochMilli());
                statement.setString(14, lease.status().name());
                statement.setString(15, lease.reason());
                statement.setLong(16, lease.version());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw constraint(failure, "DELEGATION_LEASE_CREATE_FAILED");
            }
            return null;
        });
    }

    public Optional<DelegationLease> find(StableId delegationId) {
        Objects.requireNonNull(delegationId, "delegation id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, delegationId)));
    }

    /** Returns all delegation facts for one Organization/Run without expiring or consuming them. */
    public List<DelegationLease> findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<DelegationLease> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT delegation_id, organization_id, run_id, parent_delegation_id,
                           delegator_agent_instance_id, delegatee_agent_instance_id,
                           capability_set_json, resource_space_id, resource_grants_json,
                           max_actions, used_actions, issued_at, expires_at, status, reason, version
                      FROM delegation_leases
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY issued_at ASC, delegation_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Returns whether an AgentInstance is part of this exact Organization/Run. */
    public boolean agentInstanceBelongsTo(StableId organizationId, StableId runId,
                                          StableId agentInstanceId) {
        Objects.requireNonNull(organizationId);
        Objects.requireNonNull(runId);
        Objects.requireNonNull(agentInstanceId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1
                      FROM agent_instances ai
                      JOIN control_plane_runs r ON r.run_id = ai.run_id
                     WHERE ai.agent_instance_id = ?
                       AND ai.run_id = ?
                       AND r.organization_id = ?
                     LIMIT 1
                    """)) {
                statement.setString(1, agentInstanceId.value());
                statement.setString(2, runId.value());
                statement.setString(3, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    public boolean resourceSpaceBelongsTo(StableId organizationId, StableId resourceSpaceId) {
        Objects.requireNonNull(organizationId);
        Objects.requireNonNull(resourceSpaceId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1 FROM resource_spaces
                     WHERE resource_space_id = ? AND organization_id = ?
                     LIMIT 1
                    """)) {
                statement.setString(1, resourceSpaceId.value());
                statement.setString(2, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    public RevokeResult revoke(StableId delegationId, long expectedVersion, String reason) {
        Objects.requireNonNull(delegationId);
        String safeReason = requireReason(reason);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE delegation_leases
                       SET status = 'REVOKED', reason = ?, version = version + 1
                     WHERE delegation_id = ? AND version = ? AND status = 'ACTIVE'
                    """)) {
                statement.setString(1, safeReason);
                statement.setString(2, delegationId.value());
                statement.setLong(3, expectedVersion);
                if (statement.executeUpdate() != 1) {
                    if (find(connection, delegationId) == null) {
                        return new RevokeResult(false, "DELEGATION_NOT_FOUND");
                    }
                    return new RevokeResult(false, "DELEGATION_VERSION_OR_STATUS_CONFLICT");
                }
            }

            // Revocation is transitive in storage as well as in validation.
            try (PreparedStatement descendants = connection.prepareStatement("""
                    WITH RECURSIVE descendants(delegation_id) AS (
                        SELECT delegation_id FROM delegation_leases WHERE parent_delegation_id = ?
                        UNION ALL
                        SELECT child.delegation_id
                          FROM delegation_leases child
                          JOIN descendants parent ON child.parent_delegation_id = parent.delegation_id
                    )
                    UPDATE delegation_leases
                       SET status = 'REVOKED',
                           reason = 'PARENT_DELEGATION_REVOKED',
                           version = version + 1
                     WHERE delegation_id IN (SELECT delegation_id FROM descendants)
                       AND status = 'ACTIVE'
                    """)) {
                descendants.setString(1, delegationId.value());
                descendants.executeUpdate();
            }
            return new RevokeResult(true, "DELEGATION_REVOKED");
        });
    }

    /** Marks only leases whose own TTL elapsed; chain validation handles parent invalidity. */
    public int expireDue(Instant now) {
        Objects.requireNonNull(now);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE delegation_leases
                       SET status = 'EXPIRED', reason = 'DELEGATION_TTL_EXPIRED', version = version + 1
                     WHERE status = 'ACTIVE' AND expires_at <= ?
                    """)) {
                statement.setLong(1, now.toEpochMilli());
                return statement.executeUpdate();
            }
        });
    }

    /** Atomically consumes one action from every lease in a validated chain. */
    public ConsumeResult consumeChain(List<StableId> chainIds, Instant now) {
        Objects.requireNonNull(chainIds);
        Objects.requireNonNull(now);
        if (chainIds.isEmpty() || new HashSet<>(chainIds).size() != chainIds.size()) {
            return new ConsumeResult(false, "DELEGATION_CHAIN_INVALID");
        }
        return SqliteTransaction.execute(database, connection -> {
            List<DelegationLease> leases = new ArrayList<>();
            for (StableId id : chainIds) {
                DelegationLease lease = find(connection, id);
                if (lease == null) return new ConsumeResult(false, "DELEGATION_NOT_FOUND");
                if (!lease.isValidAt(now)) return new ConsumeResult(false, "DELEGATION_INACTIVE");
                if (!lease.budget().canConsume()) return new ConsumeResult(false, "DELEGATION_BUDGET_EXHAUSTED");
                leases.add(lease);
            }
            for (DelegationLease lease : leases) {
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE delegation_leases
                           SET used_actions = used_actions + 1, version = version + 1
                         WHERE delegation_id = ? AND version = ?
                           AND status = 'ACTIVE' AND expires_at > ?
                           AND used_actions < max_actions
                        """)) {
                    statement.setString(1, lease.delegationId().value());
                    statement.setLong(2, lease.version());
                    statement.setLong(3, now.toEpochMilli());
                    if (statement.executeUpdate() != 1) {
                        throw new RepositoryException("DELEGATION_CONSUME_CONFLICT",
                                "delegation lease changed while consuming an action");
                    }
                }
            }
            return new ConsumeResult(true, "DELEGATION_ACTION_CONSUMED");
        });
    }

    private static DelegationLease find(Connection connection, StableId delegationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT delegation_id, organization_id, run_id, parent_delegation_id,
                       delegator_agent_instance_id, delegatee_agent_instance_id,
                       capability_set_json, resource_space_id, resource_grants_json,
                       max_actions, used_actions, issued_at, expires_at, status, reason, version
                  FROM delegation_leases WHERE delegation_id = ?
                """)) {
            statement.setString(1, delegationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static DelegationLease read(ResultSet rows) throws SQLException {
        try {
            String parent = rows.getString("parent_delegation_id");
            return new DelegationLease(
                    new StableId(rows.getString("delegation_id")),
                    new StableId(rows.getString("organization_id")),
                    new StableId(rows.getString("run_id")),
                    parent == null ? null : new StableId(parent),
                    new StableId(rows.getString("delegator_agent_instance_id")),
                    new StableId(rows.getString("delegatee_agent_instance_id")),
                    parseSet(rows.getString("capability_set_json")),
                    new DelegationResourceScope(
                            new ResourceSpaceRef(new StableId(rows.getString("resource_space_id"))),
                            parseSet(rows.getString("resource_grants_json"))),
                    new DelegationBudget(rows.getLong("max_actions"), rows.getLong("used_actions")),
                    Instant.ofEpochMilli(rows.getLong("issued_at")),
                    Instant.ofEpochMilli(rows.getLong("expires_at")),
                    DelegationLeaseStatus.valueOf(rows.getString("status")),
                    rows.getString("reason"), rows.getLong("version"));
        } catch (RuntimeException failure) {
            throw new RepositoryException("DELEGATION_LEASE_CORRUPT", "delegation lease data is invalid", failure);
        }
    }

    private static String jsonSet(Set<String> values) {
        JsonArray array = new JsonArray();
        values.stream().sorted().forEach(array::add);
        return array.toString();
    }

    private static Set<String> parseSet(String json) {
        JsonArray array = JsonParser.parseString(json).getAsJsonArray();
        Set<String> values = new java.util.LinkedHashSet<>();
        for (JsonElement value : array) values.add(value.getAsString());
        return Set.copyOf(values);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 512) {
            throw new IllegalArgumentException("delegation reason must be 1..512 characters");
        }
        return reason.trim();
    }

    private static RepositoryException constraint(SQLException failure, String code) {
        return new RepositoryException(code, "delegation lease persistence was rejected", failure);
    }

    public record RevokeResult(boolean revoked, String reasonCode) {
    }

    public record ConsumeResult(boolean consumed, String reasonCode) {
    }

    public static final class RepositoryException extends IllegalStateException {
        public RepositoryException(String code, String message) {
            super(code + ": " + message);
        }

        public RepositoryException(String code, String message, Throwable cause) {
            super(code + ": " + message, cause);
        }
    }
}
