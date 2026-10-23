# P0-14 接入治理等级清单

日期：2026-08-22  
范围：当前源码中的 Agent、A2A、Remote、MCP、Browser 接入；不把存在接口或单元测试误报为生产 Conformance。

## 结论先行

默认 `local`/`test`/`team` 只装配短期本地会话、控制平面 migration、响应型系统流和读操作工具。工作流、Mission/Run/VFS 写入、Shell/Process、A2A、Remote、MCP、Browser、Snapshot/Migration 和外部网络路由在默认组合根不装配；`experimental` 才能显式开启旧集成。

“未通过 Conformance”统一写为 `NOT PROVEN`。`GOVERNED` 只表示有可反查的 `ActionEnvelope → ActionGate/Approval → digest → audit → leaf` 证据；`RECOVERABLE` 还要求真实 checkpoint/resume 证据。本表没有为仅有代码或离线 builder 测试的接入提高等级。

## 矩阵

| 接入项 | 协议/入口 | 取消 | 事件/结果 | Tool 拦截 | Checkpoint | 默认装配 | 实际等级 | Conformance 结论 | 证据/后续 |
|---|---|---|---|---|---|---|---|---|---|
| AgentAdapter Preview | `core/controlplane/adapter/AgentAdapter.java`、`core/controlplane/integration/BuiltinQueryAgentAdapter.java` | port 有 cancel/幂等请求；Builtin 传播 QueryEngine interrupt | versioned cursor、ActionRequest（真实 action digest）、Result/Error DTO | Builtin 固定 ToolSet、Assignment/Lease/ResourceScope，并强制 `includeGlobalTools=false` | `EVENTS`/`CANCEL` 已实现；无 checkpoint/resume，不能标 RECOVERABLE | 否 | `GOVERNED`（仅固定 QueryEngine 工具路径的代码/离线合同证据） | `NOT PROVEN`（已有 ExecutorRunCoordinator 的离线 Registry/Mission port 编排；未接 HTTP，未跑真实 Provider） | `AgentAdapterContractTest`、`AssignmentLeaseTest`、`BuiltinQueryAgentAdapterTest`、`ExecutorRunCoordinatorTest`；真实控制台接入留后续工单 |
| HttpAgentAdapter | `core/controlplane/integration/HttpAgentAdapter.java`、loopback HTTP endpoint | HTTP cancel/幂等请求；请求/任务超时 | versioned cursor、eventId 去重、sequence 校验、Result/Artifact/Evidence DTO | 外部 Agent 动作不经过 Neuron Gateway，不能标 GOVERNED | `EVENTS`/`CANCEL` 已实现；checkpoint/resume 明确拒绝 | 否 | `MANAGED` | `NOT PROVEN`（仅本地 stub；真实远程 Agent、公网、HTTP 路由和 Action Gateway 未运行） | `HttpAgentAdapterTest`、`HttpAgentAdapterArchitectureTest`、`HttpAgentAdapterConformanceTest`；真实 Provider 接入留后续工单 |
| FakeAgentAdapter | `src/test/.../controlplane/adapter/FakeAgentAdapter.java` | 有 | 有 | Fake action callback | 有条件 resume | 测试专用 | `MANAGED`（测试 fixture） | `NOT PROVEN`（不能当产品接入） | `AgentAdapterContractTest` |
| 内置 Query/旧 Agent | `core/tool/QueryEngine.java`、`core/controlplane/integration/BuiltinQueryAgentAdapter.java`、`user/apps/omnifactory/OmniMotherAgent.java`、`SubAgent.java` | Builtin 样板有 Assignment/Lease 校验和取消传播；旧调用方仍有局部路径 | Builtin 输出结构化 started/progress/action/result/error；旧调用方仍混合 EventBus/文本 | P0-05 的固定工具治理 + P1-03 adapter facade；P1-04 仅通过 Application port 做 Registry/Mission 编排，旧调用方未迁移 | checkpoint/resume 未实现，不标 RECOVERABLE | 否（local 默认不装配旧危险路径） | `MANAGED`（旧路径）；Builtin 固定工具代码可报告 `GOVERNED` | `NOT PROVEN`（真实 Provider、HTTP/控制台组队/运行尚未接通） | P0-05 `QueryEngine*`、`BuiltinQueryAgentAdapterTest`、`ExecutorRunCoordinatorTest`；后续接入工单 |
| A2A Federation | `core/a2a/A2aFederation#sendMessage/sendOverHttp`、`core/network/ManagementRoutes` | 无统一 cancel contract | `A2aMessage`/HTTP response | 无统一 GovernedToolExecutor 链 | 无证据 | 否 | `OBSERVED` | `NOT PROVEN` | P0-04 inventory；P0-11-C/D；未运行真实 peer |
| SSH Remote | `core/remote/SshExecutor#execute`、`ScpFileTransfer#upload/download` | 超时/结果语义局部 | `RemoteResult` | 无统一 ActionGate/approval/digest | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `SshExecutorTest`/`ScpFileTransferTest` 是离线 argv/result 测试；`SshExecutorIntegrationTest` 未运行 |
| Slurm Remote | `core/remote/SlurmExecutor#submit/poll/retrieve/runSbatch` | `scancel` 局部 | `RemoteJobSnapshot`/`RemoteResult` | 无统一 governed leaf | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `SlurmExecutorTest` 为脚本/状态映射测试；真实 Slurm 未运行 |
| Modal/HTTP Remote | `core/remote/ModalExecutor`、`ModalRestExecutor#execute` | HTTP/超时局部 | `RemoteResult` | 无统一审批/digest | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `ModalExecutorTest`/`ModalRestExecutorTest` 未证明真实服务 |
| Remote skill adapters | `core/remote/RemoteSkillExecutorAdapter`、`AsyncRemoteSkillExecutorAdapter` | adapter 局部 | Skill result | 旧 `RemoteExecutorRegistry` 回退 | 无 | 否 | `OBSERVED` | `NOT PROVEN` | P0-04 inventory；后续 P1 adapter migration |
| MCP stdio | `core/mcp/McpStdioTransport#doStart`、`McpClient`、`McpClientRegistry` | session close/局部异常 | MCP response/notification | `McpTool#call`、`DynamicMcpTool#call` 未统一过 Gate | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `McpToolDefParseTest` 只测 DTO；不启动 MCP 子进程 |
| MCP HTTP/SSE | `core/mcp/McpHttpTransport`、`SyscallServer` `/mcp/*` | HTTP close | MCP JSON/SSE | 无统一 governed leaf | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `McpToolDefParseTest`；真实 MCP/公网未运行 |
| Research MCP bootstrap | `user/init/ScienceMcpBootstrap#registerDefaults` | 无统一 cancel | MCP | 旧 registry | 无 | 否（仅 experimental module） | `OBSERVED` | `NOT PROVEN` | AiosShell 只有 `experimental profile + research` 才调用；默认启动未调用 |
| Browser workspace | `core/browser/BrowserWorkspaceManager`、`core/network/BrowserWorkspaceRoutes` | close workspace | JSON workspace state | 无统一 GovernedToolExecutor；写入 JSON 状态 | 无 | 否 | `OBSERVED` | `NOT PROVEN` | `BrowserTool`/routes 代码审计；默认 clean startup `/api/browser/workspaces`=404 |
| Browser tool/Chrome bridge | `operator/tools/BrowserTool`、`vfs/ChromeBridgeNode`、`OperatorAgent` | bridge/session 局部 | callback JSON | 无统一 approval/digest | 无 | 否 | `OBSERVED` | `NOT PROVEN` | 默认不装配；真实 Chrome 未运行 |
| External agent process | `user/apps/omnifactory/ExternalAgentRunner#executeExternalAgent` | Process/timeout 局部 | stdout parser | 无统一 Gate | 无 | 否 | `OBSERVED` | `NOT PROVEN` | P0-04 exact ProcessBuilder entry；默认 workflow/AppGateway 未装配 |

