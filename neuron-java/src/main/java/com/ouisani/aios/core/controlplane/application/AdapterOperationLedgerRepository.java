package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Durable fact source for the Agent Adapter Protocol v1 operation boundary.
 *
 * <p>The protocol can be exercised by an independent SDK before a Mission has
 * been created.  Such rows are deliberately marked {@code UNLINKED}; they are
 * not silently promoted to a canonical Run.  When the supplied Run and node
 * already exist in the canonical control plane, the start/cancel mutation and
 * its Timeline/Evidence bridge are committed in the same SQLite transaction.</p>
 */
public final class AdapterOperationLedgerRepository {

    private static final Gson JSON = new Gson();
    private static final java.lang.reflect.Type MAP_TYPE =
            new TypeToken<Map<String, Object>>() { }.getType();
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "secret", "secretref", "password", "apikey", "api_key", "authorization",
            "bearer", "access_token", "refresh_token", "private_key");

    private final SqliteConnectionFactory database;

    public AdapterOperationLedgerRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Commits a start request, adapter events and its optional canonical bridge atomically. */
    public StartWrite start(StartCommand command) {
        Objects.requireNonNull(command, "adapter start command must not be null");
        return SqliteTransaction.execute(database, connection -> startOnConnection(command, connection));
    }

    /** Commits cancellation, its adapter events and its optional canonical bridge atomically. */
    public CancelWrite cancel(CancelCommand command) {
        Objects.requireNonNull(command, "adapter cancel command must not be null");
        return SqliteTransaction.execute(database, connection -> cancelOnConnection(command, connection));
    }

    /** Reads a protocol Run by its complete scope; no process-local cache is consulted. */
    public RunSnapshot findRun(StableId organizationId, StableId runId, StableId executorId) {
        requireScope(organizationId, runId, executorId);
        return SqliteTransaction.execute(database, connection -> {
            RunSnapshot run = readRun(connection, runId);
            if (run == null) throw rejected(404, "RUN_NOT_FOUND",
                    "run is not known at this operation boundary");
            if (!organizationId.equals(run.organizationId())) {
                throw rejected(403, "ORGANIZATION_SCOPE_DENIED",
                        "run does not belong to the requested organization");
            }
            if (!executorId.equals(run.executorId())) {
                throw rejected(403, "EXECUTOR_SCOPE_DENIED",
                        "run does not belong to the requested executor");
            }
            return withEvents(connection, run);
        });
    }

    /** Returns the ordered, durable event page.  Cursor values are durable sequence offsets. */
    public EventPage events(StableId organizationId, StableId runId, StableId executorId,
                            long cursor) {
        requireScope(organizationId, runId, executorId);
        if (cursor < 0) throw rejected(400, "INVALID_CURSOR", "cursor sequence is invalid");
        return SqliteTransaction.execute(database, connection -> {
            RunSnapshot run = scopedRun(connection, organizationId, runId, executorId);
            List<Map<String, Object>> all = readEvents(connection, runId);
            List<Map<String, Object>> page = new ArrayList<>();
            for (Map<String, Object> event : all) {
                if (number(event.get("sequence"), "event sequence") > cursor) page.add(copy(event));
            }
            long last = all.isEmpty() ? cursor
                    : number(all.getLast().get("sequence"), "event sequence");
            return new EventPage(run, page, last);
        });
    }

    /**
     * Records a non-mutating protocol exchange (describe/register/health/events/result).
     * Request bodies are reduced to a digest; sensitive response fields are redacted before
     * persistence.  Result reads link back to the canonical start evidence when one exists.
     */
    public ExchangeWrite recordExchange(ExchangeCommand command) {
        Objects.requireNonNull(command, "adapter exchange must not be null");
        return SqliteTransaction.execute(database, connection -> exchangeOnConnection(command, connection));
    }

    public Map<String, Long> operationCounts() {
        return SqliteTransaction.execute(database, connection -> {
            Map<String, Long> counts = new TreeMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT operation, COUNT(*) FROM adapter_operation_ledger GROUP BY operation")) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) counts.put(rows.getString(1), rows.getLong(2));
                }
            }
            return Map.copyOf(counts);
        });
    }

    public long knownRunCount() {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM adapter_operation_run_facts");
                 ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        });
    }

    /** Reverse lookup used by Evidence/Replay consumers and regression tests. */
    public List<EvidenceLink> findEvidenceByOperation(StableId organizationId, StableId runId,
                                                       String operationId) {
        requireScope(organizationId, runId);
        requireText(operationId, "operationId");
        return SqliteTransaction.execute(database, connection -> {
            scopedOperation(connection, organizationId, runId, operationId);
            List<EvidenceLink> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT operation_id, evidence_id, organization_id, run_id, link_type, created_at
                      FROM adapter_operation_evidence_links
                     WHERE organization_id = ? AND run_id = ? AND operation_id = ?
                     ORDER BY created_at, evidence_id, link_type
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, operationId);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readEvidenceLink(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Reverse lookup from a canonical Evidence ID back to adapter operations. */
    public List<EvidenceLink> findOperationsByEvidence(StableId organizationId, StableId runId,
                                                        StableId evidenceId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(evidenceId, "evidence id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<EvidenceLink> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT operation_id, evidence_id, organization_id, run_id, link_type, created_at
                      FROM adapter_operation_evidence_links
                     WHERE organization_id = ? AND run_id = ? AND evidence_id = ?
                     ORDER BY created_at, operation_id, link_type
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, evidenceId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readEvidenceLink(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Reverse lookup from a canonical Action to every adapter operation that references it. */
    public List<OperationReference> findOperationsByAction(StableId organizationId,
                                                            StableId runId, StableId actionId) {
        return findOperationsByCanonicalReference(organizationId, runId, "action_id", actionId);
    }

    /** Reverse lookup from a canonical DelegationLease to adapter operations. */
    public List<OperationReference> findOperationsByDelegation(StableId organizationId,
                                                                StableId runId,
                                                                StableId delegationId) {
        return findOperationsByCanonicalReference(organizationId, runId,
                "delegation_id", delegationId);
    }

    /** Reverse lookup from a canonical PolicyDecision to adapter operations. */
    public List<OperationReference> findOperationsByPolicyDecision(StableId organizationId,
                                                                    StableId runId,
                                                                    StableId policyDecisionId) {
        return findOperationsByCanonicalReference(organizationId, runId,
                "policy_decision_id", policyDecisionId);
    }

    /** Reverse lookup from a canonical Approval to adapter operations. */
    public List<OperationReference> findOperationsByApproval(StableId organizationId,
                                                              StableId runId,
                                                              StableId approvalId) {
        return findOperationsByCanonicalReference(organizationId, runId,
                "approval_id", approvalId);
    }

    private List<OperationReference> findOperationsByCanonicalReference(StableId organizationId,
                                                                         StableId runId,
                                                                         String column,
                                                                         StableId referenceId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(referenceId, "canonical reference id must not be null");
        if (!Set.of("action_id", "delegation_id", "policy_decision_id", "approval_id")
                .contains(column)) {
            throw new IllegalArgumentException("unsupported canonical reference");
        }
        return SqliteTransaction.execute(database, connection -> {
            List<OperationReference> result = new ArrayList<>();
            String sql = """
                    SELECT operation_id, operation, organization_id, run_id, action_id,
                           action_digest, delegation_id, policy_decision_id, approval_id,
                           governance_context_status, governance_context_digest,
                           canonical_evidence_id
                      FROM adapter_operation_ledger
                     WHERE organization_id = ? AND run_id = ? AND %s = ?
                     ORDER BY created_at, operation_id
                    """.formatted(column);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, referenceId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new OperationReference(rows.getString("operation_id"),
                                rows.getString("operation"),
                                new StableId(rows.getString("organization_id")),
                                new StableId(rows.getString("run_id")),
                                nullableId(rows.getString("action_id")),
                                rows.getString("action_digest"),
                                nullableId(rows.getString("delegation_id")),
                                nullableId(rows.getString("policy_decision_id")),
                                nullableId(rows.getString("approval_id")),
                                rows.getString("governance_context_status"),
                                rows.getString("governance_context_digest"),
                                nullableId(rows.getString("canonical_evidence_id"))));
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    private StartWrite startOnConnection(StartCommand command, Connection connection)
            throws SQLException {
        OperationRow byKey = findOperationByIdempotency(connection, "start",
                command.organizationId(), command.runId(), command.idempotencyKey());
        if (byKey != null) return replayStart(byKey, command.semanticDigest());

        RunSnapshot existing = readRun(connection, command.runId());
        if (existing != null) {
            if (!command.organizationId().equals(existing.organizationId())
                    || !command.executorId().equals(existing.executorId())) {
                throw rejected(409, "RUN_SCOPE_CONFLICT", "run is already bound to another scope");
            }
            if (command.semanticDigest().equals(existing.startDigest())) {
                return new StartWrite(false, copy(existing.startResponse()),
                        existing.startOperationId(), existing.canonicalLinkStatus());
            }
            throw rejected(409, "IDEMPOTENCY_CONFLICT",
                    "run was already started with different input");
        }

        CanonicalLink link = resolveCanonicalLink(connection, command);
        String operationId = operationId("start", command.organizationId().value(),
                command.runId().value(), command.idempotencyKey());
        String evidenceId = link.linked() ? evidenceId(operationId) : null;
        insertOperation(connection, operationId, "start", command.requestId(), command.traceId(),
                context(command), command.idempotencyKey(), command.semanticDigest(), "COMPLETED",
                command.startResponse(), link, evidenceId, command.occurredAt());
        insertRun(connection, command, operationId, link, evidenceId);
        long sequence = 0;
        for (EventSpec event : command.events()) {
            sequence++;
            insertEvent(connection, operationId, command, sequence, event, command.occurredAt());
        }
        if (link.linked()) bridgeCanonical(connection, operationId, "start", command.startResponse(),
                command, link, evidenceId, command.occurredAt());
        return new StartWrite(true, copy(command.startResponse()), operationId,
                link.status());
    }

    private CancelWrite cancelOnConnection(CancelCommand command, Connection connection)
            throws SQLException {
        OperationRow byKey = findOperationByIdempotency(connection, "cancel",
                command.organizationId(), command.runId(), command.idempotencyKey());
        if (byKey != null) return replayCancel(byKey, command.semanticDigest());

        RunSnapshot run = scopedRun(connection, command.organizationId(), command.runId(),
                command.executorId());
        String operationId = operationId("cancel", command.organizationId().value(),
                command.runId().value(), command.idempotencyKey());
        CanonicalLink link = run.isCanonicalLinked()
                ? resolveCanonicalLink(connection, run.toStartCommand())
                : CanonicalLink.unlinked();
        String evidenceId = link.linked() ? evidenceId(operationId) : null;
        boolean terminal = Set.of("SUCCEEDED", "CANCELLED").contains(run.status());
        insertOperation(connection, operationId, "cancel", command.requestId(), command.traceId(),
                context(run), command.idempotencyKey(), command.semanticDigest(),
                "COMPLETED", command.response(), link, evidenceId, command.occurredAt());
        if (terminal) {
            if (link.linked()) {
                bridgeCanonical(connection, operationId, "cancel", command.response(),
                        run.toStartCommand(), link, evidenceId, command.occurredAt());
            }
            return new CancelWrite(true, copy(command.response()), operationId,
                    run.canonicalLinkStatus());
        }

        long sequence = readLastSequence(connection, command.runId());
        insertEvent(connection, operationId, run.toStartCommand(), ++sequence,
                new EventSpec("CANCEL_REQUESTED", "CANCELLING", "cancellation requested"),
                command.occurredAt());
        insertEvent(connection, operationId, run.toStartCommand(), ++sequence,
                new EventSpec("CANCEL_CONFIRMED", "CANCELLED", "cancellation confirmed"),
                command.occurredAt());
        String resultJson = JSON.toJson(command.result());
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE adapter_operation_run_facts
                   SET status = 'CANCELLED', result_json = ?, version = version + 1, updated_at = ?
                 WHERE run_id = ? AND organization_id = ? AND executor_id = ? AND version = ?
                """)) {
            statement.setString(1, resultJson);
            statement.setLong(2, command.occurredAt().toEpochMilli());
            statement.setString(3, command.runId().value());
            statement.setString(4, command.organizationId().value());
            statement.setString(5, command.executorId().value());
            statement.setLong(6, run.version());
            if (statement.executeUpdate() != 1) {
                throw rejected(409, "RUN_VERSION_CONFLICT", "run changed while cancellation was committed");
            }
        }
        if (link.linked()) {
            bridgeCanonical(connection, operationId, "cancel", command.response(),
                    run.toStartCommand(), link, evidenceId, command.occurredAt());
        }
        return new CancelWrite(true, copy(command.response()), operationId,
                run.canonicalLinkStatus());
    }

    private ExchangeWrite exchangeOnConnection(ExchangeCommand command, Connection connection)
            throws SQLException {
        String operationId = operationId(command.operation(), command.requestId(),
                command.organizationId() == null ? "" : command.organizationId().value(),
                command.runId() == null ? "" : command.runId().value());
        OperationRow existing = findOperation(connection, operationId);
        if (existing != null) {
            if (!existing.semanticDigest().equals(command.semanticDigest())) {
                throw rejected(409, "IDEMPOTENCY_CONFLICT",
                        "request id was reused with different input");
            }
            return new ExchangeWrite(false, operationId, parseMap(existing.responseJson()),
                    existing.canonicalLinkStatus());
        }
        CanonicalLink link = command.runId() == null ? CanonicalLink.notApplicable()
                : resolveCanonicalForExchange(connection, command);
        String evidenceId = null;
        StartCommand canonicalStart = null;
        CanonicalResult canonicalResult = null;
        if ("result".equals(command.operation()) && link.linked()) {
            RunSnapshot run = scopedRun(connection, command.organizationId(), command.runId(),
                    command.executorId());
            canonicalStart = run.toStartCommand();
            if (link.evidenceVerified()) {
                evidenceId = evidenceId(operationId);
                canonicalResult = findCanonicalResult(connection, canonicalStart, link,
                        command.response());
            } else {
                // Preserve the legacy result projection for rows that were
                // linked before a verified governance context existed.  It
                // is still not a verified Result evidence claim.
                evidenceId = run.canonicalEvidenceId();
            }
        }
        insertOperation(connection, operationId, command.operation(), command.requestId(),
                command.traceId(), context(command), command.requestId(),
                command.semanticDigest(), "RECORDED", command.response(), link, evidenceId,
                command.occurredAt());
        if (canonicalResult != null || ("result".equals(command.operation())
                && link.linked() && link.evidenceVerified())) {
            bridgeCanonicalResult(connection, operationId, command.response(), canonicalStart,
                    link, canonicalResult, evidenceId, command.occurredAt());
        }
        if (evidenceId != null) {
            insertEvidenceLink(connection, operationId, evidenceId, command.organizationId(),
                    command.runId(), "RESULT", command.occurredAt());
        }
        return new ExchangeWrite(true, operationId, copy(command.response()), link.status());
    }

    private StartWrite replayStart(OperationRow row, String digest) {
        if (!digest.equals(row.semanticDigest())) {
            throw rejected(409, "IDEMPOTENCY_CONFLICT", "idempotency key was reused with different input");
        }
        return new StartWrite(false, parseMap(row.responseJson()), row.operationId(),
                row.canonicalLinkStatus());
    }

    private CancelWrite replayCancel(OperationRow row, String digest) {
        if (!digest.equals(row.semanticDigest())) {
            throw rejected(409, "IDEMPOTENCY_CONFLICT", "idempotency key was reused with different input");
        }
        return new CancelWrite(false, parseMap(row.responseJson()), row.operationId(),
                row.canonicalLinkStatus());
    }

    private void insertOperation(Connection connection, String operationId, String operation,
                                 String requestId, String traceId, OperationContext context,
                                 String idempotencyKey, String semanticDigest, String status,
                                 Map<String, Object> response, CanonicalLink link,
                                 String evidenceId, Instant occurredAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO adapter_operation_ledger(
                    operation_id, operation, request_id, trace_id, organization_id, run_id,
                    executor_id, node_id, agent_profile_id, agent_instance_id, assignment_id,
                    lease_id, idempotency_key, semantic_digest, status, response_json,
                    canonical_link_status, canonical_run_id, canonical_node_id,
                    canonical_mission_id, canonical_evidence_id, governance_context_status,
                    action_id, action_digest, delegation_id, policy_decision_id, approval_id,
                    governance_context_digest, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, operationId);
            statement.setString(2, operation);
            statement.setString(3, requestId);
            nullable(statement, 4, traceId);
            nullable(statement, 5, context == null ? null : context.organizationId());
            nullable(statement, 6, context == null ? null : context.runId());
            nullable(statement, 7, context == null ? null : context.executorId());
            nullable(statement, 8, context == null ? null : context.nodeId());
            nullable(statement, 9, context == null ? null : context.agentProfileId());
            nullable(statement, 10, context == null ? null : context.agentInstanceId());
            nullable(statement, 11, context == null ? null : context.assignmentId());
            nullable(statement, 12, context == null ? null : context.leaseId());
            nullable(statement, 13, idempotencyKey);
            statement.setString(14, semanticDigest);
            statement.setString(15, status);
            statement.setString(16, JSON.toJson(sanitize(response)));
            statement.setString(17, link.status());
            nullable(statement, 18, link.canonicalRunId());
            nullable(statement, 19, link.canonicalNodeId());
            nullable(statement, 20, link.missionId());
            nullable(statement, 21, evidenceId);
            statement.setString(22, link.governanceContextStatus());
            CanonicalGovernanceContext governance = link.governanceContext();
            nullable(statement, 23, governance == null ? null : governance.actionId());
            nullable(statement, 24, governance == null ? null : governance.actionDigest());
            nullable(statement, 25, governance == null ? null : governance.delegationId());
            nullable(statement, 26, governance == null ? null : governance.policyDecisionId());
            nullable(statement, 27, governance == null ? null : governance.approvalId());
            nullable(statement, 28, governance == null ? null : governance.digest());
            statement.setLong(29, occurredAt.toEpochMilli());
            statement.setLong(30, occurredAt.toEpochMilli());
            statement.executeUpdate();
        }
    }

    private void insertRun(Connection connection, StartCommand command, String operationId,
                           CanonicalLink link, String evidenceId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO adapter_operation_run_facts(
                    run_id, organization_id, executor_id, node_id, agent_profile_id,
                    agent_instance_id, assignment_id, lease_id, resource_space_id, policy_set_id,
                    start_operation_id, start_digest, status, start_response_json, result_json,
                    canonical_link_status, canonical_run_id, canonical_node_id,
                    canonical_mission_id, canonical_evidence_id, governance_context_status,
                    action_id, action_digest, delegation_id, policy_decision_id, approval_id,
                    governance_context_digest, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?,
                        0, ?, ?)
                """)) {
            statement.setString(1, command.runId().value());
            statement.setString(2, command.organizationId().value());
            statement.setString(3, command.executorId().value());
            statement.setString(4, command.nodeId().value());
            statement.setString(5, command.agentProfileId().value());
            statement.setString(6, command.agentInstanceId().value());
            statement.setString(7, command.assignmentId().value());
            statement.setString(8, command.leaseId().value());
            statement.setString(9, command.resourceSpaceId().value());
            statement.setString(10, command.policySetId().value());
            statement.setString(11, operationId);
            statement.setString(12, command.semanticDigest());
            statement.setString(13, command.cancelMode() ? "RUNNING" : "SUCCEEDED");
            statement.setString(14, JSON.toJson(sanitize(command.startResponse())));
            if (command.result() == null) statement.setNull(15, Types.VARCHAR);
            else statement.setString(15, JSON.toJson(sanitize(command.result())));
            statement.setString(16, link.status());
            nullable(statement, 17, link.canonicalRunId());
            nullable(statement, 18, link.canonicalNodeId());
            nullable(statement, 19, link.missionId());
            nullable(statement, 20, evidenceId);
            statement.setString(21, link.governanceContextStatus());
            CanonicalGovernanceContext governance = link.governanceContext();
            nullable(statement, 22, governance == null ? null : governance.actionId());
            nullable(statement, 23, governance == null ? null : governance.actionDigest());
            nullable(statement, 24, governance == null ? null : governance.delegationId());
            nullable(statement, 25, governance == null ? null : governance.policyDecisionId());
            nullable(statement, 26, governance == null ? null : governance.approvalId());
            nullable(statement, 27, governance == null ? null : governance.digest());
            statement.setLong(28, command.occurredAt().toEpochMilli());
            statement.setLong(29, command.occurredAt().toEpochMilli());
            statement.executeUpdate();
        }
    }

    private void insertEvent(Connection connection, String operationId, StartCommand command,
                              long sequence, EventSpec event, Instant occurredAt) throws SQLException {
        String eventId = "event-" + hex(operationId + "|" + sequence);
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("schemaVersion", "1.0");
        value.put("eventId", eventId);
        value.put("type", "agent.adapter.event");
        value.put("sequence", sequence);
        value.put("timestamp", occurredAt.toString());
        value.put("traceId", "trace-event-" + hex(operationId + "|trace|" + sequence).substring(0, 16));
        value.put("organizationId", command.organizationId().value());
        value.put("executorId", command.executorId().value());
        value.put("agentProfileId", command.agentProfileId().value());
        value.put("agentInstanceId", command.agentInstanceId().value());
        value.put("resourceSpaceId", command.resourceSpaceId().value());
        value.put("runId", command.runId().value());
        value.put("nodeId", command.nodeId().value());
        value.put("payloadType", event.kind());
        value.put("state", event.state());
        CanonicalGovernanceContext governance = command.governanceContext();
        if (governance != null) {
            value.put("actionId", governance.actionId().value());
            value.put("actionDigest", governance.actionDigest());
            value.put("delegationId", governance.delegationId().value());
            value.put("policyDecisionId", governance.policyDecisionId().value());
            value.put("approvalId", governance.approvalId().value());
            value.put("governanceContextStatus", "VERIFIED");
            value.put("governanceContextDigest", governance.digest());
        }
        value.put("payload", Map.of("kind", event.kind(), "state", event.state(),
                "message", event.message()));
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO adapter_operation_event_facts(
                    event_id, operation_id, organization_id, run_id, executor_id,
                    sequence, event_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, eventId);
            statement.setString(2, operationId);
            statement.setString(3, command.organizationId().value());
            statement.setString(4, command.runId().value());
            statement.setString(5, command.executorId().value());
            statement.setLong(6, sequence);
            statement.setString(7, JSON.toJson(value));
            statement.setLong(8, occurredAt.toEpochMilli());
            statement.executeUpdate();
        }
    }

    private void bridgeCanonical(Connection connection, String operationId, String operation,
                                 Map<String, Object> response, StartCommand command,
                                 CanonicalLink link, String evidenceId, Instant occurredAt)
            throws SQLException {
        if (!link.linked() || evidenceId == null) return;
        long sequence = SqliteRunControlJournal.nextSequenceOnConnection(connection,
                command.organizationId(), command.runId());
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operationId", operationId);
        fields.put("operation", operation);
        fields.put("operationStatus", text(response.get("status"), "RECORDED"));
        fields.put("canonicalLinkStatus", link.identityVerified()
                ? "LINKED" : "LINKED_IDENTITY_GAP");
        fields.put("governanceContextStatus", link.governanceContextStatus());
        fields.put("evidenceId", evidenceId);
        fields.put("reasonCode", link.evidenceVerified()
                ? "ADAPTER_OPERATION_CONTEXT_VERIFIED"
                : link.identityVerified()
                ? "ADAPTER_OPERATION_CONTEXT_GAP" : "ADAPTER_IDENTITY_NOT_VERIFIED");
        CanonicalGovernanceContext governance = link.governanceContext();
        if (governance != null) {
            fields.put("actionId", governance.actionId().value());
            fields.put("actionDigest", governance.actionDigest());
            fields.put("delegationId", governance.delegationId().value());
            fields.put("policyDecisionId", governance.policyDecisionId().value());
            fields.put("approvalId", governance.approvalId().value());
            fields.put("governanceContextDigest", governance.digest());
        }
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("adapter-bridge-event-" + hex(operationId)),
                ControlPlaneEvent.Type.ERROR, sequence, occurredAt,
                "adapter-operation:" + operationId,
                new EventPayload.Data("adapter.operation", fields),
                command.organizationId(), link.verifiedExecutorId(), link.verifiedProfileId(),
                link.verifiedInstanceId(), link.resourceSpaceId(), link.missionId(),
                command.runId(), null, link.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(new StableId(evidenceId),
                command.organizationId(), command.runId(), null, null,
                governance == null ? null : governance.delegationId(),
                governance == null ? null : governance.policyDecisionId(),
                governance == null ? null : governance.approvalId(),
                governance == null ? null : governance.actionId(),
                null, null, "ADAPTER_OPERATION",
                link.evidenceVerified()
                        ? "v1 adapter operation linked to verified canonical governance context"
                        : link.identityVerified()
                        ? "v1 adapter operation linked to Run; canonical governance context is incomplete"
                        : "v1 adapter operation linked to Run; identity or lease proof is incomplete",
                occurredAt,
                link.evidenceVerified() ? EvidenceStatus.VERIFIED : EvidenceStatus.EVIDENCE_GAP,
                link.evidenceVerified() ? null
                        : link.identityVerified() ? "ADAPTER_OPERATION_CONTEXT_GAP" : "ADAPTER_IDENTITY_GAP");
        SqliteRunControlJournal.appendOnConnection(connection, event, evidence);
        insertEvidenceLink(connection, operationId, evidenceId, command.organizationId(),
                command.runId(), "OPERATION", occurredAt);
    }

    /**
     * Bridges a result operation only when the result id can be resolved to a
     * canonical execution_result_facts row with the same verified identity
     * and authorization references.  A missing/mismatched result remains an
     * explicit Evidence gap; the adapter response is never treated as proof.
     */
    private void bridgeCanonicalResult(Connection connection, String operationId,
                                       Map<String, Object> response, StartCommand command,
                                       CanonicalLink link, CanonicalResult result,
                                       String evidenceId, Instant occurredAt) throws SQLException {
        if (!link.linked() || evidenceId == null || command == null) return;
        CanonicalGovernanceContext governance = link.governanceContext();
        if (governance == null) return;
        long sequence = SqliteRunControlJournal.nextSequenceOnConnection(connection,
                command.organizationId(), command.runId());
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operationId", operationId);
        fields.put("operation", "result");
        fields.put("operationStatus", text(response.get("status"), "RECORDED"));
        fields.put("canonicalLinkStatus", "LINKED");
        fields.put("governanceContextStatus", "VERIFIED");
        fields.put("evidenceId", evidenceId);
        fields.put("actionId", governance.actionId().value());
        fields.put("actionDigest", governance.actionDigest());
        fields.put("delegationId", governance.delegationId().value());
        fields.put("policyDecisionId", governance.policyDecisionId().value());
        fields.put("approvalId", governance.approvalId().value());
        fields.put("governanceContextDigest", governance.digest());
        StableId routeDecisionId = canonicalRouteDecision(connection, command, governance);
        if (routeDecisionId != null) fields.put("routeDecisionId", routeDecisionId.value());
        fields.put("reasonCode", result == null
                ? "ADAPTER_RESULT_NOT_VERIFIED" : "ADAPTER_RESULT_VERIFIED");
        if (result != null) fields.put("resultId", result.resultId().value());
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("adapter-result-bridge-event-" + hex(operationId)),
                ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT, sequence, occurredAt,
                "adapter-operation:" + operationId,
                new EventPayload.Data("adapter.operation.result", fields),
                command.organizationId(), link.verifiedExecutorId(), link.verifiedProfileId(),
                link.verifiedInstanceId(), link.resourceSpaceId(), link.missionId(),
                command.runId(), command.nodeId(), link.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(new StableId(evidenceId),
                command.organizationId(), command.runId(), null, routeDecisionId,
                governance.delegationId(), governance.policyDecisionId(), governance.approvalId(),
                governance.actionId(), null, null, "ADAPTER_RESULT",
                result == null ? "v1 adapter result is not linked to a canonical Result fact"
                        : "v1 adapter result linked to canonical Result fact",
                occurredAt, result == null ? EvidenceStatus.EVIDENCE_GAP : EvidenceStatus.VERIFIED,
                result == null ? "ADAPTER_RESULT_NOT_VERIFIED" : null,
                result == null ? null : result.resultId());
        SqliteRunControlJournal.appendOnConnection(connection, event, evidence);
    }

    private static StableId canonicalRouteDecision(Connection connection, StartCommand command,
                                                   CanonicalGovernanceContext governance)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT route_decision_id
                  FROM execution_action_facts
                 WHERE action_id = ? AND organization_id = ? AND run_id = ?
                   AND action_digest = ?
                """)) {
            statement.setString(1, governance.actionId().value());
            statement.setString(2, command.organizationId().value());
            statement.setString(3, command.runId().value());
            statement.setString(4, governance.actionDigest());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new StableId(rows.getString(1)) : null;
            }
        }
    }

    private static CanonicalResult findCanonicalResult(Connection connection,
                                                        StartCommand command,
                                                        CanonicalLink link,
                                                        Map<String, Object> response)
            throws SQLException {
        StableId resultId = responseResultId(response);
        CanonicalGovernanceContext governance = link.governanceContext();
        if (governance == null) return null;
        String scope = """
                 WHERE result.organization_id = ? AND result.run_id = ?
                   AND result.node_id = ? AND result.delegation_id = ?
                   AND result.policy_decision_id = ? AND result.action_id = ?
                   AND result.agent_instance_id = ? AND result.executor_id = ?
                   AND result.approval_id = ?
                """;
        if (resultId != null) {
            try (PreparedStatement statement = connection.prepareStatement("""
                SELECT result.result_id
                  FROM execution_result_facts result
                  JOIN execution_action_facts action
                    ON action.action_id = result.action_id
                   AND action.organization_id = result.organization_id
                   AND action.run_id = result.run_id
                 WHERE result.result_id = ? AND result.organization_id = ? AND result.run_id = ?
                   AND result.node_id = ? AND result.delegation_id = ?
                   AND result.policy_decision_id = ? AND result.action_id = ?
                   AND result.agent_instance_id = ? AND result.executor_id = ?
                   AND result.approval_id = ? AND action.action_digest = ?
                    """)) {
                statement.setString(1, resultId.value());
                bindResultScope(statement, 2, command, governance);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? new CanonicalResult(resultId) : null;
                }
            }
        }
        // A result response is a read operation and need not echo a result
        // reference.  Resolve it from canonical facts only when exactly one
        // result matches the complete verified scope; ambiguity remains an
        // explicit evidence gap rather than a guessed lineage link.
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT result.result_id FROM execution_result_facts result"
                        + " JOIN execution_action_facts action"
                        + " ON action.action_id = result.action_id"
                        + " AND action.organization_id = result.organization_id"
                        + " AND action.run_id = result.run_id"
                        + scope
                        + " AND action.action_digest = ?"
                        + " ORDER BY result.observed_at DESC, result.result_id DESC LIMIT 2")) {
            bindResultScope(statement, 1, command, governance);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                StableId candidate = new StableId(rows.getString(1));
                if (rows.next()) return null;
                return new CanonicalResult(candidate);
            }
        }
    }

    private static void bindResultScope(PreparedStatement statement, int index,
                                        StartCommand command,
                                        CanonicalGovernanceContext governance)
            throws SQLException {
        statement.setString(index, command.organizationId().value());
        statement.setString(index + 1, command.runId().value());
        statement.setString(index + 2, command.nodeId().value());
        statement.setString(index + 3, governance.delegationId().value());
        statement.setString(index + 4, governance.policyDecisionId().value());
        statement.setString(index + 5, governance.actionId().value());
        statement.setString(index + 6, command.agentInstanceId().value());
        statement.setString(index + 7, command.executorId().value());
        statement.setString(index + 8, governance.approvalId().value());
        statement.setString(index + 9, governance.actionDigest());
    }

    private static StableId responseResultId(Map<String, Object> response) {
        Object raw = response.get("resultId");
        if (!(raw instanceof String value)
                || !value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) return null;
        return new StableId(value);
    }

    private void insertEvidenceLink(Connection connection, String operationId, String evidenceId,
                                    StableId organizationId, StableId runId, String linkType,
                                    Instant createdAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT OR IGNORE INTO adapter_operation_evidence_links(
                    operation_id, evidence_id, organization_id, run_id, link_type, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, operationId);
            statement.setString(2, evidenceId);
            statement.setString(3, organizationId.value());
            statement.setString(4, runId.value());
            statement.setString(5, linkType);
            statement.setLong(6, createdAt.toEpochMilli());
            statement.executeUpdate();
        }
    }

    private CanonicalLink resolveCanonicalLink(Connection connection, StartCommand command)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run.organization_id, run.mission_id, mission.resource_space_id,
                       mission.policy_set_id
                  FROM control_plane_runs run
                  JOIN mission_specs mission ON mission.mission_id = run.mission_id
                 WHERE run.run_id = ?
                """)) {
            statement.setString(1, command.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    if (command.governanceContext() != null) {
                        throw rejected(422, "CANONICAL_RUN_REQUIRED",
                                "verified governance context requires an existing canonical Run");
                    }
                    return CanonicalLink.unlinked();
                }
                StableId organizationId = new StableId(rows.getString("organization_id"));
                if (!organizationId.equals(command.organizationId())) {
                    throw rejected(403, "ORGANIZATION_SCOPE_DENIED",
                            "canonical Run belongs to another organization");
                }
                StableId missionId = new StableId(rows.getString("mission_id"));
                StableId resourceSpaceId = new StableId(rows.getString("resource_space_id"));
                StableId policySetId = new StableId(rows.getString("policy_set_id"));
                if (!resourceSpaceId.equals(command.resourceSpaceId())
                        || !policySetId.equals(command.policySetId())) {
                    throw rejected(422, "CANONICAL_CONTEXT_MISMATCH",
                            "adapter resource or policy scope does not match the canonical Run");
                }
                if (!nodeExists(connection, command.organizationId(), command.runId(), command.nodeId())) {
                    throw rejected(422, "CANONICAL_NODE_NOT_FOUND",
                            "adapter node is not part of the canonical Run");
                }
                IdentityProof proof = identityProof(connection, command);
                if (command.governanceContext() != null) {
                    verifyGovernanceContext(connection, command, proof);
                }
                String governanceStatus = command.governanceContext() == null
                        ? "EVIDENCE_GAP" : "VERIFIED";
                return new CanonicalLink("LINKED", command.runId().value(), command.nodeId().value(),
                        missionId, resourceSpaceId, policySetId, proof.executorId(),
                        proof.profileId(), proof.instanceId(), proof.complete(),
                        command.governanceContext(), governanceStatus);
            }
        }
    }

    /**
     * Resolves all four canonical authorization facts on the caller-owned
     * transaction.  A supplied context is never accepted as a mere set of
     * strings: every row and every binding must match the operation scope.
     */
    private static void verifyGovernanceContext(Connection connection, StartCommand command,
                                                IdentityProof identity) throws SQLException {
        CanonicalGovernanceContext context = command.governanceContext();
        if (context == null) return;
        if (!identity.complete()) {
            throw rejected(422, "CANONICAL_IDENTITY_NOT_VERIFIED",
                    "canonical AgentInstance and active lease cannot be verified");
        }

        verifyAction(connection, command, context);
        verifyDelegationChain(connection, command, context);
        PolicyFact policy = verifyPolicyDecision(connection, command, context);
        verifyApproval(connection, command, context, policy);
    }

    private static void verifyAction(Connection connection, StartCommand command,
                                     CanonicalGovernanceContext context) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, node_run_id, agent_instance_id, executor_id,
                       delegation_id, policy_decision_id, approval_id, action_digest, state
                  FROM action_ledger
                 WHERE action_id = ?
                """)) {
            statement.setString(1, context.actionId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw rejected(422, "CANONICAL_ACTION_NOT_FOUND",
                            "canonical Action is not present");
                }
                if (!command.organizationId().value().equals(rows.getString("organization_id"))
                        || !command.runId().value().equals(rows.getString("run_id"))
                        || !command.nodeId().value().equals(rows.getString("node_run_id"))
                        || !command.agentInstanceId().value().equals(rows.getString("agent_instance_id"))
                        || !command.executorId().value().equals(rows.getString("executor_id"))) {
                    throw rejected(403, "CANONICAL_ACTION_SCOPE_DENIED",
                            "canonical Action does not belong to the operation scope");
                }
                if (!context.actionDigest().equals(rows.getString("action_digest"))) {
                    throw rejected(409, "CANONICAL_ACTION_DIGEST_MISMATCH",
                            "canonical Action digest does not match the operation context");
                }
                if (!context.delegationId().value().equals(rows.getString("delegation_id"))
                        || !context.policyDecisionId().value().equals(rows.getString("policy_decision_id"))
                        || !context.approvalId().value().equals(rows.getString("approval_id"))) {
                    throw rejected(422, "CANONICAL_ACTION_BINDING_MISMATCH",
                            "canonical Action authorization references do not match");
                }
                String state = rows.getString("state");
                if (!Set.of("EXECUTING", "COMPLETED", "FAILED", "CANCELLED").contains(state)) {
                    throw rejected(409, "CANONICAL_ACTION_NOT_VERIFIABLE",
                            "canonical Action is not in a verifiable state");
                }
            }
        }
    }

    private static void verifyDelegationChain(Connection connection, StartCommand command,
                                               CanonicalGovernanceContext context) throws SQLException {
        Set<String> visited = new java.util.HashSet<>();
        StableId current = context.delegationId();
        DelegationFact child = null;
        int depth = 0;
        while (current != null) {
            if (!visited.add(current.value()) || ++depth > 64) {
                throw rejected(422, "CANONICAL_DELEGATION_CHAIN_INVALID",
                        "canonical delegation parent chain is cyclic or too deep");
            }
            DelegationFact fact = delegation(connection, current);
            if (fact == null) {
                throw rejected(422, "CANONICAL_DELEGATION_NOT_FOUND",
                        "canonical DelegationLease is not present");
            }
            if (!command.organizationId().equals(fact.organizationId())
                    || !command.runId().equals(fact.runId())
                    || !command.resourceSpaceId().equals(fact.resourceSpaceId())) {
                throw rejected(403, "CANONICAL_DELEGATION_SCOPE_DENIED",
                        "canonical DelegationLease does not belong to the operation scope");
            }
            if (!"ACTIVE".equals(fact.status())
                    || command.occurredAt().isBefore(fact.issuedAt())
                    || !command.occurredAt().isBefore(fact.expiresAt())) {
                throw rejected(403, "CANONICAL_DELEGATION_NOT_ACTIVE",
                        "canonical DelegationLease is not active at the operation time");
            }
            if (child == null) {
                if (!command.agentInstanceId().equals(fact.delegateeAgentInstanceId())) {
                    throw rejected(403, "CANONICAL_DELEGATION_IDENTITY_MISMATCH",
                            "canonical DelegationLease delegatee is not the operation AgentInstance");
                }
            } else if (!child.delegatorAgentInstanceId().equals(fact.delegateeAgentInstanceId())) {
                throw rejected(422, "CANONICAL_DELEGATION_CHAIN_INVALID",
                        "canonical delegation parent does not authorize its child");
            }
            child = fact;
            current = fact.parentDelegationId();
        }
    }

    private static PolicyFact verifyPolicyDecision(Connection connection, StartCommand command,
                                                   CanonicalGovernanceContext context) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, agent_instance_id, delegation_id, policy_set_id,
                       policy_version, resource_space_id, action_digest, effect, rule_id,
                       expires_at, decided_at
                  FROM policy_decisions
                 WHERE decision_id = ?
                """)) {
            statement.setString(1, context.policyDecisionId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw rejected(422, "CANONICAL_POLICY_DECISION_NOT_FOUND",
                            "canonical PolicyDecision is not present");
                }
                PolicyFact fact = new PolicyFact(new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        new StableId(rows.getString("agent_instance_id")),
                        new StableId(rows.getString("delegation_id")),
                        new StableId(rows.getString("policy_set_id")), rows.getLong("policy_version"),
                        new StableId(rows.getString("resource_space_id")),
                        rows.getString("action_digest"), rows.getString("effect"),
                        rows.getString("rule_id"), Instant.ofEpochMilli(rows.getLong("expires_at")),
                        rows.getObject("decided_at") == null ? null
                                : Instant.ofEpochMilli(rows.getLong("decided_at")));
                if (!command.organizationId().equals(fact.organizationId())
                        || !command.runId().equals(fact.runId())
                        || !command.agentInstanceId().equals(fact.agentInstanceId())
                        || !context.delegationId().equals(fact.delegationId())
                        || !command.policySetId().equals(fact.policySetId())
                        || !command.resourceSpaceId().equals(fact.resourceSpaceId())
                        || !context.actionDigest().equals(fact.actionDigest())) {
                    throw rejected(403, "CANONICAL_POLICY_SCOPE_DENIED",
                            "canonical PolicyDecision does not match the operation scope");
                }
                if (!"ALLOW_ONCE".equals(fact.effect()) || fact.decidedAt() == null
                        || !command.occurredAt().isBefore(fact.expiresAt())) {
                    throw rejected(403, "CANONICAL_POLICY_NOT_ACTIVE",
                            "canonical PolicyDecision is not an active allow decision");
                }
                return fact;
            }
        }
    }

    private static void verifyApproval(Connection connection, StartCommand command,
                                       CanonicalGovernanceContext context, PolicyFact policy)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, agent_instance_id, action_id, action_digest,
                       status, expires_at, policy_set_id, policy_version, rule_id
                  FROM approval_requests
                 WHERE decision_id = ?
                """)) {
            statement.setString(1, context.approvalId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw rejected(422, "CANONICAL_APPROVAL_NOT_FOUND",
                            "canonical ApprovalRequest is not present");
                }
                if (!command.organizationId().value().equals(rows.getString("organization_id"))
                        || !command.runId().value().equals(rows.getString("run_id"))
                        || !command.agentInstanceId().value().equals(rows.getString("agent_instance_id"))
                        || !context.actionId().value().equals(rows.getString("action_id"))
                        || !context.actionDigest().equals(rows.getString("action_digest"))
                        || !command.policySetId().value().equals(rows.getString("policy_set_id"))
                        || rows.getLong("policy_version") != policy.policyVersion()
                        || !Objects.equals(rows.getString("rule_id"), policy.ruleId())) {
                    throw rejected(403, "CANONICAL_APPROVAL_SCOPE_DENIED",
                            "canonical ApprovalRequest does not match the operation scope");
                }
                String status = rows.getString("status");
                if (!("ALLOWED_ONCE".equals(status) || "CONSUMED".equals(status))
                        || !command.occurredAt().isBefore(Instant.ofEpochMilli(rows.getLong("expires_at")))) {
                    throw rejected(403, "CANONICAL_APPROVAL_NOT_ACTIVE",
                            "canonical ApprovalRequest is not an active allow-once grant");
                }
            }
        }
    }

    private static DelegationFact delegation(Connection connection, StableId delegationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, parent_delegation_id,
                       delegator_agent_instance_id, delegatee_agent_instance_id,
                       resource_space_id, status, issued_at, expires_at
                  FROM delegation_leases
                 WHERE delegation_id = ?
                """)) {
            statement.setString(1, delegationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new DelegationFact(new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        rows.getString("parent_delegation_id") == null ? null
                                : new StableId(rows.getString("parent_delegation_id")),
                        new StableId(rows.getString("delegator_agent_instance_id")),
                        new StableId(rows.getString("delegatee_agent_instance_id")),
                        new StableId(rows.getString("resource_space_id")), rows.getString("status"),
                        Instant.ofEpochMilli(rows.getLong("issued_at")),
                        Instant.ofEpochMilli(rows.getLong("expires_at")));
            }
        }
    }

    private CanonicalLink resolveCanonicalForExchange(Connection connection, ExchangeCommand command)
            throws SQLException {
        if (command.runId() == null) return CanonicalLink.notApplicable();
        RunSnapshot run = readRun(connection, command.runId());
        if (run != null) {
            if (command.organizationId() == null
                    || !command.organizationId().equals(run.organizationId())) {
                throw rejected(403, "ORGANIZATION_SCOPE_DENIED",
                        "operation does not belong to the requested organization");
            }
            if (command.executorId() == null || !command.executorId().equals(run.executorId())) {
                throw rejected(403, "EXECUTOR_SCOPE_DENIED",
                        "operation does not belong to the requested executor");
            }
            return run.link();
        }
        return CanonicalLink.unlinked();
    }

    private static OperationContext context(StartCommand command) {
        return new OperationContext(command.organizationId(), command.runId(), command.executorId(),
                command.nodeId(), command.agentProfileId(), command.agentInstanceId(),
                command.assignmentId(), command.leaseId());
    }

    private static OperationContext context(RunSnapshot run) {
        return new OperationContext(run.organizationId(), run.runId(), run.executorId(),
                run.nodeId(), run.agentProfileId(), run.agentInstanceId(),
                run.assignmentId(), run.leaseId());
    }

    private static OperationContext context(ExchangeCommand command) {
        return new OperationContext(command.organizationId(), command.runId(), command.executorId(),
                null, null, null, null, null);
    }

    private static IdentityProof identityProof(Connection connection, StartCommand command)
            throws SQLException {
        StableId profile = null;
        StableId instance = null;
        StableId executor = null;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT agent_instance_id, agent_profile_id, executor_id
                  FROM agent_instances
                 WHERE agent_instance_id = ? AND run_id = ? AND node_id = ?
                   AND agent_profile_id = ? AND executor_id = ?
                """)) {
            statement.setString(1, command.agentInstanceId().value());
            statement.setString(2, command.runId().value());
            statement.setString(3, command.nodeId().value());
            statement.setString(4, command.agentProfileId().value());
            statement.setString(5, command.executorId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    instance = new StableId(rows.getString(1));
                    profile = new StableId(rows.getString(2));
                    executor = new StableId(rows.getString(3));
                }
            }
        }
        if (instance == null) return new IdentityProof(null, null, null, false);
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1
                  FROM runtime_execution_lease_facts
                 WHERE lease_id = ? AND organization_id = ? AND run_id = ? AND node_id = ?
                   AND agent_instance_id = ? AND status IN ('ISSUED', 'ACTIVE')
                """)) {
            statement.setString(1, command.leaseId().value());
            statement.setString(2, command.organizationId().value());
            statement.setString(3, command.runId().value());
            statement.setString(4, command.nodeId().value());
            statement.setString(5, command.agentInstanceId().value());
            try (ResultSet rows = statement.executeQuery()) {
                return new IdentityProof(executor, profile, instance, rows.next());
            }
        }
    }

    private static boolean nodeExists(Connection connection, StableId organizationId,
                                      StableId runId, StableId nodeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM run_nodes node
                 JOIN control_plane_runs run ON run.run_id = node.run_id
                WHERE run.organization_id = ? AND node.run_id = ? AND node.node_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static RunSnapshot scopedRun(Connection connection, StableId organizationId,
                                         StableId runId, StableId executorId) throws SQLException {
        RunSnapshot run = readRun(connection, runId);
        if (run == null) throw rejected(404, "RUN_NOT_FOUND",
                "run is not known at this operation boundary");
        if (!organizationId.equals(run.organizationId())) {
            throw rejected(403, "ORGANIZATION_SCOPE_DENIED",
                    "run does not belong to the requested organization");
        }
        if (!executorId.equals(run.executorId())) {
            throw rejected(403, "EXECUTOR_SCOPE_DENIED",
                    "run does not belong to the requested executor");
        }
        return withEvents(connection, run);
    }

    private static OperationRow scopedOperation(Connection connection, StableId organizationId,
                                                StableId runId, String operationId)
            throws SQLException {
        OperationRow row = findOperation(connection, operationId);
        if (row == null) throw rejected(404, "OPERATION_NOT_FOUND", "operation is not known");
        if (!organizationId.value().equals(row.organizationId())
                || !runId.value().equals(row.runId())) {
            throw rejected(403, "ORGANIZATION_SCOPE_DENIED",
                    "operation does not belong to the requested scope");
        }
        return row;
    }

    private static RunSnapshot readRun(Connection connection, StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run_id, organization_id, executor_id, node_id, agent_profile_id,
                       agent_instance_id, assignment_id, lease_id, resource_space_id, policy_set_id,
                       start_operation_id, start_digest, status, start_response_json, result_json,
                       canonical_link_status, canonical_run_id, canonical_node_id,
                       canonical_mission_id, canonical_evidence_id, governance_context_status,
                       action_id, action_digest, delegation_id, policy_decision_id, approval_id,
                       governance_context_digest, version, created_at, updated_at
                  FROM adapter_operation_run_facts WHERE run_id = ?
                """)) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new RunSnapshot(new StableId(rows.getString("run_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("executor_id")),
                        new StableId(rows.getString("node_id")),
                        new StableId(rows.getString("agent_profile_id")),
                        new StableId(rows.getString("agent_instance_id")),
                        new StableId(rows.getString("assignment_id")),
                        new StableId(rows.getString("lease_id")),
                        new StableId(rows.getString("resource_space_id")),
                        new StableId(rows.getString("policy_set_id")),
                        rows.getString("start_operation_id"), rows.getString("start_digest"),
                        rows.getString("status"), parseMap(rows.getString("start_response_json")),
                        parseNullableMap(rows.getString("result_json")),
                         rows.getString("canonical_link_status"), rows.getString("canonical_run_id"),
                         rows.getString("canonical_node_id"), rows.getString("canonical_mission_id"),
                         rows.getString("canonical_evidence_id"),
                         governanceContext(rows.getString("governance_context_status"),
                                 rows.getString("action_id"), rows.getString("action_digest"),
                                 rows.getString("delegation_id"),
                                 rows.getString("policy_decision_id"), rows.getString("approval_id"),
                                 rows.getString("governance_context_digest")),
                         rows.getString("governance_context_status"), rows.getLong("version"),
                         rows.getLong("created_at"), rows.getLong("updated_at"), List.of());
            }
        }
    }

    private static RunSnapshot withEvents(Connection connection, RunSnapshot run) throws SQLException {
        return new RunSnapshot(run.runId(), run.organizationId(), run.executorId(), run.nodeId(),
                run.agentProfileId(), run.agentInstanceId(), run.assignmentId(), run.leaseId(),
                run.resourceSpaceId(), run.policySetId(), run.startOperationId(), run.startDigest(),
                run.status(), run.startResponse(), run.result(), run.canonicalLinkStatus(),
                run.canonicalRunId(), run.canonicalNodeId(), run.canonicalMissionId(),
                run.canonicalEvidenceId(), run.governanceContext(), run.governanceContextStatus(),
                run.version(), run.createdAt(), run.updatedAt(), readEvents(connection, run.runId()));
    }

    private static List<Map<String, Object>> readEvents(Connection connection, StableId runId)
            throws SQLException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT event_json FROM adapter_operation_event_facts
                 WHERE run_id = ? ORDER BY sequence, event_id
                """)) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(parseMap(rows.getString(1)));
            }
        }
        return List.copyOf(result);
    }

    private static long readLastSequence(Connection connection, StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) FROM adapter_operation_event_facts WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        }
    }

    private static OperationRow findOperationByIdempotency(Connection connection, String operation,
                                                            StableId organizationId, StableId runId,
                                                            String idempotencyKey) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id, operation, request_id, trace_id, organization_id, run_id,
                       semantic_digest, response_json, canonical_link_status,
                       action_id, action_digest, delegation_id, policy_decision_id, approval_id,
                       governance_context_status, governance_context_digest
                  FROM adapter_operation_ledger
                 WHERE operation = ? AND organization_id = ? AND run_id = ?
                   AND idempotency_key = ?
                """)) {
            statement.setString(1, operation);
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            statement.setString(4, idempotencyKey);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readOperation(rows) : null;
            }
        }
    }

    private static OperationRow findOperation(Connection connection, String operationId)
            throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id, operation, request_id, trace_id, organization_id, run_id,
                       semantic_digest, response_json, canonical_link_status,
                       action_id, action_digest, delegation_id, policy_decision_id, approval_id,
                       governance_context_status, governance_context_digest
                  FROM adapter_operation_ledger WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readOperation(rows) : null;
            }
        }
    }

    private static OperationRow readOperation(ResultSet rows) throws SQLException {
        return new OperationRow(rows.getString("operation_id"), rows.getString("operation"),
                rows.getString("request_id"), rows.getString("trace_id"),
                rows.getString("organization_id"), rows.getString("run_id"),
                rows.getString("semantic_digest"), rows.getString("response_json"),
                rows.getString("canonical_link_status"),
                nullableId(rows.getString("action_id")),
                rows.getString("action_digest"),
                nullableId(rows.getString("delegation_id")),
                nullableId(rows.getString("policy_decision_id")),
                nullableId(rows.getString("approval_id")),
                rows.getString("governance_context_status"),
                rows.getString("governance_context_digest"));
    }

    private static EvidenceLink readEvidenceLink(ResultSet rows) throws SQLException {
        return new EvidenceLink(rows.getString("operation_id"),
                new StableId(rows.getString("evidence_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")), rows.getString("link_type"),
                Instant.ofEpochMilli(rows.getLong("created_at")));
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
    }

    private static void requireScope(StableId organizationId, StableId runId, StableId executorId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(executorId, "executor id must not be null");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(name + " must not be blank or padded");
        }
    }

    private static String normalizedGovernanceStatus(String status,
                                                     CanonicalGovernanceContext context) {
        String value = status == null ? "NOT_SUPPLIED" : status;
        if (!Set.of("NOT_SUPPLIED", "VERIFIED", "EVIDENCE_GAP").contains(value)) {
            throw new IllegalArgumentException("unknown governance context status");
        }
        // A durable row with a VERIFIED flag but without all four references is
        // corrupt/incomplete.  Never let that storage defect become a verified
        // authorization claim when it is read after a restart.
        return "VERIFIED".equals(value) && context == null ? "EVIDENCE_GAP" : value;
    }

    private static CanonicalGovernanceContext governanceContext(
            String status, String actionId, String actionDigest, String delegationId,
            String policyDecisionId, String approvalId, String contextDigest) {
        if (actionId == null && delegationId == null && policyDecisionId == null
                && approvalId == null && contextDigest == null) return null;
        if (actionId == null || actionDigest == null || delegationId == null
                || policyDecisionId == null
                || approvalId == null || contextDigest == null) return null;
        CanonicalGovernanceContext context = new CanonicalGovernanceContext(
                new StableId(actionId), actionDigest,
                new StableId(delegationId), new StableId(policyDecisionId),
                new StableId(approvalId));
        return context.digest().equals(contextDigest) ? context : null;
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        nullable(statement, index, value == null ? null : value.value());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static String operationId(String operation, String first, String second, String third) {
        return "adapter-op-" + hex(operation + "|" + first + "|" + second + "|" + third);
    }

    private static String evidenceId(String operationId) {
        return "adapter-evidence-" + hex(operationId);
    }

    private static String hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static long number(Object value, String name) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                || number.doubleValue() < 0 || number.doubleValue() != Math.rint(number.doubleValue())) {
            throw rejected(400, "INVALID_" + name.toUpperCase().replace(' ', '_'),
                    name + " is invalid");
        }
        return number.longValue();
    }

    private static String text(Object value, String fallback) {
        return value instanceof String text && !text.isBlank() ? text : fallback;
    }

    private static Map<String, Object> parseMap(String value) {
        if (value == null || value.isBlank()) return Map.of();
        Map<String, Object> parsed = JSON.fromJson(value, MAP_TYPE);
        return parsed == null ? Map.of() : copy(parsed);
    }

    private static Map<String, Object> parseNullableMap(String value) {
        return value == null ? null : parseMap(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copy(Map<String, Object> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : value.entrySet()) {
            Object item = entry.getValue();
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> nested = new LinkedHashMap<>();
                for (Map.Entry<?, ?> nestedEntry : map.entrySet()) {
                    if (nestedEntry.getKey() instanceof String key) nested.put(key, nestedEntry.getValue());
                }
                result.put(entry.getKey(), copy(nested));
            } else if (item instanceof List<?> list) {
                List<Object> nested = new ArrayList<>();
                for (Object child : list) {
                    nested.add(child instanceof Map<?, ?> mapChild ? copy(stringMap(mapChild)) : child);
                }
                result.put(entry.getKey(), List.copyOf(nested));
            } else {
                result.put(entry.getKey(), item);
            }
        }
        return result;
    }

    private static Map<String, Object> stringMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() instanceof String key) result.put(key, entry.getValue());
        }
        return result;
    }

    private static Map<String, Object> sanitize(Map<String, Object> value) {
        return sanitizeMap(value);
    }

    private static Map<String, Object> sanitizeMap(Map<?, ?> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : value.entrySet()) {
            if (!(entry.getKey() instanceof String key)) continue;
            String normalized = key.toLowerCase().replace('-', '_');
            if (SENSITIVE_KEYS.contains(normalized)) {
                result.put(key, "[REDACTED]");
                continue;
            }
            Object child = entry.getValue();
            if (child instanceof Map<?, ?> map) result.put(key, sanitizeMap(map));
            else if (child instanceof List<?> list) {
                List<Object> sanitized = new ArrayList<>();
                for (Object item : list) {
                    sanitized.add(item instanceof Map<?, ?> mapItem ? sanitizeMap(mapItem) : item);
                }
                result.put(key, List.copyOf(sanitized));
            } else result.put(key, child);
        }
        return result;
    }

    private static Rejected rejected(int status, String code, String message) {
        return new Rejected(status, code, message);
    }

    public record EventSpec(String kind, String state, String message) {
        public EventSpec {
            requireText(kind, "event kind");
            requireText(state, "event state");
            requireText(message, "event message");
        }
    }

    public record StartCommand(
            StableId organizationId,
            StableId runId,
            StableId executorId,
            StableId nodeId,
            StableId agentProfileId,
            StableId agentInstanceId,
            StableId assignmentId,
            StableId leaseId,
            StableId resourceSpaceId,
            StableId policySetId,
            String requestId,
            String traceId,
            String idempotencyKey,
            String semanticDigest,
            boolean cancelMode,
            Map<String, Object> startResponse,
            Map<String, Object> result,
            List<EventSpec> events,
            Instant occurredAt,
            CanonicalGovernanceContext governanceContext) {
        /** Source-compatible constructor for pre-governance callers. */
        public StartCommand(
                StableId organizationId,
                StableId runId,
                StableId executorId,
                StableId nodeId,
                StableId agentProfileId,
                StableId agentInstanceId,
                StableId assignmentId,
                StableId leaseId,
                StableId resourceSpaceId,
                StableId policySetId,
                String requestId,
                String traceId,
                String idempotencyKey,
                String semanticDigest,
                boolean cancelMode,
                Map<String, Object> startResponse,
                Map<String, Object> result,
                List<EventSpec> events,
                Instant occurredAt) {
            this(organizationId, runId, executorId, nodeId, agentProfileId,
                    agentInstanceId, assignmentId, leaseId, resourceSpaceId,
                    policySetId, requestId, traceId, idempotencyKey, semanticDigest,
                    cancelMode, startResponse, result, events, occurredAt, null);
        }

        public StartCommand {
            requireScope(organizationId, runId, executorId);
            Objects.requireNonNull(nodeId, "node id must not be null");
            Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
            Objects.requireNonNull(agentInstanceId, "agent instance id must not be null");
            Objects.requireNonNull(assignmentId, "assignment id must not be null");
            Objects.requireNonNull(leaseId, "lease id must not be null");
            Objects.requireNonNull(resourceSpaceId, "resource space id must not be null");
            Objects.requireNonNull(policySetId, "policy set id must not be null");
            requireText(requestId, "request id");
            requireText(traceId, "trace id");
            requireText(idempotencyKey, "idempotency key");
            requireText(semanticDigest, "semantic digest");
            startResponse = Map.copyOf(copy(Objects.requireNonNull(startResponse,
                    "start response must not be null")));
            if (result != null) result = Map.copyOf(copy(result));
            events = List.copyOf(Objects.requireNonNull(events, "adapter events must not be null"));
            occurredAt = Objects.requireNonNull(occurredAt, "operation timestamp must not be null");
        }
    }

    public record CancelCommand(
            StableId organizationId,
            StableId runId,
            StableId executorId,
            String requestId,
            String traceId,
            String idempotencyKey,
            String semanticDigest,
            Map<String, Object> response,
            Map<String, Object> result,
            Instant occurredAt) {
        public CancelCommand {
            requireScope(organizationId, runId, executorId);
            requireText(requestId, "request id");
            requireText(traceId, "trace id");
            requireText(idempotencyKey, "idempotency key");
            requireText(semanticDigest, "semantic digest");
            response = Map.copyOf(copy(Objects.requireNonNull(response, "cancel response must not be null")));
            result = Map.copyOf(copy(Objects.requireNonNull(result, "cancel result must not be null")));
            occurredAt = Objects.requireNonNull(occurredAt, "operation timestamp must not be null");
        }
    }

    public record ExchangeCommand(
            String operation,
            String requestId,
            String traceId,
            StableId organizationId,
            StableId runId,
            StableId executorId,
            String semanticDigest,
            Map<String, Object> response,
            Instant occurredAt) {
        public ExchangeCommand {
            requireText(operation, "operation");
            requireText(requestId, "request id");
            requireText(traceId, "trace id");
            requireText(semanticDigest, "semantic digest");
            response = Map.copyOf(copy(Objects.requireNonNull(response, "exchange response must not be null")));
            occurredAt = Objects.requireNonNull(occurredAt, "operation timestamp must not be null");
        }

    }

    public record StartWrite(boolean created, Map<String, Object> response,
                             String operationId, String canonicalLinkStatus) {
        public StartWrite {
            response = Map.copyOf(copy(response));
        }
    }

    public record CancelWrite(boolean created, Map<String, Object> response,
                              String operationId, String canonicalLinkStatus) {
        public CancelWrite {
            response = Map.copyOf(copy(response));
        }
    }

    public record ExchangeWrite(boolean created, String operationId,
                                Map<String, Object> response, String canonicalLinkStatus) {
        public ExchangeWrite {
            response = Map.copyOf(copy(response));
        }
    }

    public record EventPage(RunSnapshot run, List<Map<String, Object>> events, long nextSequence) {
        public EventPage {
            events = events.stream().map(AdapterOperationLedgerRepository::copy).toList();
        }
    }

    public record EvidenceLink(String operationId, StableId evidenceId,
                               StableId organizationId, StableId runId,
                               String linkType, Instant createdAt) {
    }

    /**
     * A durable reverse-lookup row for one canonical authorization fact.
     * Scope is part of the result so callers cannot accidentally present a
     * reference outside the organization/run that was requested.
     */
    public record OperationReference(String operationId, String operation,
                                     StableId organizationId, StableId runId,
                                     StableId actionId, String actionDigest,
                                     StableId delegationId,
                                     StableId policyDecisionId, StableId approvalId,
                                     String governanceContextStatus,
                                     String governanceContextDigest,
                                     StableId evidenceId) {
    }

    public record RunSnapshot(
            StableId runId,
            StableId organizationId,
            StableId executorId,
            StableId nodeId,
            StableId agentProfileId,
            StableId agentInstanceId,
            StableId assignmentId,
            StableId leaseId,
            StableId resourceSpaceId,
            StableId policySetId,
            String startOperationId,
            String startDigest,
            String status,
            Map<String, Object> startResponse,
            Map<String, Object> result,
            String canonicalLinkStatus,
            String canonicalRunId,
            String canonicalNodeId,
            String canonicalMissionId,
            String canonicalEvidenceId,
            CanonicalGovernanceContext governanceContext,
            String governanceContextStatus,
            long version,
            long createdAt,
            long updatedAt,
            List<Map<String, Object>> events) {
        public RunSnapshot {
            startResponse = Map.copyOf(copy(startResponse));
            if (result != null) result = Map.copyOf(copy(result));
            governanceContextStatus = normalizedGovernanceStatus(governanceContextStatus,
                    governanceContext);
            events = events.stream().map(AdapterOperationLedgerRepository::copy).toList();
        }

        public boolean isCanonicalLinked() {
            return "LINKED".equals(canonicalLinkStatus);
        }

        private CanonicalLink link() {
            return isCanonicalLinked()
                    ? new CanonicalLink("LINKED", canonicalRunId, canonicalNodeId,
                    canonicalMissionId == null ? null : new StableId(canonicalMissionId),
                    resourceSpaceId, policySetId, executorId, agentProfileId, agentInstanceId,
                    "VERIFIED".equals(governanceContextStatus),
                    governanceContext(), governanceContextStatus)
                    : CanonicalLink.unlinked();
        }

        private StartCommand toStartCommand() {
            return new StartCommand(organizationId, runId, executorId, nodeId, agentProfileId,
                    agentInstanceId, assignmentId, leaseId, resourceSpaceId, policySetId,
                    "replay-" + startOperationId, "replay-" + startOperationId,
                    "replay-" + startOperationId, startDigest, "RUNNING".equals(status),
                    startResponse, result, List.of(), Instant.ofEpochMilli(updatedAt),
                    governanceContext());
        }
    }

    public static final class Rejected extends RuntimeException {
        private final int status;
        private final String code;

        private Rejected(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    private record OperationRow(String operationId, String operation, String requestId,
                                String traceId, String organizationId, String runId,
                                String semanticDigest, String responseJson,
                                String canonicalLinkStatus, StableId actionId,
                                String actionDigest, StableId delegationId,
                                StableId policyDecisionId,
                                StableId approvalId, String governanceContextStatus,
                                String governanceContextDigest) {
    }

    private record OperationContext(StableId organizationId, StableId runId, StableId executorId,
                                    StableId nodeId, StableId agentProfileId,
                                    StableId agentInstanceId, StableId assignmentId,
                                    StableId leaseId) {
    }

    private record IdentityProof(StableId executorId, StableId profileId,
                                 StableId instanceId, boolean complete) {
    }

    private record DelegationFact(StableId organizationId, StableId runId,
                                  StableId parentDelegationId,
                                  StableId delegatorAgentInstanceId,
                                  StableId delegateeAgentInstanceId,
                                  StableId resourceSpaceId, String status,
                                  Instant issuedAt, Instant expiresAt) {
    }

    private record PolicyFact(StableId organizationId, StableId runId,
                              StableId agentInstanceId, StableId delegationId,
                              StableId policySetId, long policyVersion,
                              StableId resourceSpaceId, String actionDigest,
                              String effect, String ruleId, Instant expiresAt,
                              Instant decidedAt) {
    }

    private record CanonicalResult(StableId resultId) {
    }

    private record CanonicalLink(String status, String canonicalRunId, String canonicalNodeId,
                                 StableId missionId, StableId resourceSpaceId,
                                 StableId policySetId, StableId verifiedExecutorId,
                                 StableId verifiedProfileId, StableId verifiedInstanceId,
                                 boolean identityVerified,
                                 CanonicalGovernanceContext governanceContext,
                                 String governanceContextStatus) {
        private boolean linked() {
            return "LINKED".equals(status);
        }

        private boolean evidenceVerified() {
            return identityVerified && governanceContext != null
                    && "VERIFIED".equals(governanceContextStatus);
        }

        private static CanonicalLink unlinked() {
            return new CanonicalLink("UNLINKED", null, null, null, null, null,
                    null, null, null, false, null, "NOT_SUPPLIED");
        }

        private static CanonicalLink notApplicable() {
            return new CanonicalLink("NOT_APPLICABLE", null, null, null, null, null,
                    null, null, null, false, null, "NOT_SUPPLIED");
        }
    }
}
