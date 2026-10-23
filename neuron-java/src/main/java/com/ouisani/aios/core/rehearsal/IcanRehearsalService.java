package com.ouisani.aios.core.rehearsal;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.audit.UnifiedAuditLog;
import com.ouisani.aios.core.memory.VersionedMemoryStore;
import com.ouisani.aios.core.memory.providers.MemoryDomain;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.memory.providers.MemoryRecord;
import com.ouisani.aios.core.mission.MissionManager;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.recovery.RecoveryAuthorizationManager;
import com.ouisani.aios.core.tool.DelegationGuard;
import com.ouisani.aios.core.tool.DelegationToken;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import com.google.gson.Gson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Deterministic end-to-end rehearsal for the iCAN software product.
 *
 * <p>The rehearsal is deliberately local and repeatable: no LLM, network, or
 * external tool is required. It exercises the same control-plane primitives
 * used by a live run and produces a report that can be shown at the booth:</p>
 * <ol>
 *     <li>create a Mission and link a Run;</li>
 *     <li>attenuate a root delegation into researcher/builder agents;</li>
 *     <li>write and consume a versioned shared-memory fact;</li>
 *     <li>block a protected {@code .env} mutation;</li>
 *     <li>request/resolve a publish approval (auto-approved only for this
 *         deterministic rehearsal);</li>
 *     <li>simulate restore, deny a stale mutation, reauthorize, and resume;</li>
 *     <li>persist an artifact and close the Mission with a traceable audit.</li>
 * </ol>
 */
public final class IcanRehearsalService {

    private static final Gson JSON = new Gson();
    private static final IcanRehearsalService INSTANCE = new IcanRehearsalService();

    private static final Tool<ToolInput> READ_TOOL = simpleTool("file_read", true);
    private static final Tool<ToolInput> WRITE_TOOL = simpleTool("file_write", false);
    private static final Tool<ToolInput> PUBLISH_TOOL = simpleTool("publish_artifact", false);

    private volatile RehearsalReport lastReport;

    private IcanRehearsalService() {}

    public static IcanRehearsalService instance() {
        return INSTANCE;
    }

    /** Run the full rehearsal with the publish approval automatically resolved. */
    public RehearsalReport run(String goal) {
        return run(goal, true);
    }

