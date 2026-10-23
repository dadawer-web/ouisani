package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Synchronous, process-local drain for the durable control-plane outbox.
 *
 * <p>Writers commit timeline and outbox rows before attempting a transport
 * publish.  This dispatcher retries PENDING/FAILED rows after a publisher or
 * process failure and marks only an accepted publish as PUBLISHED.  Consumers
 * must still use eventId idempotency: a crash after transport delivery and
 * before the status update can legitimately cause one redelivery.</p>
 *
 * <p>No thread or scheduler is started here.  The server composition or a
 * later operational worker owns when this explicit drain is called.</p>
 */
public final class ControlPlaneOutboxDispatcher {

    private final SqliteConnectionFactory database;
    private final SqliteRunControlJournal journal;
    private final DomainEventPublisher publisher;
    private final Object drainLock = new Object();

    public ControlPlaneOutboxDispatcher(SqliteConnectionFactory database,
                                        DomainEventPublisher publisher) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = new SqliteRunControlJournal(database);
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
    }

    /** Drains at most {@code limit} oldest pending or failed rows. */
    public DispatchReport dispatchPending(int limit) {
        if (limit <= 0) throw new IllegalArgumentException("outbox drain limit must be positive");
        synchronized (drainLock) {
            List<OutboxEntry> entries = loadEntries(limit);
            int published = 0;
            int failed = 0;
            List<StableId> publishedIds = new ArrayList<>();
            List<StableId> failedIds = new ArrayList<>();
            for (OutboxEntry entry : entries) {
                markAttempt(entry.outboxId());
                Optional<EventEnvelope> event = journal.findEvent(entry.eventId());
                if (event.isEmpty()) {
                    markFailed(entry.outboxId(), "EVENT_NOT_FOUND");
                    failed++;
                    failedIds.add(entry.eventId());
                    continue;
                }
                DomainEventPublisher.PublishResult result;
                try {
                    result = publisher.publish(event.get());
                } catch (RuntimeException failure) {
                    result = new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.REJECTED, entry.eventId(),
                            "publisher_exception");
                }
                if (result != null && result.accepted()) {
                    markPublished(entry.outboxId());
                    published++;
                    publishedIds.add(entry.eventId());
                } else {
                    markFailed(entry.outboxId(), result == null
                            ? "publisher_returned_null" : "publisher_rejected");
                    failed++;
                    failedIds.add(entry.eventId());
                }
            }
            return new DispatchReport(entries.size(), published, failed,
                    List.copyOf(publishedIds), List.copyOf(failedIds));
        }
    }

    private List<OutboxEntry> loadEntries(int limit) {
        return SqliteTransaction.execute(database, connection -> {
            List<OutboxEntry> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT outbox_id, event_id, channel, created_at, attempt_count
                      FROM transactional_outbox
                     WHERE status IN ('PENDING', 'FAILED')
                     ORDER BY created_at ASC, outbox_id ASC
                     LIMIT ?
                    """)) {
                statement.setInt(1, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new OutboxEntry(new StableId(rows.getString("outbox_id")),
                                new StableId(rows.getString("event_id")),
                                rows.getString("channel"),
                                Instant.ofEpochMilli(rows.getLong("created_at")),
                                rows.getInt("attempt_count")));
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    private void markAttempt(StableId outboxId) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE transactional_outbox
                       SET attempt_count = attempt_count + 1
                     WHERE outbox_id = ? AND status IN ('PENDING', 'FAILED')
                    """)) {
                statement.setString(1, outboxId.value());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private void markPublished(StableId outboxId) {
        updateStatus(outboxId, "PUBLISHED", Instant.now().toEpochMilli());
    }

    private void markFailed(StableId outboxId, String reason) {
        // The reason is intentionally not written into payloads: the durable
        // event already contains the structured error, while outbox status is
        // only a transport delivery state.
        updateStatus(outboxId, "FAILED", null);
    }

    private void updateStatus(StableId outboxId, String status, Long publishedAt) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE transactional_outbox
                       SET status = ?, published_at = ?
                     WHERE outbox_id = ?
                    """)) {
                statement.setString(1, status);
                if (publishedAt == null) statement.setNull(2, java.sql.Types.INTEGER);
                else statement.setLong(2, publishedAt);
                statement.setString(3, outboxId.value());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private record OutboxEntry(StableId outboxId, StableId eventId, String channel,
                               Instant createdAt, int attemptCount) {
    }

    public record DispatchReport(int attempted, int published, int failed,
                                 List<StableId> publishedEventIds,
                                 List<StableId> failedEventIds) {
        public DispatchReport {
            if (attempted < 0 || published < 0 || failed < 0
                    || published + failed > attempted) {
                throw new IllegalArgumentException("outbox dispatch counters are invalid");
            }
            publishedEventIds = List.copyOf(Objects.requireNonNull(publishedEventIds));
            failedEventIds = List.copyOf(Objects.requireNonNull(failedEventIds));
        }
    }
}
