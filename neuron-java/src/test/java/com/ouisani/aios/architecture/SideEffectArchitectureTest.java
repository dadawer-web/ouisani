package com.ouisani.aios.architecture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-04 architectural fence for direct side-effect leaves.
 *
 * <p>This is deliberately a source-level inventory, not a claim that the
 * existing points are already governed. Existing points are recorded by an
 * exact source-class/method count and each one has a migration item in
 * {@code docs/architecture/SIDE_EFFECT_PATHS.md}. A new point, or a removed
 * point that was not explicitly migrated, fails this test.</p>
 *
 * <p>The scanner only walks {@code src/main/java}; it never scans target,
 * vendor, generated output, or runtime data. Comments and string literals are
 * blanked before matching so documentation examples do not become findings.</p>
 */
class SideEffectArchitectureTest {

    private enum Kind {
        TOOL_OR_GATE_CALL,
        PROCESS_START,
        FILE_MUTATION,
        NETWORK_WRITE,
        SYSCALL_DISPATCH,
        MCP_TOOL_CALL
    }

    private record Finding(Kind kind, String source, String method, int line, String text) {
        String key() {
            return source + "#" + method;
        }
    }

    private record MethodRange(String name, int start, int end) {}

    private static final Pattern[] METHOD_PATTERNS = {
            Pattern.compile("(?m)^\\s*(?:(?:public|private|protected|static|final|synchronized|abstract|native|default|strictfp)\\s+)*(?:[\\w$\\[\\]<>?,.]+\\s+)+([A-Za-z_$][\\w$]*)\\s*\\([^\\n;{}()]*\\)\\s*(?:throws[^\\n{}]+)?\\s*\\{"),
            Pattern.compile("(?m)^\\s*([A-Za-z_$][\\w$]*)\\s*\\([^\\n;{}()]*\\)\\s*\\{")
    };

    private static final Set<String> CONTROL_BLOCK_NAMES = Set.of(
            "if", "for", "while", "switch", "catch", "synchronized", "do", "try", "else");

    private static final Map<Kind, Map<String, Integer>> KNOWN_DIRECT_POINTS = knownDirectPoints();

