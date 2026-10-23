package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JSON-facing resource DTOs.  Every field is a scalar or another v1 DTO;
 * domain records, repositories, database connections and adapter instances
 * are intentionally absent from this package.
 */
public final class ApiV1ResourceDtos {
    private ApiV1ResourceDtos() {
    }

    public record Capability(
            String capabilityId, String name, String schemaVersion,
            Set<String> operations, String governanceLevel) {
        public Capability {
            capabilityId = ApiV1Text.id(capabilityId, "capabilityId");
            name = ApiV1Text.required(name, "capability name", 256);
            schemaVersion = ApiV1Text.schema(schemaVersion);
            operations = Set.copyOf(operations == null ? Set.of() : operations);
            governanceLevel = ApiV1Text.required(governanceLevel, "governanceLevel", 64);
        }
    }

    public record Executor(
        String executorId, String adapterType, String protocolVersion,
        String status, String governanceLevel, List<Capability> capabilities,
            Instant observedAt, String healthState, Instant lastHeartbeatAt) {
        public Executor {
            executorId = ApiV1Text.id(executorId, "executorId");
            adapterType = ApiV1Text.required(adapterType, "adapterType", 128);
            protocolVersion = ApiV1Text.schema(protocolVersion);
            status = ApiV1Text.required(status, "status", 64);
            governanceLevel = ApiV1Text.required(governanceLevel, "governanceLevel", 64);
            capabilities = List.copyOf(capabilities == null ? List.of() : capabilities);
        }

        /** Source-compatible constructor for clients that predate P3-03 health facts. */
        public Executor(String executorId, String adapterType, String protocolVersion,
                        String status, String governanceLevel, List<Capability> capabilities,
                        Instant observedAt) {
            this(executorId, adapterType, protocolVersion, status, governanceLevel,
                    capabilities, observedAt, null, observedAt);
        }
    }

