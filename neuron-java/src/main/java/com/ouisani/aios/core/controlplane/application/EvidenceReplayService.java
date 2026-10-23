package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceStateFact;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLease;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Read-only replay and deterministic export boundary for one persisted Run.
 *
 * <p>The service deliberately composes existing repositories instead of
 * creating a second evidence store.  Replay does not call an Adapter, Tool,
 * LLM, EventBus publisher or remote service.  Artifact bytes are optional and
 * can only be supplied by an explicitly injected read-only reader.</p>
 */
public final class EvidenceReplayService {

    public static final String BUNDLE_SCHEMA_VERSION = "evidence-bundle.v1";
    private static final Gson JSON = new Gson();

    private final SqliteConnectionFactory database;
    private final Clock clock;
    private final ArtifactContentReader contentReader;
    private final ArtifactMetadataRepository artifacts;
    private final EvidenceRepository evidence;
    private final AdapterExecutionEvidenceRepository executionFacts;
    private final ActionLedgerRepository actionLedger;
    private final DelegationLeaseRepository delegations;
    private final PolicyDecisionRepository policyDecisions;
    private final AgentMessageRepository messages;
    private final MemoryMetadataRepository memories;
    private final RuntimeAgentLeaseRepository runtimeFacts;
    private final SqliteRunControlJournal timeline;

    public EvidenceReplayService(SqliteConnectionFactory database, Clock clock) {
        this(database, clock, ArtifactContentReader.unavailable());
    }

    public EvidenceReplayService(SqliteConnectionFactory database, Clock clock,
                                 ArtifactContentReader contentReader) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.contentReader = Objects.requireNonNull(contentReader,
                "artifact content reader must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        this.artifacts = new ArtifactMetadataRepository(database);
        this.evidence = new EvidenceRepository(database);
        this.executionFacts = new AdapterExecutionEvidenceRepository(database);
        this.actionLedger = new ActionLedgerRepository(database, false);
        this.delegations = new DelegationLeaseRepository(database);
        this.policyDecisions = new PolicyDecisionRepository(database);
        this.messages = new AgentMessageRepository(database);
        this.memories = new MemoryMetadataRepository(database);
        this.runtimeFacts = new RuntimeAgentLeaseRepository(database);
        this.timeline = new SqliteRunControlJournal(database);
    }

    /** Replays only the requested Organization/Run scope. */
    public ReplayResult replay(ReplayRequest request) {
        Objects.requireNonNull(request, "replay request must not be null");
        Optional<RunFacts> run = runFacts(request.runId());
        if (run.isEmpty()) return ReplayResult.notFound();
        if (!request.organizationId().equals(run.get().organizationId())) {
            return ReplayResult.denied("ORGANIZATION_SCOPE_DENIED");
        }
        return ReplayResult.found(buildBundle(run.get()).bundle());
    }

    /** Builds an in-memory stable package description and records its audit. */
    public ExportResult export(ExportRequest request) {
        return exportInternal(request, null);
    }

    /** Writes only controlled files below the caller-provided output directory. */
    public ExportResult exportTo(ExportRequest request, Path outputDirectory) {
        Objects.requireNonNull(outputDirectory, "export output directory must not be null");
        return exportInternal(request, outputDirectory);
    }