    /**
     * The allowlist is intentionally explicit. It is populated from the
     * current source inventory after the first read-only scan; do not replace
     * it with a package wildcard or a total-only assertion.
     */
    private static Map<Kind, Map<String, Integer>> knownDirectPoints() {
        EnumMap<Kind, Map<String, Integer>> points = new EnumMap<>(Kind.class);
        points.put(Kind.TOOL_OR_GATE_CALL, Map.ofEntries(
                Map.entry("com/ouisani/aios/operator/tools/GatewayControlTool.java#handleConfigSchemaLookup", 1),
                Map.entry("com/ouisani/aios/core/action/GovernedToolExecutor.java#invokeFixedTool", 1),
                Map.entry("com/ouisani/aios/core/mcp/GovernedMcpGateway.java#execute", 1),
                Map.entry("com/ouisani/aios/core/tool/DeterministicExtractTool.java#executeExtractionCode", 4),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handlePending", 1),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleStatus", 1),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleReject", 1),
                Map.entry("com/ouisani/aios/operator/tools/GatewayControlTool.java#handleConfigGet", 1),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleApprove", 1),
                Map.entry("com/ouisani/aios/operator/tools/GatewayControlTool.java#handleConfigApply", 1),
                Map.entry("com/ouisani/aios/operator/tools/MessageTool.java#handleReact", 1),
                Map.entry("com/ouisani/aios/core/tool/StructuredExtractTool.java#call", 1),
                Map.entry("com/ouisani/aios/core/tool/WebScrapeTool.java#call", 1),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleDescribe", 1),
                Map.entry("com/ouisani/aios/core/tool/HtmlToMarkdownTool.java#tryBeautifulSoup", 1),
                Map.entry("com/ouisani/aios/core/tool/ToolForgeService.java#validateSyntax", 1),
                Map.entry("com/ouisani/aios/operator/tools/GatewayControlTool.java#handleConfigPatch", 1),
                Map.entry("com/ouisani/aios/operator/tools/MessageTool.java#handleRead", 1),
                Map.entry("com/ouisani/aios/operator/tools/MessageTool.java#handleSend", 1),
                Map.entry("com/ouisani/aios/operator/tools/TeamTool.java#handleSendMessage", 1),
                Map.entry("com/ouisani/aios/core/ipc/TraceContext.java#withTrace", 1),
                Map.entry("com/ouisani/aios/core/tool/WebScrapeTool.java#scrape", 2),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleNotify", 1),
                Map.entry("com/ouisani/aios/core/tool/DynamicForgedTool.java#call", 1),
                Map.entry("com/ouisani/aios/operator/gateway/GatewayToolBridge.java#call", 1),
                Map.entry("com/ouisani/aios/core/tool/DeterministicExtractTool.java#call", 3),
                Map.entry("com/ouisani/aios/operator/gateway/GatewayToolBridge.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/operator/tools/NodesTool.java#handleInvoke", 1),
                Map.entry("com/ouisani/aios/core/tool/HtmlToMarkdownTool.java#tryHtml2Text", 1),
                Map.entry("com/ouisani/aios/core/controlplane/adapter/PreviewToV1Adapter.java#<class-initializer>", 1)
        ));
        points.put(Kind.PROCESS_START, Map.ofEntries(
                Map.entry("com/ouisani/aios/operator/tools/DesktopGuiTool.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/tool/SecurityScanTool.java#startDockerScanProcess", 1),
                Map.entry("com/ouisani/aios/core/sandbox/CompilerBridge.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/vfs/DesktopNotifyNode.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/remote/DefaultCommandRunner.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/context/NativeGitObservation.java#run", 1),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/GovernedExternalAgentTool.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/sandbox/DockerSandboxProvider.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/mcp/McpStdioTransport.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/sandbox/LocalBackend.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/ast/AstGrepRunner.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/core/lsp/LspManager.java#startNativeProcess", 1),
                Map.entry("com/ouisani/aios/operator/secrets/SecretExecTool.java#startNativeProcess", 1)
        ));
        points.put(Kind.FILE_MUTATION, Map.ofEntries(
                Map.entry("com/ouisani/aios/core/memory/SwapManager.java#swapOut", 1),
                Map.entry("com/ouisani/aios/core/plan/VersionedPlanPersistence.java#save", 2),
                Map.entry("com/ouisani/aios/core/memory/SwapManager.java#SwapManager", 1),
                Map.entry("com/ouisani/aios/core/skill/RunRecordStore.java#writeAtomic", 2),
                Map.entry("com/ouisani/aios/core/mission/MissionManager.java#persistLocked", 4),
                Map.entry("com/ouisani/aios/core/state/BoulderStateManager.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/team/FileMailboxBackend.java#ackCanonicalEnvelope", 1),
                Map.entry("com/ouisani/aios/core/sandbox/CompilerBridge.java#compileC", 3),
                Map.entry("com/ouisani/aios/core/browser/BrowserWorkspaceManager.java#save", 2),
                Map.entry("com/ouisani/aios/core/provenance/RecoveryProvenanceRecorder.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/core/dream/AutoDreamService.java#acquireLock", 1),
                Map.entry("com/ouisani/aios/core/wiki/WikiCompiler.java#clearConfirmationMetadataForTest", 1),
                Map.entry("com/ouisani/aios/user/bin/AiosApt.java#install", 2),
                Map.entry("com/ouisani/aios/core/sandbox/CompilerBridge.java#ensureDirectories", 2),
                Map.entry("com/ouisani/aios/user/bin/AiosAppManager.java#onStart", 7),
                Map.entry("com/ouisani/aios/core/skill/SkillCatalogManager.java#install", 2),
                Map.entry("com/ouisani/aios/core/continuation/ContinuationManager.java#persist", 3),
                Map.entry("com/ouisani/aios/core/config/AiosPaths.java#workspaceForWorkflow", 2),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java#executeWorkflow", 2),
                Map.entry("com/ouisani/aios/core/team/FileMailboxBackend.java#enable", 1),
                Map.entry("com/ouisani/aios/core/skill/RunRecordStore.java#appendJsonl", 1),
                Map.entry("com/ouisani/aios/core/overnight/LearnedSkillDistiller.java#distill", 2),
                Map.entry("com/ouisani/aios/core/dream/AutoDreamService.java#releaseLock", 1),
                Map.entry("com/ouisani/aios/core/team/FileMailboxBackend.java#writeCanonicalEnvelope", 5),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/OmniMotherAgent.java#resolveContainerFactoryDir", 2),
                Map.entry("com/ouisani/aios/vfs/HostSourceNode.java#writeAfterGovernance", 2),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/core/dream/LearnRuleWriter.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/user/bin/AiosAppManager.java#mountSkillsRegistry", 2),
                Map.entry("com/ouisani/aios/core/offload/SessionOffloadStore.java#offloadContext", 1),
                Map.entry("com/ouisani/aios/core/sandbox/DockerSandboxProvider.java#seccompProfilePath", 1),
                Map.entry("com/ouisani/aios/user/bin/AiosAppManager.java#installAndRun", 4),
                Map.entry("com/ouisani/aios/core/vfs/VfsJournal.java#truncate", 1),
                Map.entry("com/ouisani/aios/core/snapshot/SnapshotManager.java#deleteSnapshot", 1),
                Map.entry("com/ouisani/aios/core/offload/SessionOffloadStore.java#offloadToolResult", 2),
                Map.entry("com/ouisani/aios/core/rehearsal/IcanRehearsalService.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/user/cli/AiosShell.java#main", 1),
                Map.entry("com/ouisani/aios/core/memory/providers/SqliteMemoryProvider.java#SqliteMemoryProvider", 1),
                Map.entry("com/ouisani/aios/core/observability/UpstreamMetaHook.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/core/audit/UnifiedAuditLog.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java#executeDag", 2),
                Map.entry("com/ouisani/aios/core/sandbox/CompilerBridge.java#compileRust", 3),
                Map.entry("com/ouisani/aios/operator/session/SessionManager.java#writeJsonlEntries", 2),
                Map.entry("com/ouisani/aios/core/security/PermissionFileStore.java#writeJsonList", 2),
                Map.entry("com/ouisani/aios/user/bin/AiosAppManager.java#flushVfsToPhysicalWorkspace", 1),
                Map.entry("com/ouisani/aios/core/review/DiffTimelineManager.java#save", 2),
                Map.entry("com/ouisani/aios/core/skill/SkillArtifactLoader.java#persistToDisk", 2),
                Map.entry("com/ouisani/aios/core/review/ReviewLedger.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/core/importance/ImportanceStore.java#append", 2),
                Map.entry("com/ouisani/aios/core/snapshot/EnvironmentSnapshotManager.java#EnvironmentSnapshotManager", 1),
                Map.entry("com/ouisani/aios/core/state/BoulderStateManager.java#deleteCheckpoint", 1),
                Map.entry("com/ouisani/aios/core/sandbox/DockerSandboxProvider.java#executeCodeInternal", 2),
                Map.entry("com/ouisani/aios/core/sandbox/LocalBackend.java#writeFileAfterGovernance", 2),
                Map.entry("com/ouisani/aios/core/persistence/sqlite/SqliteConnectionFactory.java#createParentDirectory", 1),
                Map.entry("com/ouisani/aios/core/trace/TraceManager.java#appendToTape", 1),
                Map.entry("com/ouisani/aios/core/skill/RunRecordStore.java#record", 1),
                Map.entry("com/ouisani/aios/core/dream/AutoDreamService.java#writeMemoryFile", 2),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/GovernedExternalAgentTool.java#writePromptFile", 2),
                Map.entry("com/ouisani/aios/core/trace/builtin/JsonFileTracingExporter.java#JsonFileTracingExporter", 1),
                Map.entry("com/ouisani/aios/core/remote/SlurmExecutor.java#runSbatchGoverned", 2),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/WorkflowHealer.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/operator/session/SessionManager.java#appendJsonlEntry", 1),
                Map.entry("com/ouisani/aios/core/skill/SkillCatalogManager.java#deleteTree", 1),
                Map.entry("com/ouisani/aios/core/permission/PermissionDenialLedger.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/core/trace/builtin/JsonFileTracingExporter.java#export", 1),
                Map.entry("com/ouisani/aios/core/wiki/WikiCompiler.java#persist", 2),
                Map.entry("com/ouisani/aios/user/tools/RoleSubsetOptimizer.java#main", 2),
                Map.entry("com/ouisani/aios/core/snapshot/SnapshotManager.java#persistSnapshot", 2),
                Map.entry("com/ouisani/aios/core/provenance/ProvenanceHook.java#appendRecord", 1),
                Map.entry("com/ouisani/aios/core/snapshot/EnvironmentSnapshotManager.java#persist", 1),
                Map.entry("com/ouisani/aios/core/review/DiffTimelineManager.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/user/bin/AiosApt.java#remove", 1),
                Map.entry("com/ouisani/aios/core/state/BoulderStateManager.java#cleanWorkflowCheckpoints", 1),
                Map.entry("com/ouisani/aios/core/skill/RunRecordStore.java#setBaseDir", 1),
                Map.entry("com/ouisani/aios/core/snapshot/EnvironmentSnapshotManager.java#deleteSnapshot", 1),
                Map.entry("com/ouisani/aios/core/trace/TraceManager.java#saveTape", 1),
                Map.entry("com/ouisani/aios/core/memory/SwapManager.java#swapIn", 1),
                Map.entry("com/ouisani/aios/core/skill/SkillCatalogManager.java#saveState", 2),
                Map.entry("com/ouisani/aios/core/offload/DataBlockOffloader.java#offloadOne", 2),
                Map.entry("com/ouisani/aios/core/sandbox/CompilerBridge.java#compileJava", 3),
                Map.entry("com/ouisani/aios/core/memory/SwapManager.java#discard", 1),
                Map.entry("com/ouisani/aios/core/sandbox/LocalBackend.java#deletePathAfterGovernance", 1),
                Map.entry("com/ouisani/aios/core/controlplane/application/EvidenceReplayService.java#exportInternal", 4),
                Map.entry("com/ouisani/aios/core/skill/SkillCatalogManager.java#copyControlled", 3),
                Map.entry("com/ouisani/aios/core/controlplane/integration/FileResourceConnector.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/controlplane/application/FileMemoryContentProvider.java#moveAtomically", 2),
                Map.entry("com/ouisani/aios/core/controlplane/application/FileMemoryContentProvider.java#FileMemoryContentProvider", 1),
                Map.entry("com/ouisani/aios/core/controlplane/application/FileMemoryContentProvider.java#storeText", 3),
                Map.entry("com/ouisani/aios/core/controlplane/application/FileMemoryContentProvider.java#tombstone", 1)
        ));
        points.put(Kind.NETWORK_WRITE, Map.ofEntries(
                Map.entry("com/ouisani/aios/core/controlplane/integration/HttpExternalStatusPort.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/controlplane/integration/HttpExternalStatusPort.java#query", 1),
                Map.entry("com/ouisani/aios/core/controlplane/integration/HttpExternalStatusPort.java#request", 2),
                Map.entry("com/ouisani/aios/core/plugin/WebSearchTool.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/a2a/A2aRemoteHttpTransport.java#send", 3),
                Map.entry("com/ouisani/aios/core/a2a/A2aRemoteHttpTransport.java#A2aRemoteHttpTransport", 1),
                Map.entry("com/ouisani/aios/core/a2a/StructuredA2aRemoteSender.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java#executeNode", 1),
                Map.entry("com/ouisani/aios/core/network/PermissionApprovalRoutes.java#attachTo", 5),
                Map.entry("com/ouisani/aios/core/remote/ModalRestExecutor.java#ModalRestExecutor", 1),
                Map.entry("com/ouisani/aios/core/a2a/A2aFederation.java#sendMessage", 1),
                Map.entry("com/ouisani/aios/vfs/HttpNode.java#HttpNode", 1),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#dispatchTask", 2),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#replicateMemory", 2),
                Map.entry("com/ouisani/aios/core/tool/WebScrapeTool.java#scrape", 4),
                Map.entry("com/ouisani/aios/core/transport/SseTransport.java#SseTransport", 1),
                Map.entry("com/ouisani/aios/drivers/llm/OpenAiAdapter.java#isAvailable", 1),
                Map.entry("com/ouisani/aios/core/network/AppGateway.java#scheduleWorkflowHeartbeat", 1),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#handleRequestVote", 1),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#startElection", 1),
                Map.entry("com/ouisani/aios/core/remote/ModalRestExecutor.java#executeTransport", 1),
                Map.entry("com/ouisani/aios/vfs/HttpNode.java#writeAfterGovernance", 4),
                Map.entry("com/ouisani/aios/core/network/SystemStreamRoutes.java#<class-initializer>", 3),
                Map.entry("com/ouisani/aios/core/controlplane/integration/HttpAgentAdapter.java#<class-initializer>", 4),
                Map.entry("com/ouisani/aios/core/transport/SseTransport.java#connect", 2),
                Map.entry("com/ouisani/aios/drivers/llm/OpenAiAdapter.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#handleNodeJoin", 1),
                Map.entry("com/ouisani/aios/core/network/MigrationRoutes.java#attachTo", 4),
                Map.entry("com/ouisani/aios/core/mcp/McpHttpTransport.java#trySseConnection", 2),
                Map.entry("com/ouisani/aios/core/network/AppGateway.java#<class-initializer>", 2),
                Map.entry("com/ouisani/aios/operator/gateway/GatewayClient.java#<class-initializer>", 3),
                Map.entry("com/ouisani/aios/vfs/RemoteDeviceMountNode.java#writeAfterGovernance", 1),
                Map.entry("com/ouisani/aios/drivers/memory/Mem0Provider.java#clear", 2),
                Map.entry("com/ouisani/aios/drivers/memory/Mem0Provider.java#store", 3),
                Map.entry("com/ouisani/aios/core/tool/WebFetchTool.java#call", 2),
                Map.entry("com/ouisani/aios/drivers/llm/OpenAiAdapter.java#getOrCreateClient", 1),
                Map.entry("com/ouisani/aios/core/plugin/WebSearchTool.java#searchViaJina", 2),
                Map.entry("com/ouisani/aios/core/tool/WebFetchTool.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/tool/WebScrapeTool.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#handleAppendEntries", 2),
                Map.entry("com/ouisani/aios/core/network/HitlStateRoutes.java#attachTo", 11),
                Map.entry("com/ouisani/aios/drivers/llm/OpenAiAdapter.java#executeHttpRequest", 2),
                Map.entry("com/ouisani/aios/core/skill/SkillArtifactLoader.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/vfs/WebSocketNode.java#writeAfterGovernance", 1),
                Map.entry("com/ouisani/aios/core/network/SystemAlertRoutes.java#attachTo", 2),
                Map.entry("com/ouisani/aios/core/network/SyscallServer.java#startValidated", 2),
                Map.entry("com/ouisani/aios/core/transport/SseTransport.java#send", 3),
                Map.entry("com/ouisani/aios/drivers/llm/OpenAiAdapter.java#embed", 2),
                Map.entry("com/ouisani/aios/operator/gateway/GatewayClient.java#GatewayClient", 1),
                Map.entry("com/ouisani/aios/drivers/memory/Mem0Provider.java#Mem0Provider", 1),
                Map.entry("com/ouisani/aios/drivers/memory/Mem0Provider.java#retrieve", 3),
                Map.entry("com/ouisani/aios/core/network/AppGateway.java#broadcastToDashboards", 1),
                Map.entry("com/ouisani/aios/core/plugin/WebSearchTool.java#searchViaSerper", 3),
                Map.entry("com/ouisani/aios/core/network/SyscallServer.java#SyscallServer", 1),
                Map.entry("com/ouisani/aios/core/skill/SkillArtifactLoader.java#fetchFromHttp", 2),
                Map.entry("com/ouisani/aios/core/transport/WebSocketTransport.java#WebSocketTransport", 1),
                Map.entry("com/ouisani/aios/core/mcp/McpHttpTransport.java#McpHttpTransport", 1),
                Map.entry("com/ouisani/aios/core/remote/ModalRestExecutor.java#buildRequest", 2),
                Map.entry("com/ouisani/aios/core/remote/RemoteSessionManager.java#sendMessageGoverned", 1),
                Map.entry("com/ouisani/aios/core/cluster/SemanticRaftNode.java#leaderHeartbeat", 1),
                Map.entry("com/ouisani/aios/core/mcp/McpHttpTransport.java#sendTransport", 3),
                Map.entry("com/ouisani/aios/core/controlplane/integration/CanonicalSecurityAuditReportSender.java#send", 1),
                Map.entry("com/ouisani/aios/user/apps/redteam/SecurityAuditorAgent.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/core/mcp/GovernedMcpHttpTransport.java#call", 1),
                Map.entry("com/ouisani/aios/vfs/ChromeBridgeNode.java#writeAfterGovernance", 1),
                Map.entry("com/ouisani/aios/vfs/DesktopNotifyNode.java#writeAfterGovernance", 1)
        ));
        points.put(Kind.SYSCALL_DISPATCH, Map.ofEntries(
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#callTool", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#rmmod", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#forgeTool", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#openHandle", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#writeFile", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#modprobe", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#insmodByName", 1),
                Map.entry("com/ouisani/aios/core/network/SyscallServer.java#startValidated", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#lsmod", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#think", 2),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#storageWrite", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#storageRead", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#registerTool", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#fileExists", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#readHandle", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#readFile", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#insmod", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#closeHandle", 1),
                Map.entry("com/ouisani/aios/core/network/AppGateway.java#<class-initializer>", 1),
                Map.entry("com/ouisani/aios/user/sdk/AiosSdk.java#dispatch", 1)
        ));
        points.put(Kind.MCP_TOOL_CALL, Map.of());
        return Map.copyOf(points);
    }

