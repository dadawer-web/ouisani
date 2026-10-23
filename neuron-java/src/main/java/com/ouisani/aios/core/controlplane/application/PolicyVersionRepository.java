package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEffect;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRisk;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRule;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionStatus;
import com.ouisani.aios.core.controlplane.domain.resource.RunPolicyVersionBinding;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite boundary for immutable P2-05 PolicyVersion facts. */
public final class PolicyVersionRepository {

    public PolicyVersionRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    private final SqliteConnectionFactory database;

    public Optional<PolicyVersion> find(PolicySetRef ref) {
        Objects.requireNonNull(ref, "policy version ref must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, ref)));
    }

    public Optional<PolicyVersion> findPublished(StableId organizationId, StableId policySetId) {
        Objects.requireNonNull(organizationId, "policy organization must not be null");
        Objects.requireNonNull(policySetId, "policy set id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT policy_set_id, policy_version
                      FROM policy_versions
                     WHERE organization_id = ? AND policy_set_id = ? AND status = 'PUBLISHED'
                     ORDER BY policy_version DESC LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, policySetId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.ofNullable(find(connection, new PolicySetRef(
                            new StableId(rows.getString(1)), rows.getLong(2)))) : Optional.empty();
                }
            }
        });
    }

    public Optional<PolicyVersion> findDraft(StableId organizationId, StableId policySetId) {
        return findByStatus(organizationId, policySetId, PolicyVersionStatus.DRAFT);
    }

    public List<PolicyVersion> findAll(StableId organizationId, StableId policySetId) {
        Objects.requireNonNull(organizationId, "policy organization must not be null");
        Objects.requireNonNull(policySetId, "policy set id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<PolicyVersion> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT policy_set_id, policy_version FROM policy_versions
                     WHERE organization_id = ? AND policy_set_id = ?
                     ORDER BY policy_version ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, policySetId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        PolicyVersion value = find(connection, new PolicySetRef(
                                new StableId(rows.getString(1)), rows.getLong(2)));
                        if (value != null) result.add(value);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public long latestVersion(StableId organizationId, StableId policySetId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT COALESCE(MAX(policy_version), 0) FROM policy_versions
                     WHERE organization_id = ? AND policy_set_id = ?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, policySetId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    public PolicyVersion insertDraft(PolicyVersion value) {
        requireDraft(value);
        return SqliteTransaction.execute(database, connection -> insertDraft(connection, value));
    }

    /** Inserts a draft on a caller-owned transaction. */
    PolicyVersion insertDraft(Connection connection, PolicyVersion value) throws SQLException {
        requireDraft(value);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO policy_versions(
                    policy_set_id, policy_version, organization_id, status,
                    created_at, created_by, source_policy_set_id, source_policy_version,
                    rules_json, validation_digest, effective_scope, lock_version,
                    published_by, published_at)
                VALUES (?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, '', ?, 0, NULL, NULL)
                """)) {
            bindVersion(statement, value);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw duplicateOrConstraint(failure, "POLICY_VERSION_CREATE_FAILED");
        }
        return findRequired(connection, value.policySet());
    }

    public PolicyVersion updateDraft(PolicyVersion value, long expectedLockVersion) {
        requireDraft(value);
        if (expectedLockVersion < 0) throw new PolicyVersionRepositoryException(
                "POLICY_VERSION_EXPECTED_VERSION_INVALID", "expected policy version is invalid");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE policy_versions
                       SET rules_json = ?, effective_scope = ?, lock_version = lock_version + 1
                     WHERE policy_set_id = ? AND policy_version = ?
                       AND status = 'DRAFT' AND lock_version = ?
                    """)) {
                statement.setString(1, rulesJson(value.rules()));
                statement.setString(2, value.effectiveScope());
                statement.setString(3, value.policySet().policySetId().value());
                statement.setLong(4, value.policySet().version());
                statement.setLong(5, expectedLockVersion);
                if (statement.executeUpdate() != 1) {
                    throw new PolicyVersionRepositoryException("POLICY_VERSION_CONFLICT",
                            "policy draft was changed by another writer");
                }
            } catch (SQLException failure) {
                throw new PolicyVersionRepositoryException("POLICY_VERSION_UPDATE_FAILED",
                        "policy draft update was rejected", failure);
            }
            return findRequired(connection, value.policySet());
        });
    }

    /** Atomically publishes this draft and retires the prior published version. */
    public PolicyVersion publishDraft(PolicySetRef ref, long expectedLockVersion,
                                      String validationDigest) {
        Objects.requireNonNull(ref, "policy version ref must not be null");
        PolicyVersion current = find(ref).orElse(null);
        if (current == null) throw new PolicyVersionRepositoryException("POLICY_VERSION_NOT_FOUND",
                "policy version is not found");
        return publishDraft(ref, expectedLockVersion, validationDigest,
                current.createdBy(), current.createdAt());
    }

    /** Atomically publishes with an explicit operator and publication timestamp. */
    public PolicyVersion publishDraft(PolicySetRef ref, long expectedLockVersion,
                                      String validationDigest, String publishedBy,
                                      Instant publishedAt) {
        Objects.requireNonNull(ref, "policy version ref must not be null");
        Objects.requireNonNull(publishedBy, "policy publishedBy must not be null");
        Objects.requireNonNull(publishedAt, "policy publishedAt must not be null");
        return SqliteTransaction.execute(database, connection -> publishDraft(connection, ref,
                expectedLockVersion, validationDigest, publishedBy, publishedAt));
    }

    /** Publishes a draft on a caller-owned transaction. */
    PolicyVersion publishDraft(Connection connection, PolicySetRef ref,
                               long expectedLockVersion, String validationDigest,
                               String publishedBy, Instant publishedAt) throws SQLException {
        PolicyVersion current = findRequired(connection, ref);
        if (current.status() == PolicyVersionStatus.PUBLISHED) return current;
        if (current.status() != PolicyVersionStatus.DRAFT) {
            throw new PolicyVersionRepositoryException("POLICY_VERSION_NOT_EDITABLE",
                    "only a draft policy can be published");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE policy_versions
                   SET status = 'PUBLISHED', validation_digest = ?, published_by = ?,
                       published_at = ?, lock_version = lock_version + 1
                 WHERE policy_set_id = ? AND policy_version = ?
                   AND status = 'DRAFT' AND lock_version = ?
                """)) {
            statement.setString(1, validationDigest);
            statement.setString(2, publishedBy);
            statement.setLong(3, publishedAt.toEpochMilli());
            statement.setString(4, ref.policySetId().value());
            statement.setLong(5, ref.version());
            statement.setLong(6, expectedLockVersion);
            if (statement.executeUpdate() != 1) {
                throw new PolicyVersionRepositoryException("POLICY_VERSION_CONFLICT",
                        "policy draft was changed by another writer");
            }
        } catch (SQLException failure) {
            throw new PolicyVersionRepositoryException("POLICY_VERSION_PUBLISH_FAILED",
                    "policy publish was rejected", failure);
        }
        try (PreparedStatement retire = connection.prepareStatement("""
                UPDATE policy_versions SET status = 'RETIRED', lock_version = lock_version + 1
                 WHERE organization_id = ? AND policy_set_id = ? AND status = 'PUBLISHED'
                   AND policy_version <> ?
                """)) {
            retire.setString(1, current.organizationId().value());
            retire.setString(2, ref.policySetId().value());
            retire.setLong(3, ref.version());
            retire.executeUpdate();
        } catch (SQLException failure) {
            throw new PolicyVersionRepositoryException("POLICY_VERSION_PUBLISH_FAILED",
                    "previous policy version could not be retired", failure);
        }
        return findRequired(connection, ref);
    }

    /**
     * Imports the legacy policy on a caller-owned transaction.  The caller can
     * append the P1 projection before committing, so a projection failure
     * rolls back the newly-created canonical version as well.
     */
    LegacyImportResult importLegacyPolicy(Connection connection, PolicySet legacy,
                                          String operator, Instant now) throws SQLException {
        Objects.requireNonNull(legacy, "legacy policy must not be null");
        Objects.requireNonNull(operator, "policy import operator must not be null");
        Objects.requireNonNull(now, "policy import timestamp must not be null");
        Optional<PolicyVersion> existing = findPublished(connection, legacy.organizationId(),
                legacy.policySet().policySetId());
        List<PolicyRule> expectedRules = PolicyVersionApplicationService.legacyRulesForImport(legacy);
        if (existing.isPresent()) {
            if (!existing.get().policySet().equals(legacy.policySet())) {
                return LegacyImportResult.rejected("POLICY_VERSION_CONFLICT",
                        "canonical policy version does not match the requested legacy version");
            }
            if (!existing.get().organizationId().equals(legacy.organizationId())
                    || !existing.get().rules().equals(expectedRules)) {
                return LegacyImportResult.rejected("POLICY_IMPORT_CONFLICT",
                        "canonical policy already exists with different contents");
            }
            return LegacyImportResult.idempotent(existing.get());
        }

        long nextVersion = latestVersion(connection, legacy.organizationId(),
                legacy.policySet().policySetId()) + 1;
        if (legacy.policySet().version() != nextVersion) {
            return LegacyImportResult.rejected("POLICY_VERSION_CONFLICT",
                    "legacy policy version is not the next canonical version");
        }
        PolicyVersion draft = new PolicyVersion(legacy.policySet(), legacy.organizationId(),
                PolicyVersionStatus.DRAFT, now, operator, null, expectedRules, "",
                "legacy-policy:" + legacy.policySet().policySetId().value(), 0);
        insertDraft(connection, draft);
        PolicyVersion published = publishDraft(connection, draft.policySet(), 0,
                PolicyVersionApplicationService.validationDigestForImport(draft), operator, now);
        return LegacyImportResult.published(published);
    }

    private Optional<PolicyVersion> findPublished(Connection connection, StableId organizationId,
                                                  StableId policySetId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT policy_set_id, policy_version
                  FROM policy_versions
                 WHERE organization_id = ? AND policy_set_id = ? AND status = 'PUBLISHED'
                 ORDER BY policy_version DESC LIMIT 1
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, policySetId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.ofNullable(find(connection, new PolicySetRef(
                        new StableId(rows.getString(1)), rows.getLong(2)))) : Optional.empty();
            }
        }
    }

    private long latestVersion(Connection connection, StableId organizationId,
                               StableId policySetId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COALESCE(MAX(policy_version), 0) FROM policy_versions
                 WHERE organization_id = ? AND policy_set_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, policySetId.value());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    record LegacyImportResult(boolean accepted, boolean created, PolicyVersion value,
                              String code, String message) {
        static LegacyImportResult published(PolicyVersion value) {
            return new LegacyImportResult(true, true, value, null, null);
        }

        static LegacyImportResult idempotent(PolicyVersion value) {
            return new LegacyImportResult(true, false, value, null, null);
        }

        static LegacyImportResult rejected(String code, String message) {
            return new LegacyImportResult(false, false, null, code, message);
        }
    }

    public PolicyVersionBinding insertBinding(PolicyVersionBinding value) {
        Objects.requireNonNull(value, "policy version binding must not be null");
        return SqliteTransaction.execute(database, connection -> {
            return insertBinding(connection, value);
        });
    }

    /** Inserts a canonical binding on a caller-owned transaction. */
    PolicyVersionBinding insertBinding(Connection connection, PolicyVersionBinding value)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO policy_version_bindings(
                    binding_id, organization_id, policy_set_id, policy_version,
                    subject_scope, resource_scope, created_at, created_by,
                    source_policy_set_id, source_policy_version, validation_digest)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, value.bindingId().value());
            statement.setString(2, value.organizationId().value());
            statement.setString(3, value.policySet().policySetId().value());
            statement.setLong(4, value.policySet().version());
            statement.setString(5, value.subjectScope());
            statement.setString(6, value.resourceScope());
            statement.setLong(7, value.createdAt().toEpochMilli());
            statement.setString(8, value.createdBy());
            nullable(statement, 9, value.sourceVersion() == null ? null
                    : value.sourceVersion().policySetId());
            if (value.sourceVersion() == null) statement.setNull(10, Types.INTEGER);
            else statement.setLong(10, value.sourceVersion().version());
            statement.setString(11, value.validationDigest());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw duplicateOrConstraint(failure, "POLICY_BINDING_CREATE_FAILED");
        }
        return findBindingRequired(connection, value.bindingId());
    }

    PolicyVersionBinding findBindingOnConnection(Connection connection, StableId bindingId)
            throws SQLException {
        return findBinding(connection, bindingId);
    }

    public Optional<PolicyVersionBinding> findBinding(StableId bindingId) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findBinding(connection, bindingId)));
    }

    /**
     * Resolves the immutable binding selected by a Mission/Run policy ref.
     * There is at most one canonical binding for a concrete published policy
     * version in the current Local Alpha model; callers still verify the
     * returned organization and digest before using it.
     */
    public Optional<PolicyVersionBinding> findBinding(StableId organizationId,
                                                      PolicySetRef policySet) {
        List<PolicyVersionBinding> bindings = findBindings(organizationId, policySet);
        return bindings.size() == 1 ? Optional.of(bindings.getFirst()) : Optional.empty();
    }

    public List<PolicyVersionBinding> findBindings(StableId organizationId,
                                                   PolicySetRef policySet) {
        Objects.requireNonNull(organizationId, "policy organization must not be null");
        Objects.requireNonNull(policySet, "policy version must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<PolicyVersionBinding> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT binding_id FROM policy_version_bindings
                     WHERE organization_id = ? AND policy_set_id = ? AND policy_version = ?
                     ORDER BY created_at ASC, binding_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, policySet.policySetId().value());
                statement.setLong(3, policySet.version());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        PolicyVersionBinding binding = findBinding(connection,
                                new StableId(rows.getString(1)));
                        if (binding != null) result.add(binding);
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    /** Binds a Run once; an existing binding is idempotent and cannot be updated. */
    public RunPolicyVersionBinding bindRun(RunPolicyVersionBinding value) {
        Objects.requireNonNull(value, "run policy binding must not be null");
        return SqliteTransaction.execute(database, connection -> {
            String runOrganization;
            try (PreparedStatement run = connection.prepareStatement(
                    "SELECT organization_id FROM control_plane_runs WHERE run_id = ?")) {
                run.setString(1, value.runId().value());
                try (ResultSet rows = run.executeQuery()) {
                    if (!rows.next()) throw new PolicyVersionRepositoryException("RUN_NOT_FOUND",
                            "run is not found");
                    runOrganization = rows.getString(1);
                }
            }
            if (!value.organizationId().value().equals(runOrganization)) {
                throw new PolicyVersionRepositoryException("RUN_ORGANIZATION_MISMATCH",
                        "run belongs to another organization");
            }
            PolicyVersionBinding binding = findBinding(connection, value.bindingId());
            if (binding == null) {
                throw new PolicyVersionRepositoryException("POLICY_BINDING_NOT_FOUND",
                        "policy binding is not found");
            }
            if (!binding.organizationId().equals(value.organizationId())
                    || !binding.policySet().equals(value.policySet())
                    || !binding.validationDigest().equals(value.validationDigest())) {
                throw new PolicyVersionRepositoryException("RUN_POLICY_BINDING_MISMATCH",
                        "run binding does not match its policy binding");
            }
            PolicyVersion policy = find(connection, value.policySet());
            if (policy == null || policy.status() != PolicyVersionStatus.PUBLISHED) {
                throw new PolicyVersionRepositoryException("POLICY_VERSION_NOT_PUBLISHED",
                        "run can only bind a published policy version");
            }
            RunPolicyVersionBinding existing = findRunBinding(connection, value.runId());
            if (existing != null) {
                if (!existing.equals(value)) throw new PolicyVersionRepositoryException(
                        "RUN_POLICY_BINDING_CONFLICT", "run already has another policy version");
                return existing;
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO run_policy_version_bindings(
                        run_id, organization_id, policy_set_id, policy_version, binding_id,
                        bound_at, bound_by, validation_digest)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.runId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.policySet().policySetId().value());
                statement.setLong(4, value.policySet().version());
                statement.setString(5, value.bindingId().value());
                statement.setLong(6, value.boundAt().toEpochMilli());
                statement.setString(7, value.boundBy());
                statement.setString(8, value.validationDigest());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw duplicateOrConstraint(failure, "RUN_POLICY_BINDING_CREATE_FAILED");
            }
            return findRunBindingRequired(connection, value.runId());
        });
    }

    public Optional<RunPolicyVersionBinding> findRunBinding(StableId runId) {
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findRunBinding(connection, runId)));
    }

    private Optional<PolicyVersion> findByStatus(StableId organizationId, StableId policySetId,
                                                 PolicyVersionStatus status) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT policy_set_id, policy_version FROM policy_versions
                     WHERE organization_id = ? AND policy_set_id = ? AND status = ?
                     ORDER BY policy_version DESC LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, policySetId.value());
                statement.setString(3, status.name());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.ofNullable(find(connection, new PolicySetRef(
                            new StableId(rows.getString(1)), rows.getLong(2)))) : Optional.empty();
                }
            }
        });
    }

    private static PolicyVersion find(Connection connection, PolicySetRef ref) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT policy_set_id, policy_version, organization_id, status, created_at,
                       created_by, source_policy_set_id, source_policy_version, rules_json,
                       validation_digest, effective_scope, lock_version, published_by, published_at
                  FROM policy_versions WHERE policy_set_id = ? AND policy_version = ?
                """)) {
            statement.setString(1, ref.policySetId().value());
            statement.setLong(2, ref.version());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String sourceId = rows.getString("source_policy_set_id");
                Object sourceVersion = rows.getObject("source_policy_version");
                return new PolicyVersion(
                        new PolicySetRef(new StableId(rows.getString("policy_set_id")),
                                rows.getLong("policy_version")),
                        new StableId(rows.getString("organization_id")),
                        PolicyVersionStatus.valueOf(rows.getString("status")),
                        Instant.ofEpochMilli(rows.getLong("created_at")),
                        rows.getString("created_by"),
                        sourceId == null || sourceVersion == null ? null : new PolicySetRef(
                                new StableId(sourceId), ((Number) sourceVersion).longValue()),
                        parseRules(rows.getString("rules_json")),
                        rows.getString("validation_digest"), rows.getString("effective_scope"),
                        rows.getLong("lock_version"), nullableText(rows, "published_by"),
                        nullableInstant(rows, "published_at"));
            }
        }
    }

    /** Xerial SQLite returns nullable columns through getString/getLong + wasNull(). */
    private static String nullableText(ResultSet rows, String column) throws SQLException {
        String value = rows.getString(column);
        return rows.wasNull() ? null : value;
    }

    private static Instant nullableInstant(ResultSet rows, String column) throws SQLException {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static PolicyVersion findRequired(Connection connection, PolicySetRef ref)
            throws SQLException {
        PolicyVersion value = find(connection, ref);
        if (value == null) throw new PolicyVersionRepositoryException("POLICY_VERSION_NOT_FOUND",
                "policy version is not found");
        return value;
    }

    private static PolicyVersionBinding findBinding(Connection connection, StableId id)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT binding_id, organization_id, policy_set_id, policy_version,
                       subject_scope, resource_scope, created_at, created_by,
                       source_policy_set_id, source_policy_version, validation_digest
                  FROM policy_version_bindings WHERE binding_id = ?
                """)) {
            statement.setString(1, id.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String sourceId = rows.getString("source_policy_set_id");
                Object sourceVersion = rows.getObject("source_policy_version");
                return new PolicyVersionBinding(new StableId(rows.getString("binding_id")),
                        new StableId(rows.getString("organization_id")), new PolicySetRef(
                        new StableId(rows.getString("policy_set_id")), rows.getLong("policy_version")),
                        rows.getString("subject_scope"), rows.getString("resource_scope"),
                        Instant.ofEpochMilli(rows.getLong("created_at")), rows.getString("created_by"),
                        sourceId == null || sourceVersion == null ? null : new PolicySetRef(
                                new StableId(sourceId), ((Number) sourceVersion).longValue()),
                        rows.getString("validation_digest"));
            }
        }
    }

    private static PolicyVersionBinding findBindingRequired(Connection connection, StableId id)
            throws SQLException {
        PolicyVersionBinding value = findBinding(connection, id);
        if (value == null) throw new PolicyVersionRepositoryException("POLICY_BINDING_NOT_FOUND",
                "policy binding is not found");
        return value;
    }

    private static RunPolicyVersionBinding findRunBinding(Connection connection, StableId runId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run_id, organization_id, policy_set_id, policy_version, binding_id,
                       bound_at, bound_by, validation_digest
                  FROM run_policy_version_bindings WHERE run_id = ?
                """)) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new RunPolicyVersionBinding(new StableId(rows.getString("run_id")),
                        new StableId(rows.getString("organization_id")), new PolicySetRef(
                        new StableId(rows.getString("policy_set_id")), rows.getLong("policy_version")),
                        new StableId(rows.getString("binding_id")),
                        Instant.ofEpochMilli(rows.getLong("bound_at")), rows.getString("bound_by"),
                        rows.getString("validation_digest"));
            }
        }
    }

    private static RunPolicyVersionBinding findRunBindingRequired(Connection connection, StableId id)
            throws SQLException {
        RunPolicyVersionBinding value = findRunBinding(connection, id);
        if (value == null) throw new PolicyVersionRepositoryException("RUN_POLICY_BINDING_NOT_FOUND",
                "run policy binding is not found");
        return value;
    }

    private static void requireDraft(PolicyVersion value) {
        Objects.requireNonNull(value, "policy version must not be null");
        if (value.status() != PolicyVersionStatus.DRAFT) {
            throw new PolicyVersionRepositoryException("POLICY_VERSION_NOT_EDITABLE",
                    "only a draft policy version is editable");
        }
    }

    private static void bindVersion(PreparedStatement statement, PolicyVersion value)
            throws SQLException {
        statement.setString(1, value.policySet().policySetId().value());
        statement.setLong(2, value.policySet().version());
        statement.setString(3, value.organizationId().value());
        statement.setLong(4, value.createdAt().toEpochMilli());
        statement.setString(5, value.createdBy());
        nullable(statement, 6, value.sourceVersion() == null ? null
                : value.sourceVersion().policySetId());
        if (value.sourceVersion() == null) statement.setNull(7, Types.INTEGER);
        else statement.setLong(7, value.sourceVersion().version());
        statement.setString(8, rulesJson(value.rules()));
        statement.setString(9, value.effectiveScope());
    }

    private static String rulesJson(List<PolicyRule> rules) {
        JsonArray array = new JsonArray();
        for (PolicyRule rule : rules) {
            JsonObject object = new JsonObject();
            object.addProperty("ruleId", rule.ruleId().value());
            object.addProperty("subject", rule.subject());
            object.addProperty("capabilityId", rule.capabilityId().value());
            object.addProperty("resourceSelector", rule.resourceSelector());
            object.addProperty("condition", rule.condition());
            object.addProperty("effect", rule.effect().name());
            object.addProperty("risk", rule.risk().name());
            if (rule.approvalRoute() == null) object.add("approvalRoute", JsonNull.INSTANCE);
            else object.addProperty("approvalRoute", rule.approvalRoute());
            object.addProperty("ttlNanos", rule.ttl().toNanos());
            object.addProperty("priority", rule.priority());
            array.add(object);
        }
        return array.toString();
    }

    private static List<PolicyRule> parseRules(String json) {
        JsonArray array = JsonParser.parseString(json).getAsJsonArray();
        List<PolicyRule> result = new ArrayList<>();
        for (JsonElement element : array) {
            JsonObject object = element.getAsJsonObject();
            JsonElement approval = object.get("approvalRoute");
            result.add(new PolicyRule(new StableId(object.get("ruleId").getAsString()),
                    object.get("subject").getAsString(),
                    new StableId(object.get("capabilityId").getAsString()),
                    object.get("resourceSelector").getAsString(),
                    object.get("condition").getAsString(),
                    PolicyEffect.valueOf(object.get("effect").getAsString()),
                    PolicyRisk.valueOf(object.get("risk").getAsString()),
                    approval == null || approval instanceof JsonNull || approval.isJsonNull()
                            ? null : approval.getAsString(),
                    Duration.ofNanos(object.get("ttlNanos").getAsLong()),
                    object.get("priority").getAsInt()));
        }
        return List.copyOf(result);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static PolicyVersionRepositoryException duplicateOrConstraint(SQLException failure,
                                                                          String code) {
        return new PolicyVersionRepositoryException(code, "policy persistence constraint rejected", failure);
    }

    public static final class PolicyVersionRepositoryException extends IllegalStateException {
        private final String code;

        public PolicyVersionRepositoryException(String code, String message) {
            super(message);
            this.code = code;
        }

        public PolicyVersionRepositoryException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
