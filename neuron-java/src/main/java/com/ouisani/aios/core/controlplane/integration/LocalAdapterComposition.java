package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.config.NeuronConfig;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.security.SecretVault;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolRegistry;
import com.ouisani.aios.core.tool.ToolSdk;
import com.ouisani.aios.operator.secrets.SecretRef;
import com.ouisani.aios.operator.secrets.SecretRefResolver;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Explicit Local Alpha adapter assembly.  It snapshots the selected builtin
 * tools once at startup and binds every adapter by its declared Executor id.
 * There is no adapter-type guessing and no execution-time ToolRegistry lookup.
 */
public final class LocalAdapterComposition {

    private LocalAdapterComposition() {
    }

    public static MountReport mount(
            ControlPlaneGatewayComposition composition,
            NeuronConfig config,
            ToolSdk sdk,
            SecretResolver secretResolver) {
        Objects.requireNonNull(composition, "composition must not be null");
        Objects.requireNonNull(config, "config must not be null");
        Objects.requireNonNull(sdk, "ToolSdk must not be null");
        Objects.requireNonNull(secretResolver, "secret resolver must not be null");

        List<Tool<? extends ToolInput>> fixedTools = snapshotTools("file_read");
        CapabilityDescriptor read = new CapabilityDescriptor(
                new StableId("cap-local-builtin-read"), "file_read", SchemaVersion.V1_0,
                java.util.Set.of("read"), GovernanceLevel.GOVERNED);
        BuiltinQueryAgentAdapter builtin = new BuiltinQueryAgentAdapter(
                new StableId(config.localBuiltinExecutorId()), sdk, fixedTools, List.of(read),
                new GovernedToolExecutor(ActionGate.instance(), composition.actionLedger(),
                        config.localBuiltinExecutorId()),
                GovernanceLevel.GOVERNED,
                scope -> config.dataRoot().resolve("workspaces")
                        .resolve(scope.resourceSpace().resourceSpaceId().value())
                        .toString());
        composition.mountAdapter(builtin);
        registerAndActivate(composition, builtin);

        List<StableId> mounted = new ArrayList<>();
        mounted.add(builtin.describe().executorId());
        if (config.localHttpAdapterEndpoint() != null) {
            URI endpoint = URI.create(config.localHttpAdapterEndpoint());
            CapabilityDescriptor inspect = new CapabilityDescriptor(
                    new StableId("cap-local-http-write"), "reference-http", SchemaVersion.V1_0,
                    java.util.Set.of("inspect", "write-result"), GovernanceLevel.MANAGED);
            HttpAgentAdapter http = new HttpAgentAdapter(
                    new StableId(config.localHttpExecutorId()),
                    new StableId(config.localHttpAdapterNodeId()), endpoint,
                    new HttpAgentAdapter.SecretRef(config.localHttpAdapterSecretRef()), secretResolver,
                    List.of(inspect), GovernanceLevel.MANAGED,
                    new AgentAdapter.AdapterLimits(4, 64, 3_600_000L),
                    Duration.ofSeconds(2), Duration.ofSeconds(10), Duration.ofMinutes(10), 1);
            composition.mountAdapter(http);
            registerAndActivate(composition, http);
            HttpExternalStatusPort statusPort = new HttpExternalStatusPort(
                    endpoint,
                    new com.ouisani.aios.core.controlplane.domain.resource.SecretRef(
                            config.localHttpAdapterSecretRef()),
                    ref -> resolveSecretRef(new HttpAgentAdapter.SecretRef(ref.key()), secretResolver),
                    Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(30), 1);
            composition.mountExternalStatusPort(statusPort);
            mounted.add(http.describe().executorId());
        }
        return new MountReport(List.copyOf(mounted), fixedTools.stream().map(Tool::name).toList(),
                config.localHttpAdapterEndpoint() != null);
    }