    @Test
    void currentDirectSideEffectInventoryIsAllowlisted() throws IOException {
        Path sourceRoot = sourceRoot();
        List<Finding> findings = scan(sourceRoot);
        Map<Kind, Map<String, Integer>> actual = counts(findings);

        System.out.println("P0-04 direct side-effect inventory: " + formatCounts(actual));
        assertEquals(KNOWN_DIRECT_POINTS, actual,
                "新增/删除的直接副作用点必须先更新精确 allowlist、路径文档和迁移工单");
    }

    @Test
    void scannerDoesNotSearchTargetOrVendor() throws IOException {
        Path root = sourceRoot();
        assertTrue(Files.isDirectory(root), "main source root must exist");
        try (var stream = Files.walk(root)) {
            assertTrue(stream.noneMatch(path -> {
                String normalized = path.toString().replace('\\', '/');
                return normalized.contains("/target/") || normalized.contains("/vendor/");
            }), "P0-04 scanner must not include target/vendor");
        }
    }

    @Test
    void newFixtureSideEffectFailsUntilExplicitlyAllowlisted(@TempDir Path fixtureRoot) throws Exception {
        Path fixture = fixtureRoot.resolve("fixture/UnapprovedSideEffectFixture.java");
        Files.createDirectories(fixture.getParent());
        Files.writeString(fixture, "package fixture; class UnapprovedSideEffectFixture { "
                + "void bypass() throws Exception { new ProcessBuilder(\"sh\").start(); } }");

        List<Finding> findings = scan(fixtureRoot);
        assertFalse(findings.isEmpty(), "fixture must be detected as a direct side effect");
        AssertionError failure = org.junit.jupiter.api.Assertions.assertThrows(
                AssertionError.class, () -> assertEquals(KNOWN_DIRECT_POINTS, counts(findings)));
        assertTrue(failure.getMessage().contains("UnapprovedSideEffectFixture"),
                "failure must identify the new fixture");

        Files.deleteIfExists(fixture);
        Files.deleteIfExists(fixture.getParent());
        assertTrue(Files.notExists(fixture), "temporary fixture must be removed after the negative check");
    }

