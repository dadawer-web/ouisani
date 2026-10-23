package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.mission.RunStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** SQLite boundary for the new Mission -> PlanVersion -> Run model. */
public final class MissionPlanRepository {

    private static final com.google.gson.Gson JSON = new com.google.gson.Gson();
    private final SqliteConnectionFactory database;

    public MissionPlanRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public VersionedMission insertMission(MissionSpec value, EventEnvelope event, long now) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO mission_specs(
                        mission_id, organization_id, resource_space_id, policy_set_id,
                        policy_version, goal, artifact_contract_json, acceptance_conditions_json,
                        status, latest_plan_version, confirmed_plan_version, version,
                        created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', NULL, NULL, 0, ?, ?)
                    """)) {
                statement.setString(1, value.missionId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.resourceSpaceId().value());
                statement.setString(4, value.policySet().policySetId().value());
                statement.setLong(5, value.policySet().version());
                statement.setString(6, value.goal());
                statement.setString(7, stringsJson(value.artifactContract()));
                statement.setString(8, stringsJson(value.acceptanceConditions()));
                statement.setLong(9, now);
                statement.setLong(10, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("MISSION_CREATE_FAILED", "mission write was rejected");
            }
            persistEvent(connection, event, now);
            return findMissionRequired(connection, value.missionId());
        });
    }

    /** Inserts a new immutable PlanVersion and resets confirmation to DRAFT. */
    public VersionedMission insertPlan(PlanVersion value, EventEnvelope event, long now) {
        return SqliteTransaction.execute(database, connection -> {
            if (findMission(connection, value.missionId()) == null) {
                throw new RepositoryException("MISSION_NOT_FOUND", "mission is not found");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.missionId().value());
                statement.setLong(2, value.version());
                statement.setString(3, value.source().name());
                statement.setString(4, nodesJson(value.nodes()));
                statement.setLong(5, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("PLAN_VERSION_CONFLICT",
                        "plan version already exists or cannot be stored");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE mission_specs
                       SET latest_plan_version = ?, confirmed_plan_version = NULL,
                           status = 'DRAFT', version = version + 1, updated_at = ?
                     WHERE mission_id = ?
                    """)) {
                statement.setLong(1, value.version());
                statement.setLong(2, now);
                statement.setString(3, value.missionId().value());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MISSION_NOT_FOUND", "mission is not found");
                }
            }
            persistEvent(connection, event, now);
            return findMissionRequired(connection, value.missionId());
        });
    }

    public VersionedMission confirmPlan(StableId missionId, long planVersion,
                                        EventEnvelope event, long now) {
        return SqliteTransaction.execute(database, connection -> {
            if (findPlan(connection, missionId, planVersion) == null) {
                throw new RepositoryException("PLAN_VERSION_NOT_FOUND", "plan version is not found");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE mission_specs
                       SET status = 'CONFIRMED', confirmed_plan_version = ?,
                           version = version + 1, updated_at = ?
                     WHERE mission_id = ?
                    """)) {
                statement.setLong(1, planVersion);
                statement.setLong(2, now);
                statement.setString(3, missionId.value());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MISSION_NOT_FOUND", "mission is not found");
                }
            }
            persistEvent(connection, event, now);
            return findMissionRequired(connection, missionId);
        });
    }

    /** Marks the canonical Mission completed without touching its immutable plan. */
    public VersionedMission completeMission(StableId missionId, EventEnvelope event, long now) {
        return SqliteTransaction.execute(database, connection ->
                completeMissionOnConnection(connection, missionId, event, now));
    }

    /** Caller-owned transaction boundary used by canonical Run acceptance. */
    VersionedMission completeMissionOnConnection(Connection connection, StableId missionId,
                                                 EventEnvelope event, long now) throws SQLException {
        VersionedMission current = findMission(connection, missionId);
        if (current == null) throw new RepositoryException("MISSION_NOT_FOUND", "mission is not found");
        if (current.status() == MissionStatus.COMPLETED) return current;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE mission_specs
                   SET status = 'COMPLETED', version = version + 1, updated_at = ?
                 WHERE mission_id = ? AND status <> 'COMPLETED'
                """)) {
            statement.setLong(1, now);
            statement.setString(2, missionId.value());
            if (statement.executeUpdate() != 1) {
                throw new RepositoryException("MISSION_COMPLETION_CONFLICT",
                        "mission completion was not accepted");
            }
        }
        persistEvent(connection, event, now);
        return findMissionRequired(connection, missionId);
    }

    public RunMutation insertRun(MissionSpec mission, PlanVersion plan, StableId runId,
                                 String idempotencyKey, EventEnvelope event, long now) {
        return insertRun(mission, plan, runId, null, idempotencyKey, event, now);
    }

    public RunMutation insertRun(MissionSpec mission, PlanVersion plan, StableId runId,
                                 StableId organizationVersionId, String idempotencyKey,
                                 EventEnvelope event, long now) {
        return SqliteTransaction.execute(database, connection -> {
            RunRecord existing = findRunByKey(connection, mission.organizationId(),
                    mission.missionId(), idempotencyKey);
            if (existing != null) {
                if (existing.planVersion() != plan.version()) {
                    throw new RepositoryException("IDEMPOTENCY_KEY_CONFLICT",
                            "run idempotency key selects another plan version");
                }
                return new RunMutation(existing, false);
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO control_plane_runs(
                        run_id, organization_id, organization_version_id, mission_id,
                        plan_version, idempotency_key,
                        status, submitted_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'SUBMITTED', ?, ?)
                    """)) {
                statement.setString(1, runId.value());
                statement.setString(2, mission.organizationId().value());
                nullable(statement, 3, organizationVersionId);
                statement.setString(4, mission.missionId().value());
                statement.setLong(5, plan.version());
                statement.setString(6, idempotencyKey);
                statement.setLong(7, now);
                statement.setLong(8, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("RUN_CREATE_FAILED", "run write was rejected");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES (?, ?, 'PENDING', ?, ?)
                    """)) {
                for (PlanNode node : plan.nodes()) {
                    statement.setString(1, runId.value());
                    statement.setString(2, node.nodeId().value());
                    statement.setLong(3, now);
                    statement.setLong(4, now);
                    statement.addBatch();
                }
                statement.executeBatch();
            } catch (SQLException failure) {
                throw new RepositoryException("RUN_NODES_CREATE_FAILED",
                        "run node metadata write was rejected");
            }
            try {
                RuntimeStateRepository.createRunStateOnConnection(connection, mission.organizationId(),
                        runId, com.ouisani.aios.core.controlplane.domain.runtime.RunLifecycleState.SUBMITTED,
                        now, 0);
                for (PlanNode node : plan.nodes()) {
                    RuntimeStateRepository.createNodeStateOnConnection(connection,
                            mission.organizationId(), runId, node.nodeId(),
                            com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState.PENDING,
                            now, 0);
                }
            } catch (SQLException failure) {
                throw new RepositoryException("RUNTIME_STATE_CREATE_FAILED",
                        "runtime state metadata write was rejected");
            }
            persistEvent(connection, event, now);
            try {
                RuntimeStateRepository.applyEventOnConnection(connection, event);
            } catch (SQLException failure) {
                throw new RepositoryException("RUNTIME_STATE_EVENT_FAILED",
                        "initial runtime state event was rejected");
            }
            return new RunMutation(findRunRequired(connection, runId), true);
        });
    }

    /** Persists the run-scoped AgentInstance created by the capability router. */
    public AgentInstanceRef insertAgentInstance(StableId nodeId, AgentInstanceRef instance,
                                                String status, long now) {
        Objects.requireNonNull(nodeId, "agent instance node id must not be null");
        Objects.requireNonNull(instance, "agent instance must not be null");
        if (status == null || !List.of("CREATED", "RUNNING", "SUCCEEDED", "FAILED",
                "CANCELLED", "BLOCKED").contains(status)) {
            throw new RepositoryException("AGENT_INSTANCE_STATUS_INVALID",
                    "agent instance status is invalid");
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO agent_instances(
                        agent_instance_id, run_id, node_id, agent_profile_id, executor_id,
                        status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, instance.agentInstanceId().value());
                statement.setString(2, instance.runId().value());
                statement.setString(3, nodeId.value());
                statement.setString(4, instance.agentProfileId().value());
                statement.setString(5, instance.executorId().value());
                statement.setString(6, status);
                statement.setLong(7, now);
                statement.setLong(8, now);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("AGENT_INSTANCE_CREATE_FAILED",
                        "agent instance write was rejected");
            }
            return instance;
        });
    }

    public Optional<VersionedMission> findMission(StableId missionId) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findMission(connection, missionId)));
    }

    static VersionedMission findMissionOnConnection(Connection connection, StableId missionId)
            throws SQLException {
        return findMission(connection, missionId);
    }

    public List<VersionedMission> findMissions(StableId organizationId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<VersionedMission> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT mission_id FROM mission_specs WHERE organization_id = ? "
                            + "ORDER BY mission_id ASC")) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        VersionedMission mission = findMission(connection,
                                new StableId(rows.getString(1)));
                        if (mission != null) result.add(mission);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<PlanVersion> findPlan(StableId missionId, long version) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findPlan(connection, missionId, version)));
    }

    public List<PlanVersion> findPlans(StableId missionId) {
        Objects.requireNonNull(missionId, "mission id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<PlanVersion> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT plan_version FROM plan_versions WHERE mission_id = ? "
                            + "ORDER BY plan_version ASC")) {
                statement.setString(1, missionId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        PlanVersion plan = findPlan(connection, missionId, rows.getLong(1));
                        if (plan != null) result.add(plan);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<RunRecord> findRun(StableId runId) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findRun(connection, runId)));
    }

    static RunRecord findRunOnConnection(Connection connection, StableId runId) throws SQLException {
        return findRun(connection, runId);
    }

    public List<RunRecord> findRuns(StableId missionId) {
        Objects.requireNonNull(missionId, "mission id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT control_plane_runs.run_id, control_plane_runs.organization_id, "
                            + "control_plane_runs.organization_version_id, control_plane_runs.mission_id, "
                            + "control_plane_runs.plan_version, control_plane_runs.idempotency_key, "
                            + "COALESCE(runtime_run_state.status, control_plane_run_status.status, "
                            + "control_plane_runs.status) AS status, "
                            + "control_plane_runs.submitted_at, control_plane_runs.updated_at "
                            + "FROM control_plane_runs "
                            + "LEFT JOIN runtime_run_state_facts runtime_run_state "
                            + "ON runtime_run_state.run_id = control_plane_runs.run_id "
                            + "LEFT JOIN control_plane_run_status USING (run_id) "
                    + "WHERE control_plane_runs.mission_id = ? "
                    + "ORDER BY control_plane_runs.submitted_at ASC, control_plane_runs.run_id ASC")) {
                statement.setString(1, missionId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(run(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Returns the read-model runs for the local control tower. */
    public List<RunRecord> findAllRuns() {
        return findRunsForOrganization(null);
    }

    /** Returns only runs visible inside one organization scope. */
    public List<RunRecord> findRunsForOrganization(StableId organizationId) {
        return SqliteTransaction.execute(database, connection -> {
            List<RunRecord> result = new ArrayList<>();
            String sql = "SELECT control_plane_runs.run_id, control_plane_runs.organization_id, "
                    + "control_plane_runs.organization_version_id, control_plane_runs.mission_id, "
                    + "control_plane_runs.plan_version, "
                    + "idempotency_key, "
                    + "COALESCE(runtime_run_state.status, control_plane_run_status.status, "
                    + "control_plane_runs.status) AS status, "
                    + "control_plane_runs.submitted_at, control_plane_runs.updated_at "
                    + "FROM control_plane_runs "
                    + "LEFT JOIN runtime_run_state_facts runtime_run_state "
                    + "ON runtime_run_state.run_id = control_plane_runs.run_id "
                    + "LEFT JOIN control_plane_run_status USING (run_id) "
                    + (organizationId == null ? "" : "WHERE control_plane_runs.organization_id = ? ")
                    + "ORDER BY control_plane_runs.submitted_at ASC, control_plane_runs.run_id ASC";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (organizationId != null) statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(run(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    private static VersionedMission findMissionRequired(Connection connection, StableId id)
            throws SQLException {
        VersionedMission result = findMission(connection, id);
        if (result == null) throw new RepositoryException("MISSION_NOT_FOUND", "mission is not found");
        return result;
    }

    private static VersionedMission findMission(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT mission_id, organization_id, resource_space_id, policy_set_id,
                       policy_version, goal, artifact_contract_json, acceptance_conditions_json,
                       status, latest_plan_version, confirmed_plan_version, version
                  FROM mission_specs WHERE mission_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                Long latest = nullableLong(rows, "latest_plan_version");
                Long confirmed = nullableLong(rows, "confirmed_plan_version");
                MissionSpec spec = new MissionSpec(new StableId(rows.getString("mission_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("resource_space_id")),
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        rows.getString("goal"), parseStrings(rows.getString("artifact_contract_json")),
                        parseStrings(rows.getString("acceptance_conditions_json")));
                return new VersionedMission(spec,
                        MissionStatus.valueOf(rows.getString("status")), latest, confirmed,
                        rows.getLong("version"));
            }
        }
    }

    private static PlanVersion findPlan(Connection connection, StableId missionId, long version)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT mission_id, plan_version, source, nodes_json
                  FROM plan_versions WHERE mission_id = ? AND plan_version = ?
                """)) {
            statement.setString(1, missionId.value());
            statement.setLong(2, version);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new PlanVersion(new StableId(rows.getString("mission_id")),
                        rows.getLong("plan_version"), PlanSource.valueOf(rows.getString("source")),
                        parseNodes(rows.getString("nodes_json")));
            }
        }
    }

    private static RunRecord findRunRequired(Connection connection, StableId runId)
            throws SQLException {
        RunRecord result = findRun(connection, runId);
        if (result == null) throw new RepositoryException("RUN_NOT_FOUND", "run is not found");
        return result;
    }

    private static RunRecord findRun(Connection connection, StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT control_plane_runs.run_id, control_plane_runs.organization_id,
                       control_plane_runs.organization_version_id, control_plane_runs.mission_id,
                       control_plane_runs.plan_version, control_plane_runs.idempotency_key,
                       COALESCE(runtime_run_state.status, control_plane_run_status.status,
                                control_plane_runs.status) AS status,
                       control_plane_runs.submitted_at, control_plane_runs.updated_at
                  FROM control_plane_runs
                  LEFT JOIN runtime_run_state_facts runtime_run_state
                    ON runtime_run_state.run_id = control_plane_runs.run_id
                  LEFT JOIN control_plane_run_status USING (run_id)
                 WHERE control_plane_runs.run_id = ?
                """)) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return run(rows);
            }
        }
    }

    private static RunRecord findRunByKey(Connection connection, StableId organizationId,
                                          StableId missionId, String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT control_plane_runs.run_id, control_plane_runs.organization_id,
                       control_plane_runs.organization_version_id, control_plane_runs.mission_id,
                       control_plane_runs.plan_version, control_plane_runs.idempotency_key,
                       COALESCE(runtime_run_state.status, control_plane_run_status.status,
                                control_plane_runs.status) AS status,
                       control_plane_runs.submitted_at, control_plane_runs.updated_at
                  FROM control_plane_runs
                  LEFT JOIN runtime_run_state_facts runtime_run_state
                    ON runtime_run_state.run_id = control_plane_runs.run_id
                  LEFT JOIN control_plane_run_status USING (run_id)
                 WHERE control_plane_runs.organization_id = ?
                   AND control_plane_runs.mission_id = ?
                   AND control_plane_runs.idempotency_key = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, missionId.value());
            statement.setString(3, key);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? run(rows) : null;
            }
        }
    }

    private static RunRecord run(ResultSet rows) throws SQLException {
        return new RunRecord(new StableId(rows.getString("run_id")),
                new StableId(rows.getString("organization_id")),
                nullableId(rows.getString("organization_version_id")),
                new StableId(rows.getString("mission_id")), rows.getLong("plan_version"),
                rows.getString("idempotency_key"), RunStatus.valueOf(rows.getString("status")),
                Instant.ofEpochMilli(rows.getLong("submitted_at")),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static void persistEvent(Connection connection, EventEnvelope event, long now)
            throws SQLException {
        Objects.requireNonNull(event, "mission state event must not be null");
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp, trace_id,
                    organization_id, executor_id, agent_profile_id, agent_instance_id,
                    resource_space_id, mission_id, run_id, node_id, policy_set_id,
                    payload_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, event.eventId().value());
            statement.setString(2, event.schemaVersion().toString());
            statement.setString(3, event.type().name());
            statement.setLong(4, event.sequence());
            statement.setLong(5, event.timestamp().toEpochMilli());
            nullable(statement, 6, event.traceId());
            nullable(statement, 7, event.organizationId());
            nullable(statement, 8, event.executorId());
            nullable(statement, 9, event.agentProfileId());
            nullable(statement, 10, event.agentInstanceId());
            nullable(statement, 11, event.resourceSpaceId());
            nullable(statement, 12, event.missionId());
            nullable(statement, 13, event.runId());
            nullable(statement, 14, event.nodeId());
            nullable(statement, 15, event.policySetId());
            statement.setString(16, payloadJson(event));
            statement.setLong(17, now);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("EVENT_PERSIST_FAILED", "control-plane event was not persisted");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json,
                                                 created_at, status)
                VALUES (?, ?, ?, ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "outbox-" + UUID.randomUUID());
            statement.setString(2, event.eventId().value());
            statement.setString(3, "controlplane."
                    + event.type().name().toLowerCase(Locale.ROOT));
            statement.setString(4, payloadJson(event));
            statement.setLong(5, now);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("OUTBOX_PERSIST_FAILED", "control-plane outbox was not persisted");
        }
    }

    private static String payloadJson(EventEnvelope event) {
        JsonObject result = new JsonObject();
        result.addProperty("kind", event.payload().kind());
        result.add("fields", JSON.toJsonTree(event.payload().fields()));
        return JSON.toJson(result);
    }

    private static String nodesJson(List<PlanNode> nodes) {
        JsonArray result = new JsonArray();
        for (PlanNode node : nodes) {
            JsonObject value = new JsonObject();
            value.addProperty("nodeId", node.nodeId().value());
            value.addProperty("kind", node.kind());
            value.addProperty("description", node.description());
            JsonArray dependencies = new JsonArray();
            node.dependencies().forEach(id -> dependencies.add(id.value()));
            value.add("dependencies", dependencies);
            result.add(value);
        }
        return result.toString();
    }

    private static List<PlanNode> parseNodes(String json) {
        List<PlanNode> result = new ArrayList<>();
        for (var element : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject value = element.getAsJsonObject();
            List<StableId> dependencies = new ArrayList<>();
            for (var dependency : value.getAsJsonArray("dependencies")) {
                dependencies.add(new StableId(dependency.getAsString()));
            }
            result.add(new PlanNode(new StableId(value.get("nodeId").getAsString()),
                    value.get("kind").getAsString(), value.get("description").getAsString(),
                    dependencies));
        }
        return List.copyOf(result);
    }

    private static String stringsJson(List<String> values) {
        JsonArray result = new JsonArray();
        values.forEach(result::add);
        return result.toString();
    }

    private static List<String> parseStrings(String json) {
        List<String> result = new ArrayList<>();
        if (json == null || json.isBlank()) return List.of();
        for (var value : JsonParser.parseString(json).getAsJsonArray()) {
            result.add(value.getAsString());
        }
        return List.copyOf(result);
    }

    private static Long nullableLong(ResultSet rows, String column) throws SQLException {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : value;
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    public record VersionedMission(MissionSpec value, MissionStatus status,
                                   Long latestPlanVersion, Long confirmedPlanVersion,
                                   long version) {
        public VersionedMission {
            value = Objects.requireNonNull(value, "mission must not be null");
            status = Objects.requireNonNull(status, "mission status must not be null");
            if (version < 0) throw new IllegalArgumentException("mission version must not be negative");
        }
    }

    public record RunMutation(RunRecord run, boolean created) {
        public RunMutation {
            run = Objects.requireNonNull(run, "run must not be null");
        }
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code, "repository error code must not be null");
        }

        public String code() {
            return code;
        }
    }
}