    /**
     * The mounted adapter and the persisted Executor registration are one
     * explicit local composition.  Previously startup only put the adapter in
     * an in-memory map, leaving the router with an empty registry and making a
     * browser execution fail later with an apparently unrelated delegation or
     * route error.  Registration is idempotent, capability metadata is checked
     * against the adapter declaration, and only a monotonic heartbeat can make
     * the registration assignable.
     */
    private static void registerAndActivate(ControlPlaneGatewayComposition composition,
                                            AgentAdapter adapter) {
        AgentAdapter.AdapterDescription description = adapter.describe();
        StableId executorId = description.executorId();
        ExecutorRegistry.ExecutorSnapshot existing = composition.executorRegistry().find(executorId)
                .orElse(null);
        if (existing == null) {
            ExecutorRegistry.RegistrationResult registered = composition.executorRegistry().register(
                    new ExecutorRegistry.RegistrationRequest(
                            executorId, description.adapterType(), description.protocolVersion(),
                            description.governanceLevel(), description.capabilities(),
                            "local-composition-registration-" + executorId.value()));
            if (!registered.accepted()) {
                throw new IllegalStateException("local Executor registration failed: "
                        + executorId.value() + ": " + registrationReason(registered));
            }
            existing = registered.snapshot();
        } else {
            ExecutorRegistration persisted = existing.registration();
            if (!persisted.adapterType().equals(description.adapterType())
                    || !persisted.protocolVersion().equals(description.protocolVersion())
                    || !persisted.governanceLevel().equals(description.governanceLevel())
                    || !persisted.capabilities().equals(description.capabilities())) {
                throw new IllegalStateException("local Executor registration conflicts with mounted adapter: "
                        + executorId.value());
            }
        }

        long observedAt = Math.max(System.currentTimeMillis(), existing.observedAt() + 1L);
        ExecutorRegistry.HealthResult health = composition.executorRegistry().heartbeat(
                new ExecutorRegistry.HealthUpdate(executorId, observedAt,
                        ExecutorStatus.AVAILABLE, "LOCAL_COMPOSITION_HANDSHAKE"));
        if (!health.accepted()) {
            throw new IllegalStateException("local Executor is not assignable after handshake: "
                    + executorId.value() + ": " + healthReason(health));
        }
    }

    private static String registrationReason(ExecutorRegistry.RegistrationResult result) {
        return result.error() == null ? result.outcome().name() : result.error().code();
    }

    private static String healthReason(ExecutorRegistry.HealthResult result) {
        return result.error() == null ? result.outcome().name() : result.error().code();
    }

    private static List<Tool<? extends ToolInput>> snapshotTools(String... names) {
        Map<String, Tool<? extends ToolInput>> byName = new LinkedHashMap<>();
        for (Tool<? extends ToolInput> tool : ToolRegistry.instance().all()) {
            byName.putIfAbsent(tool.name(), tool);
        }
        List<Tool<? extends ToolInput>> result = new ArrayList<>();
        for (String name : names) {
            Tool<? extends ToolInput> tool = byName.get(name);
            if (tool != null) result.add(tool);
        }
        return List.copyOf(result);
    }

    @FunctionalInterface
    public interface SecretResolver extends HttpAgentAdapter.SecretResolver {
    }

    /** Resolve the adapter credential only at the outbound boundary. */
    static String resolveSecretRef(HttpAgentAdapter.SecretRef ref,
                                   SecretResolver compatibilityResolver) {
        String reference = ref.key();
        try {
            if (reference.startsWith("handle:")) {
                return SecretVault.instance().resolveHandle(reference);
            }
            if (reference.startsWith("env:") || reference.startsWith("file:")
                    || reference.startsWith("exec:")) {
                return SecretRefResolver.resolve(SecretRef.parse(reference));
            }
            // Compatibility: older local configuration stores an env key
            // directly rather than using the typed SecretRef form.
            return compatibilityResolver.resolve(ref);
        } catch (Exception failure) {
            // Missing/malformed references are closed failures. Do not leak
            // resolver details or credential material into the adapter.
            return "";
        }
    }

    public record MountReport(List<StableId> executorIds, List<String> fixedTools,
                              boolean httpReferenceMounted) {
        public MountReport {
            executorIds = List.copyOf(executorIds == null ? List.of() : executorIds);
            fixedTools = List.copyOf(fixedTools == null ? List.of() : fixedTools);
        }
    }
}
