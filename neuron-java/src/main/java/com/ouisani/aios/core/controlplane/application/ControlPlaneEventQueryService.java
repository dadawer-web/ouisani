package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.util.Objects;

/** Read-only application boundary for run-scoped, ordered timeline events. */
public final class ControlPlaneEventQueryService {

    private final RunControlJournal journal;

    public ControlPlaneEventQueryService(SqliteConnectionFactory database) {
        this.journal = new SqliteRunControlJournal(
                Objects.requireNonNull(database, "SQLite database must not be null"));
    }

    public ControlPlaneCursor.Page<EventEnvelope> findRunEvents(StableId organizationId,
                                                                 StableId runId,
                                                                 String cursor,
                                                                 int limit) {
        return ControlPlaneCursor.page(journal.events(
                Objects.requireNonNull(organizationId, "organization id must not be null"),
                Objects.requireNonNull(runId, "run id must not be null")), cursor, limit);
    }
}
