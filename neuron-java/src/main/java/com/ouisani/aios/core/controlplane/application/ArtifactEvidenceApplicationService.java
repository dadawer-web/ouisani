package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactLineage;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Application boundary for metadata-only artifacts and structured evidence.
 * It never reads or writes content itself: a ResourceSpace/Artifact Connector
 * is injected through {@link ArtifactContentVerifier}.
 */
public final class ArtifactEvidenceApplicationService {

    private final ArtifactMetadataRepository artifacts;
    private final EvidenceRepository evidence;
    private final AdapterExecutionEvidenceRepository executionFacts;
    private final ArtifactContentVerifier verifier;
    private final Clock clock;
    private final Object writeLock = new Object();

    /** Safe default for composition that has not mounted a content connector yet. */
    public ArtifactEvidenceApplicationService(SqliteConnectionFactory database) {
        this(database, metadata -> ArtifactContentVerifier.Verification.gap(
                "VERIFIER_NOT_CONFIGURED"), Clock.systemUTC());
    }

    public ArtifactEvidenceApplicationService(SqliteConnectionFactory database,
                                              ArtifactContentVerifier verifier) {
        this(database, verifier, Clock.systemUTC());
    }

    public ArtifactEvidenceApplicationService(SqliteConnectionFactory database,
                                              ArtifactContentVerifier verifier,
                                              Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.artifacts = new ArtifactMetadataRepository(database);
        this.evidence = new EvidenceRepository(database);
        this.executionFacts = new AdapterExecutionEvidenceRepository(database);
        this.verifier = Objects.requireNonNull(verifier, "artifact verifier must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Records metadata even when content is missing or changed, but records an
     * explicit EVIDENCE_GAP instead of claiming verification.
     */
    public ArtifactResult createArtifact(ArtifactMetadata metadata) {
        Objects.requireNonNull(metadata, "artifact metadata must not be null");
        synchronized (writeLock) {
            Optional<ArtifactRecord> existing = artifacts.find(
                    metadata.organizationId(), metadata.artifactId());
            if (existing.isPresent()) {
                return existing.get().metadata().equals(metadata)
                        ? ArtifactResult.idempotent(existing.get())
                        : ArtifactResult.rejected("ARTIFACT_CONFLICT",
                        "artifact id already contains different metadata");
            }
            ArtifactContentVerifier.Verification verification;
            try {
                verification = verifier.verify(metadata);
            } catch (RuntimeException failure) {
                verification = ArtifactContentVerifier.Verification.gap("VERIFICATION_FAILED");
            }
            ArtifactRecord stored;
            try {
                stored = artifacts.insert(metadata, verification.status(), verification.code());
            } catch (ArtifactMetadataRepository.RepositoryException failure) {
                return ArtifactResult.rejected(failure.code(), "artifact metadata write was rejected");
            }
            return verification.verified()
                    ? ArtifactResult.created(stored)
                    : ArtifactResult.gap(stored, verification.code());
        }
    }

    public ArtifactReadResult readArtifact(StableId organizationId, StableId artifactId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(artifactId, "artifact id must not be null");
        Optional<ArtifactRecord> value = artifacts.find(organizationId, artifactId);
        if (value.isPresent()) return ArtifactReadResult.found(value.get());
        if (artifacts.findAny(artifactId).isPresent()) {
            return ArtifactReadResult.denied("ORGANIZATION_SCOPE_DENIED");
        }
        return ArtifactReadResult.notFound();
    }

    /**
     * Persists a record only after every non-null reference can be resolved in
     * the same organization/run scope.  Unknown source tables are rejected,
     * never filled with a made-up ID.
     */
    public EvidenceResult recordEvidence(EvidenceRecord requested) {
        Objects.requireNonNull(requested, "evidence record must not be null");
        synchronized (writeLock) {
            Optional<EvidenceRecord> existing = evidence.find(
                    requested.organizationId(), requested.evidenceId());
            if (existing.isPresent()) {
                return existing.get().equals(requested)
                        ? EvidenceResult.idempotent(existing.get())
                        : EvidenceResult.rejected("EVIDENCE_CONFLICT",
                        "evidence id already contains a different record");
            }
            if (evidence.findAny(requested.evidenceId()).isPresent()) {
                return EvidenceResult.denied("ORGANIZATION_SCOPE_DENIED");
            }

            String missing = missingReference(requested);
            if (missing != null) return EvidenceResult.gap(missing);

            EvidenceRecord stored = requested;
            if (requested.artifactId() != null) {
                ArtifactRecord artifact = artifacts.find(requested.organizationId(),
                        requested.artifactId()).orElseThrow();
                if (artifact.hasEvidenceGap() && requested.status() == EvidenceStatus.VERIFIED) {
                    stored = withGap(requested, "ARTIFACT_EVIDENCE_GAP");
                }
            }
            try {
                return EvidenceResult.created(evidence.insert(stored));
            } catch (EvidenceRepository.RepositoryException failure) {
                return EvidenceResult.rejected(failure.code(), "evidence write was rejected");
            }
        }
    }

    public Optional<EvidenceRecord> findEvidence(StableId organizationId, StableId evidenceId) {
        return evidence.find(organizationId, evidenceId);
    }

    /**
     * Scoped reverse lookup used by evidence consumers.  The lookup is kept
     * behind the application service so callers cannot treat a message ID as
     * proof without checking its organization and run.
     */
    public boolean agentMessageExists(StableId organizationId, StableId runId,
                                      StableId messageId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Objects.requireNonNull(messageId, "message id must not be null");
        return evidence.agentMessageExists(organizationId, runId, messageId);
    }

    public List<ArtifactRecord> findArtifacts(StableId organizationId, StableId runId) {
        return artifacts.findByRun(organizationId, runId);
    }

    public List<EvidenceRecord> findEvidenceForArtifact(StableId organizationId,
                                                         StableId artifactId) {
        return evidence.findByArtifact(organizationId, artifactId);
    }

    public List<EvidenceRecord> findEvidenceForRun(StableId organizationId, StableId runId) {
        return evidence.findByRun(organizationId, runId);
    }

    /** Resolves artifact-to-artifact input references without fabricating gaps. */
    public LineageResult queryLineage(StableId organizationId, StableId artifactId) {
        ArtifactReadResult root = readArtifact(organizationId, artifactId);
        if (root.outcome() == ReadOutcome.DENIED) {
            return LineageResult.denied(root.error().code());
        }
        if (root.value() == null) return LineageResult.notFound();
        List<StableId> refs = artifacts.lineageRefs(organizationId, artifactId);
        List<StableId> missing = new ArrayList<>();
        for (StableId ref : refs) {
            if (artifacts.find(organizationId, ref).isEmpty()) missing.add(ref);
        }
        ArtifactLineage lineage = new ArtifactLineage(organizationId, artifactId, refs, missing,
                missing.isEmpty() ? EvidenceStatus.VERIFIED : EvidenceStatus.EVIDENCE_GAP);
        return new LineageResult(ReadOutcome.FOUND, lineage, null);
    }

    public ArtifactMetadataRepository artifactRepository() {
        return artifacts;
    }

    public EvidenceRepository evidenceRepository() {
        return evidence;
    }

    /** Facts written by the explicit adapter execution boundary. */
    public AdapterExecutionEvidenceRepository executionEvidenceRepository() {
        return executionFacts;
    }

    private String missingReference(EvidenceRecord value) {
        if (value.artifactId() != null) {
            Optional<ArtifactRecord> artifact = artifacts.find(value.organizationId(), value.artifactId());
            if (artifact.isEmpty()) return "ARTIFACT_NOT_FOUND";
            if (!value.runId().equals(artifact.get().metadata().runId())) {
                return "ARTIFACT_SCOPE_DENIED";
            }
        }
        if (value.policyDecisionId() != null && !evidence.policyDecisionExists(
                value.organizationId(), value.runId(), value.policyDecisionId())) {
            return "POLICY_DECISION_NOT_FOUND";
        }
        if (value.approvalId() != null && !evidence.approvalExists(
                value.organizationId(), value.runId(), value.approvalId())) {
            return "APPROVAL_NOT_FOUND";
        }
        if (value.routeDecisionId() != null && !executionFacts.routeExists(
                value.organizationId(), value.runId(), value.routeDecisionId())) {
            return "ROUTE_DECISION_NOT_FOUND";
        }
        if (value.delegationId() != null && !executionFacts.delegationExists(
                value.organizationId(), value.runId(), value.delegationId())) {
            return "DELEGATION_NOT_FOUND";
        }
        if (value.actionId() != null && !executionFacts.actionExists(
                value.organizationId(), value.runId(), value.actionId())) {
            return "ACTION_NOT_FOUND";
        }
        if (value.resultId() != null && !executionFacts.resultExists(
                value.organizationId(), value.runId(), value.resultId())) {
            return "RESULT_NOT_FOUND";
        }
        if (value.agentMessageId() != null) {
            if (!evidence.agentMessageExists(value.organizationId(), value.runId(),
                    value.agentMessageId())) {
                return evidence.agentMessageExistsAny(value.agentMessageId())
                        ? "AGENT_MESSAGE_SCOPE_DENIED" : "AGENT_MESSAGE_NOT_FOUND";
            }
        }
        if (value.memoryRefId() != null) {
            return "UNVERIFIED_MEMORY_REFERENCE";
        }
        return null;
    }

    private static EvidenceRecord withGap(EvidenceRecord value, String code) {
        return new EvidenceRecord(value.evidenceId(), value.organizationId(), value.runId(),
                value.artifactId(), value.routeDecisionId(), value.delegationId(),
                value.policyDecisionId(), value.approvalId(), value.actionId(),
                value.agentMessageId(), value.memoryRefId(), value.kind(), value.summary(),
                value.createdAt(), EvidenceStatus.EVIDENCE_GAP, code, value.resultId());
    }

    public enum Outcome { CREATED, IDEMPOTENT, EVIDENCE_GAP, REJECTED, DENIED }

    public enum ReadOutcome { FOUND, NOT_FOUND, DENIED }

    public record ServiceError(String code, String message) {
        public ServiceError {
            code = requiredText(code, "error code");
            message = requiredText(message, "error message");
        }
    }

    public record ArtifactResult(Outcome outcome, ArtifactRecord value,
                                 ArtifactContentVerifier.Verification verification,
                                 ServiceError error) {
        public ArtifactResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.CREATED || outcome == Outcome.IDEMPOTENT
                    || outcome == Outcome.EVIDENCE_GAP) && value == null) {
                throw new IllegalArgumentException("artifact result needs a value");
            }
        }