    public record Organization(String organizationId, String displayName, String status,
                               long version) {
        public Organization {
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            displayName = ApiV1Text.required(displayName, "displayName", 256);
            status = ApiV1Text.required(status, "status", 64);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record Role(String roleId, String organizationId, String name,
                       String description, List<String> capabilityRequirements, long version) {
        public Role {
            roleId = ApiV1Text.id(roleId, "roleId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            name = ApiV1Text.required(name, "name", 256);
            description = ApiV1Text.required(description, "description", 2000);
            capabilityRequirements = List.copyOf(capabilityRequirements == null
                    ? List.of() : capabilityRequirements);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record AgentProfile(String agentProfileId, String organizationId, String roleId,
                               String displayName, boolean active, long version) {
        public AgentProfile {
            agentProfileId = ApiV1Text.id(agentProfileId, "agentProfileId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            roleId = ApiV1Text.id(roleId, "roleId");
            displayName = ApiV1Text.required(displayName, "displayName", 256);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record ExecutorAssignment(String assignmentId, String organizationId,
                                     String agentProfileId, String executorId,
                                     int priority, Instant validFrom, Instant validUntil,
                                     long version) {
        public ExecutorAssignment {
            assignmentId = ApiV1Text.id(assignmentId, "assignmentId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            agentProfileId = ApiV1Text.id(agentProfileId, "agentProfileId");
            executorId = ApiV1Text.id(executorId, "executorId");
            if (priority < 0) throw new IllegalArgumentException("priority must not be negative");
            if (validFrom == null || (validUntil != null && !validUntil.isAfter(validFrom))) {
                throw new IllegalArgumentException("assignment validity is invalid");
            }
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record ResourceSpace(String resourceSpaceId, String organizationId,
                                String connectorType, String accessMode,
                                String retentionPolicy, long version) {
        public ResourceSpace {
            resourceSpaceId = ApiV1Text.id(resourceSpaceId, "resourceSpaceId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            connectorType = ApiV1Text.required(connectorType, "connectorType", 128);
            accessMode = ApiV1Text.required(accessMode, "accessMode", 64);
            retentionPolicy = ApiV1Text.required(retentionPolicy, "retentionPolicy", 256);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record Policy(String policySetId, String organizationId, long policyVersion,
                         Set<String> resourceSpaceIds, String status) {
        public Policy {
            policySetId = ApiV1Text.id(policySetId, "policySetId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            if (policyVersion < 1) throw new IllegalArgumentException("policyVersion must be positive");
            resourceSpaceIds = Set.copyOf(resourceSpaceIds == null ? Set.of() : resourceSpaceIds);
            status = ApiV1Text.required(status, "status", 64);
        }
    }

    public record PolicyBinding(String bindingId, String organizationId,
                                String policySetId, long policyVersion,
                                String agentProfileId, String missionId) {
        public PolicyBinding {
            bindingId = ApiV1Text.id(bindingId, "bindingId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            policySetId = ApiV1Text.id(policySetId, "policySetId");
            if (policyVersion < 1) throw new IllegalArgumentException("policyVersion must be positive");
        }
    }

    public record Mission(String missionId, String organizationId, String resourceSpaceId,
                          String policySetId, long policyVersion, String goal, String status,
                          long version) {
        public Mission {
            missionId = ApiV1Text.id(missionId, "missionId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            resourceSpaceId = ApiV1Text.id(resourceSpaceId, "resourceSpaceId");
            policySetId = ApiV1Text.id(policySetId, "policySetId");
            if (policyVersion < 1) throw new IllegalArgumentException("policyVersion must be positive");
            goal = ApiV1Text.required(goal, "goal", 10000);
            status = ApiV1Text.required(status, "status", 64);
            if (version < 0) throw new IllegalArgumentException("version must not be negative");
        }
    }

    public record PlanVersion(String missionId, long planVersion, String source,
                              List<String> nodeIds, Instant createdAt) {
        public PlanVersion {
            missionId = ApiV1Text.id(missionId, "missionId");
            if (planVersion < 1) throw new IllegalArgumentException("planVersion must be positive");
            source = ApiV1Text.required(source, "source", 64);
            nodeIds = List.copyOf(nodeIds == null ? List.of() : nodeIds);
        }
    }

    public record Run(String runId, String organizationId, String missionId,
                      long planVersion, String status, Instant submittedAt,
                      Instant updatedAt) {
        public Run {
            runId = ApiV1Text.id(runId, "runId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            missionId = ApiV1Text.id(missionId, "missionId");
            if (planVersion < 1) throw new IllegalArgumentException("planVersion must be positive");
            status = ApiV1Text.required(status, "status", 64);
        }
    }

    public record Approval(String approvalId, String organizationId, String runId,
                           String agentInstanceId, String status, String actionDigest,
                           Instant expiresAt) {
        public Approval {
            approvalId = ApiV1Text.id(approvalId, "approvalId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            runId = ApiV1Text.id(runId, "runId");
            agentInstanceId = ApiV1Text.id(agentInstanceId, "agentInstanceId");
            status = ApiV1Text.required(status, "status", 64);
            actionDigest = ApiV1Text.required(actionDigest, "actionDigest", 256);
        }
    }

    public record Artifact(String artifactId, String organizationId, String runId,
                           String mediaType, String schemaVersion, String locationRef,
                           String contentDigest, long size, Instant createdAt,
                           String verificationStatus) {
        public Artifact {
            artifactId = ApiV1Text.id(artifactId, "artifactId");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            runId = ApiV1Text.id(runId, "runId");
            mediaType = ApiV1Text.required(mediaType, "mediaType", 512);
            schemaVersion = ApiV1Text.schema(schemaVersion);
            locationRef = ApiV1Text.required(locationRef, "locationRef", 2048);
            contentDigest = ApiV1Text.required(contentDigest, "contentDigest", 256);
            if (size < 0) throw new IllegalArgumentException("size must not be negative");
            verificationStatus = ApiV1Text.required(verificationStatus, "verificationStatus", 64);
        }
    }

    /** Keeps generic provider fields out of the public contract. */
    public record ExtensionFields(Map<String, String> values) {
        public ExtensionFields {
            values = Map.copyOf(values == null ? Map.of() : values);
        }
    }
}
