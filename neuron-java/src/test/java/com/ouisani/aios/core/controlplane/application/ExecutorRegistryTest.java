package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteBaselineMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorRegistryTest {

    @TempDir
    Path tempDir;

    @Test
    void registrationIsIdempotentAndConflictsAreStructured() throws Exception {
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = registry(publisher, 1_000L);
        ExecutorRegistry.RegistrationRequest request = request("executor-1", "register-1",
                new SchemaVersion(1, 0));

        ExecutorRegistry.RegistrationResult created = registry.register(request);
        assertEquals(ExecutorRegistry.Outcome.CREATED, created.outcome());
        assertEquals(ExecutorStatus.REGISTERING, created.snapshot().registration().status());
        assertEquals(DomainEventPublisher.Outcome.PUBLISHED, created.eventResult().outcome());
        assertEquals(ControlPlaneEvent.Type.EXECUTOR_REGISTERED,
                publisher.events.getFirst().envelope().type());

        ExecutorRegistry.RegistrationResult repeated = registry.register(request);
        assertEquals(ExecutorRegistry.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(created.snapshot(), repeated.snapshot());
        assertEquals(1, publisher.events.size(), "idempotent registration must not republish");

        ExecutorRegistry.RegistrationResult keyConflict = registry.register(
                new ExecutorRegistry.RegistrationRequest("executor-2", "fake-adapter",
                        new SchemaVersion(1, 0), GovernanceLevel.OBSERVED, List.of(), "register-1"));
        assertEquals(ExecutorRegistry.Outcome.CONFLICT, keyConflict.outcome());
        assertEquals("IDEMPOTENCY_KEY_CONFLICT", keyConflict.error().code());

        ExecutorRegistry.RegistrationResult versionConflict = registry.register(
                request("executor-1", "register-2", new SchemaVersion(2, 0)));
        assertEquals(ExecutorRegistry.Outcome.CONFLICT, versionConflict.outcome());
        assertEquals("PROTOCOL_VERSION_CONFLICT", versionConflict.error().code());
    }

    @Test
    void heartbeatIsMonotonicAndQuarantinePreventsAssignment() {
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = registry(publisher, 2_000L);
        registry.register(request("executor-health", "health-register", new SchemaVersion(1, 0)));

        ExecutorRegistry.HealthResult available = registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                new StableId("executor-health"), 100L, ExecutorStatus.AVAILABLE, "heartbeat_ok"));
        assertEquals(ExecutorRegistry.Outcome.UPDATED, available.outcome());
        assertTrue(registry.isAssignable(new StableId("executor-health")));
        assertEquals(ControlPlaneEvent.Type.EXECUTOR_HEALTH_CHANGED,
                publisher.events.get(1).envelope().type());

        ExecutorRegistry.HealthResult degraded = registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                new StableId("executor-health"), 200L, ExecutorStatus.DEGRADED, "latency_high"));
        assertEquals(ExecutorRegistry.Outcome.UPDATED, degraded.outcome());
        assertFalse(registry.isAssignable(new StableId("executor-health")));

        ExecutorRegistry.HealthResult stale = registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                new StableId("executor-health"), 150L, ExecutorStatus.AVAILABLE, "old_sample"));
        assertEquals(ExecutorRegistry.Outcome.STALE, stale.outcome());
        assertEquals(ExecutorStatus.DEGRADED, stale.snapshot().registration().status());
        assertEquals(200L, stale.snapshot().observedAt());
        assertEquals(3, publisher.events.size(), "stale heartbeat must not publish");

        ExecutorRegistry.HealthResult quarantined = registry.quarantine(
                new StableId("executor-health"), 300L, "policy_violation");
        assertEquals(ExecutorRegistry.Outcome.UPDATED, quarantined.outcome());
        assertEquals(ExecutorStatus.QUARANTINED,
                quarantined.snapshot().registration().status());
        assertFalse(registry.isAssignable(new StableId("executor-health")));
        assertEquals(ControlPlaneEvent.Type.EXECUTOR_QUARANTINED,
                publisher.events.getLast().envelope().type());
    }

    @Test
    void illegalStatusAndMissingExecutorAreRejectedWithoutChangingState() {
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = registry(publisher, 3_000L);
        registry.register(request("executor-state", "state-register", new SchemaVersion(1, 0)));

        ExecutorRegistry.HealthResult illegal = registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                new StableId("executor-state"), 100L, ExecutorStatus.OFFLINE, "too_early"));
        assertEquals(ExecutorRegistry.Outcome.REJECTED, illegal.outcome());
        assertEquals("ILLEGAL_STATUS_TRANSITION", illegal.error().code());
        assertEquals(ExecutorStatus.REGISTERING,
                registry.find(new StableId("executor-state")).orElseThrow()
                        .registration().status());

        ExecutorRegistry.HealthResult missing = registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                new StableId("missing-executor"), 100L, ExecutorStatus.AVAILABLE, "heartbeat"));
        assertEquals(ExecutorRegistry.Outcome.NOT_FOUND, missing.outcome());
        assertEquals("EXECUTOR_NOT_FOUND", missing.error().code());
    }

    @Test
    void registrationAndLatestStatusSurviveServiceRestart() throws Exception {
        SqliteConnectionFactory factory = factory();
        ExecutorRegistry first = new ExecutorRegistry(factory, new RecordingPublisher(), fixedClock(4_000L));
        ExecutorRegistry.RegistrationRequest request = request("executor-restart", "restart-register",
                new SchemaVersion(1, 3));
        first.register(request);
        first.heartbeat(new ExecutorRegistry.HealthUpdate(new StableId("executor-restart"),
                500L, ExecutorStatus.AVAILABLE, "ready"));

        ExecutorRegistry restarted = new ExecutorRegistry(factory, new RecordingPublisher(),
                fixedClock(5_000L));
        ExecutorRegistry.ExecutorSnapshot restored = restarted
                .find(new StableId("executor-restart")).orElseThrow();
        assertEquals(ExecutorStatus.AVAILABLE, restored.registration().status());
        assertEquals(500L, restored.observedAt());
        assertEquals(new SchemaVersion(1, 3), restored.registration().protocolVersion());
        assertEquals(1, restored.registration().capabilities().size());
        assertTrue(restarted.isAssignable(new StableId("executor-restart")));
    }

    @Test
    void independentMigrationAddsOnlyRegistryTablesAndForeignKeysAreActive() throws Exception {
        SqliteConnectionFactory factory = factory();
        ExecutorRegistry registry = new ExecutorRegistry(factory, new RecordingPublisher(),
                fixedClock(6_000L));
        assertNotNull(registry);
        assertEquals(List.of(1, 2, 3), SqliteBaselineMigrations.all().stream()
                .map(migration -> migration.version()).toList());
        try (Connection connection = factory.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT version FROM schema_migrations ORDER BY version");
             ResultSet rows = statement.executeQuery()) {
            List<Integer> versions = new ArrayList<>();
            while (rows.next()) versions.add(rows.getInt(1));
            assertEquals(ControlPlaneMigrations.all().stream()
                    .map(migration -> migration.version()).toList(), versions);
        }
        try (Connection connection = factory.open()) {
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO executor_capabilities(
                            executor_id, capability_id, capability_name, schema_major, schema_minor,
                            operations_json, minimum_governance)
                        VALUES ('missing', 'cap', 'capability', 1, 0, '[]', 'OBSERVED')
                        """)) {
                    statement.executeUpdate();
                }
            });
        }
    }

    @Test
    void invalidManifestCannotEnterRegistry() {
        CapabilityDescriptor capability = capability();
        assertThrows(IllegalArgumentException.class, () -> new ExecutorRegistry.RegistrationRequest(
                "executor-invalid", "fake-adapter", new SchemaVersion(1, 0),
                GovernanceLevel.OBSERVED, List.of(capability, capability), "invalid-register"));
    }

    private ExecutorRegistry registry(RecordingPublisher publisher, long now) {
        return new ExecutorRegistry(factory(), publisher, fixedClock(now));
    }

    private SqliteConnectionFactory factory() {
        return new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("registry.sqlite3")));
    }

    private static Clock fixedClock(long millis) {
        return Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
    }

    private static ExecutorRegistry.RegistrationRequest request(String executorId,
                                                                 String idempotencyKey,
                                                                 SchemaVersion version) {
        return new ExecutorRegistry.RegistrationRequest(executorId, "fake-adapter", version,
                GovernanceLevel.MANAGED, List.of(capability()), idempotencyKey);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(new StableId("capability-query"), "query",
                new SchemaVersion(1, 0), Set.of("describe", "start"), GovernanceLevel.MANAGED);
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public synchronized PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