        private static ArtifactResult created(ArtifactRecord value) {
            return new ArtifactResult(Outcome.CREATED, value,
                    new ArtifactContentVerifier.Verification(value.status(), value.verificationCode()), null);
        }

        private static ArtifactResult idempotent(ArtifactRecord value) {
            return new ArtifactResult(Outcome.IDEMPOTENT, value,
                    new ArtifactContentVerifier.Verification(value.status(), value.verificationCode()), null);
        }

        private static ArtifactResult gap(ArtifactRecord value, String code) {
            return new ArtifactResult(Outcome.EVIDENCE_GAP, value,
                    new ArtifactContentVerifier.Verification(EvidenceStatus.EVIDENCE_GAP, code), null);
        }

        private static ArtifactResult rejected(String code, String message) {
            return new ArtifactResult(Outcome.REJECTED, null, null,
                    new ServiceError(code, message));
        }
    }

    public record ArtifactReadResult(ReadOutcome outcome, ArtifactRecord value,
                                     ServiceError error) {
        public ArtifactReadResult {
            outcome = Objects.requireNonNull(outcome);
        }

        private static ArtifactReadResult found(ArtifactRecord value) {
            return new ArtifactReadResult(ReadOutcome.FOUND,
                    Objects.requireNonNull(value), null);
        }

        private static ArtifactReadResult notFound() {
            return new ArtifactReadResult(ReadOutcome.NOT_FOUND, null,
                    new ServiceError("ARTIFACT_NOT_FOUND", "artifact metadata is not found"));
        }

        private static ArtifactReadResult denied(String code) {
            return new ArtifactReadResult(ReadOutcome.DENIED, null,
                    new ServiceError(code, "artifact scope is not accessible"));
        }
    }

    public record EvidenceResult(Outcome outcome, EvidenceRecord value, ServiceError error) {
        public EvidenceResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.CREATED || outcome == Outcome.IDEMPOTENT) && value == null) {
                throw new IllegalArgumentException("accepted evidence result needs a value");
            }
        }

        private static EvidenceResult created(EvidenceRecord value) {
            return new EvidenceResult(Outcome.CREATED, value, null);
        }

        private static EvidenceResult idempotent(EvidenceRecord value) {
            return new EvidenceResult(Outcome.IDEMPOTENT, value, null);
        }

        private static EvidenceResult gap(String code) {
            return new EvidenceResult(Outcome.EVIDENCE_GAP, null,
                    new ServiceError(code, "evidence reference is not available"));
        }

        private static EvidenceResult denied(String code) {
            return new EvidenceResult(Outcome.DENIED, null,
                    new ServiceError(code, "evidence scope is not accessible"));
        }

        private static EvidenceResult rejected(String code, String message) {
            return new EvidenceResult(Outcome.REJECTED, null,
                    new ServiceError(code, message));
        }
    }

    public record LineageResult(ReadOutcome outcome, ArtifactLineage value,
                                ServiceError error) {
        public LineageResult {
            outcome = Objects.requireNonNull(outcome);
        }

        private static LineageResult denied(String code) {
            return new LineageResult(ReadOutcome.DENIED, null,
                    new ServiceError(code, "lineage scope is not accessible"));
        }

        private static LineageResult notFound() {
            return new LineageResult(ReadOutcome.NOT_FOUND, null,
                    new ServiceError("ARTIFACT_NOT_FOUND", "artifact metadata is not found"));
        }
    }

    private static String requiredText(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return value;
    }
}
