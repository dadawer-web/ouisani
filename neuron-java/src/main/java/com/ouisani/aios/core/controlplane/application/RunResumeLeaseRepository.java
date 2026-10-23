package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite source of truth for one-shot leases issued after Resume authorization. */
public final class RunResumeLeaseRepository {

    private final SqliteConnectionFactory database;

    public RunResumeLeaseRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeLease> find(StableId organizationId, StableId runId,
                                         StableId resumeLeaseId) {
        Objects.requireNonNull(organizationId, "resume lease organization id must not be null");
        Objects.requireNonNull(runId, "resume lease run id must not be null");
        Objects.requireNonNull(resumeLeaseId, "resume lease id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND resume_lease_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resumeLeaseId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public Optional<RunResumeLease> findByAuthorization(StableId organizationId, StableId runId,
                                                         StableId authorizationId) {
        Objects.requireNonNull(organizationId, "resume lease organization id must not be null");
        Objects.requireNonNull(runId, "resume lease run id must not be null");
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

    /** Returns all Resume lease facts for one organization/run in stable order. */
    public List<RunResumeLease> findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "resume lease organization id must not be null");
        Objects.requireNonNull(runId, "resume lease run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunResumeLease> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ?"
                    + " ORDER BY issued_at, resume_lease_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readVerified(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<RunResumeLeaseConsumption> findConsumption(StableId organizationId,
                                                                StableId runId,
                                                                StableId resumeLeaseId) {
        Objects.requireNonNull(organizationId, "consumption organization id must not be null");
        Objects.requireNonNull(runId, "consumption run id must not be null");
        Objects.requireNonNull(resumeLeaseId, "resume lease id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT consumption_id, resume_lease_id, authorization_id, organization_id,
                           run_id, agent_instance_id, assignment_lease_id, action_digest,
                           idempotency_key, consumed_by, consumed_at, checksum
                      FROM run_resume_lease_consumptions
                     WHERE organization_id = ? AND run_id = ? AND resume_lease_id = ?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resumeLeaseId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readConsumptionVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    /**
     * Invalidates every still-issued Resume lease for one Run on the caller's
     * recovery transaction.  The lease checksum is changed together with its
     * status and the append-only invalidation fact is written before commit.
     */
    static List<RunResumeLeaseInvalidationFact> invalidateIssuedOnConnection(
            Connection connection, StableId organizationId, StableId runId, Instant invalidatedAt)
            throws SQLException {
        Objects.requireNonNull(connection, "SQLite connection must not be null");
        Objects.requireNonNull(organizationId, "invalidation organization id must not be null");
        Objects.requireNonNull(runId, "invalidation run id must not be null");
        Objects.requireNonNull(invalidatedAt, "invalidation time must not be null");
        List<RunResumeLease> issued = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE organization_id = ? AND run_id = ? AND status = 'ISSUED'"
                + " ORDER BY issued_at, resume_lease_id")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) issued.add(readVerified(rows));
            }
        }

