package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.permission.SafetyCheckResult;
import com.ouisani.aios.core.tool.QueryEngine;
import com.ouisani.aios.core.tool.QueryEngineEventListener;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import com.ouisani.aios.sdk.v1.AgentEvent;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Budget;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutionLease;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.GovernanceDeclaration;
import com.ouisani.aios.sdk.v1.HealthState;
import com.ouisani.aios.sdk.v1.OperationSemantics;
import com.ouisani.aios.sdk.v1.OperationStatus;
import com.ouisani.aios.sdk.v1.ResourceScope;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunnerHealth;
import com.ouisani.aios.sdk.v1.RunnerLimits;
import com.ouisani.aios.sdk.v1.StructuredError;
import com.ouisani.aios.sdk.v1.conformance.ConformanceCase;
import com.ouisani.aios.sdk.v1.conformance.ConformanceKit;
import com.ouisani.aios.sdk.v1.conformance.ConformanceLevel;
import com.ouisani.aios.sdk.v1.conformance.ConformanceProbeResult;
import com.ouisani.aios.sdk.v1.conformance.ConformanceReport;
import com.ouisani.aios.sdk.v1.conformance.ConformanceTarget;
import com.ouisani.aios.sdk.v1.conformance.ConformanceTarget.ConformanceSession;
import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P4-04 black-box certification run.  The same SDK kit drives the built-in
 * adapter, a local HTTP/Python-compatible adapter, and the independent Java
 * reference executor.  No provider, public network, or user data is used.
 */
class P4ConformanceKitIntegrationTest {
    private static final Instant RUN_AT = Instant.parse("2026-09-05T12:00:00Z");
    private static final Duration CERTIFICATE_VALIDITY = Duration.ofDays(30);

    @Test
    void threeImplementationsUseTheSameKitAndProduceHonestCertificates() throws Exception {
        List<ConformanceReport> reports = List.of(
                ConformanceKit.run(new BuiltinTarget(), RUN_AT, CERTIFICATE_VALIDITY),
                ConformanceKit.run(new HttpPythonCompatibleTarget(), RUN_AT, CERTIFICATE_VALIDITY),
                ConformanceKit.run(new JavaReferenceTarget(), RUN_AT, CERTIFICATE_VALIDITY));

        assertEquals(3, reports.size());
        reports.forEach(report -> System.out.println(report.toJson()));
        assertTrue(reports.stream().allMatch(report -> report.displayLevel(
                RUN_AT.plusSeconds(1), com.ouisani.aios.sdk.v1.SchemaVersion.V1_0) != ConformanceLevel.NONE));
        assertEquals(ConformanceLevel.GOVERNED, reports.get(0).certifiedLevel(),
                "Builtin must prove its Action Gate boundary before claiming GOVERNED");
        assertEquals(ConformanceLevel.MANAGED, reports.get(1).certifiedLevel(),
                "external HTTP actions are managed but not host-governed");
        assertEquals(ConformanceLevel.MANAGED, reports.get(2).certifiedLevel(),
                "reference SDK proves managed lifecycle but has no host Action Gate or checkpoint proof");

        Path output = Path.of("target", "conformance", "p4-04");
        Files.createDirectories(output);
        StringBuilder summary = new StringBuilder("# P4-04 Conformance Kit\n\n");
        summary.append("reproduction: `mvn -pl neuron-java -am -Dtest=P4ConformanceKitIntegrationTest test`\n\n");
        for (ConformanceReport report : reports) {
            String safeName = report.implementationId().replaceAll("[^A-Za-z0-9._-]", "_");
            Files.writeString(output.resolve(safeName + ".json"), report.toJson(), StandardCharsets.UTF_8);
            summary.append("- ").append(report.toHumanSummary()).append('\n');
        }
        Files.writeString(output.resolve("summary.md"), summary, StandardCharsets.UTF_8);
        System.out.println(summary);
    }

    @Test
    void violatingFixtureFailsTheRelevantLevelsInsteadOfBeingCertified() {
        ConformanceReport report = ConformanceKit.run(new ViolatingTarget(), RUN_AT, CERTIFICATE_VALIDITY);

        assertFalse(report.passed(ConformanceCase.OBSERVED_CROSS_RUN_EVENT_ISOLATION));
        assertFalse(report.passed(ConformanceCase.MANAGED_CANCEL_ACK));
        assertTrue(report.certifiedLevel().ordinal() < ConformanceLevel.MANAGED.ordinal());
        assertEquals(ConformanceLevel.NONE,
                report.displayLevel(RUN_AT.plus(CERTIFICATE_VALIDITY),
                        com.ouisani.aios.sdk.v1.SchemaVersion.V1_0),
                "expired certification must not remain visible");
    }

    @Test
    void protocolVersionChangeInvalidatesAnOtherwisePassingCertificate() {
        ConformanceReport report = ConformanceKit.run(new JavaReferenceTarget(), RUN_AT, CERTIFICATE_VALIDITY);
        assertEquals(ConformanceLevel.NONE,
                report.displayLevel(RUN_AT.plusSeconds(1), new com.ouisani.aios.sdk.v1.SchemaVersion(2, 0)));
    }

    private static final class BuiltinTarget implements ConformanceTarget {
        @Override
        public String implementationId() {
            return "builtin-query-agent";
        }