    private static Path sourceRoot() {
        Path root = Path.of("src", "main", "java").toAbsolutePath().normalize();
        String normalized = root.toString().replace('\\', '/');
        assertFalse(normalized.contains("/target/") || normalized.contains("/vendor/"),
                "source root must not be target/vendor");
        return root;
    }

    private static List<Finding> scan(Path root) throws IOException {
        List<Finding> findings = new ArrayList<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = root.relativize(file).toString().replace('\\', '/');
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                String sanitized = stripCommentsAndStrings(raw);
                List<MethodRange> methods = methodRanges(sanitized, file.getFileName().toString());
                addMatches(findings, Kind.TOOL_OR_GATE_CALL, source, raw, sanitized,
                        Pattern.compile("\\.\\s*call\\s*\\("), methods);
                addMatches(findings, Kind.PROCESS_START, source, raw, sanitized,
                        Pattern.compile("\\bnew\\s+ProcessBuilder\\s*\\(|\\bRuntime\\s*\\.\\s*getRuntime\\s*\\(\\s*\\)\\s*\\.\\s*exec\\s*\\("), methods);
                addMatches(findings, Kind.FILE_MUTATION, source, raw, sanitized,
                        Pattern.compile("\\bFiles\\s*\\.\\s*(?:write|writeString|writeBytes|newOutputStream|newBufferedWriter|copy|move|delete|deleteIfExists|createFile|createDirectory|createDirectories)\\s*\\("), methods);
                addMatches(findings, Kind.NETWORK_WRITE, source, raw, sanitized,
                        Pattern.compile("\\bHttpClient\\s*\\.\\s*new(?:HttpClient|Builder)\\s*\\(|\\bHttpRequest\\s*\\.\\s*newBuilder\\s*\\(|\\b[A-Za-z_$][\\w$]*\\s*\\.\\s*send(?:Async)?\\s*\\(|\\.\\s*(?:POST|PUT|DELETE)\\s*\\("), methods);
                addMatches(findings, Kind.SYSCALL_DISPATCH, source, raw, sanitized,
                        Pattern.compile("\\bSyscallDispatcher\\s*\\.\\s*getInstance\\s*\\(\\s*\\)\\s*\\.\\s*execute\\s*\\("), methods);
                addMatches(findings, Kind.MCP_TOOL_CALL, source, raw, sanitized,
                        Pattern.compile("\\.\\s*callTool\\s*\\("), methods);
            }
        }
        return findings;
    }

    private static void addMatches(List<Finding> findings, Kind kind, String source,
                                   String raw, String sanitized, Pattern pattern, List<MethodRange> methods) {
        Matcher matcher = pattern.matcher(sanitized);
        while (matcher.find()) {
            int line = lineNumber(sanitized, matcher.start());
            MethodRange method = methods.stream()
                    .filter(range -> matcher.start() >= range.start() && matcher.start() <= range.end())
                    .min(Comparator.comparingInt(range -> range.end() - range.start()))
                    .orElse(new MethodRange("<class-initializer>", 0, sanitized.length()));
            String originalLine = originalLine(raw, line);
            findings.add(new Finding(kind, source, method.name(), line, originalLine.trim()));
        }
    }

    private static Map<Kind, Map<String, Integer>> counts(List<Finding> findings) {
        EnumMap<Kind, Map<String, Integer>> result = new EnumMap<>(Kind.class);
        for (Kind kind : Kind.values()) result.put(kind, new TreeMap<>());
        for (Finding finding : findings) {
            result.get(finding.kind()).merge(finding.key(), 1, Integer::sum);
        }
        EnumMap<Kind, Map<String, Integer>> immutable = new EnumMap<>(Kind.class);
        result.forEach((kind, entries) -> immutable.put(kind, Map.copyOf(entries)));
        return Map.copyOf(immutable);
    }

    private static String formatCounts(Map<Kind, Map<String, Integer>> counts) {
        Map<String, Map<String, Integer>> printable = new LinkedHashMap<>();
        counts.forEach((kind, entries) -> printable.put(kind.name(), entries));
        return printable.toString();
    }

    private static List<MethodRange> methodRanges(String source, String fileName) {
        List<MethodRange> ranges = new ArrayList<>();
        Map<Integer, Integer> braceEnds = braceEnds(source);
        for (Pattern pattern : METHOD_PATTERNS) {
            Matcher matcher = pattern.matcher(source);
            while (matcher.find()) {
                if (CONTROL_BLOCK_NAMES.contains(matcher.group(1))) continue;
                int brace = source.lastIndexOf('{', matcher.end());
                if (brace < 0) continue;
                Integer end = braceEnds.get(brace);
                if (end != null && end > brace) ranges.add(new MethodRange(matcher.group(1), brace, end));
            }
        }
        return ranges;
    }

    private static Map<Integer, Integer> braceEnds(String source) {
        Map<Integer, Integer> ends = new HashMap<>();
        List<Integer> openings = new ArrayList<>();
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                openings.add(i);
            } else if (c == '}' && !openings.isEmpty()) {
                int opening = openings.remove(openings.size() - 1);
                ends.put(opening, i);
            }
        }
        return ends;
    }

    private static int lineNumber(String source, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < source.length(); i++) {
            if (source.charAt(i) == '\n') line++;
        }
        return line;
    }

    private static String originalLine(String source, int line) {
        String[] lines = source.split("\\R", -1);
        return line > 0 && line <= lines.length ? lines[line - 1] : "";
    }

    /** Replace comments and string/char/text-block contents while preserving offsets and line breaks. */
    private static String stripCommentsAndStrings(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int state = 0; // 0 normal, 1 line comment, 2 block comment, 3 string, 4 char, 5 text block
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            char next2 = i + 2 < source.length() ? source.charAt(i + 2) : 0;
            if (state == 0) {
                if (c == '/' && next == '/') { out.append("  "); i++; state = 1; }
                else if (c == '/' && next == '*') { out.append("  "); i++; state = 2; }
                else if (c == '"' && next == '"' && next2 == '"') { out.append("   "); i += 2; state = 5; }
                else if (c == '"') { out.append(' '); state = 3; }
                else if (c == '\'') { out.append(' '); state = 4; }
                else out.append(c);
            } else if (state == 1) {
                if (c == '\n') { out.append('\n'); state = 0; } else out.append(' ');
            } else if (state == 2) {
                if (c == '*' && next == '/') { out.append("  "); i++; state = 0; }
                else out.append(c == '\n' ? '\n' : ' ');
            } else if (state == 3) {
                if (c == '\\' && i + 1 < source.length()) { out.append("  "); i++; }
                else if (c == '"') { out.append(' '); state = 0; }
                else out.append(c == '\n' ? '\n' : ' ');
            } else if (state == 4) {
                if (c == '\\' && i + 1 < source.length()) { out.append("  "); i++; }
                else if (c == '\'') { out.append(' '); state = 0; }
                else out.append(c == '\n' ? '\n' : ' ');
            } else {
                if (c == '"' && next == '"' && next2 == '"') { out.append("   "); i += 2; state = 0; }
                else out.append(c == '\n' ? '\n' : ' ');
            }
        }
        return out.toString();
    }
}
