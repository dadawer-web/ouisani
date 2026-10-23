package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Deterministic journal for offline application tests and failure injection. */
public final class InMemoryRunControlJournal implements RunControlJournal {

    private record RunKey(StableId organizationId, StableId runId) {}

    private final Object lock = new Object();
    private final Map<RunKey, List<EventEnvelope>> events = new HashMap<>();
    private final List<EvidenceRecord> evidence = new ArrayList<>();
    private final Set<StableId> eventIds = new HashSet<>();
    private boolean rejectWrites;

    public void rejectWrites(boolean value) {
        synchronized (lock) {
            rejectWrites = value;
        }
    }

    @Override
    public long nextSequence(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId);
        Objects.requireNonNull(runId);
        synchronized (lock) {
            List<EventEnvelope> values = events.get(new RunKey(organizationId, runId));
            return values == null || values.isEmpty() ? 1
                    : values.get(values.size() - 1).sequence() + 1;
        }
    }

    @Override
    public AppendResult append(EventEnvelope event, EvidenceRecord record) {
        Objects.requireNonNull(event);
        Objects.requireNonNull(record);
        synchronized (lock) {
            if (rejectWrites) return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
            if (!event.organizationId().equals(record.organizationId())
                    || !event.runId().equals(record.runId())) {
                return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
            }
            if (!eventIds.add(event.eventId())) {
                return AppendResult.rejectedResult("DUPLICATE_EVENT_ID");
            }
            RunKey key = new RunKey(event.organizationId(), event.runId());
            List<EventEnvelope> values = events.computeIfAbsent(key,
                    ignored -> new ArrayList<>());
            long expected = values.isEmpty() ? 1 : values.get(values.size() - 1).sequence() + 1;
            if (event.sequence() != expected) {
                eventIds.remove(event.eventId());
                return AppendResult.rejectedResult("RUN_SEQUENCE_CONFLICT");
            }
            values.add(event);
            evidence.add(record);
            return AppendResult.acceptedResult();
        }
    }

    @Override
    public AppendResult append(EventEnvelope event, EvidenceRecord record,
                               RunCheckpoint checkpoint) {
        return append(event, record);
    }

    @Override
    public List<EventEnvelope> events(StableId organizationId, StableId runId) {
        synchronized (lock) {
            return List.copyOf(events.getOrDefault(new RunKey(organizationId, runId), List.of()));
        }
    }

    public List<EvidenceRecord> evidence() {
        synchronized (lock) {
            return List.copyOf(evidence);
        }
    }
}
