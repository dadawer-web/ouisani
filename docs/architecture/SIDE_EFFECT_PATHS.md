# SIDE_EFFECT_PATHS

状态：P0-04 inventory / 防新增护栏（基线 2026-08-21；最近精确复验 2026-09-01）

这份清单描述当前源码中的直接副作用点，不表示这些点已经经过统一治理。P0-04
不迁移现有入口、不改变工具行为、不删除旁路；它只把现状冻结成可复核的清单，
并让新的直接点在测试中失败。

## 结论与边界

静态测试扫描 neuron-java/src/main/java 下的 Java 源码，先去除注释、字符串、
字符字面量和文本块，再检查以下直接形式：

- Tool.call / .call(、.callTool(
- new ProcessBuilder(...)、Runtime.getRuntime().exec(...)
- Files 的写入、复制、移动、删除和目录创建 API
- HttpClient / HttpRequest 建造、send / sendAsync、POST / PUT / DELETE
- SyscallDispatcher.getInstance().execute(...)

不会扫描 target、vendor、生成目录、运行数据或依赖缓存。allowlist 精确到
source#method，并保存该方法内的当前出现次数；新增方法、方法内新增直接点，
以及未经迁移说明的删除都会使架构测试失败。<class-initializer> 表示静态或
实例字段初始化器中的直接点。

本次扫描结果：

| 类型 | 精确类/方法数 | 直接出现次数 |
|---|---:|---:|
| TOOL_OR_GATE_CALL | 31 | 37 |
| PROCESS_START | 22 | 24 |
| FILE_MUTATION | 86 | 149 |
| NETWORK_WRITE | 71 | 132 |
| SYSCALL_DISPATCH | 20 | 21 |
| MCP_TOOL_CALL | 0 | 0 |
| 合计 | 229 | 362 |

NETWORK_WRITE 中包含 HTTP/远程发送，也包含部分 Netty/WebSocket/SSE 响应发送；
后者是传输输出写入，不应被误报成“已经完成受治理的外部动作”。它们仍被保留
在 inventory 中，避免把网络写入从静态边界中漏掉。

## 可复现命令

在 PowerShell 中：

~~~powershell
Set-Location E:\ouisani\neuron-java

rg -n --glob '*.java' '\.(call|callTool)\s*\(' src/main/java
rg -n --glob '*.java' 'new\s+ProcessBuilder|Runtime\.getRuntime\(\)\.exec' src/main/java
rg -n --glob '*.java' 'Files\.(write|writeString|writeBytes|newOutputStream|newBufferedWriter|copy|move|delete|deleteIfExists|createFile|createDirectory|createDirectories)\s*\(' src/main/java
rg -n --glob '*.java' 'HttpClient|HttpRequest|\.send(?:Async)?\s*\(|\.(POST|PUT|DELETE)\s*\(' src/main/java
rg -n --glob '*.java' 'SyscallDispatcher\.getInstance\(\)\.execute\s*\(' src/main/java

mvn "-Dtest=SideEffectArchitectureTest" test
git diff --check
~~~

前五条 rg 是人工定位证据，可能包含注释或字符串；SideEffectArchitectureTest
是验收数字的规范来源，因为它会去除这些非代码内容并按类/方法归属。测试只做
源码读取和临时 fixture 的字符串扫描，不启动工具、Shell、浏览器、MCP、LLM、
SSH、Slurm、容器或公网请求。

## 路径字段和迁移工单

下表字段适用于后面的每个精确 entry。它们记录“当前可见证据”，未证明 不等于
安全；只有迁移工单完成并有测试证据后才能改成已治理。

| 字段 | 含义 |
|---|---|
| 身份 | 入口当前能带到执行点的 agent / tenant / operator / host 身份。没有统一绑定时写明“继承或未证明”。 |
| 权限检查 | 进入该点前可见的 PermissionChecker、ActionGate、路径校验或 route-local 检查。 |
| 审批 | 是否能追溯到 ToolPermissionChannel / Approval；未发现统一调用链时写“未证明”。 |
| 摘要复核 | actionDigest 在执行前是否二次验证；只记录源码证据，不根据日志或提示词推断。 |
| 执行器 | 真实叶子，例如 tool.call、ProcessBuilder、Files.* 或 HTTP client。 |
| 审计 | 可见的 audit / trace / telemetry / route 日志；“局部”不代表完整 action ledger。 |
| 迁移优先级 | 后续明确工单。P0-05 只迁移 QueryEngine；其余按 P0-11-A/B/C/D 分批。 |

迁移工单含义：

- P0-05：建立 GovernedToolExecutor，只迁移 QueryEngine。
- P0-11-A：文件 / VFS / 状态写入叶子；当前已把 FileWriteTool、FileEditTool
  和 HashlineEditTool 的写入绑定到 GovernedToolExecutor 的 action identity、digest
  和 target scope，未宣称其它文件状态源已迁移。
- P0-11-B：Shell、Process、编译器、Syscall 和主机执行叶子。
- P0-11-C：MCP、Remote、Browser、外部 HTTP/WS 叶子。
- P0-11-D：默认 Profile 零旁路证明；只能在真实迁移或明确移出装配后删除
  allowlist entry。
- P0-08：内部控制平面状态源的 Repository / migration 边界；不等同于把
  用户历史 JSON/SQLite 直接删除或搬迁。

## 精确路径清单

以下每一行都是架构测试中的精确 source#method (occurrences) entry，不是包级
通配符。每组先给出身份、权限、审批、摘要、执行器和审计证据；组内所有 entry
继承该组字段。

### 1. Tool / Gate 调用

#### 1.1 GovernedToolExecutor 与旧 ToolExecutionPipeline（最高优先级）

| 入口 | 身份 | 权限检查 | 审批 | 摘要复核 | 执行器 | 审计 | 迁移 |
|---|---|---|---|---|---|---|---|
| core/action/GovernedToolExecutor.java#invokeFixedTool (1) | ActionEnvelope.agentId 与 ToolContext.agentId 在 facade 入口绑定；QueryEngine 提供冻结 ToolSet | ActionGate 统一执行身份、策略、审批和委托检查；QueryEngine 执行期不再回退全局 Registry | ActionGate 内部使用 ToolPermissionChannel；无订阅者/异常/未知响应均拒绝 | Gate 后再次校验 input digest；相同 action identity 使用进程内幂等账本 | 固定 Tool 实例的唯一 leaf call | ActionGate.recordExecution + UnifiedAuditLog；失败原因仅保留 code | P0-05 已迁移 |
| core/tool/ToolExecutionPipeline.java#execute | ToolContext.agentId；只读兼容调用生成短期 ActionEnvelope | 固定构造时 ToolSet + GovernedToolExecutor/ActionGate；执行期不再读取全局 Registry | ActionGate/ToolPermissionChannel；缺少 canonical envelope 的写入一律拒绝 | GovernedToolExecutor 在 gate 后二次校验 digest | GovernedToolExecutor 的固定 Tool leaf | ActionGate audit + 原有 telemetry/hooks | 本批已迁移；仍是 legacy facade，不是 canonical Run 证据源 |

当前 QueryEngine 的原 direct-call entry 已从 allowlist 删除并迁移到上述 facade；
ToolExecutionPipeline 现在只保留兼容 facade：构造时快照 ToolSet，执行时不再
fallback 到 `ToolRegistry.get`；有副作用的旧三参数调用因缺少 ActionEnvelope 而拒绝。
它仍不自动补造 Organization/Run/Delegation 事实，因此不等于所有旧调用方已经切换到
canonical 生命周期。

#### 1.4 MCP Governed Gateway（P4-05）

| 入口 | 身份 | 权限检查 | 审批 | 摘要复核 | 执行器 | 审计 | 迁移 |
|---|---|---|---|---|---|---|---|
| core/mcp/GovernedMcpGateway.java#execute (1) | `ExecutionRequest` 必须携带稳定的 organization/run/node/agent/executor/delegation/action/idempotency/trace 身份；`ActionTemplate` 与 `ToolContext` 在 Evidence factory 边界再次比对 | 固定 `McpCapabilityManifest`、服务器身份、schema digest、连接状态、DelegationContext、EvidenceContext、超时和 canonical `CallPort`；未知/未绑定/不可治理 MCP 默认 DENY | 写入类能力只有 canonical CallPort 才可进入既有 `GovernedMcpHttpTransport`/ActionGate；拒绝、过期和失联不放行 | 参数先经 JSON canonicalizer + schema validator 形成 `actionDigest`，执行前复核当前 schema digest；response id 重复或缺失拒绝；结果只输出脱敏摘要 | 固定注入的 `CallPort`；生产适配器委托 `GovernedMcpHttpTransport`，不从 registry/client 回退 | Action Ledger、EvidenceContext 和既有 transport 审计；Secret 只以 `SecretRef` 存在，原始响应不持久化 | P4-05；仅此精确 facade 进入 allowlist，MCP 其它连接/投影/真实外部服务仍单独计列 |

该入口是 MCP 的唯一新执行边界，不代表 `McpClientRegistry`、旧动态投影或服务器内部无法拦截的副作用已经全部治理。
只读能力只有通过注入的 `ReadOnlyVerifier` 后才可宣称 `VERIFIED_READ_ONLY`；canonical CallPort 下为
`GOVERNED`，其它只读实现最高为 `OBSERVED`，服务器自带不可拦截副作用最高为 `MANAGED`。

#### 1.2 工具内部包装与动态工具

| 身份 / 权限 / 审批 / 摘要 | 执行器与审计 | 迁移 |
|---|---|---|
| 一般继承 ToolContext / agent 身份；包装方法没有独立统一的 ActionGate、审批和 digest 二次复核证据 | 直接工具调用或包装调用；各工具保留自己的日志/返回值，未形成统一 action ledger | P0-11-D，按默认 Profile 中是否装配分批迁移 |

精确 entry：

~~~text
core/tool/DeterministicExtractTool.java#executeExtractionCode (4)
core/tool/DeterministicExtractTool.java#call (3)
core/tool/DynamicForgedTool.java#call (1)
core/tool/StructuredExtractTool.java#call (1)
core/tool/HtmlToMarkdownTool.java#tryBeautifulSoup (1)
core/tool/HtmlToMarkdownTool.java#tryHtml2Text (1)
core/tool/WebScrapeTool.java#scrape (2)
core/tool/WebScrapeTool.java#call (1)
core/tool/ToolForgeService.java#validateSyntax (1)
core/ipc/TraceContext.java#withTrace (1)
user/bin/AiosAppManager.java#onStart (1)
~~~

#### 1.3 Operator / Gateway 工具桥

| 身份 | 权限检查 | 审批 / 摘要复核 | 执行器 | 审计 | 迁移 |
|---|---|---|---|---|---|
| route 或 GatewayToolBridge 的 operator / session 身份，是否贯穿到具体 bridge call 需逐入口核对 | route-local 检查存在但未形成统一 leaf contract | 审批路由与 GatewayControl/Message/Nodes 并非一条可证明的统一 digest 链 | bridge.call 或 Gateway tool call | route 日志 / gateway 事件局部可见 | P0-11-D；涉及远程执行的分支转 P0-11-C |

精确 entry：

~~~text
operator/gateway/GatewayToolBridge.java#call (1)
operator/gateway/GatewayToolBridge.java#<class-initializer> (1)
operator/tools/GatewayControlTool.java#handleConfigSchemaLookup (1)
operator/tools/GatewayControlTool.java#handleConfigGet (1)
operator/tools/GatewayControlTool.java#handleConfigApply (1)
operator/tools/GatewayControlTool.java#handleConfigPatch (1)
operator/tools/NodesTool.java#handlePending (1)
operator/tools/NodesTool.java#handleStatus (1)
operator/tools/NodesTool.java#handleReject (1)
operator/tools/NodesTool.java#handleApprove (1)
operator/tools/NodesTool.java#handleDescribe (1)
operator/tools/NodesTool.java#handleNotify (1)
operator/tools/NodesTool.java#handleInvoke (1)
operator/tools/MessageTool.java#handleReact (1)
operator/tools/MessageTool.java#handleSend (1)
operator/tools/MessageTool.java#handleRead (1)
operator/tools/TeamTool.java#handleSendMessage (1) — 仅调用 canonical SendMessageTool；缺少 ToolMessageContext 时 DENY
~~~

### 2. Process / Shell / 主机执行

身份由调用方、当前 host user、ToolContext 或外部 agent 参数继承，未证明每个
入口都有稳定的 agent/tenant 绑定。局部路径、沙箱、RPA 或安全扫描检查各自存在，
但没有共同的审批和 digest 二次复核边界。执行器是 ProcessBuilder；审计分散在
工具日志、结果、沙箱/远程记录和 telemetry 中。默认产品装配必须由 P0-11-B
治理或移出；MCP stdio 的进程点同时受 P0-11-C 约束。

~~~text
operator/tools/DesktopGuiTool.java#tryAccessibilityApi (1)
core/tool/SecurityScanTool.java#startDockerScanProcess (1)
user/bridge/rpa/HostRpaManager.java#maximizeWindow (1)
core/ast/AstGrepRunner.java#search (1)
core/sandbox/CompilerBridge.java#compileJava (1)
vfs/DesktopNotifyNode.java#execCommand (1)
core/sandbox/CompilerBridge.java#compileC (1)
core/remote/DefaultCommandRunner.java#startNativeProcess (1)
core/ast/AstGrepRunner.java#replace (1)
core/context/SystemPromptBuilder.java#runGitCommandNative (1)
user/apps/omnifactory/GovernedExternalAgentTool.java#startNativeProcess (1)
core/sandbox/DockerSandboxProvider.java#executeCode (1)
core/sandbox/CompilerBridge.java#compileRust (1)
user/bridge/rpa/HostRpaManager.java#listWindows (2)
core/mcp/McpStdioTransport.java#doStart (1)
core/sandbox/LocalBackend.java#startNativeProcess (1)
core/ast/AstGrepRunner.java#startNativeProcess (1)
user/bridge/rpa/HostRpaManager.java#minimizeWindow (1)
user/bridge/rpa/HostRpaManager.java#closeWindow (1)
core/lsp/LspManager.java#startNativeProcess (1)
operator/secrets/SecretRefResolver.java#resolveExec (1)
user/bridge/rpa/HostRpaManager.java#activateWindow (2)
~~~

### 3. 文件 / VFS / 状态写入

这些 entry 是 Files.* 直接写入、复制、删除或目录操作。它们既包含用户可感知
的 VFS、工作流、Skill、沙箱和 App 安装，也包含 audit、trace、checkpoint、权限
拒绝账本等内部状态源。除下方已迁移的文件工具入口外，剩余内部状态写入不是“已经治理
的动作”；它仍然需要稳定身份、路径/租户边界和可靠 Repository 语义。剩余执行器为
Files.*，审计有的写入点本身就是 audit/trace，有的仅有局部日志。

迁移：用户/默认 Profile 文件和 VFS 入口为 P0-11-A；内部控制平面状态源先按
P0-08 冻结 Repository/migration 边界，再由 P0-11-A 决定是否属于受管副作用。

~~~text
core/memory/SwapManager.java#swapOut (1)
core/plan/VersionedPlanPersistence.java#save (2)
core/memory/SwapManager.java#SwapManager (1)
core/skill/RunRecordStore.java#writeAtomic (2)
core/mission/MissionManager.java#persistLocked (4)
core/state/BoulderStateManager.java#<class-initializer> (1)
core/team/FileMailboxBackend.java#readFromFs (1)
core/sandbox/CompilerBridge.java#compileC (3)
core/browser/BrowserWorkspaceManager.java#save (2)
core/provenance/RecoveryProvenanceRecorder.java#appendRecord (1)
core/dream/AutoDreamService.java#acquireLock (1)
core/wiki/WikiCompiler.java#clearConfirmationMetadataForTest (1)
user/bin/AiosApt.java#install (2)
core/sandbox/CompilerBridge.java#ensureDirectories (2)
user/bin/AiosAppManager.java#onStart (7)
core/skill/SkillCatalogManager.java#install (2)
core/continuation/ContinuationManager.java#persist (3)
core/config/AiosPaths.java#workspaceForWorkflow (2)
user/apps/omnifactory/WorkflowEngine.java#executeWorkflow (2)
core/team/FileMailboxBackend.java#enable (1)
core/skill/RunRecordStore.java#appendJsonl (1)
core/overnight/LearnedSkillDistiller.java#distill (2)
core/dream/AutoDreamService.java#releaseLock (1)
core/team/FileMailboxBackend.java#startWatching (2)
user/apps/omnifactory/OmniMotherAgent.java#resolveContainerFactoryDir (2)
vfs/HostSourceNode.java#write (2)
user/apps/omnifactory/WorkflowEngine.java#<class-initializer> (2)
core/dream/LearnRuleWriter.java#<class-initializer> (2)
user/bin/AiosAppManager.java#mountSkillsRegistry (2)
core/offload/SessionOffloadStore.java#offloadContext (1)
core/sandbox/DockerSandboxProvider.java#seccompProfilePath (1)
user/bin/AiosAppManager.java#installAndRun (4)
core/vfs/VfsJournal.java#truncate (1)
core/snapshot/SnapshotManager.java#deleteSnapshot (1)
core/team/FileMailboxBackend.java#deliverToFs (4)
core/offload/SessionOffloadStore.java#offloadToolResult (2)
core/rehearsal/IcanRehearsalService.java#<class-initializer> (2)
user/cli/AiosShell.java#main (1)
core/memory/providers/SqliteMemoryProvider.java#SqliteMemoryProvider (1)
core/observability/UpstreamMetaHook.java#appendRecord (1)
core/audit/UnifiedAuditLog.java#appendRecord (1)
user/apps/omnifactory/WorkflowEngine.java#executeDag (2)
core/sandbox/CompilerBridge.java#compileRust (3)
operator/session/SessionManager.java#writeJsonlEntries (2)
core/security/PermissionFileStore.java#writeJsonList (2)
user/bin/AiosAppManager.java#flushVfsToPhysicalWorkspace (1)
core/review/DiffTimelineManager.java#save (2)
core/skill/SkillArtifactLoader.java#persistToDisk (2)
core/review/ReviewLedger.java#appendRecord (1)
core/importance/ImportanceStore.java#append (2)
core/snapshot/EnvironmentSnapshotManager.java#EnvironmentSnapshotManager (1)
core/state/BoulderStateManager.java#deleteCheckpoint (1)
core/sandbox/DockerSandboxProvider.java#executeCode (2)
core/sandbox/LocalBackend.java#writeFileAfterGovernance (2)
core/persistence/sqlite/SqliteConnectionFactory.java#createParentDirectory (1)
core/trace/TraceManager.java#appendToTape (1)
core/skill/RunRecordStore.java#record (1)
core/dream/AutoDreamService.java#writeMemoryFile (2)
user/apps/omnifactory/GovernedExternalAgentTool.java#writePromptFile (2)
core/trace/builtin/JsonFileTracingExporter.java#JsonFileTracingExporter (1)
core/remote/SlurmExecutor.java#runSbatch (2)
user/apps/omnifactory/WorkflowHealer.java#<class-initializer> (2)
core/team/FileMailboxBackend.java#clearInbox (1)
operator/session/SessionManager.java#appendJsonlEntry (1)
core/skill/SkillCatalogManager.java#deleteTree (1)
core/permission/PermissionDenialLedger.java#appendRecord (1)
core/trace/builtin/JsonFileTracingExporter.java#export (1)
core/wiki/WikiCompiler.java#persist (2)
user/tools/RoleSubsetOptimizer.java#main (2)
core/snapshot/SnapshotManager.java#persistSnapshot (2)
core/provenance/ProvenanceHook.java#appendRecord (1)
core/snapshot/EnvironmentSnapshotManager.java#persist (1)
core/review/DiffTimelineManager.java#<class-initializer> (2)
user/bin/AiosApt.java#remove (1)
core/state/BoulderStateManager.java#cleanWorkflowCheckpoints (1)
core/skill/RunRecordStore.java#setBaseDir (1)
core/snapshot/EnvironmentSnapshotManager.java#deleteSnapshot (1)
core/trace/TraceManager.java#saveTape (1)
core/memory/SwapManager.java#swapIn (1)
core/skill/SkillCatalogManager.java#saveState (2)
core/offload/DataBlockOffloader.java#offloadOne (2)
core/sandbox/CompilerBridge.java#compileJava (3)
core/memory/SwapManager.java#discard (1)
core/sandbox/LocalBackend.java#deletePathAfterGovernance (1)
core/controlplane/application/EvidenceReplayService.java#exportInternal (4)
core/skill/SkillCatalogManager.java#copyControlled (3)
core/controlplane/integration/FileResourceConnector.java#<class-initializer> (1)
~~~

### 4. 网络 / HTTP / WebSocket / SSE / Remote 写入

#### 4.1 外部、远程、MCP、Adapter 和 VFS 网络叶子

身份通常来自 adapter 配置、当前 agent、remote session、MCP client 或 VFS 节点；
没有统一的 delegation / tenant / operator 绑定证据。HTTP/WS/SSE/MCP/remote 请求
没有共同的 Approval 和 digest 二次校验；执行器为各自的 HTTP client、transport
或远程发送器。审计只在局部 client/route/telemetry 可见。默认产品路径迁移至
P0-11-C；不能治理的实验/研究路径应由 P0-11-D 移出默认装配。

本轮只完成一条 Remote 叶子：ModalRestExecutor 的公开兼容入口现在缺少完整治理
上下文即 DENY，实际 HTTP 传输仅由 GovernedModalRestExecutor 的固定 Tool 在
ActionGate、Approval、digest、幂等和 Evidence 门之后调用 executeTransport。A2A
入站的 canonical AgentMessageEnvelope 已先经过 StructuredA2aMessageIngress，再
单向投影到旧 AgentMailbox；默认 SyscallServer composition 显式挂载其
AgentMessageService -> StructuredA2aMessageIngress，停止时按实例卸载；A2aFederation 的 outbound
sendOverHttp 现在只委托给有界的 A2aRemoteHttpTransport；持久信任边界装配后，出站使用
trustAnchorRef 解析的 HMAC 签名，入站 HTTP 必须验证签名。SQLite `a2a_remote_events` 账本在
canonical ingress 前以 eventId + source node + runId 做持久 claim，支持重启后 pending 重试、已接受
duplicate 和跨作用域冲突拒绝。该 HTTP 传输仍是实验/远程副作用叶子，未纳入 GovernedToolExecutor。
远程 action sender 已进一步收敛到 `StructuredA2aRemoteSender`：先经过
`AgentMessageService` 和同一 event ledger，再进入签名、有界 transport；旧
`A2aFederation#sendMessage` 对 action 类型在没有 canonical sender 时 DENY，只有
heartbeat/status 保留兼容叶子。未结构化旧发送方和其余 Remote/MCP/Browser/Process 入口仍在下方
精确 allowlist 中，不能将本轮解释为全产品治理完成。

~~~text
core/plugin/WebSearchTool.java#<class-initializer> (1)
core/a2a/A2aFederation.java#sendMessage (1)
core/a2a/A2aRemoteHttpTransport.java#send (3)
core/a2a/A2aRemoteHttpTransport.java#A2aRemoteHttpTransport (1)
core/a2a/StructuredA2aRemoteSender.java#<class-initializer> (1)
core/controlplane/integration/HttpExternalStatusPort.java#<class-initializer> (1)
core/controlplane/integration/HttpExternalStatusPort.java#query (1)
core/controlplane/integration/HttpExternalStatusPort.java#request (2)
core/remote/ModalRestExecutor.java#ModalRestExecutor (1)
vfs/HttpNode.java#HttpNode (1)
core/cluster/SemanticRaftNode.java#dispatchTask (2)
core/cluster/SemanticRaftNode.java#replicateMemory (2)
core/tool/WebScrapeTool.java#scrape (4)
core/transport/SseTransport.java#SseTransport (1)
drivers/llm/OpenAiAdapter.java#isAvailable (1)
core/cluster/SemanticRaftNode.java#handleRequestVote (1)
core/cluster/SemanticRaftNode.java#startElection (1)
core/remote/ModalRestExecutor.java#executeTransport (1)
vfs/HttpNode.java#write (4)
core/transport/SseTransport.java#connect (2)
drivers/llm/OpenAiAdapter.java#<class-initializer> (2)
core/cluster/SemanticRaftNode.java#handleNodeJoin (1)
core/mcp/McpHttpTransport.java#trySseConnection (2)
vfs/RemoteDeviceMountNode.java#write (1)
core/mcp/McpClient.java#performHandshake (1)
drivers/memory/Mem0Provider.java#clear (2)
drivers/memory/Mem0Provider.java#store (3)
core/tool/WebFetchTool.java#call (2)
drivers/llm/OpenAiAdapter.java#getOrCreateClient (1)
core/plugin/WebSearchTool.java#searchViaJina (2)
core/tool/WebFetchTool.java#<class-initializer> (1)
core/tool/WebScrapeTool.java#<class-initializer> (1)
core/mcp/McpClient.java#request (1)
core/mcp/GovernedMcpHttpTransport.java#call (1) — 受治理固定 Tool 叶子；不是旁路
core/cluster/SemanticRaftNode.java#handleAppendEntries (2)
core/network/PermissionApprovalRoutes.java#attachTo (5)
drivers/llm/OpenAiAdapter.java#executeHttpRequest (2)
core/remote/RemoteSessionManager.java#sendMessage (1)
core/skill/SkillArtifactLoader.java#<class-initializer> (1)
vfs/RemoteDeviceMountNode.java#drainSendQueue (1)
vfs/WebSocketNode.java#write (1)
core/network/SystemAlertRoutes.java#attachTo (2)
core/network/SyscallServer.java#startValidated (2)
core/transport/SseTransport.java#send (3)
drivers/llm/OpenAiAdapter.java#embed (2)
operator/gateway/GatewayClient.java#GatewayClient (1)
operator/gateway/GatewayClient.java#<class-initializer> (3)
drivers/memory/Mem0Provider.java#Mem0Provider (1)
drivers/memory/Mem0Provider.java#retrieve (3)
core/network/AppGateway.java#broadcastToDashboards (1)
core/plugin/WebSearchTool.java#searchViaSerper (3)
core/network/SyscallServer.java#SyscallServer (1)
core/skill/SkillArtifactLoader.java#fetchFromHttp (2)
core/transport/WebSocketTransport.java#WebSocketTransport (1)
core/mcp/McpHttpTransport.java#McpHttpTransport (1)
core/remote/ModalRestExecutor.java#buildRequest (2)
vfs/WebSocketNode.java#drainSendQueue (1)
core/cluster/SemanticRaftNode.java#leaderHeartbeat (1)
core/mcp/McpHttpTransport.java#sendTransport (3)
vfs/ChromeBridgeNode.java#write (1)
~~~

#### 4.2 内部 route / transport 输出写入

下面 entry 的“执行器”主要是 Netty/WebSocket/SSE 的 response send，而不是对外部
系统发起动作。身份和权限取决于 route attach 时的认证上下文；审批和 action digest
对响应发送不适用，但 route 触发的真实动作仍必须单独进入 P0-11-C/D。审计是
route/event 日志的局部记录。

~~~text
core/network/AppGateway.java#<class-initializer> (2)
core/network/AppGateway.java#scheduleWorkflowHeartbeat (1)
core/network/HitlStateRoutes.java#attachTo (11)
core/network/MigrationRoutes.java#attachTo (4)
core/network/SystemAlertRoutes.java#attachTo (2)
core/network/SystemStreamRoutes.java#<class-initializer> (3)
core/controlplane/integration/HttpAgentAdapter.java#<class-initializer> (4)
core/network/SyscallServer.java#startValidated (2)
core/network/SyscallServer.java#SyscallServer (1)
core/network/PermissionApprovalRoutes.java#attachTo (5)
core/network/AppGateway.java#broadcastToDashboards (1)
~~~

这些输出 entry 保留在护栏中，是为了防止以后把 response transport 误用成执行
旁路；它们不宣称已经完成 P0-09 或 P0-11 的迁移。

### 5. Syscall 直接 dispatch

AiosSdk 方法、AppGateway 和 SyscallServer 直接调用
SyscallDispatcher.getInstance().execute(...)。SDK/route 可能有各自调用方检查，
但没有在这些 entry 上证明统一的身份、审批、digest 二次复核和唯一执行 facade。
执行器是全局 SyscallDispatcher；审计依赖 syscall / route 的局部记录。迁移优先级
为 P0-11-B，默认不装配的实验 syscall 另由 P0-11-D 证明。

~~~text
user/sdk/AiosSdk.java#callTool (1)
user/sdk/AiosSdk.java#rmmod (1)
user/sdk/AiosSdk.java#forgeTool (1)
user/sdk/AiosSdk.java#openHandle (1)
user/sdk/AiosSdk.java#writeFile (1)
user/sdk/AiosSdk.java#modprobe (1)
user/sdk/AiosSdk.java#insmodByName (1)
core/network/SyscallServer.java#startValidated (1)
user/sdk/AiosSdk.java#lsmod (1)
user/sdk/AiosSdk.java#think (2)
user/sdk/AiosSdk.java#storageWrite (1)
user/sdk/AiosSdk.java#storageRead (1)
user/sdk/AiosSdk.java#registerTool (1)
user/sdk/AiosSdk.java#fileExists (1)
user/sdk/AiosSdk.java#readHandle (1)
user/sdk/AiosSdk.java#readFile (1)
user/sdk/AiosSdk.java#insmod (1)
user/sdk/AiosSdk.java#closeHandle (1)
core/network/AppGateway.java#<class-initializer> (1)
user/sdk/AiosSdk.java#dispatch (1)
~~~

### 6. MCP tool call

MCP entry 的身份可能来自当前 agent、MCP client 或 skill/sub-agent；本清单只在
调用方具备显式 canonical context 时承认其已接入治理边界。执行器为 MCP tool call
或 syscall 中的 MCP 分支。`McpTool#call`、`DynamicMcpTool#call`、
`SyscallDispatcher#executeMcpTool`、`McpClientRegistry#callTool` 与
`SubAgent#executeSingleSkill` 现在都只能通过构造/组合时固定的
`GovernedMcpHttpTransport`，无 canonical context、固定绑定或 action digest 不一致时
fail-closed；仍未迁移的 MCP Stdio/Process 与其它副作用入口不因本项而获得治理声明。
默认 Profile 中不能装配未治理 MCP；本项的精确迁移工单为
`P3-02-LEGACY-MCP-CALLER-05`。

~~~text
MCP_TOOL_CALL: none
~~~

### 7. Legacy Memory / Chat entry

`core/network/ChatRoutes.java#attachTo` is a legacy data-capture boundary rather than a
side-effect executor.  With a `ControlPlaneGatewayComposition`, its memory recall and
turn capture are delegated to `CanonicalChatMemoryService`, which requires authenticated
principal + organization + durable Run + AgentInstance and records canonical metadata plus
scoped Evidence.  The source-compatible no-composition overload remains an explicit legacy
compatibility path; it is not evidence that all Chat/Memory callers are migrated.  The
canonical branch never calls `MemoryLifecycleRuntime.recallContext` or a global primary store.
The exact migration is `P3-07-LEGACY-MEMORY-CHAT-ENTRY-01`; body connectors and remaining
`MemoryLifecycleRuntime`/`VersionedMemoryStore` callers remain `NOT_PROVEN` except for the exact
`MemoryLifecycleRuntime#recall` entry migrated by `P3-07-LEGACY-MEMORY-VERSIONED-STORE-ENTRY-01`.
That entry is composition-mounted through `LegacyVersionedMemoryStoreRecallGateway`: it requires
the current authenticated Agent/Organization/Run and memory-read delegation, reads canonical
metadata only, and admits a record to the legacy prompt projection only after the same-scope
`EvidenceRepository#findByMemoryRef` reverse lookup succeeds. It never initializes or consults
the process-local `VersionedMemoryStore` recall pipeline. The no-composition compatibility path,
legacy capture pipeline, body connectors and other VMS callers remain `NOT_PROVEN`.

`SyscallDispatcher#executeMcpTool` 已在 `P3-02-LEGACY-MCP-CALLER-03` 中完成精确迁移：
两参数旧 `execute` 路径没有 canonical `McpToolExecutionContext` 时在 Registry/HTTP 访问前
拒绝；新的显式重载只接受请求作用域的 Action/Delegation/Evidence context，并从构造时固定
的 server→`GovernedMcpHttpTransport` 绑定中选择 facade。调用顺序和 durable claim 由同一
治理 facade 承担，重复 action 只产生一次 POST，Action→Evidence 反查验证完整身份链。
因此该直接调用点已从 MCP allowlist 删除；`McpClientRegistry#callTool` 的旧三参数 API 保留源码兼容但在缺少
canonical context 时拒绝；带 context 的调用只能使用构造时固定的 server→facade 绑定，
不再从 `clients`、`connections` 或旧 stub 回退，也不因本切片而获得默认放行。该方法
声明本身不是扫描器的 direct-call occurrence，因此本次只新增了治理 facade 内部固定 Tool
叶子的精确 allowlist 项，没有虚减旧旁路计数；其行为由 `GovernedMcpHttpTransportTest`
的 Registry 专项用例锁定。`SubAgent#executeSingleSkill` 现在只调用显式
`SubAgentSkillExecutionPort`；旧构造器注入 fail-closed port，canonical workflow context
可按 node 注入 `GovernedSubAgentSkillExecutor`。该实现只接受
`mcp.<server>.<tool>`，复用同一 action digest、Action Ledger、委派链和 Evidence
反查；调用方级 fail-closed、重复 action、跨重启 replay、伪造身份与反查测试见
`SubAgentMcpExecutionTest`。因此 `MCP_TOOL_CALL` 的直接旁路数量为 0，但其它
`NETWORK_WRITE` 中的受治理固定 MCP leaf 以及未治理 MCP/Remote/Browser 入口仍需分别
审查，不能解读为全产品副作用已治理。

## 典型已知旁路与优先级

以下不是完整替代清单，而是后续迁移时必须先保护的高风险代表：

| 旁路 | 证据 | 当前状态 | 工单 |
|---|---|---|---|
| QueryEngine 原直接 tool.call | 原 core/tool/QueryEngine.java#executeToolInternal；现由 core/action/GovernedToolExecutor.java#invokeFixedTool 承接 | P0-05 已迁移；执行期不再 fallback 到 ToolRegistry.get，叶调用位于受治理 facade 内 | 已完成；后续持久账本为 P3-02 |
| 旧 ToolExecutionPipeline 直接 tool.call | 原 core/tool/ToolExecutionPipeline.java#execute；现为固定 ToolSet + GovernedToolExecutor | legacy 写调用缺少 envelope 时 fail-closed；有 envelope 时进入 ActionGate | 本批已完成 facade 收口；canonical Run 迁移另列 |
| 文件工具/VFS 写入 | FileWriteTool、FileEditTool、HashlineEditTool → GovernedFileBackend | 已经要求 governed backend；路径、身份、摘要和审批由外层 ActionGate/Executor 绑定；其它 File/VFS 状态源仍未迁移 | P0-11-A（本批已完成） |
| App/工作流/动态工具直接调用 | user/bin/AiosAppManager、DynamicForgedTool、DeterministicExtractTool | ToolForge invokeForgedTool 已经通过 GovernedToolExecutor；其余 entry 仍是局部/实验路径 | P0-11-A/B/D |
| ProcessBuilder / 编译 / 沙箱 / RPA | 第 2 节 22 个精确 entry | 现有路径仍保留；未宣称已治理 | P0-11-B |
| MCP / Remote / Browser / 外部 HTTP | 第 4、6 节精确 entry | `McpTool#call`、`DynamicMcpTool#call`、`SyscallDispatcher#executeMcpTool` 与 `McpClientRegistry#callTool` 已接入显式 `GovernedMcpHttpTransport` 和 Action Ledger；`GovernedMcpHttpTransport#call` 是受治理固定 Tool 叶子；`ModalRestExecutor.execute` 兼容入口已 fail-closed，实际 HTTP 叶子收敛到 `GovernedModalRestExecutor` 的固定 Tool + `executeTransport`；其余 MCP/Remote/Browser 仍逐入口治理 | P0-11-C |

## 护栏验收证据

com.ouisani.aios.architecture.SideEffectArchitectureTest 包含三个断言：

1. 当前 src/main/java inventory 必须等于本文件对应的精确 allowlist；
2. scanner 根目录必须是源码树，且不得包含 target / vendor；
3. @TempDir 中临时加入 UnapprovedSideEffectFixture.java（含
   new ProcessBuilder(...)）时，故意与 allowlist 比对必须失败；fixture 删除后
   临时目录不存在。

这证明护栏能阻止新增旁路，但不证明任何现有旁路已经迁移。后续每迁移一个 entry，
必须同时提交对应测试、更新本文件和删除测试 allowlist 中的那一个精确 entry；
不得把整个包加入通配符，也不得通过排除失败测试伪造绿色状态。

## P0-11 默认产品组合复核（2026-08-22）

P0-11 的父 Epic 门禁针对默认产品组合，而不是把 P0-04 的全局历史 inventory
改写成“已全部治理”。`DefaultProductProfile` 对 `local`、`test`、`team` 只暴露
读操作工具；Shell、文件 mutation、交互、MCP、Remote、Browser、Snapshot、Migration、
外部网络和研究模块均不装配。`SyscallServer#startValidated`、
`AppGateway#attachTo(app, profile)`、`AiosShell#main` 的旧集成均有显式
`experimental` gate；AiosShell 的原生 Syscall、VFS 物理工作区和 dotenv 兼容路径也不在
默认 local 组合中。

因此 `DefaultProfileSideEffectArchitectureTest` 的默认 Profile bypass count 为 0，
但上文精确 inventory 中的 legacy entry 仍然保留，状态为实验/研究路径的
`OBSERVED` 或 `NOT PROVEN`，不应解读为已迁移。`CleanLocalStartupTest` 还验证了
local session 下 Mission/Run/VFS/Browser/MCP/Remote/App/Snapshot 路由未注册（404）。
只有真正把某个 legacy entry 接入 GovernedToolExecutor，或把它从默认组合移除并有上述
测试证据，才可以删除相应 allowlist entry。

## 2026-08-25 hardening delta

- `AppGateway.attachTo(Javalin)` is now a source-compatible **local** entry
  point. The old workflow, browser, MCP and remote route surface requires the
  explicit `attachExperimentalTo` opt-in; it is not silently selected by a
  missing profile.
- `SystemPromptBuilder#runGitCommandNative` invokes only the three fixed
  read-only Git argv forms (`branch`, `status`, `log`) and no longer passes a
  working-directory value through `bash -c`. The observation is injectable
  for deterministic tests and remains an inventory item because it is not an
  ActionEnvelope-backed tool execution.
- The server composition mounts the immutable P2 `PolicyVersion` bridge.
  Mission start and `ExecutorRouter` reject a Run that has no matching
  published canonical binding; the source-compatible constructors used by
  legacy tests and explicit adapters retain the old P1 read boundary and are
  not claimed as canonical. The old ResourceSpace PolicySet evaluator is still
  present for compatibility, so this does not close the whole policy migration.

The global inventory therefore remains non-empty and the product is not
claimed as 100% governed. The 2026-08-25 target regression still reports the
precise entries and verifies that no new entry was added by these changes.

## P2-10-A2A-LEGACY-SENDER-02：WorkflowEngine 任务 sender 边界（2026-08-26）

`WorkflowEngine#executeNode` 的旧 `TASK_ASSIGN` 发送已迁移为一个精确的 canonical 兼容叶子：

~~~text
WorkflowEngine#executeNode -> WorkflowTaskMessageSender#send
  -> AgentMessageService（Run/AgentInstance/Delegation/sequence 校验与持久消息）
  -> ArtifactEvidenceApplicationService（agentMessageId 反查证据）
  -> CanonicalTeamRegistryMessageGateway#deliverAcceptedTask（单向旧 Mailbox 投影）
~~~

发送前必须存在 `CanonicalExecutionContext` 和逐节点 `HandoffGrant`；缺少身份、Run、PlanVersion、
Delegation、Capability、ResourceSpace、RouteDecision 或 TTL 时 DENY，且在创建旧 Agent 之前拒绝。
四类兼容 Agent 使用 canonical `toAgentInstanceId` 作为运行时 Mailbox ID；投影层也拒绝任何
不相等的 legacy receiver。相同 messageId 的第二次发送不会再次投影。

## P2-10-LEGACY-POISON-PILL-CONTROL-01：WorkflowEngine 生命周期控制边界（2026-08-26）

任务回执后的生命周期控制现通过另一条精确边界执行：

~~~text
WorkflowEngine#executeNode -> WorkflowControlMessageSender#sendPoisonPill
  -> AgentMessageService（CONTROL/sequence/Run/AgentInstance/Delegation 校验与持久化）
  -> ArtifactEvidenceApplicationService（WORKFLOW_AGENT_TERMINATION 反查证据）
  -> CanonicalTeamRegistryMessageGateway#deliverAcceptedPoisonPill
  -> TeamRegistry#retireAfterCanonicalTermination（不再隐式发送第二枚 POISON_PILL）
~~~

终止原因是固定代码；缺少 control sender、canonical context、Evidence 或 projection claim 时
fail-closed。claim/accepted/failed 写入 `agent_message_audit`，已接受投影重复请求不重放，未完成
claim 返回 IN_DOUBT。`TeamRegistry#unregister` 仍是尚未迁移旧调用方的兼容入口，不代表
WorkflowEngine 的 POISON_PILL 仍有直接旁路。

P0-04 静态护栏新增的唯一精确条目为：

~~~text
NETWORK_WRITE  com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java#executeNode = 1
~~~

这里的 `NETWORK_WRITE` 是扫描器对 `.send(...)` 调用的保守分类，不代表 WorkflowEngine 直接
拥有 HTTP 能力；它要求该 canonical sender 边界持续存在。`WorkflowEngine#executeNode` 的条目
只有在真实迁移或从默认组合移除并有对应测试时才能删除，禁止用包通配或总数断言替代。

## 2026-08-27 FileMailbox canonical projection boundary

旧 `MailMessage` 文件 API 已经明确拒绝：`FileMailboxBackend#deliverToFs`、
`#readFromFs` 和 `#startWatching` 不再执行写入、读取或后台监听。跨进程文件投影只能由显式
canonical Envelope 适配器发起：

~~~text
AgentMessageService
  -> CanonicalFileMailboxProjectionRepository（SQLite v31 PENDING/PUBLISHED/CONSUMED/FAILED）
  -> FileMailboxBackend#writeCanonicalEnvelope
  -> FileMailboxBackend#readCanonicalEnvelopes
  -> durable consume claim
  -> consumer
  -> FileMailboxBackend#ackCanonicalEnvelope
~~~

发布必须先有已持久化且作用域一致的 AgentMessage；消费在调用 consumer 前先持久化 claim，
consumer 失败只标记 `FAILED`，不由 Watcher 或重启逻辑自动重放。跨作用域、冲突 messageId、
非 canonical 内容和 legacy API 都是拒绝。当前 P0-04 精确文件 mutation inventory 中的
FileMailbox 条目为：

~~~text
core/team/FileMailboxBackend.java#enable = 1
core/team/FileMailboxBackend.java#writeCanonicalEnvelope = 5
core/team/FileMailboxBackend.java#ackCanonicalEnvelope = 1
core/team/FileMailboxBackend.java#clearInbox = 1
~~~

`SideEffectArchitectureTest` 会扫描并锁定这些精确方法；没有把整个 team 包加入 allowlist，也
没有宣称其它 Mailbox、A2A、Process、MCP、Browser、Remote 或 VFS 旁路已迁移。两个独立 backend
实例共享临时文件根和 SQLite 的测试只证明持久边界；真实 OS/JVM 跨进程部署仍为 `NOT_PROVEN`。

### 2026-08-27 boundary delta

- `TeamManager#sendMessage` 的旧点对点/广播入口现在在任何 Registry/Mailbox 操作前拒绝，
  reason code 为 `TEAM_MESSAGE_CANONICAL_DELIVERY_REQUIRED`；`TeamTool` 的消息路径仍使用
  canonical `AgentMessageService`。
- `FileMailboxBackend#enable` 现在只创建显式注入的 `mailboxRoot`，避免测试/节点意外写入
  默认源码外路径。
- `FileMailboxCanonicalCrossProcessTest` 实际启动两个独立 Java 21 子 JVM，验证共享临时 SQLite
  ledger 对重建 transport 文件的 `CONSUMED` duplicate 防护。此项是 transport 证据，不是完整
  Agent 执行、自动恢复或跨机器 exactly-once 证明。

其它 AgentMailbox/A2A sender、Process/MCP/Browser/Remote/VFS 叶子仍保留在精确 inventory 中，
缺少 canonical context 时必须 DENY；全产品旁路数仍非零。

### 2026-09-01 canonical Run boundary / A2A legacy sender delta

真实 `ControlPlaneGatewayComposition` 现在把同一 composition 创建的
`ActionLedgerRepository` 与 `AdapterOperationLedgerRepository` 注入
`AdapterExecutionService`。Run 已完成路由后，服务从实际 adapter `ActionRequest` 生成并校验
canonical Action digest；高风险路径还必须消费同一 Run/Organization 的 Delegation、
PolicyDecision 和 ALLOW_ONCE Approval。真实 result 请求前先 claim durable Action，result
写回后再以作用域 JOIN 反查 action digest，并把 result/route/delegation/policy/approval
引用写入 operation Evidence link；任何 claim、operation 或 Evidence 写入失败都进入
`IN_DOUBT`/拒绝，不重试副作用。`LocalAlphaHeterogeneousE2ETest` 覆盖独立 Python HTTP
Executor 的真实文件结果，并直接从 Action Ledger、operation ledger 和 Evidence repository
反查这些引用。

本轮继续收口两个精确旧 A2A sender：

~~~text
A2aFederation#handleIncomingMessage / routeToLocal
  -> StructuredA2aMessageIngress（canonical AgentMessageEnvelope）
  -> AgentMessageService（Run/Organization/Delegation/sequence 校验）
  -> canonical mailbox projection

raw A2aFederation#bridgeToLocalAgent
  -> A2A_CANONICAL_CONTEXT_REQUIRED（0 次 TeamRegistry/Mailbox 投递）

A2aFederation#broadcastToLocalAgents
  -> StructuredA2aMessageIngress（只接受 canonical AgentMessageEnvelope）
  -> AgentMessageService（Run/Organization/AgentInstance/Delegation/sequence 校验）
  -> ArtifactEvidenceApplicationService（AgentMessage 反查 Evidence）
  -> CanonicalTeamRegistryMessageGateway（仅 SENT 后单向兼容投影）

raw A2aFederation#broadcastToLocalAgents
  -> A2A_CANONICAL_CONTEXT_REQUIRED（0 次 TeamRegistry 广播）
~~~

`A2aFederation#bridgeToLocalAgent` 仍保留为命名兼容边界，但现在只记录固定 reason code，
不再把无作用域 payload 投递到 `TeamRegistry`；即使显式打开旧兼容开关，
`TASK_DELEGATE` 也不能获得授权。结构化 payload 在进入该方法前由 canonical ingress 处理。
`A2aFederation#broadcastToLocalAgents` 不再直接调用 `TeamRegistry.broadcast`；结构化广播
先由 canonical message service 持久化并通过同一 composition 注入的 Evidence 服务写入可反查
的 `agent_message_id` 证据，随后才允许旧 mailbox projection。若消息缺少 canonical Run/
AgentInstance/Delegation 等作用域，或 Evidence 写入失败，则拒绝/保留 evidence gap，绝不
直接投递。广播是消息生命周期，不是 Tool Action；因此不会凭空 claim `ActionLedger`。若未来
某个 Run-originated 广播本身代表受管副作用，调用方必须先进入现有
`AdapterExecutionService`/`GovernedToolExecutor` 的真实 Action/Policy/Approval 边界，再用
Action/Evidence 反查；本入口不会从 A2A wire payload 伪造这些 ID。
其它旧 AgentMailbox/A2A sender 和 Process/MCP/Remote/Browser/VFS 叶子仍是未迁移项；本轮
没有扩大默认 Profile，也没有把全产品旁路宣称为已治理。

## P2-10-TEAMMANAGER-DELETE-CONTROL-01（2026-09-01）

`TeamManager#deleteTeam(String, String)` 的旧兼容签名现在在任何 TeamRegistry 查找或 Mailbox
投递前固定返回 `TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED`。真正的删除入口是
`deleteTeamWithCanonicalContext`，要求每个成员都有显式、不可变的 CONTROL/POISON_PILL
Envelope，并校验 requester、Run、AgentInstance 和 Delegation 作用域。

~~~text
TeamManager#deleteTeamWithCanonicalContext
  -> CanonicalTeamTerminationSender
  -> AgentMessageService（AgentMessage + timeline_events + transactional_outbox）
  -> ArtifactEvidenceApplicationService（agent_message_id/delegation_id 反查）
  -> durable projection claim（agent_message_audit）
  -> CanonicalTeamRegistryMessageGateway（单向旧 Mailbox projection）
~~~

Canonical projection 失败或 Evidence 缺失时团队状态不删除；已接受 projection 的重试从
`agent_message_audit` 读取并返回幂等结果，不再次投递或注销。其它旧 AgentMailbox/A2A sender
和 Process/MCP/Remote/Browser/VFS 叶子仍未收口，不能把本
切片解释为全产品治理完成。

## P2-10-TEAMMANAGER-SHUTDOWN-REQUEST-01（2026-09-01）

`TeamManager#requestShutdown(String, String, String)` 的旧兼容签名现在在任何 TeamRegistry
查找或 Mailbox 投递前固定返回 `TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED`。新的
`requestShutdownWithCanonicalContext` 只接受带 QUESTION/QuestionPayload、稳定
messageId、Organization/Run/Plan/AgentInstance/Delegation/sequence 的 canonical envelope，
并将请求投递到已验证的 team lead。

~~~text
TeamManager#requestShutdownWithCanonicalContext
  -> CanonicalTeamShutdownRequestSender
  -> AgentMessageService（AgentMessage + timeline_events + transactional_outbox）
  -> ArtifactEvidenceApplicationService（agent_message_id/delegation_id 反查）
  -> durable projection claim（agent_message_audit）
  -> CanonicalTeamRegistryMessageGateway（单向旧 QUESTION projection）
~~~

Evidence 或 canonical message 写入失败时不执行旧投影；投影失败先写 FAILED 并返回
`TEAM_SHUTDOWN_PROJECTION_IN_DOUBT`，重建 sender 不会自动重投。已接受请求由 durable audit
claim 返回幂等结果；`TeamTool#shutdown_request` 已改为从 `ToolMessageContext` 构造 envelope
并调用新入口。

## P2-10-TEAMMANAGER-SHUTDOWN-APPROVAL-01（2026-09-01）

`TeamManager#approveShutdown(String, String)` 的旧兼容签名现在在任何 TeamRegistry、Mailbox
或团队状态删除前固定返回 `TEAM_SHUTDOWN_APPROVAL_CANONICAL_CONTEXT_REQUIRED`。新的
`approveShutdownWithCanonicalContext` 只接受一个已持久化的 QUESTION messageId 和 lead 发出的
ANSWER/`ALLOW_ONCE` envelope；它校验请求的因果关系、Organization/Run/Plan/AgentInstance、
lead 身份和 Delegation 作用域。

~~~text
TeamManager#approveShutdownWithCanonicalContext
  -> CanonicalTeamShutdownApprovalSender
  -> AgentMessageService（approval Answer + timeline_events + transactional_outbox）
  -> ArtifactEvidenceApplicationService（agent_message_id/delegation_id 反查）
  -> durable projection claim（agent_message_audit）
  -> CanonicalTeamRegistryMessageGateway（单向旧 ANSWER projection）
  -> CanonicalTeamTerminationSender（派生的有界 CONTROL/POISON_PILL envelope）
~~~

终止消息 ID 由 approval messageId 与目标的稳定摘要确定性派生，仍经过同一消息、Evidence 和
兼容投影 ledger；重复审批不会重复回复或 POISON_PILL。缺少原始请求、非 lead、非
`ALLOW_ONCE`、错误 causation/scope、Evidence 缺失或投影/终止不确定时，团队不被删除且不
自动重放。此处是 Team 控制消息边界，不创建第二套 Action Approval 生命周期，也不伪造
PolicyDecision/Approval ID。

## P2-10-TEAMMANAGER-SHUTDOWN-REJECTION-01（2026-09-01）

`TeamManager#rejectShutdown(String, String, String)` 的旧兼容签名现在在任何 TeamRegistry
或 Mailbox 访问前固定返回 `TEAM_SHUTDOWN_REJECTION_CANONICAL_CONTEXT_REQUIRED`。新的
`rejectShutdownWithCanonicalContext` 只接受已持久化的 QUESTION messageId，以及 lead 发出、
以该请求为 causation 的 ANSWER/`DENY` envelope；它校验 Organization/Run/Plan/AgentInstance、
lead 身份、Delegation 和消息 sequence 作用域。

~~~text
TeamManager#rejectShutdownWithCanonicalContext
  -> CanonicalTeamShutdownRejectionSender
  -> AgentMessageService（DENY Answer + timeline_events + transactional_outbox）
  -> ArtifactEvidenceApplicationService（agent_message_id/delegation_id 反查）
  -> durable projection claim（agent_message_audit）
  -> CanonicalTeamRegistryMessageGateway（单向旧 ANSWER projection）
~~~

拒绝决策不删除团队，也不触发 POISON_PILL；重复拒绝从 durable claim 返回幂等结果，不再次
投影。缺少请求、错误因果/身份/作用域、冲突决策、Evidence 缺失或投影失败均保持
fail-closed；投影失败标记 `TEAM_SHUTDOWN_REJECTION_PROJECTION_IN_DOUBT`，不会自动重放。
该控制消息不伪造 Action Ledger、PolicyDecision 或 Approval ID；其它旧 AgentMailbox/A2A
sender 和 Process/MCP/Remote/Browser/VFS 叶子仍未收口。

## P3-02-LEGACY-PROCESS-SECURITYSCAN-01（2026-09-01，历史边界）

`SecurityScanTool#call` 是实验/攻击性模块中的 Process/Docker 执行叶子。它现在只接受
`GovernedToolExecutor` 在 ActionGate（以及已配置的 Durable Action Ledger claim）成功之后注入的
`GovernedExecutionToken`；token 必须匹配当前 `ActionEnvelope` 的 `actionId` 与 `actionDigest`，并且
只能消费一次。无 token、错误 token 或重复消费在任何 `ProcessBuilder` 创建之前返回
`security_scan_requires_governed_executor`，不启动 Docker、不扫描目标、不访问网络。

~~~text
SecurityScanTool#call
  -> GovernedToolExecutor (identity/delegation/policy/ActionGate/approval/digest)
  -> optional Durable Action Ledger claim
  -> one-shot GovernedExecutionToken
  -> SecurityScanTool ProcessBuilder/Docker leaf
~~~

本切片的生产实现收口了直接 Process 旁路的 fail-closed 入口；`SecurityScanTool` 的实际 Docker
执行尚未在测试中运行，因此不能把该工具标为完整 GOVERNED、RECOVERABLE 或真实 Provider/Remote
通过。边界测试使用内存 probe 和既有临时 SQLite Durable Ledger 回归，不连接 Docker、网络、LLM
或 Provider。Evidence 反查仍由 GovernedToolExecutor 的既有 Action Ledger/Audit 边界负责；本切片
没有伪造缺失的 Action/Policy/Approval/Evidence 记录。

历史记录中的静态点曾记为 `SecurityScanTool#call`；后续精确切片已把实际 ProcessBuilder 移到
`SecurityScanTool#startDockerScanProcess`，当前 allowlist 以该叶子为准。其它 Process、MCP、
Remote、Browser、VFS 和真实 Provider 成本入口仍需逐项迁移。

## P2-10-TEAMREGISTRY-UNREGISTER-01（2026-09-01）

`TeamRegistry#unregister` 原先在 registry 查找后直接构造并投递旧 `POISON_PILL`，没有
Organization/Run/AgentInstance/Delegation、事件账本或 Evidence。该兼容签名现在在查找 registry
之前固定返回 `TEAM_UNREGISTER_CANONICAL_CONTEXT_REQUIRED`，不会移除 Agent，也不会写 mailbox。

唯一允许的兼容清理是 `TeamRegistry#retireAfterCanonicalTermination`，它只能由
`CanonicalTeamRegistryMessageGateway` 在 canonical CONTROL/POISON_PILL 已由
`AgentMessageService`、Timeline/outbox、Evidence 和 durable projection claim 接受后调用，且不再
生成第二个 POISON_PILL。该切片未改变其它 TeamManager、FileMailbox、A2A sender 或副作用叶子。

边界测试验证旧调用在任何 mailbox 副作用前拒绝、注册项保持在线且 mailbox 为空；A2A 边界和
canonical termination 回归改用无信号的 canonical cleanup。它不代表 TeamRegistry 全部生命周期
已持久化，也不代表其它 AgentMailbox/A2A/Process/MCP/Remote/Browser/VFS 入口已治理。

## P2-10-TEAMREGISTRY-DISPATCH-01（2026-09-01）

`TeamRegistry#dispatch(MailMessage)` 与 `#broadcast(...)` 是旧的进程内 Mailbox 路由旁路。它们
现在在 registry/mailbox 查找或广播遍历前固定拒绝：

~~~text
TeamRegistry#dispatch / #broadcast
  -> TEAM_DISPATCH_CANONICAL_CONTEXT_REQUIRED /
     TEAM_BROADCAST_CANONICAL_CONTEXT_REQUIRED
~~~

canonical 路径为：

~~~text
AgentMessageService（已接受的 AgentMessage + Timeline/outbox/Evidence）
  -> CanonicalTeamRegistryMessageGateway
  -> TeamRegistry#dispatchAfterCanonicalProjection
     (CanonicalProjection: messageId/orgId/runId/sourceAgentInstanceId/sequence)
  -> online mailbox delivery 或带相同 projection 上下文的 offline pending
~~~

`dispatchAfterCanonicalProjection` 会校验来源与 MailMessage sender 一致、目标非空且不是自身；
注册接收者时再次校验目标后才投递。Gateway 的 `dispatchAccepted` 返回 false 时，投影结果为
`LEGACY_DISPATCH_CONTEXT_REJECTED`，不会回退调用裸 `dispatch`。`TeamRegistryDispatchCanonicalBoundaryTest`
与 `CanonicalTeamRegistryMessageGatewayTest` 覆盖旧入口零写入、offline pending、来源不匹配和
投影失败；本切片没有扩展 P0-04 的包级 allowlist，也没有把 Mailbox 变成持久事实源。

影响：`HeartbeatScheduler` 仍调用旧 `TeamRegistry#dispatch`，因此现在按 fail-closed 处理并由
现有错误路径记录失败；Heartbeat 的 canonical Run/identity context 另行迁移。其余
AgentMailbox/A2A、Process/MCP/Remote/Browser/VFS 与真实 Provider 成本入口继续是
`NOT_PROVEN`。

## P3-02-LEGACY-BROWSER-VFS-CHROME-BRIDGE-01（2026-09-02）

`ChromeBridgeNode#write` 原先是 Browser/VFS 的裸 WebSocket 写入叶子。旧签名现在在任何
session、计数器或命令处理前固定返回 `governance_context_required`；实际发送只允许经过
一次性 `GovernedExecutionToken`：

~~~text
BrowserTool command
  -> ToolContext.governedExecutionToken
  -> ChromeBridgeNode#writeGoverned
  -> ChromeBridgeNode#writeAfterGovernance
  -> session.wsContext.send
~~~

`BrowserTool` 的会发送命令均显式传递 `ToolContext`，缺少或重复消费 token 会被拒绝；
`ChromeBridgeCanonicalBoundaryTest` 验证旧入口零写入、空 token 拒绝和 token 单次消费。
静态 allowlist 只将真实网络写入点从 `#write` 精确移动到 `#writeAfterGovernance`，没有
扩大到包级豁免。测试没有连接浏览器扩展或公网，因此仅证明本地边界，不宣称真实 Browser
Connector 已达到 GOVERNED。

`BrowserWorkspaceManager#navigate` 等仍使用旧入口的调用方现在安全地失败关闭，但尚未
携带完整 canonical Action/Policy/Approval/Evidence context；其它 Browser/VFS、A2A、
Process/MCP/Remote 入口及真实 Provider 成本仍为 `NOT_PROVEN`。
## P3-02-LEGACY-VFS-HTTPNODE-01（2026-09-02）

`HttpNode#write` 的旧 VFS HTTP 写入签名现在在解析 payload 或创建请求前固定拒绝，实际
HTTP 请求只由 `writeGoverned(payload, GovernedExecutionToken)` 进入私有
`writeAfterGovernance`。URL 日志去掉 query/fragment，避免把 token 或敏感参数写入日志。
`HttpNodeCanonicalBoundaryTest` 验证旧入口、空 token、重复 token 和缺失 URL 均不发请求；
allowlist 精确从 `#write` 移到 `#writeAfterGovernance`。该测试没有公网请求，完整 VFS
调用方和真实 HTTP 治理仍为 `NOT_PROVEN`。

## P3-02-LEGACY-VFS-WEBSOCKETNODE-01（2026-09-02）

`WebSocketNode#write` 的旧通用 VFS 签名现在固定拒绝；`writeGoverned` 只在一次性 token
和活动连接同时成立时调用真实 `wsContext.send`。断线帧不再进入队列，重连也不自动 drain，
因此旧授权不会被异步重放。`WebSocketNodeCanonicalBoundaryTest` 验证裸写、空 token、
断线和重复 token 均为零发送/零排队；静态 allowlist 只登记 `#writeAfterGovernance`。

## P3-02-LEGACY-REMOTE-VFS-DEVICE-WRITE-01（2026-09-02）

`RemoteDeviceMountNode#write` 旧 `sys_write` 签名现在在远程发送/离线缓冲前固定拒绝；
`writeGoverned` 只允许带一次性 token 的活动设备发送，断线数据不再等待重连自动重放。
`RemoteDeviceMountNodeCanonicalBoundaryTest` 验证旧写、空 token、离线和重复 token 无发送、
无缓冲；静态 allowlist 将 `#write`/`#drainSendQueue` 精确收口到 `#writeAfterGovernance`。
这不是远程设备信任锚或真实跨进程执行证明，完整 Remote/A2A/VFS 路由仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-01（2026-09-02）

| 入口 | 当前状态 | 治理边界与证据 |
|---|---|---|
| `DesktopNotifyNode#write` → `#writeGoverned` → `#writeAfterGovernance` → `#execCommandAfterGovernance` | PASS（精确 Process 通知叶子；ProcessBuilder 后续已下沉） | 旧 VFS 写入在解析 payload、计数器和宿主进程前固定拒绝；治理路径要求一次性 `GovernedExecutionToken`，重复/缺失 token 和坏 payload 均拒绝。`DesktopNotifyNodeCanonicalBoundaryTest` 3 tests、`SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests、`GovernedToolExecutorTest` 4 tests、`GovernedToolExecutorDurableLedgerTest` 5 tests 于 2026-09-02 09:09:10（Java 21）全部通过；默认产品旁路计数为 0。该历史 allowlist 曾登记 `#execCommandAfterGovernance` 与其受保护的 `#writeAfterGovernance` 发送点，后续由 `P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01` 收口为精确 `#startNativeProcess`。 |

生产默认构造器仍连接真实平台通知实现；测试通过注入本地 recording sender，未启动 PowerShell/
`notify-send`/`osascript`，未访问网络、LLM 或 Provider。因此本切片证明的是精确 raw Process/VFS
边界，不是完整桌面通知调用方的 canonical Action/Policy/Approval/Evidence 反查，也不是真实
跨平台通知证明。`HeartbeatScheduler`、其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS
入口及真实 Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P2-10-AGENT-MAILBOX-DELIVERY-01（2026-09-02）

`AgentMailbox#deliver` 是旧进程内消息入队叶子。它现在在任何队列、峰值计数或 telemetry
事件之前固定返回 `AGENT_MAILBOX_CANONICAL_CONTEXT_REQUIRED`；只有
`deliverCanonical(MailMessage, CanonicalDelivery)` 接受包含 messageId、organizationId、runId、
sourceAgentInstanceId、receiverId 和正 sequence 的不可变 projection，且 sender/receiver 与
邮箱所有者一致时才入队。

~~~text
AgentMessageService / canonical ingress
  -> accepted Envelope + durable claim
  -> LegacyAgentMailboxProjection or CanonicalTeamRegistryMessageGateway
  -> AgentMailbox#deliverCanonical
  -> legacy BlockingQueue compatibility view
~~~

`TeamRegistry` 和 `LegacyAgentMailboxProjection` 已改为传递该 projection；裸 mailbox 投递不再有
生产调用方。`AgentMailboxCanonicalBoundaryTest` 4 tests、`LegacyAgentMailboxProjectionTest` 1、
`TeamRegistryDispatchCanonicalBoundaryTest` 3、`CanonicalTeamRegistryMessageGatewayTest` 4、
`HeartbeatSchedulerCanonicalBoundaryTest` 4、`SideEffectArchitectureTest` 3、
`DefaultProfileSideEffectArchitectureTest` 2 于 2026-09-02 09:30:22（Java 21）通过，共 21 tests，
0 failure/error/skipped，默认产品旁路仍为 0。测试仅使用内存 mailbox、canonical DTO 和既有
架构扫描，不启动 Agent、Provider、网络或跨进程真实服务。

该 PASS 是兼容 mailbox 叶子的 fail-closed 及 projection 边界证明，不是所有旧 sender 都完成
canonical 迁移；canonical Envelope 的身份、委派、Policy、Approval、Action 和 Evidence 仍必须
由上游服务提供。其它 FileMailbox/A2A/AgentMailbox sender、Process/MCP/Remote/Browser/VFS
入口以及真实 Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P2-10-HEARTBEAT-CANONICAL-SENDER-01（2026-09-02）

`HeartbeatScheduler#executeHeartbeat` 原先直接构造旧 `MailMessage` 并调用
`TeamRegistry#dispatch`。由于 scheduler 自身没有 Organization/Run/AgentInstance/Delegation
事实，继续投递会制造无法反查的身份链；该精确 sender 现在改为显式的
`CanonicalHeartbeatDispatcher` 注入边界：

~~~text
HeartbeatScheduler#executeHeartbeat
  -> CanonicalHeartbeatDispatcher
  -> canonical AgentMessage/Timeline/outbox/Evidence composition（由宿主安装）
~~~

未安装 dispatcher 时固定返回 `HEARTBEAT_CANONICAL_CONTEXT_REQUIRED`，在 mailbox/registry 写入前
拒绝，并走终止失败路径，不重试、不构造裸 `MailMessage`。dispatcher 返回值和 reason code 经过
结构化校验，异常/空返回不会被解释为成功。已安装 dispatcher 必须自行完成 canonical
Organization/Run/AgentInstance/Delegation/sequence 校验和持久 Evidence，再交给兼容投影；本切片
没有凭空创建这些事实。

`HeartbeatSchedulerCanonicalBoundaryTest` 4 tests、`TeamRegistryDispatchCanonicalBoundaryTest`
3 tests、`SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests、
`GovernedToolExecutorDurableLedgerTest` 5 tests 于 2026-09-02 09:21:57（Java 21）通过，合计
17 tests、0 failure/error/skipped，默认产品旁路为 0。测试仅使用内存 dispatcher 和源码边界扫描，
没有启动真实 Agent、Provider、网络或宿主进程。

状态边界：本切片是旧 Heartbeat sender 的 fail-closed/显式注入收口，不是生产 Heartbeat
canonical composition 已完整接入的证明；当前默认 composition 仍不安装缺少上下文的 dispatcher。
其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/VFS 入口及真实 Provider
usage/cost/budget 继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-CLOSE-WINDOW-01（2026-09-02）

`HostRpaManager#closeWindow(SecurityToken,String)` 是精确的桌面/Process 兼容叶子。旧入口现在
在任何宿主命令前固定返回拒绝；`executeCloseWindowCommandAfterGovernance` 只负责受治理后的
固定命令等待，实际 `ProcessBuilder`/`wmctrl` 创建位于
`startNativeProcess`，并由 `closeWindowGoverned` 在既有 SYS_ADMIN 检查和
一次性 `GovernedExecutionToken` 消费成功后调用。`ComputerUseTool` 只把 `ToolContext` 中已有的
治理 marker 传入该方法，没有新增 token、全局放行或硬编码凭据。

~~~text
ComputerUseTool#handleCloseWindow
   -> HostRpaManager#closeWindowGoverned
   -> GovernedExecutionToken.consume (one-shot)
   -> HostRpaManager#executeCloseWindowCommandAfterGovernance
   -> HostRpaManager#startNativeProcess
   -> wmctrl
~~~

`HostRpaManagerCanonicalBoundaryTest` 使用注入 recording sender 和禁用 AWT 的构造器，证明裸旧
入口、缺失/重复治理 marker、空标题和非 SYS_ADMIN 身份均不会触发宿主命令；不启动桌面、网络、
LLM 或真实 Provider。该测试与 AgentMailbox/Heartbeat/架构回归共 25 tests，于 2026-09-02
09:41:32（Java 21）通过；随后 `P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01` 将唯一
`ProcessBuilder` 点下沉到 `HostRpaManager#startNativeProcess`，当前 `SideEffectArchitectureTest`
只接受该精确 Process 点，默认 Profile 旁路为 0。

该 PASS 只覆盖 `closeWindow` 这一条精确叶子，不代表 `listWindows`、`activateWindow`、
`minimizeWindow`、`maximizeWindow`、键鼠/剪贴板或其它 Browser/RPA 入口已迁移；完整 caller 的
Organization/Run/Agent/Delegation/Policy/Approval/Action/Result Evidence 反查仍须由上游
canonical boundary 提供。其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口及真实
Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-WINDOW-01（2026-09-02）

`HostRpaManager#maximizeWindow(SecurityToken,String)` 现在在宿主命令前固定拒绝；
`maximizeWindowGoverned` 要求既有 SYS_ADMIN 身份并消费一次性 `GovernedExecutionToken`；
本历史切片只确认 `wmctrl` 从 `executeMaximizeWindowCommandAfterGovernance` 进入，后续
`P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01` 又将 ProcessBuilder 创建下沉到共享的
`startNativeProcess`。`ComputerUseTool` 传递 `ToolContext` 中的治理 marker，不创建新凭据或放宽权限。

`HostRpaManagerCanonicalBoundaryTest` 的 recording sender 覆盖旧入口、缺失 marker，并与其它
RPA 叶子、治理执行器、架构和默认 Profile 回归共 26 tests，于 2026-09-02 10:02:33（Java 21）
通过，默认 Profile 旁路为 0。当时的 allowlist 曾精确登记
`HostRpaManager#executeMaximizeWindowCommandAfterGovernance` Process 点；该项随后由
`P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01` 收口为共享 native starter；测试不启动桌面、
网络、LLM 或真实 Provider。

该 PASS 只覆盖 `maximizeWindow` 叶子；键鼠/剪贴板和其它 Browser/RPA、Process/MCP/Remote/VFS/
A2A/AgentMailbox 入口及完整 caller Evidence 反查仍未证明。真实 Provider usage/cost/budget
继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-WINDOW-01（2026-09-02）

`HostRpaManager#activateWindow(SecurityToken,String)` 现在与 `closeWindow` 使用同一显式治理
边界。旧入口在任何 `wmctrl`/`xdotool` 前固定拒绝；`activateWindowGoverned` 要求既有 SYS_ADMIN
身份并消费一次性 `GovernedExecutionToken`，实际两种宿主命令只在
`executeActivateWindowCommandAfterGovernance` 中编排，原生进程创建已由后续叶子切片下沉到
`startNativeProcess`。`ComputerUseTool` 通过 `ToolContext` 传递
已有 marker，不创建新凭据或放行路径。

~~~text
ComputerUseTool#handleActivateWindow
   -> HostRpaManager#activateWindowGoverned
   -> GovernedExecutionToken.consume (one-shot)
   -> HostRpaManager#executeActivateWindowCommandAfterGovernance
   -> HostRpaManager#startNativeProcess
   -> wmctrl / xdotool
~~~

`HostRpaManagerCanonicalBoundaryTest` 使用 recording sender 和禁用 AWT 的构造器，覆盖旧入口、
缺失/重复 marker、空标题及此前 close-window 的非 SYS_ADMIN 拒绝；与受治理执行器、架构和默认
Profile 回归共 20 tests，于 2026-09-02 09:47:51（Java 21）通过，默认 Profile 旁路为 0。该
测试不启动桌面、网络、LLM 或真实 Provider。allowlist 仅保留精确的
`HostRpaManager#startNativeProcess` Process 点；`P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01`
补充了该路径的 Durable Action Ledger 重启回放和 Evidence 反查。

该 PASS 只覆盖 `activateWindow` 叶子；`listWindows`、`minimizeWindow`、`maximizeWindow`、键鼠、
剪贴板及其它 Browser/RPA 入口仍未迁移，完整 caller 的 Organization/Run/Agent/Delegation/
Policy/Approval/Action/Result Evidence 反查也未由本切片证明。其它 A2A/AgentMailbox、
Process/MCP/Remote/Browser/VFS 入口和真实 Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-WINDOW-01（2026-09-02）

`HostRpaManager#minimizeWindow(SecurityToken,String)` 现在在宿主命令前固定拒绝；
`minimizeWindowGoverned` 要求既有 SYS_ADMIN 身份并消费一次性 `GovernedExecutionToken`；
本历史切片只确认 `xdotool` 从 `executeMinimizeWindowCommandAfterGovernance` 进入，后续
`P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01` 又将 ProcessBuilder 创建下沉到共享的
`startNativeProcess`。`ComputerUseTool` 传递 `ToolContext` 中的治理 marker，不创建新凭据或放宽权限。

`HostRpaManagerCanonicalBoundaryTest` 的 recording sender 覆盖旧入口、缺失 marker，并与其它
RPA 叶子、治理执行器、架构和默认 Profile 回归共 24 tests，于 2026-09-02 09:57:43（Java 21）
通过，默认 Profile 旁路为 0。当时的 allowlist 曾精确登记
`HostRpaManager#executeMinimizeWindowCommandAfterGovernance` Process 点；该项随后由
`P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01` 收口为共享 native starter；测试不启动桌面、
网络、LLM 或真实 Provider。

该 PASS 只覆盖 `minimizeWindow` 叶子；`maximizeWindow`、键鼠/剪贴板和其它 Browser/RPA、
Process/MCP/Remote/VFS/A2A/AgentMailbox 入口及完整 caller Evidence 反查仍未证明。真实
Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-LIST-WINDOWS-01（2026-09-02）

`HostRpaManager#listWindows(SecurityToken)` 也不再允许凭宿主 SYS_ADMIN token 启动
`wmctrl`/`xdotool`。旧查询入口返回结构化原因文本；`listWindowsGoverned` 在 SYS_ADMIN 和一次性
`GovernedExecutionToken` 均通过后，才调用 `executeListWindowsCommandAfterGovernance`。窗口标题
仍作为宿主数据返回，未写日志或凭空写 Evidence。

`ComputerUseTool#handleListWindows` 只传递 `ToolContext` 中的已有治理 marker。边界测试注入
recording list sender，证明旧入口和缺失 marker 不启动命令；与治理执行器、架构和默认 Profile
回归共 22 tests，于 2026-09-02 09:52:05（Java 21）通过，默认 Profile 旁路为 0。该历史
allowlist 后续由 `P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01` 收束为精确的
`HostRpaManager#startNativeProcess`，不再登记 `executeListWindowsCommandAfterGovernance` 的
两个直接 ProcessBuilder 点。

该 PASS 只覆盖窗口列表叶子；`minimizeWindow`、`maximizeWindow`、键鼠/剪贴板以及其它
Browser/RPA、Process/MCP/Remote/VFS/A2A/AgentMailbox 入口的完整治理和 caller Evidence 反查
仍未证明。真实 Provider usage/cost/budget 继续 `NOT_PROVEN`，测试未启动桌面、网络、LLM 或
真实 Provider。

## P3-02-LEGACY-REMOTE-SESSION-SEND-01（2026-09-02）

`RemoteSessionManager#sendMessage(String)` 现在在任何 transport 写入前固定拒绝，并记录不含消息
正文的 `canonical_context_required` 弃用告警。远程消息只能从 `sendMessageGoverned` 进入；该入口
要求不可变的 `RemoteMessageContext`，包含 message/event、Organization/Run、源 Agent、Delegation、
sequence 和 trace 标识。实际发送由应用组合时注入的 `CanonicalRemoteMessageSender` 负责，sender
必须在 transport 写入前完成授权、持久 event ledger claim 和 Evidence 写入；RemoteSessionManager
本身不创建身份或绕过该边界。

`RemoteSessionManagerCanonicalBoundaryTest` 使用 recording transport/sender 覆盖旧入口不发包、
缺少 canonical sender、完整上下文传递、非法 ID/sequence 和来源扫描；与 A2A remote ingress、
structured remote sender、架构及默认 Profile 回归共 21 tests，于 2026-09-02 10:11:54（Java 21）
通过，默认 Profile 旁路为 0。测试没有连接真实远程节点、网络、LLM 或 Provider；生产受治理叶子
仍会调用注入的真实 transport，但本切片未取得外部 Remote 执行证据。

该 PASS 只覆盖 `RemoteSessionManager#sendMessage` 精确旧 Remote 发送入口；旧
`respondToPermission(PermissionResponse)` 仍仅保留 fail-closed 兼容行为，完整 canonical 调用方
投影尚未接入。其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口与 caller Evidence
反查，以及真实 Provider usage/cost/budget，继续 `NOT_PROVEN`。allowlist 只登记精确的
`RemoteSessionManager#sendMessageGoverned` NETWORK_WRITE 点，没有包级豁免。

## P3-02-LEGACY-MCP-STDIO-PROCESS-START-01（2026-09-02）

`McpStdioTransport#start(List<String>, Consumer)` 现在在任何进程创建前固定拒绝，避免旧调用方
凭命令列表直接开启 MCP 子进程。受治理入口 `startGoverned` 要求不可变的
`CanonicalProcessStartContext`，其中包含 Action、一次性 `GovernedExecutionToken`、server/event
标识、稳定 command digest 以及 Organization/Run/Agent/Delegation/Policy/Approval/Result 的
Evidence context；缺少 boundary、身份不匹配、digest 变化、重复 token 或拒绝结果均不启动进程。

~~~text
McpClient#connectGoverned
  -> McpStdioTransport#startGoverned
  -> DurableMcpProcessStartBoundary#claim (Action Ledger + Evidence)
  -> McpStdioTransport#startNativeProcess
  -> McpClient#performHandshake
~~~

真实 `ProcessBuilder` 仅保留在精确的 `startNativeProcess` 叶子；应用组合必须注入
`DurableMcpProcessStartBoundary`，由 Action Ledger claim/replay/in-doubt 与
`AdapterExecutionEvidenceRepository` 记录执行反查。重复 action 只返回 ledger replay，不再次创建
进程；MCP 命令正文不进入日志或错误正文。

`McpStdioTransportCanonicalBoundaryTest` 使用 fake `Process`/recording starter，覆盖旧入口、缺失
boundary、完整上下文、digest 变化和重复 action；与 `SideEffectArchitectureTest`、
`DefaultProfileSideEffectArchitectureTest` 共 3 个测试类通过，2026-09-02 10:29（Java 21），
默认 Profile 旁路为 0。测试不启动真实 MCP、网络、LLM 或 Provider。

该 PASS 只覆盖 stdio 进程启动叶子，不代表其它 MCP HTTP/工具、A2A/AgentMailbox、Process、
Remote、Browser/VFS caller 已全部治理；真实外部 MCP 和 Provider usage/cost/budget 仍为
`NOT_PROVEN`。`TeamManager#approveShutdown` 的 canonical approval sender 已在前序切片完成。

## P3-02-LEGACY-MCP-CLIENT-REQUEST-01（2026-09-02）

`McpClient#request("tools/call", ...)` 现在在创建 pending request 或触碰 transport 之前固定拒绝，
因此旧的通用 MCP 请求入口不能把 JSON-RPC 工具调用伪装成普通控制请求。`McpStdioTransport#send`
对 `tools/call` 也固定拒绝；握手与 `tools/list` 等控制/发现请求仍保留兼容路径。受治理路径由
`McpClient#requestGoverned` 接收固定的 `GovernedExecutionToken` 和
`McpToolExecutionContext`，校验 Action、Evidence、server/target/tool 一致性后，才进入既有
`GovernedMcpHttpTransport` 或 `McpStdioTransport#sendGoverned`；一次性 marker 的消费和结果
写回仍由受治理工具/Action Ledger 边界负责。

~~~text
McpTool/GovernedMcpHttpTransport
  -> McpClient#requestGoverned
  -> McpClient#sendRequest
  -> McpHttpTransport#sendGoverned / McpStdioTransport#sendGoverned
~~~

静态护栏只保留精确的 `McpClient#sendRequest` 两个网络 transport 点；没有包级豁免，也没有
`MCP_TOOL_CALL` 旁路。`McpClientCanonicalBoundaryTest`、`GovernedMcpHttpTransportTest`、
`McpStdioTransportCanonicalBoundaryTest`、`SideEffectArchitectureTest` 和
`DefaultProfileSideEffectArchitectureTest` 共 34 tests、0 failure/error/skipped、BUILD SUCCESS
（Java 21，2026-09-02）；默认 Profile 旁路仍为 0。测试使用 recording transport/fake Process，
不访问真实 MCP、网络、LLM 或 Provider。

该 PASS 只覆盖通用 MCP client 的工具调用 seam；其它 MCP/HTTP、A2A/AgentMailbox、Process、
Remote、Browser/VFS 入口和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。
`TeamManager#approveShutdown` 的 canonical approval sender 已在前序切片完成。

## P3-02-LEGACY-PROCESS-SECURITYSCAN-02（2026-09-02）

本切片把实验性 `SecurityScanTool#call` 中的原生 ProcessBuilder 移到一个精确、可注入的叶子：
`SecurityScanTool#startDockerScanProcess`。`call` 仍是唯一的工具边界，先要求由
`GovernedToolExecutor` 在 ActionGate（及可用时 Durable Action Ledger claim）之后注入并消费一次性
`GovernedExecutionToken`，然后才调用该 Process starter。默认构造器使用真实 ProcessBuilder，测试构造器
只能注入本地 recording starter；默认产品 Profile 不装配此攻击性实验工具。

~~~text
SecurityScanTool#call
  -> GovernedToolExecutor（identity/policy/approval/digest/ledger）
  -> one-shot GovernedExecutionToken
  -> SecurityScanTool#startDockerScanProcess（唯一 ProcessBuilder 叶子）
~~~

`SecurityScanToolCanonicalBoundaryTest` 证明裸调用不会触达 starter；受治理调用只能使用注入的固定
命令；同一 Action 在新 `GovernedToolExecutor`/SQLite composition 下从 Action Ledger 回放结果，
不会再次启动 Docker，并可按 organization/run/action 反查 executor、agent、delegation、policy 和
approval 引用。测试使用 fake `Process`、临时 SQLite 和 recording starter，不启动 Docker、访问网络、
真实 Provider 或 LLM。该测试与 `GovernedToolExecutorTest`、`GovernedToolExecutorDurableLedgerTest`、
`SideEffectArchitectureTest`、`DefaultProfileSideEffectArchitectureTest` 共 18 tests 于 2026-09-02
11:01（Java 21）通过，默认 Profile 旁路为 0。

当前 `PROCESS_START` allowlist 只登记精确的
`com/ouisani/aios/core/tool/SecurityScanTool.java#startDockerScanProcess`，没有包级豁免；本切片
没有伪造完整 Adapter Evidence facts。实际 Docker 扫描、其它 Process/MCP/Remote/Browser/VFS/A2A/
AgentMailbox 入口、真实 Provider cost/budget、跨 JVM exactly-once 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-LSP-START-01（2026-09-02）

本切片把旧 `LspManager#startServer` 的原生进程创建移到精确的
`LspManager#startNativeProcess` 叶子。旧入口现在固定返回拒绝，不再在缺少 canonical
`ActionEnvelope`、`GovernedExecutionToken` 和完整 Organization/Run/Node/Agent 身份时创建
LSP 进程。受治理调用使用固定的语言到命令映射，不接受调用方注入任意可执行文件；工作区必须
是现有目录，Action target、参数和 digest 必须精确匹配。

~~~text
LspManager#startServer（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> LspManager#startServerGoverned
  -> one-shot GovernedExecutionToken
  -> LspManager#startNativeProcess（唯一 ProcessBuilder 叶子）
~~~

`LspManagerCanonicalBoundaryTest` 覆盖裸入口、缺少令牌、授权后注入 starter、参数 digest
漂移和新 `ActionLedgerRepository` 下的重启回放；Ledger 可按 organization/run/node/agent/
executor/delegation/policy/approval 反查，并保留 `resultRef`。本轮命令
`mvn -q "-Dtest=LspManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
在 2026-09-02 20:49（Java 21）通过：5 个 LSP 测试、架构测试和默认 Profile 测试均无
failure/error/skipped；默认 Profile 旁路仍为 0。测试使用 fake `Process` 与 recording
starter，不启动真实 LSP、访问网络、调用 LLM、Docker 或 Provider。

本次 `PROCESS_START` allowlist 已从精确的
`com/ouisani/aios/core/lsp/LspManager.java#startServer` 更新为
`com/ouisani/aios/core/lsp/LspManager.java#startNativeProcess`；没有扩大包级豁免，也没有
声称其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口已治理。真实 LSP server、
其它旧副作用 caller、跨 JVM exactly-once、完整上游 Evidence 聚合和真实 Provider cost/budget
仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01（2026-09-02）

本切片只迁移 `HostRpaManager#executeCloseWindowCommandAfterGovernance` 这一条窗口关闭
Process 叶子。旧的 `closeWindow` 字符串入口保持兼容但固定返回
`governance_context_required`；受治理入口同时要求现有主机 `SYS_ADMIN` token、
`GovernedExecutionToken` 和由 `GovernedToolExecutor` 提供的完整 canonical Action context。

~~~text
HostRpaManager#closeWindow（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> HostRpaManager#closeWindowGoverned
  -> one-shot GovernedExecutionToken
  -> HostRpaManager#executeCloseWindowCommandAfterGovernance
  -> HostRpaManager#startNativeProcess（唯一 wmctrl ProcessBuilder 叶子）
~~~

`HostRpaManagerCanonicalBoundaryTest` 使用临时 SQLite `ActionLedgerRepository` 和 recording
Process starter，验证裸入口、缺失/重复令牌均不触达进程；受治理调用只接受固定
`wmctrl -c <windowTitle>` 命令；新的 `GovernedToolExecutor` 从 Durable Action Ledger 回放同一
action 时不再次启动进程，并能按 organization/run/node/agent/executor/delegation/policy/
approval 反查，保留 `resultRef`。本轮组合命令
`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
于 2026-09-02（Java 21）通过：13 个 RPA 边界测试、3 个架构测试类和 2 个默认 Profile 测试类
均为 0 failure/error/skipped；默认 Profile 旁路数为 0。

生产实现仍由 `startNativeProcess` 调用真实 `ProcessBuilder`，但该叶子只由上述 canonical
composition 进入；本轮测试替身是 fake `Process`/recording starter，不启动桌面、`wmctrl`、
网络、LLM、Docker 或 Provider。当前 `PROCESS_START` allowlist 只登记精确的
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；activate/list/
minimize/maximize 及其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游
Evidence 聚合、跨 JVM exactly-once、真实 Provider cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01（2026-09-02）

本切片继续收口 `HostRpaManager#executeListWindowsCommandAfterGovernance` 这一条精确
窗口查询 Process 叶子。前序 `LIST-WINDOWS-01` 已使旧 `listWindows` 入口 fail-closed；本轮
将 `wmctrl -l -p` 和失败后的 `xdotool search` 创建统一移到可注入的
`HostRpaManager#startNativeProcess`，避免查询编排方法直接构造 `ProcessBuilder`。

~~~text
HostRpaManager#listWindows（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> HostRpaManager#listWindowsGoverned
  -> one-shot GovernedExecutionToken
  -> HostRpaManager#executeListWindowsCommandAfterGovernance
  -> HostRpaManager#startNativeProcess
  -> wmctrl；失败时受控 fallback -> xdotool
~~~

`HostRpaManagerCanonicalBoundaryTest` 新增临时 SQLite Ledger 回放测试：首个受治理查询只允许
固定的 `wmctrl -l -p` 命令到达 recording starter；Ledger 保存 organization/run/node/agent/
executor/delegation/policy/approval 引用及 `resultRef`；使用新的 Ledger/GovernedToolExecutor
重复请求只回放原结果，不再次启动 Process。旧入口、缺失令牌和 SYS_ADMIN 校验仍由同一套
回归覆盖。本轮命令
`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
于 2026-09-02（Java 21）通过：14 个 RPA 边界测试、3 个架构测试和 2 个默认 Profile 测试
均为 0 failure/error/skipped；默认 Profile 旁路数为 0。

生产 `startNativeProcess` 仍是唯一真实 `ProcessBuilder` 叶子；测试使用 fake `Process`、
recording starter 和临时 SQLite，不启动真实桌面、`wmctrl` 或 `xdotool`，不访问网络、LLM、
Docker 或 Provider。`PROCESS_START` allowlist 已删除精确的
`HostRpaManager#executeListWindowsCommandAfterGovernance` 两项，仅保留
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；其它 RPA、
Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、
真实 Provider cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01（2026-09-02）

本切片继续收口 `HostRpaManager#executeActivateWindowCommandAfterGovernance` 这一条精确
窗口激活 Process 叶子。前序 `ACTIVATE-WINDOW-01` 已使旧 `activateWindow` 入口 fail-closed；
本轮将 `wmctrl -a` 和失败后的 `xdotool ... windowactivate` 创建统一移到可注入的
`HostRpaManager#startNativeProcess`，不再由激活编排方法直接构造 `ProcessBuilder`。

~~~text
HostRpaManager#activateWindow（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> HostRpaManager#activateWindowGoverned
  -> one-shot GovernedExecutionToken
  -> HostRpaManager#executeActivateWindowCommandAfterGovernance
  -> HostRpaManager#startNativeProcess
  -> wmctrl；失败时受控 fallback -> xdotool
~~~

`HostRpaManagerCanonicalBoundaryTest` 新增临时 SQLite Ledger 回放测试：首个受治理激活只允许
固定的 `wmctrl -a Editor` 命令到达 recording starter；Ledger 保存 organization/run/node/agent/
executor/delegation/policy/approval 引用及 `resultRef`；使用新的 Ledger/GovernedToolExecutor
重复请求只回放原结果，不再次启动 Process。旧入口、缺失令牌和 SYS_ADMIN 校验仍由同一套
回归覆盖。本轮命令
`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
于 2026-09-02（Java 21）通过：15 个 RPA 边界测试、3 个架构测试和 2 个默认 Profile 测试
均为 0 failure/error/skipped；默认 Profile 旁路数为 0。

生产 `startNativeProcess` 仍是唯一真实 `ProcessBuilder` 叶子；测试使用 fake `Process`、
recording starter 和临时 SQLite，不启动真实桌面、`wmctrl` 或 `xdotool`，不访问网络、LLM、
Docker 或 Provider。`PROCESS_START` allowlist 已删除精确的
`HostRpaManager#executeActivateWindowCommandAfterGovernance` 两项，仅保留
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；其它 RPA、
Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、
真实 Provider cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01（2026-09-02）

本切片只收口 `HostRpaManager#executeMinimizeWindowCommandAfterGovernance` 这一条精确窗口
最小化 Process 叶子。旧的 `minimizeWindow(SecurityToken,String)` 入口继续在宿主命令前固定拒绝；
`minimizeWindowGoverned` 仍要求 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`，不会扩大权限。

~~~text
HostRpaManager#minimizeWindow（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> HostRpaManager#minimizeWindowGoverned
  -> one-shot GovernedExecutionToken
  -> HostRpaManager#executeMinimizeWindowCommandAfterGovernance
  -> HostRpaManager#startNativeProcess（唯一 xdotool ProcessBuilder 叶子）
~~~

本轮将 `xdotool search --name <windowTitle> windowminimize` 的 Process 创建从最小化编排方法
移到共享的 `HostRpaManager#startNativeProcess`；该共享叶子保留真实 `ProcessBuilder`，但不会被
裸旧入口调用。`HostRpaManagerCanonicalBoundaryTest` 的新 durable 回归使用临时 SQLite
Action Ledger：首次受治理调用只启动一次固定命令，Ledger 保存 organization/run/node/agent/
executor/delegation/policy/approval 引用和 `resultRef`；新的 Ledger 实例重复请求只回放结果，
不再次启动 Process。架构测试确认旧 minimize allowlist 项已删除，精确 allowlist 只保留
`HostRpaManager.java#startNativeProcess`。

本轮组合命令
`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
于 2026-09-02（Java 21）通过：RPA 边界 16 tests、架构护栏 3 tests、默认 Profile 护栏 2 tests，
均为 0 failure/error/skipped；默认 Profile 旁路数为 0。生产实现仍可执行真实 native Process，
但本轮测试只使用 fake `Process`、recording starter 和临时 SQLite；未启动真实桌面或 `xdotool`，
未访问网络、LLM、Docker 或 Provider。

该 PASS 只覆盖最小化窗口的精确执行叶子；maximize、其它 RPA 键鼠/剪贴板、Process/MCP/Remote/
Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider
cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01（2026-09-03）

本切片只收口 `HostRpaManager#executeMaximizeWindowCommandAfterGovernance` 这一条精确窗口
最大化 Process 叶子。旧的 `maximizeWindow(SecurityToken,String)` 入口继续在宿主命令前固定拒绝；
`maximizeWindowGoverned` 仍要求 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`，不会扩大权限。

~~~text
HostRpaManager#maximizeWindow（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> HostRpaManager#maximizeWindowGoverned
  -> one-shot GovernedExecutionToken
  -> HostRpaManager#executeMaximizeWindowCommandAfterGovernance
  -> HostRpaManager#startNativeProcess（唯一 wmctrl ProcessBuilder 叶子）
~~~

本轮将 `wmctrl -r <windowTitle> -b add,maximized_vert,maximized_horz` 的 Process 创建从最大化
编排方法移到共享的 `HostRpaManager#startNativeProcess`；该共享叶子保留真实 `ProcessBuilder`，
但不会被裸旧入口调用。`HostRpaManagerCanonicalBoundaryTest` 的新 durable 回归使用临时 SQLite
Action Ledger：首次受治理调用只启动一次固定命令，Ledger 保存 organization/run/node/agent/
executor/delegation/policy/approval 引用和 `resultRef`；新的 Ledger 实例重复请求只回放结果，
不再次启动 Process。架构测试确认旧 maximize allowlist 项已删除，精确 allowlist 只保留
`HostRpaManager.java#startNativeProcess`。

本轮组合命令
`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`
于 2026-09-03（Java 21）通过：RPA 边界 17 tests、架构护栏 3 tests、默认 Profile 护栏 2 tests，
均为 0 failure/error/skipped；默认 Profile 旁路数为 0。生产实现仍可执行真实 native Process，
但本轮测试只使用 fake `Process`、recording starter 和临时 SQLite；未启动真实桌面或 `wmctrl`，
未访问网络、LLM、Docker 或 Provider。

该 PASS 只覆盖最大化窗口的精确执行叶子；其它 RPA 键鼠/剪贴板、Process/MCP/Remote/Browser/VFS、
A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider cost/budget 和
自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01（2026-09-03）

本切片只收口 `DesktopNotifyNode#execCommandAfterGovernance` 这一条精确桌面通知 Process
叶子。旧 `write(String)` 入口继续在解析、计数器或宿主命令前固定拒绝；`writeGoverned` 仍要求
由 `GovernedToolExecutor` 在 identity/policy/approval/digest/Action Ledger 后提供的一次性
`GovernedExecutionToken`。

~~~text
DesktopNotifyNode#write（legacy）
  -> 固定拒绝（governance_context_required）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> DesktopNotifyNode#writeGoverned
  -> one-shot GovernedExecutionToken
  -> DesktopNotifyNode#writeAfterGovernance
  -> DesktopNotifyNode#execCommandAfterGovernance
  -> DesktopNotifyNode#startNativeProcess（唯一平台 ProcessBuilder 叶子）
~~~

本轮将平台通知命令的 Process 创建从 `execCommandAfterGovernance` 移到可注入的
`DesktopNotifyNode#startNativeProcess`；生产默认 starter 仍执行真实 `ProcessBuilder`，但不会被裸
VFS 入口调用。新增 durable 回归使用临时 SQLite Action Ledger 和 recording notification sender：
首个受治理通知只产生一次，Ledger 保存 organization/run/node/agent/executor/delegation/policy/
approval 引用和 `resultRef`；新的 Ledger 实例重复请求只回放结果，不再次发送通知。静态 allowlist
删除旧 `DesktopNotifyNode#execCommandAfterGovernance`，精确改为
`DesktopNotifyNode.java#startNativeProcess`；`writeAfterGovernance` 的既有受保护发送点仍按
网络/通知边界单独登记。

本轮焦点边界命令
`mvn -q "-Dtest=DesktopNotifyNodeCanonicalBoundaryTest" test`
于 2026-09-03（Java 21）通过：4 tests、0 failure/error/skipped。测试只使用 recording sender、
未启动真实桌面、PowerShell、`notify-send` 或 `osascript`，未访问网络、LLM、Docker 或 Provider。

该 PASS 只覆盖桌面通知的 Process 创建叶子；其它 RPA 键鼠/剪贴板、Process/MCP/Remote/Browser/
VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider cost/budget
和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DESKTOP-GUI-ACCESSIBILITY-01（2026-09-03）

本切片只收口 `DesktopGuiTool#tryAccessibilityApi` 这一条桌面无障碍探针 Process 叶子。裸
`DesktopGuiTool#call` 在任何探针或 VLM fallback 前要求 `GovernedExecutionToken`；缺失或已消费的
令牌固定拒绝，治理失败不会降级到另一个执行引擎。

~~~text
DesktopGuiTool#call（legacy）
  -> 缺少治理上下文时固定拒绝

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> DesktopGuiTool#call
  -> one-shot GovernedExecutionToken
  -> DesktopGuiTool#tryAccessibilityApi
  -> DesktopGuiTool#startNativeProcess
  -> python3 scripts/os_ui_bridge.py find <app> <element>
~~~

本轮将探针的 `ProcessBuilder` 移到可注入的 `DesktopGuiTool#startNativeProcess`；生产默认 starter
仍执行真实 `ProcessBuilder`，但只能由已取得令牌的工具调用到达。新增 durable 回归使用临时
SQLite Action Ledger 和 fake Process：首个 `find_element` 调用只启动一次，Ledger 保存
organization/run/node/agent/executor/delegation/policy/approval 引用及 `resultRef`；重建 Ledger
后重复请求只回放结果，不再次启动探针。静态 allowlist 删除旧
`DesktopGuiTool#tryAccessibilityApi`，精确改为 `DesktopGuiTool.java#startNativeProcess`。

本轮焦点命令
`mvn -q "-Dtest=DesktopGuiToolCanonicalBoundaryTest" test` 于 2026-09-03（Java 21）通过：
4 tests、0 failure/error/skipped。组合架构回归同时确认默认 Profile 旁路数为 0，`git diff --check`
无输出。测试没有启动真实 Python 无障碍桥、桌面、网络、LLM、Docker 或 Provider。

该 PASS 只覆盖桌面无障碍探针 Process 叶子；其它 RPA 键鼠/剪贴板、Process/MCP/Remote/Browser/VFS、
A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider cost/budget 和
自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-AST-GREP-AVAILABILITY-01（2026-09-03）

本切片收口 `AstGrepRunner#isAvailable` 的版本探测和 `AstGrepRunner#search` 的只读 Process
路径。两者均不执行 AST 替换；探测 argv 固定为 `sg --version`，搜索命令由固定参数构造，异常
和非零退出均保持失败。

~~~text
AstGrepRunner#isAvailable
  -> bounded availability probe
  -> AstGrepRunner#startNativeProcess
  -> sg --version
AstGrepRunner#search
  -> fixed read-only command
  -> AstGrepRunner#startNativeProcess
  -> sg run -p <pattern> [ -l <language> ] --json <file>
~~~

本轮把版本探测和只读搜索的 `ProcessBuilder` 统一移到可注入的
`AstGrepRunner#startNativeProcess`，并为测试提供不写入全局缓存的 starter overload，避免测试
伪造生产可用状态。静态 allowlist 删除旧 `AstGrepRunner#isAvailable` 和 `#search`，精确保留
`AstGrepRunner.java#startNativeProcess`；可写的 `replace` 迁移记录见下一节。

`AstGrepRunnerCanonicalBoundaryTest` 使用 fake Process 验证固定 argv、非零结果、启动异常和空
starter 拒绝；没有启动真实 `sg`、网络、LLM、Docker 或 Provider。该 PASS 只覆盖只读探测/搜索叶子，
其它副作用、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider cost/budget
和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-AST-GREP-REWRITE-01（2026-09-03）

本切片收口 `AstRewriteTool#call` 到 `AstGrepRunner#replace` 的 AST 写入边界。原始静态
`AstGrepRunner#replace` 入口现在无治理上下文即拒绝；实际 `sg --update-all` 仍保留在
`AstGrepRunner#startNativeProcess`，只允许 `GovernedToolExecutor` 在 Gate、摘要复核和
durable Action Ledger claim 后注入的一次性令牌到达。

~~~text
AstRewriteTool#call
  -> ToolContext.governedExecutionToken
  -> AstGrepRunner#replace(..., GovernedExecutionToken)
  -> AstGrepRunner#startNativeProcess
  -> sg run -p <pattern> -r <rewrite> [ -l <language> ] --update-all <file>
~~~

`AstRewriteTool` 的兼容 raw call 在令牌缺失时于文件检查和进程启动前返回
`ast_rewrite_requires_governed_executor`；令牌重复使用返回结构化拒绝，不进入第二次写入。
实际 Action Ledger 由外层 `GovernedToolExecutor` 提供：相同 action/idempotency scope
重启后回放完成结果，不再次调用 rewrite；Ledger 记录 organization/run/node/agent/executor/
delegation/policy/approval 和 `resultRef`，可反查 Evidence lineage。

`AstGrepRunnerRewriteCanonicalBoundaryTest` 使用 fake Process 验证固定探测/改写 argv 和令牌
一次性消费；`AstRewriteToolCanonicalBoundaryTest` 使用临时文件和临时 SQLite 验证 caller
fail-closed、durable replay 与完整身份引用。没有启动真实 `sg`、网络、LLM、Docker 或 Provider。
可写 AST 之外的其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、跨 JVM exactly-once、
真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-REMOTE-SLURM-POLL-01（2026-09-04）

本切片只处理 `SlurmExecutor#runSacct` 的状态查询叶子。旧 `poll` 在任何命令执行前固定
返回 `slurm_requires_governed_executor`；`GovernedSlurmPollTool` 经
`GovernedToolExecutor` 完成 identity/policy/approval/digest/Action Ledger 后，才可进入
`SlurmExecutor#pollGoverned` → `runSacctGoverned`，本地查询使用固定 `sacct` 参数，远程
查询复用 `SshExecutor#executeGoverned`。jobId 只接受数字，避免把外部回调或输入拼入 shell。

```text
SlurmExecutor#poll
  -> DENY: slurm_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSlurmPollTool#call
  -> SlurmExecutor#pollGoverned
  -> SlurmExecutor#runSacctGoverned
  -> GovernedCommandRunner / SshExecutor#executeGoverned
```

边界测试使用 recording `GovernedCommandRunner`、临时 SQLite 和伪造 `sacct` 输出，验证
固定 jobId、一次性令牌、canonical ID/resultRef 反查和重复读取不再调用 runner；没有连接真实
Slurm、SSH、网络、LLM 或 Provider。`runSbatchGoverned`、`readOutput`、`scancel`、`cleanup`
仍是独立入口，不能由本切片的状态查询证据覆盖。下一项精确迁移为
`P3-02-LEGACY-REMOTE-SLURM-CANCEL-01`。

## P3-02-LEGACY-REMOTE-SLURM-CANCEL-01（2026-09-04）

本切片只处理 `SlurmExecutor#scancel` 的取消叶子。旧 `cancel`/`scancel` 在命令构造和
runner/SSH 调用前固定返回 `slurm_requires_governed_executor`；`GovernedSlurmCancelTool`
经 `GovernedToolExecutor` 完成 identity/policy/approval/digest/Action Ledger 后，才可进入
`SlurmExecutor#cancelGoverned` → `scancelGoverned`，本地使用固定 `scancel <numeric-jobId>`
argv，远程复用 `SshExecutor#executeGoverned`。取消结果只输出安全确认，不输出 stderr、凭据或
工作路径。

```text
SlurmExecutor#cancel / #scancel
  -> DENY: slurm_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSlurmCancelTool#call
  -> SlurmExecutor#cancelGoverned
  -> SlurmExecutor#scancelGoverned
  -> GovernedCommandRunner / SshExecutor#executeGoverned
```

测试使用 recording runner 和临时 SQLite，验证无治理上下文、非法 jobId、一次性令牌、远程
SSH 边界、canonical organization/run/node/agent/executor/delegation/policy/approval/resultRef
反查以及跨重启重复取消不再次执行；没有连接真实 Slurm、SSH、网络、LLM 或 Provider。
`runSbatchGoverned`、`runSacctGoverned`、`readOutput`、`cleanup` 和旧 Skill adapter 仍需
独立迁移，不能由本切片的取消证据覆盖。

## P3-02-LEGACY-REMOTE-SSH-EXECUTE-01（2026-09-04）

本切片收口 `SshExecutor#execute` 这一条 Remote caller。旧入口在构造 SSH argv、远程 shell
或调用可注入 runner 前固定返回 `ssh_requires_governed_executor`；受治理调用只通过固定的
`GovernedSshTool` 进入 `SshExecutor#executeGoverned`，再由 `GovernedCommandRunner` 把一次性
token 传到 `DefaultCommandRunner#runGoverned`。token 只在精确 `DefaultCommandRunner#startNativeProcess`
前消费。

~~~text
SshExecutor#execute(config, command, workingDir)
  -> DENY: ssh_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSshTool#call
  -> SshExecutor#executeGoverned
  -> DefaultCommandRunner#runGoverned(..., GovernedExecutionToken)
  -> DefaultCommandRunner#startNativeProcess
  -> ssh -o StrictHostKeyChecking=yes -o BatchMode=yes ...
~~~

`GovernedSshTool.Input` 只把命令、工作目录、私钥路径和环境值的稳定 fingerprint 放入
`ToolInput.toJson`，不把这些正文写进 Ledger 或日志；远程 stdout/stderr 默认是 sensitive，
Ledger 只保留脱敏摘要和 `resultRef`，重启后不回放或重跑已完成 SSH 动作。旧
`SshExecutor` 单元测试已改为经由该 Tool 验证 argv、环境、超时和结果映射；新边界测试使用
recording `GovernedCommandRunner`，不连接 SSH 主机。

这次没有扩大 Process allowlist，也没有把 SSH 的受治理 fake 结果当作远程连通性证明。真实
SSH 主机、host-key/凭据配置、Slurm/Scp/Modal 上层 caller、跨 JVM exactly-once、完整上游
Evidence 聚合和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DEFAULT-COMMAND-RUNNER-01（2026-09-03）

本切片收口共享 `DefaultCommandRunner` 的 native Process 叶子。旧的
`DefaultCommandRunner#run` 保留源代码兼容性，但在 shell 解析、环境合并或创建进程前固定返回
`remote_command_requires_governed_executor`；只有固定 `GovernedCommandTool` 经
`GovernedToolExecutor` 完成 ActionGate、digest、一次性 token 和（配置时）durable Action
Ledger claim 后，才会调用 `runGoverned`。

~~~text
DefaultCommandRunner#run(command, env, workingDir, timeout)
  -> DENY: remote_command_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedCommandTool#call
  -> DefaultCommandRunner#runGoverned(..., GovernedExecutionToken)
  -> one-shot token
  -> DefaultCommandRunner#runInternal
  -> DefaultCommandRunner#startNativeProcess
  -> ProcessBuilder
~~~

命令输入以不可变 DTO 固定，环境键按稳定顺序参与 digest；native starter 只接收解析后的 argv、
环境和工作目录。启动失败、超时、中断和日志只使用稳定 reason code/可执行文件摘要，不记录
完整命令、环境值或异常正文。任意命令输出默认标记为 sensitive，Ledger 只保存
`sensitive_output_omitted` 和 `ledger-result:<actionId>` 引用；该 Tool 声明不可在重启后回放
明文结果，因此已完成动作不会再次启动进程。

`DefaultCommandRunnerCanonicalBoundaryTest` 覆盖裸入口零启动、固定 shell argv、令牌一次性
消费、durable SQLite Ledger 的 canonical organization/run/node/agent/executor/delegation/
policy/approval/resultRef 反查，以及跨重启敏感结果不重放。`CommandRunnerContractTest` 已改为
通过 governed Tool 运行既有真实 shell contract；这是真实 Java ProcessBuilder 适配测试，
不是网络、LLM、Docker 或远程 Provider 测试。

架构 allowlist 将旧的
`com/ouisani/aios/core/remote/DefaultCommandRunner.java#<class-initializer>` 精确替换为
`#startNativeProcess`，没有包级豁免。SSH、Slurm、Scp、Modal 等旧上层调用方尚未注入
canonical context；它们继续经兼容 `run` 得到固定拒绝，不能据此声称远程执行已迁移。真实
SSH/Slurm/远程 Provider、跨 JVM exactly-once、完整上游 Evidence 聚合和真实 Provider
usage/cost/budget 仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-01（2026-09-03）

本切片只收口 `SystemPromptBuilder#runGitCommand` 的只读 Git 观测 Process 叶子。该路径不是工具
副作用执行，不引入 ActionEnvelope 或审批语义；它只允许构建器内部的 `branch --show-current`、
`status --short` 和 `log --oneline -5` 三组固定 argv，工作目录作为 Process working directory，
不经过 shell。

~~~text
SystemPromptBuilder#build
  -> bounded Git observer
  -> SystemPromptBuilder#runGitCommandNative
  -> read-only git argv
~~~

本轮为 `build` 增加可注入的只读 `GitCommandRunner`，生产默认实现仍由
`SystemPromptBuilder#runGitCommandNative` 创建真实 `ProcessBuilder`；测试可以验证 argv 而不启动
Git。静态 allowlist 从旧 `SystemPromptBuilder#runGitCommand` 更新为精确
`SystemPromptBuilder.java#runGitCommandNative`，没有包级通配。`SystemPromptBuilderCanonicalBoundaryTest`
验证固定命令、异常隔离和注入器非空约束。

本轮焦点命令
`mvn -q "-Dtest=SystemPromptBuilderCanonicalBoundaryTest" test`（Java 21）使用离线 recording
observer，未启动 Git、网络、LLM、Docker 或 Provider。该 PASS 只覆盖只读诊断 Process 叶子；其余
副作用、A2A/AgentMailbox、完整 Evidence 聚合、跨 JVM exactly-once、真实 Provider cost/budget
和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-SECRET-EXEC-01（2026-09-03）

本切片收口 `SecretRefResolver#resolveExec`。旧配置解析入口不再根据配置字符串启动
`sh -c`，而是在任何 Process 创建前返回固定的
`secret_exec_requires_governed_executor`；异常正文和日志不包含命令或密钥。为保留确实需要
exec-backed SecretRef 的受控能力，新增固定 `SecretExecTool`，它只能作为固定 Tool 交给
`GovernedToolExecutor`，由 canonical ActionEnvelope、ActionGate、一次性 token 和 durable
Action Ledger 共同保护。

~~~text
SecretRefResolver#resolve(exec:...)
  -> DENY: secret_exec_requires_governed_executor

SecretExecTool(Input(exec SecretRef))
  -> GovernedToolExecutor / ActionGate / Action Ledger claim
  -> SecretExecTool#startNativeProcess
  -> bounded shell command (plaintext only to the immediate authorized caller)
~~~

敏感结果实现 `ToolOutput.sensitive()`，Ledger 只保存
`sensitive_output_omitted` 和稳定 `resultRef`，不保存 Secret 正文；该 Tool 的结果不可在进程
重启后从脱敏摘要重建，因此 durable replay 返回
`sensitive_result_not_replayable`，并且绝不再次启动命令。相同 action/idempotency scope
在同一进程只执行一次，参数 digest 变化在第二次副作用前拒绝。

架构护栏将旧精确项
`com/ouisani/aios/operator/secrets/SecretRefResolver.java#resolveExec` 替换为
`com/ouisani/aios/operator/secrets/SecretExecTool.java#startNativeProcess`；没有包级通配。
`SecretRefResolverCanonicalBoundaryTest` 覆盖旧入口拒绝、缺 token、单次执行、digest 漂移、
跨重启不重放、Secret 不进 Ledger 和完整 organization/run/node/agent/executor/delegation/
policy/approval/resultRef 反查。测试使用 fake Process 和临时 SQLite，没有启动真实 shell、
访问网络、LLM、Docker 或 Provider。其它 Process/MCP/Remote/Browser/VFS、完整上游 Evidence、
跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-COMPILER-JAVA-01（2026-09-03）

本切片只收口 `CompilerBridge#compileJava` 的 Java JIT 编译边界。旧
`CompilerBridge#compile(source, "java")` 以及经 `sys_jit_compile` 到达它的兼容路径现在在
创建目录、写入源文件或启动 `javac` 前固定拒绝，返回
`jit_compile_requires_governed_executor`。C/Rust 编译叶子不在本切片内迁移，仍在独立精确
allowlist 和后续任务中保持未证明状态。

~~~text
CompilerBridge#compile(java)
  -> DENY: jit_compile_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> CompilerBridge#compileGoverned(java, GovernedExecutionToken)
  -> one-shot token
  -> CompilerBridge#compileJava
  -> CompilerBridge#startNativeProcess
  -> javac -d <out> <source>
~~~

本轮将 Java `ProcessBuilder` 从 `compileJava` 移到精确的
`CompilerBridge#startNativeProcess`，并注入源/输出目录和 Process starter；受治理入口在任何
文件写入或进程创建前消费 opaque token。`CompilerBridgeCanonicalBoundaryTest` 使用临时目录、
fake Process 和 recording starter，验证 raw fail-closed、固定 argv、令牌重复拒绝、durable
Action Ledger 重启回放和 organization/run/node/agent/executor/delegation/policy/approval/
resultRef 反查。没有运行真实 `javac`、网络、LLM、Docker 或 Provider。

架构 allowlist 将旧 `CompilerBridge.java#compileJava` 的 Process 项精确替换为
`CompilerBridge.java#startNativeProcess`；Java 编译的文件写入仍按 `compileJava` 单独登记。
该 PASS 只覆盖 Java JIT Process 创建叶子；C/Rust、其它 Process/MCP/Remote/Browser/VFS、
A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget
和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-COMPILER-C-01（2026-09-03）

本切片收口同一 `CompilerBridge` 中的 C/WASM 编译入口。旧
`CompilerBridge#compile(source, "c")` 在创建目录、写入 C 源文件或启动 clang 前固定返回
`jit_compile_requires_governed_executor`；受治理调用使用独立的 `compileCGoverned`，由
`GovernedToolExecutor` 完成 ActionGate、digest、审批和 durable Action Ledger claim 后再注入
一次性令牌。C 编译不改变 Java 或 Rust 的语言选择语义。

~~~text
CompilerBridge#compile(c)
  -> DENY: jit_compile_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> CompilerBridge#compileCGoverned(c, GovernedExecutionToken)
  -> one-shot token
  -> CompilerBridge#compileC
  -> CompilerBridge#startNativeProcess
  -> clang --target=wasm32-wasi ...
~~~

本轮将 C 编译方法中的 `ProcessBuilder` 移到已有的精确
`CompilerBridge#startNativeProcess`，保留固定 argv 和 clang 不可用时的既有模拟 WASM
回退语义。测试使用临时目录、recording starter、fake Process 和临时 SQLite，验证裸入口
在任何文件/进程副作用前拒绝、受治理固定命令、令牌重复拒绝，以及跨重启 Action Ledger
保存 organization/run/node/agent/executor/delegation/policy/approval/resultRef 并跳过第二次
clang。没有启动真实 clang、网络、LLM、Docker 或 Provider。

架构 allowlist 精确删除 `CompilerBridge.java#compileC` 的 Process 项；唯一真实 Process
创建点仍是 `CompilerBridge.java#startNativeProcess`。C 的源文件/输出目录写入继续按
`FILE_MUTATION` 的 `compileC`/`ensureDirectories` 精确登记，未用包级通配。该 PASS 只覆盖
C 编译入口；Rust、DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它
Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、
真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-REMOTE-SLURM-SUBMIT-01（2026-09-04）

本切片只迁移 `SlurmExecutor#runSbatch` 的提交叶子。旧 `execute`/`submit` 保留兼容签名，
但在日志、临时脚本、SSH heredoc、`sbatch` 或 runner 之前固定拒绝；轮询、取消、输出读取
和清理仍是后续独立入口，不能把本切片解释为 Slurm 全链路已治理。

~~~text
SlurmExecutor#execute / #submit (legacy)
  -> DENY: slurm_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSlurmSubmitTool#call
  -> SlurmExecutor#submitGoverned
  -> SlurmExecutor#runSbatchGoverned
  -> local: temp batch script + GovernedCommandRunner#runGoverned
  -> remote: SshExecutor#executeGoverned + GovernedCommandRunner#runGoverned
  -> sbatch --parsable
~~~

身份链由 `ActionEnvelope` 的 organization/run/node/agent/executor/delegation/policy/approval
引用承载；固定 Tool 只接受受治理上下文注入的一次性 `GovernedExecutionToken`。输入 DTO 的
稳定 JSON 只包含配置、命令和工作目录 fingerprint，不写脚本正文、私钥路径、环境值或远程
路径；输出仅为受 Slurm 校验的 job reference。临时 SQLite 边界测试验证 durable Action Ledger
保存 canonical 引用与 `resultRef`，同一 action 跨重启返回已完成提交摘要且不再次调用 runner。

架构 allowlist 从精确的 `SlurmExecutor.java#runSbatch` 更新为
`SlurmExecutor.java#runSbatchGoverned`（仅 2 个临时脚本文件 mutation）；没有包级通配或新旁路。
`SlurmExecutorCanonicalBoundaryTest`、`SlurmExecutorTest`、`AsyncRemoteSkillExecutorAdapterTest`
和架构测试均为离线证据，recording runner 不等于真实 Slurm。真实集群、SSH host key/凭据、
跨 JVM exactly-once、`runSacct`/`readOutput`/`scancel`/`cleanup`、完整上游 Evidence、Provider
usage/cost/budget、自动恢复和 Checkpoint/Resume 仍为 `NOT_PROVEN`。

迁移优先级：高。下一项应为 `SlurmExecutor#runSacct` 的单一轮询叶子；不得在同一任务中合并
取消、输出取回或清理。

## P3-02-LEGACY-REMOTE-SCP-TRANSFER-01（2026-09-04）

本切片收口 `ScpFileTransfer#upload`/`#download` 这一条文件传输 caller。旧入口在构造远程
target、SCP argv 或调用 runner 前固定返回 `scp_requires_governed_executor`；受治理调用只
能通过固定 `GovernedScpTool` 进入 `uploadGoverned`/`downloadGoverned`，再把一次性 token
传到既有 `DefaultCommandRunner#startNativeProcess`。

~~~text
ScpFileTransfer#upload(config, localPath, remotePath)
ScpFileTransfer#download(config, remotePath, localPath)
  -> DENY: scp_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedScpTool#call
  -> ScpFileTransfer#uploadGoverned / #downloadGoverned
  -> GovernedCommandRunner#runGoverned(..., GovernedExecutionToken)
  -> DefaultCommandRunner#startNativeProcess
  -> scp -r -o StrictHostKeyChecking=yes -o BatchMode=yes ...
~~~

`GovernedScpTool.Input` 的稳定 JSON 只包含 operation、配置 fingerprint、localPath/remotePath
fingerprint，不包含私钥、Modal secret、文件路径或远程路径正文；输出标记为 sensitive 且不可重放。
`ScpFileTransferCanonicalBoundaryTest` 验证裸入口零启动、固定 argv、一次性 token 和临时
SQLite Ledger 的 organization/run/node/agent/executor/delegation/policy/approval/resultRef
反查；跨重启已完成动作不再启动 SCP。`ScpFileTransferTest` 保留原有 argv、timeout 和结果映射
断言，`ScpFileTransferIntegrationTest` 也改为显式 governed 组合，但仍只有环境变量开启时才
连接用户指定的远程主机。

本轮没有新增 `ProcessBuilder`、没有扩大 Process allowlist，也没有运行真实 SCP/SSH、外部
网络、LLM、Docker 或 Provider。真实远程主机、凭据与 host-key、Slurm/Modal caller、跨 JVM
exactly-once、全产品 Evidence 聚合和 Provider usage/cost/budget 仍为 `NOT_PROVEN`。

## P3-02-LEGACY-REMOTE-MODAL-EXECUTE-01（2026-09-04）

本切片收口 `ModalExecutor#execute` 这一条 Modal CLI caller。旧入口在构造 argv、合并凭据
环境或调用 runner 前固定返回 `modal_requires_governed_executor`；受治理调用只经固定
`GovernedModalTool` 进入 `ModalExecutor#executeGoverned`，再把一次性 token 传到既有
`DefaultCommandRunner#startNativeProcess`。

~~~text
ModalExecutor#execute(config, command, workingDir)
  -> DENY: modal_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedModalTool#call
  -> ModalExecutor#executeGoverned
  -> GovernedCommandRunner#runGoverned(..., GovernedExecutionToken)
  -> DefaultCommandRunner#startNativeProcess
  -> modal run <app>::<function> --args-json <fingerprinted-input-at-boundary>
~~~

`GovernedModalTool.Input` 的稳定 JSON 只包含配置、命令和工作目录 fingerprint；Modal token、
命令正文、工作路径和业务参数不会进入输入摘要或日志。`Output` 标记为 sensitive 且不可重放。
`ModalExecutorCanonicalBoundaryTest` 验证裸入口零启动、固定 CLI argv、凭据只进入子进程环境、
token 一次性、临时 SQLite Ledger 的 organization/run/node/agent/executor/delegation/policy/
approval/resultRef 反查，以及跨重启不再次启动 CLI。

本轮没有新增 `ProcessBuilder`、没有扩大 Process allowlist，也没有运行真实 Modal CLI、外部
网络、LLM、Docker 或 Provider。环境变量开启的 `ModalExecutorIntegrationTest` 已改为显式
governed 组合，但真实 Modal 账户、部署函数、跨 JVM exactly-once、完整上游 Evidence 和
Provider usage/cost/budget 仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-COMPILER-RUST-01（2026-09-03）

本切片收口同一 `CompilerBridge` 中的 Rust/WASM 编译入口。旧
`CompilerBridge#compile(source, "rust")` 在创建目录、写入 Rust 源文件或启动 rustc 前固定
返回 `jit_compile_requires_governed_executor`；受治理调用使用 `compileRustGoverned`，由
`GovernedToolExecutor` 完成 ActionGate、digest、审批和 durable Action Ledger claim 后再注入
一次性令牌。

~~~text
CompilerBridge#compile(rust)
  -> DENY: jit_compile_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> CompilerBridge#compileRustGoverned(rust, GovernedExecutionToken)
  -> one-shot token
  -> CompilerBridge#compileRust
  -> CompilerBridge#startNativeProcess
  -> rustc --target=wasm32-wasi ...
~~~

本轮将 Rust 编译方法中的 `ProcessBuilder` 移到同一个精确
`CompilerBridge#startNativeProcess`，保留固定 argv 和 rustc 不可用时的既有模拟 WASM
回退语义。测试使用临时目录、recording starter、fake Process 和临时 SQLite，验证裸入口
在任何文件/进程副作用前拒绝、受治理固定命令、令牌重复拒绝，以及跨重启 Action Ledger
保存 organization/run/node/agent/executor/delegation/policy/approval/resultRef 并跳过第二次
rustc。没有启动真实 rustc、网络、LLM、Docker 或 Provider。

架构 allowlist 精确删除 `CompilerBridge.java#compileRust` 的 Process 项；真实 Process 创建点
仍为精确 `CompilerBridge.java#startNativeProcess`。Rust 源文件/输出目录写入继续按
`FILE_MUTATION` 的 `compileRust`/`ensureDirectories` 精确登记，未使用包级通配。该 PASS 只
覆盖 Rust 编译入口；DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它
Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、
真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DOCKER-SANDBOX-01（2026-09-03）

本切片收口实验性 `DockerSandboxProvider#executeCode`。旧 `SandboxProvider` 入口现在在创建
脚本、调用 seccomp 资源或启动 Docker 前固定返回
`docker_sandbox_requires_governed_executor`；新的 `DockerSandboxTool` 才能把由
`GovernedToolExecutor` 注入的一次性令牌传给 `executeCodeGoverned`。默认产品 Profile 没有
新增 Docker 工具装配。

~~~text
DockerSandboxProvider#executeCode
  -> DENY: docker_sandbox_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> DockerSandboxTool#call
  -> DockerSandboxProvider#executeCodeGoverned
  -> one-shot token
  -> DockerSandboxProvider#executeCodeInternal
  -> DockerSandboxProvider#startNativeProcess
  -> docker run --network none ...
~~~

本轮把真实 Docker 的 `ProcessBuilder` 移到精确 `DockerSandboxProvider#startNativeProcess`，
并注入 Process、临时脚本和 seccomp 解析 seam。原有 `--network none`、只读根文件系统、
cap-drop、资源限制、临时脚本清理和镜像/入口点行为保持不变；治理失败不会创建脚本或启动
Docker。`DockerSandboxProviderCanonicalBoundaryTest` 使用 fake Process、临时脚本工厂和临时
SQLite，验证固定安全参数、无 token 拒绝、同一 action 单次执行、跨重启 Ledger 反查
organization/run/node/agent/executor/delegation/policy/approval/resultRef 并跳过第二次
Docker。没有启动 Docker、访问网络、LLM 或 Provider。

架构 allowlist 精确删除 `DockerSandboxProvider.java#executeCode` 的 Process 项，改为
`DockerSandboxProvider.java#startNativeProcess`；脚本写入/删除迁移为精确
`executeCodeInternal` 文件项，seccomp 释放项仍独立登记。该 PASS 只覆盖实验性 Docker
provider 的调用边界；ContainerRuntime/SyscallDispatcher 的旧调用方尚未注入 canonical
context，调用它们会诚实得到拒绝；DefaultCommandRunner、ExternalAgentRunner、其它
Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、
真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01（2026-09-04）

本切片只处理 `SlurmExecutor#readOutput` 的输出读取叶子，并封住旧 `retrieve` 的组合旁路。
旧 `retrieve`/`readOutput` 在文件读取、远程 shell 或 runner 前固定返回
`slurm_requires_governed_executor`；`GovernedSlurmOutputTool` 经
`GovernedToolExecutor` 完成 identity/policy/approval/digest/Action Ledger 后，才可进入
`SlurmExecutor#readOutputGoverned`，stdout/stderr 在一个受治理命令和一个一次性令牌内读取。

```text
SlurmExecutor#retrieve / #readOutput
  -> DENY: slurm_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSlurmOutputTool#call
  -> SlurmExecutor#readOutputGoverned
  -> one governed sh -c cat/marker/cat
  -> GovernedCommandRunner / SshExecutor#executeGoverned
```

输出 DTO 标记为 sensitive 且不可跨重启重放；Action Ledger 只保存
`sensitive_output_omitted` 和 `resultRef`，不会持久化 stdout/stderr。临时 SQLite、recording
runner 测试验证固定数字 jobId、单命令 token 边界、非法输入拒绝、远程 SSH、完整 canonical
ID/resultRef 反查和重启后不再次读取；没有连接真实 Slurm、SSH、网络、LLM 或 Provider。
本切片不迁移 `cleanup`，也没有新增架构 allowlist；清理另建精确任务。

## P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01（2026-09-04）

本切片只处理 `SlurmExecutor#cleanup` 的输出文件删除叶子。旧 `cleanup`/`retrieve` 组合入口
在文件名构造、远程 shell 或 runner 前固定返回 `slurm_requires_governed_executor`；
`GovernedSlurmCleanupTool` 经 `GovernedToolExecutor` 完成 identity/policy/approval/digest/
Action Ledger 后，才可进入 `SlurmExecutor#cleanupGoverned`，并在一个受治理命令和一次性令牌
内删除精确数字 jobId 对应的 `.out`/`.err` 文件。

```text
SlurmExecutor#cleanup / #retrieve
  -> DENY: slurm_requires_governed_executor

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedSlurmCleanupTool#call
  -> SlurmExecutor#cleanupGoverned
  -> SlurmExecutor#cleanupGovernedInternal
  -> one governed sh -c rm -f slurm-<numeric-jobId>.out/.err
  -> GovernedCommandRunner / SshExecutor#executeGoverned
```

测试使用 recording runner 和临时 SQLite，验证无治理上下文、非法 jobId、固定删除命令、
一次性令牌、远程 SSH、canonical organization/run/node/agent/executor/delegation/policy/
approval/resultRef 反查以及跨重启重复清理不再次执行；没有删除真实用户文件，也没有连接真实
Slurm、SSH、网络、LLM 或 Provider。清理结果可安全重放为确认摘要；`readOutput`、
`runSbatchGoverned`、`runSacctGoverned` 和其它旧 Remote/Process/MCP/Browser/VFS/A2A/
AgentMailbox 入口仍各自独立，不得把本切片误读为全产品治理完成。

## P3-02-LEGACY-PROCESS-EXTERNAL-AGENT-01（2026-09-04）

本切片收口实验性 `ExternalAgentRunner#executeExternalAgent` 及其 prompt staging 路径。
旧 `ExternalAgentRunner` 构造器仍保留兼容签名，但默认注入 fail-closed boundary；因此旧
`WorkflowEngine` 调用在任何文件或进程副作用前返回
`external_agent_requires_governed_executor`，没有把旧调用方伪装成已治理。

```text
ExternalAgentRunner#handleTask
  -> ExternalAgentExecutionBoundary
  -> DENY: external_agent_requires_governed_executor（旧兼容构造）

GovernedToolExecutor（identity/policy/approval/digest/Action Ledger）
  -> GovernedExternalAgentExecutionBoundary
  -> GovernedExternalAgentTool#call
  -> one-shot GovernedExecutionToken
  -> GovernedExternalAgentTool#writePromptFile
  -> GovernedExternalAgentTool#startNativeProcess
  -> explicit external-agent command
```

Process 创建和 prompt 写入只存在于 `GovernedExternalAgentTool` 的精确叶子；输入 JSON、
日志和 Action Ledger 只保存 command/环境/path/prompt 的 fingerprint 与长度，不保存明文
prompt、环境值或输出正文。输出标记 sensitive/non-replayable；跨重启复用同一 action 时只
返回安全的不可重放结果，不再次写 prompt 或启动进程。Action Ledger 持久保存
organization/run/node/agent/executor/delegation/policy/approval/resultRef，边界测试验证
可反查关系和启动失败后的 `IN_DOUBT`。

`ExternalAgentRunnerCanonicalBoundaryTest` 使用 Fake Process、Fake prompt writer 和临时
SQLite；没有启动真实 CLI、LLM、网络或 Provider。架构 allowlist 已将旧
`ExternalAgentRunner` 入口精确替换为 `GovernedExternalAgentTool#startNativeProcess` 与
`#writePromptFile`，没有使用包级通配。真实 CLI/凭据、完整 caller composition、跨 JVM
exactly-once、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、上游 Evidence 聚合、
Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-MCP-HANDSHAKE-01（2026-09-04）

本切片只收口 `McpClient#connect`、`#connectHttp` 和 canonical stdio 握手的控制发送边界。
旧连接入口在触碰 transport 或创建子进程前固定拒绝；没有把旧调用方伪装成已治理。显式
`connectGoverned` 必须携带匹配 server 的 `CanonicalProcessStartContext`，并由
`McpStdioTransport` 的 canonical process-start boundary 负责启动；`initialize` 和
`notifications/initialized` 通过受治理 control seam 发送，禁止在握手路径回退到 raw
`transport.send`。非 MCP 工具的控制/发现请求仍保留兼容行为；`tools/call` 继续由既有
governed request seam 处理。

```text
McpClient#connect / #connectHttp
  -> DENY: MCP_STDIO_GOVERNANCE_CONTEXT_REQUIRED / MCP_HTTP_GOVERNANCE_CONTEXT_REQUIRED

McpClient#connectGoverned
  -> McpStdioTransport#startGoverned(CanonicalProcessStartContext)
  -> McpClient#performHandshakeGoverned
  -> McpStdioTransport#sendControlGoverned(initialize/initialized)
```

`McpClientCanonicalBoundaryTest`（5 tests）验证旧入口在发送/启动前拒绝、缺少完整
canonical context 拒绝、控制请求保持兼容，以及 fake Process 的 initialize/initialized
均走 governed control seam。测试报告为
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`
（2026-09-04 21:34:56）；组合 `SideEffectArchitectureTest`（3）和
`DefaultProfileSideEffectArchitectureTest`（2）同次通过，默认 Profile 旁路数为 0。
测试使用 recording transport/Fake Process，不访问真实 MCP、网络、LLM 或 Provider，也不
证明真实 MCP server、外部凭据、跨 JVM exactly-once 或完整上游 Evidence 已完成；这些仍为
`NOT_PROVEN`。架构 allowlist 已删除 `McpClient#performHandshake`，并将保留的 raw
`McpClient#sendRequest` 精确项降为 1，没有扩大包级豁免。

## P3-02-LEGACY-MCP-SESSION-REGISTRY-01（2026-09-04）

本切片收口 `McpClient#getOrCreateSession` 的连接组合。旧两参数/三参数 session lookup
现在在读取全局兼容缓存前固定返回
`MCP_SESSION_CANONICAL_CONTEXT_REQUIRED`；显式新重载要求 serverName、Run/Organization/
identity/delegation 绑定、命令摘要、canonical ProcessStartBoundary 和显式 client factory。
session cache 仅作为兼容连接缓存，不是业务事实源。

```text
McpClient#getOrCreateSession(legacy)
  -> DENY: MCP_SESSION_CANONICAL_CONTEXT_REQUIRED

McpClient#getOrCreateSession(canonical)
  -> scope = server + organization + workflow + run + agent + executor + delegation + target + commandDigest
  -> McpSessionRegistry#getSession(scoped)
  -> McpClient#connectGoverned
  -> McpStdioTransport#startGoverned(CanonicalProcessStartContext)
  -> register scoped session (non-ALWAYS_CLOSE only)
```

同 canonical scope 的重复 lookup 返回同一个 client，只发生一次 process claim/握手；不同
Run 即使 server 和命令相同也建立不同 session，不能通过 server-name key 串用。关闭
`AGENT_LOOP` session 使用同一 scoped key，不误删其它 Run 的缓存。

`McpClientCanonicalBoundaryTest` 本次新增覆盖 7 tests，报告
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`
（2026-09-04 21:47:40），0 failure/error/skipped；`mvn -q -DskipTests compile` 与
`git diff --check` 均通过。测试使用 recording boundary、fake stdio transport 和 Fake
Process；没有启动真实 MCP server、网络或 Provider。`McpClientRegistry`/旧
`McpSessionRegistry` 其它连接调用方、HTTP canonical handshake、跨 JVM exactly-once、完整
上游 Evidence、真实 Provider usage/cost/budget 和自动恢复仍为 `NOT_PROVEN`。本轮没有扩大
allowlist，也没有把内存 cache 宣称为持久事实源。

## P3-02-LEGACY-MCP-REGISTRY-CONNECT-01（2026-09-04）

本切片处理 `McpClientRegistry#mountServer` 的精确 stdio 连接叶子。旧挂载入口现在只写
`FAILED` 兼容状态并返回 `MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED` 日志，绝不查找已有
client、启动 Process 或建立 MCP 连接。显式 `mountServerGoverned` 才能接收完整
`CanonicalProcessStartContext`、`CanonicalProcessStartBoundary` 和 client factory，并复用
上一切片的 scoped session factory。

```text
McpClientRegistry#mountServer(legacy)
  -> FAILED / DENY: MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED

McpClientRegistry#mountServerGoverned
  -> validate server + command + canonical context
  -> reject scope conflict (same server, different canonical Run/identity)
  -> McpClient#getOrCreateSession(canonical)
  -> McpClient#connectGoverned
  -> McpStdioTransport#startGoverned
  -> compatibility client projection only after successful handshake
```

`McpClientCanonicalBoundaryTest` 当前 11 tests、`SideEffectArchitectureTest` 3 tests、
`DefaultProfileSideEffectArchitectureTest` 2 tests 在 Java 21 组合命令中通过（0
failure/error/skipped）；最新 MCP 报告为
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`
（2026-09-04 22:05:59），默认 Profile 旁路数仍为 0。测试使用两个 recording boundary/
Fake Process，不访问真实 MCP、网络或 Provider。旧 `register` 的 stdio/http/sse 分支、
`listTools` 兼容投影、HTTP canonical handshake 及其它 MCP caller 仍 `NOT_PROVEN`；本轮
没有将兼容 `clients` map 当作用域事实源，也没有扩大架构 allowlist。

## P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01（2026-09-04）

本切片收口 `McpClientRegistry#register` 的精确 `stdio` 分支。旧配置入口在缺少 canonical
context 时只产生 `FAILED`/`MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED`，在 client lookup、Process
启动和 MCP 发送之前结束；显式 `registerStdioGoverned` 才能进入受治理 session factory。

```text
McpClientRegistry#register(stdio, legacy)
  -> FAILED / DENY: MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED

McpClientRegistry#registerStdioGoverned
  -> validate config + CanonicalProcessStartContext + boundary
  -> scoped session lookup (same scope idempotent; cross Run/identity conflict)
  -> McpClient#connectGoverned
  -> McpStdioTransport#startGoverned
  -> connections/clients compatibility projection after successful handshake
```

`McpClientCanonicalBoundaryTest` 14 tests、`SideEffectArchitectureTest` 3 tests、
`DefaultProfileSideEffectArchitectureTest` 2 tests均通过（0 failure/error/skipped）；最新 MCP
报告为 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`
（2026-09-04 22:23:38）。Fake Process/recording boundary 仅证明离线安全边界、幂等和 Evidence
反查，不证明真实 MCP/网络/Provider；HTTP/SSE 分支、`listTools` 和其它 MCP caller 仍为
`NOT_PROVEN`，未扩大 allowlist。

## P3-02-LEGACY-MCP-REGISTRY-HTTP-01（2026-09-04）

本切片收口 `McpClientRegistry#register` 的精确 HTTP/SSE 分支。旧配置入口在缺少 canonical
context 时只产生 `FAILED`/`MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED`，在 client lookup、SSE
线程和 HTTP POST 前结束；显式 `registerHttpGoverned` 才能接收 endpoint digest、canonical
context、connection boundary 和固定 client factory。

```text
McpClientRegistry#register(http|sse, legacy)
  -> FAILED / DENY: MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED

McpClientRegistry#registerHttpGoverned
  -> validate server/config/endpoint digest/canonical context
  -> reject scope conflict (same server, different canonical Run/identity)
  -> McpClient#connectHttpGoverned
  -> McpHttpTransport#startGoverned
  -> canonical initialize/initialized control messages
  -> connections/clients compatibility projection after successful start
```

`McpClientCanonicalBoundaryTest` 当前 14 tests、`GovernedMcpHttpTransportTest` 23 tests、
`SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests均通过；
最新报告分别为 MCP registry `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`
（2026-09-04 22:23:38）和 durable HTTP boundary
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`
（2026-09-04 22:28:02）。HTTP 测试只使用 loopback stub，不访问公网或 Provider；durable boundary
把连接 action 的 Route/Action/Result 写入同一 Action Ledger/Evidence，并支持反查。`mountHttpServer`、
`listTools`、其它 MCP caller、跨 JVM exactly-once、真实外部 MCP 和 Provider usage/cost/budget
仍为 `NOT_PROVEN`，没有扩大 allowlist。

## P3-02-LEGACY-MCP-LIST-TOOLS-01（2026-09-04）

`McpClientRegistry#listTools` 是旧的 MCP 发现入口。它现在在读取 `clients`/`connections` 或调用
`McpClient#request` 前固定返回 `MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED`；因此旧
`PluginManager#syncMcpTools` 不再意外触发网络请求。它是保留的兼容投影调用方，不是 canonical
事实源或授权来源。

```text
McpClientRegistry#listTools(legacy)
  -> DENY: MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED

McpClientRegistry#listToolsGoverned(serverName, McpDiscoveryExecutionContext)
  -> fixed GovernedMcpToolDiscovery
  -> GovernedToolExecutor (identity/delegation/policy/digest/ledger)
  -> McpClient#requestGovernedControl("tools/list")
  -> fixed client transport
  -> update compatibility tool catalog only after success
```

`McpDiscoveryExecutionContext` 强制 server target、Organization/Run/Agent/Delegation scope 和
Route/Action/Result evidence 一致；discovery facade 的 client 在构造时固定，不从 registry 单例
回退。请求前写入 durable Action Ledger，完成/拒绝写入同一 Evidence repository；同一 action 重复
调用和新 ledger owner replay 不再次触达 client。`McpDiscoveryCanonicalBoundaryTest`（4）、
`McpClientCanonicalBoundaryTest`（14）、`GovernedMcpHttpTransportTest`（23）及两项架构测试
（3、2）在 Java 21 组合命令中通过，共 46 tests，最新报告时间为 2026-09-04 22:55:43–22:56:18。
测试只使用 fixed client/Fake transport 与临时 SQLite，不访问公网或真实 MCP。

本切片没有删除 `McpClient#request` 的通用兼容 API，也没有把 `McpHttpTransport#trySseConnection`、
`#sendTransport`、其它 MCP/Remote/Browser/VFS/Process 路径从精确清单移除；它只收口
`McpClientRegistry#listTools` 这一入口。真实外部 MCP、跨 JVM exactly-once、完整上游 Evidence、
Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一项精确任务为
`P3-02-LEGACY-MCP-REGISTRY-MOUNT-HTTP-01`。

## P3-02-LEGACY-MCP-CLIENT-REQUEST-CONTROL-01（2026-09-04）

`McpClient#request` 是旧的通用 MCP 请求入口。它现在只保留源码兼容签名，不再允许任何未带
canonical operation context 的控制/发现请求触达传输层；`tools/call` 不会从该入口重新开放。

```text
McpClient#request(legacy)
  -> DENY: MCP_GOVERNANCE_CONTEXT_REQUIRED / MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED /
           MCP_CONTROL_GOVERNANCE_CONTEXT_REQUIRED
  -> no pending request, no transport send

McpClient#connectGoverned / #requestGovernedControl / #requestGoverned
  -> canonical context already validated
  -> requestInternal -> governed control/tool transport
```

本切片删除了 `McpClient#sendRequest` 中唯一的裸 `transport.send` 分支，并由架构测试确认该
精确 finding 已从 allowlist 消失；`McpHttpTransport#sendTransport`、`trySseConnection` 和
其余远程/进程入口仍是独立清单项，没有借此宣称整个 MCP 已治理。`McpClientCanonicalBoundaryTest`
16、`McpDiscoveryCanonicalBoundaryTest` 4、`GovernedMcpHttpTransportTest` 23、两项架构测试
3/2 均通过，合计 48 tests，0 failure/error/skipped；测试只使用 Fake/固定 client、loopback
stub 与临时 SQLite，不访问公网或真实 Provider。

剩余风险：旧 `PluginManager`/兼容 registry projection 仍可能读取连接元数据但无 canonical
context 时只能拒绝；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP、跨 JVM
exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume
仍为 `NOT_PROVEN`。下一项应单独盘点 `McpClientRegistry#getClient`/`McpToolBridge` 的投影边界。

## P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01（2026-09-04）

`McpClientRegistry#getClient` 曾把进程内 client cache 直接暴露给旧调用方。现在该兼容入口固定拒绝；
它不再是 MCP transport 或远程执行的可达入口。

```text
McpClientRegistry#getClient(legacy)
  -> DENY: MCP_CLIENT_CANONICAL_CONTEXT_REQUIRED

McpClientRegistry#mount/register*Governed
  -> fixed client owned by explicit canonical connection boundary
  -> compatibility McpConnection projection only after governed lifecycle

McpToolBridge#discoverAndRegister
  -> reads McpConnection.tools() projection
  -> creates DynamicMcpTool with explicit binding only when supplied
  -> unbound DynamicMcpTool call -> DENY
```

`McpClientCanonicalBoundaryTest` 16、`SideEffectArchitectureTest` 3、
`DefaultProfileSideEffectArchitectureTest` 2 均通过，默认 Profile 旁路计数 0；本切片没有访问公网，
也没有把旧 `clients` map 或 `ToolRegistry` 当成权限/事实源。`McpToolBridge` 的全局工具目录投影
仍未完成显式 governed binding，`McpHttpTransport#sendTransport`/`trySseConnection`、其它
MCP/Process/Remote/Browser/VFS/A2A 入口及真实外部 MCP 仍是独立 `NOT_PROVEN` 项。

下一项应单独迁移 `McpToolBridge#discoverAndRegister` 的固定 transport/discovery binding，保留
旧无 context 调用的拒绝语义。

## P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01（2026-09-04）

| 入口 | 身份/权限检查 | 审批与摘要复核 | 执行器/审计 | 状态与迁移优先级 |
|---|---|---|---|---|
| `core/tool/McpToolBridge#configureGovernedTransports` | 只接受显式、非空 server binding 与已构造的 `GovernedMcpHttpTransport`；发布不可变 binding，清理旧 server 动态工具 | 不执行网络动作；真实调用由固定 facade 在 `DynamicMcpTool` 调用时执行 canonical context、Gate、Delegation、digest、Approval 检查 | `GovernedMcpHttpTransport` → `McpClient#requestGoverned`；Action Ledger/Evidence 由同一 facade 写入 | `PASS`；继续保留为唯一绑定注入点 |
| `core/tool/McpToolBridge#discoverAndRegister` | 无 binding 立即返回 0，不读 registry client/connection 作为执行授权；绑定后工具实例捕获固定 facade | 发现本身不执行工具；后续 `DynamicMcpTool` 调用不能绕过 facade | 工具元数据只用于兼容投影；真实 MCP call 由固定 governed transport 记录 Route/Action/Result Evidence | `PASS`；下一项 `P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01` |

本切片只防止旧工具桥把兼容连接目录变成可执行句柄；没有声称 `ToolRegistry`、其它 MCP/Process/Remote/Browser/VFS/A2A 入口或真实外部 MCP 已治理。`McpToolBridge#discoverAndRegisterAll` 仍是兼容投影编排，未绑定服务器会逐项安全跳过；架构扫描不扩大 allowlist，默认产品旁路仍为 0。

## P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01（2026-09-05）

| 入口 | 身份/权限检查 | 审批与摘要复核 | 执行器/审计 | 状态与迁移优先级 |
|---|---|---|---|---|
| `core/tool/DynamicMcpToolProjection#replace/remove` | 只接受带 server 归属的固定 `DynamicMcpTool`；按 server 原子替换/移除，不提供执行授权 | 投影操作本身不发网络请求；动态工具执行仍必须携带 `McpToolExecutionContext` 并进入 governed facade | 生命周期由 `McpToolBridge` 管理；真实调用走 `GovernedMcpHttpTransport`、Action Ledger 和 Evidence | `PASS`；保留为非事实投影 |
| `core/tool/McpToolBridge#discoverAndRegister(All)` | 先检查显式 server binding，再检查 registry connection 为 `CONNECTED`；无绑定、断开、空发现或服务器消失均清理投影 | discovery 不执行 tool；`DynamicMcpTool` 只捕获 compose 时固定的 governed transport | 兼容 `ToolRegistry` 只接收当前投影；`ToolRegistry#unregisterIfSame` 防止旧投影误删同名新工具 | `PASS`；下一项 `P3-02-LEGACY-MCP-PLUGIN-SYNC-01` |

`DynamicMcpToolProjection` 是内存生命周期对象，不是第二个 Registry，也不是 durable fact source。桥的默认
singleton 仅保留旧兼容装配；核心 discovery/执行依赖可注入的 Registry、Tool catalog 和固定 governed
transport。该切片没有从其它路径删除 `ToolRegistry`，没有扩大 allowlist，也没有声称旧
`PluginManager#syncMcpTools` 已迁移。

## P3-02-LEGACY-MCP-PLUGIN-SYNC-01（2026-09-05）

| 入口 | 身份/权限检查 | 审批与摘要复核 | 执行器/审计 | 状态与迁移优先级 |
|---|---|---|---|---|
| `core/plugin/PluginManager#syncMcpTools(String)`、`#syncAllMcpTools` | 无 canonical `McpDiscoveryExecutionContext` 时在 Registry lookup 前固定返回 `MCP_PLUGIN_SYNC_CANONICAL_CONTEXT_REQUIRED` | 不读取旧 discovery response，不更新目录 | 无网络/工具执行；旧目录保持原状 | `PASS`；兼容入口保留为拒绝边界 |
| `core/plugin/PluginManager#syncMcpTools(String, McpDiscoveryExecutionContext)` | 先验证 server 与 context 一致，再允许读取注册状态 | 委托 `McpClientRegistry#listToolsGoverned`；canonical discovery 自己完成 ActionGate、Delegation、Action Ledger/Evidence | 仅把成功的 bounded tools/list metadata 转为旧 `ToolDefinition` 搜索投影 | `PASS`；下一项 `P3-02-LEGACY-MCP-PLUGIN-PROJECTION-LIFECYCLE-01` |

`PluginManager` 不再调用旧 `listTools`，也不从兼容 client handle 获取 transport。工具搜索目录仍是
兼容投影；它不授予 MCP 执行权，真实调用必须回到固定 `DynamicMcpTool`/governed facade。该切片
未修改其它插件/WASM 生命周期，未扩大架构 allowlist，未访问公网。
### 7.1 Local canonical Memory content provider (new exact inventory)

The local Memory body connector is a real filesystem execution leaf under the
configured user data root.  It is not a claim that every legacy memory or file
writer is governed.  The following exact source/method entries are therefore
kept in the architecture inventory while the remaining legacy paths retain
their own migration cards:

| 入口 | 身份 | 权限检查 | 审批 | 摘要复核 | 执行器 | 审计 | 迁移 |
|---|---|---|---|---|---|---|---|
| core/controlplane/application/FileMemoryContentProvider.java#FileMemoryContentProvider (1) | `MemoryWriteRequest.organizationId` and the configured data-root boundary | `MemoryGovernanceService` validates organization scope; constructor rejects an unwritable root | Memory promotion/deletion policy is separate; body creation does not self-promote or bypass Action approval | The stored reference is digest-bound and every read/tombstone verifies SHA-256 | `FileMemoryContentProvider` filesystem body store | `MemoryMetadataRepository` metadata/audit and index state; body bytes are not put in SQLite | P3-07-LEGACY-MEMORY-CANONICAL-01 |
| core/controlplane/application/FileMemoryContentProvider.java#storeText (3) | Explicit canonical memory write request | Organization/memory IDs are encoded as path segments and the normalized result must stay below the configured root | No implicit approval; callers must pass the canonical governance boundary before this method | The returned `memory-file:v1` reference includes the content digest | UTF-8 file write with atomic move | Candidate metadata and index state are written by `MemoryGovernanceService` | P3-07-LEGACY-MEMORY-CANONICAL-01 |
| core/controlplane/application/FileMemoryContentProvider.java#moveAtomically (2) | Inherits the enclosing canonical Memory operation | Only called for a validated provider path or retention path | Inherits the enclosing operation; no standalone bypass | Target is fixed by the digest-bound provider reference | Atomic filesystem move, with a documented safe fallback where atomic move is unavailable | Caller records metadata/index outcome; move itself never claims external evidence | P3-07-LEGACY-MEMORY-CANONICAL-01 |
| core/controlplane/application/FileMemoryContentProvider.java#tombstone (1) | Organization/memory identity is encoded in the existing reference | No-follow file check, digest verification, and retention-root containment | Deletion authorization is decided by `MemoryGovernanceService` before this leaf | Existing content digest is verified before retention move | Tombstone move into the provider retention area | Tombstone status is `TOMBSTONED` or `TOMBSTONE_INDEX_PENDING`; failure is visible | P3-07-LEGACY-MEMORY-CANONICAL-01 |

The provider is mounted in the local Control Plane composition as
`filesystem-memory-content-v1`.  A reference owned by an unmounted external
provider is not converted into a fake local body; it remains an evidence gap
or is rejected at the relevant provider boundary.  This preserves the
distinction between a real local connector and an external provider that has
not been configured.

## P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-02（2026-09-08）

本切片继续收口同一只读 Git 观测入口：`SystemPromptBuilder` 不再直接持有或创建
`ProcessBuilder`。真实 native 进程被下沉到包内 `NativeGitObservation#run`，它只接受
`branch --show-current`、`status --short` 和 `log --oneline -5` 三组完整固定 argv；任意
额外参数、shell argv、空工作目录均在启动前返回空结果。

```text
SystemPromptBuilder#build
  -> NativeGitObservation::run (injected read-only observer)
  -> fixed Git ProcessBuilder leaf
```

`SideEffectArchitectureTest` 将精确记录从
`SystemPromptBuilder#runGitCommandNative` 更新为
`NativeGitObservation#run`，没有删除或扩大 allowlist；`NativeGitObservationBoundaryTest`
和 `SystemPromptBuilderCanonicalBoundaryTest` 验证非法 argv 被拒绝、生产编排层不再出现
`ProcessBuilder`，以及原有三组 Git 观测保持可注入。该路径仍是只读上下文观测，不是
GovernedToolExecutor 的副作用 Action，也没有伪造 Evidence。

## P3-02-LEGACY-RUN-CONTROL-01（2026-09-08）

旧 `/api/runs/{runId}/control` 与 `/continue` 的无参兼容装配曾直接调用
`WorkflowEngine#controlRun`/`#continueRun`，形成绕过新 Run application boundary 的变更入口。
本切片保留只读快照与 timeline 兼容查询，但移除两个变更旁路：

```text
RunRoutes#control (controls == null)
  -> DENY: CANONICAL_RUN_CONTROL_REQUIRED (503)

RunRoutes#continue (controls == null)
  -> DENY: CANONICAL_RUN_CONTINUATION_REQUIRED (503)

RunRoutes#control (injected RunApplicationService)
  -> ControlCommand(organizationId, runId, Idempotency-Key)
  -> RunApplicationService#control
```

缺少 canonical service 时在任何 WorkflowEngine 变更前拒绝，不创建线程、不写旧审计记录，
也不把拒绝伪装成成功。注入 service 的路径继续由既有 canonical command journal、事件和
租约校验负责；`/continue` 在 Local Alpha 仍明确返回 `CHECKPOINT_RESUME_NOT_IN_SCOPE`，
不能借兼容路由提前声称阶段 3 Resume。

`LegacyControlPlaneApiAdapterTest` 通过 loopback HTTP 实际验证两个旧 POST 入口均为 503，
`ControlPlaneRouteArchitectureTest` 验证源码不再包含两个 `WorkflowEngine` 变更调用；本轮
没有访问公网、模型或用户数据。该切片只收口 Run 控制路由，不代表 WorkflowEngine 的
`executeWorkflow/executeDag`、其它 Process/MCP/Remote/Browser/VFS/A2A 入口或全产品
Evidence 已治理；精确清单仍需逐项迁移。

## P3-02-LEGACY-FILE-MAILBOX-CLEAR-01（2026-09-08）

旧 `FileMailboxBackend#clearInbox` 是无消息 ID、无 Run/Organization scope、无 durable
consume claim 的批量删除入口。它现在保留源兼容签名但在访问目录前固定抛出
`FILE_MAILBOX_CANONICAL_CLEAR_REQUIRED`；因此不能删除未领取的 legacy `.msg`，也不能绕过
event ledger 或 Evidence 边界。canonical projection 只能逐条走：

```text
AgentMessageService / CanonicalFileMailboxProjection
  -> durable consumption claim(messageId, organizationId, runId)
  -> consumer
  -> FileMailboxBackend#ackCanonicalEnvelope(receiverId, messageId)
```

`FileMailboxCanonicalBoundaryTest#legacyBulkClearIsDeniedAndCannotDeleteUnclaimedMessages`
验证拒绝码、文件不变和 inbox 计数不变；`SideEffectArchitectureTest` 同时移除已不再执行
文件删除的 `#clearInbox` 精确 inventory 项。该切片没有把旧文件内容转换成伪造 Envelope，
也没有声称 FileMailbox/A2A/其它 Process、MCP、Remote、Browser、VFS 或全产品 Evidence
已经完成治理；后续必须逐入口迁移仍被使用的兼容 caller。

## P3-02-LEGACY-TEAM-EVENTBUS-PUBLISHER-01（2026-09-08）

`TeamManager` 曾在团队创建、任务更新和 generation 完成回调中直接调用旧
`EventBus`. `TeamManager` 现在只依赖注入的 `TeamEventPublisher`；默认装配保留旧频道
语义，但旧总线依赖被隔离到精确兼容类 `LegacyTeamEventBusPublisher`：

```text
TeamManager#createTeam/updateTask/generation callback
  -> TeamEventPublisher.publish(channel, stable compatibility payload)
  -> LegacyTeamEventBusPublisher (default legacy projection)
```

`TeamManagerEventPublisherBoundaryTest` 用捕获发布器验证创建/任务事件的频道和顺序，
`TeamManagerEventPublisherArchitectureTest` 验证 `TeamManager` 没有 `EventBus` import 或
调用。该切片只收口旧事件发布依赖，不把内存 TeamState 或兼容事件升级为控制平面的持久
事实源；团队任务分配、消息、关闭和其余副作用仍必须通过各自 canonical boundary。

## P3-02-LEGACY-A2A-NODE-EVENTBUS-01（2026-09-08）

`A2aFederation#publishNodeRegistered` 与 `#deregisterRemoteNode` 原先直接调用旧
`EventBus`，把节点注册/注销事件发布从 A2A 边界暴露为隐藏全局依赖。本切片保留
`sys.a2a.node_registered` 与 `sys.a2a.node_deregistered` 频道和同步顺序，但把发布器变成
注入边界：

```text
A2aFederation#registerRemoteNode / #deregisterRemoteNode
  -> A2aEventPublisher.publish(channel, stable payload)
  -> LegacyA2aEventBusPublisher (default compatibility projection)
```

`A2aFederationEventPublisherBoundaryTest` 用捕获发布器验证注册/注销状态、频道、顺序和
节点标识；`A2aFederationEventPublisherArchitectureTest` 验证 `EventBus` 只存在于精确的
兼容适配器。此项只收口节点生命周期的旧事件依赖，不代表远程消息、A2A sender、信任锚、
跨进程 event ledger 或其它 Process/MCP/Remote/Browser/VFS 入口已经完成治理。

## P3-02-LEGACY-APP-MANAGER-BASH-01（2026-09-08）

`AiosAppManager$GenericAppAgent#onStart` 曾在编排层直接创建 `BashTool`、`ToolContext` 并
调用 `BashTool#call`。本切片将该叶子收口到显式注入的 `AppExecutionBoundary`：

```text
AiosAppManager$GenericAppAgent#onStart
  -> AppExecutionBoundary.execute(Request)
  -> GovernedAppExecutionBoundary
       -> fixed BashTool + GovernedToolExecutor + Action/Policy/Approval context
```

没有注入 canonical boundary 时，旧兼容装配在任何目录创建、VFS 挂载或清单写入前通过
`AppExecutionBoundary#preflight` 固定返回 `APP_CANONICAL_EXECUTION_REQUIRED`，不会启动进程；只有显式构造的
`GovernedAppExecutionBoundary` 才会执行固定 `bash` 工具，并重新校验工具名、Agent 身份和
Action 参数。`AiosAppManagerCanonicalBoundaryTest` 与 `AiosAppManagerMemoryWiringTest`
验证默认拒绝发生在 `flushVfsToPhysicalWorkspace` 之前、编排层无直接 `BashTool#call`、以及既有 wiring 未被覆盖。当前精确 inventory
只移除 `AiosAppManager#onStart` 的直接 tool-call 项；该类仍有文件/VFS 写入和日志 EventBus
兼容投影，后者未在本切片中宣称已治理，仍需单独迁移。测试只使用离线拒绝和注入替身，未
调用真实 shell、模型、网络或用户数据。

## P3-02-LEGACY-WORKFLOW-EVENTBUS-PUBLISHER-01（2026-09-08）

## P3-02-LEGACY-WORKFLOW-LAUNCH-01（2026-09-09）

## P3-02-LEGACY-WORKFLOW-DAG-ENTRY-01（2026-09-09）

旧公开 `WorkflowEngine#executeDag(List<WorkflowNode>, workflowId, …)` 的目录/VFS 创建现在
也通过同一 `WorkflowLaunchBoundary` 预检；无 canonical route/Run/identity/delegation/
policy/approval facts 时在 `workspaceForWorkflow` 前返回
`CANONICAL_WORKFLOW_LAUNCH_REQUIRED`。`executeCanonical` 传入非空 RouteDecision map，仍走
canonical 解析路径，不被兼容入口伪装替换。

`WorkflowLegacyLaunchBoundaryTest` 覆盖两种旧入口和源码顺序，`SideEffectArchitectureTest`
继续维护精确 `WorkflowEngine#executeDag` 项。该切片只关闭旧 DAG 旁路；没有迁移 DAG 内部
节点执行、WorkflowHealer、GraphEngineEvent 或其它外部副作用。

旧 `WorkflowEngine#executeWorkflow(WorkflowManifest, blueprintRegistry)` 在进入 DAG 前会
创建 workspace、注册物理 VFS，并最终启动虚拟线程。canonical `executeCanonical` 已校验
Run/Organization/Lease/RouteDecision，因此本切片只给旧兼容入口增加显式 `WorkflowLaunchBoundary`：

```text
WorkflowEngine#executeWorkflow(legacy manifest)
  -> WorkflowLaunchBoundary.preflight(stable manifest digest)
  -> default: CANONICAL_WORKFLOW_LAUNCH_REQUIRED
  -> no workspace/VFS/DAG/thread mutation
```

旧三参数构造器和 singleton 默认 deny-only；只有显式四参数 composition 能注入 legacy launch
decision。`WorkflowLegacyLaunchBoundaryTest` 验证拒绝发生在 `workspaceForWorkflow` 和
`executeDagInternal` 之前。该切片不迁移 canonical DAG runtime、不删除旧 API，也不把旧
TopologyCompiler/InitDaemon 调用误报为已接入新 Mission 生命周期。

`WorkflowEngine` 中的控制、暂停、限流、语义崩溃和验证状态发布原先直接访问全局
`EventBus`。本切片将 6 个精确发布点收口到注入的 `WorkflowEventPublisher`，默认适配器继续
同步投影原有频道：

```text
WorkflowEngine#controlRun / executeNode / suspendForVerification / recordVerification
  -> WorkflowEventPublisher.publish(channel, stable payload)
  -> LegacyWorkflowEventBusPublisher (default compatibility projection)
```

`WorkflowEngineEventPublisherBoundaryTest` 验证引擎源码不再直接访问全局总线、6 个发布点均
通过端口，并验证 `sys.workflow.rate_limited` 的旧频道和 payload 兼容。该切片不迁移
`EventBusBridgeLayer`、GraphEngineEvent 持久化、Workflow DAG/Actor 执行或其它 Process/MCP/
Remote/Browser/VFS/A2A/AgentMailbox 入口；兼容总线仍是投影，不是控制平面事实源。

## P3-02-LEGACY-A2A-REMOTE-CONTROL-01（2026-09-09）

## P3-02-LEGACY-A2A-STATUS-REPLY-01（2026-09-09）

`A2aFederation#handleStatusQuery` 原先从进程内 `TeamRegistry` 读取状态并直接通过
`sendOverHttp` 发出自由格式 `STATUS_RESPONSE`，没有 canonical control scope。现在状态查询
在回复边界注入前固定返回 `A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED`；远程 HTTP、状态泄露和
未审计的 control reply 均不会发生。`A2aFederationRemoteIngressTest` 的新增用例验证
`STATUS_QUERY` 被拒绝，原 heartbeat、结构化 Action、身份和信任锚回归保持通过。

这项收口关闭了旧 status-reply 旁路，未实现新的 canonical status API，也没有把远程 A2A
整体标记为 GOVERNED/PROVEN。

## P3-02-LEGACY-APP-MANAGER-LAUNCH-01（2026-09-09）

`AiosAppManager#installAndRun` 以前会在入口内创建 workspace、挂载 VFS、写入物理目录并
生成 `GenericAppAgent`，而旧 `configure` 调用方没有可验证的 Run/identity/delegation/
policy/approval context。本切片增加独立的 `AppLaunchBoundary`，并把完整 manifest 的
稳定 SHA-256、spawn/budget、entrypoint 和 mount 摘要作为一次 LaunchRequest 在所有文件、
VFS 和线程副作用前进行 preflight：

```text
AiosAppManager#installAndRun
  -> AppLaunchBoundary.preflight(LaunchRequest)
  -> deny: APP_CANONICAL_LAUNCH_REQUIRED (no workspace/VFS/thread mutation)
  -> explicit canonical boundary: existing launch sequence may proceed
```

所有旧兼容 `configure` 重载默认注入 deny-only boundary；只有新增的显式四参数组合能提供
真实 launch decision。`AiosAppManagerLaunchBoundaryTest` 验证拒绝码、manifest digest 绑定和
preflight 位于 `workspaceForWorkflow`、`HostSourceNode`、`agent.spawn` 之前。该切片没有把
默认拒绝误报成受治理正向启动，也没有移除精确 allowlist 中 `installAndRun` 的实际写入点。

`A2aFederation#sendMessage` 的 Action 分支已经通过 `StructuredA2aRemoteSender` 验证
canonical Run/identity/delegation/Evidence scope；但旧的非 Action 控制消息分支原先可以直接
调用 `sendOverHttp`，缺少 canonical control context。该分支现在在任何 HTTP 传输、pending
状态或重试前固定拒绝：

```text
A2aFederation#sendMessage(non-action/control)
  -> A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED
  -> no HTTP request / no remote side effect
```

`A2aFederationRemoteIngressTest#outboundLegacyControlFailsBeforeHttpTransport` 验证拒绝码和
未触达 loopback 端点；原有 Action 发送、远程入站身份/信任锚、广播和旧频道回归仍通过。
本切片关闭一条可达的远程控制旁路，但没有伪造 canonical control-message sender，也没有
声称其余 A2A/Remote、Process/MCP/Browser/VFS 或全产品 Evidence 治理完成；精确 inventory
仍保留 Action sender 的所有权，直到控制消息与 Action 消息都共享同一 durable boundary。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-WRITE-01（2026-09-09）

`LocalBackend#write_file` 原先可以在没有 Action、身份、目标或摘要校验时直接写 VFS 或宿主
文件系统。该兼容方法现在只返回 `canonical_file_write_required`，不再触达文件系统；正向写入
只有 `GovernedToolExecutor` 安装的一次性 `GovernedExecutionToken` 才能进入精确叶子
`LocalBackend#writeFileAfterGovernance`：

```text
LocalBackend#write_file(raw)
  -> DENY: canonical_file_write_required

GovernedToolExecutor
  -> GovernedFileBackend
  -> LocalBackend#write_file_governed(action, token, digest)
  -> consume token once
  -> LocalBackend#writeFileAfterGovernance
```

治理叶子重新校验 agent/workflow、只读标志、过期、目标范围和 digest；未知 Backend 不再由
wrapper 调用其 raw `write_file`。`LocalBackendCanonicalBoundaryTest` 覆盖裸写零副作用，
`LocalBackendTest` 将 host/VFS 回归改为真实 GovernedToolExecutor 路径。架构 allowlist 从
`LocalBackend#write_file` 精确移动到 `#writeFileAfterGovernance`，没有扩大包级豁免。

Java 21 证据：`mvn '-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test`
于 `2026-09-09T22:21:15+08:00` 5/5 通过；前一轮 48 项中唯一失败是 allowlist 尚未同步，随后
护栏已恢复。该切片不迁移 `delete_path`、HostSourceNode、Browser/VFS 其它叶子，也不宣称
全产品 Action Ledger/Evidence 已完成；这些仍按精确入口单独处理。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-DELETE-01（2026-09-09）

`LocalBackend#delete_path` 原先可以在没有 canonical action 的情况下卸载 VFS 节点并删除宿主
文件。该兼容入口现在只返回 `canonical_file_delete_required`；正向删除只允许由
`GovernedFileBackend` 携带一次性 token、身份、目标和 digest 进入
`LocalBackend#deletePathAfterGovernance`：

```text
LocalBackend#delete_path(raw)
  -> DENY: canonical_file_delete_required

GovernedToolExecutor
  -> GovernedFileBackend#delete_path
  -> LocalBackend#delete_path_governed(action, token, digest)
  -> consume token once
  -> LocalBackend#deletePathAfterGovernance
```

未知 Backend 不再由 governed wrapper 降级调用 raw 删除；`LocalBackendCanonicalBoundaryTest`
验证裸删保留文件，`LocalBackendTest` 的 host 删除回归经真实 governed executor。架构 allowlist
精确从 `LocalBackend#delete_path` 移到 `#deletePathAfterGovernance`。该切片仍不迁移
HostSourceNode、Browser/VFS 其它写入或全产品 Evidence/Action 事实源。
