package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;

/** SQLite repository for explicit, read-only checkpoint continuation gates. */
public final class RunResumeAuthorizationRepository {

    private final SqliteConnectionFactory database;

    public RunResumeAuthorizationRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeAuthorization> find(StableId organizationId, StableId runId,
                                                   StableId authorizationId) {
        Objects.requireNonNull(organizationId, "resume authorization organization id must not be null");
        Objects.requireNonNull(runId, "resume authorization run id must not be null");
        Objects.requireNonNull(authorizationId, "resume authorization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND authorization_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, authorizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public Optional<RunResumeAuthorization> findByApproval(StableId organizationId,
                                                            StableId runId,
                                                            StableId approvalId) {
        Objects.requireNonNull(organizationId, "resume authorization organization id must not be null");
        Objects.requireNonNull(runId, "resume authorization run id must not be null");
        Objects.requireNonNull(approvalId, "resume authorization approval id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND approval_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, approvalId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Appends one authorization on a caller-owned Run control transaction. */
    static RunControlJournal.AppendResult insertOnConnection(Connection connection,
                                                               RunResumeAuthorization authorization,
                                                               long eventSequence)
            throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_EVENT_SEQUENCE_INVALID");
        }
        if (!authorization.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_CHECKSUM_MISMATCH");
        }
        RunResumeAuthorization existing = findById(connection, authorization.authorizationId());
        if (existing != null) {
            return existing.equals(authorization)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult("RESUME_AUTHORIZATION_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_authorizations(
                    authorization_id, organization_id, run_id, checkpoint_id, node_id,
                    agent_instance_id, action_id, action_digest, delegation_id,
                    policy_set_id, policy_version, capability, resource_space_id, approval_id,
                    replayability, authorized_by, issued_at, expires_at, event_sequence, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, authorization.authorizationId().value());
            statement.setString(2, authorization.organizationId().value());
            statement.setString(3, authorization.runId().value());
            statement.setString(4, authorization.checkpointId().value());
            statement.setString(5, authorization.nodeId().value());
            statement.setString(6, authorization.agentInstanceId().value());
            statement.setString(7, authorization.actionId().value());
            statement.setString(8, authorization.actionDigest());
            statement.setString(9, authorization.delegationId().value());
            statement.setString(10, authorization.policySet().policySetId().value());
            statement.setLong(11, authorization.policySet().version());
            statement.setString(12, authorization.capability());
            statement.setString(13, authorization.resourceSpace().resourceSpaceId().value());
            statement.setString(14, authorization.approvalId().value());
            statement.setString(15, authorization.replayability().name());
            statement.setString(16, authorization.authorizedBy());
            statement.setLong(17, authorization.issuedAt().toEpochMilli());
            statement.setLong(18, authorization.expiresAt().toEpochMilli());
            statement.setLong(19, eventSequence);
            statement.setString(20, authorization.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("RESUME_AUTHORIZATION_WRITE_REJECTED", failure);
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    private static RunResumeAuthorization findById(Connection connection, StableId authorizationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE authorization_id = ?")) {
            statement.setString(1, authorizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT authorization_id, organization_id, run_id, checkpoint_id, node_id,
                       agent_instance_id, action_id, action_digest, delegation_id,
                       policy_set_id, policy_version, capability, resource_space_id, approval_id,
                       replayability, authorized_by, issued_at, expires_at, event_sequence, checksum
                  FROM run_resume_authorizations
                """;
    }

    private static RunResumeAuthorization readVerified(ResultSet rows) throws SQLException {
        RunResumeAuthorization authorization = RunResumeAuthorization.issue(
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("checkpoint_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("action_id")),
                rows.getString("action_digest"),
                new StableId(rows.getString("delegation_id")),
                new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                        rows.getInt("policy_version")),
                rows.getString("capability"),
                new ResourceSpaceRef(new StableId(rows.getString("resource_space_id"))),
                new StableId(rows.getString("approval_id")),
                RunCheckpoint.Replayability.valueOf(rows.getString("replayability")),
                rows.getString("authorized_by"),
                java.time.Instant.ofEpochMilli(rows.getLong("issued_at")),
                java.time.Instant.ofEpochMilli(rows.getLong("expires_at")));
        if (!authorization.checksum().equals(rows.getString("checksum"))
                || !authorization.checksumMatches()) {
            throw new RepositoryException("RESUME_CHECKSUM_MISMATCH", null);
        }
        return authorization;
    }

    private static final class RepositoryException extends IllegalStateException {
        private final String code;

        private RepositoryException(String code, Throwable cause) {
            super(cause);
            this.code = Objects.requireNonNull(code);
        }
    }
}