        List<RunResumeLeaseInvalidationFact> invalidated = new ArrayList<>();
        for (RunResumeLease lease : issued) {
            RunResumeLease revoked = lease.withStatus(RunResumeLease.Status.REVOKED);
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE run_resume_leases
                       SET status = ?, checksum = ?
                     WHERE resume_lease_id = ? AND organization_id = ? AND run_id = ?
                           AND status = 'ISSUED' AND checksum = ?
                    """)) {
                statement.setString(1, revoked.status().name());
                statement.setString(2, revoked.checksum());
                statement.setString(3, lease.resumeLeaseId().value());
                statement.setString(4, organizationId.value());
                statement.setString(5, runId.value());
                statement.setString(6, lease.checksum());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("RESUME_LEASE_INVALIDATION_CONFLICT");
                }
            }
            RunResumeLeaseInvalidationFact fact =
                    RunResumeLeaseInvalidationFact.fromIssuedLease(lease, invalidatedAt);
            RunControlJournal.AppendResult appended =
                    RunResumeLeaseInvalidationRepository.insertOnConnection(connection, fact);
            if (!appended.accepted()) throw new SQLException(appended.reasonCode());
            invalidated.add(fact);
        }
        return List.copyOf(invalidated);
    }

    /** Inserts the new AgentInstance and lease as part of the Run journal transaction. */
    static RunControlJournal.AppendResult insertOnConnection(Connection connection,
                                                               RunResumeLease lease,
                                                               long eventSequence)
            throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_EVENT_SEQUENCE_INVALID");
        }
        if (!lease.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_CHECKSUM_MISMATCH");
        }
        RunResumeLease existing = findByAuthorizationOnConnection(connection,
                lease.authorizationId());
        if (existing != null) {
            return existing.equals(lease)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO agent_instances(
                    agent_instance_id, run_id, node_id, agent_profile_id, executor_id,
                    status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'CREATED', ?, ?)
                """)) {
            statement.setString(1, lease.agentInstance().agentInstanceId().value());
            statement.setString(2, lease.agentInstance().runId().value());
            statement.setString(3, lease.nodeId().value());
            statement.setString(4, lease.agentInstance().agentProfileId().value());
            statement.setString(5, lease.agentInstance().executorId().value());
            statement.setLong(6, lease.issuedAt().toEpochMilli());
            statement.setLong(7, lease.issuedAt().toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_AGENT_INSTANCE_WRITE_REJECTED");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_leases(
                    resume_lease_id, authorization_id, organization_id, run_id, checkpoint_id,
                    node_id, previous_agent_instance_id, previous_assignment_lease_id,
                    agent_instance_id, assignment_lease_id, assignment_id, agent_profile_id,
                    executor_id, role_id, capability, resource_space_id, policy_set_id,
                    policy_version, delegation_id, approval_id, action_digest, issued_at,
                    expires_at, status, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, lease.resumeLeaseId().value());
            statement.setString(2, lease.authorizationId().value());
            statement.setString(3, lease.organizationId().value());
            statement.setString(4, lease.runId().value());
            statement.setString(5, lease.checkpointId().value());
            statement.setString(6, lease.nodeId().value());
            statement.setString(7, lease.previousAgentInstanceId().value());
            statement.setString(8, lease.previousAssignmentLeaseId().value());
            statement.setString(9, lease.agentInstance().agentInstanceId().value());
            statement.setString(10, lease.assignmentLease().leaseId().value());
            statement.setString(11, lease.assignmentLease().assignmentId().value());
            statement.setString(12, lease.agentInstance().agentProfileId().value());
            statement.setString(13, lease.agentInstance().executorId().value());
            statement.setString(14, lease.agentInstance().roleId().value());
            statement.setString(15, lease.capability());
            statement.setString(16, lease.resourceSpace().resourceSpaceId().value());
            statement.setString(17, lease.policySet().policySetId().value());
            statement.setLong(18, lease.policySet().version());
            statement.setString(19, lease.delegationId().value());
            statement.setString(20, lease.approvalId().value());
            statement.setString(21, lease.actionDigest());
            statement.setLong(22, lease.issuedAt().toEpochMilli());
            statement.setLong(23, lease.assignmentLease().expiresAt().toEpochMilli());
            statement.setString(24, lease.status().name());
            statement.setString(25, lease.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_WRITE_REJECTED");
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    /** Atomically changes an issued lease to CONSUMED and stores the audit fact. */
    static RunControlJournal.AppendResult consumeOnConnection(Connection connection,
                                                                RunResumeLeaseConsumption consumption,
                                                                long eventSequence)
            throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_LEASE_CONSUMPTION_EVENT_SEQUENCE_INVALID");
        }
        if (!consumption.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_LEASE_CONSUMPTION_CHECKSUM_MISMATCH");
        }
        RunResumeLeaseConsumption existing = findConsumptionOnConnection(connection,
                consumption.resumeLeaseId());
        if (existing != null) {
            return existing.equals(consumption)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_LEASE_CONSUMPTION_CONFLICT");
        }
        RunResumeLease lease = findById(connection, consumption.resumeLeaseId());
        if (lease == null) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_NOT_FOUND");
        }
        if (!lease.organizationId().equals(consumption.organizationId())
                || !lease.runId().equals(consumption.runId())
                || !lease.authorizationId().equals(consumption.authorizationId())
                || !lease.agentInstance().agentInstanceId().equals(consumption.agentInstanceId())
                || !lease.assignmentLease().leaseId().equals(consumption.assignmentLeaseId())
                || !lease.actionDigest().equals(consumption.actionDigest())) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_BINDING_MISMATCH");
        }
        if (!lease.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_CHECKSUM_MISMATCH");
        }
        if (lease.status() != RunResumeLease.Status.ISSUED) {
            return RunControlJournal.AppendResult.rejectedResult(
                    lease.status() == RunResumeLease.Status.CONSUMED
                            ? "RESUME_LEASE_ALREADY_CONSUMED" : "RESUME_LEASE_NOT_ISSUED");
        }
        if (!lease.activeAt(consumption.consumedAt())) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_LEASE_EXPIRED");
        }
        String approvalError = activeApprovalBindingError(connection, lease,
                consumption.consumedAt());
        if (approvalError != null) {
            return RunControlJournal.AppendResult.rejectedResult(approvalError);
        }
        RunResumeLease consumed = lease.withStatus(RunResumeLease.Status.CONSUMED);
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE run_resume_leases
                   SET status = ?, checksum = ?
                 WHERE resume_lease_id = ? AND status = 'ISSUED' AND checksum = ?
                """)) {
            statement.setString(1, consumed.status().name());
            statement.setString(2, consumed.checksum());
            statement.setString(3, lease.resumeLeaseId().value());
            statement.setString(4, lease.checksum());
            if (statement.executeUpdate() != 1) {
                return RunControlJournal.AppendResult.rejectedResult(
                        "RESUME_LEASE_CONSUME_CONFLICT");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_lease_consumptions(
                    consumption_id, resume_lease_id, authorization_id, organization_id, run_id,
                    agent_instance_id, assignment_lease_id, action_digest, idempotency_key,
                    consumed_by, consumed_at, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, consumption.consumptionId().value());
            statement.setString(2, consumption.resumeLeaseId().value());
            statement.setString(3, consumption.authorizationId().value());
            statement.setString(4, consumption.organizationId().value());
            statement.setString(5, consumption.runId().value());
            statement.setString(6, consumption.agentInstanceId().value());
            statement.setString(7, consumption.assignmentLeaseId().value());
            statement.setString(8, consumption.actionDigest());
            statement.setString(9, consumption.idempotencyKey());
            statement.setString(10, consumption.consumedBy());
            statement.setLong(11, consumption.consumedAt().toEpochMilli());
            statement.setString(12, consumption.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_LEASE_CONSUMPTION_WRITE_REJECTED");
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    /**
     * Re-checks the human approval and policy decision in the same SQLite
     * transaction that consumes the one-shot resume lease.  Lease issuance
     * checks these rows too, but that check is intentionally not sufficient:
     * an approval may be revoked or expire while an issued lease is waiting
     * for the adapter callback.
     */
    private static String activeApprovalBindingError(Connection connection,
                                                     RunResumeLease lease,
                                                     Instant at) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT d.action_digest AS decision_digest, d.effect AS decision_effect,
                       d.delegation_id, d.policy_set_id, d.policy_version, d.capability,
                       d.resource_space_id, d.expires_at AS decision_expires_at,
                       a.action_digest AS approval_digest, a.status AS approval_status,
                       a.expires_at AS approval_expires_at, a.revoked_at
                  FROM policy_decisions d
                  JOIN approval_requests a ON a.decision_id = d.decision_id
                 WHERE d.decision_id = ? AND d.organization_id = ? AND d.run_id = ?
                """)) {
            statement.setString(1, lease.approvalId().value());
            statement.setString(2, lease.organizationId().value());
            statement.setString(3, lease.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return "RESUME_APPROVAL_NOT_FOUND";
                if (!lease.actionDigest().equals(rows.getString("decision_digest"))
                        || !lease.actionDigest().equals(rows.getString("approval_digest"))
                        || !lease.delegationId().value().equals(rows.getString("delegation_id"))
                        || !lease.policySet().policySetId().value()
                        .equals(rows.getString("policy_set_id"))
                        || lease.policySet().version() != rows.getLong("policy_version")
                        || !lease.capability().equals(rows.getString("capability"))
                        || !lease.resourceSpace().resourceSpaceId().value()
                        .equals(rows.getString("resource_space_id"))) {
                    return "RESUME_APPROVAL_BINDING_MISMATCH";
                }
                if (!"ALLOWED_ONCE".equals(rows.getString("approval_status"))) {
                    return rows.getString("revoked_at") != null
                            ? "RESUME_APPROVAL_REVOKED"
                            : "RESUME_APPROVAL_NOT_ALLOWED";
                }
                if (!"ALLOW_ONCE".equals(rows.getString("decision_effect"))) {
                    return "RESUME_APPROVAL_NOT_ALLOWED";
                }
                if (rows.getLong("decision_expires_at") <= at.toEpochMilli()
                        || rows.getLong("approval_expires_at") <= at.toEpochMilli()) {
                    return "RESUME_APPROVAL_EXPIRED";
                }
                return null;
            }
        }
    }

    private static RunResumeLease findByAuthorizationOnConnection(Connection connection,
                                                                    StableId authorizationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE authorization_id = ?")) {
            statement.setString(1, authorizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeLease findById(Connection connection, StableId resumeLeaseId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE resume_lease_id = ?")) {
            statement.setString(1, resumeLeaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeLeaseConsumption findConsumptionOnConnection(Connection connection,
                                                                          StableId resumeLeaseId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT consumption_id, resume_lease_id, authorization_id, organization_id,
                       run_id, agent_instance_id, assignment_lease_id, action_digest,
                       idempotency_key, consumed_by, consumed_at, checksum
                  FROM run_resume_lease_consumptions
                 WHERE resume_lease_id = ?
                """)) {
            statement.setString(1, resumeLeaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readConsumptionVerified(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT resume_lease_id, authorization_id, organization_id, run_id, checkpoint_id,
                       node_id, previous_agent_instance_id, previous_assignment_lease_id,
                       agent_instance_id, assignment_lease_id, assignment_id, agent_profile_id,
                       executor_id, role_id, capability, resource_space_id, policy_set_id,
                       policy_version, delegation_id, approval_id, action_digest, issued_at,
                       expires_at, status, checksum
                  FROM run_resume_leases
                """;
    }

    private static RunResumeLease readVerified(ResultSet rows) throws SQLException {
        AgentInstanceRef instance = new AgentInstanceRef(
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("agent_profile_id")),
                new StableId(rows.getString("role_id")),
                new StableId(rows.getString("executor_id")));
        AssignmentLease assignmentLease = new AssignmentLease(
                new StableId(rows.getString("assignment_lease_id")),
                new StableId(rows.getString("assignment_id")),
                new StableId(rows.getString("run_id")),
                Instant.ofEpochMilli(rows.getLong("issued_at")),
                Instant.ofEpochMilli(rows.getLong("expires_at")), null);
        RunResumeLease lease = new RunResumeLease(
                new StableId(rows.getString("resume_lease_id")),
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("checkpoint_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("previous_agent_instance_id")),
                new StableId(rows.getString("previous_assignment_lease_id")),
                instance, assignmentLease, rows.getString("capability"),
                new ResourceSpaceRef(new StableId(rows.getString("resource_space_id"))),
                new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                        rows.getLong("policy_version")),
                new StableId(rows.getString("delegation_id")),
                new StableId(rows.getString("approval_id")), rows.getString("action_digest"),
                RunResumeLease.Status.valueOf(rows.getString("status")),
                Instant.ofEpochMilli(rows.getLong("issued_at")), rows.getString("checksum"));
        if (!lease.checksumMatches()) {
            throw new RepositoryException("RESUME_LEASE_CHECKSUM_MISMATCH");
        }
        return lease;
    }

    private static RunResumeLeaseConsumption readConsumptionVerified(ResultSet rows)
            throws SQLException {
        RunResumeLeaseConsumption consumption = new RunResumeLeaseConsumption(
                new StableId(rows.getString("consumption_id")),
                new StableId(rows.getString("resume_lease_id")),
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("assignment_lease_id")),
                rows.getString("action_digest"), rows.getString("idempotency_key"),
                rows.getString("consumed_by"), Instant.ofEpochMilli(rows.getLong("consumed_at")),
                rows.getString("checksum"));
        if (!consumption.checksumMatches()) {
            throw new RepositoryException("RESUME_LEASE_CONSUMPTION_CHECKSUM_MISMATCH");
        }
        return consumption;
    }

    private static final class RepositoryException extends IllegalStateException {
        private RepositoryException(String code) {
            super(code);
        }
    }
}
