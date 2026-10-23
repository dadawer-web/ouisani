package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneOutboxDispatcherTest {

    private static final StableId EVENT = new StableId("event-outbox-replay");
    private static final StableId OUTBOX = new StableId("outbox-outbox-replay");
    private static final StableId ORG = new StableId("org-outbox-replay");

    @TempDir
    Path tempDir;

    @Test
    void pendingEventIsPublishedAndNotReplayedAfterDurableAck() {
        SqliteConnectionFactory database = database();
        insertPending(database);
        AtomicInteger published = new AtomicInteger();
        ControlPlaneOutboxDispatcher dispatcher = new ControlPlaneOutboxDispatcher(database,
                event -> {
                    published.incrementAndGet();
                    assertEquals(EVENT, event.envelope().eventId());
                    return new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.PUBLISHED, EVENT, "test");
                });

        ControlPlaneOutboxDispatcher.DispatchReport first = dispatcher.dispatchPending(10);
        ControlPlaneOutboxDispatcher.DispatchReport second = dispatcher.dispatchPending(10);

        assertEquals(1, first.attempted());
        assertEquals(1, first.published());
        assertEquals(0, first.failed());
        assertEquals(0, second.attempted());
        assertEquals(1, published.get());
        assertEquals("PUBLISHED", status(database));
        assertEquals(1, attemptCount(database));
    }

    @Test
    void rejectedPublishLeavesFailedRowForARepeatAttempt() {
        SqliteConnectionFactory database = database();
        insertPending(database);
        AtomicInteger calls = new AtomicInteger();
        ControlPlaneOutboxDispatcher dispatcher = new ControlPlaneOutboxDispatcher(database,
                event -> {
                    if (calls.getAndIncrement() == 0) {
                        throw new IllegalStateException("transport unavailable");
                    }
                    return new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.DUPLICATE, EVENT, "already delivered");
                });

        ControlPlaneOutboxDispatcher.DispatchReport failed = dispatcher.dispatchPending(1);
        assertEquals(1, failed.failed());
        assertEquals("FAILED", status(database));
        assertEquals(1, attemptCount(database));

        ControlPlaneOutboxDispatcher.DispatchReport retried = dispatcher.dispatchPending(1);
        assertEquals(1, retried.published());
        assertEquals("PUBLISHED", status(database));
        assertEquals(2, attemptCount(database));
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("outbox.sqlite3")));
        new SqliteRunControlJournal(database);
        return database;
    }

    private static void insertPending(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement timeline = connection.prepareStatement("""
                    INSERT INTO timeline_events(
                        event_id, schema_version, event_type, sequence, event_timestamp,
                        trace_id, organization_id, payload_json, created_at)
                    VALUES (?, '1.0', 'ORGANIZATION_CREATED', 0, ?, ?, ?, ?, ?)
                    """)) {
                timeline.setString(1, EVENT.value());
                timeline.setLong(2, Instant.parse("2026-01-01T00:00:00Z").toEpochMilli());
                timeline.setString(3, "trace-outbox-replay");
                timeline.setString(4, ORG.value());
                timeline.setString(5, "{\"kind\":\"organization.created\",\"fields\":{}}");
                timeline.setLong(6, 1L);
                timeline.executeUpdate();
            }
            try (PreparedStatement outbox = connection.prepareStatement("""
                    INSERT INTO transactional_outbox(
                        outbox_id, event_id, channel, payload_json, created_at)
                    VALUES (?, ?, 'controlplane.organization_created', '{}', ?)
                    """)) {
                outbox.setString(1, OUTBOX.value());
                outbox.setString(2, EVENT.value());
                outbox.setLong(3, 1L);
                outbox.executeUpdate();
            }
            return null;
        });
    }

    private static String status(SqliteConnectionFactory database) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT status FROM transactional_outbox WHERE outbox_id = ?")) {
                statement.setString(1, OUTBOX.value());
                try (ResultSet rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    return rows.getString(1);
                }
            }
        });
    }

    private static long attemptCount(SqliteConnectionFactory database) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT attempt_count FROM transactional_outbox WHERE outbox_id = ?")) {
                statement.setString(1, OUTBOX.value());
                try (ResultSet rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    return rows.getLong(1);
                }
            }
        });
    }
}