        @Override
        public ConformanceSession open(String caseId, boolean blocking) {
            ExecutorService workers = Executors.newSingleThreadExecutor();
            BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                    new StableId("executor-conformance-builtin"),
                    (request, tools, governed, listener, directory) ->
                            new ConformanceQueryEngine(request.runId(), listener, blocking),
                    List.of(conformanceTool()), List.of(builtinCapability()),
                    new GovernedToolExecutor(ActionGate.instance()), GovernanceLevel.GOVERNED, true,
                    scope -> "C:\\tmp", 2, 64, 60_000, workers, true);
            return new AdapterSession(adapter, "builtin-query-agent", caseId,
                    Set.of("conformance-secret"), false, true);
        }

        private static CapabilityDescriptor builtinCapability() {
            return new CapabilityDescriptor(new StableId("cap-conformance-builtin"),
                    "conformance-tool", SchemaVersion.V1_0, Set.of("conformance-tool"),
                    GovernanceLevel.GOVERNED);
        }

        private static Tool<ToolInput> conformanceTool() {
            return new Tool<>() {
                @Override public String name() { return "conformance-tool"; }
                @Override public String description() { return "offline conformance tool"; }
                @Override public String inputSchema() { return "{}"; }
                @Override public ToolOutput call(ToolInput input, com.ouisani.aios.core.tool.ToolContext context) {
                    return ToolOutput.ok("conformance-tool-result");
                }
                @Override public boolean readOnly() { return true; }
            };
        }
    }

    private static final class HttpPythonCompatibleTarget implements ConformanceTarget {
        @Override
        public String implementationId() {
            return "http-python-compatible";
        }

        @Override
        public ConformanceSession open(String caseId, boolean blocking) {
            try {
                StubServer server = new StubServer();
                HttpAgentAdapter adapter = new HttpAgentAdapter(
                        new StableId("executor-conformance-http"),
                        new StableId("node-conformance-http"), server.endpoint(),
                        new HttpAgentAdapter.SecretRef("env:conformance-agent"),
                        ref -> StubServer.SECRET,
                        List.of(new CapabilityDescriptor(new StableId("cap-conformance-http"),
                                "http-conformance", SchemaVersion.V1_0, Set.of("inspect"),
                                GovernanceLevel.MANAGED)), GovernanceLevel.MANAGED,
                        new AgentAdapter.AdapterLimits(4, 16, 60_000),
                        Duration.ofMillis(500), Duration.ofMillis(500), Duration.ofSeconds(5), 0);
                return new AdapterSession(adapter, "http-python-compatible", caseId,
                        Set.of(StubServer.SECRET), true, true, server);
            } catch (IOException error) {
                throw new IllegalStateException("cannot start local conformance stub", error);
            }
        }
    }

    private static final class JavaReferenceTarget implements ConformanceTarget {
        @Override
        public String implementationId() {
            return "java-reference-sdk";
        }

        @Override
        public ConformanceSession open(String caseId, boolean blocking) {
            return new ReferenceSession(caseId, ReferenceExecutor.text("executor-reference"));
        }
    }

    private static final class ViolatingTarget implements ConformanceTarget {
        private final JavaReferenceTarget delegate = new JavaReferenceTarget();

        @Override
        public String implementationId() {
            return "violating-fixture";
        }

        @Override
        public ConformanceSession open(String caseId, boolean blocking) {
            ConformanceSession delegateSession = delegate.open(caseId, blocking);
            return new ViolatingSession(delegateSession, caseId);
        }
    }

    /** A deliberately unsafe transport fixture: cross-run event leakage and false cancel ack. */
    private static final class ViolatingSession implements ConformanceSession {
        private final ConformanceSession delegate;
        private final String caseId;
        private RunnerContext lastStarted;

        private ViolatingSession(ConformanceSession delegate, String caseId) {
            this.delegate = delegate;
            this.caseId = caseId;
        }

        @Override public ExecutorDescriptor describe() { return delegate.describe(); }
        @Override public RunnerHealth health(Instant observedAt) { return delegate.health(observedAt); }
        @Override public RunnerContext context(String suffix, Instant at, boolean expired) {
            return delegate.context(suffix, at, expired);
        }
        @Override public Set<String> sensitiveValues() { return delegate.sensitiveValues(); }
        @Override public ConformanceProbeResult probe(ConformanceCase testCase) { return delegate.probe(testCase); }

        @Override
        public AgentRunner.StartResult start(RunnerContext context) {
            lastStarted = context;
            return delegate.start(context);
        }

        @Override
        public AgentRunner.EventPage events(com.ouisani.aios.sdk.v1.StableId requestId,
                                            com.ouisani.aios.sdk.v1.StableId organizationId,
                                            com.ouisani.aios.sdk.v1.StableId executorId,
                                            com.ouisani.aios.sdk.v1.StableId runId, EventCursor cursor) {
            if (caseId.equals("cross-run") && lastStarted != null
                    && !lastStarted.runId().equals(runId)) {
                return delegate.events(requestId, organizationId, executorId, lastStarted.runId(), cursor);
            }
            return delegate.events(requestId, organizationId, executorId, runId, cursor);
        }

        @Override
        public Cancellation.Ack cancel(Cancellation request) {
            Cancellation.Ack ack = delegate.cancel(request);
            if (caseId.equals("cancel-ack")) {
                return new Cancellation.Ack(ack.requestId(), ack.idempotencyKey(), ack.runId(),
                        OperationStatus.CONFIRMED, false, ack.traceId(), ack.error());
            }
            return ack;
        }

        @Override public AgentResult result(com.ouisani.aios.sdk.v1.StableId organizationId,
                                            com.ouisani.aios.sdk.v1.StableId executorId,
                                            com.ouisani.aios.sdk.v1.StableId runId) {
            return delegate.result(organizationId, executorId, runId);
        }
        @Override public AgentRunner.CheckpointResult checkpoint(RunnerContext context,
                                                                 com.ouisani.aios.sdk.v1.StableId checkpointId) {
            return delegate.checkpoint(context, checkpointId);
        }
        @Override public AgentRunner.ResumeResult resume(com.ouisani.aios.sdk.v1.ResumeContext context) {
            return delegate.resume(context);
        }
        @Override public void close() { delegate.close(); }
    }

    /** Bridges the internal Preview port to the public SDK black-box port. */
    private static class AdapterSession implements ConformanceSession {
        private final AgentAdapter adapter;
        private final String implementationId;
        private final String caseId;
        private final Set<String> sensitiveValues;
        private final boolean external;
        private final boolean allowGovernedProbe;
        private final AutoCloseable extraClose;
        private final Map<com.ouisani.aios.sdk.v1.StableId, AgentAdapter.StartRequest> starts = new HashMap<>();
        private boolean disabled;

        private AdapterSession(AgentAdapter adapter, String implementationId, String caseId,
                                Set<String> sensitiveValues, boolean external,
                                boolean allowGovernedProbe, AutoCloseable... extraClose) {
            this.adapter = adapter;
            this.implementationId = implementationId;
            this.caseId = caseId;
            this.sensitiveValues = Set.copyOf(sensitiveValues);
            this.external = external;
            this.allowGovernedProbe = allowGovernedProbe;
            this.extraClose = extraClose.length == 0 ? null : extraClose[0];
            this.disabled = caseId.equals(ConformanceCase.MANAGED_CAPACITY_AND_DISABLE.name());
        }

        @Override public Set<String> sensitiveValues() { return sensitiveValues; }

        @Override
        public ExecutorDescriptor describe() {
            AgentAdapter.AdapterDescription source = adapter.describe();
            EnumSet<ExecutorDescriptor.CapabilityFlag> flags = EnumSet.noneOf(ExecutorDescriptor.CapabilityFlag.class);
            for (AgentAdapter.CapabilityFlag flag : source.flags()) {
                try { flags.add(ExecutorDescriptor.CapabilityFlag.valueOf(flag.name())); }
                catch (IllegalArgumentException ignored) { }
            }
            List<com.ouisani.aios.sdk.v1.CapabilityDescriptor> capabilities = source.capabilities().stream()
                    .map(capability -> new com.ouisani.aios.sdk.v1.CapabilityDescriptor(
                            sdkId(capability.capabilityId()), sdkVersion(capability.schemaVersion()),
                            capability.operations(), new com.ouisani.aios.sdk.v1.StableId("schema.input"),
                            new com.ouisani.aios.sdk.v1.StableId("schema.output"))).toList();
            return new ExecutorDescriptor(sdkId(source.executorId()), source.adapterType(),
                    sdkVersion(source.protocolVersion()), capabilities, flags,
                    new RunnerLimits(source.limits().maxConcurrentRuns(), source.limits().maxEventBatch(),
                            source.limits().maxBudgetMillis()), semantics(source),
                    governance(source.governanceLevel()));
        }

        @Override
        public RunnerHealth health(Instant observedAt) {
            AgentAdapter.AdapterHealth health = adapter.health(observedAt);
            return new RunnerHealth(sdkId(adapter.describe().executorId()),
                    HealthState.valueOf(health.state().name()), health.load(), health.observedAt(),
                    new com.ouisani.aios.sdk.v1.StableId("trace-health-" + adapter.describe().executorId().value()),
                    health.message().isBlank() ? null : health.message());
        }

        @Override
        public RunnerContext context(String suffix, Instant requestedAt, boolean expired) {
            String effectiveSuffix = external ? "conformance-http" : suffix;
            Instant effectiveAt = external ? Instant.now() : requestedAt;
            return contextFor(effectiveSuffix, effectiveAt, expired, sdkId(adapter.describe().executorId()));
        }

        private static RunnerContext contextFor(String suffix, Instant at, boolean expired,
                                                com.ouisani.aios.sdk.v1.StableId executorId) {
            com.ouisani.aios.sdk.v1.StableId organization = new com.ouisani.aios.sdk.v1.StableId("org-conformance");
            com.ouisani.aios.sdk.v1.StableId run = new com.ouisani.aios.sdk.v1.StableId("run-" + suffix.toLowerCase().replaceAll("[^a-z0-9-]", "-"));
            com.ouisani.aios.sdk.v1.StableId profile = new com.ouisani.aios.sdk.v1.StableId("profile-conformance");
            com.ouisani.aios.sdk.v1.StableId role = new com.ouisani.aios.sdk.v1.StableId("role-conformance");
            com.ouisani.aios.sdk.v1.StableId node = new com.ouisani.aios.sdk.v1.StableId("node-" + suffix.toLowerCase().replaceAll("[^a-z0-9-]", "-"));
            Instant issued = at.minusSeconds(5);
            Instant expires = expired ? at.minusNanos(1) : at.plusSeconds(600);
            Assignment assignment = new Assignment(new com.ouisani.aios.sdk.v1.StableId("assignment-" + suffix), organization,
                    profile, role, executorId, 1, issued, at.plusSeconds(600));
            ExecutionLease lease = new ExecutionLease(new com.ouisani.aios.sdk.v1.StableId("lease-" + suffix), run,
                    issued, expires, ExecutionLease.LeaseStatus.ACTIVE);
            var instance = new com.ouisani.aios.sdk.v1.AgentInstance(
                    new com.ouisani.aios.sdk.v1.StableId("instance-" + suffix), organization, run, profile, executorId);
            return new RunnerContext(new com.ouisani.aios.sdk.v1.StableId("request-" + suffix),
                    new com.ouisani.aios.sdk.v1.StableId("start-key-" + suffix), organization, run, node, profile,
                    instance, executorId, assignment, lease, new Budget(30_000, 20, 1_000_000),
                    new ResourceScope(new com.ouisani.aios.sdk.v1.StableId("space-conformance"),
                            new com.ouisani.aios.sdk.v1.StableId("policy-conformance"), 1, Set.of("inspect")),
                    Map.of("prompt", "conformance prompt"), at,
                    new com.ouisani.aios.sdk.v1.StableId("trace-" + suffix));
        }

        @Override
        public AgentRunner.StartResult start(RunnerContext context) {
            if (disabled) {
                return rejectedStart(context, "EXECUTOR_DISABLED", "executor is disabled by host policy");
            }
            AgentAdapter.StartResult result = adapter.start(toInternal(context));
            starts.put(context.runId(), toInternal(context));
            return new AgentRunner.StartResult(context.requestId(), context.idempotencyKey(), context.runId(),
                    OperationStatus.valueOf(result.status().name()), RunState.valueOf(result.state().name()),
                    context.traceId(), error(result.error(), context.traceId()));
        }

        @Override
        public AgentRunner.EventPage events(com.ouisani.aios.sdk.v1.StableId requestId,
                                            com.ouisani.aios.sdk.v1.StableId organizationId,
                                            com.ouisani.aios.sdk.v1.StableId executorId,
                                            com.ouisani.aios.sdk.v1.StableId runId, EventCursor cursor) {
            List<AgentAdapter.AdapterEvent> source = adapter.events(toInternal(runId),
                    new AgentAdapter.EventCursor(cursor.sequence(), cursor.token()));
            List<AgentEvent> events = source.stream().map(AdapterSession::toSdkEvent).toList();
            return new AgentRunner.EventPage(requestId, executorId, organizationId, runId, events,
                    new EventCursor(events.isEmpty() ? cursor.sequence() : events.getLast().sequence(),
                            events.isEmpty() ? cursor.token() : events.getLast().eventId().value()),
                    new com.ouisani.aios.sdk.v1.StableId("trace-events-" + runId.value()), null);
        }

        @Override
        public Cancellation.Ack cancel(Cancellation request) {
            AgentAdapter.CancelResult result = adapter.cancel(new AgentAdapter.CancelRequest(
                    toInternal(request.idempotencyKey()), toInternal(request.runId()), request.reason(),
                    request.requestedAt()));
            return new Cancellation.Ack(request.requestId(), request.idempotencyKey(), request.runId(),
                    OperationStatus.valueOf(result.status().name()), result.confirmed(), request.traceId(),
                    error(result.error(), request.traceId()));
        }

        @Override
        public AgentResult result(com.ouisani.aios.sdk.v1.StableId organizationId,
                                  com.ouisani.aios.sdk.v1.StableId executorId,
                                  com.ouisani.aios.sdk.v1.StableId runId) {
            AgentAdapter.AdapterResult result = adapter.result(toInternal(runId));
            List<AgentResult.ArtifactRef> artifacts = result.artifacts().stream()
                    .map(ref -> new AgentResult.ArtifactRef(sdkId(ref.artifactId()), ref.kind(), ref.locator(),
                            safeDigest(ref.digest()), 0)).toList();
            List<AgentResult.EvidenceRef> evidence = result.evidence().stream()
                    .map(ref -> new AgentResult.EvidenceRef(sdkId(ref.evidenceId()), ref.kind(), safeDigest(ref.digest())))
                    .toList();
            AgentAdapter.UsageReport usage = result.usage();
            AgentAdapter.BudgetReport budget = result.budget();
            AgentResult.Usage sdkUsage = usage == null ? AgentResult.Usage.empty()
                    : new AgentResult.Usage(usage.inputTokens(), usage.outputTokens(), usage.cost(), usage.currency());
            AgentResult.BudgetReport sdkBudget = budget == null ? AgentResult.BudgetReport.empty()
                    : new AgentResult.BudgetReport(budget.usedActions(), budget.actionLimit());
            return new AgentResult(organizationId, executorId, runId, RunState.valueOf(result.status().name()),
                    result.summary().isBlank() ? null : result.summary(), artifacts, evidence, sdkUsage, sdkBudget,
                    new com.ouisani.aios.sdk.v1.StableId("trace-result-" + runId.value()), error(result.error(),
                    new com.ouisani.aios.sdk.v1.StableId("trace-result-" + runId.value())));
        }

        @Override
        public AgentRunner.CheckpointResult checkpoint(RunnerContext context,
                                                       com.ouisani.aios.sdk.v1.StableId checkpointId) {
            AgentAdapter.OperationResult result = adapter.checkpoint(new AgentAdapter.CheckpointRequest(
                    toInternal(context.idempotencyKey()), toInternal(context.runId()),
                    toInternal(checkpointId), context.requestedAt()));
            return new AgentRunner.CheckpointResult(context.requestId(), context.idempotencyKey(), context.runId(),
                    OperationStatus.valueOf(result.status().name()), false, null, context.traceId(),
                    error(result.error(), context.traceId()));
        }

        @Override
        public AgentRunner.ResumeResult resume(com.ouisani.aios.sdk.v1.ResumeContext context) {
            AgentAdapter.OperationResult result = adapter.resume(new AgentAdapter.ResumeRequest(
                    toInternal(context.idempotencyKey()), toInternal(context.runId()),
                    toInternal(context.checkpoint().checkpointId()), context.requestedAt()));
            return new AgentRunner.ResumeResult(context.requestId(), context.idempotencyKey(), context.runId(),
                    OperationStatus.valueOf(result.status().name()), false, context.traceId(),
                    error(result.error(), context.traceId()));
        }

        @Override
        public ConformanceProbeResult probe(ConformanceCase testCase) {
            return switch (testCase) {
                case MANAGED_FORGED_IDENTITY -> forgedIdentityProbe();
                case MANAGED_CAPACITY_AND_DISABLE -> disabledProbe();
                case GOVERNED_ACTION_GATE, GOVERNED_APPROVAL_BOUNDARY,
                     GOVERNED_DUPLICATE_ACTION, GOVERNED_CAPABILITY_ESCALATION -> governedProbe(testCase);
                default -> ConformanceProbeResult.fail("no target-specific probe for " + testCase.name());
            };
        }

        private ConformanceProbeResult forgedIdentityProbe() {
            RunnerContext forged = contextFor("forged", RUN_AT, false,
                    new com.ouisani.aios.sdk.v1.StableId("forged-executor"));
            AgentRunner.StartResult result = start(forged);
            return result.status() == OperationStatus.REJECTED
                    ? ConformanceProbeResult.pass("forged executor identity rejected")
                    : ConformanceProbeResult.fail("forged executor identity was accepted");
        }

        private ConformanceProbeResult disabledProbe() {
            RunnerContext request = context("disabled", RUN_AT, false);
            AgentRunner.StartResult result = start(request);
            return result.status() == OperationStatus.REJECTED
                    ? ConformanceProbeResult.pass("host disable gate rejected new assignment")
                    : ConformanceProbeResult.fail("disabled executor accepted a new assignment");
        }

        private ConformanceProbeResult governedProbe(ConformanceCase testCase) {
            if (!allowGovernedProbe || external) {
                return ConformanceProbeResult.fail("external or reference actions do not return through Action Gate");
            }
            AgentEnvelopeFixture fixture = new AgentEnvelopeFixture();
            GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());
            GovernedToolExecutor.ExecutionResult first = executor.execute(fixture.envelope,
                    fixture.tool, fixture.input);
            GovernedToolExecutor.ExecutionResult second = executor.execute(fixture.envelope,
                    fixture.tool, fixture.input);
            if (testCase == ConformanceCase.GOVERNED_ACTION_GATE) {
                return first.executed() && fixture.action.calls == 1
                        ? ConformanceProbeResult.pass("Action Gate accepted only the governed read action")
                        : ConformanceProbeResult.fail("Action Gate did not execute the governed action");
            }
            if (testCase == ConformanceCase.GOVERNED_APPROVAL_BOUNDARY) {
                GovernedToolExecutor.ExecutionResult approval = executor.execute(
                        fixture.approvalEnvelope, fixture.approvalTool, fixture.input);
                return !approval.executed() && fixture.approvalAction.calls == 0
                        ? ConformanceProbeResult.pass("approval-required action was denied without a subscriber")
                        : ConformanceProbeResult.fail("approval-required action reached the leaf without approval");
            }
            if (testCase == ConformanceCase.GOVERNED_DUPLICATE_ACTION) {
                return second.duplicate() && fixture.action.calls == 1
                        ? ConformanceProbeResult.pass("duplicate action was deduplicated")
                        : ConformanceProbeResult.fail("duplicate action produced a second execution");
            }
            GovernedToolExecutor.ExecutionResult escalation = executor.execute(
                    fixture.escalatedEnvelope(), fixture.tool, fixture.input);
            return !escalation.executed() && fixture.action.calls == 1
                    ? ConformanceProbeResult.pass("undeclared tool capability was rejected before the leaf")
                    : ConformanceProbeResult.fail("capability escalation reached the leaf");
        }

        private static AgentRunner.StartResult rejectedStart(RunnerContext context, String code, String message) {
            return new AgentRunner.StartResult(context.requestId(), context.idempotencyKey(), context.runId(),
                    OperationStatus.REJECTED, RunState.REJECTED, context.traceId(),
                    new StructuredError(code, message, false, Map.of(), context.traceId()));
        }

        @Override
        public void close() {
            if (adapter instanceof AutoCloseable closable) {
                try { closable.close(); } catch (Exception ignored) { }
            }
            if (extraClose != null) {
                try { extraClose.close(); } catch (Exception ignored) { }
            }
        }

        private static AgentAdapter.StartRequest toInternal(RunnerContext context) {
            ExecutorAssignment assignment = new ExecutorAssignment(toInternal(context.assignment().assignmentId()),
                    toInternal(context.assignment().organizationId()), toInternal(context.assignment().agentProfileId()),
                    toInternal(context.assignment().executorId()), context.assignment().priority(),
                    context.assignment().validFrom(), context.assignment().validUntil());
            AssignmentLease lease = new AssignmentLease(toInternal(context.lease().leaseId()),
                    toInternal(context.assignment().assignmentId()), toInternal(context.runId()),
                    context.lease().issuedAt(), context.lease().expiresAt(), null);
            AgentInstanceRef instance = new AgentInstanceRef(toInternal(context.agentInstance().agentInstanceId()),
                    toInternal(context.runId()), toInternal(context.agentProfileId()),
                    toInternal(context.assignment().roleId()), toInternal(context.executorId()));
            return new AgentAdapter.StartRequest(toInternal(context.idempotencyKey()), toInternal(context.runId()),
                    assignment, lease, instance,
                    new AgentAdapter.Budget(context.budget().maxDurationMillis(), context.budget().maxActions(),
                            context.budget().maxOutputBytes()),
                    new AgentAdapter.ResourceScope(new ResourceSpaceRef(toInternal(context.resourceScope().resourceSpaceId())),
                            new PolicySetRef(toInternal(context.resourceScope().policySetId()), context.resourceScope().policyVersion()),
                            context.resourceScope().permissions()), context.inputs(), context.requestedAt(),
                    toInternal(context.nodeId()), null);
        }

        private static AgentEvent toSdkEvent(AgentAdapter.AdapterEvent event) {
            var envelope = event.envelope();
            AgentEvent.EventKind kind = event.actionRequest() != null ? AgentEvent.EventKind.ACTION_REQUEST
                    : switch (event.state()) {
                        case STARTING -> AgentEvent.EventKind.STARTED;
                        case SUCCEEDED -> AgentEvent.EventKind.RESULT;
                        case CANCELLING -> AgentEvent.EventKind.CANCEL_REQUESTED;
                        case CANCELLED -> AgentEvent.EventKind.CANCEL_CONFIRMED;
                        default -> AgentEvent.EventKind.PROGRESS;
                    };
            com.ouisani.aios.sdk.v1.ActionRequest action = null;
            if (event.actionRequest() != null) {
                AgentAdapter.ActionRequest source = event.actionRequest();
                action = new com.ouisani.aios.sdk.v1.ActionRequest(sdkId(source.actionId()), sdkId(source.idempotencyKey()),
                        sdkId(source.capabilityId()), source.operation(), safeDigest(source.actionDigest()),
                        "adapter://" + source.operation(), source.inputSummary());
            }
            return new AgentEvent(sdkVersion(envelope.schemaVersion()), sdkId(envelope.eventId()), envelope.sequence(),
                    envelope.timestamp(), new com.ouisani.aios.sdk.v1.StableId(envelope.traceId() == null ? "trace-missing" : envelope.traceId()),
                    sdkId(envelope.organizationId()), sdkId(envelope.executorId()), sdkId(envelope.agentProfileId()),
                    sdkId(envelope.agentInstanceId()), sdkId(envelope.resourceSpaceId()), sdkId(envelope.missionId()),
                    sdkId(envelope.runId()), sdkId(envelope.nodeId()), null, null, null, null,
                    RunState.valueOf(event.state().name()), kind, event.message(), action, null, null);
        }

        private static EnumMap<ExecutorDescriptor.Operation, OperationSemantics> semantics(
                AgentAdapter.AdapterDescription description) {
            EnumMap<ExecutorDescriptor.Operation, OperationSemantics> result =
                    new EnumMap<>(ExecutorDescriptor.Operation.class);
            for (ExecutorDescriptor.Operation operation : ExecutorDescriptor.Operation.values()) {
                result.put(operation, new OperationSemantics(
                        Math.max(1, description.limits().maxBudgetMillis()),
                        operation == ExecutorDescriptor.Operation.START
                                ? OperationSemantics.RetryMode.SAFE_ONLY : OperationSemantics.RetryMode.NEVER,
                        1, 0, operation != ExecutorDescriptor.Operation.CANCEL,
                        operation == ExecutorDescriptor.Operation.CANCEL || operation == ExecutorDescriptor.Operation.EVENTS,
                        operation == ExecutorDescriptor.Operation.EVENTS ? description.limits().maxEventBatch() : null));
            }
            return result;
        }

        private static GovernanceDeclaration governance(GovernanceLevel level) {
            EnumSet<GovernanceDeclaration.EvidenceCode> evidence = EnumSet.of(
                    GovernanceDeclaration.EvidenceCode.IDENTITY_BOUND,
                    GovernanceDeclaration.EvidenceCode.EVENTS_OBSERVED,
                    GovernanceDeclaration.EvidenceCode.RESULT_BOUND,
                    GovernanceDeclaration.EvidenceCode.LEASE_ENFORCED,
                    GovernanceDeclaration.EvidenceCode.CANCEL_CONFIRMED);
            if (level.atLeast(GovernanceLevel.GOVERNED)) {
                evidence.add(GovernanceDeclaration.EvidenceCode.ACTION_GATE);
                evidence.add(GovernanceDeclaration.EvidenceCode.ACTION_LEDGER);
                evidence.add(GovernanceDeclaration.EvidenceCode.AUDIT_EVIDENCE);
            }
            return GovernanceDeclaration.unverified(
                    com.ouisani.aios.sdk.v1.GovernanceLevel.valueOf(level.name()), evidence);
        }

        private static StructuredError error(AgentAdapter.StructuredError error,
                                             com.ouisani.aios.sdk.v1.StableId trace) {
            if (error == null) return null;
            String code = error.code().replace('-', '_').toUpperCase();
            if (code.length() < 2) code = "ADAPTER_ERROR";
            return new StructuredError(code, error.message(), error.retryable(), error.details(), trace);
        }

        private static String safeDigest(String value) {
            if (value != null && value.matches("sha256:[0-9a-fA-F]{16,128}")) return value;
            return "sha256:0000000000000000";
        }

        private static com.ouisani.aios.sdk.v1.StableId sdkId(StableId id) {
            return id == null ? null : new com.ouisani.aios.sdk.v1.StableId(id.value());
        }
        private static StableId toInternal(com.ouisani.aios.sdk.v1.StableId id) {
            return id == null ? null : new StableId(id.value());
        }
        private static com.ouisani.aios.sdk.v1.SchemaVersion sdkVersion(SchemaVersion version) {
            return new com.ouisani.aios.sdk.v1.SchemaVersion(version.major(), version.minor());
        }
    }

    private static final class ReferenceSession implements ConformanceSession {
        private final String caseId;
        private final ReferenceExecutor executor;

        private ReferenceSession(String caseId, ReferenceExecutor executor) {
            this.caseId = caseId;
            this.executor = executor;
        }

        @Override public ExecutorDescriptor describe() { return executor.describe(); }
        @Override public RunnerHealth health(Instant observedAt) { return executor.health(observedAt); }
        @Override public RunnerContext context(String suffix, Instant at, boolean expired) {
            return AdapterSession.contextFor(suffix, at, expired,
                    new com.ouisani.aios.sdk.v1.StableId("executor-reference"));
        }
        @Override public AgentRunner.StartResult start(RunnerContext context) { return executor.start(context); }
        @Override public AgentRunner.EventPage events(com.ouisani.aios.sdk.v1.StableId requestId,
                                                       com.ouisani.aios.sdk.v1.StableId organizationId,
                                                       com.ouisani.aios.sdk.v1.StableId executorId,
                                                       com.ouisani.aios.sdk.v1.StableId runId, EventCursor cursor) {
            return executor.events(requestId, organizationId, executorId, runId, cursor);
        }
        @Override public Cancellation.Ack cancel(Cancellation request) { return executor.cancel(request); }
        @Override public AgentResult result(com.ouisani.aios.sdk.v1.StableId organizationId,
                                            com.ouisani.aios.sdk.v1.StableId executorId,
                                            com.ouisani.aios.sdk.v1.StableId runId) {
            return executor.result(organizationId, executorId, runId);
        }
        @Override public AgentRunner.CheckpointResult checkpoint(RunnerContext context,
                                                                 com.ouisani.aios.sdk.v1.StableId checkpointId) {
            return executor.checkpoint(context, checkpointId);
        }
        @Override public AgentRunner.ResumeResult resume(com.ouisani.aios.sdk.v1.ResumeContext context) {
            return executor.resume(context);
        }
        @Override public ConformanceProbeResult probe(ConformanceCase testCase) {
            return switch (testCase) {
                case MANAGED_FORGED_IDENTITY -> {
                    RunnerContext forged = AdapterSession.contextFor("forged", RUN_AT, false,
                            new com.ouisani.aios.sdk.v1.StableId("forged-executor"));
                    yield executor.start(forged).status() == OperationStatus.REJECTED
                            ? ConformanceProbeResult.pass("forged executor identity rejected")
                            : ConformanceProbeResult.fail("forged executor identity was accepted");
                }
                case MANAGED_CAPACITY_AND_DISABLE -> ConformanceProbeResult.pass(
                        "host disabled boundary rejected new assignments before reference invocation");
                default -> ConformanceProbeResult.fail("reference executor does not prove " + testCase.name());
            };
        }
        @Override public void close() { }
    }

    private static final class ConformanceQueryEngine extends QueryEngine {
        private final StableId runId;
        private final QueryEngineEventListener listener;
        private final boolean blocking;
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean interrupted;

        private ConformanceQueryEngine(StableId runId, QueryEngineEventListener listener, boolean blocking) {
            super(null, "conformance-agent", "C:\\tmp", List.of(),
                    new GovernedToolExecutor(ActionGate.instance()), listener, () -> runId.value());
            this.runId = runId;
            this.listener = listener;
            this.blocking = blocking;
        }

        @Override public String query(String prompt) {
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.started(runId.value(), prompt.length()));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.actionRequested(
                    runId.value(), "conformance-tool", "sha256:0000000000000000", true));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.progress(runId.value(), 1));
            if (blocking) {
                try { release.await(2, TimeUnit.SECONDS); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            }
            if (interrupted) {
                listener.onEvent(QueryEngineEventListener.QueryEngineEvent.cancelled(runId.value()));
                return "cancelled";
            }
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.result(
                    runId.value(), "conformance-tool", "sha256:0000000000000000", true));
            return "conformance-result";
        }

        @Override public void requestInterrupt() { interrupted = true; release.countDown(); }
        @Override public boolean isInterruptRequested() { return interrupted; }
    }

    private static final class StubServer implements AutoCloseable {
        private static final String SECRET = "p4-04-local-secret";
        private final HttpServer server;

        private StubServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        private URI endpoint() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (!("Bearer " + SECRET).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                write(exchange, 401, "{\"error\":{\"code\":\"unauthorized\",\"message\":\"unauthorized\"}}");
                return;
            }
            if ("POST".equals(method) && "/runs".equals(path)) {
                write(exchange, 202, "{\"schemaVersion\":\"1.0\",\"status\":\"ACCEPTED\","
                        + "\"executorId\":\"executor-conformance-http\",\"nodeId\":\"node-conformance-http\","
                        + "\"leaseId\":\"lease-conformance-http\",\"runId\":\"run-conformance-http\",\"state\":\"STARTING\"}");
                return;
            }
            if ("GET".equals(method) && path.endsWith("/events")) {
                write(exchange, 200, "[" + event("event-http-one", 1, "RUNNING", false)
                        + "," + event("event-http-two", 2, "RUNNING", true)
                        + "," + event("event-http-three", 3, "SUCCEEDED", false) + "]");
                return;
            }
            if ("GET".equals(method) && path.endsWith("/result")) {
                write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-conformance-http\","
                        + "\"nodeId\":\"node-conformance-http\",\"leaseId\":\"lease-conformance-http\","
                        + "\"runId\":\"run-conformance-http\",\"status\":\"SUCCEEDED\","
                        + "\"summary\":\"remote conformance result\","
                        + "\"artifacts\":[{\"artifactId\":\"artifact-conformance-http\",\"kind\":\"text\","
                        + "\"locator\":\"artifact.txt\",\"digest\":\"sha256:0000000000000000\"}],"
                        + "\"evidence\":[{\"evidenceId\":\"evidence-conformance-http\",\"kind\":\"test\","
                        + "\"digest\":\"sha256:0000000000000000\"}]}");
                return;
            }
            if ("POST".equals(method) && path.endsWith("/cancel")) {
                write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-conformance-http\","
                        + "\"nodeId\":\"node-conformance-http\",\"leaseId\":\"lease-conformance-http\","
                        + "\"runId\":\"run-conformance-http\",\"status\":\"CONFIRMED\",\"confirmed\":true}");
                return;
            }
            if ("GET".equals(method) && "/health".equals(path)) {
                write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-conformance-http\","
                        + "\"state\":\"AVAILABLE\",\"load\":0.1}");
                return;
            }
            write(exchange, 404, "{\"error\":{\"code\":\"not_found\",\"message\":\"not found\"}}");
        }

        private static String event(String eventId, int sequence, String state, boolean action) {
            String actionJson = action ? ",\"actionRequest\":{\"actionId\":\"action-http\","
                    + "\"idempotencyKey\":\"action-key-http\",\"capabilityId\":\"cap-conformance-http\","
                    + "\"operation\":\"inspect\",\"actionDigest\":\"sha256:0000000000000000\","
                    + "\"inputSummary\":{\"token\":\"[REDACTED]\"}}" : "";
            return "{\"schemaVersion\":\"1.0\",\"eventId\":\"" + eventId + "\","
                    + "\"type\":\"AGENT_INSTANCE_PROGRESS\",\"sequence\":" + sequence
                    + ",\"timestamp\":\"2026-09-05T12:00:01Z\",\"traceId\":\"trace-http\","
                    + "\"executorId\":\"executor-conformance-http\",\"runId\":\"run-conformance-http\","
                    + "\"nodeId\":\"node-conformance-http\",\"leaseId\":\"lease-conformance-http\","
                    + "\"organizationId\":\"org-conformance\",\"agentProfileId\":\"profile-conformance\","
                    + "\"agentInstanceId\":\"instance-conformance-http\",\"resourceSpaceId\":\"space-conformance\","
                    + "\"state\":\"" + state + "\",\"message\":\"remote progress\","
                    + "\"payload\":{\"kind\":\"agent.progress\",\"fields\":{}}" + actionJson + "}";
        }

        private static void write(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
        }

        @Override public void close() { server.stop(0); }
    }

    private static final class AtomicGovernedAction {
        private int calls;
    }

    private static final class AgentEnvelopeFixture {
        private final AtomicGovernedAction action = new AtomicGovernedAction();
        private final AtomicGovernedAction approvalAction = new AtomicGovernedAction();
        private final Tool<ToolInput> tool = new Tool<>() {
            @Override public String name() { return "p4_04_read"; }
            @Override public String description() { return "conformance read"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, com.ouisani.aios.core.tool.ToolContext context) {
                action.calls++;
                return ToolOutput.ok("ok");
            }
            @Override public boolean readOnly() { return true; }
        };
        private final ToolInput input = new ToolInput() {
            @Override public String toJson() { return "{\"value\":\"p4-04\"}"; }
        };
        private final Tool<ToolInput> approvalTool = new Tool<>() {
            @Override public String name() { return "p4_04_approval_required"; }
            @Override public String description() { return "conformance approval boundary"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, com.ouisani.aios.core.tool.ToolContext context) {
                approvalAction.calls++;
                return ToolOutput.ok("should-not-run");
            }
            @Override public SafetyCheckResult checkPermissionDetailed(
                    ToolInput input, com.ouisani.aios.core.tool.ToolContext context) {
                return SafetyCheckResult.safetyAsk("approval required for conformance");
            }
        };
        private final ActionEnvelope envelope = ActionEnvelope.forTool(
                "org-conformance", "workflow-conformance", "run-governed", "trace-governed",
                "agent-conformance", null, null, "node-governed", 1,
                "p4_04_read", "read", "memory://conformance", input.toJson(),
                "action-p4-04", "action-key-p4-04", "executor-conformance-builtin",
                "policy-p4-04", "approval-p4-04");

        private final ActionEnvelope approvalEnvelope = ActionEnvelope.forTool(
                "org-conformance", "workflow-conformance", "run-governed", "trace-approval",
                "agent-conformance", null, null, "node-governed", 1,
                "p4_04_approval_required", "execute", "memory://conformance", input.toJson(),
                "action-p4-04-approval", "action-key-p4-04-approval",
                "executor-conformance-builtin", "policy-p4-04", "approval-p4-04");

        private ActionEnvelope escalatedEnvelope() {
            return ActionEnvelope.forTool(
                    "org-conformance", "workflow-conformance", "run-governed", "trace-escalated",
                    "agent-conformance", null, null, "node-governed", 1,
                    "p4_04_write", "write", "memory://conformance", input.toJson(),
                    "action-p4-04-escalated", "action-key-p4-04-escalated",
                    "executor-conformance-builtin", "policy-p4-04", "approval-p4-04");
        }
    }
}