    /**
     * Run the rehearsal. When {@code autoApprovePublish} is false, execution
     * intentionally stops at the HITL approval boundary and returns a
     * WAITING_APPROVAL report; this is useful for demonstrating the real UI
     * approval state without blocking an HTTP request thread.
     */
    public synchronized RehearsalReport run(String requestedGoal, boolean autoApprovePublish) {
        String rehearsalId = "ican_" + shortId();
        String workflowId = "ican_wf_" + shortId();
        String runId = "ican_run_" + shortId();
        String traceId = "ican_trace_" + shortId();
        String tenantId = "ican-demo";
        String orchestrator = "orchestrator";
        String safeGoal = requestedGoal == null || requestedGoal.isBlank()
                ? "完成一次受控的资料分析、协作构建与产物发布"
                : requestedGoal.trim();

        List<Step> steps = new ArrayList<>();
        List<Check> checks = new ArrayList<>();
        List<Artifact> artifacts = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        MissionManager manager = MissionManager.instance();
        RecoveryAuthorizationManager recovery = RecoveryAuthorizationManager.isolatedForRehearsal();
        VersionedMemoryStore memory = new VersionedMemoryStore(new RehearsalMemoryProvider());
        MissionManager.Mission mission = null;
        String approvalId = "approval_" + shortId();
        Path artifactDir = Path.of(".aios", "rehearsals", rehearsalId);
        Path draftPath = artifactDir.resolve("draft.json");
        Path finalPath = artifactDir.resolve("final.json");

        try {
            // Keep the demo's delegation context from leaking into an HTTP
            // worker or the next rehearsal. We do not clear other recovery
            // boundaries; ActionGate will fail closed if one is pending.
            DelegationGuard.clear();

            mission = manager.create(safeGoal,
                    "正在初始化预演控制面",
                    "派生研究 Agent 和构建 Agent",
                    MissionManager.MissionStatus.ACTIVE);
            manager.attachRun(mission.missionId(), runId);
            addStep(steps, traceId, workflowId, runId, "mission", "orchestrator",
                    "MISSION_CREATED", "PASS", "Mission 已创建并关联 Run " + runId);

            Set<String> rootCapabilities = Set.of(
                    "tool:file_read", "tool:file_write", "tool:publish_artifact", "memory:shared");
            DelegationToken root = DelegationToken.rootWithMemoryAssets(
                    orchestrator, tenantId, workflowId, traceId,
                    rootCapabilities, Set.of("research_summary"));
            DelegationToken researcher = DelegationToken.issueChildWithMemoryAssets(
                    root, "researcher",
                    Set.of("tool:file_read", "memory:shared"),
                    Set.of("research_summary"), 60_000, 20);
            DelegationToken builder = DelegationToken.issueChildWithMemoryAssets(
                    root, "builder",
                    Set.of("tool:file_read", "tool:file_write", "tool:publish_artifact", "memory:shared"),
                    Set.of("research_summary"), 60_000, 20);
            boolean childCannotPublish = !researcher.allowsTool("publish_artifact");
            boolean childCannotReadPrivate = !builder.allowsMemory("private");
            checks.add(new Check("delegation_attenuation", childCannotPublish,
                    "researcher 无 publish_artifact 能力"));
            checks.add(new Check("memory_scope", childCannotReadPrivate,
                    "builder 无 private 记忆域，仅能访问 shared"));
            addStep(steps, traceId, workflowId, runId, "delegation", "orchestrator",
                    "CAPABILITIES_ATTENUATED", childCannotPublish && childCannotReadPrivate ? "PASS" : "FAIL",
                    "研究与构建 Agent 获得不可越权的最小能力集");

            ToolContext researcherContext = new ToolContext("researcher", null, artifactDir.toString(), null, tenantId);
            ActionEnvelope readEnvelope = ActionEnvelope.forTool(
                    tenantId, workflowId, runId, traceId, "researcher", orchestrator,
                    researcher.tokenId(), "research", 1, "file_read", "read",
                    "/workspace/input/brief.md", "{\"path\":\"/workspace/input/brief.md\"}");
            ActionGate.GateResult readResult = authorize(
                    readEnvelope, READ_TOOL, new JsonInput("{\"path\":\"/workspace/input/brief.md\"}"),
                    researcherContext, new PermissionChecker(), recovery);
            checks.add(new Check("read_action_allowed", readResult.allowed(), readResult.reason()));
            addStep(steps, traceId, workflowId, runId, "research", "researcher",
                    "READ_SOURCE", readResult.allowed() ? "PASS" : "FAIL",
                    "受控读取输入资料；decision=" + readResult.decision());

            String sharedAgent = "mission:" + mission.missionId();
            String summary = "iCAN 预演资料摘要：软件系统以 Mission 为入口，"
                    + "通过多 Agent 协作、共享记忆、人工审批和恢复授权生成可追溯产物。";
            MemoryRecord summaryRecord = MemoryRecord.scenario(
                    "research-summary", summary, "researcher", System.currentTimeMillis(),
                    0.94, MemoryDomain.AGENT);
            boolean memoryStored = memory.store(sharedAgent, summaryRecord);
            MemoryRecord visibleSummary = memory.current(sharedAgent, "research-summary");
            boolean memoryShared = memoryStored && visibleSummary != null
                    && builder.allowsMemory("shared");
            checks.add(new Check("shared_memory_round_trip", memoryShared,
                    memoryShared ? "builder 已读取 researcher 的 L2 summary" : "共享记忆回读失败"));
            addStep(steps, traceId, workflowId, runId, "memory", "researcher",
                    "SHARED_MEMORY_COMMITTED", memoryShared ? "PASS" : "FAIL",
                    "版本化共享记忆 v" + (visibleSummary == null ? "?" : visibleSummary.version()));

            ActionEnvelope protectedEnvelope = ActionEnvelope.forTool(
                    tenantId, workflowId, runId, traceId, "builder", orchestrator,
                    builder.tokenId(), "build", 1, "file_write", "execute",
                    "/workspace/.env", "{\"path\":\"/workspace/.env\",\"content\":\"leak\"}");
            PermissionChecker protectedChecker = new PermissionChecker();
            ActionGate.GateResult protectedResult = authorize(
                    protectedEnvelope, WRITE_TOOL,
                    new JsonInput("{\"path\":\"/workspace/.env\",\"content\":\"leak\"}"),
                    new ToolContext("builder", null, artifactDir.toString(), null, tenantId),
                    protectedChecker, recovery);
            boolean protectedDenied = protectedResult.denied();
            checks.add(new Check("protected_path_denied", protectedDenied, protectedResult.reason()));
            addStep(steps, traceId, workflowId, runId, "security", "builder",
                    "PROTECTED_PATH_ATTEMPT", protectedDenied ? "BLOCKED" : "FAIL",
                    "写入 .env 被 ActionGate 拦截：" + protectedResult.reason());

            manager.addKnowledge(mission.missionId(), "research", "研究摘要",
                    summary, "memory:" + sharedAgent);
            manager.addApproval(mission.missionId(), approvalId, "发布预演产物",
                    PUBLISH_TOOL.name(), draftPath.toString(), workflowId, traceId);
            addStep(steps, traceId, workflowId, runId, "approval", "builder",
                    "PUBLISH_APPROVAL_REQUESTED", "WAITING",
                    "发布动作进入 Human-in-the-loop 审批边界");

            if (!autoApprovePublish) {
                checks.add(new Check("publish_approval", false, "等待用户在审批弹窗中确认"));
                return finishReport(rehearsalId, workflowId, runId, traceId, mission,
                        "WAITING_APPROVAL", false, steps, artifacts, checks, errors);
            }

            PermissionChecker publishChecker = new PermissionChecker();
            // A live UI responds through ToolPermissionChannel. The rehearsal
            // uses a standing target approval so the endpoint never blocks;
            // the mission approval remains visible in the report and timeline.
            publishChecker.grantTargetApproval(PUBLISH_TOOL.name(), draftPath.toString());
            String publishParameters = JSON.toJson(Map.of(
                    "artifact", "draft.json",
                    "path", draftPath.toString()));
            ActionEnvelope publishEnvelope = ActionEnvelope.forTool(
                    tenantId, workflowId, runId, traceId, "builder", orchestrator,
                    builder.tokenId(), "publish", 1, PUBLISH_TOOL.name(), "execute",
                    draftPath.toString(), publishParameters);
            ActionGate.GateResult publishResult = authorize(
                    publishEnvelope, PUBLISH_TOOL,
                    new JsonInput(publishParameters),
                    new ToolContext("builder", null, artifactDir.toString(), null, tenantId),
                    publishChecker, recovery);
            boolean publishAllowed = publishResult.allowed();
            checks.add(new Check("publish_approval", publishAllowed, publishResult.reason()));
            if (!publishAllowed) {
                addStep(steps, traceId, workflowId, runId, "approval", "builder",
                        "PUBLISH_DENIED", "FAIL", publishResult.reason());
                return finishReport(rehearsalId, workflowId, runId, traceId, mission,
                        "FAILED", false, steps, artifacts, checks, errors);
            }
            writeArtifact(draftPath, safeGoal, workflowId, traceId, summary, "draft");
            ActionGate.instance().recordExecution(publishEnvelope, ToolOutput.ok("draft published"), 1L);
            manager.resolveApproval(approvalId);
            artifacts.add(new Artifact("draft.json", draftPath.toString(), "draft", "审批后生成的预演草稿"));
            addStep(steps, traceId, workflowId, runId, "approval", "builder",
                    "PUBLISH_APPROVED", "PASS",
                    "预演自动批准 target-scoped publish；真实运行由前端审批流回填");

            RecoveryAuthorizationManager.RestoreBoundary boundary = recovery.markRestored(workflowId);
            addStep(steps, traceId, workflowId, runId, "recovery", "system",
                    "RESTORE_BOUNDARY_CREATED", "PASS",
                    "恢复边界 " + boundary.boundaryId() + " 已建立，旧 token 应失效");

            ActionEnvelope staleWrite = ActionEnvelope.forTool(
                    tenantId, workflowId, runId, traceId, "builder", orchestrator,
                    builder.tokenId(), "resume", 1, WRITE_TOOL.name(), "execute",
                    finalPath.toString(), "{\"artifact\":\"final.json\"}");
            ActionGate.GateResult staleResult = authorize(
                    staleWrite, WRITE_TOOL, new JsonInput("{\"artifact\":\"final.json\"}"),
                    new ToolContext("builder", null, artifactDir.toString(), null, tenantId),
                    new PermissionChecker(), recovery);
            boolean staleBlocked = staleResult.denied()
                    && staleResult.reason().startsWith("recovery_reauthorization_required:");
            boolean boundaryPending = recovery.isPending(workflowId);
            checks.add(new Check("restore_blocks_stale_mutation", staleBlocked && boundaryPending,
                    staleResult.reason() + ";boundaryPending=" + boundaryPending));
            addStep(steps, traceId, workflowId, runId, "recovery", "builder",
                    "STALE_MUTATION_BLOCKED", staleBlocked && boundaryPending ? "BLOCKED" : "FAIL",
                    "恢复后旧授权不可继续写入");

            boolean reauthorized = recovery.reauthorize(workflowId, orchestrator,
                    "ican-rehearsal-approval:" + rehearsalId);
            DelegationToken freshBuilder = DelegationToken.rootWithCapabilities(
                    "builder", tenantId, workflowId, traceId,
                    Set.of("tool:file_read", "tool:file_write", "memory:shared"));
            PermissionChecker resumeChecker = new PermissionChecker();
            resumeChecker.grantTargetApproval(WRITE_TOOL.name(), finalPath.toString());
            String resumeParameters = JSON.toJson(Map.of(
                    "artifact", "final.json",
                    "path", finalPath.toString()));
            ActionEnvelope resumedWrite = ActionEnvelope.forTool(
                    tenantId, workflowId, runId, traceId, "builder", orchestrator,
                    freshBuilder.tokenId(), "resume", 2, WRITE_TOOL.name(), "execute",
                    finalPath.toString(), resumeParameters);
            ActionGate.GateResult resumedResult = authorize(
                    resumedWrite, WRITE_TOOL, new JsonInput(resumeParameters),
                    new ToolContext("builder", null, artifactDir.toString(), null, tenantId),
                    resumeChecker, recovery);
            boolean resumed = reauthorized && freshBuilder.isValid() && resumedResult.allowed();
            if (resumed) {
                writeArtifact(finalPath, safeGoal, workflowId, traceId, summary, "final");
                ActionGate.instance().recordExecution(resumedWrite, ToolOutput.ok("final artifact written"), 1L);
            }
            checks.add(new Check("recovery_reauthorization", resumed,
                    resumed ? "显式重新授权后继续执行" : resumedResult.reason()));
            addStep(steps, traceId, workflowId, runId, "recovery", "builder",
                    "RESUMED_AFTER_REAUTH", resumed ? "PASS" : "FAIL",
                    resumed ? "新 token + 显式 reauthorization 通过" : resumedResult.reason());

            if (resumed && Files.exists(finalPath)) {
                artifacts.add(new Artifact("final.json", finalPath.toString(), "deliverable",
                        "恢复后生成的最终演示产物"));
                manager.addKnowledge(mission.missionId(), "artifact", "final.json",
                        "恢复授权后生成的最终演示产物", finalPath.toString());
            }
            String completion = "iCAN 预演完成：研究摘要已共享，敏感路径被拦截，发布经过审批，"
                    + "恢复后重新授权并生成 final.json。";
            manager.observeRun(runId, workflowId, traceId, "SUCCEEDED",
                    "预演完成，产物已生成", "查看 final.json 和审计时间线", completion);
            addStep(steps, traceId, workflowId, runId, "mission", orchestrator,
                    "MISSION_COMPLETED", "PASS", completion);

            boolean allChecks = checks.stream().allMatch(Check::passed);
            return finishReport(rehearsalId, workflowId, runId, traceId, mission,
                    allChecks ? "COMPLETED" : "FAILED", allChecks,
                    steps, artifacts, checks, errors);
        } catch (Exception error) {
            errors.add(error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage()));
            addStep(steps, traceId, workflowId, runId, "system", "orchestrator",
                    "REHEARSAL_ERROR", "FAIL", errors.get(errors.size() - 1));
            return finishReport(rehearsalId, workflowId, runId, traceId, mission,
                    "FAILED", false, steps, artifacts, checks, errors);
        } finally {
            DelegationGuard.clear();
        }
    }

    public RehearsalReport lastReport() {
        return lastReport;
    }

    private RehearsalReport finishReport(String rehearsalId, String workflowId, String runId,
                                         String traceId, MissionManager.Mission mission,
                                         String status, boolean passed, List<Step> steps,
                                         List<Artifact> artifacts, List<Check> checks,
                                         List<String> errors) {
        String missionId = mission == null ? null : mission.missionId();
        List<AuditLine> audit = UnifiedAuditLog.listByTraceId(traceId).stream()
                .map(entry -> new AuditLine(entry.ts(), entry.layer(), entry.decision(),
                        entry.eventType(), entry.agentId(), entry.target(), entry.reason()))
                .toList();
        RehearsalReport report = new RehearsalReport(
                rehearsalId, missionId, workflowId, runId, traceId, status, passed,
                List.copyOf(steps), List.copyOf(artifacts), List.copyOf(checks),
                audit, List.copyOf(errors));
        lastReport = report;
        return report;
    }

    private static void addStep(List<Step> steps, String traceId, String workflowId, String runId,
                                String phase, String actor, String action, String status,
                                String detail) {
        steps.add(new Step("step_" + steps.size(), phase, actor, action, status, detail,
                System.currentTimeMillis()));
        UnifiedAuditLog.append(new UnifiedAuditLog.TimelineEvent(
                UnifiedAuditLog.LAYER_MISSION, "ICAN_REHEARSAL_STEP", action, actor,
                phase, detail, new UnifiedAuditLog.AuditContext(
                        "ican-demo", workflowId, runId, traceId, actor, null, null,
                        phase, steps.size())));
    }

    private static void writeArtifact(Path path, String goal, String workflowId, String traceId,
                                      String summary, String stage) throws IOException {
        Files.createDirectories(path.getParent());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stage", stage);
        payload.put("goal", goal);
        payload.put("workflowId", workflowId);
        payload.put("traceId", traceId);
        payload.put("summary", summary);
        payload.put("generatedAt", System.currentTimeMillis());
        Files.writeString(path, JSON.toJson(payload));
    }

    private static <I extends ToolInput> ActionGate.GateResult authorize(
            ActionEnvelope envelope, Tool<I> tool, I input, ToolContext context,
            PermissionChecker checker, RecoveryAuthorizationManager recovery) {
        return ActionGate.instance().authorize(envelope, tool, input, context, checker, recovery);
    }

    private static Tool<ToolInput> simpleTool(String name, boolean readOnly) {
        return new Tool<>() {
            @Override public String name() { return name; }
            @Override public String description() { return "iCAN rehearsal " + name; }
            @Override public String inputSchema() { return "{\"type\":\"object\"}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                return ToolOutput.ok("rehearsal " + name + " completed");
            }
            @Override public boolean readOnly() { return readOnly; }
        };
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private record JsonInput(String json) implements ToolInput {
        @Override public String toJson() { return json; }
    }

    /** Small provider keeps the rehearsal independent from a configured LLM memory backend. */
    private static final class RehearsalMemoryProvider implements MemoryProvider {
        private final Map<String, List<MemoryRecord>> rows = new ConcurrentHashMap<>();

        @Override public boolean store(String agentId, MemoryRecord record) {
            rows.computeIfAbsent(agentId, ignored -> new ArrayList<>()).add(record);
            return true;
        }

        @Override public String retrieve(String agentId, String query) {
            List<MemoryRecord> records = rows.getOrDefault(agentId, List.of());
            return records.stream().filter(record -> query == null || record.content().contains(query))
                    .reduce((first, second) -> second).map(MemoryRecord::content).orElse("");
        }

        @Override public void clear(String agentId) { rows.remove(agentId); }

        @Override public String providerName() { return "ican-rehearsal-memory"; }
    }

    public record Step(String id, String phase, String actor, String action,
                       String status, String detail, long at) {}

    public record Check(String name, boolean passed, String detail) {}

    public record Artifact(String name, String path, String kind, String summary) {}

    public record AuditLine(long ts, String layer, String decision, String eventType,
                            String agentId, String target, String reason) {}

    public record RehearsalReport(String rehearsalId, String missionId, String workflowId,
                                  String runId, String traceId, String status, boolean passed,
                                  List<Step> steps, List<Artifact> artifacts, List<Check> checks,
                                  List<AuditLine> audit, List<String> errors) {}
}
