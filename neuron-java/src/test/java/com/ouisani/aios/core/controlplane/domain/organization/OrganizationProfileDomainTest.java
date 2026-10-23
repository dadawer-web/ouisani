package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationProfileDomainTest {

    private static final StableId ORG = new StableId("org-1");
    private static final StableId ROLE = new StableId("role-1");
    private static final StableId PROFILE = new StableId("profile-1");

    @Test
    void organizationAndRoleRejectInvalidStateAndKeepRequirementsImmutable() {
        assertThrows(IllegalArgumentException.class,
                () -> OrganizationStatus.fromValue("unknown"));
        Organization organization = new Organization(ORG, "Research team", OrganizationStatus.ACTIVE);
        assertEquals(OrganizationStatus.SUSPENDED,
                organization.withStatus(OrganizationStatus.SUSPENDED).status());
        assertThrows(IllegalStateException.class,
                () -> organization.withStatus(OrganizationStatus.ARCHIVED)
                        .withStatus(OrganizationStatus.ACTIVE));

        CapabilityRequirement requirement = new CapabilityRequirement(
                new StableId("cap-read"), new SchemaVersion(1, 0), Set.of("read"),
                GovernanceLevel.OBSERVED);
        RoleDefinition role = new RoleDefinition(new StableId("role-1"), ORG,
                "Reviewer", "Reviews evidence", List.of(requirement));
        assertTrue(role.requires(requirement));
        assertThrows(UnsupportedOperationException.class,
                () -> role.capabilityRequirements().clear());
    }

    @Test
    void profileIsIndependentFromExecutorAndAssignmentIsReplaceable() {
        AgentProfile profile = new AgentProfile(PROFILE, ORG, ROLE,
                "Reviewer", "Review evidence", "org-1/private", true);
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2026-01-02T00:00:00Z");
        ExecutorAssignment first = new ExecutorAssignment(new StableId("assignment-1"), ORG,
                profile.agentProfileId(), new StableId("executor-a"), 1, start, end);
        ExecutorAssignment replacement = new ExecutorAssignment(new StableId("assignment-2"), ORG,
                profile.agentProfileId(), new StableId("executor-b"), 2, start, end);
        assertEquals(PROFILE, first.agentProfileId());
        assertEquals(PROFILE, replacement.agentProfileId());
        assertNotEquals(first.executorId(), replacement.executorId());
        assertTrue(first.isValidAt(start));
        assertFalse(first.isValidAt(end));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutorAssignment(new StableId("bad"), ORG, PROFILE,
                        new StableId("executor-c"), 0, end, start));
    }

    @Test
    void profileDoesNotExposeAnExecutorBinding() {
        assertTrue(java.util.Arrays.stream(AgentProfile.class.getRecordComponents())
                .noneMatch(component -> component.getName().equals("executorId")));
    }
}
