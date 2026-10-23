package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Explicit application boundary for deterministic two-Run isolation tests.
 *
 * <p>Every fact is keyed by organization + run.  There is deliberately no
 * current-run singleton, ThreadLocal, node-name key, or implicit global
 * approval.  The optional SQLite factory persists only the timeline summary;
 * it is injected by the composition root and never discovered globally.</p>
 */
public final class RunIsolationLedger {

    public record RunScope(StableId organizationId, StableId missionId,
                           StableId runId, StableId resourceSpaceId,
                           Path resourceRoot) {
        public RunScope {
            organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
            missionId = Objects.requireNonNull(missionId, "mission id must not be null");
            runId = Objects.requireNonNull(runId, "run id must not be null");
            resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                    "resource space id must not be null");
            resourceRoot = Objects.requireNonNull(resourceRoot, "resource root must not be null")
                    .toAbsolutePath().normalize();
        }
    }

    public record CommandResult(String status, String runId, String commandId) {
        public CommandResult {
            status = requireText(status, "command status");
            runId = requireText(runId, "command run id");
            commandId = requireText(commandId, "command id");
        }
    }

    public record ApprovalDecision(String requestId, String decision, String runId) {
        public ApprovalDecision {
            requestId = requireText(requestId, "approval request id");
            decision = requireText(decision, "approval decision");
            runId = requireText(runId, "approval run id");
        }
    }

    public record ArtifactReference(String runId, String locator) {
        public ArtifactReference {
            runId = requireText(runId, "artifact run id");
            locator = requireText(locator, "artifact locator");
        }
    }

    public record RunSummary(String runId, List<String> eventIds,
                             List<Long> sequences, boolean cancelled,
                             List<ArtifactReference> artifacts) {
        public RunSummary {
            runId = requireText(runId, "summary run id");
            eventIds = List.copyOf(eventIds == null ? List.of() : eventIds);
            sequences = List.copyOf(sequences == null ? List.of() : sequences);
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        }
    }

    private record CommandKey(String organizationId, String runId, String commandId) {
    }

    private record ApprovalKey(String organizationId, String runId, String requestId) {
    }

    private final SqliteConnectionFactory database;
    private final ConcurrentMap<String, RunScope> scopes = new ConcurrentHashMap<>();
    private final ConcurrentMap<CommandKey, CommandResult> commands = new ConcurrentHashMap<>();
    private final ConcurrentMap<ApprovalKey, ApprovalDecision> approvals = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> lastSequenceByRun = new ConcurrentHashMap<>();
    private final Set<String> eventIds = ConcurrentHashMap.newKeySet();
    private final Set<String> cancelledRuns = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<String, List<ArtifactReference>> artifacts = new ConcurrentHashMap<>();

    public RunIsolationLedger(SqliteConnectionFactory database) {
        this.database = database;
    }

    public void registerRun(RunScope scope) {
        Objects.requireNonNull(scope, "run scope must not be null");
        RunScope prior = scopes.putIfAbsent(scope.runId().value(), scope);
        if (prior != null && !prior.equals(scope)) {
            throw new IllegalArgumentException("run id is already bound to another scope");
        }
        if (database != null) {
            loadPersistedState(scope);
        }
    }

    /**
     * Runs a command exactly once inside the organization/run scope.  A
     * cancellation or rejected run never reaches the supplied side effect.
     */
    public CommandResult execute(RunScope scope, String commandId,
                                 Supplier<CommandResult> sideEffect) {
        requireRegistered(scope);
        String normalizedCommand = requireText(commandId, "command id");
        Objects.requireNonNull(sideEffect, "side effect must not be null");
        if (cancelledRuns.contains(scope.runId().value())) {
            return new CommandResult("DENIED_CANCELLED", scope.runId().value(), normalizedCommand);
        }
        CommandKey key = new CommandKey(scope.organizationId().value(),
                scope.runId().value(), normalizedCommand);
        return commands.computeIfAbsent(key, ignored -> {
            CommandResult result = sideEffect.get();
            if (result == null || !scope.runId().value().equals(result.runId())
                    || !normalizedCommand.equals(result.commandId())) {
                return new CommandResult("DENIED_SCOPE_MISMATCH",
                        scope.runId().value(), normalizedCommand);
            }
            return result;
        });
    }

    public boolean recordApproval(RunScope scope, String requestId, String decision) {
        requireRegistered(scope);
        String normalizedRequest = requireText(requestId, "approval request id");
        String normalizedDecision = requireText(decision, "approval decision");
        ApprovalKey key = new ApprovalKey(scope.organizationId().value(),
                scope.runId().value(), normalizedRequest);
        ApprovalDecision value = new ApprovalDecision(normalizedRequest,
                normalizedDecision, scope.runId().value());
        return approvals.putIfAbsent(key, value) == null;
    }

    public ApprovalDecision approval(RunScope scope, String requestId) {
        requireRegistered(scope);
        return approvals.get(new ApprovalKey(scope.organizationId().value(),
                scope.runId().value(), requireText(requestId, "approval request id")));
    }

    public void cancel(RunScope scope, String reason) {
        requireRegistered(scope);
        requireText(reason, "cancel reason");
        cancelledRuns.add(scope.runId().value());
    }

    public boolean isCancelled(RunScope scope) {
        requireRegistered(scope);
        return cancelledRuns.contains(scope.runId().value());
    }

    /**
     * Appends one structured event.  Event IDs are global; run sequence is
     * strictly contiguous and persisted with a unique (run_id, sequence)
     * constraint.  A duplicate event ID or cross-run mismatch is rejected.
     */
    public synchronized boolean append(RunScope scope, EventEnvelope event) {
        requireRegistered(scope);
        Objects.requireNonNull(event, "event must not be null");
        if (!scope.runId().equals(event.runId())
                || !scope.organizationId().equals(event.organizationId())
                || !scope.resourceSpaceId().equals(event.resourceSpaceId())
                || !scope.missionId().equals(event.missionId())) {
            return false;
        }
        String eventId = event.eventId().value();
        if (eventIds.contains(eventId)) return false;
        long previous = lastSequenceByRun.getOrDefault(scope.runId().value(), 0L);
        if (event.sequence() != previous + 1) return false;
        if (database != null && !insertTimelineEvent(scope, event)) return false;
        eventIds.add(eventId);
        lastSequenceByRun.put(scope.runId().value(), event.sequence());
        return true;
    }

    public boolean ownsResource(RunScope scope, Path path) {
        requireRegistered(scope);
        if (path == null) return false;
        Path candidate = path.toAbsolutePath().normalize();
        Path root = scope.resourceRoot();
        return candidate.equals(root) || candidate.startsWith(root.resolve(""));
    }

    public boolean recordArtifact(RunScope scope, String locator) {
        requireRegistered(scope);
        String normalized = requireText(locator, "artifact locator");
        if (normalized.contains("run=" + scope.runId().value())) {
            ArtifactReference value = new ArtifactReference(scope.runId().value(), normalized);
            artifacts.computeIfAbsent(scope.runId().value(), ignored ->
                    Collections.synchronizedList(new ArrayList<>())).add(value);
            return true;
        }
        return false;
    }

    public RunSummary summary(RunScope scope) {
        requireRegistered(scope);
        List<String> ids = new ArrayList<>();
        List<Long> sequences = new ArrayList<>();
        AtomicBoolean persistedCancelled = new AtomicBoolean(
                cancelledRuns.contains(scope.runId().value()));
        if (database != null) {
            SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT event_id, sequence, event_type FROM timeline_events "
                                + "WHERE organization_id=? AND run_id=? ORDER BY sequence")) {
                    statement.setString(1, scope.organizationId().value());
                    statement.setString(2, scope.runId().value());
                    try (ResultSet rows = statement.executeQuery()) {
                        while (rows.next()) {
                            ids.add(rows.getString(1));
                            sequences.add(rows.getLong(2));
                            if ("RUN_CANCELLED".equals(rows.getString(3))) {
                                persistedCancelled.set(true);
                            }
                        }
                    }
                }
                return null;
            });
        } else {
            ids.addAll(eventIds);
            sequences.addAll(List.of(lastSequenceByRun.getOrDefault(scope.runId().value(), 0L)));
        }
        List<ArtifactReference> refs = new ArrayList<>(artifacts.getOrDefault(
                scope.runId().value(), List.of()));
        return new RunSummary(scope.runId().value(), ids, sequences,
                persistedCancelled.get(), refs);
    }

    private boolean insertTimelineEvent(RunScope scope, EventEnvelope event) {
        try {
            SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO timeline_events(
                            event_id, schema_version, event_type, sequence, event_timestamp,
                            trace_id, organization_id, mission_id, resource_space_id, run_id,
                            payload_json, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    statement.setString(1, event.eventId().value());
                    statement.setString(2, event.schemaVersion().toString());
                    statement.setString(3, event.type().name());
                    statement.setLong(4, event.sequence());
                    statement.setLong(5, event.timestamp().toEpochMilli());
                    statement.setString(6, event.traceId());
                    statement.setString(7, scope.organizationId().value());
                    statement.setString(8, scope.missionId().value());
                    statement.setString(9, scope.resourceSpaceId().value());
                    statement.setString(10, scope.runId().value());
                    statement.setString(11, payloadJson(event.payload()));
                    statement.setLong(12, System.currentTimeMillis());
                    statement.executeUpdate();
                }
                return null;
            });
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private long readMaxSequence(String runId) {
        try {
            return SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT COALESCE(MAX(sequence), 0) FROM timeline_events WHERE run_id=?")) {
                    statement.setString(1, runId);
                    try (ResultSet rows = statement.executeQuery()) {
                        return rows.next() ? rows.getLong(1) : 0L;
                    }
                }
            });
        } catch (RuntimeException failure) {
            return 0L;
        }
    }

    /**
     * Rehydrates the isolation indexes used for safety decisions after a
     * process restart.  Event identity is global, while sequence and cancel
     * state are scoped to the registered run.
     */
    private void loadPersistedState(RunScope scope) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement allEvents = connection.prepareStatement(
                    "SELECT event_id FROM timeline_events")) {
                try (ResultSet rows = allEvents.executeQuery()) {
                    while (rows.next()) {
                        eventIds.add(rows.getString(1));
                    }
                }
            }
            try (PreparedStatement runEvents = connection.prepareStatement(
                    "SELECT event_id, sequence, event_type FROM timeline_events "
                            + "WHERE organization_id=? AND mission_id=? AND resource_space_id=? AND run_id=? "
                            + "ORDER BY sequence")) {
                runEvents.setString(1, scope.organizationId().value());
                runEvents.setString(2, scope.missionId().value());
                runEvents.setString(3, scope.resourceSpaceId().value());
                runEvents.setString(4, scope.runId().value());
                long max = 0L;
                try (ResultSet rows = runEvents.executeQuery()) {
                    while (rows.next()) {
                        eventIds.add(rows.getString(1));
                        max = Math.max(max, rows.getLong(2));
                        if (ControlPlaneEvent.Type.RUN_CANCELLED.name().equals(rows.getString(3))) {
                            cancelledRuns.add(scope.runId().value());
                        }
                    }
                }
                lastSequenceByRun.put(scope.runId().value(), max);
            }
            return null;
        });
    }

    private void requireRegistered(RunScope scope) {
        Objects.requireNonNull(scope, "run scope must not be null");
        RunScope registered = scopes.get(scope.runId().value());
        if (!scope.equals(registered)) {
            throw new IllegalArgumentException("run scope is not registered or does not match");
        }
    }

    private static String payloadJson(EventPayload payload) {
        StringBuilder result = new StringBuilder("{\"kind\":\"")
                .append(escape(payload.kind())).append("\",\"fields\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : payload.fields().entrySet()) {
            if (!first) result.append(',');
            first = false;
            result.append('"').append(escape(entry.getKey())).append("\":\"")
                    .append(escape(entry.getValue())).append('"');
        }
        return result.append("}}").toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(name + " must not be blank or padded");
        }
        return value;
    }
}
