package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.llm.LlmUsage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Optional, transport-neutral observation port for QueryEngine adapters.
 * Implementations receive safe metadata and digests, never raw tool input or
 * Throwable objects.  The default QueryEngine constructors use a no-op
 * listener so legacy callers keep their existing behavior.
 */
@FunctionalInterface
public interface QueryEngineEventListener {

    void onEvent(QueryEngineEvent event);

    QueryEngineEventListener NOOP = event -> { };

    enum Kind {
        STARTED,
        PROGRESS,
        ACTION_REQUESTED,
        RESULT,
        USAGE,
        ERROR,
        CANCELLED
    }

    record QueryEngineEvent(
            Kind kind,
            String runId,
            String toolName,
            String actionDigest,
            Map<String, String> details
    ) {
        public QueryEngineEvent {
            kind = Objects.requireNonNull(kind, "query event kind must not be null");
            runId = Objects.requireNonNull(runId, "query event run id must not be null");
            toolName = normalizeOptional(toolName);
            actionDigest = normalizeOptional(actionDigest);
            if (details == null || details.isEmpty()) {
                details = Map.of();
            } else {
                Map<String, String> copy = new LinkedHashMap<>();
                details.forEach((key, value) -> {
                    if (key == null || key.isBlank() || !key.equals(key.trim())) {
                        throw new IllegalArgumentException("query event detail key is invalid");
                    }
                    copy.put(key, Objects.requireNonNull(value,
                            "query event detail value must not be null"));
                });
                details = Map.copyOf(copy);
            }
        }

        public static QueryEngineEvent started(String runId, int messageLength) {
            return new QueryEngineEvent(Kind.STARTED, runId, null, null,
                    Map.of("messageLength", Integer.toString(Math.max(0, messageLength))));
        }

        public static QueryEngineEvent progress(String runId, int step) {
            return new QueryEngineEvent(Kind.PROGRESS, runId, null, null,
                    Map.of("step", Integer.toString(Math.max(0, step))));
        }

        public static QueryEngineEvent actionRequested(String runId, String toolName,
                                                       String actionDigest, boolean readOnly) {
            return new QueryEngineEvent(Kind.ACTION_REQUESTED, runId, toolName, actionDigest,
                    Map.of("readOnly", Boolean.toString(readOnly)));
        }

        public static QueryEngineEvent result(String runId, String toolName,
                                              String actionDigest, boolean success) {
            return new QueryEngineEvent(Kind.RESULT, runId, toolName, actionDigest,
                    Map.of("success", Boolean.toString(success)));
        }

        public static QueryEngineEvent usage(String runId, LlmUsage usage) {
            Objects.requireNonNull(usage, "usage event usage must not be null");
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("inputTokens", Long.toString(usage.inputTokens()));
            fields.put("outputTokens", Long.toString(usage.outputTokens()));
            if (usage.cost() != null) fields.put("cost", usage.cost().toPlainString());
            if (usage.currency() != null) fields.put("currency", usage.currency());
            return new QueryEngineEvent(Kind.USAGE, runId, null, null, fields);
        }

        public static QueryEngineEvent error(String runId, String code) {
            return new QueryEngineEvent(Kind.ERROR, runId, null, null,
                    Map.of("code", code == null || code.isBlank() ? "query_failed" : code));
        }

        public static QueryEngineEvent cancelled(String runId) {
            return new QueryEngineEvent(Kind.CANCELLED, runId, null, null, Map.of());
        }

        private static String normalizeOptional(String value) {
            if (value == null || value.isBlank()) return null;
            if (!value.equals(value.trim())) {
                throw new IllegalArgumentException("query event optional value must not be padded");
            }
            return value;
        }
    }
}
