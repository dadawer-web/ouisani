package com.ouisani.aios.sdk.v1.spi;

import com.ouisani.aios.sdk.v1.AgentEvent;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.Checkpoint;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.OperationStatus;
import com.ouisani.aios.sdk.v1.ResumeContext;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunnerHealth;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.StructuredError;
import com.ouisani.aios.sdk.v1.StableId;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transport-neutral lifecycle SPI for a v1 Executor.
 * Implementations own no Neuron persistence or global registry; the host owns governance and scheduling.
 */
public interface AgentRunner {
    ExecutorDescriptor describe();

    RunnerHealth health(Instant observedAt);

    StartResult start(RunnerContext context);

    EventPage events(StableId requestId, StableId organizationId, StableId executorId,
                     StableId runId, EventCursor cursor);

    Cancellation.Ack cancel(Cancellation request);

    /** Unsupported checkpoint is a protocol result, not an unchecked exception. */
    default CheckpointResult checkpoint(RunnerContext context, StableId checkpointId) {
        return new CheckpointResult(context.requestId(), context.idempotencyKey(), context.runId(),
                OperationStatus.REJECTED, false, null, context.traceId(),
                new StructuredError("UNSUPPORTED_CAPABILITY", "checkpoint is not supported", false,
                        Map.of("capability", "CHECKPOINT"), context.traceId()));
    }

    /** Unsupported resume is a protocol result, not an unchecked exception. */
    default ResumeResult resume(ResumeContext context) {
        return new ResumeResult(context.requestId(), context.idempotencyKey(), context.runId(),
                OperationStatus.REJECTED, false, context.traceId(),
                new StructuredError("UNSUPPORTED_CAPABILITY", "resume is not supported", false,
                        Map.of("capability", "RESUME"), context.traceId()));
    }

    AgentResult result(StableId organizationId, StableId executorId, StableId runId);

    record StartResult(
            StableId requestId,
            StableId idempotencyKey,
            StableId runId,
            OperationStatus status,
            RunState state,
            StableId traceId,
            StructuredError error
    ) {
        public StartResult {
            requestId = java.util.Objects.requireNonNull(requestId, "start request id must not be null");
            idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "start idempotency key must not be null");
            runId = java.util.Objects.requireNonNull(runId, "start run id must not be null");
            status = java.util.Objects.requireNonNull(status, "start status must not be null");
            state = java.util.Objects.requireNonNull(state, "start state must not be null");
            traceId = java.util.Objects.requireNonNull(traceId, "start trace id must not be null");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requestId", requestId.value());
            result.put("idempotencyKey", idempotencyKey.value());
            result.put("runId", runId.value());
            result.put("status", status.name());
            result.put("state", state.name());
            result.put("traceId", traceId.value());
            if (error != null) result.put("error", error.toWire());
            return Map.copyOf(result);
        }
    }

    record EventPage(
            StableId requestId,
            StableId executorId,
            StableId organizationId,
            StableId runId,
            List<AgentEvent> events,
            EventCursor nextCursor,
            StableId traceId,
            StructuredError error
    ) {
        public EventPage {
            requestId = java.util.Objects.requireNonNull(requestId, "event request id must not be null");
            executorId = java.util.Objects.requireNonNull(executorId, "event executor id must not be null");
            organizationId = java.util.Objects.requireNonNull(organizationId, "event organization id must not be null");
            runId = java.util.Objects.requireNonNull(runId, "event run id must not be null");
            events = events == null ? List.of() : List.copyOf(events);
            nextCursor = java.util.Objects.requireNonNull(nextCursor, "next cursor must not be null");
            traceId = java.util.Objects.requireNonNull(traceId, "event trace id must not be null");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requestId", requestId.value());
            result.put("executorId", executorId.value());
            result.put("organizationId", organizationId.value());
            result.put("runId", runId.value());
            result.put("events", events.stream().map(AgentEvent::toWire).toList());
            result.put("nextCursor", nextCursor.toWire());
            result.put("traceId", traceId.value());
            if (error != null) result.put("error", error.toWire());
            return Map.copyOf(result);
        }
    }

    record CheckpointResult(
            StableId requestId,
            StableId idempotencyKey,
            StableId runId,
            OperationStatus status,
            boolean capabilitySupported,
            Checkpoint checkpoint,
            StableId traceId,
            StructuredError error
    ) {
        public CheckpointResult {
            requestId = java.util.Objects.requireNonNull(requestId, "checkpoint request id must not be null");
            idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "checkpoint key must not be null");
            runId = java.util.Objects.requireNonNull(runId, "checkpoint run id must not be null");
            status = java.util.Objects.requireNonNull(status, "checkpoint status must not be null");
            traceId = java.util.Objects.requireNonNull(traceId, "checkpoint trace id must not be null");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requestId", requestId.value());
            result.put("idempotencyKey", idempotencyKey.value());
            result.put("runId", runId.value());
            result.put("status", status.name());
            result.put("capabilitySupported", capabilitySupported);
            if (checkpoint != null) result.put("referenceId", checkpoint.checkpointId().value());
            result.put("traceId", traceId.value());
            if (error != null) result.put("error", error.toWire());
            return Map.copyOf(result);
        }
    }

    record ResumeResult(
            StableId requestId,
            StableId idempotencyKey,
            StableId runId,
            OperationStatus status,
            boolean capabilitySupported,
            StableId traceId,
            StructuredError error
    ) {
        public ResumeResult {
            requestId = java.util.Objects.requireNonNull(requestId, "resume request id must not be null");
            idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "resume key must not be null");
            runId = java.util.Objects.requireNonNull(runId, "resume run id must not be null");
            status = java.util.Objects.requireNonNull(status, "resume status must not be null");
            traceId = java.util.Objects.requireNonNull(traceId, "resume trace id must not be null");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requestId", requestId.value());
            result.put("idempotencyKey", idempotencyKey.value());
            result.put("runId", runId.value());
            result.put("status", status.name());
            result.put("capabilitySupported", capabilitySupported);
            result.put("traceId", traceId.value());
            if (error != null) result.put("error", error.toWire());
            return Map.copyOf(result);
        }
    }
}