## 默认装配反查

| 断言 | 代码/测试证据 |
|---|---|
| 危险工具不进入默认工具 manifest | `core/config/DefaultProductProfile.java#toolsFor`；`DefaultProfileSideEffectArchitectureTest` |
| Remote/Browser/MCP/Snapshot/Migration 不进入默认路由 | `core/network/SyscallServer.java#startValidated` 的 `DefaultProductProfile.Integration` gates；`AppGateway#attachTo(app, profile)` |
| local 不读取源码/个人 `.env` | `NeuronConfig#selectConfigFile` 不隐式选择 cwd/parent `.env`；`AiosShell#main` 仅 experimental 读取兼容 dotenv |
| default side-effect bypass 为 0 | `DefaultProfileSideEffectArchitectureTest` 输出 `P0-11-D default-profile side-effect bypass count: 0` |
| 临时启动不访问真实 LLM/SSH/Slurm/容器/公网 | `CleanLocalStartupTest` 使用 `NeuronConfig.fromSources`、临时数据根和本地 HTTP health；测试命令不启动 external provider |
| 新直接旁路会被发现 | `SideEffectArchitectureTest` 仅扫描 `src/main/java`，精确 `source#method` allowlist；临时 `ProcessBuilder` fixture 使比较失败后自动删除 |

