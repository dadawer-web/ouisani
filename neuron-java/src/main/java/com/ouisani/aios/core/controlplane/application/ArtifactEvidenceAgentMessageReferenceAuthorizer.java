package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageReferenceAuthorizer;

import java.util.Objects;

/**
 * Reference-only authorization adapter.  It reads Artifact metadata through
 * the existing Evidence service and requires an explicit Memory checker; it
 * never opens an Artifact location or Memory store itself.
 */
public final class ArtifactEvidenceAgentMessageReferenceAuthorizer
        implements AgentMessageReferenceAuthorizer {

    private final ArtifactEvidenceApplicationService artifacts;
    private final MemoryReferenceAuthorizer memories;

    public ArtifactEvidenceAgentMessageReferenceAuthorizer(
            ArtifactEvidenceApplicationService artifacts,
            MemoryReferenceAuthorizer memories) {
        this.artifacts = Objects.requireNonNull(artifacts, "artifact service must not be null");
        this.memories = Objects.requireNonNull(memories, "memory authorizer must not be null");
    }

    @Override
    public Decision authorize(AgentMessageEnvelope message) {
        for (StableId artifactId : message.artifactRefs()) {
            ArtifactEvidenceApplicationService.ArtifactReadResult read = artifacts.readArtifact(
                    message.organizationId(), artifactId);
            if (read.outcome() != ArtifactEvidenceApplicationService.ReadOutcome.FOUND) {
                return denied(read.error() == null ? "MESSAGE_ARTIFACT_NOT_AUTHORIZED"
                        : read.error().code());
            }
            ArtifactRecord record = read.value();
            if (!message.runId().equals(record.metadata().runId())) {
                return denied("MESSAGE_ARTIFACT_RUN_SCOPE_DENIED");
            }
        }
        for (StableId memoryId : message.memoryRefs()) {
            MemoryReferenceAuthorizer.Decision decision = memories.authorize(
                    message.organizationId(), message.runId(), memoryId);
            if (!decision.allowed()) return denied(decision.reasonCode());
        }
        return new Decision(Outcome.ALLOWED, "MESSAGE_REFERENCES_AUTHORIZED");
    }

    @FunctionalInterface
    public interface MemoryReferenceAuthorizer {
        Decision authorize(StableId organizationId, StableId runId, StableId memoryId);

        record Decision(Outcome outcome, String reasonCode) {
            public Decision {
                outcome = Objects.requireNonNull(outcome);
                reasonCode = Objects.requireNonNull(reasonCode);
            }

            public boolean allowed() {
                return outcome == Outcome.ALLOWED;
            }
        }

        enum Outcome { ALLOWED, DENIED }
    }

    public static MemoryReferenceAuthorizer denyMemoryReferences() {
        return (organizationId, runId, memoryId) ->
                new MemoryReferenceAuthorizer.Decision(
                        MemoryReferenceAuthorizer.Outcome.DENIED,
                        "MESSAGE_MEMORY_NOT_AUTHORIZED");
    }

    private static Decision denied(String reasonCode) {
        return new Decision(Outcome.DENIED, reasonCode);
    }
}
