package com.ouisani.aios.core.persistence.sqlite;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordered migration catalog used by application startup.  Each feature keeps
 * ownership of its own version definition; this catalog only composes them so
 * a restarted process never treats a later, already-applied feature version
 * as an unknown database state.
 */
public final class ControlPlaneMigrations {

    private ControlPlaneMigrations() {
    }

    public static List<SqliteMigration> all() {
        List<SqliteMigration> result = new ArrayList<>(SqliteBaselineMigrations.all());
        result.addAll(ExecutorRegistryMigrations.all());
        result.addAll(OrganizationMigrations.all());
        result.addAll(ResourcePolicyMigrations.all());
        result.addAll(MissionPlanMigrations.all());
        result.addAll(ApprovalMigrations.all());
        result.addAll(ArtifactEvidenceMigrations.all());
        result.addAll(RunControlStatusMigrations.all());
        result.addAll(OrganizationVersionMigrations.all());
        result.addAll(DelegationLeaseMigrations.all());
        result.addAll(AgentMessageMigrations.all());
        result.addAll(PolicyVersionMigrations.all());
        result.addAll(ApprovalCenterMigrations.all());
        result.addAll(AdapterExecutionEvidenceMigrations.all());
        result.addAll(UsageMigrations.all());
        result.addAll(RunControlTerminalMigrations.all());
        result.addAll(UsageCostOptionalMigrations.all());
        result.addAll(LegacyMissionMigrations.all());
        result.addAll(RunRecoveryMigrations.all());
        result.addAll(RunCheckpointMigrations.all());
        result.addAll(RunResumeAuthorizationMigrations.all());
        result.addAll(RunResumeLeaseMigrations.all());
        result.addAll(RunResumeLeaseConsumptionMigrations.all());
        result.addAll(RunResumeResultMigrations.all());
        result.addAll(RunResumeAdapterDispatchMigrations.all());
        result.addAll(RunResumeAdapterResolutionMigrations.all());
        result.addAll(RunResumeLeaseInvalidationMigrations.all());
        result.addAll(A2aRemoteBoundaryMigrations.all());
        result.addAll(CanonicalFileMailboxMigrations.all());
        result.addAll(RuntimeStateMigrations.all());
        result.addAll(RuntimeAgentLeaseMigrations.all());
        result.addAll(ActionLedgerMigrations.all());
        result.addAll(ExecutorHealthMigrations.all());
        result.addAll(IncidentMigrations.all());
        result.addAll(RunContinuationMigrations.all());
        result.addAll(IncidentRuntimeScopeMigrations.all());
        result.addAll(ProviderCircuitMigrations.all());
        result.addAll(MemoryGovernanceMigrations.all());
        result.addAll(EvidenceReplayMigrations.all());
        result.addAll(AdapterOperationLedgerMigrations.all());
        result.addAll(AdapterOperationGovernanceMigrations.all());
        result.addAll(MemoryIndexMigrations.all());
        return List.copyOf(result);
    }
}
