package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** SQLite persistence boundary for the single approval/policy-decision state machine. */
public final class PolicyDecisionRepository {

    private static final Gson JSON = new Gson();
    private final SqliteConnectionFactory database;

    public PolicyDecisionRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public CreateResult create(ApprovalRequest request, PolicyDecisionRecord decision) {
        Objects.requireNonNull(request, "approval request must not be null");
        Objects.requireNonNull(decision, "policy decision must not be null");
        return SqliteTransaction.execute(database, connection -> {
            ApprovalRequest byAction = findRequestByAction(connection, request.organizationId(),
                    request.runId(), request.actionId(), request.actionDigest());
            if (byAction != null) {
                PolicyDecisionRecord existing = findDecisionRequired(connection, byAction.decisionId());
                if (!sameBinding(existing, decision) || !sameRequestBinding(byAction, request)) {
                    return new CreateResult(CreateOutcome.CONFLICT, null, null,
                            new RepositoryError("APPROVAL_BINDING_CONFLICT",
                                    "action already has a different identity or policy binding"));
                }
                return new CreateResult(CreateOutcome.IDEMPOTENT, byAction, existing, null);
            }
            if (findRequest(connection, request.decisionId()) != null) {
                return new CreateResult(CreateOutcome.CONFLICT, null, null,
                        new RepositoryError("DECISION_ID_CONFLICT", "decision id is already used"));
            }
            try (PreparedStatement policy = connection.prepareStatement("""
                    INSERT INTO policy_decisions(
                        decision_id, organization_id, run_id, agent_instance_id, delegation_id,
                        policy_set_id, policy_version, rule_id, capability, resource_space_id,
                        action_digest, effect, reason, human_principal, created_at, expires_at,
                        decided_at, identity_chain, resource_target, requester,
                        required_approver_role)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                bindDecision(policy, decision, null);
                policy.executeUpdate();
            } catch (SQLException failure) {
                throw constraint("POLICY_DECISION_CREATE_FAILED", failure);
            }
            try (PreparedStatement approval = connection.prepareStatement("""
                    INSERT INTO approval_requests(
                        decision_id, organization_id, run_id, agent_instance_id, action_id,
                        action_digest, parameter_summary, risk, status, created_at, expires_at,
                        consumed_at, identity_chain, capability, resource_target, policy_set_id,
                        policy_version, rule_id, requester, required_approver_role)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                approval.setString(1, request.decisionId().value());
                approval.setString(2, request.organizationId().value());
                approval.setString(3, request.runId().value());
                approval.setString(4, request.agentInstanceId().value());
                approval.setString(5, request.actionId().value());
                approval.setString(6, request.actionDigest());
                approval.setString(7, request.parameterSummary());
                approval.setString(8, request.risk().name());
                approval.setString(9, request.status().name());
                approval.setLong(10, request.createdAt().toEpochMilli());
                approval.setLong(11, request.expiresAt().toEpochMilli());
                approval.setString(12, request.identityChain());
                approval.setString(13, request.capability());
                approval.setString(14, request.resourceTarget());
                nullable(approval, 15, request.policyVersion() == null
                        ? null : request.policyVersion().policySetId().value());
                if (request.policyVersion() == null) approval.setNull(16, java.sql.Types.INTEGER);
                else approval.setLong(16, request.policyVersion().version());
                nullable(approval, 17, request.ruleId());
                approval.setString(18, request.requester());
                approval.setString(19, request.requiredApproverRole());
                approval.executeUpdate();
            } catch (SQLException failure) {
                throw constraint("APPROVAL_REQUEST_CREATE_FAILED", failure);
            }
            persistAudit(connection, request, decision, "REQUESTED", "WAITING_FOR_APPROVAL",
                    "system:approval-service", request.createdAt());
            return new CreateResult(CreateOutcome.CREATED, request, decision, null);
        });
    }

    /**
     * Persists a policy evaluation that did not require a human approval
     * request (for example, a read-only ActionRequest).  It intentionally
     * writes only the policy decision row; it never creates an ApprovalRequest
     * or a durable bypass.
     */
    public DirectDecisionResult recordDirect(PolicyDecisionRecord decision) {
        Objects.requireNonNull(decision, "policy decision must not be null");
        if (decision.decidedAt() == null) {
            throw new IllegalArgumentException("direct policy decision must have decidedAt");
        }
        return SqliteTransaction.execute(database, connection -> {
            PolicyDecisionRecord existing = findDecision(connection, decision.decisionId());
            if (existing != null) {
                return sameBinding(existing, decision) && existing.effect() == decision.effect()
                        ? new DirectDecisionResult(DirectDecisionOutcome.IDEMPOTENT, existing, null)
                        : new DirectDecisionResult(DirectDecisionOutcome.CONFLICT, null,
                        new RepositoryError("POLICY_DECISION_CONFLICT",
                                "policy decision id is already bound to another action"));
            }
            try (PreparedStatement policy = connection.prepareStatement("""
                    INSERT INTO policy_decisions(
                        decision_id, organization_id, run_id, agent_instance_id, delegation_id,
                        policy_set_id, policy_version, rule_id, capability, resource_space_id,
                        action_digest, effect, reason, human_principal, created_at, expires_at,
                        decided_at, identity_chain, resource_target, requester,
                        required_approver_role)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                bindDecision(policy, decision, decision.decidedAt());
                policy.executeUpdate();
            } catch (SQLException failure) {
                throw constraint("POLICY_DECISION_CREATE_FAILED", failure);
            }
            return new DirectDecisionResult(DirectDecisionOutcome.CREATED, decision, null);
        });
    }

    /** Updates the request and policy decision together, after checking every binding field. */
    public DecisionResult decide(DecisionCommand command) {
        Objects.requireNonNull(command, "decision command must not be null");
        return SqliteTransaction.execute(database, connection -> {
            expireIfNeeded(connection, command.decisionId(), command.now());
            ApprovalRequest current = findRequest(connection, command.decisionId());
            if (current == null) {
                return DecisionResult.rejected("APPROVAL_NOT_FOUND", "approval request is not found");
            }
            if (!matches(current, command)) {
                return DecisionResult.rejected("APPROVAL_BINDING_MISMATCH",
                        "approval identity, action or digest does not match");
            }
            if (current.status() != ApprovalStatus.WAITING) {
                return DecisionResult.rejected("APPROVAL_NOT_WAITING",
                        "approval request is not waiting for a decision");
            }
            ApprovalEffect effect = command.effect();
            String reason = command.reason();
            if (!current.requiredApproverRole().equals(command.approverRole())) {
                effect = ApprovalEffect.DENY;
                reason = "APPROVER_ROLE_NOT_AUTHORIZED";
            } else if ((current.risk() == RiskLevel.HIGH || current.risk() == RiskLevel.CRITICAL)
                    && current.requester().equals(command.humanPrincipal())) {
                effect = ApprovalEffect.DENY;
                reason = "SEPARATION_OF_DUTIES";
            }
            try (PreparedStatement approval = connection.prepareStatement("""
                    UPDATE approval_requests
                       SET status = ?
                     WHERE decision_id = ? AND status = 'WAITING' AND expires_at > ?
                    """)) {
                approval.setString(1, effect == ApprovalEffect.ALLOW_ONCE
                        ? ApprovalStatus.ALLOWED_ONCE.name() : ApprovalStatus.DENIED.name());
                approval.setString(2, command.decisionId().value());
                approval.setLong(3, command.now().toEpochMilli());
                if (approval.executeUpdate() != 1) {
                    return DecisionResult.rejected("APPROVAL_NOT_WAITING",
                            "approval request expired or was decided concurrently");
                }
            }
            try (PreparedStatement policy = connection.prepareStatement("""
                    UPDATE policy_decisions
                       SET effect = ?, reason = ?, human_principal = ?, decided_at = ?
                     WHERE decision_id = ?
                    """)) {
                policy.setString(1, effect.name());
                policy.setString(2, reason);
                policy.setString(3, command.humanPrincipal());
                policy.setLong(4, command.now().toEpochMilli());
                policy.setString(5, command.decisionId().value());
                if (policy.executeUpdate() != 1) {
                    throw new RepositoryException("POLICY_DECISION_NOT_FOUND",
                            "policy decision disappeared while applying approval");
                }
            }
            ApprovalRequest updated = findRequestRequired(connection, command.decisionId());
            PolicyDecisionRecord decision = findDecisionRequired(connection, command.decisionId());
            persistAudit(connection, updated, decision,
                    effect == ApprovalEffect.ALLOW_ONCE ? "DECIDED_ALLOW_ONCE" : "DECIDED_DENY",
                    reason, command.humanPrincipal(), command.now());
            return new DecisionResult(effect == ApprovalEffect.ALLOW_ONCE
                    ? DecisionOutcome.ALLOWED_ONCE : DecisionOutcome.DENIED, updated, decision, null);
        });
    }

    /** Atomically consumes one ALLOW_ONCE for the exact identity, policy and digest. */
    public ConsumeResult consume(ConsumeCommand command) {
        Objects.requireNonNull(command, "consume command must not be null");
        return SqliteTransaction.execute(database, connection -> {
            if (!command.approvalConsumerPresent()) {
                ApprovalRequest current = findRequest(connection, command.decisionId());
                return rejectConsume(connection, current, "NO_APPROVAL_CONSUMER",
                        "approval consumer is not present", command.now());
            }
            expireIfNeeded(connection, command.decisionId(), command.now());
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE approval_requests
                       SET status = 'CONSUMED', consumed_at = ?
                     WHERE decision_id = ?
                       AND organization_id = ? AND run_id = ? AND agent_instance_id = ?
                       AND action_id = ? AND action_digest = ?
                       AND status = 'ALLOWED_ONCE' AND expires_at > ?
                       AND EXISTS (
                           SELECT 1 FROM policy_decisions d
                            WHERE d.decision_id = approval_requests.decision_id
                              AND d.organization_id = ? AND d.run_id = ?
                              AND d.agent_instance_id = ? AND d.delegation_id = ?
                              AND d.policy_set_id = ? AND d.policy_version = ?
                              AND d.capability = ? AND d.resource_space_id = ?
                              AND d.action_digest = ? AND d.effect = 'ALLOW_ONCE'
                              AND approval_requests.identity_chain = ?
                              AND approval_requests.resource_target = ?
                              AND approval_requests.requester = ?
                              AND approval_requests.required_approver_role = ?
                              AND d.identity_chain = ?
                              AND d.resource_target = ?
                              AND d.requester = ?
                              AND d.required_approver_role = ?
                              AND (? IS NULL OR approval_requests.parameter_summary = ?)
                       )
                    """)) {
                statement.setLong(1, command.now().toEpochMilli());
                statement.setString(2, command.decisionId().value());
                statement.setString(3, command.organizationId().value());
                statement.setString(4, command.runId().value());
                statement.setString(5, command.agentInstanceId().value());
                statement.setString(6, command.actionId().value());
                statement.setString(7, command.actionDigest());
                statement.setLong(8, command.now().toEpochMilli());
                statement.setString(9, command.organizationId().value());
                statement.setString(10, command.runId().value());
                statement.setString(11, command.agentInstanceId().value());
                statement.setString(12, command.delegationId().value());
                statement.setString(13, command.policySet().policySetId().value());
                statement.setLong(14, command.policySet().version());
                statement.setString(15, command.capability());
                statement.setString(16, command.resourceSpace().resourceSpaceId().value());
                statement.setString(17, command.actionDigest());
                statement.setString(18, command.identityChain());
                statement.setString(19, command.resourceTarget());
                statement.setString(20, command.requester());
                statement.setString(21, command.requiredApproverRole());
                statement.setString(22, command.identityChain());
                statement.setString(23, command.resourceTarget());
                statement.setString(24, command.requester());
                statement.setString(25, command.requiredApproverRole());
                if (command.parameterSummary() == null) statement.setNull(26, java.sql.Types.VARCHAR);
                else statement.setString(26, command.parameterSummary());
                if (command.parameterSummary() == null) statement.setNull(27, java.sql.Types.VARCHAR);
                else statement.setString(27, command.parameterSummary());
                if (statement.executeUpdate() == 1) {
                    ApprovalRequest consumed = findRequestRequired(connection, command.decisionId());
                    PolicyDecisionRecord decision = findDecisionRequired(connection,
                            command.decisionId());
                    persistAudit(connection, consumed, decision, "CONSUMED", "ALLOWED_ONCE_CONSUMED",
                            "system:approval-consumer", command.now());
                    return new ConsumeResult(ConsumeOutcome.ALLOWED, "ALLOWED_ONCE_CONSUMED",
                            "allow-once approval was consumed");
                }
            }
            ApprovalRequest current = findRequest(connection, command.decisionId());
            if (current == null) return ConsumeResult.denied("APPROVAL_NOT_FOUND",
                    "approval request is not found");
            if (!matches(current, command)) return rejectConsume(connection, current,
                    "APPROVAL_BINDING_MISMATCH", "approval identity, action or digest does not match",
                    command.now());
            return switch (current.status()) {
                case CONSUMED -> rejectConsume(connection, current, "APPROVAL_ALREADY_CONSUMED",
                        "allow-once approval was already consumed", command.now());
                case EXPIRED -> rejectConsume(connection, current, "APPROVAL_EXPIRED",
                        "approval has expired", command.now());
                case DENIED, WAITING -> rejectConsume(connection, current, "APPROVAL_NOT_ALLOWED",
                        "approval was not granted", command.now());
                case ALLOWED_ONCE -> rejectConsume(connection, current, "POLICY_BINDING_MISMATCH",
                        "policy or target binding does not match", command.now());
                case REVOKED -> rejectConsume(connection, current, "APPROVAL_REVOKED",
                        "approval was revoked", command.now());
            };
        });
    }

    public Optional<ApprovalRequest> findRequest(StableId decisionId) {
        Objects.requireNonNull(decisionId, "decision id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findRequest(connection, decisionId)));
    }

    public List<ApprovalRequest> findRequests(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<ApprovalRequest> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT decision_id, organization_id, run_id, agent_instance_id, action_id,
                           action_digest, parameter_summary, risk, status, created_at, expires_at,
                           identity_chain, capability, resource_target, policy_set_id, policy_version,
                           rule_id, requester, required_approver_role, revoked_at, revoked_by,
                           revocation_reason
                      FROM approval_requests
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at ASC, decision_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readRequest(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public List<ApprovalRequest> findAllRequests() {
        return findRequestsForOrganization(null);
    }

    public List<ApprovalRequest> findRequestsForOrganization(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<ApprovalRequest> result = new ArrayList<>();
            String sql = "SELECT decision_id, organization_id, run_id, agent_instance_id, action_id, "
                    + "action_digest, parameter_summary, risk, status, created_at, expires_at, "
                    + "identity_chain, capability, resource_target, policy_set_id, policy_version, "
                    + "rule_id, requester, required_approver_role, revoked_at, revoked_by, "
                    + "revocation_reason "
                    + "FROM approval_requests "
                    + (organizationId == null ? "" : "WHERE organization_id = ? ")
                    + "ORDER BY created_at ASC, decision_id ASC";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (organizationId != null) statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readRequest(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<PolicyDecisionRecord> findDecision(StableId decisionId) {
        Objects.requireNonNull(decisionId, "decision id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findDecision(connection, decisionId)));
    }

    /** Returns all approval requests matching the global Approval Center filters. */
    public List<ApprovalRequest> findRequests(Filter filter) {
        Objects.requireNonNull(filter, "approval filter must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<ApprovalRequest> result = new ArrayList<>();
            List<String> predicates = new ArrayList<>();
            List<Object> parameters = new ArrayList<>();
            if (filter.organizationId() != null) {
                predicates.add("organization_id = ?");
                parameters.add(filter.organizationId().value());
            }
            if (filter.runId() != null) {
                predicates.add("run_id = ?");
                parameters.add(filter.runId().value());
            }
            if (filter.risk() != null) {
                predicates.add("risk = ?");
                parameters.add(filter.risk().name());
            }
            if (filter.status() != null) {
                if (filter.status() == ApprovalStatus.REVOKED) {
                    predicates.add("revoked_at IS NOT NULL");
                } else {
                    predicates.add("status = ? AND revoked_at IS NULL");
                    parameters.add(filter.status().name());
                }
            }
            String sql = "SELECT decision_id, organization_id, run_id, agent_instance_id, action_id, "
                    + "action_digest, parameter_summary, risk, status, created_at, expires_at, "
                    + "identity_chain, capability, resource_target, policy_set_id, policy_version, "
                    + "rule_id, requester, required_approver_role, revoked_at, revoked_by, "
                    + "revocation_reason FROM approval_requests"
                    + (predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates))
                    + " ORDER BY created_at ASC, decision_id ASC";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < parameters.size(); i++) {
                    statement.setObject(i + 1, parameters.get(i));
                }
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readRequest(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Expires every due request and records each transition in the same transaction. */
    public int expireDue(Instant now) {
        Objects.requireNonNull(now, "expiration time must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<StableId> ids = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT decision_id FROM approval_requests "
                            + "WHERE expires_at <= ? AND status IN ('WAITING', 'ALLOWED_ONCE')")) {
                statement.setLong(1, now.toEpochMilli());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) ids.add(new StableId(rows.getString("decision_id")));
                }
            }
            for (StableId id : ids) expireIfNeeded(connection, id, now);
            return ids.size();
        });
    }

    /**
     * Invalidates process-scoped allow-once grants when the approval service is
     * reconstructed after a backend restart.  WAITING requests are intentionally
     * left visible but need a new human decision.
     */
    public int invalidateAllowOnceAfterRestart(Instant now) {
        Objects.requireNonNull(now, "restart time must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<StableId> ids = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT decision_id FROM approval_requests WHERE status = 'ALLOWED_ONCE'" );
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) ids.add(new StableId(rows.getString("decision_id")));
            }
            for (StableId id : ids) {
                try (PreparedStatement approval = connection.prepareStatement("""
                        UPDATE approval_requests
                           SET status = 'DENIED', revoked_at = ?, revoked_by = ?,
                               revocation_reason = ?
                         WHERE decision_id = ? AND status = 'ALLOWED_ONCE'
                        """)) {
                    approval.setLong(1, now.toEpochMilli());
                    approval.setString(2, "system:backend-restart");
                    approval.setString(3, "BACKEND_RESTART");
                    approval.setString(4, id.value());
                    if (approval.executeUpdate() != 1) continue;
                }
                denyPolicy(connection, id, "BACKEND_RESTART", "system:backend-restart", now);
                ApprovalRequest request = findRequestRequired(connection, id);
                PolicyDecisionRecord decision = findDecisionRequired(connection, id);
                persistAudit(connection, request, decision, "REVOKED", "BACKEND_RESTART",
                        "system:backend-restart", now);
            }
            return ids.size();
        });
    }

    /**
     * Invalidates approvals which belong to a Run that crossed a process
     * boundary without reaching a terminal state.  A waiting request remains
     * visible in history as REVOKED, but it cannot be approved or consumed
     * against a stale in-memory assignment after restart.
     */
    public int invalidatePendingForRecoveredRuns(Instant now) {
        Objects.requireNonNull(now, "recovery invalidation time must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<StableId> ids = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT approval.decision_id
                      FROM approval_requests approval
                      JOIN control_plane_run_status run_status
                        ON run_status.run_id = approval.run_id
                     WHERE run_status.status IN ('PAUSED', 'INTERRUPTED')
                       AND approval.status IN ('WAITING', 'ALLOWED_ONCE')
                    """);
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) ids.add(new StableId(rows.getString("decision_id")));
            }
            for (StableId id : ids) {
                try (PreparedStatement approval = connection.prepareStatement("""
                        UPDATE approval_requests
                           SET status = 'DENIED', revoked_at = ?, revoked_by = ?,
                               revocation_reason = ?
                         WHERE decision_id = ?
                           AND status IN ('WAITING', 'ALLOWED_ONCE')
                        """)) {
                    approval.setLong(1, now.toEpochMilli());
                    approval.setString(2, "system:run-recovery");
                    approval.setString(3, "RUN_RECOVERED_REAUTH_REQUIRED");
                    approval.setString(4, id.value());
                    if (approval.executeUpdate() != 1) continue;
                }
                denyPolicy(connection, id, "RUN_RECOVERED_REAUTH_REQUIRED",
                        "system:run-recovery", now);
                ApprovalRequest request = findRequestRequired(connection, id);
                PolicyDecisionRecord decision = findDecisionRequired(connection, id);
                persistAudit(connection, request, decision, "REVOKED",
                        "RUN_RECOVERED_REAUTH_REQUIRED", "system:run-recovery", now);
            }
            return ids.size();
        });
    }

    public RevocationResult revoke(RevocationCommand command) {
        Objects.requireNonNull(command, "revocation command must not be null");
        return SqliteTransaction.execute(database, connection -> {
            ApprovalRequest current = findRequest(connection, command.decisionId());
            if (current == null) {
                return RevocationResult.rejected("APPROVAL_NOT_FOUND",
                        "approval request is not found");
            }
            if (!current.organizationId().equals(command.organizationId())
                    || !current.runId().equals(command.runId())) {
                return RevocationResult.rejected("APPROVAL_BINDING_MISMATCH",
                        "approval organization or run does not match");
            }
            if (current.status() == ApprovalStatus.REVOKED) {
                return new RevocationResult(RevocationOutcome.IDEMPOTENT, current, null);
            }
            if (current.status() == ApprovalStatus.CONSUMED
                    || current.status() == ApprovalStatus.EXPIRED
                    || current.status() == ApprovalStatus.DENIED) {
                return RevocationResult.rejected("APPROVAL_NOT_REVOCABLE",
                        "approval is already terminal");
            }
            try (PreparedStatement approval = connection.prepareStatement("""
                    UPDATE approval_requests
                       SET status = 'DENIED', revoked_at = ?, revoked_by = ?,
                           revocation_reason = ?
                     WHERE decision_id = ? AND organization_id = ? AND run_id = ?
                       AND status IN ('WAITING', 'ALLOWED_ONCE')
                    """)) {
                approval.setLong(1, command.now().toEpochMilli());
                approval.setString(2, command.revokedBy());
                approval.setString(3, command.reason());
                approval.setString(4, command.decisionId().value());
                approval.setString(5, command.organizationId().value());
                approval.setString(6, command.runId().value());
                if (approval.executeUpdate() != 1) {
                    return RevocationResult.rejected("APPROVAL_NOT_REVOCABLE",
                            "approval was decided concurrently");
                }
            }
            denyPolicy(connection, command.decisionId(), command.reason(), command.revokedBy(),
                    command.now());
            ApprovalRequest updated = findRequestRequired(connection, command.decisionId());
            PolicyDecisionRecord decision = findDecisionRequired(connection, command.decisionId());
            persistAudit(connection, updated, decision, "REVOKED", command.reason(),
                    command.revokedBy(), command.now());
            return new RevocationResult(RevocationOutcome.REVOKED, updated, null);
        });
    }

    private static void expireIfNeeded(Connection connection, StableId decisionId, Instant now)
            throws SQLException {
        try (PreparedStatement approval = connection.prepareStatement("""
                UPDATE approval_requests SET status = 'EXPIRED'
                 WHERE decision_id = ? AND expires_at <= ?
                   AND status IN ('WAITING', 'ALLOWED_ONCE')
                """)) {
            approval.setString(1, decisionId.value());
            approval.setLong(2, now.toEpochMilli());
            if (approval.executeUpdate() == 1) {
                denyPolicy(connection, decisionId, "EXPIRED", "system:approval-expiry", now);
                ApprovalRequest request = findRequestRequired(connection, decisionId);
                PolicyDecisionRecord decision = findDecisionRequired(connection, decisionId);
                persistAudit(connection, request, decision, "EXPIRED", "EXPIRED",
                        "system:approval-expiry", now);
            }
        }
    }

    private static boolean matches(ApprovalRequest current, DecisionCommand command) {
        return current.organizationId().equals(command.organizationId())
                && current.runId().equals(command.runId())
                && current.agentInstanceId().equals(command.agentInstanceId())
                && current.actionDigest().equals(command.actionDigest());
    }

    private static boolean sameBinding(PolicyDecisionRecord left, PolicyDecisionRecord right) {
        return left.organizationId().equals(right.organizationId())
                && left.runId().equals(right.runId())
                && left.agentInstanceId().equals(right.agentInstanceId())
                && left.delegationId().equals(right.delegationId())
                && left.policySet().equals(right.policySet())
                && left.ruleId().equals(right.ruleId())
                && left.capability().equals(right.capability())
                && left.resourceSpace().equals(right.resourceSpace())
                && left.actionDigest().equals(right.actionDigest())
                && left.identityChain().equals(right.identityChain())
                && left.resourceTarget().equals(right.resourceTarget())
                && left.requester().equals(right.requester())
                && left.requiredApproverRole().equals(right.requiredApproverRole());
    }

    private static boolean sameRequestBinding(ApprovalRequest left, ApprovalRequest right) {
        return left.parameterSummary().equals(right.parameterSummary())
                && left.risk() == right.risk()
                && left.identityChain().equals(right.identityChain())
                && left.capability().equals(right.capability())
                && left.resourceTarget().equals(right.resourceTarget())
                && Objects.equals(left.policyVersion(), right.policyVersion())
                && Objects.equals(left.ruleId(), right.ruleId())
                && left.requester().equals(right.requester())
                && left.requiredApproverRole().equals(right.requiredApproverRole());
    }

    private static boolean matches(ApprovalRequest current, ConsumeCommand command) {
        return current.organizationId().equals(command.organizationId())
                && current.runId().equals(command.runId())
                && current.agentInstanceId().equals(command.agentInstanceId())
                && current.actionId().equals(command.actionId())
                && current.actionDigest().equals(command.actionDigest())
                && current.identityChain().equals(command.identityChain())
                && current.resourceTarget().equals(command.resourceTarget())
                && current.requester().equals(command.requester())
                && current.requiredApproverRole().equals(command.requiredApproverRole())
                && (command.parameterSummary() == null
                || current.parameterSummary().equals(command.parameterSummary()));
    }

    private static ApprovalRequest findRequest(Connection connection, StableId decisionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT decision_id, organization_id, run_id, agent_instance_id, action_id,
                       action_digest, parameter_summary, risk, status, created_at, expires_at,
                       identity_chain, capability, resource_target, policy_set_id, policy_version,
                       rule_id, requester, required_approver_role, revoked_at, revoked_by,
                       revocation_reason
                  FROM approval_requests WHERE decision_id = ?
                """)) {
            statement.setString(1, decisionId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRequest(rows) : null;
            }
        }
    }

    private static ApprovalRequest findRequestByAction(Connection connection, StableId organizationId,
                                                       StableId runId, StableId actionId,
                                                       String digest) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT decision_id, organization_id, run_id, agent_instance_id, action_id,
                       action_digest, parameter_summary, risk, status, created_at, expires_at,
                       identity_chain, capability, resource_target, policy_set_id, policy_version,
                       rule_id, requester, required_approver_role, revoked_at, revoked_by,
                       revocation_reason
                  FROM approval_requests
                 WHERE organization_id = ? AND run_id = ? AND action_id = ? AND action_digest = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, actionId.value());
            statement.setString(4, digest);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRequest(rows) : null;
            }
        }
    }

    private static PolicyDecisionRecord findDecision(Connection connection, StableId decisionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT decision_id, organization_id, run_id, agent_instance_id, delegation_id,
                       policy_set_id, policy_version, rule_id, capability, resource_space_id,
                       action_digest, effect, reason, human_principal, created_at, expires_at,
                       decided_at, identity_chain, resource_target, requester,
                       required_approver_role
                  FROM policy_decisions WHERE decision_id = ?
                """)) {
            statement.setString(1, decisionId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String decidedAt = rows.getString("decided_at");
                return new PolicyDecisionRecord(new StableId(rows.getString("decision_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        new StableId(rows.getString("agent_instance_id")),
                        new StableId(rows.getString("delegation_id")),
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        rows.getString("rule_id"), rows.getString("capability"),
                        new ResourceSpaceRef(new StableId(rows.getString("resource_space_id"))),
                        rows.getString("action_digest"),
                        ApprovalEffect.valueOf(rows.getString("effect")), rows.getString("reason"),
                        rows.getString("human_principal"),
                        Instant.ofEpochMilli(rows.getLong("created_at")),
                        Instant.ofEpochMilli(rows.getLong("expires_at")),
                        decidedAt == null ? null : Instant.ofEpochMilli(rows.getLong("decided_at")),
                        rows.getString("identity_chain"), rows.getString("resource_target"),
                        rows.getString("requester"), rows.getString("required_approver_role"));
            }
        }
    }

    private static ApprovalRequest readRequest(ResultSet rows) throws SQLException {
        return new ApprovalRequest(new StableId(rows.getString("decision_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("action_id")), rows.getString("action_digest"),
                rows.getString("parameter_summary"), RiskLevel.valueOf(rows.getString("risk")),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                Instant.ofEpochMilli(rows.getLong("expires_at")),
                status(rows), rows.getString("identity_chain"), rows.getString("capability"),
                rows.getString("resource_target"), nullablePolicySet(rows),
                rows.getString("rule_id"), rows.getString("requester"),
                rows.getString("required_approver_role"), nullableInstant(rows, "revoked_at"),
                rows.getString("revoked_by"), rows.getString("revocation_reason"));
    }

    private static ApprovalStatus status(ResultSet rows) throws SQLException {
        return rows.getObject("revoked_at") == null
                ? ApprovalStatus.valueOf(rows.getString("status")) : ApprovalStatus.REVOKED;
    }

    private static PolicySetRef nullablePolicySet(ResultSet rows) throws SQLException {
        String policySetId = rows.getString("policy_set_id");
        if (policySetId == null || policySetId.isBlank() || rows.getObject("policy_version") == null) {
            return null;
        }
        return new PolicySetRef(new StableId(policySetId), rows.getLong("policy_version"));
    }

    private static Instant nullableInstant(ResultSet rows, String column) throws SQLException {
        return rows.getObject(column) == null ? null
                : Instant.ofEpochMilli(rows.getLong(column));
    }

    private static ApprovalRequest findRequestRequired(Connection connection, StableId decisionId)
            throws SQLException {
        ApprovalRequest result = findRequest(connection, decisionId);
        if (result == null) throw new RepositoryException("APPROVAL_NOT_FOUND",
                "approval request is not found");
        return result;
    }

    private static PolicyDecisionRecord findDecisionRequired(Connection connection, StableId decisionId)
            throws SQLException {
        PolicyDecisionRecord result = findDecision(connection, decisionId);
        if (result == null) throw new RepositoryException("POLICY_DECISION_NOT_FOUND",
                "policy decision is not found");
        return result;
    }

    private static void bindDecision(PreparedStatement statement, PolicyDecisionRecord value,
                                     Instant decidedAt) throws SQLException {
        statement.setString(1, value.decisionId().value());
        statement.setString(2, value.organizationId().value());
        statement.setString(3, value.runId().value());
        statement.setString(4, value.agentInstanceId().value());
        statement.setString(5, value.delegationId().value());
        statement.setString(6, value.policySet().policySetId().value());
        statement.setLong(7, value.policySet().version());
        statement.setString(8, value.ruleId());
        statement.setString(9, value.capability());
        statement.setString(10, value.resourceSpace().resourceSpaceId().value());
        statement.setString(11, value.actionDigest());
        statement.setString(12, value.effect().name());
        statement.setString(13, value.reason());
        statement.setString(14, value.humanPrincipal());
        statement.setLong(15, value.createdAt().toEpochMilli());
        statement.setLong(16, value.expiresAt().toEpochMilli());
        if (decidedAt == null) statement.setNull(17, java.sql.Types.INTEGER);
        else statement.setLong(17, decidedAt.toEpochMilli());
        statement.setString(18, value.identityChain());
        statement.setString(19, value.resourceTarget());
        statement.setString(20, value.requester());
        statement.setString(21, value.requiredApproverRole());
    }

    private static void denyPolicy(Connection connection, StableId decisionId, String reason,
                                   String humanPrincipal, Instant now) throws SQLException {
        try (PreparedStatement policy = connection.prepareStatement("""
                UPDATE policy_decisions
                   SET effect = 'DENY', reason = ?, human_principal = ?, decided_at = ?
                 WHERE decision_id = ?
                """)) {
            policy.setString(1, reason);
            policy.setString(2, humanPrincipal);
            policy.setLong(3, now.toEpochMilli());
            policy.setString(4, decisionId.value());
            if (policy.executeUpdate() != 1) {
                throw new RepositoryException("POLICY_DECISION_NOT_FOUND",
                        "policy decision disappeared while applying approval state");
            }
        }
    }

    /** Writes the approval transition, timeline event and evidence in one DB transaction. */
    private static void persistAudit(Connection connection, ApprovalRequest request,
                                     PolicyDecisionRecord decision, String transition,
                                     String reason, String actor, Instant now) throws SQLException {
        long sequence;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) + 1 FROM timeline_events WHERE run_id = ?")) {
            statement.setString(1, request.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new RepositoryException("TIMELINE_SEQUENCE_FAILED",
                        "could not allocate approval event sequence");
                sequence = rows.getLong(1);
            }
        }
        String eventId = "approval-event-" + UUID.randomUUID();
        JsonObject payload = new JsonObject();
        payload.addProperty("kind", "approval.transition");
        JsonObject fields = new JsonObject();
        fields.addProperty("approvalId", request.approvalId().value());
        fields.addProperty("actionId", request.actionId().value());
        fields.addProperty("actionDigest", request.actionDigest());
        fields.addProperty("transition", transition);
        fields.addProperty("status", request.status().name());
        fields.addProperty("reasonCode", reason);
        fields.addProperty("actor", actor);
        fields.addProperty("risk", request.risk().name());
        payload.add("fields", fields);
        String payloadJson = JSON.toJson(payload);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp, trace_id,
                    organization_id, executor_id, agent_profile_id, agent_instance_id,
                    resource_space_id, mission_id, run_id, node_id, policy_set_id,
                    payload_json, created_at)
                VALUES (?, '1.0', 'RUN_APPROVAL_DECIDED', ?, ?, ?, ?, NULL, NULL, ?, ?, NULL,
                        ?, NULL, ?, ?, ?)
                """)) {
            statement.setString(1, eventId);
            statement.setLong(2, sequence);
            statement.setLong(3, now.toEpochMilli());
            statement.setString(4, "approval:" + request.approvalId().value());
            statement.setString(5, request.organizationId().value());
            statement.setString(6, request.agentInstanceId().value());
            statement.setString(7, decision.resourceSpace().resourceSpaceId().value());
            statement.setString(8, request.runId().value());
            statement.setString(9, decision.policySet().policySetId().value());
            statement.setString(10, payloadJson);
            statement.setLong(11, now.toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("APPROVAL_TIMELINE_FAILED",
                    "approval transition was not written to timeline", failure);
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json,
                                                 created_at, status)
                VALUES (?, ?, 'controlplane.run_approval_decided', ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "outbox-" + UUID.randomUUID());
            statement.setString(2, eventId);
            statement.setString(3, payloadJson);
            statement.setLong(4, now.toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("APPROVAL_OUTBOX_FAILED",
                    "approval transition was not added to outbox", failure);
        }
        String summary = "approval.transition=" + transition + ";reason=" + reason
                + ";actor=" + actor;
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO evidence_records(
                    evidence_id, organization_id, run_id, artifact_id, route_decision_id,
                    delegation_id, policy_decision_id, approval_id, action_id, agent_message_id,
                    memory_ref_id, kind, summary, created_at, status, gap_code)
                VALUES (?, ?, ?, NULL, NULL, ?, ?, ?, ?, NULL, NULL, 'APPROVAL', ?, ?,
                        'VERIFIED', NULL)
                """)) {
            statement.setString(1, "approval-evidence-" + UUID.randomUUID());
            statement.setString(2, request.organizationId().value());
            statement.setString(3, request.runId().value());
            statement.setString(4, decision.delegationId().value());
            statement.setString(5, decision.decisionId().value());
            statement.setString(6, request.approvalId().value());
            statement.setString(7, request.actionId().value());
            statement.setString(8, summary.length() > 2000 ? summary.substring(0, 2000) : summary);
            statement.setLong(9, now.toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("APPROVAL_EVIDENCE_FAILED",
                    "approval transition was not added to evidence", failure);
        }
    }

    private static ConsumeResult rejectConsume(Connection connection, ApprovalRequest request,
                                               String code, String message, Instant now)
            throws SQLException {
        if (request != null) {
            PolicyDecisionRecord decision = findDecision(connection, request.decisionId());
            if (decision != null) {
                persistAudit(connection, request, decision, "CONSUME_REJECTED", code,
                        "system:approval-consumer", now);
            }
        }
        return ConsumeResult.denied(code, message);
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static RepositoryException constraint(String code, SQLException failure) {
        return new RepositoryException(code, "approval persistence was rejected", failure);
    }

    public enum CreateOutcome { CREATED, IDEMPOTENT, CONFLICT }

    public enum DirectDecisionOutcome { CREATED, IDEMPOTENT, CONFLICT }

    public record DirectDecisionResult(DirectDecisionOutcome outcome,
                                       PolicyDecisionRecord decision,
                                       RepositoryError error) {
        public DirectDecisionResult {
            outcome = Objects.requireNonNull(outcome);
            if (outcome != DirectDecisionOutcome.CONFLICT) {
                decision = Objects.requireNonNull(decision);
            }
        }
    }

    public record CreateResult(CreateOutcome outcome, ApprovalRequest request,
                               PolicyDecisionRecord decision, RepositoryError error) {
        public CreateResult {
            outcome = Objects.requireNonNull(outcome);
            if (outcome != CreateOutcome.CONFLICT) {
                request = Objects.requireNonNull(request);
                decision = Objects.requireNonNull(decision);
            }
        }
    }

    public record DecisionCommand(StableId decisionId, StableId organizationId, StableId runId,
                                  StableId agentInstanceId, String actionDigest, ApprovalEffect effect,
                                  String reason, String humanPrincipal, Instant now,
                                  String approverRole) {
        public DecisionCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionDigest = Objects.requireNonNull(actionDigest);
            effect = Objects.requireNonNull(effect);
            reason = Objects.requireNonNull(reason);
            humanPrincipal = Objects.requireNonNull(humanPrincipal);
            now = Objects.requireNonNull(now);
            approverRole = Objects.requireNonNull(approverRole);
        }

        public DecisionCommand(StableId decisionId, StableId organizationId, StableId runId,
                               StableId agentInstanceId, String actionDigest, ApprovalEffect effect,
                               String reason, String humanPrincipal, Instant now) {
            this(decisionId, organizationId, runId, agentInstanceId, actionDigest, effect,
                    reason, humanPrincipal, now, "local-owner");
        }
    }

    public enum DecisionOutcome { ALLOWED_ONCE, DENIED }

    public record DecisionResult(DecisionOutcome outcome, ApprovalRequest request,
                                 PolicyDecisionRecord decision, RepositoryError error) {
        private static DecisionResult rejected(String code, String message) {
            return new DecisionResult(DecisionOutcome.DENIED, null, null,
                    new RepositoryError(code, message));
        }
    }

    public record ConsumeCommand(StableId decisionId, StableId organizationId, StableId runId,
                                  StableId agentInstanceId, StableId actionId, String actionDigest,
                                  StableId delegationId, PolicySetRef policySet, String capability,
                                  ResourceSpaceRef resourceSpace, boolean approvalConsumerPresent,
                              Instant now, String identityChain, String resourceTarget,
                                  String requester, String requiredApproverRole,
                                  String parameterSummary) {
        public ConsumeCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionId = Objects.requireNonNull(actionId);
            actionDigest = Objects.requireNonNull(actionDigest);
            delegationId = Objects.requireNonNull(delegationId);
            policySet = Objects.requireNonNull(policySet);
            capability = Objects.requireNonNull(capability);
            resourceSpace = Objects.requireNonNull(resourceSpace);
            now = Objects.requireNonNull(now);
            identityChain = Objects.requireNonNull(identityChain);
            resourceTarget = Objects.requireNonNull(resourceTarget);
            requester = Objects.requireNonNull(requester);
            requiredApproverRole = Objects.requireNonNull(requiredApproverRole);
            if (parameterSummary != null && parameterSummary.length() > 2048) {
                throw new IllegalArgumentException("parameter summary is invalid");
            }
        }

        public ConsumeCommand(StableId decisionId, StableId organizationId, StableId runId,
                              StableId agentInstanceId, StableId actionId, String actionDigest,
                              StableId delegationId, PolicySetRef policySet, String capability,
                              ResourceSpaceRef resourceSpace, boolean approvalConsumerPresent,
                              Instant now) {
            this(decisionId, organizationId, runId, agentInstanceId, actionId, actionDigest,
                    delegationId, policySet, capability, resourceSpace, approvalConsumerPresent,
                    now, "legacy", "legacy.unknown", "legacy.unknown", "local-owner", null);
        }
    }

    public record RevocationCommand(StableId decisionId, StableId organizationId, StableId runId,
                                    String revokedBy, String reason, Instant now) {
        public RevocationCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            revokedBy = Objects.requireNonNull(revokedBy);
            reason = Objects.requireNonNull(reason);
            now = Objects.requireNonNull(now);
        }
    }

    public enum RevocationOutcome { REVOKED, IDEMPOTENT, DENIED }

    public record RevocationResult(RevocationOutcome outcome, ApprovalRequest request,
                                   RepositoryError error) {
        private static RevocationResult rejected(String code, String message) {
            return new RevocationResult(RevocationOutcome.DENIED, null,
                    new RepositoryError(code, message));
        }
    }

    public record Filter(StableId organizationId, StableId runId, RiskLevel risk,
                         ApprovalStatus status) {
    }

    public enum ConsumeOutcome { ALLOWED, DENIED }

    public record ConsumeResult(ConsumeOutcome outcome, String reasonCode, String message) {
        public ConsumeResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = Objects.requireNonNull(reasonCode);
            message = Objects.requireNonNull(message);
        }

        private static ConsumeResult denied(String code, String message) {
            return new ConsumeResult(ConsumeOutcome.DENIED, code, message);
        }
    }

    public record RepositoryError(String code, String message) {
        public RepositoryError {
            code = Objects.requireNonNull(code);
            message = Objects.requireNonNull(message);
        }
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