    public List<ExportAudit> exportAudits(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<ExportAudit> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT export_id, organization_id, run_id, operator_id, export_scope,
                           manifest_digest, item_count, created_at
                      FROM evidence_export_audit
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at ASC, export_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(new ExportAudit(
                            rows.getString("export_id"),
                            new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("run_id")),
                            rows.getString("operator_id"), rows.getString("export_scope"),
                            rows.getString("manifest_digest"), rows.getInt("item_count"),
                            Instant.ofEpochMilli(rows.getLong("created_at"))));
                }
            }
            return List.copyOf(result);
        });
    }

    /**
     * Pure timeline inspection seam used by the replay tests.  The database
     * primary key normally prevents duplicate event IDs; the seam also
     * protects import/replay callers from an externally assembled event list.
     */
    public static TimelineInspection inspectTimeline(List<EventEnvelope> source) {
        Objects.requireNonNull(source, "timeline source must not be null");
        Map<String, EventEnvelope> unique = new LinkedHashMap<>();
        List<Gap> gaps = new ArrayList<>();
        int duplicates = 0;
        for (EventEnvelope event : source) {
            if (event == null) {
                gaps.add(new Gap("TIMELINE_EVENT_NULL", "timeline", "null event was not fabricated"));
                continue;
            }
            String id = event.eventId().value();
            EventEnvelope previous = unique.putIfAbsent(id, event);
            if (previous != null) {
                duplicates++;
                if (!previous.equals(event)) {
                    gaps.add(new Gap("TIMELINE_EVENT_CONFLICT", id,
                            "same eventId has conflicting immutable facts"));
                }
            }
        }
        List<EventEnvelope> ordered = unique.values().stream()
                .sorted(Comparator.comparingLong(EventEnvelope::sequence)
                        .thenComparing(event -> event.eventId().value()))
                .toList();
        long expected = 1;
        for (EventEnvelope event : ordered) {
            if (event.sequence() < expected) {
                gaps.add(new Gap("TIMELINE_SEQUENCE_CONFLICT", event.eventId().value(),
                        "sequence is not strictly increasing after event-id de-duplication"));
            } else if (event.sequence() > expected) {
                gaps.add(new Gap("TIMELINE_SEQUENCE_GAP", event.eventId().value(),
                        "expected sequence " + expected + " but found " + event.sequence()));
            }
            expected = Math.max(expected, event.sequence() + 1);
        }
        List<TimelineEntry> entries = ordered.stream().map(EvidenceReplayService::timelineEntry).toList();
        return new TimelineInspection(entries, gaps, duplicates);
    }

    private ReplayBundleBuild buildBundle(RunFacts run) {
        List<Gap> gaps = new ArrayList<>();
        TimelineInspection timelineInspection = inspectTimeline(timeline.events(
                run.organizationId(), run.runId()));
        gaps.addAll(timelineInspection.gaps());

        List<ArtifactRecord> artifactRecords = artifacts.findByRun(run.organizationId(), run.runId());
        List<ArtifactEntry> artifactEntries = new ArrayList<>();
        Set<String> artifactIds = new LinkedHashSet<>();
        for (ArtifactRecord value : artifactRecords) {
            artifactIds.add(value.metadata().artifactId().value());
            artifactEntries.add(artifactEntry(value, gaps));
            if (value.metadata().resourceSpaceId() == null) {
                gaps.add(new Gap("ARTIFACT_RESOURCE_SPACE_MISSING",
                        value.metadata().artifactId().value(),
                        "artifact predates the ResourceSpace storage-context migration"));
            }
            if (value.metadata().retentionPolicy() == null) {
                gaps.add(new Gap("ARTIFACT_RETENTION_MISSING",
                        value.metadata().artifactId().value(),
                        "artifact retention policy is not recorded"));
            }
            for (StableId input : value.metadata().inputRefs()) {
                if (!artifactIds.contains(input.value())
                        && artifactRecords.stream().noneMatch(other ->
                        other.metadata().artifactId().equals(input))) {
                    gaps.add(new Gap("ARTIFACT_INPUT_MISSING", value.metadata().artifactId().value(),
                            "input artifact " + input.value() + " is not present in this Run"));
                }
            }
        }

        List<EvidenceRecord> evidenceRecords = evidence.findByRun(
                run.organizationId(), run.runId());
        List<EvidenceEntry> evidenceEntries = evidenceRecords.stream()
                .map(EvidenceReplayService::evidenceEntry).toList();
        for (EvidenceRecord value : evidenceRecords) {
            if (value.hasEvidenceGap()) {
                gaps.add(new Gap(value.gapCode(), value.evidenceId().value(),
                        "persisted evidence record reports a gap"));
            }
            checkReference(gaps, "ARTIFACT_REF_MISSING", value.evidenceId(), value.artifactId(), artifactIds);
        }

        List<AdapterExecutionEvidenceRepository.RouteFact> routes = executionFacts.findRoutes(
                run.organizationId(), run.runId());
        List<AdapterExecutionEvidenceRepository.ActionFact> executionActions = executionFacts.findActions(
                run.organizationId(), run.runId());
        List<AdapterExecutionEvidenceRepository.ResultFact> results = executionFacts.findResults(
                run.organizationId(), run.runId());
        List<ActionRecord> ledgerActions = actionLedger.findAll(run.organizationId(), run.runId());
        List<ApprovalRequest> approvalRecords = policyDecisions.findRequests(
                run.organizationId(), run.runId());
        List<AgentMessageRepository.StoredMessage> messageRecords = messages.findByRun(
                run.organizationId(), run.runId());
        List<DelegationLease> delegationRecords = delegations.findByRun(
                run.organizationId(), run.runId());
        List<MemoryRecord> memoryRecords = memories.listCurrent(run.organizationId(), null);

        Set<String> policyIds = new LinkedHashSet<>();
        approvalRecords.forEach(value -> policyIds.add(value.decisionId().value()));
        executionActions.forEach(value -> policyIds.add(value.policyDecisionId().value()));
        ledgerActions.stream().map(ActionRecord::policyDecisionId).filter(Objects::nonNull)
                .map(StableId::value).forEach(policyIds::add);
        evidenceRecords.stream().map(EvidenceRecord::policyDecisionId).filter(Objects::nonNull)
                .map(StableId::value).forEach(policyIds::add);
        List<PolicyDecisionRecord> policyRecords = policyIds.stream()
                .map(StableId::new).map(policyDecisions::findDecision)
                .flatMap(Optional::stream).filter(value -> value.organizationId().equals(run.organizationId())
                        && value.runId().equals(run.runId())).toList();

        List<IdentityEntry> identityEntries = identities(routes, executionActions, ledgerActions,
                runtimeFacts.findAgentInstances(run.organizationId(), run.runId()),
                runtimeFacts.findLeases(run.organizationId(), run.runId()));
        List<Gap> referenceGaps = referenceGaps(run, artifactIds, evidenceRecords, routes,
                executionActions, results, ledgerActions, approvalRecords, messageRecords,
                delegationRecords, memoryRecords, policyRecords);
        gaps.addAll(referenceGaps);

        EvidenceBundle base = new EvidenceBundle(BUNDLE_SCHEMA_VERSION,
                run.organizationId().value(), run.runId().value(), versionEntry(run),
                timelineInspection.entries(), identityEntries, routes.stream().map(EvidenceReplayService::routeEntry).toList(),
                delegationRecords.stream().map(EvidenceReplayService::delegationEntry).toList(),
                policyRecords.stream().map(EvidenceReplayService::policyEntry).toList(),
                approvalRecords.stream().map(EvidenceReplayService::approvalEntry).toList(),
                ledgerActions.stream().map(EvidenceReplayService::actionEntry).toList(),
                executionActions.stream().map(EvidenceReplayService::executionActionEntry).toList(),
                results.stream().map(EvidenceReplayService::resultEntry).toList(),
                messageRecords.stream().map(EvidenceReplayService::messageEntry).toList(),
                memoryRecords.stream().filter(value -> isRunMemory(value, run.runId()))
                        .map(EvidenceReplayService::memoryEntry).toList(),
                artifactEntries, evidenceEntries, List.copyOf(deduplicateGaps(gaps)),
                new Verification(false, false, false, true, timelineInspection.duplicateEventCount(),
                        false), "pending");
        Verification verification = new Verification(
                base.gaps().stream().noneMatch(value -> value.code().startsWith("TIMELINE_")),
                base.gaps().stream().noneMatch(value -> value.code().contains("REF_MISSING")
                        || value.code().contains("INPUT_MISSING")
                        || value.code().contains("SCOPE")),
                base.artifacts().stream().allMatch(ArtifactEntry::digestVerified), true,
                timelineInspection.duplicateEventCount(), base.gaps().isEmpty());
        EvidenceBundle checksummed = new EvidenceBundle(base.schemaVersion(), base.organizationId(),
                base.runId(), base.versions(), base.timeline(), base.identityChain(), base.routes(),
                base.delegations(), base.policyDecisions(), base.approvals(), base.actions(),
                base.executionActions(), base.results(), base.messages(), base.memoryReferences(),
                base.artifacts(), base.evidence(), base.gaps(), verification, "pending");
        String checksum = digest(canonicalJson(bundleMap(checksummed, false))
                .getBytes(StandardCharsets.UTF_8));
        return new ReplayBundleBuild(new EvidenceBundle(base.schemaVersion(), base.organizationId(),
                base.runId(), base.versions(), base.timeline(), base.identityChain(), base.routes(),
                base.delegations(), base.policyDecisions(), base.approvals(), base.actions(),
                base.executionActions(), base.results(), base.messages(), base.memoryReferences(),
                base.artifacts(), base.evidence(), base.gaps(), verification, checksum), artifactRecords);
    }

    private List<Gap> referenceGaps(RunFacts run, Set<String> artifactIds,
                                    List<EvidenceRecord> evidenceRecords,
                                    List<AdapterExecutionEvidenceRepository.RouteFact> routes,
                                    List<AdapterExecutionEvidenceRepository.ActionFact> executionActions,
                                    List<AdapterExecutionEvidenceRepository.ResultFact> results,
                                    List<ActionRecord> ledgerActions, List<ApprovalRequest> approvals,
                                    List<AgentMessageRepository.StoredMessage> messages,
                                    List<DelegationLease> delegations, List<MemoryRecord> memories,
                                    List<PolicyDecisionRecord> policies) {
        List<Gap> gaps = new ArrayList<>();
        Set<String> routeIds = ids(routes.stream().map(value -> value.routeDecisionId().value()).toList());
        Set<String> actionIds = new LinkedHashSet<>();
        executionActions.forEach(value -> actionIds.add(value.actionId().value()));
        ledgerActions.forEach(value -> actionIds.add(value.actionId()));
        Set<String> resultIds = ids(results.stream().map(value -> value.resultId().value()).toList());
        Set<String> approvalIds = ids(approvals.stream().map(value -> value.approvalId().value()).toList());
        Set<String> delegationIds = ids(delegations.stream().map(value -> value.delegationId().value()).toList());
        Set<String> memoryIds = ids(memories.stream().map(value -> value.memoryId().value()).toList());
        Set<String> policyIds = ids(policies.stream().map(value -> value.decisionId().value()).toList());
        Set<String> messageIds = ids(messages.stream().map(value -> value.message().messageId().value()).toList());
        for (EvidenceRecord value : evidenceRecords) {
            checkReference(gaps, "ROUTE_REF_MISSING", value.evidenceId(), value.routeDecisionId(), routeIds);
            checkReference(gaps, "DELEGATION_REF_MISSING", value.evidenceId(), value.delegationId(), delegationIds);
            checkReference(gaps, "POLICY_DECISION_REF_MISSING", value.evidenceId(), value.policyDecisionId(), policyIds);
            checkReference(gaps, "APPROVAL_REF_MISSING", value.evidenceId(), value.approvalId(), approvalIds);
            checkReference(gaps, "ACTION_REF_MISSING", value.evidenceId(), value.actionId(), actionIds);
            checkReference(gaps, "MESSAGE_REF_MISSING", value.evidenceId(), value.agentMessageId(), messageIds);
            checkReference(gaps, "MEMORY_REF_MISSING", value.evidenceId(), value.memoryRefId(), memoryIds);
            checkReference(gaps, "RESULT_REF_MISSING", value.evidenceId(), value.resultId(), resultIds);
        }
        for (ActionRecord value : ledgerActions) {
            if (value.resultRef() != null && !resultIds.contains(value.resultRef())) {
                gaps.add(new Gap("RESULT_REF_MISSING", value.actionId(),
                        "Action Ledger resultRef is not in the persisted result facts"));
            }
            if (value.executorId() == null || value.delegationId() == null
                    || value.policyDecisionId() == null) {
                gaps.add(new Gap("ACTION_IDENTITY_INCOMPLETE", value.actionId(),
                        "Action Ledger lacks a complete authorization identity chain"));
            }
        }
        for (AgentMessageRepository.StoredMessage value : messages) {
            for (StableId artifact : value.message().artifactRefs()) {
                checkReference(gaps, "MESSAGE_ARTIFACT_REF_MISSING", value.message().messageId(),
                        artifact, artifactIds);
            }
            for (StableId memory : value.message().memoryRefs()) {
                checkReference(gaps, "MESSAGE_MEMORY_REF_MISSING", value.message().messageId(),
                        memory, memoryIds);
            }
        }
        return gaps;
    }

    private List<IdentityEntry> identities(List<AdapterExecutionEvidenceRepository.RouteFact> routes,
                                           List<AdapterExecutionEvidenceRepository.ActionFact> actions,
                                           List<ActionRecord> ledger,
                                           List<AgentInstanceStateFact> agents,
                                           List<ExecutionLease> leases) {
        Map<String, IdentityEntry> result = new TreeMap<>();
        for (AdapterExecutionEvidenceRepository.RouteFact route : routes) {
            result.put("route:" + route.routeDecisionId().value(), new IdentityEntry(
                    "route:" + route.routeDecisionId().value(), route.agentProfileId().value(),
                    route.agentInstanceId().value(), route.executorId().value(),
                    route.assignmentLeaseId().value(), null, null, null));
        }
        for (AgentInstanceStateFact agent : agents) {
            result.putIfAbsent("agent:" + agent.agentInstanceId().value(), new IdentityEntry(
                    "agent:" + agent.agentInstanceId().value(), id(agent.agentProfileId()),
                    agent.agentInstanceId().value(), id(agent.executorId()), null, null, null, null));
        }
        for (ExecutionLease lease : leases) {
            result.putIfAbsent("lease:" + lease.leaseId().value(), new IdentityEntry(
                    "lease:" + lease.leaseId().value(), null, lease.agentInstanceId().value(),
                    null, lease.leaseId().value(), null, null, null));
        }
        for (AdapterExecutionEvidenceRepository.ActionFact action : actions) {
            result.putIfAbsent("action:" + action.actionId().value(), new IdentityEntry(
                    "action:" + action.actionId().value(), null, action.agentInstanceId().value(),
                    null, null, action.delegationId().value(), action.policyDecisionId().value(),
                    id(action.approvalId())));
        }
        for (ActionRecord action : ledger) {
            result.putIfAbsent("ledger:" + action.actionId(), new IdentityEntry(
                    "ledger:" + action.actionId(), null, id(action.agentInstanceId()),
                    id(action.executorId()), null, id(action.delegationId()),
                    id(action.policyDecisionId()), id(action.approvalId())));
        }
        return List.copyOf(result.values());
    }

    private ArtifactEntry artifactEntry(ArtifactRecord value, List<Gap> gaps) {
        ArtifactContentReader.ReadResult read;
        try {
            read = contentReader.read(value.metadata());
        } catch (RuntimeException failure) {
            read = ArtifactContentReader.ReadResult.unavailable();
            gaps.add(new Gap("ARTIFACT_CONTENT_READ_FAILED", value.metadata().artifactId().value(),
                    "content reader failed without exposing its exception"));
        }
        boolean digestVerified = false;
        String contentStatus = read.status().name();
        if (read.status() == ArtifactContentReader.Status.AVAILABLE) {
            digestVerified = value.metadata().contentDigest().equals(digest(read.content()));
            if (!digestVerified) {
                gaps.add(new Gap("ARTIFACT_DIGEST_MISMATCH", value.metadata().artifactId().value(),
                        "content bytes do not match the immutable metadata digest"));
                contentStatus = "DIGEST_MISMATCH";
            }
        } else if (value.status() == com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus.VERIFIED) {
            // A persisted verifier fact is retained for audit, but Replay
            // cannot independently verify bytes without an injected reader.
            contentStatus = "PERSISTED_VERIFIED";
            gaps.add(new Gap("ARTIFACT_CONTENT_UNVERIFIED", value.metadata().artifactId().value(),
                    "persisted metadata is verified, but artifact bytes were not available to replay"));
        } else {
            gaps.add(new Gap("ARTIFACT_CONTENT_UNVERIFIED", value.metadata().artifactId().value(),
                    "artifact bytes were not available to replay"));
        }
        return new ArtifactEntry(value.metadata().artifactId().value(), value.metadata().organizationId().value(),
                value.metadata().runId().value(), id(value.metadata().producerAgentId()),
                id(value.metadata().producerExecutorId()), value.metadata().resourceSpaceId() == null
                ? null : value.metadata().resourceSpaceId().value(), value.metadata().mediaType(),
                value.metadata().schemaVersion().toString(), safe(value.metadata().locationRef()),
                value.metadata().contentDigest(), value.metadata().size(), value.metadata().createdAt(),
                value.metadata().inputRefs().stream().map(StableId::value).toList(),
                value.metadata().retentionPolicy(), value.status().name(), value.verificationCode(),
                digestVerified, contentStatus);
    }

    private ExportResult exportInternal(ExportRequest request, Path outputDirectory) {
        Objects.requireNonNull(request, "export request must not be null");
        ReplayResult replay = replay(new ReplayRequest(request.organizationId(), request.runId()));
        if (replay.outcome() != ReplayOutcome.FOUND) {
            return new ExportResult(replay.outcome() == ReplayOutcome.DENIED
                    ? ExportOutcome.DENIED : ExportOutcome.NOT_FOUND, null, null, null,
                    List.of(), null, replay.reasonCode());
        }
        EvidenceBundle bundle = replay.bundle();
        Map<String, byte[]> fileBytes = new TreeMap<>();
        for (ArtifactEntry artifact : bundle.artifacts()) {
            String base = "contents/" + artifactFileStem(artifact.artifactId());
            if (request.includeContent()) {
                ArtifactContentReader.ReadResult read = readContent(artifact.artifactId(), bundle);
                if (read.status() == ArtifactContentReader.Status.AVAILABLE
                        && artifact.contentDigest().equals(digest(read.content()))) {
                    String mediaType = artifact.mediaType().toLowerCase(java.util.Locale.ROOT);
                    if (mediaType.startsWith("text/") || mediaType.contains("json")
                            || mediaType.contains("xml") || mediaType.contains("yaml")
                            || mediaType.contains("patch")) {
                        fileBytes.put(base + ".content", EvidenceSanitizer.redact(
                                new String(read.content(), StandardCharsets.UTF_8))
                                .getBytes(StandardCharsets.UTF_8));
                    } else {
                        fileBytes.put(base + ".ref.json", referenceBytes(artifact));
                    }
                } else {
                    fileBytes.put(base + ".ref.json", referenceBytes(artifact));
                }
            } else {
                fileBytes.put(base + ".ref.json", referenceBytes(artifact));
            }
        }
        List<ExportFile> files = fileBytes.entrySet().stream()
                .map(entry -> new ExportFile(entry.getKey(), digest(entry.getValue()),
                        entry.getValue().length, entry.getKey().endsWith(".ref.json"),
                        artifactIdForFile(entry.getKey(), bundle.artifacts())))
                .toList();
        Map<String, Object> manifestMap = bundleMap(bundle, true);
        LinkedHashMap<String, Object> exportMap = new LinkedHashMap<>();
        exportMap.put("scope", request.scope());
        exportMap.put("privateMemory", "REDACTED");
        exportMap.put("contentRequested", request.includeContent());
        exportMap.put("files", files.stream().map(EvidenceReplayService::fileMap).toList());
        manifestMap.put("export", exportMap);
        String manifest = JSON.toJson(manifestMap) + "\n";
        String manifestDigest = digest(manifest.getBytes(StandardCharsets.UTF_8));
        String exportId = "export-" + UUID.randomUUID();
        try {
            if (outputDirectory != null) {
                Path root = outputDirectory.toAbsolutePath().normalize();
                Files.createDirectories(root);
                Files.writeString(root.resolve("manifest.json"), manifest,
                        StandardCharsets.UTF_8);
                for (Map.Entry<String, byte[]> file : fileBytes.entrySet()) {
                    Path target = root.resolve(file.getKey()).normalize();
                    if (!target.startsWith(root)) {
                        throw new IOException("export path escaped output directory");
                    }
                    Files.createDirectories(target.getParent());
                    Files.write(target, file.getValue());
                }
            }
            recordExportAudit(exportId, request, manifestDigest,
                    bundle.artifacts().size() + bundle.evidence().size());
        } catch (IOException failure) {
            throw new IllegalStateException("EVIDENCE_EXPORT_WRITE_FAILED", failure);
        }
        return new ExportResult(ExportOutcome.CREATED, exportId, manifest, manifestDigest, files,
                outputDirectory == null ? null : outputDirectory.toAbsolutePath().normalize().toString(), null);
    }

    private ArtifactContentReader.ReadResult readContent(String artifactId, EvidenceBundle bundle) {
        ArtifactEntry entry = bundle.artifacts().stream()
                .filter(value -> value.artifactId().equals(artifactId)).findFirst().orElse(null);
        if (entry == null) return ArtifactContentReader.ReadResult.notFound();
        ArtifactMetadataRepository repository = artifacts;
        ArtifactRecord record = repository.find(bundle.organizationIdAsStableId(),
                new StableId(artifactId)).orElse(null);
        if (record == null) return ArtifactContentReader.ReadResult.notFound();
        try {
            return contentReader.read(record.metadata());
        } catch (RuntimeException failure) {
            return ArtifactContentReader.ReadResult.unavailable();
        }
    }

    private void recordExportAudit(String exportId, ExportRequest request, String manifestDigest,
                                   int itemCount) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO evidence_export_audit(
                        export_id, organization_id, run_id, operator_id, export_scope,
                        manifest_digest, item_count, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, exportId);
                statement.setString(2, request.organizationId().value());
                statement.setString(3, request.runId().value());
                statement.setString(4, request.operatorId());
                statement.setString(5, request.scope());
                statement.setString(6, manifestDigest);
                statement.setInt(7, itemCount);
                statement.setLong(8, clock.instant().toEpochMilli());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private Optional<RunFacts> runFacts(StableId runId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT r.organization_id, r.run_id, r.mission_id, r.plan_version,
                           r.organization_version_id, m.resource_space_id, m.policy_set_id,
                           m.policy_version
                      FROM control_plane_runs r
                      LEFT JOIN mission_specs m ON m.mission_id = r.mission_id
                     WHERE r.run_id = ?
                    """)) {
                statement.setString(1, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    Number policyVersion = (Number) rows.getObject("policy_version");
                    return Optional.of(new RunFacts(new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("run_id")),
                            new StableId(rows.getString("mission_id")), rows.getLong("plan_version"),
                            nullableId(rows.getString("organization_version_id")),
                            nullableId(rows.getString("resource_space_id")),
                            nullableId(rows.getString("policy_set_id")),
                            policyVersion == null ? null : policyVersion.longValue()));
                }
            }
        });
    }

    private static VersionEntry versionEntry(RunFacts run) {
        return new VersionEntry(run.missionId().value(), run.planVersion(), id(run.organizationVersionId()),
                id(run.resourceSpaceId()), id(run.policySetId()), run.policyVersion());
    }

    private static TimelineEntry timelineEntry(EventEnvelope event) {
        Map<String, String> fields = new TreeMap<>();
        event.payload().fields().forEach((key, value) -> fields.put(key, safe(value)));
        return new TimelineEntry(event.eventId().value(), event.schemaVersion().toString(),
                event.type().name(), event.sequence(), event.timestamp(), safe(event.traceId()),
                event.payload().kind(), fields);
    }

    private static RouteEntry routeEntry(AdapterExecutionEvidenceRepository.RouteFact value) {
        return new RouteEntry(value.routeDecisionId().value(), value.nodeId().value(),
                value.agentProfileId().value(), value.agentInstanceId().value(), value.executorId().value(),
                value.assignmentLeaseId().value(), value.policyLeaseId().value(), value.policySetId().value(),
                value.policyVersion(), value.resourceSpaceId().value(), safe(value.rulesVersion()),
                safe(value.traceId()), value.createdAt());
    }

    private static DelegationEntry delegationEntry(DelegationLease value) {
        return new DelegationEntry(value.delegationId().value(), value.parentDelegationId() == null
                ? null : value.parentDelegationId().value(), value.delegatorAgentInstanceId().value(),
                value.delegateeAgentInstanceId().value(), sorted(value.capabilitySet()),
                value.resourceScope().resourceSpace().resourceSpaceId().value(),
                sorted(value.resourceScope().grants()), value.budget().maxActions(),
                value.budget().usedActions(), value.issuedAt(), value.expiresAt(), value.status().name(),
                safe(value.reason()), value.version());
    }

    private static PolicyDecisionEntry policyEntry(PolicyDecisionRecord value) {
        return new PolicyDecisionEntry(value.decisionId().value(), value.agentInstanceId().value(),
                value.delegationId().value(), value.policySet().policySetId().value(),
                value.policySet().version(), safe(value.ruleId()), safe(value.capability()),
                value.resourceSpace().resourceSpaceId().value(), safe(value.actionDigest()),
                value.effect().name(), safe(value.reason()), safe(value.humanPrincipal()), value.createdAt(),
                value.expiresAt(), value.decidedAt(), safe(value.identityChain()), safe(value.resourceTarget()),
                safe(value.requester()), safe(value.requiredApproverRole()));
    }

    private static ApprovalEntry approvalEntry(ApprovalRequest value) {
        return new ApprovalEntry(value.approvalId().value(), value.actionId().value(),
                safe(value.actionDigest()), safe(value.identityChain()), value.organizationId().value(),
                value.runId().value(), value.agentInstanceId().value(), safe(value.capability()),
                safe(value.resourceTarget()), value.risk().name(), value.policyVersion() == null
                ? null : value.policyVersion().policySetId().value(), value.policyVersion() == null
                ? null : value.policyVersion().version(), safe(value.ruleId()), safe(value.requester()),
                safe(value.requiredApproverRole()), value.createdAt(), value.expiresAt(), value.status().name(),
                value.revokedAt(), safe(value.revokedBy()), safe(value.revocationReason()));
    }

    private static ActionEntry actionEntry(ActionRecord value) {
        return new ActionEntry(value.actionId(), safe(value.idempotencyKey()), safe(value.actionDigest()),
                value.organizationId().value(), value.runId().value(), value.nodeRunId().value(),
                id(value.agentInstanceId()), id(value.executorId()), id(value.delegationId()),
                id(value.policyDecisionId()), id(value.approvalId()), safe(value.tool()), safe(value.capability()),
                safe(value.target()), value.state().name(), value.attempt(), value.startedAt(), value.finishedAt(),
                safe(value.resultRef()), safe(value.resultSummary()), safe(value.error()), value.version());
    }

    private static ExecutionActionEntry executionActionEntry(
            AdapterExecutionEvidenceRepository.ActionFact value) {
        return new ExecutionActionEntry(value.actionId().value(), value.routeDecisionId().value(),
                value.delegationId().value(), value.policyDecisionId().value(), id(value.approvalId()),
                value.agentInstanceId().value(), safe(value.capability()), safe(value.operation()),
                safe(value.actionDigest()), safe(value.parameterSummary()), value.createdAt());
    }

    private static ResultEntry resultEntry(AdapterExecutionEvidenceRepository.ResultFact value) {
        return new ResultEntry(value.resultId().value(), value.routeDecisionId().value(),
                value.delegationId().value(), value.policyDecisionId().value(), id(value.approvalId()),
                value.actionId().value(), value.agentInstanceId().value(), value.executorId().value(),
                safe(value.resultStatus()), safe(value.summary()), value.observedAt());
    }

    private static MessageEntry messageEntry(AgentMessageRepository.StoredMessage value) {
        AgentMessageEnvelope message = value.message();
        return new MessageEntry(message.schemaVersion().toString(), message.messageId().value(),
                message.organizationId().value(), message.runId().value(), message.planVersionId().value(),
                message.fromAgentInstanceId().value(), id(message.toRole()), id(message.toAgentInstanceId()),
                message.messageType().name(), id(message.causationId()), message.correlationId().value(),
                message.sequence(), message.createdAt(), message.payloadType(),
                message.artifactRefs().stream().map(StableId::value).sorted().toList(),
                message.memoryRefs().stream().map(StableId::value).sorted().toList(), id(message.delegationId()),
                value.deliveryStatus().name(), safe(value.deliveryReason()), value.attemptCount(), value.deliveredAt());
    }

    private static MemoryEntry memoryEntry(MemoryRecord value) {
        boolean privateMemory = value.scope().name().equals("PRIVATE");
        return new MemoryEntry(value.memoryId().value(), value.version(), value.scope().name(),
                id(value.ownerId()), id(value.subjectId()), value.sourceRefs().stream().map(StableId::value)
                .sorted().toList(), privateMemory ? null : safe(value.contentRef()),
                privateMemory ? null : safe(value.summary()), safe(value.classification()),
                value.createdAt(), value.expiresAt(), value.status().name(), id(value.supersedes()),
                value.confidence(), privateMemory);
    }

    private static EvidenceEntry evidenceEntry(EvidenceRecord value) {
        return new EvidenceEntry(value.evidenceId().value(), id(value.artifactId()),
                id(value.routeDecisionId()), id(value.delegationId()), id(value.policyDecisionId()),
                id(value.approvalId()), id(value.actionId()), id(value.agentMessageId()),
                id(value.memoryRefId()), id(value.resultId()), safe(value.kind()), safe(value.summary()),
                value.createdAt(), value.status().name(), value.gapCode());
    }

    private static Map<String, Object> bundleMap(EvidenceBundle bundle, boolean includeChecksum) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", bundle.schemaVersion());
        result.put("organizationId", bundle.organizationId());
        result.put("runId", bundle.runId());
        result.put("versions", versionMap(bundle.versions()));
        result.put("timeline", bundle.timeline().stream().map(EvidenceReplayService::timelineMap).toList());
        result.put("identityChain", bundle.identityChain().stream().map(EvidenceReplayService::identityMap).toList());
        result.put("routes", bundle.routes().stream().map(EvidenceReplayService::routeMap).toList());
        result.put("delegations", bundle.delegations().stream().map(EvidenceReplayService::delegationMap).toList());
        result.put("policyDecisions", bundle.policyDecisions().stream().map(EvidenceReplayService::policyMap).toList());
        result.put("approvals", bundle.approvals().stream().map(EvidenceReplayService::approvalMap).toList());
        result.put("actions", bundle.actions().stream().map(EvidenceReplayService::actionMap).toList());
        result.put("executionActions", bundle.executionActions().stream().map(EvidenceReplayService::executionActionMap).toList());
        result.put("results", bundle.results().stream().map(EvidenceReplayService::resultMap).toList());
        result.put("messages", bundle.messages().stream().map(EvidenceReplayService::messageMap).toList());
        result.put("memoryReferences", bundle.memoryReferences().stream().map(EvidenceReplayService::memoryMap).toList());
        result.put("artifacts", bundle.artifacts().stream().map(EvidenceReplayService::artifactMap).toList());
        result.put("evidence", bundle.evidence().stream().map(EvidenceReplayService::evidenceMap).toList());
        result.put("gaps", bundle.gaps().stream().map(EvidenceReplayService::gapMap).toList());
        result.put("verification", verificationMap(bundle.verification()));
        if (includeChecksum) result.put("bundleChecksum", bundle.bundleChecksum());
        return result;
    }

    /**
     * Stable DTO projection for transport adapters.  The returned map keeps
     * the canonical insertion order used for checksums and is immutable to
     * callers, so HTTP/UI code cannot mutate replay facts.
     */
    public static Map<String, Object> toStableMap(EvidenceBundle bundle) {
        Objects.requireNonNull(bundle, "evidence bundle must not be null");
        return Collections.unmodifiableMap(new LinkedHashMap<>(bundleMap(bundle, true)));
    }

    /** Verifies the checksum over the canonical bundle fields (excluding the checksum itself). */
    public static boolean hasValidChecksum(EvidenceBundle bundle) {
        Objects.requireNonNull(bundle, "evidence bundle must not be null");
        String expected = digest(canonicalJson(bundleMap(bundle, false))
                .getBytes(StandardCharsets.UTF_8));
        return expected.equals(bundle.bundleChecksum());
    }

    private static Map<String, Object> versionMap(VersionEntry value) {
        return map("missionId", value.missionId(), "planVersion", value.planVersion(),
                "organizationVersionId", value.organizationVersionId(), "resourceSpaceId", value.resourceSpaceId(),
                "policySetId", value.policySetId(), "policyVersion", value.policyVersion());
    }

    private static Map<String, Object> timelineMap(TimelineEntry value) {
        return map("eventId", value.eventId(), "schemaVersion", value.schemaVersion(), "type", value.type(),
                "sequence", value.sequence(), "timestamp", value.timestamp().toString(), "traceId", value.traceId(),
                "payloadKind", value.payloadKind(), "payloadFields", value.payloadFields());
    }

    private static Map<String, Object> identityMap(IdentityEntry value) {
        return map("sourceId", value.sourceId(), "agentProfileId", value.agentProfileId(),
                "agentInstanceId", value.agentInstanceId(), "executorId", value.executorId(),
                "assignmentLeaseId", value.assignmentLeaseId(), "delegationId", value.delegationId(),
                "policyDecisionId", value.policyDecisionId(), "approvalId", value.approvalId());
    }

    private static Map<String, Object> routeMap(RouteEntry value) {
        return map("routeDecisionId", value.routeDecisionId(), "nodeId", value.nodeId(),
                "agentProfileId", value.agentProfileId(), "agentInstanceId", value.agentInstanceId(),
                "executorId", value.executorId(), "assignmentLeaseId", value.assignmentLeaseId(),
                "policyLeaseId", value.policyLeaseId(), "policySetId", value.policySetId(),
                "policyVersion", value.policyVersion(), "resourceSpaceId", value.resourceSpaceId(),
                "rulesVersion", value.rulesVersion(), "traceId", value.traceId(), "createdAt", value.createdAt().toString());
    }

    private static Map<String, Object> delegationMap(DelegationEntry value) {
        return map("delegationId", value.delegationId(), "parentDelegationId", value.parentDelegationId(),
                "delegatorAgentInstanceId", value.delegatorAgentInstanceId(), "delegateeAgentInstanceId", value.delegateeAgentInstanceId(),
                "capabilitySet", value.capabilitySet(), "resourceSpaceId", value.resourceSpaceId(),
                "resourceGrants", value.resourceGrants(), "maxActions", value.maxActions(), "usedActions", value.usedActions(),
                "issuedAt", value.issuedAt().toString(), "expiresAt", value.expiresAt().toString(),
                "status", value.status(), "reason", value.reason(), "version", value.version());
    }

    private static Map<String, Object> policyMap(PolicyDecisionEntry value) {
        return map("decisionId", value.decisionId(), "agentInstanceId", value.agentInstanceId(),
                "delegationId", value.delegationId(), "policySetId", value.policySetId(), "policyVersion", value.policyVersion(),
                "ruleId", value.ruleId(), "capability", value.capability(), "resourceSpaceId", value.resourceSpaceId(),
                "actionDigest", value.actionDigest(), "effect", value.effect(), "reason", value.reason(),
                "humanPrincipal", value.humanPrincipal(), "createdAt", value.createdAt().toString(),
                "expiresAt", value.expiresAt().toString(), "decidedAt", instant(value.decidedAt()),
                "identityChain", value.identityChain(), "resourceTarget", value.resourceTarget(),
                "requester", value.requester(), "requiredApproverRole", value.requiredApproverRole());
    }

    private static Map<String, Object> approvalMap(ApprovalEntry value) {
        return map("approvalId", value.approvalId(), "actionId", value.actionId(), "actionDigest", value.actionDigest(),
                "identityChain", value.identityChain(), "organizationId", value.organizationId(), "runId", value.runId(),
                "agentInstanceId", value.agentInstanceId(), "capability", value.capability(), "resourceTarget", value.resourceTarget(),
                "risk", value.risk(), "policySetId", value.policySetId(), "policyVersion", value.policyVersion(),
                "ruleId", value.ruleId(), "requester", value.requester(), "requiredApproverRole", value.requiredApproverRole(),
                "createdAt", value.createdAt().toString(), "expiresAt", value.expiresAt().toString(), "status", value.status(),
                "revokedAt", instant(value.revokedAt()), "revokedBy", value.revokedBy(), "revocationReason", value.revocationReason());
    }

    private static Map<String, Object> actionMap(ActionEntry value) {
        return map("actionId", value.actionId(), "idempotencyKey", value.idempotencyKey(), "actionDigest", value.actionDigest(),
                "organizationId", value.organizationId(), "runId", value.runId(), "nodeRunId", value.nodeRunId(),
                "agentInstanceId", value.agentInstanceId(), "executorId", value.executorId(), "delegationId", value.delegationId(),
                "policyDecisionId", value.policyDecisionId(), "approvalId", value.approvalId(), "tool", value.tool(),
                "capability", value.capability(), "target", value.target(), "state", value.state(), "attempt", value.attempt(),
                "startedAt", value.startedAt().toString(), "finishedAt", instant(value.finishedAt()), "resultRef", value.resultRef(),
                "resultSummary", value.resultSummary(), "error", value.error(), "version", value.version());
    }

    private static Map<String, Object> executionActionMap(ExecutionActionEntry value) {
        return map("actionId", value.actionId(), "routeDecisionId", value.routeDecisionId(), "delegationId", value.delegationId(),
                "policyDecisionId", value.policyDecisionId(), "approvalId", value.approvalId(), "agentInstanceId", value.agentInstanceId(),
                "capability", value.capability(), "operation", value.operation(), "actionDigest", value.actionDigest(),
                "parameterSummary", value.parameterSummary(), "createdAt", value.createdAt().toString());
    }

    private static Map<String, Object> resultMap(ResultEntry value) {
        return map("resultId", value.resultId(), "routeDecisionId", value.routeDecisionId(), "delegationId", value.delegationId(),
                "policyDecisionId", value.policyDecisionId(), "approvalId", value.approvalId(), "actionId", value.actionId(),
                "agentInstanceId", value.agentInstanceId(), "executorId", value.executorId(), "resultStatus", value.resultStatus(),
                "summary", value.summary(), "observedAt", value.observedAt().toString());
    }

    private static Map<String, Object> messageMap(MessageEntry value) {
        return map("schemaVersion", value.schemaVersion(), "messageId", value.messageId(), "organizationId", value.organizationId(),
                "runId", value.runId(), "planVersionId", value.planVersionId(), "fromAgentInstanceId", value.fromAgentInstanceId(),
                "toRole", value.toRole(), "toAgentInstanceId", value.toAgentInstanceId(), "messageType", value.messageType(),
                "causationId", value.causationId(), "correlationId", value.correlationId(), "sequence", value.sequence(),
                "createdAt", value.createdAt().toString(), "payloadType", value.payloadType(), "artifactRefs", value.artifactRefs(),
                "memoryRefs", value.memoryRefs(), "delegationId", value.delegationId(), "deliveryStatus", value.deliveryStatus(),
                "deliveryReason", value.deliveryReason(), "attemptCount", value.attemptCount(), "deliveredAt", instant(value.deliveredAt()));
    }

    private static Map<String, Object> memoryMap(MemoryEntry value) {
        return map("memoryId", value.memoryId(), "version", value.version(), "scope", value.scope(), "ownerId", value.ownerId(),
                "subjectId", value.subjectId(), "sourceRefs", value.sourceRefs(), "contentRef", value.contentRef(),
                "summary", value.summary(), "classification", value.classification(), "createdAt", value.createdAt().toString(),
                "expiresAt", instant(value.expiresAt()), "status", value.status(), "supersedes", value.supersedes(),
                "confidence", value.confidence(), "redacted", value.redacted());
    }

    private static Map<String, Object> artifactMap(ArtifactEntry value) {
        return map("artifactId", value.artifactId(), "organizationId", value.organizationId(), "runId", value.runId(),
                "producerAgentId", value.producerAgentId(), "producerExecutorId", value.producerExecutorId(),
                "resourceSpaceId", value.resourceSpaceId(), "mediaType", value.mediaType(), "schemaVersion", value.schemaVersion(),
                "locationRef", value.locationRef(), "contentDigest", value.contentDigest(), "size", value.size(),
                "createdAt", value.createdAt().toString(), "inputRefs", value.inputRefs(), "retentionPolicy", value.retentionPolicy(),
                "status", value.status(), "verificationCode", value.verificationCode(), "digestVerified", value.digestVerified(),
                "contentStatus", value.contentStatus());
    }

    private static Map<String, Object> evidenceMap(EvidenceEntry value) {
        return map("evidenceId", value.evidenceId(), "artifactId", value.artifactId(), "routeDecisionId", value.routeDecisionId(),
                "delegationId", value.delegationId(), "policyDecisionId", value.policyDecisionId(), "approvalId", value.approvalId(),
                "actionId", value.actionId(), "agentMessageId", value.agentMessageId(), "memoryRefId", value.memoryRefId(),
                "resultId", value.resultId(), "kind", value.kind(), "summary", value.summary(), "createdAt", value.createdAt().toString(),
                "status", value.status(), "gapCode", value.gapCode());
    }

    private static Map<String, Object> gapMap(Gap value) {
        return map("code", value.code(), "subject", value.subject(), "detail", value.detail());
    }

    private static Map<String, Object> verificationMap(Verification value) {
        return map("timelineComplete", value.timelineComplete(), "referencesComplete", value.referencesComplete(),
                "artifactDigestsVerified", value.artifactDigestsVerified(), "readOnly", value.readOnly(),
                "duplicateEventCount", value.duplicateEventCount(), "noGaps", value.noGaps());
    }

    private static Map<String, Object> fileMap(ExportFile value) {
        return map("path", value.path(), "digest", value.digest(), "size", value.size(),
                "referenceOnly", value.referenceOnly(), "artifactId", value.artifactId());
    }

    private static Map<String, Object> referenceMap(ArtifactEntry value) {
        return map("artifactId", value.artifactId(), "contentDigest", value.contentDigest(),
                "mediaType", value.mediaType(), "locationRef", value.locationRef(), "contentStatus", value.contentStatus());
    }

    private static byte[] referenceBytes(ArtifactEntry value) {
        return (JSON.toJson(referenceMap(value)) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String artifactFileStem(String artifactId) {
        return "artifact-" + digest(artifactId.getBytes(StandardCharsets.UTF_8)).substring(7, 31);
    }

    private static String artifactIdForFile(String path, List<ArtifactEntry> artifacts) {
        return artifacts.stream().filter(value -> path.contains(artifactFileStem(value.artifactId())))
                .map(ArtifactEntry::artifactId).findFirst().orElse(null);
    }

    private static List<Gap> deduplicateGaps(List<Gap> source) {
        Map<String, Gap> result = new LinkedHashMap<>();
        source.forEach(value -> result.putIfAbsent(value.code() + "|" + value.subject() + "|" + value.detail(), value));
        return List.copyOf(result.values());
    }

    private static void checkReference(List<Gap> gaps, String code, StableId subject,
                                       StableId reference, Set<String> known) {
        if (reference != null && !known.contains(reference.value())) {
            gaps.add(new Gap(code, subject.value(), "reference " + reference.value() + " is unavailable"));
        }
    }

    private static Set<String> ids(List<String> values) {
        return new LinkedHashSet<>(values);
    }

    private static String canonicalJson(Map<String, Object> value) {
        return JSON.toJson(value);
    }

    private static String digest(byte[] value) {
        try {
            return "sha256:" + java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String safe(String value) {
        return value == null ? null : EvidenceSanitizer.redact(value);
    }

    private static boolean isRunMemory(MemoryRecord value, StableId runId) {
        return value.scope() == com.ouisani.aios.core.controlplane.domain.memory.MemoryScope.RUN
                && runId.equals(value.subjectId());
    }

    private static String id(StableId value) {
        return value == null ? null : value.value();
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static String instant(Instant value) {
        return value == null ? null : value.toString();
    }

    private static List<String> sorted(Set<String> values) {
        return values.stream().sorted().toList();
    }

    private static Map<String, Object> map(Object... values) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put((String) values[index], values[index + 1]);
        }
        return result;
    }

    public record ReplayRequest(StableId organizationId, StableId runId) {
        public ReplayRequest {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
        }
    }

    public enum ReplayOutcome { FOUND, NOT_FOUND, DENIED }

    public record ReplayResult(ReplayOutcome outcome, EvidenceBundle bundle, String reasonCode) {
        private static ReplayResult found(EvidenceBundle value) {
            return new ReplayResult(ReplayOutcome.FOUND, value, null);
        }

        private static ReplayResult notFound() {
            return new ReplayResult(ReplayOutcome.NOT_FOUND, null, "RUN_NOT_FOUND");
        }

        private static ReplayResult denied(String reason) {
            return new ReplayResult(ReplayOutcome.DENIED, null, reason);
        }
    }

    public record ExportRequest(StableId organizationId, StableId runId, String operatorId,
                                String scope, boolean includePrivateMemory, boolean includeContent) {
        public ExportRequest {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            operatorId = requiredSafe(operatorId, "operatorId", 256);
            scope = requiredSafe(scope == null ? "DEFAULT" : scope, "scope", 256);
            // Private memory has no body in the bundle and remains redacted even when a
            // caller requests a wider export.  Keeping the flag records intent without
            // weakening the default privacy boundary.
        }
    }

    public enum ExportOutcome { CREATED, NOT_FOUND, DENIED }

    public record ExportResult(ExportOutcome outcome, String exportId, String manifest,
                               String manifestDigest, List<ExportFile> files,
                               String outputDirectory, String reasonCode) {
        public ExportResult {
            files = List.copyOf(files == null ? List.of() : files);
        }
    }

    public record ExportFile(String path, String digest, long size, boolean referenceOnly,
                             String artifactId) {
        public ExportFile {
            path = requiredSafe(path, "path", 512);
            digest = requiredSafe(digest, "digest", 128);
            if (size < 0) throw new IllegalArgumentException("file size must not be negative");
        }
    }

    public record ExportAudit(String exportId, StableId organizationId, StableId runId,
                              String operatorId, String scope, String manifestDigest,
                              int itemCount, Instant createdAt) {
    }

    public record TimelineInspection(List<TimelineEntry> entries, List<Gap> gaps,
                                     int duplicateEventCount) {
        public TimelineInspection {
            entries = List.copyOf(entries);
            gaps = List.copyOf(gaps);
            if (duplicateEventCount < 0) throw new IllegalArgumentException("duplicate count must not be negative");
        }
    }

    public record EvidenceBundle(String schemaVersion, String organizationId, String runId,
                                 VersionEntry versions, List<TimelineEntry> timeline,
                                 List<IdentityEntry> identityChain, List<RouteEntry> routes,
                                 List<DelegationEntry> delegations,
                                 List<PolicyDecisionEntry> policyDecisions,
                                 List<ApprovalEntry> approvals, List<ActionEntry> actions,
                                 List<ExecutionActionEntry> executionActions, List<ResultEntry> results,
                                 List<MessageEntry> messages, List<MemoryEntry> memoryReferences,
                                 List<ArtifactEntry> artifacts, List<EvidenceEntry> evidence,
                                 List<Gap> gaps, Verification verification, String bundleChecksum) {
        public EvidenceBundle {
            schemaVersion = requiredSafe(schemaVersion, "schemaVersion", 64);
            organizationId = requiredSafe(organizationId, "organizationId", 128);
            runId = requiredSafe(runId, "runId", 128);
            versions = Objects.requireNonNull(versions);
            timeline = List.copyOf(timeline);
            identityChain = List.copyOf(identityChain);
            routes = List.copyOf(routes);
            delegations = List.copyOf(delegations);
            policyDecisions = List.copyOf(policyDecisions);
            approvals = List.copyOf(approvals);
            actions = List.copyOf(actions);
            executionActions = List.copyOf(executionActions);
            results = List.copyOf(results);
            messages = List.copyOf(messages);
            memoryReferences = List.copyOf(memoryReferences);
            artifacts = List.copyOf(artifacts);
            evidence = List.copyOf(evidence);
            gaps = List.copyOf(gaps);
            verification = Objects.requireNonNull(verification);
            bundleChecksum = requiredSafe(bundleChecksum, "bundleChecksum", 128);
        }

        private StableId organizationIdAsStableId() {
            return new StableId(organizationId);
        }
    }

    public record VersionEntry(String missionId, long planVersion, String organizationVersionId,
                               String resourceSpaceId, String policySetId, Long policyVersion) {
    }

    public record TimelineEntry(String eventId, String schemaVersion, String type, long sequence,
                                Instant timestamp, String traceId, String payloadKind,
                                Map<String, String> payloadFields) {
        public TimelineEntry {
            payloadFields = Collections.unmodifiableMap(new LinkedHashMap<>(payloadFields));
        }
    }

    public record IdentityEntry(String sourceId, String agentProfileId, String agentInstanceId,
                                String executorId, String assignmentLeaseId, String delegationId,
                                String policyDecisionId, String approvalId) {
    }

    public record RouteEntry(String routeDecisionId, String nodeId, String agentProfileId,
                             String agentInstanceId, String executorId, String assignmentLeaseId,
                             String policyLeaseId, String policySetId, long policyVersion,
                             String resourceSpaceId, String rulesVersion, String traceId,
                             Instant createdAt) {
    }

    public record DelegationEntry(String delegationId, String parentDelegationId,
                                  String delegatorAgentInstanceId, String delegateeAgentInstanceId,
                                  List<String> capabilitySet, String resourceSpaceId,
                                  List<String> resourceGrants, long maxActions, long usedActions,
                                  Instant issuedAt, Instant expiresAt, String status, String reason,
                                  long version) {
        public DelegationEntry {
            capabilitySet = List.copyOf(capabilitySet);
            resourceGrants = List.copyOf(resourceGrants);
        }
    }

    public record PolicyDecisionEntry(String decisionId, String agentInstanceId,
                                      String delegationId, String policySetId, long policyVersion,
                                      String ruleId, String capability, String resourceSpaceId,
                                      String actionDigest, String effect, String reason,
                                      String humanPrincipal, Instant createdAt, Instant expiresAt,
                                      Instant decidedAt, String identityChain, String resourceTarget,
                                      String requester, String requiredApproverRole) {
    }

    public record ApprovalEntry(String approvalId, String actionId, String actionDigest,
                                String identityChain, String organizationId, String runId,
                                String agentInstanceId, String capability, String resourceTarget,
                                String risk, String policySetId, Long policyVersion, String ruleId,
                                String requester, String requiredApproverRole, Instant createdAt,
                                Instant expiresAt, String status, Instant revokedAt, String revokedBy,
                                String revocationReason) {
    }

    public record ActionEntry(String actionId, String idempotencyKey, String actionDigest,
                              String organizationId, String runId, String nodeRunId,
                              String agentInstanceId, String executorId, String delegationId,
                              String policyDecisionId, String approvalId, String tool,
                              String capability, String target, String state, int attempt,
                              Instant startedAt, Instant finishedAt, String resultRef,
                              String resultSummary, String error, long version) {
    }

    public record ExecutionActionEntry(String actionId, String routeDecisionId,
                                       String delegationId, String policyDecisionId,
                                       String approvalId, String agentInstanceId, String capability,
                                       String operation, String actionDigest, String parameterSummary,
                                       Instant createdAt) {
    }

    public record ResultEntry(String resultId, String routeDecisionId, String delegationId,
                              String policyDecisionId, String approvalId, String actionId,
                              String agentInstanceId, String executorId, String resultStatus,
                              String summary, Instant observedAt) {
    }

    public record MessageEntry(String schemaVersion, String messageId, String organizationId,
                               String runId, String planVersionId, String fromAgentInstanceId,
                               String toRole, String toAgentInstanceId, String messageType,
                               String causationId, String correlationId, long sequence,
                               Instant createdAt, String payloadType, List<String> artifactRefs,
                               List<String> memoryRefs, String delegationId, String deliveryStatus,
                               String deliveryReason, int attemptCount, Instant deliveredAt) {
        public MessageEntry {
            artifactRefs = List.copyOf(artifactRefs);
            memoryRefs = List.copyOf(memoryRefs);
        }
    }

    public record MemoryEntry(String memoryId, long version, String scope, String ownerId,
                              String subjectId, List<String> sourceRefs, String contentRef,
                              String summary, String classification, Instant createdAt,
                              Instant expiresAt, String status, String supersedes, double confidence,
                              boolean redacted) {
        public MemoryEntry {
            sourceRefs = List.copyOf(sourceRefs);
        }
    }

    public record ArtifactEntry(String artifactId, String organizationId, String runId,
                                String producerAgentId, String producerExecutorId,
                                String resourceSpaceId, String mediaType, String schemaVersion,
                                String locationRef, String contentDigest, long size, Instant createdAt,
                                List<String> inputRefs, String retentionPolicy, String status,
                                String verificationCode, boolean digestVerified, String contentStatus) {
        public ArtifactEntry {
            inputRefs = List.copyOf(inputRefs);
        }
    }

    public record EvidenceEntry(String evidenceId, String artifactId, String routeDecisionId,
                                String delegationId, String policyDecisionId, String approvalId,
                                String actionId, String agentMessageId, String memoryRefId,
                                String resultId, String kind, String summary, Instant createdAt,
                                String status, String gapCode) {
    }

    public record Gap(String code, String subject, String detail) {
        public Gap {
            code = requiredSafe(code, "gap code", 128);
            subject = requiredSafe(subject, "gap subject", 256);
            detail = requiredSafe(safe(detail), "gap detail", 512);
        }
    }

    public record Verification(boolean timelineComplete, boolean referencesComplete,
                               boolean artifactDigestsVerified, boolean readOnly,
                               int duplicateEventCount, boolean noGaps) {
    }

    private record RunFacts(StableId organizationId, StableId runId, StableId missionId,
                            long planVersion, StableId organizationVersionId,
                            StableId resourceSpaceId, StableId policySetId, Long policyVersion) {
    }

    private record ReplayBundleBuild(EvidenceBundle bundle, List<ArtifactRecord> artifacts) {
    }

    private static String requiredSafe(String value, String field, int max) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > max) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
