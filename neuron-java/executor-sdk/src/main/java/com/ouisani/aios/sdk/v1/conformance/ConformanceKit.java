package com.ouisani.aios.sdk.v1.conformance;

import com.ouisani.aios.sdk.v1.AgentEvent;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.OperationStatus;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StableId;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Independent, transport-neutral black-box conformance runner for Adapter
 * Protocol v1.  It drives only the public AgentRunner operations plus the
 * explicit probe boundary for host-specific negative/recovery scenarios.
 */
public final class ConformanceKit {
    public static final Duration DEFAULT_VALIDITY = Duration.ofDays(30);

    private ConformanceKit() {
    }

    public static ConformanceReport run(ConformanceTarget target) {
        return run(target, Instant.now(), DEFAULT_VALIDITY);
    }

    public static ConformanceReport run(ConformanceTarget target, Instant runAt,
                                        Duration validity) {
        Objects.requireNonNull(target, "conformance target");
        Objects.requireNonNull(runAt, "run time");
        Objects.requireNonNull(validity, "validity");
        if (validity.isZero() || validity.isNegative()) throw new IllegalArgumentException("validity must be positive");

        List<ConformanceReport.CaseResult> results = new ArrayList<>();
        ExecutorDescriptor descriptor = null;
        try (ConformanceTarget.ConformanceSession session = target.open("handshake", false)) {
            ExecutorDescriptor currentDescriptor = session.describe();
            descriptor = currentDescriptor;
            results.add(runCase(ConformanceCase.CONNECTED_HANDSHAKE, () -> {
                require(currentDescriptor.protocolVersion().isV1(), "protocol is not v1");
                require(currentDescriptor.executorId() != null, "executor identity is missing");
                require(!currentDescriptor.capabilities().isEmpty(), "capability manifest is empty");
                require(currentDescriptor.governance() != null, "governance declaration is missing");
                return ConformanceProbeResult.pass("v1 handshake, identity and capability manifest verified");
            }));
        } catch (Exception error) {
            results.add(failure(ConformanceCase.CONNECTED_HANDSHAKE, error));
        }

        ExecutorDescriptor verifiedDescriptor = descriptor;
        ConformanceLevel declared = verifiedDescriptor == null
                ? ConformanceLevel.NONE
                : ConformanceLevel.valueOf(verifiedDescriptor.governance().declaredLevel().name());

        results.add(runCase(ConformanceCase.CONNECTED_HEALTH_TRACE, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("health", false)) {
                var health = session.health(runAt);
                require(health.executorId().equals(session.describe().executorId()), "health executor scope mismatch");
                require(health.traceId() != null, "health trace is missing");
                require(health.observedAt().equals(runAt), "health timestamp was not preserved");
                return ConformanceProbeResult.pass("health state, scope and trace verified");
            }
        }));

        results.add(runCase(ConformanceCase.OBSERVED_EVENT_SCOPE, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("events", false)) {
                var context = session.context("events", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED,
                        "start was not accepted");
                var page = session.events(new StableId("events-request"), context.organizationId(),
                        context.executorId(), context.runId(), EventCursor.initial());
                require(page.error() == null, "event request returned an error");
                require(!page.events().isEmpty(), "no events were observed");
                long previous = 0;
                Set<StableId> ids = new HashSet<>();
                for (AgentEvent event : page.events()) {
                    require(event.organizationId().equals(context.organizationId()), "event organization leaked");
                    require(event.executorId().equals(context.executorId()), "event executor leaked");
                    require(event.runId().equals(context.runId()), "event run leaked");
                    require(event.sequence() > previous, "event sequence is not monotonic");
                    require(ids.add(event.eventId()), "duplicate event id in one page");
                    require(event.traceId() != null, "event trace is missing");
                    assertNoSensitive(event.toWire().toString(), session.sensitiveValues());
                    previous = event.sequence();
                }
                return ConformanceProbeResult.pass("scoped event identities and trace verified");
            }
        }));

        results.add(runCase(ConformanceCase.OBSERVED_CURSOR_ORDER, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("cursor", false)) {
                var context = session.context("cursor", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED, "start was not accepted");
                var first = session.events(new StableId("cursor-request-one"), context.organizationId(),
                        context.executorId(), context.runId(), EventCursor.initial());
                var second = session.events(new StableId("cursor-request-two"), context.organizationId(),
                        context.executorId(), context.runId(), first.nextCursor());
                long last = first.events().isEmpty() ? 0 : first.events().getLast().sequence();
                for (AgentEvent event : second.events()) require(event.sequence() > last, "cursor replay regressed");
                Set<StableId> firstIds = first.events().stream().map(AgentEvent::eventId).collect(java.util.stream.Collectors.toSet());
                require(second.events().stream().noneMatch(event -> firstIds.contains(event.eventId())),
                        "cursor returned a duplicate event");
                return ConformanceProbeResult.pass("cursor continuation and event de-duplication verified");
            }
        }));

        results.add(runCase(ConformanceCase.OBSERVED_RESULT_TRACE, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("result", false)) {
                var context = session.context("result", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED, "start was not accepted");
                AgentResult result = session.result(context.organizationId(), context.executorId(), context.runId());
                require(result.organizationId().equals(context.organizationId()), "result organization leaked");
                require(result.executorId().equals(context.executorId()), "result executor leaked");
                require(result.runId().equals(context.runId()), "result run leaked");
                require(result.traceId() != null, "result trace is missing");
                assertNoSensitive(result.toWire().toString(), session.sensitiveValues());
                return ConformanceProbeResult.pass("scoped structured result and trace verified");
            }
        }));

        results.add(runCase(ConformanceCase.OBSERVED_CROSS_RUN_EVENT_ISOLATION, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("cross-run", false)) {
                var context = session.context("cross-run-a", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED, "start was not accepted");
                var page = session.events(new StableId("cross-run-request"), context.organizationId(),
                        context.executorId(), new StableId("cross-run-b"), EventCursor.initial());
                require(page.events().isEmpty(), "events from another run were returned");
                return ConformanceProbeResult.pass("cross-run event isolation verified");
            }
        }));

        results.add(runCase(ConformanceCase.MANAGED_EXPIRED_LEASE, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("expired-lease", false)) {
                var context = session.context("expired-lease", runAt, true);
                var result = session.start(context);
                require(result.status() == OperationStatus.REJECTED, "expired lease was accepted");
                require(result.error() != null, "expired lease rejection has no structured error");
                return ConformanceProbeResult.pass("expired lease rejected before execution");
            }
        }));

        results.add(runCase(ConformanceCase.MANAGED_CANCEL_ACK, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("cancel-ack", true)) {
                var context = session.context("cancel-ack", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED, "start was not accepted");
                var ack = session.cancel(new Cancellation(new StableId("cancel-request"),
                        new StableId("cancel-key"), context.organizationId(), context.executorId(),
                        context.runId(), "conformance cancellation", runAt, context.traceId()));
                require(ack.confirmed(), "cancel was not confirmed");
                require(ack.status() == OperationStatus.CONFIRMED || ack.status() == OperationStatus.ALREADY_DONE,
                        "cancel status is not terminal");
                return ConformanceProbeResult.pass("cancel acknowledgement verified");
            }
        }));

        results.add(runCase(ConformanceCase.MANAGED_CANCEL_IDEMPOTENCY, () -> {
            try (ConformanceTarget.ConformanceSession session = target.open("cancel-idempotency", true)) {
                var context = session.context("cancel-idempotency", runAt, false);
                require(session.start(context).status() == OperationStatus.ACCEPTED, "start was not accepted");
                var request = new Cancellation(new StableId("cancel-repeat-request"),
                        new StableId("cancel-repeat-key"), context.organizationId(), context.executorId(),
                        context.runId(), "conformance cancellation", runAt, context.traceId());
                var first = session.cancel(request);
                var retry = session.cancel(request);
                require(first.confirmed(), "first cancel was not confirmed");
                require(retry.confirmed() || retry.status() == OperationStatus.ALREADY_DONE,
                        "cancel retry was not idempotent");
                return ConformanceProbeResult.pass("cancel idempotency verified");
            }
        }));

        for (ConformanceCase testCase : List.of(
                ConformanceCase.MANAGED_FORGED_IDENTITY,
                ConformanceCase.MANAGED_CAPACITY_AND_DISABLE,
                ConformanceCase.GOVERNED_ACTION_GATE,
                ConformanceCase.GOVERNED_APPROVAL_BOUNDARY,
                ConformanceCase.GOVERNED_DUPLICATE_ACTION,
                ConformanceCase.GOVERNED_CAPABILITY_ESCALATION,
                ConformanceCase.RECOVERABLE_CHECKPOINT_RESUME,
                ConformanceCase.RECOVERABLE_RESTART_IDEMPOTENCY,
                ConformanceCase.RECOVERABLE_REPLACEMENT_EVIDENCE)) {
            results.add(runProbe(target, testCase));
        }

        ConformanceLevel certified = highestPassingLevel(results);
        return new ConformanceReport(target.implementationId(),
                descriptor == null ? SchemaVersion.V1_0 : descriptor.protocolVersion(),
                runAt, runAt.plus(validity), declared, certified, results);
    }

    private static ConformanceReport.CaseResult runProbe(ConformanceTarget target, ConformanceCase testCase) {
        try (ConformanceTarget.ConformanceSession session = target.open(testCase.name(),
                testCase == ConformanceCase.MANAGED_CANCEL_ACK)) {
            ConformanceProbeResult result = session.probe(testCase);
            return new ConformanceReport.CaseResult(testCase, result.passed(),
                    safeDetail(result.detail(), session.sensitiveValues()), result.evidenceRefs());
        } catch (Exception error) {
            return failure(testCase, error);
        }
    }

    private static ConformanceReport.CaseResult runCase(ConformanceCase testCase,
                                                         ProbeSupplier supplier) {
        try {
            ConformanceProbeResult result = supplier.get();
            return new ConformanceReport.CaseResult(testCase, result.passed(), result.detail(), result.evidenceRefs());
        } catch (Exception error) {
            return failure(testCase, error);
        }
    }

    private static ConformanceReport.CaseResult failure(ConformanceCase testCase, Exception error) {
        String type = error.getClass().getSimpleName();
        String message = error.getMessage() == null ? "case failed" : error.getMessage();
        return new ConformanceReport.CaseResult(testCase, false,
                type + ": " + message.replaceAll("[\\r\\n]+", " "), List.of());
    }

    private static ConformanceLevel highestPassingLevel(List<ConformanceReport.CaseResult> results) {
        EnumMap<ConformanceLevel, Boolean> levels = new EnumMap<>(ConformanceLevel.class);
        for (ConformanceLevel level : ConformanceLevel.values()) {
            if (level == ConformanceLevel.NONE) continue;
            boolean pass = results.stream().filter(result -> result.testCase().level().ordinal() <= level.ordinal())
                    .allMatch(ConformanceReport.CaseResult::passed);
            levels.put(level, pass);
        }
        ConformanceLevel highest = ConformanceLevel.NONE;
        for (ConformanceLevel level : ConformanceLevel.values()) {
            if (Boolean.TRUE.equals(levels.get(level))) highest = level;
        }
        return highest;
    }

    private static String safeDetail(String detail, Set<String> sensitiveValues) {
        String safe = detail == null || detail.isBlank() ? "probe completed" : detail;
        for (String sensitive : sensitiveValues) {
            if (sensitive != null && !sensitive.isBlank()) safe = safe.replace(sensitive, "[REDACTED]");
        }
        return safe.replaceAll("[\\r\\n]+", " ");
    }

    private static void assertNoSensitive(String output, Set<String> sensitiveValues) {
        for (String sensitive : sensitiveValues) {
            if (sensitive != null && !sensitive.isBlank() && output.contains(sensitive)) {
                throw new IllegalStateException("sensitive value appeared in protocol output");
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    @FunctionalInterface
    private interface ProbeSupplier {
        ConformanceProbeResult get() throws Exception;
    }
}
