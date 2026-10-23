package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyCanonicalProjectionTransactionTest {

    private static final StableId ORG = new StableId("org-policy-atomic");
    private static final StableId SPACE = new StableId("space-policy-atomic");
    private static final StableId POLICY = new StableId("policy-policy-atomic");
    private static final StableId BINDING = new StableId("binding-policy-atomic");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void projectionFailureRollsBackCanonicalVersionAndLegacyProjection() throws Exception {
        Fixture fixture = fixture();
        PolicyVersionApplicationService service = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock(), (connection, value, now) -> {
                    throw new ResourceSpaceRepository.ResourceRepositoryException(
                            "INJECTED_PROJECTION_FAILURE", "projection failure injected for rollback test");
                });

        PolicyVersionApplicationService.CanonicalProjectionResult result = service
                .importLegacyPolicyWithProjection(policy(), "atomic-rollback-test");

        assertFalse(result.accepted());
        assertEquals("INJECTED_PROJECTION_FAILURE", result.error().code());
        assertEquals(0, count(fixture.database, "policy_versions"));
        assertEquals(0, count(fixture.database, "policy_sets"));
    }

    @Test
    void interruptedProjectionConnectionRollsBackCanonicalVersion() throws Exception {
        Fixture fixture = fixture();
        PolicyVersionApplicationService service = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock(), (connection, value, now) -> {
                    connection.close();
                    throw new SQLException("connection interrupted during projection");
                });

        PolicyVersionApplicationService.CanonicalProjectionResult result = service
                .importLegacyPolicyWithProjection(policy(), "atomic-connection-test");

        assertFalse(result.accepted());
        assertEquals("POLICY_CANONICAL_PROJECTION_FAILED", result.error().code());
        assertEquals(0, count(fixture.database, "policy_versions"));
        assertEquals(0, count(fixture.database, "policy_sets"));
    }

    @Test
    void successfulProjectionAndRetryCommitExactlyOnce() throws Exception {
        Fixture fixture = fixture();
        PolicyVersionApplicationService service = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock());

        PolicyVersionApplicationService.CanonicalProjectionResult first = service
                .importLegacyPolicyWithProjection(policy(), "atomic-success-test");
        PolicyVersionApplicationService.CanonicalProjectionResult retry = service
                .importLegacyPolicyWithProjection(policy(), "atomic-success-retry");

        assertTrue(first.accepted());
        assertEquals(PolicyVersionApplicationService.Outcome.PUBLISHED, first.outcome());
        assertTrue(retry.accepted());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT, retry.outcome());
        assertEquals(1, count(fixture.database, "policy_versions"));
        assertEquals(1, count(fixture.database, "policy_sets"));
    }

    @Test
    void bindingProjectionFailureRollsBackCanonicalPolicyAndBinding() throws Exception {
        Fixture fixture = fixture();
        assertTrue(fixture.resources.createPolicySet(policy()).accepted());
        PolicyVersionApplicationService service = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock(), null,
                (connection, value, now) -> {
                    throw new ResourceSpaceRepository.ResourceRepositoryException(
                            "INJECTED_BINDING_PROJECTION_FAILURE",
                            "binding projection failure injected for rollback test");
                });

        PolicyVersionApplicationService.CanonicalBindingResult result = service
                .bindLegacyPolicyWithProjection(binding(), "binding-rollback-test");

        assertFalse(result.accepted());
        assertEquals("INJECTED_BINDING_PROJECTION_FAILURE", result.error().code());
        assertEquals(0, count(fixture.database, "policy_versions"));
        assertEquals(0, count(fixture.database, "policy_version_bindings"));
        assertEquals(0, count(fixture.database, "policy_bindings"));
        assertEquals(1, count(fixture.database, "policy_sets"));
    }

    @Test
    void bindingCanonicalFirstIsIdempotentAndKeepsBothFacts() throws Exception {
        Fixture fixture = fixture();
        assertTrue(fixture.resources.createPolicySet(policy()).accepted());
        PolicyVersionApplicationService service = new PolicyVersionApplicationService(
                fixture.database, fixture.publisher, fixedClock());

        PolicyVersionApplicationService.CanonicalBindingResult first = service
                .bindLegacyPolicyWithProjection(binding(), "binding-success-test");
        PolicyVersionApplicationService.CanonicalBindingResult retry = service
                .bindLegacyPolicyWithProjection(binding(), "binding-success-test");

        assertTrue(first.accepted());
        assertEquals(PolicyVersionApplicationService.Outcome.BOUND, first.outcome());
        assertTrue(retry.accepted());
        assertEquals(PolicyVersionApplicationService.Outcome.IDEMPOTENT, retry.outcome());
        assertEquals(1, count(fixture.database, "policy_versions"));
        assertEquals(1, count(fixture.database, "policy_version_bindings"));
        assertEquals(1, count(fixture.database, "policy_bindings"));
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("policy-atomic.sqlite3")));
        DomainEventPublisher publisher = event -> new DomainEventPublisher.PublishResult(
                DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "test");
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        assertTrue(organizations.createOrganization(
                new Organization(ORG, "Atomic Policy Organization", OrganizationStatus.ACTIVE)).accepted());
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path root = tempDir.resolve("policy-space");
        Files.createDirectories(root);
        assertTrue(resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                root.toString(), false, true, List.of(), null, "test-only")).accepted());
        return new Fixture(database, publisher, resources);
    }

    private PolicySet policy() {
        return new PolicySet(new PolicySetRef(POLICY, 1), ORG, Set.of("read"), Set.of(SPACE));
    }

    private PolicyBinding binding() {
        return new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null);
    }

    private static long count(SqliteConnectionFactory database, String table) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + table);
                 ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, DomainEventPublisher publisher,
                           ResourceSpaceApplicationService resources) {
    }
}