## 可复制 Windows 证据

```powershell
$env:PATH = "D:\JDKS\bin;" + [Environment]::GetEnvironmentVariable("PATH", "User")
cd E:\ouisani\neuron-java
mvn "-Dtest=CleanLocalStartupTest,DefaultProfileSideEffectArchitectureTest,SideEffectArchitectureTest" test
```

该命令只证明临时 clean-start 与默认组合根；它不把真实 SSH、Slurm、MCP、Chrome、LLM 或容器测试冒充为通过。完整结果写入 `AI_CODING_PROGRESS.md`，只引用执行时 Maven 输出，不读取旧 `target/surefire-reports`。

## 阶段 1 控制平面新增接入（2026-08-22）

| 接入项 | 协议/入口 | 取消 | 事件/结果 | Tool 拦截 | Checkpoint | 默认装配 | 实际等级 | Conformance 结论 | 证据/后续 |
|---|---|---|---|---|---|---|---|---|---|
| Organization/Profile/Assignment | `OrganizationApplicationService`、`OrganizationRepository`、v5 migration | 不启动执行器；Assignment 只做版本化变更 | 强类型 control-plane event；证据引用保留 | 不执行 Tool | 不涉及 | 否 | `MANAGED`（应用契约） | `PASS`（离线 SQLite/架构测试）；真实控制台组队仍 `NOT PROVEN` | `OrganizationApplicationServiceTest`；后续 HTTP/UI 控制台 |
| ResourceSpace/PolicyLease | `ResourceSpaceApplicationService`、v6 `resource_policy` migration | Lease TTL 到期即拒绝；无后台续租 | Resource/Policy/Lease DTO 与稳定引用 | File leaf 只接受匹配、有效、操作授权 Lease | 未实现 | 否 | `MANAGED`（本地文件叶子） | `PASS`（临时目录负面测试）；远程资源/真实凭据 `NOT PROVEN` | `ResourceSpaceApplicationServiceTest`、`FileResourceConnectorArchitectureTest` |

该表不把本地临时文件测试升级为远程/生产治理证据；P1-07 的 SecretRef 永远是引用键，策略
和 Lease 不保存 Secret 正文。默认产品 Profile 仍不装配旧 Remote/MCP/Browser/研究副作用路径。

| Mission/Plan/Run 控制面 | `MissionApplicationService`、v7 `mission_plan_run`、`LegacyMissionAdapter` | 新边界只提交 `SUBMITTED` Run；取消由后续 Router/Run service 处理 | `MISSION_CREATED`/`MISSION_UPDATED`/`RUN_STARTED`，timeline/outbox 同事务 | P1-08 不执行 Tool；后续 Router 必须接 P0-05/P1-07 治理边界 | Plan checkpoint 不在本工单实现；不能标 `RECOVERABLE` | 否 | `MANAGED`（固定 Plan/SQLite 应用契约） | `PASS`（142 项离线合同）；旧 Workflow/HTTP/真实 Provider `NOT PROVEN` | `MissionApplicationServiceTest`、`MissionApplicationArchitectureTest`；后续 P1-09 Router/P1-10 API |
| ExecutorRouter | `core/controlplane/application/ExecutorRouter.java` | Assignment/Policy Lease 撤销与 TTL 拒绝；不启动 Agent | `AGENT_INSTANCE_STARTED` 和结构化 `BLOCKED_NO_EXECUTOR`；回调校验 Run/Lease/Policy | 路由层不执行 Tool；执行边界留给 Adapter/GovernedToolExecutor | 未实现 checkpoint/resume | 否 | `MANAGED` | `NOT PROVEN`（旧 WorkflowEngine canonical manifest、HTTP/UI、真实 Provider 未接线） | `ExecutorRouterTest`、`ExecutorRouterArchitectureTest`；后续 Workflow/HTTP 控制面工单 |
| Persistent Approval/PolicyDecision | `ApprovalService`、`PolicyDecisionRepository`、v8 `approval_policy_decision` | TTL、一次消费、重启后状态保留；无后台线程 | 由后续 Event/HTTP 适配器发布；当前仅持久 traceable DTO | 原子消费只返回授权结果，不执行 Tool；旧 Channel 尚未适配 | 不涉及 | 否 | `MANAGED`（离线 SQLite 边界） | `NOT PROVEN`（旧 EventBus/UI/跨进程适配尚未接通） | `ApprovalServiceTest`、`ApprovalArchitectureTest`；后续 legacy approval adapter |
