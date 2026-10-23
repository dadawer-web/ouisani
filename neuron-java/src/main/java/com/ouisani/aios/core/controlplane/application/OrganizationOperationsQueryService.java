package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Read-only aggregation boundary for Organization Operations.
 *
 * <p>This service deliberately reads persisted control-plane facts instead of
 * projecting database rows through the HTTP layer.  Provider token/cost and
 * run-budget values are reported only when an adapter has written structured
 * facts; no estimate is derived from action count, elapsed time, or a provider
 * name.</p>
 */
public final class OrganizationOperationsQueryService {

    private static final List<String> RISK_LEVELS = List.of(
            "LOW", "MEDIUM", "HIGH", "CRITICAL", "UNKNOWN");
    private static final List<String> APPROVAL_STATUSES = List.of(
            "WAITING", "ALLOWED_ONCE", "DENIED", "EXPIRED", "CONSUMED", "REVOKED");
    private static final List<String> GOVERNANCE_LEVELS = List.of(
            "CONNECTED", "OBSERVED", "MANAGED", "GOVERNED", "RECOVERABLE");

    private final SqliteConnectionFactory database;
    private final Clock clock;

    public OrganizationOperationsQueryService(SqliteConnectionFactory database, Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        // Startup owns the migration catalog.  This is idempotent and keeps
        // the query service usable in a temporary-database integration test.
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public OrganizationOperationsQueryService(SqliteConnectionFactory database) {
        this(database, Clock.systemUTC());
    }

    /** Returns a stable snapshot for the requested organization/run/time scope. */
    public Snapshot query(Query query) {
        Objects.requireNonNull(query, "operations query must not be null");
        return SqliteTransaction.execute(database, connection -> aggregate(connection, query));
    }

    private Snapshot aggregate(Connection connection, Query query) throws SQLException {
        List<FactRow> facts = readActionFacts(connection, query);
        List<UsageRow> usageRows = readUsageFacts(connection, query);
        Map<DimensionKey, UsageSummary> usageByDimension = usageByDimension(usageRows);
        List<DimensionMetric> dimensions = dimensionMetrics(facts, usageByDimension);
        List<Count> risks = riskMetrics(facts);
        ApprovalMetrics approvals = approvalMetrics(connection, query);
        RouteMetrics routes = routeMetrics(connection, query);
        GovernanceCoverage governance = governanceCoverage(connection, query);

        UsageSummary usage = aggregateUsage(usageRows);
        BudgetSummary budget = aggregateBudget(readBudgetFacts(connection, query));
        List<String> unknownFields = new ArrayList<>();
        if (!usage.tokensKnown()) unknownFields.add("tokenUsage");
        if (!usage.costKnown()) unknownFields.add("callCost");
        if (!budget.known()) unknownFields.add("budget");
        DataQuality quality = new DataQuality(
                !unknownFields.isEmpty(), unknownFields, List.of(
                        "execution_action_facts: recorded governed action count",
                        "policy_decisions: action risk distribution",
                        "approval_requests: approval state counts",
                        "timeline_events: explicit route rejection events",
                        "executor_registry/executor_capabilities: claimed governance scope",
                        "control_plane_usage_facts: provider-reported tokens and cost",
                        "control_plane_budget_facts: adapter-reported Run budget"));
        return new Snapshot(clock.instant(), query.organizationId(), query.runId(),
                query.fromInclusive(), query.toExclusive(), dimensions, risks, approvals,
                routes, governance, usage, budget, quality);
    }

    private static List<FactRow> readActionFacts(Connection connection, Query query)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT a.organization_id, a.run_id, r.mission_id, p.role_id,
                       ai.executor_id, a.action_id, ar.risk
                  FROM execution_action_facts a
                  JOIN control_plane_runs r ON r.run_id = a.run_id
                  LEFT JOIN agent_instances ai ON ai.agent_instance_id = a.agent_instance_id
                  LEFT JOIN agent_profiles p ON p.agent_profile_id = ai.agent_profile_id
                  LEFT JOIN approval_requests ar ON ar.action_id = a.action_id
                                                   AND ar.organization_id = a.organization_id
                                                   AND ar.run_id = a.run_id
                 WHERE a.created_at >= ? AND a.created_at < ?
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(query.fromInclusive().toEpochMilli());
        parameters.add(query.toExclusive().toEpochMilli());
        appendScope(sql, parameters, query, "a.organization_id", "a.run_id");
        sql.append(" ORDER BY a.organization_id, a.run_id, a.action_id");

        List<FactRow> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new FactRow(rows.getString("organization_id"),
                            rows.getString("run_id"), rows.getString("mission_id"),
                            rows.getString("role_id"), rows.getString("executor_id"),
                            rows.getString("action_id"), nullableText(rows.getString("risk"))));
                }
            }
        }
        return List.copyOf(result);
    }

    private static List<DimensionMetric> dimensionMetrics(List<FactRow> facts,
                                                          Map<DimensionKey, UsageSummary> usage) {
        Map<DimensionKey, Long> counts = new HashMap<>();
        for (FactRow fact : facts) {
            increment(counts, new DimensionKey("ORGANIZATION", fact.organizationId(),
                    null, null, null));
            increment(counts, new DimensionKey("MISSION", fact.organizationId(),
                    fact.missionId(), null, null));
            increment(counts, new DimensionKey("ROLE", fact.organizationId(),
                    fact.missionId(), fact.roleId(), null));
            increment(counts, new DimensionKey("EXECUTOR", fact.organizationId(),
                    fact.missionId(), fact.roleId(), fact.executorId()));
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(DimensionKey.ORDER))
                .map(entry -> {
                    DimensionKey key = entry.getKey();
                    return new DimensionMetric(key.dimension(), key.organizationId(),
                            key.missionId(), key.roleId(), key.executorId(), entry.getValue(),
                            usage.getOrDefault(key, UsageSummary.unknown(
                                    "Provider did not report usage for this scope")));
                }).toList();
    }

    private static List<UsageRow> readUsageFacts(Connection connection, Query query)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT u.organization_id, u.run_id, r.mission_id, p.role_id,
                       u.executor_id, u.input_tokens, u.output_tokens, u.cost,
                       u.currency, u.observed_at
                  FROM control_plane_usage_facts u
                  JOIN execution_action_facts a
                    ON a.action_id = u.action_id
                   AND a.organization_id = u.organization_id
                   AND a.run_id = u.run_id
                  JOIN control_plane_runs r ON r.run_id = u.run_id
                  LEFT JOIN agent_instances ai ON ai.agent_instance_id = u.agent_instance_id
                  LEFT JOIN agent_profiles p ON p.agent_profile_id = ai.agent_profile_id
                 WHERE u.observed_at >= ? AND u.observed_at < ?
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(query.fromInclusive().toEpochMilli());
        parameters.add(query.toExclusive().toEpochMilli());
        appendScope(sql, parameters, query, "u.organization_id", "u.run_id");
        sql.append(" ORDER BY u.organization_id, u.run_id, u.observed_at");
        List<UsageRow> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String cost = rows.getString("cost");
                    result.add(new UsageRow(rows.getString("organization_id"),
                            rows.getString("run_id"), nullableText(rows.getString("mission_id")),
                            nullableText(rows.getString("role_id")),
                            nullableText(rows.getString("executor_id")),
                            rows.getLong("input_tokens"), rows.getLong("output_tokens"),
                            cost == null ? null : new BigDecimal(cost), rows.getString("currency"),
                            rows.getLong("observed_at")));
                }
            }
        }
        return List.copyOf(result);
    }

    private static List<BudgetRow> readBudgetFacts(Connection connection, Query query)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT organization_id, run_id, used_actions, action_limit, currency, observed_at
                  FROM control_plane_budget_facts
                 WHERE observed_at >= ? AND observed_at < ?
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(query.fromInclusive().toEpochMilli());
        parameters.add(query.toExclusive().toEpochMilli());
        appendScope(sql, parameters, query, "organization_id", "run_id");
        sql.append(" ORDER BY organization_id, run_id");
        List<BudgetRow> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new BudgetRow(rows.getString("organization_id"),
                            rows.getString("run_id"), rows.getLong("used_actions"),
                            rows.getLong("action_limit"), rows.getString("currency"),
                            rows.getLong("observed_at")));
                }
            }
        }
        return List.copyOf(result);
    }

    private static UsageSummary aggregateUsage(List<UsageRow> rows) {
        if (rows.isEmpty()) return UsageSummary.unknown("Provider did not report usage");
        long input = rows.stream().mapToLong(UsageRow::inputTokens).sum();
        long output = rows.stream().mapToLong(UsageRow::outputTokens).sum();
        String currency = rows.getFirst().currency();
        boolean costReported = rows.stream().allMatch(row -> row.cost() != null
                && row.currency() != null && row.currency().equals(currency));
        if (!costReported) {
            return UsageSummary.tokensReported(input, output,
                    "Provider reported tokens but not a complete cost fact");
        }
        BigDecimal cost = rows.stream().map(UsageRow::cost).reduce(BigDecimal.ZERO, BigDecimal::add);
        return UsageSummary.reported(input, output, cost, currency);
    }

    private static BudgetSummary aggregateBudget(List<BudgetRow> rows) {
        if (rows.isEmpty()) return BudgetSummary.unknown("Adapter did not report a Run budget");
        String currency = rows.getFirst().currency();
        if (rows.stream().anyMatch(row -> !currency.equals(row.currency()))) {
            return BudgetSummary.unknown("Budget facts contain multiple currencies");
        }
        long used = rows.stream().mapToLong(BudgetRow::usedActions).sum();
        long limit = rows.stream().mapToLong(BudgetRow::actionLimit).sum();
        return BudgetSummary.reported(used, limit, currency);
    }

    private static Map<DimensionKey, UsageSummary> usageByDimension(List<UsageRow> rows) {
        Map<DimensionKey, List<UsageRow>> grouped = new HashMap<>();
        for (UsageRow row : rows) {
            addUsage(grouped, new DimensionKey("ORGANIZATION", row.organizationId(), null, null, null), row);
            addUsage(grouped, new DimensionKey("MISSION", row.organizationId(), row.missionId(), null, null), row);
            addUsage(grouped, new DimensionKey("ROLE", row.organizationId(), row.missionId(), row.roleId(), null), row);
            addUsage(grouped, new DimensionKey("EXECUTOR", row.organizationId(), row.missionId(), row.roleId(), row.executorId()), row);
        }
        Map<DimensionKey, UsageSummary> result = new HashMap<>();
        grouped.forEach((key, value) -> result.put(key, aggregateUsage(value)));
        return result;
    }

    private static void addUsage(Map<DimensionKey, List<UsageRow>> grouped,
                                 DimensionKey key, UsageRow row) {
        grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
    }

    private static List<Count> riskMetrics(List<FactRow> facts) {
        Map<String, Long> counts = new LinkedHashMap<>();
        RISK_LEVELS.forEach(level -> counts.put(level, 0L));
        facts.forEach(fact -> counts.compute(fact.risk() == null ? "UNKNOWN" : fact.risk(),
                (ignored, count) -> count == null ? 1L : count + 1L));
        return counts.entrySet().stream().map(entry -> new Count(entry.getKey(), entry.getValue()))
                .toList();
    }

    private static ApprovalMetrics approvalMetrics(Connection connection, Query query)
            throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        APPROVAL_STATUSES.forEach(status -> counts.put(status, 0L));
        StringBuilder sql = new StringBuilder("""
                SELECT CASE WHEN revoked_at IS NOT NULL THEN 'REVOKED' ELSE status END AS state,
                       COUNT(*) AS total
                  FROM approval_requests
                 WHERE created_at >= ? AND created_at < ?
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(query.fromInclusive().toEpochMilli());
        parameters.add(query.toExclusive().toEpochMilli());
        appendScope(sql, parameters, query, "organization_id", "run_id");
        sql.append(" GROUP BY state ORDER BY state");
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String state = rows.getString("state");
                    long total = rows.getLong("total");
                    counts.compute(state, (ignored, value) -> value == null
                            ? total : value + total);
                }
            }
        }
        long waiting = counts.getOrDefault("WAITING", 0L);
        long denied = counts.getOrDefault("DENIED", 0L);
        long revoked = counts.getOrDefault("REVOKED", 0L);
        return new ApprovalMetrics(counts.entrySet().stream()
                .map(entry -> new Count(entry.getKey(), entry.getValue())).toList(),
                waiting, denied, revoked);
    }

    private static RouteMetrics routeMetrics(Connection connection, Query query)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT event_type, payload_json
                  FROM timeline_events
                 WHERE created_at >= ? AND created_at < ?
                   AND (event_type = 'ERROR' OR lower(payload_json) LIKE '%route%')
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(query.fromInclusive().toEpochMilli());
        parameters.add(query.toExclusive().toEpochMilli());
        appendScope(sql, parameters, query, "organization_id", "run_id");
        Map<String, Long> reasons = new TreeMap<>();
        long failures = 0;
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String payload = rows.getString("payload_json");
                    String lower = payload == null ? "" : payload.toLowerCase(java.util.Locale.ROOT);
                    if (!lower.contains("route") || !isRouteFailure(lower)) continue;
                    failures++;
                    String reason = routeReason(payload);
                    reasons.merge(reason, 1L, Long::sum);
                }
            }
        }
        return new RouteMetrics(failures, reasons.entrySet().stream()
                .map(entry -> new Count(entry.getKey(), entry.getValue())).toList(),
                "timeline_events.payload_json");
    }

    private static boolean isRouteFailure(String value) {
        return value.contains("reject") || value.contains("blocked")
                || value.contains("no_executor") || value.contains("no-executor")
                || value.contains("route_failed") || value.contains("route-failed");
    }

    private static String routeReason(String payload) {
        try {
            var object = JsonParser.parseString(payload).getAsJsonObject();
            if (object.has("fields") && object.get("fields").isJsonObject()) {
                var fields = object.getAsJsonObject("fields");
                if (fields.has("reasonCode")) return safeReason(fields.get("reasonCode").getAsString());
                if (fields.has("reason")) return safeReason(fields.get("reason").getAsString());
            }
            if (object.has("kind")) return safeReason(object.get("kind").getAsString());
        } catch (RuntimeException ignored) {
            // A malformed legacy payload is counted but not exposed.
        }
        return "UNKNOWN_ROUTE_FAILURE";
    }

    private static String safeReason(String value) {
        if (value == null || value.isBlank() || value.length() > 120) {
            return "UNKNOWN_ROUTE_FAILURE";
        }
        return value.replaceAll("[^A-Za-z0-9_.:-]", "_");
    }

    private static GovernanceCoverage governanceCoverage(Connection connection, Query query)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT e.governance_level, COUNT(c.capability_id) AS total
                  FROM executor_registry e
                  JOIN executor_capabilities c ON c.executor_id = e.executor_id
                 WHERE 1 = 1
                """);
        List<Object> parameters = new ArrayList<>();
        if (query.organizationId() != null || query.runId() != null) {
            sql.append(" AND (EXISTS (SELECT 1 FROM execution_route_facts f "
                    + "WHERE f.executor_id = e.executor_id AND f.created_at >= ? AND f.created_at < ?");
            parameters.add(query.fromInclusive().toEpochMilli());
            parameters.add(query.toExclusive().toEpochMilli());
            appendScope(sql, parameters, query, "f.organization_id", "f.run_id");
            sql.append(") OR EXISTS (SELECT 1 FROM execution_action_facts f "
                    + "JOIN agent_instances ai2 ON ai2.agent_instance_id = f.agent_instance_id "
                    + "WHERE ai2.executor_id = e.executor_id AND f.created_at >= ? AND f.created_at < ?");
            parameters.add(query.fromInclusive().toEpochMilli());
            parameters.add(query.toExclusive().toEpochMilli());
            appendScope(sql, parameters, query, "f.organization_id", "f.run_id");
            sql.append(") OR EXISTS (SELECT 1 FROM execution_result_facts f "
                    + "WHERE f.executor_id = e.executor_id AND f.observed_at >= ? AND f.observed_at < ?");
            parameters.add(query.fromInclusive().toEpochMilli());
            parameters.add(query.toExclusive().toEpochMilli());
            appendScope(sql, parameters, query, "f.organization_id", "f.run_id");
            sql.append("))");
        }
        sql.append(" GROUP BY e.governance_level ORDER BY e.governance_level");
        Map<String, Long> levels = new LinkedHashMap<>();
        GOVERNANCE_LEVELS.forEach(level -> levels.put(level, 0L));
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    levels.put(rows.getString("governance_level"), rows.getLong("total"));
                }
            }
        }
        long claimed = levels.values().stream().mapToLong(Long::longValue).sum();
        long governed = levels.getOrDefault("GOVERNED", 0L)
                + levels.getOrDefault("RECOVERABLE", 0L);
        Double percentage = claimed == 0 ? null : governed * 100.0 / claimed;
        String explanation = claimed == 0
                ? "当前范围没有已登记 Capability 声明，覆盖率未知"
                : "分母只包含当前范围内实际出现的 Executor Capability 声明；"
                        + "GOVERNED/RECOVERABLE 计入受管覆盖，其他等级保持可见但不计入受管覆盖";
        return new GovernanceCoverage(claimed, governed, percentage,
                levels.entrySet().stream().map(entry -> new Count(entry.getKey(), entry.getValue()))
                        .toList(), explanation);
    }

    private static void appendScope(StringBuilder sql, List<Object> parameters, Query query,
                                    String organizationColumn, String runColumn) {
        if (query.organizationId() != null) {
            sql.append(" AND ").append(organizationColumn).append(" = ?");
            parameters.add(query.organizationId());
        }
        if (query.runId() != null) {
            sql.append(" AND ").append(runColumn).append(" = ?");
            parameters.add(query.runId());
        }
    }

    private static void bind(PreparedStatement statement, List<Object> parameters)
            throws SQLException {
        for (int i = 0; i < parameters.size(); i++) {
            Object value = parameters.get(i);
            if (value instanceof Long number) statement.setLong(i + 1, number);
            else statement.setString(i + 1, value.toString());
        }
    }

    private static void increment(Map<DimensionKey, Long> counts, DimensionKey key) {
        counts.merge(key, 1L, Long::sum);
    }

    private static String nullableText(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public record Query(String organizationId, String runId, Instant fromInclusive,
                        Instant toExclusive) {
        public Query {
            organizationId = normalizeOptional(organizationId, "organizationId");
            runId = normalizeOptional(runId, "runId");
            fromInclusive = Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
            toExclusive = Objects.requireNonNull(toExclusive, "toExclusive must not be null");
            if (!toExclusive.isAfter(fromInclusive)) {
                throw new IllegalArgumentException("operations time range must be positive");
            }
        }

        public Query(com.ouisani.aios.core.controlplane.domain.common.StableId organizationId,
                     com.ouisani.aios.core.controlplane.domain.common.StableId runId,
                     Instant fromInclusive, Instant toExclusive) {
            this(organizationId == null ? null : organizationId.value(),
                    runId == null ? null : runId.value(), fromInclusive, toExclusive);
        }

        public com.ouisani.aios.core.controlplane.domain.common.StableId organizationStableId() {
            return organizationId == null ? null
                    : new com.ouisani.aios.core.controlplane.domain.common.StableId(organizationId);
        }

        public com.ouisani.aios.core.controlplane.domain.common.StableId runStableId() {
            return runId == null ? null
                    : new com.ouisani.aios.core.controlplane.domain.common.StableId(runId);
        }

        private static String normalizeOptional(String value, String field) {
            if (value == null || value.isBlank()) return null;
            if (!value.equals(value.trim())) throw new IllegalArgumentException(field + " is padded");
            return value;
        }
    }

    public record Snapshot(Instant generatedAt, String organizationId, String runId,
                           Instant fromInclusive, Instant toExclusive,
                           List<DimensionMetric> dimensions, List<Count> actionRisk,
                           ApprovalMetrics approvals, RouteMetrics routes,
                           GovernanceCoverage governance, UsageSummary usage,
                           BudgetSummary budget, DataQuality dataQuality) {
        public Snapshot {
            generatedAt = Objects.requireNonNull(generatedAt);
            dimensions = List.copyOf(dimensions);
            actionRisk = List.copyOf(actionRisk);
            approvals = Objects.requireNonNull(approvals);
            routes = Objects.requireNonNull(routes);
            governance = Objects.requireNonNull(governance);
            usage = Objects.requireNonNull(usage);
            budget = Objects.requireNonNull(budget);
            dataQuality = Objects.requireNonNull(dataQuality);
        }
    }

    public record DimensionMetric(String dimension, String organizationId, String missionId,
                                  String roleId, String executorId, long recordedActionCount,
                                  UsageSummary usage) {}

    public record Count(String key, long count) {}

    public record ApprovalMetrics(List<Count> statuses, long waiting, long denied, long revoked) {
        public ApprovalMetrics {
            statuses = List.copyOf(statuses);
        }
    }

    public record RouteMetrics(long failureCount, List<Count> reasons, String source) {
        public RouteMetrics {
            reasons = List.copyOf(reasons);
            source = Objects.requireNonNull(source);
        }
    }

    public record GovernanceCoverage(long claimedScopeCount, long governedScopeCount,
                                     Double governedCoveragePercent, List<Count> levels,
                                     String explanation) {
        public GovernanceCoverage {
            levels = List.copyOf(levels);
            explanation = Objects.requireNonNull(explanation);
        }
    }

    public record UsageSummary(boolean known, boolean tokensKnown, boolean costKnown,
                               Long inputTokens, Long outputTokens, BigDecimal cost,
                               String currency, String status, String reason) {
        public UsageSummary {
            status = Objects.requireNonNull(status);
            reason = Objects.requireNonNull(reason);
            if (!tokensKnown && (inputTokens != null || outputTokens != null)) {
                throw new IllegalArgumentException("unknown tokens cannot carry numeric values");
            }
            if (!costKnown && (cost != null || currency != null)) {
                throw new IllegalArgumentException("unknown cost cannot carry cost values");
            }
            if (tokensKnown && (inputTokens == null || outputTokens == null)) {
                throw new IllegalArgumentException("reported tokens must carry both token counts");
            }
            if (costKnown && (cost == null || currency == null || currency.isBlank())) {
                throw new IllegalArgumentException("reported cost must carry cost and currency");
            }
        }

        public static UsageSummary unknown(String reason) {
            return new UsageSummary(false, false, false, null, null, null, null,
                    "UNKNOWN", reason);
        }

        /** Provider reported complete token and cost facts; zero is not unknown. */
        public static UsageSummary reported(long inputTokens, long outputTokens,
                                            BigDecimal cost, String currency) {
            if (inputTokens < 0 || outputTokens < 0 || cost == null || cost.signum() < 0
                    || currency == null || currency.isBlank()) {
                throw new IllegalArgumentException("reported usage values are invalid");
            }
            return new UsageSummary(true, true, true, inputTokens, outputTokens, cost, currency,
                    "REPORTED", "Provider reported usage");
        }

        /** Provider reported tokens while billing cost remains genuinely unknown. */
        public static UsageSummary tokensReported(long inputTokens, long outputTokens,
                                                   String reason) {
            if (inputTokens < 0 || outputTokens < 0) {
                throw new IllegalArgumentException("reported token values are invalid");
            }
            return new UsageSummary(true, true, false, inputTokens, outputTokens, null, null,
                    "PARTIAL", reason);
        }
    }

    public record BudgetSummary(boolean known, Long used, Long limit, String currency,
                                String status, String reason) {
        public BudgetSummary {
            status = Objects.requireNonNull(status);
            reason = Objects.requireNonNull(reason);
            if (!known && (used != null || limit != null)) {
                throw new IllegalArgumentException("unknown budget cannot carry numeric values");
            }
        }

        public static BudgetSummary unknown(String reason) {
            return new BudgetSummary(false, null, null, null, "UNKNOWN", reason);
        }

        /** Reported action budget; zero is a valid reported value. */
        public static BudgetSummary reported(long used, long limit, String currency) {
            if (used < 0 || limit < 0 || currency == null || currency.isBlank()) {
                throw new IllegalArgumentException("reported budget values are invalid");
            }
            return new BudgetSummary(true, used, limit, currency, "REPORTED",
                    "Adapter reported Run budget");
        }
    }

    public record DataQuality(boolean partial, List<String> unknownFields, List<String> sources) {
        public DataQuality {
            unknownFields = List.copyOf(unknownFields);
            sources = List.copyOf(sources);
        }
    }

    private record FactRow(String organizationId, String runId, String missionId,
                           String roleId, String executorId, String actionId, String risk) {}

    private record UsageRow(String organizationId, String runId, String missionId,
                            String roleId, String executorId, long inputTokens,
                            long outputTokens, BigDecimal cost, String currency,
                            long observedAt) {}

    private record BudgetRow(String organizationId, String runId, long usedActions,
                             long actionLimit, String currency, long observedAt) {}

    private record DimensionKey(String dimension, String organizationId, String missionId,
                                String roleId, String executorId) {
        private static final Comparator<DimensionKey> ORDER = Comparator
                .comparing(DimensionKey::dimension)
                .thenComparing(value -> value.organizationId(), Comparator.nullsFirst(String::compareTo))
                .thenComparing(value -> value.missionId(), Comparator.nullsFirst(String::compareTo))
                .thenComparing(value -> value.roleId(), Comparator.nullsFirst(String::compareTo))
                .thenComparing(value -> value.executorId(), Comparator.nullsFirst(String::compareTo));
    }
}
