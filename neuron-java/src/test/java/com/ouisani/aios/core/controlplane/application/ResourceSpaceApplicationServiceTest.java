package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.integration.FileResourceConnector;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteBaselineMigrations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ResourceSpaceApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p1-07");
    private static final StableId SPACE = new StableId("space-p1-07");
    private static final StableId POLICY = new StableId("policy-p1-07");
    private static final StableId BINDING = new StableId("binding-p1-07");
    private static final StableId RUN = new StableId("run-p1-07");
    private static final StableId LEASE = new StableId("lease-p1-07");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void defaultDenyAndScopedLeaseAreRequiredForRealFileAccess() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        service.createResourceSpace(space(tempDir.resolve("space-a")));
        service.createPolicySet(policy());
        service.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        FileResourceConnector connector = new FileResourceConnector(space(tempDir.resolve("space-a")),
                tempDir.resolve("space-a"));

        assertEquals(FileResourceConnector.Outcome.DENIED,
                connector.readText("answer.txt", null, NOW).outcome());
        ResourceSpaceApplicationService.ServiceResult<PolicyLease> lease = service.issueLease(
                request("read"));
        assertEquals(ResourceSpaceApplicationService.Outcome.ISSUED, lease.outcome());
        Files.writeString(tempDir.resolve("space-a").resolve("answer.txt"), "only run-a");
        assertEquals("only run-a", connector.readText("answer.txt", lease.value(), NOW).value());
        assertEquals(FileResourceConnector.Outcome.DENIED,
                connector.writeText("answer.txt", "blocked", lease.value(), NOW).outcome());
        assertEquals("only run-a", Files.readString(tempDir.resolve("space-a/answer.txt")));
    }

    @Test
    void unboundUnknownExpiredAndCrossResourceLeasesAreRejected() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        service.createResourceSpace(space(tempDir.resolve("space-a")));
        service.createPolicySet(policy());
        assertEquals("POLICY_BINDING_NOT_FOUND", service.issueLease(request("read")).error().code());
        assertEquals("RESOURCE_SPACE_NOT_FOUND", service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-unknown"), ORG, RUN, new StableId("space-unknown"),
                new PolicySetRef(POLICY, 1), BINDING, null, null, "read", Duration.ofMinutes(1))).error().code());

        service.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        PolicyLease lease = service.issueLease(request("read")).value();
        FileResourceConnector connector = new FileResourceConnector(space(tempDir.resolve("space-a")),
                tempDir.resolve("space-a"));
        assertEquals(FileResourceConnector.Outcome.DENIED,
                connector.readText("answer.txt", lease, NOW.plusSeconds(60)).outcome());
        assertEquals(FileResourceConnector.Outcome.DENIED,
                connector.readText("answer.txt", new PolicyLease(lease.leaseId(), ORG, RUN,
                        new com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef(
                                new StableId("space-other")), lease.policySet(), lease.allowedOperations(),
                        NOW, NOW.plusSeconds(10),
                        com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision.ALLOW), NOW).outcome());
    }

    @Test
    void fileConnectorRejectsTraversalSymlinkAndProhibitedRanges() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        Path root = tempDir.resolve("space-a");
        Path outside = tempDir.resolve("outside.txt");
        Files.writeString(outside, "secret");
        Files.createDirectories(root);
        ResourceSpace restricted = new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of("private"), null, "test-retention");
        service.createResourceSpace(restricted);
        service.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read", "write"), Set.of(SPACE)));
        service.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        PolicyLease readLease = service.issueLease(request("read")).value();
        PolicyLease writeLease = service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-write"), ORG, RUN, SPACE, new PolicySetRef(POLICY, 1),
                BINDING, null, null, "write", Duration.ofMinutes(1))).value();
        FileResourceConnector connector = new FileResourceConnector(restricted, root);

        assertEquals("PATH_NOT_ALLOWED", connector.readText("../outside.txt", readLease, NOW).code());
        assertEquals("PATH_NOT_ALLOWED", connector.readText("nested/../outside.txt", readLease, NOW).code());
        assertEquals("PATH_NOT_ALLOWED", connector.writeText("private/file.txt", "no", writeLease, NOW).code());
        try {
            Files.createSymbolicLink(root.resolve("link.txt"), outside);
            assertEquals("PATH_NOT_ALLOWED", connector.readText("link.txt", readLease, NOW).code());

            Path inside = root.resolve("inside.txt");
            Files.writeString(inside, "inside");
            Files.createSymbolicLink(root.resolve("inside-link.txt"), inside);
            assertEquals("PATH_NOT_ALLOWED", connector.readText("inside-link.txt", readLease, NOW).code());

            Path safeDirectory = Files.createDirectories(root.resolve("safe-dir"));
            Files.createSymbolicLink(root.resolve("safe-dir-link"), safeDirectory);
            assertEquals("PATH_NOT_ALLOWED",
                    connector.writeText("safe-dir-link/new.txt", "no", writeLease, NOW).code());
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException ignored) {
            // Symlink creation is not available on every Windows checkout;
            // traversal and prohibited-range checks still run deterministically.
        }
    }

    @Test
    void persistedLeaseExpiresWithoutRenewal() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        service.createResourceSpace(space(tempDir.resolve("expiry-space")));
        service.createPolicySet(policy());
        service.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));

        ResourceSpaceApplicationService.ServiceResult<PolicyLease> result =
                service.issueLease(request("read"));
        PolicyLease persisted = service.findLease(LEASE).orElseThrow();

        assertEquals(ResourceSpaceApplicationService.Outcome.ISSUED, result.outcome());
        assertEquals(result.value(), persisted);
        assertTrue(persisted.isValidAt(NOW));
        assertFalse(persisted.isValidAt(NOW.plusSeconds(61)));
    }

    @Test
    void resourcePolicyUsesIndependentMigrationAfterOrganizationSchema() {
        var migrations = ControlPlaneMigrations.all();
        var resourcePolicy = migrations.stream()
                .filter(migration -> migration.version() == 6)
                .findFirst().orElseThrow();

        assertEquals("resource_policy", resourcePolicy.name());
        assertTrue(migrations.stream().anyMatch(migration -> migration.version() == 5));
        assertTrue(migrations.stream().anyMatch(migration -> migration.version() == 7));
        assertTrue(SqliteBaselineMigrations.all().stream()
                .flatMap(migration -> migration.statements().stream())
                .noneMatch(sql -> sql.contains("resource_spaces")
                        || sql.contains("policy_sets")
                        || sql.contains("policy_bindings")
                        || sql.contains("policy_leases")));
    }

    @Test
    void policyScopeAndWriteCapabilityAreEnforced() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        Path root = tempDir.resolve("read-only");
        Files.createDirectories(root);
        ResourceSpace readOnly = new ResourceSpace(new StableId("space-read-only"), ORG, "file",
                root.toString(), true, false, List.of(), null, "test-retention");
        service.createResourceSpace(readOnly);
        service.createPolicySet(new PolicySet(new PolicySetRef(new StableId("policy-read-only"), 1),
                ORG, Set.of("write"), Set.of(readOnly.resourceSpaceId())));
        service.bindPolicy(new PolicyBinding(new StableId("binding-read-only"), ORG,
                new PolicySetRef(new StableId("policy-read-only"), 1), null, null));
        ResourceSpaceApplicationService.ServiceResult<PolicyLease> lease = service.issueLease(
                new ResourceSpaceApplicationService.LeaseRequest(new StableId("lease-read-only"), ORG,
                        RUN, readOnly.resourceSpaceId(), new PolicySetRef(new StableId("policy-read-only"), 1),
                        new StableId("binding-read-only"), null, null, "write", Duration.ofMinutes(1)));
        assertEquals(ResourceSpaceApplicationService.Outcome.ISSUED, lease.outcome());
        FileResourceConnector connector = new FileResourceConnector(readOnly, root);
        assertEquals("RESOURCE_READ_ONLY", connector.writeText("blocked.txt", "no", lease.value(), NOW).code());
    }

    @Test
    void twoResourceSpacesCannotCrossReadOrWrite() throws Exception {
        SqliteConnectionFactory database = database();
        OrganizationApplicationService organizations = organizations(database);
        ResourceSpaceApplicationService service = resourceService(database, organizations);
        Path rootA = tempDir.resolve("space-isolated-a");
        Path rootB = tempDir.resolve("space-isolated-b");
        Files.createDirectories(rootA);
        Files.createDirectories(rootB);
        StableId spaceAId = new StableId("space-isolated-a");
        StableId spaceBId = new StableId("space-isolated-b");
        StableId policyAId = new StableId("policy-isolated-a");
        StableId policyBId = new StableId("policy-isolated-b");
        StableId bindingAId = new StableId("binding-isolated-a");
        StableId bindingBId = new StableId("binding-isolated-b");
        service.createResourceSpace(new ResourceSpace(spaceAId, ORG, "file", rootA.toString(),
                false, true, List.of(), null, "test"));
        service.createResourceSpace(new ResourceSpace(spaceBId, ORG, "file", rootB.toString(),
                false, true, List.of(), null, "test"));
        service.createPolicySet(new PolicySet(new PolicySetRef(policyAId, 1), ORG,
                Set.of("read", "write"), Set.of(spaceAId)));
        service.createPolicySet(new PolicySet(new PolicySetRef(policyBId, 1), ORG,
                Set.of("read", "write"), Set.of(spaceBId)));
        service.bindPolicy(new PolicyBinding(bindingAId, ORG, new PolicySetRef(policyAId, 1), null, null));
        service.bindPolicy(new PolicyBinding(bindingBId, ORG, new PolicySetRef(policyBId, 1), null, null));
        PolicyLease leaseA = service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-isolated-a"), ORG, RUN, spaceAId,
                new PolicySetRef(policyAId, 1), bindingAId, null, null, "write",
                Duration.ofMinutes(1))).value();
        PolicyLease leaseB = service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-isolated-b"), ORG, new StableId("run-isolated-b"), spaceBId,
                new PolicySetRef(policyBId, 1), bindingBId, null, null, "write",
                Duration.ofMinutes(1))).value();
        PolicyLease readLeaseA = service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-isolated-a-read"), ORG, RUN, spaceAId,
                new PolicySetRef(policyAId, 1), bindingAId, null, null, "read",
                Duration.ofMinutes(1))).value();
        PolicyLease readLeaseB = service.issueLease(new ResourceSpaceApplicationService.LeaseRequest(
                new StableId("lease-isolated-b-read"), ORG, new StableId("run-isolated-b"), spaceBId,
                new PolicySetRef(policyBId, 1), bindingBId, null, null, "read",
                Duration.ofMinutes(1))).value();
        FileResourceConnector connectorA = new FileResourceConnector(
                new ResourceSpace(spaceAId, ORG, "file", rootA.toString(), false, true,
                        List.of(), null, "test"), rootA);
        FileResourceConnector connectorB = new FileResourceConnector(
                new ResourceSpace(spaceBId, ORG, "file", rootB.toString(), false, true,
                        List.of(), null, "test"), rootB);

        assertTrue(connectorA.writeText("a.txt", "only-a", leaseA, NOW).allowed());
        assertTrue(connectorB.writeText("b.txt", "only-b", leaseB, NOW).allowed());
        assertEquals("only-a", connectorA.readText("a.txt", readLeaseA, NOW).value());
        assertEquals("only-b", connectorB.readText("b.txt", readLeaseB, NOW).value());
        assertEquals("LEASE_RESOURCE_MISMATCH",
                connectorB.readText("b.txt", readLeaseA, NOW).code());
        assertEquals("PATH_NOT_ALLOWED",
                connectorA.readText("../space-isolated-b/b.txt", readLeaseA, NOW).code());
        assertEquals("only-a", Files.readString(rootA.resolve("a.txt")));
        assertEquals("only-b", Files.readString(rootB.resolve("b.txt")));
    }

    private OrganizationApplicationService organizations(SqliteConnectionFactory database) {
        return new OrganizationApplicationService(database, nullSafeRegistry(database),
                new NoopPublisher(), fixedClock());
    }

    private ExecutorRegistry nullSafeRegistry(SqliteConnectionFactory database) {
        return new ExecutorRegistry(database, new NoopPublisher(), fixedClock());
    }

    private ResourceSpaceApplicationService resourceService(SqliteConnectionFactory database,
                                                             OrganizationApplicationService organizations) {
        return new ResourceSpaceApplicationService(database, organizations, fixedClock());
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("resource-policy.sqlite3")));
        OrganizationApplicationService organizations = new OrganizationApplicationService(database,
                nullSafeRegistry(database), new NoopPublisher(), fixedClock());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createOrganization(new Organization(ORG, "Resource Org",
                        OrganizationStatus.ACTIVE)).outcome());
        return database;
    }

    private ResourceSpace space(Path root) throws Exception {
        Files.createDirectories(root);
        return new ResourceSpace(SPACE, ORG, "file", root.toString(), false, true,
                List.of(), null, "test-retention");
    }

    private PolicySet policy() {
        return new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE));
    }

    private ResourceSpaceApplicationService.LeaseRequest request(String operation) {
        return new ResourceSpaceApplicationService.LeaseRequest(LEASE, ORG, RUN, SPACE,
                new PolicySetRef(POLICY, 1), BINDING, null, null, operation, Duration.ofMinutes(1));
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static final class NoopPublisher implements DomainEventPublisher {
        @Override
        public PublishResult publish(com.ouisani.aios.core.controlplane.event.ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "test");
        }
    }
}
