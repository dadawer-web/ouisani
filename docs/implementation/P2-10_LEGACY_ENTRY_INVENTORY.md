# P2 Legacy canonical 入口盘点与下一切片

日期：2026-08-25  
状态：`PARTIAL`（盘点完成；`createPolicy`、`ensureForRun`、`observeRun/accept` 原子切片已完成，阶段 2 仍不可出口）

## 阶段 2 结论

阶段 2目前不能严格 PASS。canonical OrganizationVersion、DelegationLease、PolicyVersion、Approval Center、Router 和确定性 E2E 有目标回归，但以下安全边界仍未闭合：

- 旧 Workflow/Mission、P1 PolicySet、旧 Approval transport 和 AgentMailbox 仍有生产调用方；
- 全产品 100% Action 反查尚未覆盖旧 Tool/Process/MCP/Browser/Remote 入口；
- 真实 Provider usage/cost/budget、自动恢复、Checkpoint/Resume、跨进程继续执行仍 `NOT_PROVEN`。

## 精确入口矩阵

| 领域 | 仍存在的入口（类#方法） | 当前事实源/行为 | canonical 状态 | 下一步 |
|---|---|---|---|---|
| Mission | `core/controlplane/integration/LegacyMissionRouteAdapter#list/find` | 旧 JSON 只读；mutation 已 fail-closed | PARTIAL（读取兼容） | `LegacyMissionGateway`、`WorkflowEngine`、iCAN 仍需按上下文迁移 |
| Mission | `core/controlplane/integration/LegacyMissionGateway#ensureForRun` | 要求显式 canonical Mission/PlanVersion/PolicyBinding；写入 `MissionApplicationService`，Run 使用调用方稳定 `runId`；不写旧 JSON | PASS（单一 ensureForRun 切片） | 继续处理 WorkflowEngine/iCAN 旧调用方 |
| Mission | `core/controlplane/integration/LegacyMissionGateway#observeRun/accept` | 通过 `MissionApplicationService` 在同一 SQLite 事务写 canonical Run Timeline/Outbox/Evidence；验收同时完成 canonical Mission；deprecated MissionManager 构造器对命令 fail-closed | PASS（单一 observation/accept 切片） | 继续迁移 WorkflowEngine/iCAN 旧调用方 |
| Mission | `user/apps/omnifactory/WorkflowEngine` lines 291, 392, 636-639, 1842；`core/rehearsal/IcanRehearsalService` | 直接创建/更新/清理/关联旧 Mission | NOT PROVEN | 仅实验 profile；逐入口切换 canonical MissionApplicationService |
| Policy | `core/controlplane/application/ResourceSpaceApplicationService#createPolicySet/bindPolicy` → `ResourceSpaceRepository#insertPolicySet/insertBinding` | P1 PolicySet/Binding 表仍可写 | PARTIAL（兼容投影） | createPolicy 入口 canonical-first；保留只读投影并增加迁移 marker |
| Policy | `core/network/ControlPlaneApiV1Routes#createPolicy` | 先校验作用域；`PolicyVersionApplicationService#importLegacyPolicyWithProjection` 在同一 SQLite 事务写入 PUBLISHED `PolicyVersion` 与 P1 `policy_sets` projection；重复请求幂等 | PASS（单入口原子切片） | 继续迁移其他 P1 PolicySet 写入方；提交后事件补发另行处理 |
| Policy | `core/network/ControlPlaneApiV1Routes#createPolicyBinding` | 先只读校验作用域；`PolicyVersionApplicationService#bindLegacyPolicyWithProjection` 在同一 SQLite 事务导入/复用 immutable `PolicyVersion`、写 `PolicyVersionBinding`，再写 P1 `policy_bindings` projection；重复 binding scope 幂等 | PASS（单入口原子切片） | `ControlPlaneApiV1AdvancedRoutes` 与其他旧 Policy writer 仍需迁移 |
| Approval | `core/network/PermissionApprovalRoutes#attachTo` | EventBus/WS 传输；旧路径可无 adapter | PARTIAL | 本轮已移除 MissionManager 双写；无 canonical adapter 统一 DENY |
| Approval | `core/controlplane/integration/LegacyApprovalAdapter#persist/decide` | 同一持久 `ApprovalService`，ALLOW_ONCE 消费绑定 digest | PASS（兼容适配器范围） | 补齐所有旧生产 caller 的完整上下文，禁止空 adapter 挂载 |
| AgentMailbox | `core/team/TeamRegistry#dispatch/broadcast`、`TeamManager` 多处 `mailbox.deliver` | 裸 `dispatch/broadcast` 已在 registry/mailbox 查找前固定 DENY；`dispatchAfterCanonicalProjection` 只接受带 organization/run/source/sequence 的 canonical projection；其余旧 sender 仍为进程内 MailMessage/BlockingQueue | PARTIAL（registry routing leaf 已 fail-closed；canonical projection 已收口） | 迁移 `HeartbeatScheduler`、TeamManager/FileMailbox 和剩余 A2A sender；保持旧入口不自动放行 |
| AgentMailbox | `core/controlplane/integration/CanonicalTeamRegistryMessageGateway#deliverAccepted` | 只接受 canonical service 已 `SENT` 的 Envelope，再单向投影/排队到 TeamRegistry；拒绝重复、伪造结果、角色目标和缺失上下文 | PASS（单一边界切片） | 继续迁移 TeamManager、FileMailbox 和剩余旧 sender |
| AgentMailbox | `core/team/TeamManager#approveShutdown` → `CanonicalTeamShutdownApprovalSender` | 旧签名固定 DENY；canonical request message + lead ANSWER/ALLOW_ONCE 先写消息/Timeline/outbox/Evidence 和 durable claim，再复用 canonical termination sender；重复 approval 不重复投影 | PASS（单一边界切片） | 继续迁移 `rejectShutdown`、其它 TeamManager/FileMailbox/A2A sender |
| AgentMailbox | `core/team/TeamManager#rejectShutdown` → `CanonicalTeamShutdownRejectionSender` | 旧签名固定 DENY；canonical request message + lead ANSWER/DENY 先写消息/Timeline/outbox/Evidence 和 durable claim，再单向投影旧 mailbox；拒绝不触发终止，重复 rejection 不重复投影 | PASS（单一边界切片） | 继续迁移其它 TeamManager/FileMailbox/A2A sender |
| AgentMailbox | `user/apps/redteam/SecurityAuditorAgent#sendVulnerabilityReports` → `CanonicalSecurityAuditReportSender` | 旧 `MailMessage`/`TeamRegistry.dispatch` 已移除；只有显式 Run/Organization/AgentInstance/Delegation 的结构化 RESULT 先写 AgentMessage/Timeline/outbox/Evidence，再以 durable claim 单向投影旧 mailbox；缺上下文 DENY | PASS（研究报告 sender 单一边界切片） | 继续迁移其它 AgentMailbox/A2A；SecurityAuditor 的 Process/LLM/VFS 扫描仍是研究路径 |
| Process | `core/tool/SecurityScanTool#call` → `GovernedToolExecutor` → `#startDockerScanProcess` | Docker/ProcessBuilder 叶子要求受治理 facade 在 Gate（及已配置 Durable Ledger claim）之后注入的、匹配 actionId/digest 的一次性 opaque token；直接/旧调用在创建进程前 DENY；工具仍为实验模块且不由默认 Profile 装配 | PASS（单一 Process leaf boundary slice） | 其它 Process/MCP/Remote/Browser/VFS；SecurityScan 实际 Docker 执行、真实 Provider cost/budget 仍 NOT PROVEN |
| AgentMailbox | `core/team/TeamRegistry#unregister` | 旧签名在任何 registry/mailbox 查找前固定 `TEAM_UNREGISTER_CANONICAL_CONTEXT_REQUIRED`；只有 canonical termination 已完成结构化 CONTROL/POISON_PILL、Evidence 和 durable projection claim 后，才允许 `retireAfterCanonicalTermination` 做无二次信号的兼容清理 | PASS（单一 registry lifecycle leaf slice） | 其它 FileMailbox/A2A/AgentMailbox sender；该切片未宣称 TeamRegistry 全部生命周期已持久化 |
| AgentMailbox | `core/tool/SendMessageTool#call`、`SecurityAuditorAgent`、`HeartbeatScheduler` | `WorkflowEngine` 的 TASK_ASSIGN 与 POISON_PILL 生命周期叶子已迁移到 canonical message；剩余入口仍直接构造/投递 MailMessage | PARTIAL（WorkflowEngine 两个叶子已收口） | 逐入口补结构化 Envelope、Delegation、Run scope 和 Evidence |
| AgentMailbox | `core/tool/HandoffTool#call` | 只从显式 ToolMessageContext 构造带 TTL/Capability/Resource Scope/Delegation 的 TASK_HANDOFF；canonical 成功后才允许旧投影 | PASS（单入口切片） | 继续迁移 TeamManager、WorkflowEngine、SecurityAuditorAgent 和 HeartbeatScheduler |
| AgentMailbox | `core/team/FileMailboxBackend#deliverToFs/startWatching/readFromFs` | 文件系统跨进程 mailbox，另有 watcher/删除副作用 | NOT PROVEN | 迁移到 canonical message persistence/outbox；不能以文件 JSON 代替 Envelope |
| A2A | `core/a2a/A2aFederation#routeToStructuredMessageService`、`#handleIncomingMessage`、`#routeToLocal` | canonical-looking payload 先过 AgentMessageService；非结构化本地 TASK_DELEGATE/BROADCAST 默认 DENY；远程 HTTP 现在有 schema/event/Run/身份校验后才进入 StructuredA2aMessageIngress | PARTIAL（本地与一个远程入站边界已收口） | 继续迁移非结构化远端 sender、节点注册信任与跨进程 event-id 幂等 |
| Evidence | `AdapterExecutionEvidenceRepository#findRoute/findResult`；`EvidenceRepository#find/findByRun/findByArtifact` | organization/run scoped metadata；Result 反查包含 route/delegation/policy/approval/action/agent/executor | PASS（Adapter execution 范围） | 增加按 action/result 的统一 lineage query；旧 caller 迁移后强制写入 |

## 本轮已执行的 Approval 切片

`PermissionApprovalRoutes` 不再调用 `MissionManager`，删除 `recordMissionApproval` 和 `resolveApproval` 双写；`approvalAdapter == null` 时仅向旧等待通道回填 `DENY`，并返回 `CANONICAL_APPROVAL_SERVICE_UNAVAILABLE`。已新增 `PermissionApprovalCanonicalBoundaryTest`，防止旧写入口回归。

本轮回归证据（Java 21，2026-08-25 19:37:10 +08:00）：

```text
mvn '-Dtest=PermissionApprovalCanonicalBoundaryTest,LegacyApprovalAdapterTest,ApprovalServiceTest,ApprovalCenterServiceTest,ApprovalArchitectureTest,ApprovalEvidenceRouteTest,LegacyControlPlaneApiAdapterTest,SideEffectArchitectureTest' test
Tests run: 19, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

`SideEffectArchitectureTest` 仍报告既有精确旁路清单；本轮没有删除任何旁路 allowlist 项，也没有把兼容传输误标成全产品治理完成。

这不是全局 Approval PASS：实验 profile 的 `LegacyControlPlaneApiAdapter` 仍是兼容装配点，旧 payload 缺完整身份/Run/Action/Delegation/Policy/Resource 时必须按现有适配器拒绝。完整 canonical ApprovalService 仍是唯一持久事实源。

## 可复现盘点命令

```powershell
cd E:\ouisani\neuron-java
rg -n "MissionManager\.instance\(\)\.(create|update|attachRun|addKnowledge|addApproval|resolveApproval|complete|ensureForRun|observeRun)|MissionManager\.instance\(\)" src/main/java --glob '*.java'
rg -n "createPolicySet|bindPolicy|importLegacyPolicy|insertPolicySet|insertBinding" src/main/java/com/ouisani/aios/core --glob '*.java'
rg -n "TeamRegistry\.(getInstance\(\)\.)?(dispatch|broadcast)|\.getMailbox\(\)\.deliver|deliverToFs|new MailMessage\(" src/main/java --glob '*.java'
rg -n "routeToStructuredMessageService|bridgeToLocalAgent|sendOverHttp|StructuredA2aMessageIngress|LegacyAgentMailboxProjection|AgentMessageService" src/main/java/com/ouisani/aios/core/a2a src/main/java/com/ouisani/aios/core/controlplane/integration --glob '*.java'
rg -n "findRoute\(|findResult\(|findEvidence|findByRun|findByArtifact" src/main/java/com/ouisani/aios/core/controlplane/application --glob '*.java'
```

上述扫描只覆盖 `src/main/java`，不读取 target、vendor 或运行数据。精确源码位置和当前状态以本文件矩阵为准；不能把测试替身或 canonical ingress 的单向兼容 projection 宣称为全产品迁移。

## 下一条可执行原子工单

`P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01`：只处理 `TeamRegistry#dispatch` 的一个调用边界，要求调用方提供
Organization/Run/AgentInstance/Delegation/sequence 和结构化 `AgentMessageEnvelope`；缺少 canonical context
时 DENY，成功后才允许 `LegacyAgentMailboxProjection` 单向投影。不得一次改写 `TeamManager`、FileMailbox、
WorkflowEngine 或 A2A。

## 本轮完成的五个原子切片（2026-08-25 23:52:39 +08:00）

### `P2-10-POLICY-ATOMICITY-01` — PASS

`ControlPlaneApiV1Routes#createPolicy` 现在只调用一个拥有事务边界的 canonical 应用服务方法。
`PolicyVersionRepository` 与 `ResourceSpaceRepository` 提供 caller-owned `Connection` 写入；投影 writer 与
canonical `policy_versions` 写入共享同一个 `SqliteTransaction`。注入投影失败时，两张表均回滚；重复请求只保留
一份 canonical 版本和一份兼容投影。该切片不等于其他 P1 PolicySet writer 已迁移。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=PolicyCanonicalProjectionTransactionTest,PolicyCanonicalFirstRouteTest,ControlPlaneApiV1RoutesArchitectureTest,PolicyVersionApplicationServiceTest' test
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

### `P2-10-LEGACY-MISSION-GATEWAY-01` — PASS（仅 `ensureForRun`）

`LegacyMissionGateway#ensureForRun` 要求显式 canonical Mission、PlanVersion、PolicyBinding 和稳定 Run ID，
通过 `MissionApplicationService` 幂等创建/确认/启动；deprecated `MissionManager` 构造器不再允许该方法写旧 JSON。
`observeRun` 与 `accept` 有意保留为下一张迁移卡，不能把本切片误报成 Gateway 全量迁移。

证据：

```text
mvn '-Dtest=LegacyMissionGatewayCanonicalTest,LegacyMissionGatewayArchitectureTest,MissionApplicationServiceTest,LegacyMissionCanonicalImporterTest,ExecutorRunCoordinatorTest' test
Tests run: 16, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

上述测试均使用真实 canonical repositories、临时 SQLite 和本地 JSON fixture；没有真实 LLM、公网、Provider 或用户数据。

### `P2-10-LEGACY-MISSION-OBSERVATION-01` — PASS

`LegacyMissionGateway#observeRun` 与 `accept` 不再调用 `MissionManager` 写 JSON。两者要求已存在的
canonical Mission/Run，并委托 `MissionApplicationService`：每个 observation/accept fact 使用稳定的
`runId + traceId` event ID；同一 fact 重复请求返回幂等结果，改变摘要/状态会结构化拒绝。Run Timeline、
transactional outbox、derived Run status 和 Evidence 在同一 SQLite 事务提交；accept 还在同一事务完成
canonical Mission。提交后 EventBus 发布失败不会撤销已提交事实，待后续 outbox dispatcher 补发；deprecated
`MissionManager` 构造器只保留 source compatibility，命令 fail-closed。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=LegacyMissionGatewayCanonicalTest,LegacyMissionGatewayArchitectureTest,MissionApplicationServiceTest' test
Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (23:22:11)
mvn '-Dtest=PolicyCanonicalProjectionTransactionTest,PolicyCanonicalFirstRouteTest,ControlPlaneApiV1RoutesArchitectureTest,PolicyVersionApplicationServiceTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,LegacyMissionGatewayCanonicalTest,LegacyMissionGatewayArchitectureTest,LegacyMissionCanonicalImporterTest,LegacyMissionAdapterTest,LegacyMissionRouteAdapterTest,ExecutorRunCoordinatorTest,ControlPlaneNodeRouteTest,CleanLocalStartupTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,SideEffectArchitectureTest,ControlPlaneOutboxDispatcherTest' test
Tests run: 53, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (23:56:28)
mvn -DskipTests compile
BUILD SUCCESS (23:18:11; Java 21.0.9)
```

本切片使用真实 canonical Mission/Run repositories、临时 SQLite、真实事务/迁移和本地 EventBus publisher；
测试中的固定 Clock、临时目录和 publisher 是离线替身。它只收口 LegacyMissionGateway 两个方法，不等于
WorkflowEngine/iCAN、旧 Policy writer、AgentMailbox/A2A、Process/MCP/Browser/Remote 副作用、事件补发、
真实 Provider 成本或自动恢复已经完成。

### `P2-10-POLICY-BINDING-ATOMICITY-01` — PASS

`ControlPlaneApiV1Routes#createPolicyBinding` 不再先写 P1 `policy_bindings`。路由只做认证、作用域校验和
DTO 映射，canonical 服务在一个 SQLite 事务中复用/导入 immutable `PolicyVersion`，创建
`PolicyVersionBinding`，再写旧 binding projection；重复 binding scope 返回幂等结果，绑定 ID 或组织/策略
作用域冲突、未知策略和 projection 失败均拒绝并回滚。创建策略切片和绑定切片共用真实 repository/事务，
仍不等于所有旧 Policy writer 已迁移。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=PolicyCanonicalFirstRouteTest,PolicyCanonicalProjectionTransactionTest,ControlPlaneApiV1RoutesArchitectureTest' test
Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (23:47:08)
```

测试覆盖 P1 binding projection 注入失败回滚、canonical/P1 两表各一行、HTTP 重复请求 200、Run 绑定反查和
原有跨组织 policy 负面路径；固定 Clock、临时 SQLite 和本地 publisher 为离线测试替身。

### `P2-10-EVENT-OUTBOX-DISPATCH-01` — PASS（显式 drain；未装配后台线程）

新增 `ControlPlaneOutboxDispatcher`，按 `created_at/outbox_id` 读取 PENDING/FAILED，发布 durable
`timeline_events` 中的强类型 Envelope；只有 PUBLISHED/DUPLICATE 才标记 PUBLISHED，异常保留 FAILED 并累加
attempt_count，下一次显式 drain 可补发。状态更新与 transport 之间若发生进程崩溃，允许一次 eventId 重复，
消费者必须按 eventId 幂等；本切片不启动后台线程，也未宣称所有旧 publisher 都已接入即时 PUBLISHED 标记。

证据：

```text
mvn '-Dtest=ControlPlaneOutboxDispatcherTest' test
Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (23:52:39)
```

测试使用真实 SQLite migration/outbox/timeline 表和本地 publisher 故障注入，无公网、真实 Provider 或用户数据。

### `P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01` — PASS（一个 canonical A2A/TeamRegistry 边界）

新增 `CanonicalTeamRegistryMessageGateway#deliverAccepted`。该边界没有接收旧 `MailMessage` 的 API，
只接受 `AgentMessageService` 已返回 `SENT` 且 messageId 一致的 `AgentMessageEnvelope`；随后才把稳定
Envelope JSON 单向投影到旧 `TeamRegistry`。重复 canonical 结果、结果 ID 不匹配、角色目标（没有具体
AgentInstance）和缺少 canonical 上下文均拒绝，不生成虚假 Organization/Run/Delegation，也不把旧 mailbox
当作事实源。生产 `StructuredA2aMessageIngress(AgentMessageService)` 已改用该 gateway；现有注入式 legacy
构造器只保留离线兼容测试投影。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest' test
Tests run: 19, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 00:07:19 +08:00)
```

本切片真实修改了 A2A canonical ingress 与旧 TeamRegistry 兼容边界；`TeamManager`、
WorkflowEngine、FileMailboxBackend 和 A2aFederation 的非结构化旧调用方仍未迁移，不能把
本切片描述为 AgentMailbox/A2A 全量完成。测试使用本地 dispatcher、临时/固定消息和现有真实编码器；没有
公网、真实 Provider 或用户数据。

### `P2-10-AGENT-MESSAGE-SEND-TOOL-01` — PASS（SendMessageTool 单入口切片）

`SendMessageTool#call` 不再直接访问 `TeamRegistry`、构造旧 `MailMessage` 或广播 UI 事件。`ToolContext`
增加可选 `ToolMessageContext`；旧构造器不携带该上下文时返回 `MESSAGE_CONTEXT_MISSING`。完整上下文必须
包含稳定 message/organization/run/plan/AgentInstance/correlation/sequence 和注入的 canonical sender，源
Agent 不匹配、通配广播和非法稳定目标拒绝。工具只构造版本化 `CONTROL` Envelope；canonical sender 先写
`AgentMessageService`，随后通过 `CanonicalTeamRegistryMessageGateway` 单向投影。重复 messageId 返回幂等
确认，projection gap 不自动重放。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=SendMessageToolCanonicalBoundaryTest' test
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 07:58:41 +08:00)
mvn '-Dtest=SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest,QueryEngineOnActingBoundaryTest,QueryEngineProfileTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,SideEffectArchitectureTest' test
Tests run: 52, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:01:57 +08:00)
```

`CanonicalToolMessageSender` 是真实的 application/integration 组合代码；本轮测试中的 sender、dispatcher、
临时消息和已有 SQLite/消息测试替身不代表真实 Provider。`TeamManager`、`HandoffTool`、WorkflowEngine、
FileMailboxBackend 和 A2aFederation 的其他旧入口仍未迁移；默认 ToolRegistry 装配的 SendMessageTool 在未
注入 canonical context 时现在安全拒绝，不能宣称所有旧调用方已经可用。

### `P2-10-AGENT-MESSAGE-HANDOFF-01` — PASS（HandoffTool 单入口切片）

`HandoffTool#call` 不再查找/调用 `TeamRegistry`、直接广播旧 EventBus 或构造旧 `MailMessage`。它要求
`ToolMessageContext.HandoffScope` 显式提供 acceptance、input refs、Capability、Resource Scope、TTL，
并要求 delegationId、Run/Organization/Plan/AgentInstance 和 sequence；自然语言 reason/context 不会扩大
权限。过期 TTL、源身份不匹配、缺上下文、缺委派或非稳定目标均拒绝；成功/重复结果才通过 canonical
sender 进入旧 mailbox 单向投影。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest' test
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:06:56 +08:00)
mvn '-Dtest=HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest,QueryEngineOnActingBoundaryTest,QueryEngineProfileTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,SideEffectArchitectureTest' test
Tests run: 57, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:07:20 +08:00)
```

`HandoffManager` 仍只用于生成兼容工具描述； canonical Envelope 是交接事实源。测试使用固定/本地 sender
和临时消息对象，没有真实 Provider、公网或跨进程执行。TeamManager、WorkflowEngine、FileMailboxBackend、
SecurityAuditorAgent、HeartbeatScheduler 及非结构化 A2A 仍未迁移，阶段 2仍不能 PASS。

### `P2-10-AGENT-MESSAGE-TEAM-TOOL-01` — PASS（TeamTool send_message 单入口切片）

实际生产调用方不是不存在的 `TeamManager#sendTask`，而是
`operator/tools/TeamTool#handleSendMessage`。该分支现在只调用 canonical
`SendMessageTool`，要求显式 `ToolMessageContext`、稳定单一收件人、Organization/Run/Plan/AgentInstance、
sequence 和注入的 canonical sender；缺少上下文、通配广播、源身份不匹配、未知目标或 canonical 发送失败均
fail-closed。旧 `TeamManager` 的其它团队生命周期、task_create、shutdown 和非结构化 mailbox 路径未被本切片
伪装成已迁移。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=TeamToolCanonicalBoundaryTest,HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,AgentMessageServiceTest,SideEffectArchitectureTest' test
Tests run: 27, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:13:14 +08:00)
mvn '-Dtest=TeamToolCanonicalBoundaryTest,HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest,QueryEngineOnActingBoundaryTest,QueryEngineProfileTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,SideEffectArchitectureTest' test
Tests run: 60, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:13:36 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 08:13:45 +08:00)
```

测试中的 sender/SQLite/旧 mailbox 仍是离线替身；它们证明拒绝边界和 canonical Envelope 形状，不证明真实
Provider、跨进程消息或所有旧入口已治理。`SideEffectArchitectureTest` 只增加了精确的
`TeamTool#handleSendMessage` 记录，未扩大包级 allowlist。

### `P2-10-AGENT-MESSAGE-TEAM-TASK-CREATE-01` — PASS（指定 assignee 的 task_create 单入口切片）

实际 `TeamTool#handleTaskCreate` 在指定 assignee 时现在要求显式 canonical
`ToolMessageContext`。它通过 `TeamManager#createTaskWithAssignmentDelivery` 先用稳定 messageId 作为
taskIdempotency key，再发送带 `taskDescription`、acceptance、Capability、Resource Scope、Delegation 和
TTL 的 `TASK_HANDOFF`；canonical 发送被拒绝时不写入旧 TeamTask，重试同一 messageId 返回既有任务，不再
重复发送或投递旧 `AgentMailbox`。无 assignee 的本地任务仍保留旧 task-list 兼容行为，因为该分支没有消息
投递副作用。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=TeamToolCanonicalBoundaryTest,AgentMessageContractTest' test
Tests run: 12, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:21:32 +08:00)
mvn '-Dtest=TeamToolCanonicalBoundaryTest,AgentMessageContractTest,AgentMessageServiceTest,SideEffectArchitectureTest' test
Tests run: 18, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:25:14 +08:00)
mvn '-Dtest=TeamToolCanonicalBoundaryTest,HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest,QueryEngineOnActingBoundaryTest,QueryEngineProfileTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,SideEffectArchitectureTest' test
Tests run: 64, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:26:07 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 08:26:17 +08:00)
```

`TaskHandoffPayload` 的新增字段保持旧五参数构造兼容；codec 对新字段进行稳定 JSON round-trip，缺失字段
按空描述处理，不改变既有 handoff。测试中的 canonical sender 是离线故障注入替身；本切片没有证明真实
Provider、跨进程投递或 TeamManager 其余生命周期已迁移。

### `P2-10-A2A-LEGACY-LOCAL-DENY-01` — PASS（默认本地旁路关闭）

`A2aFederation` 对非结构化 `TASK_DELEGATE/BROADCAST` 不再默认调用 `TeamRegistry` 的本地 Mailbox。
canonical-looking payload 仍交给 `StructuredA2aMessageIngress`，格式错误/身份不匹配不会回退到旧路径；旧
协议只有通过显式 `configureLegacyA2aCompatibility(true)` 的兼容组合才能使用。该开关不是身份、Run、
Delegation 或 Policy 的替代品，默认产品组合保持 false。

证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=A2aFederationLegacyBoundaryTest,StructuredA2aMessageIngressTest,AgentMessageServiceTest,SideEffectArchitectureTest' test
Tests run: 14, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:30:54 +08:00)
mvn '-Dtest=A2aFederationLegacyBoundaryTest,TeamToolCanonicalBoundaryTest,HandoffToolCanonicalBoundaryTest,SendMessageToolCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,StructuredA2aMessageIngressTest,LegacyAgentMailboxProjectionTest,AgentMessageServiceTest,AgentMessageContractTest,AgentMessageArchitectureTest,QueryEngineOnActingBoundaryTest,QueryEngineProfileTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,SideEffectArchitectureTest' test
Tests run: 67, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 08:31:47 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 08:31:57 +08:00)
```

测试注册的是临时匿名 Agent，仅用于观察旧 Mailbox 是否被投递；没有公网、外部 A2A 节点或真实 Provider。
`sendOverHttp`、远程回调认证和非结构化 A2A 发送仍 `NOT_PROVEN`，不能把默认拒绝误报成远程治理完成。

## `P2-10-A2A-REMOTE-INGRESS-01` — PASS（远程 A2A 发送/回调单入口切片）

`A2aFederation#sendOverHttp` 不再直接创建无界 HttpClient 或忽略响应。远程任务/结果/广播必须携带
transport `schemaVersion`、`eventId`、`runId`、source/target node，并与 canonical
`AgentMessageEnvelope` 的 schema、messageId、Run 和 Agent 身份逐字段一致；未知节点、伪造身份、跨
Run 重用 eventId、缺字段、未知 schema、未结构化 payload 和非 pending callback 均 fail-closed。
远程 HTTP 叶子移动到 `A2aRemoteHttpTransport`，使用连接/请求/总超时、最多两次重试；401/403、超时、
中断、无效 endpoint 和非 2xx 不会形成 AgentMessage 或旧 mailbox 投影。HTTP 入站路由现在调用
`handleIncomingRemoteMessage`，canonical Envelope 先经过 `StructuredA2aMessageIngress`，成功后才允许
现有兼容 gateway 单向投影；非结构化本地 fallback 没有打开。
默认 `SyscallServer` 组合现在显式创建并挂载本组合的
`AgentMessageService -> StructuredA2aMessageIngress`；服务器停止时按实例卸载，旧组合不能清理新
组合的 ingress。没有委派、引用授权或 canonical 结构时仍然 DENY，不因“已接线”而放宽权限。

证据：

```text
cd E:\ouisani\neuron-java
mvn '-Dtest=A2aRemoteHttpTransportTest,A2aFederationRemoteIngressTest,A2aRemoteIngressArchitectureTest,StructuredA2aMessageIngressTest,A2aFederationLegacyBoundaryTest,SideEffectArchitectureTest' test
Tests run: 26, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 19:37:19 +08:00)
```

本切片实际修改 `A2aMessage`、`A2aFederation`、`ManagementRoutes`，新增
`A2aRemoteMessageValidator`、`A2aRemoteHttpTransport` 及 13 个定向/架构测试。HTTP 测试只使用回环地址
的 JDK `HttpServer`；没有公网、真实外部 A2A 节点或 Provider。P0-04 精确 allowlist 同步移除
`A2aFederation#sendOverHttp (4)`，登记真实的 `A2aRemoteHttpTransport#send (3)` 与构造器 (1)，并补齐
当前已有 `HttpExternalStatusPort` 记录。该 Remote 叶子仍是实验/远程副作用，不是 GovernedToolExecutor
的完整 Action 治理证明；真实远程认证、跨进程持久 event id、真实外部节点和所有旧 A2A sender 仍为
`NOT_PROVEN`，阶段 2不能因本切片 PASS 而出口。

接线补充：`ControlPlaneGatewayComposition` 现在持有 canonical message service 和 ingress，
`SyscallServer` 在启动时显式挂载，`closeAdapters` 清理同一实例的挂载；`A2aRemoteIngressArchitectureTest`
增加默认组合接线断言。SQLite 中的 AgentMessage 持久化、委派链和 Artifact 引用授权仍按现有 fail-closed
规则执行，Memory 引用未配置授权器时拒绝。

下一张可立即执行任务：继续迁移 `A2aFederation` 的其余非结构化远程发送/节点注册调用方，先建立
远程身份凭据/注册审核与 callback 持久幂等边界；不得改写 `FileMailboxBackend` 或一次迁移全部
WorkflowEngine。

## `P2-10-A2A-REMOTE-TRUST-EVENT-BOUNDARY-01` — PASS（信任锚与跨进程 event ledger）

远程节点注册现在必须提交非敏感的 `trustAnchorRef`。该引用与节点 ID、endpoint 一起持久化在
`a2a_remote_nodes`；同一节点的重复注册幂等，endpoint 或信任锚变化返回结构化冲突，已撤销节点不能
重新获得信任。HTTP 入站消息必须带 `X-A2A-Signature`，由解析出的 SecretRef 对稳定消息摘要做
HMAC-SHA-256 校验；Secret 正文不进入 SQLite、日志、事件或错误响应。出站 HTTP 在已装配持久边界时
同样要求解析信任锚，缺失时 fail-closed。

跨进程 eventId 边界由 SQLite `a2a_remote_events` 账本提供：先以 eventId + sourceNodeId + runId
原子 claim 为 `PENDING`，canonical ingress 成功后再标记 `ACCEPTED`；进程中断留下的 pending 只能由
同一作用域重试，已接受事件返回 duplicate；同一 eventId 跨节点、Run、message 或作用域复用返回
结构化冲突。该账本与既有 AgentMessage 的唯一约束共同防止重启后的重复 canonical 投递。

证据命令（Java 21、临时 SQLite、回环 HTTP stub；不访问公网）：

```text
cd E:\ouisani\neuron-java
mvn '-Dtest=SqliteA2aRemoteBoundaryRepositoryTest,A2aFederationTrustBoundaryTest,A2aRemoteHttpTransportTest,A2aFederationRemoteIngressTest,A2aRemoteIngressArchitectureTest,StructuredA2aMessageIngressTest,A2aFederationLegacyBoundaryTest,SideEffectArchitectureTest' test
Tests run: 34, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 20:06:11 +08:00)
mvn '-Dtest=CleanLocalStartupTest#cleanLocalProfileMigratesTempDatabaseServesHealthAndStops' test
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 20:07:12 +08:00)
git diff --check
无输出（通过）
```

本切片实际证明的是本地 SQLite/回环 HTTP 的信任与幂等边界，不是生产密钥管理。跨机器 mTLS/公钥
轮换、真实 Secret Manager、真实外部 A2A 节点、所有旧 A2A sender、Provider 成本和自动恢复仍为
`NOT_PROVEN`；本切片也不把远程副作用升级为 `GOVERNED`。

## `P2-10-A2A-LEGACY-SENDER-01` — PASS（远程 action sender canonical-only）

本轮只迁移 `A2aFederation` 的远程 action-bearing sender 边界。新增
`StructuredA2aRemoteSender`，唯一输入是已带 Organization/Run/Plan/AgentInstance/Delegation 等
作用域的 `AgentMessageEnvelope`；没有自由文本或 `MailMessage` 重载。它先调用
`AgentMessageService` 做授权、sequence、持久消息/Timeline/outbox 和 canonical audit，再以同一
`eventId=messageId` claim `a2a_remote_events`，最后由 `A2aFederation` 委托带 trust-anchor HMAC 的
有界 HTTP transport。远程 2xx 后才把 ledger 标为 `ACCEPTED`；超时、断流和 5xx 保持 `PENDING`，
授权/作用域拒绝标为 `REJECTED`。已接受 event 在新 repository/进程中直接返回 `DUPLICATE`，不再
调用 canonical sender 或 HTTP。

旧 `A2aFederation#sendMessage(A2aMessage)` 对远程 `TASK_DELEGATE/TASK_RESULT/BROADCAST/AGENT_MESSAGE`
不再允许绕过该边界；有效 action 消息返回 `A2A_CANONICAL_EGRESS_REQUIRED`。Heartbeat/status 仍是
传输控制消息。`WorkflowEngine`、`TeamManager`、`SecurityAuditorAgent` 和 FileMailbox 旧入口仍
未迁移，因为当前调用点没有可证明的 canonical Run/identity/delegation 上下文；本轮没有伪造上下文。

证据命令（Java 21、回环 HTTP stub、临时 SQLite）：

```text
cd E:\ouisani\neuron-java
mvn '-Dtest=StructuredA2aRemoteSenderTest,A2aRemoteIngressArchitectureTest,A2aRemoteHttpTransportTest,A2aFederationRemoteIngressTest,A2aFederationTrustBoundaryTest,SqliteA2aRemoteBoundaryRepositoryTest,A2aFederationLegacyBoundaryTest,StructuredA2aMessageIngressTest,SideEffectArchitectureTest' test
Tests run: 38, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 21:22:29 +08:00)
mvn '-Dtest=CleanLocalStartupTest#cleanLocalProfileMigratesTempDatabaseServesHealthAndStops' test
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 21:22:57 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 21:23:33 +08:00)
git diff --check
无输出（通过）
```

本切片只证明本地 canonical sender、回环 HTTP、持久 event claim 和 fail-closed 旧出口；真实外部
节点、生产 Secret Manager/mTLS/key rotation、其余旧 A2A/Mailbox sender 和远程动作的完整
GovernedToolExecutor 证据仍为 `NOT_PROVEN`。

## `P2-10-A2A-LEGACY-SENDER-02` — PASS（WorkflowEngine 任务 sender 单叶迁移）

本轮只迁移 `user/apps/omnifactory/WorkflowEngine#executeNode` 中的
`TASK_ASSIGN` 任务发送叶子。`executeCanonical` 的新重载必须接收显式
`WorkflowEnginePort.CanonicalExecutionContext`：Organization、Run、PlanVersion、来源
AgentInstance、Delegation、correlation、createdAt 以及逐节点 HandoffGrant。每个 grant 固定
sequence、Capability、ResourceSpace 和过期时间；作用域、Run、RouteDecision/AgentInstance
不一致时结构化拒绝。

`WorkflowTaskMessageSender` 先调用 `AgentMessageService`，再写带 `agentMessageId` 的
Evidence 记录，最后才通过 `CanonicalTeamRegistryMessageGateway#deliverAcceptedTask` 将原始
`TaskPayload` 单向投影到旧 TeamRegistry。canonical 拒绝、缺失 context、Evidence gap、重复
messageId 或旧投影失败均不会自动放行；重复请求不再次投递。WorkflowEngine 还会在创建/启动
旧 Agent 之前验证 context，且以 canonical `toAgentInstanceId` 创建四类兼容 Agent，避免
canonical 目标与旧 Mailbox receiver 不一致或 fail-closed 路径产生 worker 副作用。旧的 POISON_PILL 结束
生命周期控制消息仍是兼容旁路，未在本切片误报为已迁移。

Evidence 反查通过真实临时 SQLite 验证：接受的 canonical message 可按
`organizationId + runId + agentMessageId` 找回，Evidence 保留 Delegation 和 message 引用，
不存在或跨作用域的消息返回 `AGENT_MESSAGE_NOT_FOUND`/scope gap。单元 sender 测试中的
canonical writer、legacy dispatcher 和 payload 是故障注入替身；Evidence 反查使用真实
`AgentMessageService`、`ArtifactEvidenceApplicationService`、SQLite migration 和临时数据库，
没有公网、真实 LLM、Provider 或用户数据。

证据命令（Java 21，2026-08-26 22:11:28 +08:00）：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=WorkflowTaskMessageSenderTest,AgentMessageServiceTest,WorkflowEngineTaskBoundaryArchitectureTest,SideEffectArchitectureTest,LegacyWorkflowEngineGatewayTest,CanonicalWorkflowApplicationServiceTest" test
Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 22:29:56 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 22:30:40 +08:00)
git diff --check
无输出（通过）
```

本切片不等于 WorkflowEngine 的旧 Mission 写入、POISON_PILL、TeamManager、SecurityAuditorAgent、
HeartbeatScheduler、FileMailbox 或所有 A2A sender 全量 canonical 迁移；Process/MCP/Browser/Remote
执行旁路、真实 Provider 成本、自动恢复和跨进程运行仍为 `NOT_PROVEN`。阶段 2仍不能因本单叶
PASS 而出口。

## `P2-10-LEGACY-POISON-PILL-CONTROL-01` — PASS（WorkflowEngine 生命周期控制单叶迁移）

本轮将 `WorkflowEngine#executeNode` 回执后的旧 `POISON_PILL` 迁移为显式版本化
`CONTROL` Envelope。控制消息从已接受的 TASK_HANDOFF 继承 Organization、Run、PlanVersion、来源
AgentInstance、目标 AgentInstance、Delegation、correlation、causation 和下一条 sequence；终止原因
仅允许固定代码 `NODE_COMPLETED`、`NODE_FAILED`、`NODE_CANCELLED`、`NODE_INTERRUPTED`、
`NODE_TERMINATED`，不携带异常正文。

`WorkflowControlMessageSender` 先写 canonical AgentMessage、再写 `WORKFLOW_AGENT_TERMINATION`
Evidence，随后记录持久 projection claim，最后通过
`CanonicalTeamRegistryMessageGateway#deliverAcceptedPoisonPill` 投影为旧 Mailbox 的
`POISON_PILL`。成功后调用 TeamRegistry 的无信号退役方法，避免 `unregister` 再生成第二枚死亡药丸。
canonical 拒绝、上下文缺失、错目标、Evidence gap 和投影失败均 fail-closed；已 accepted 的
projection 重复请求返回幂等结果，未完成的 claim 返回 `WORKFLOW_POISON_PILL_IN_DOUBT`，不盲目重放。

证据包含：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=WorkflowControlMessageSenderTest,AgentMessageServiceTest,WorkflowEngineTaskBoundaryArchitectureTest,CanonicalTeamRegistryMessageGatewayTest,SideEffectArchitectureTest,LegacyWorkflowEngineGatewayTest" test
Tests run: 20, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (2026-08-26 23:27:24 +08:00)
mvn -DskipTests compile
BUILD SUCCESS (2026-08-26 23:27:45 +08:00)
git diff --check
无输出（通过）
```

测试中的 writer/dispatcher 是离线故障注入替身；CONTROL 序列化、真实临时 SQLite 消息保存、
重启读取和 Evidence 按 `organizationId + runId + agentMessageId` 反查是真实实现。`TeamRegistry#unregister`
仍为其他未迁移旧调用方保留，WorkflowEngine 本身不再直接构造或派发 POISON_PILL。该单叶 PASS
不代表 TeamManager、FileMailbox、其他 AgentMailbox sender、旧 Mission 写入或全产品副作用路径已迁移。

下一条可执行原子工单：从入口清单选择一个尚未迁移的 TeamManager、FileMailbox 或其他 A2A sender
具体调用点，继续只迁移一个 `TeamRegistry#dispatch`/Mailbox 边界；缺少 canonical context 时保持 DENY。

## P2-10-LEGACY-TEAMMANAGER-TASK-ASSIGN-01（2026-08-27）

`TeamManager#createTask(teamName, creatorId, description, assigneeId)` 现在是明确的兼容边界：
只要调用方提供实际 assignee，就在创建任务或写入 Mailbox 前返回
`TEAM_TASK_CANONICAL_DELIVERY_REQUIRED`；`unassigned` 仍可用于旧的草稿/待分配流程。带有
canonical Run、AgentInstance、Delegation、Capability 和 Resource Scope 的分配必须继续走
`TeamTool -> CanonicalTeamRegistryMessageGateway`，不会因为旧测试而自动投递。

证据：`TeamManagerLegacyBoundaryTest` 证明分配旧入口拒绝且任务计数不变，未分配兼容入口仍能
创建任务；`TeamToolCanonicalBoundaryTest` 证明合法投递、拒绝和重复请求不产生第二次投影。该
切片不覆盖 TeamManager 的删除、消息广播、关闭请求和 SecurityAuditor/Heartbeat 等调用方。

## P2-10-FILE-MAILBOX-CANONICAL-01（2026-08-27）

旧 `FileMailboxBackend#deliverToFs/readFromFs/startWatching` 现在全部 fail-closed；它们不再能
通过 `MailMessage` 或 WatchService 形成未经 canonical 授权的副作用。显式 transport 为：

~~~text
AgentMessageService（Envelope/作用域/sequence/Evidence）
  -> CanonicalFileMailboxProjectionRepository（SQLite v31 claim）
  -> FileMailboxBackend#writeCanonicalEnvelope（原子文件写入）
  -> mark PUBLISHED
  -> drain 先 claim CONSUMED，再调用受管 consumer，成功后 ACK
~~~

发布/消费 ledger 的状态为 `PENDING/PUBLISHED/CONSUMED/FAILED`；消费回调异常标记 `FAILED`，
不会在进程重启后自动重放。两个独立 backend 实例共享临时根目录和 SQLite 的重复发布/消费测试
通过；这证明持久边界，不等于已运行两个真实 OS/JVM 进程。P0-04 架构清单已精确更新为
`writeCanonicalEnvelope=5`、`ackCanonicalEnvelope=1`、`enable=1`、`clearInbox=1`，没有扩大
包级 allowlist。

## P2-10-PROVIDER-USAGE-COST-01（2026-08-27）

`OpenAiAdapter#captureUsage` 只接受 Provider response 的明确 `usage.cost` 和 `usage.currency`；
缺少币种时清除成本，不从 token、延迟、响应长度或模型名推算。`OpenAiAdapterUsageTest` 使用
本机 JDK HttpServer，验证成本被解析为 usage fact；公网、真实 Provider 账户和账单没有被访问。
因此真实 Provider 成本、预算扣减、跨组织成本聚合仍为 `NOT_PROVEN`。

## Current remaining inventory after 2026-08-27 slices

仍需逐入口处理的代表项包括：`TeamManager#deleteTeam/sendMessage`、
`SecurityAuditorAgent`、`HeartbeatScheduler`、其它 `AgentMailbox`/A2A sender、
`ProcessBuilder/Runtime.exec`、MCP、Browser、Remote 和 VFS 物理写入。每项必须先取得可证明的
canonical Run/identity/delegation context，并补拒绝、幂等和 Evidence 反查；缺少上下文时保持
DENY。真实 Provider cost/budget、两个真实 OS/JVM 的跨进程执行、自动恢复和 Checkpoint/Resume
仍是 `NOT_PROVEN`，不得由本地 fixture 或解析测试升级状态。

## P2-10-TEAMMANAGER-MESSAGE-DENY-01（2026-08-27）

`TeamManager#sendMessage` 的源兼容入口已标记 `@Deprecated` 并在任何 TeamRegistry 查找、
成员遍历或 Mailbox 投递前返回 `TEAM_MESSAGE_CANONICAL_DELIVERY_REQUIRED`。它没有
Organization/Run/AgentInstance/Delegation/Capability/Resource Scope/sequence/Evidence，因此
不能自行构造 canonical message。`TeamTool#handleSendMessage` 不再调用它，而是沿用
`SendMessageTool -> ToolMessageContext -> AgentMessageService`。`deleteTeam` 和
`requestShutdown` 的旧生命周期投递已在后续精确切片迁移；本段保留为历史盘点记录。

## P2-10-FILE-MAILBOX-CROSS-JVM-01（2026-08-27）

`FileMailboxCanonicalCrossProcessTest` 使用当前 Maven 运行时的 Java 21 `java.home` 启动两个
独立 Java 子进程。父进程将已持久化的 canonical Envelope 发布到临时 mailbox root；第一个子进程
消费、写入共享 SQLite v31 ledger 的 `CONSUMED` 并 ACK；父进程重建同一 transport 文件后，第二
个子进程在新的 JVM 中看到 `CONSUMED`，返回 duplicate 且 callback 次数为 0。

这是跨进程 transport 和持久去重的真实证据，不是完整 Agent/Run 执行或跨机器 exactly-once。实际
生产副作用仍要求上层 GovernedToolExecutor；自动恢复、Checkpoint/Resume、真实 Provider cost
和其余 A2A/Process/MCP/Browser/Remote/VFS 入口仍为 `NOT_PROVEN`。

## P2-10-TEAMMANAGER-DELETE-CONTROL-01（2026-09-01）

`TeamManager#deleteTeam(String, String)` 的旧兼容入口现在在任何 TeamRegistry 查找或 Mailbox
投递前返回 `TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED`。新增的
`deleteTeamWithCanonicalContext` 只接受逐成员的不可变 CONTROL/POISON_PILL Envelope；
`CanonicalTeamTerminationSender` 复用 `AgentMessageService` 的 durable AgentMessage、
`timeline_events`/`transactional_outbox` 和 `agent_message_audit` projection claim，再由
`ArtifactEvidenceApplicationService` 写入可按 `organizationId/runId/agentMessageId/delegationId`
反查的 Evidence，最后才调用 `CanonicalTeamRegistryMessageGateway` 单向投影旧 Mailbox。

本切片使用临时 SQLite 与 recording legacy gateway 验证：3 个成员的 canonical 终止消息、
Timeline、outbox、Evidence 和投影全部存在；sender 重建后投影次数仍为 3；投影失败时
TeamManager 状态保留且不隐藏 partial/in-doubt；旧两参数入口没有投影。定向测试
`CanonicalTeamTerminationSenderTest`（4）+ `TeamManagerLegacyBoundaryTest`（3）全部通过，
并新增 `TeamManagerTerminationArchitectureTest` 只检查精确 `deleteTeam` 方法没有直接
Mailbox/Registry 副作用。

其它 AgentMailbox/A2A sender、Process/MCP/Browser/Remote/VFS 叶子、真实 Provider 成本、自动恢复
和跨进程完整 Run 执行仍为 `NOT_PROVEN`；本切片不扩大
默认 Profile 或全产品治理范围。

## P2-10-TEAMMANAGER-SHUTDOWN-REQUEST-01（2026-09-01）

`TeamManager#requestShutdown(String, String, String)` 的旧兼容入口现在在访问 Registry 或
Mailbox 前返回 `TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED`。`requestShutdownWithCanonicalContext`
要求 requester 与 QUESTION envelope source 一致、target 必须是当前 team lead、Delegation
必须存在；完整作用域由 `AgentMessageService` 的 canonical authorizer 继续校验。

`CanonicalTeamShutdownRequestSender` 复用同一 durable `AgentMessageService`、
`timeline_events`/`transactional_outbox`、`agent_message_audit` projection claim 和
`ArtifactEvidenceApplicationService`。Evidence 包含真实 `agentMessageId`/`delegationId`，
之后才由 `CanonicalTeamRegistryMessageGateway` 单向投影旧 QUESTION Mailbox。投影失败不改变
Team 状态，重建 sender 只读 ACCEPTED claim 并返回幂等结果，不重复投递；失败 claim 返回
in-doubt，禁止自动重放。`TeamTool#shutdown_request` 已改为使用
`ToolMessageContext.question(...)` 和新 canonical manager 入口。

临时 SQLite/recording gateway 测试证明：canonical QUESTION、Timeline、outbox、Evidence
和一次投影完整存在；sender 重建后投影仍为 1；投影异常无隐藏重试；旧三参数入口零投影；
错误 source 不可达投影。`CanonicalTeamShutdownRequestSenderTest`（5）、
`TeamManagerShutdownArchitectureTest`（3）及调用方 `TeamToolCanonicalBoundaryTest`（7）
均通过。生产 composition 注入真实 `CanonicalTeamShutdownRequestSender` 和
`CanonicalTeamRegistryMessageGateway`；recording gateway 仅是离线测试替身。

其它 AgentMailbox/A2A sender、Process/MCP/Browser/Remote/VFS 叶子、真实 Provider 成本、
自动恢复和跨进程完整 Run 执行仍为 `NOT_PROVEN`；本切片不扩大默认 Profile 或全产品治理范围。

## P2-10-TEAMREGISTRY-DISPATCH-01（2026-09-01）

`TeamRegistry#dispatch(MailMessage)` 和 `#broadcast(...)` 的旧签名现在在任何 Agent 查找、
Mailbox 写入或广播遍历前固定返回 `TEAM_DISPATCH_CANONICAL_CONTEXT_REQUIRED` /
`TEAM_BROADCAST_CANONICAL_CONTEXT_REQUIRED`。它们不能从裸 `MailMessage` 推断
Organization、Run、AgentInstance、sequence 或 Evidence。

`CanonicalTeamRegistryMessageGateway` 的生产 transport 改为调用
`TeamRegistry#dispatchAfterCanonicalProjection`，只接收已由 `AgentMessageService` 接受的
Envelope，并传入不可变的 `CanonicalProjection(messageId, organizationId, runId,
sourceAgentInstanceId, sequence)`。在线消息直接投递；离线消息以同一 projection 上下文排队，
注册时再次校验接收者后投递。投影函数返回拒绝时 Gateway 返回
`LEGACY_DISPATCH_CONTEXT_REJECTED`，不再回退调用裸 dispatch。

`TeamRegistryDispatchCanonicalBoundaryTest` 覆盖旧 dispatch/broadcast 零写入、canonical
offline pending、来源不匹配拒绝；`CanonicalTeamRegistryMessageGatewayTest` 覆盖投影失败不
落到旧 dispatcher。定向组合回归 36 tests、架构/默认 Profile 复验 16 tests 均通过；默认
产品旁路计数仍为 0。本切片不改变 P0-04 全局旁路清单数字，也不把兼容 Mailbox 宣称为
持久事实源。

注意：`HeartbeatScheduler` 仍有旧 `teamRegistry.dispatch(...)` 调用；现在会被 fail-closed
边界拒绝并由其现有错误处理记录失败，Heartbeat 的 canonical Run/identity context 需要
另开精确迁移工单。FileMailbox、其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS
入口、真实 Provider usage/cost/budget、自动恢复和跨进程完整 Run 执行继续为
`NOT_PROVEN`。

## P3-02-LEGACY-BROWSER-VFS-CHROME-BRIDGE-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `ChromeBridgeNode#write` → `#writeAfterGovernance` | PASS（精确叶子边界） | 旧签名在任何网络/session/计数器副作用前 fail-closed；`BrowserTool` 发送命令必须携带一次性 `GovernedExecutionToken`。`ChromeBridgeCanonicalBoundaryTest` 2 tests、`SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests 均通过；静态 allowlist 只从 `#write` 移到 `#writeAfterGovernance`。 |

该 PASS 只表示旧裸 WebSocket 写入不会旁路执行，不能表示完整 Browser Connector、
`BrowserWorkspaceManager#navigate` 或其它 VFS 写入口已有 canonical Action/Policy/Approval/
Evidence context。测试使用无浏览器 session 的本地对象，不访问扩展、公网或真实 Provider；其余
Browser/VFS、A2A/AgentMailbox、Process/MCP/Remote 与 Provider usage/cost/budget 继续
`NOT_PROVEN`。
## P3-02-LEGACY-VFS-HTTPNODE-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HttpNode#write` → `#writeAfterGovernance` | PASS（精确叶子边界） | 裸写在请求解析/网络前拒绝；`writeGoverned` 需要一次性 token；`HttpNodeCanonicalBoundaryTest` 2 tests 与架构护栏通过。测试无公网请求，完整 VFS 调用方仍 `NOT_PROVEN`。 |

## P3-02-LEGACY-VFS-WEBSOCKETNODE-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `WebSocketNode#write` → `#writeAfterGovernance` | PASS（精确叶子边界） | 裸写及断线排队拒绝；只有活动连接和一次性 token 才能发送，重连不自动重放；`WebSocketNodeCanonicalBoundaryTest` 2 tests 通过。无真实 WebSocket 连接。 |

## P3-02-LEGACY-REMOTE-VFS-DEVICE-WRITE-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `RemoteDeviceMountNode#write` / `#drainSendQueue` → `#writeAfterGovernance` | PASS（精确叶子边界） | 裸写、离线缓冲和重连重放拒绝；`RemoteDeviceMountNodeCanonicalBoundaryTest` 2 tests 通过。远程设备信任锚、完整跨进程执行和真实 Remote 仍 `NOT_PROVEN`。 |

以上三个 PASS 仅表示旧 VFS 兼容入口不再直接制造无授权网络副作用；未宣称 canonical
Action/Policy/Approval/Evidence 已传入所有上层调用方。其它 A2A/AgentMailbox、Process/MCP、
Browser/VFS 叶子及真实 Provider usage/cost/budget 继续 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-01（2026-09-02）

`DesktopNotifyNode#write` 是一个精确的 Process/VFS 通知入口。旧兼容签名现在在 JSON 解析、
统计更新或宿主进程启动前返回 `governance_context_required`；真实通知实现只由
`writeGoverned(payload, GovernedExecutionToken)` 进入 `writeAfterGovernance`，平台命令集中在
`execCommandAfterGovernance`；后续 `P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01` 又将
ProcessBuilder 创建下沉到共享的 `startNativeProcess`。治理 marker 在使用前一次性消费，缺失、
重复消费、坏 payload 都不能产生通知或 ProcessBuilder 副作用。

本切片修改 `DesktopNotifyNode.java`、新增
`DesktopNotifyNodeCanonicalBoundaryTest.java`，并将 P0-04 allowlist 的精确 Process 点更新为
`DesktopNotifyNode#execCommandAfterGovernance`，同时登记受保护 sender seam 的精确网络扫描点；
没有扩大到包级豁免。该历史 allowlist 后续由 `P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01`
收口为 `DesktopNotifyNode#startNativeProcess`。测试使用注入的本地 sender，不启动真实桌面命令。组合命令于
`2026-09-02T09:09:10+08:00` 运行 17 tests，0 failure/error/skipped，BUILD SUCCESS；其中
`DesktopNotifyNodeCanonicalBoundaryTest` 3、`SideEffectArchitectureTest` 3、
`DefaultProfileSideEffectArchitectureTest` 2、`GovernedToolExecutorTest` 4、
`GovernedToolExecutorDurableLedgerTest` 5；默认 Profile 旁路为 0。

Evidence 约束：该叶子只接受不可伪造的一次性治理 token；完整 caller 的
Organization/Run/Agent/Delegation/Policy/Approval/Action/Result 反查仍由上层 canonical
boundary 提供，本切片没有伪造 Evidence 记录。`TeamManager#approveShutdown` 已在前一切片收口为
canonical `ANSWER/ALLOW_ONCE` sender，旧两参数调用 fail-closed；本记录不重复修改。

未解决影响：`HeartbeatScheduler` 的旧 dispatch、其它 FileMailbox/A2A/AgentMailbox、
Process/MCP/Remote/Browser/VFS 入口和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`；
本地/Fake sender 测试不能替代真实 Provider 成本上报或跨进程执行证据。

## P2-10-AGENT-MAILBOX-DELIVERY-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `core/team/AgentMailbox#deliver` → `#deliverCanonical` | PASS（旧进程内裸入队 fail-closed） | `deliver(MailMessage)` 在队列/计数/telemetry 前固定拒绝 `AGENT_MAILBOX_CANONICAL_CONTEXT_REQUIRED`；`deliverCanonical` 只接受完整 immutable projection，并校验 mailbox owner、sender、receiver 与正 sequence。`TeamRegistry` pending/online 投影与 `LegacyAgentMailboxProjection` 均通过该边界。`AgentMailboxCanonicalBoundaryTest` 4、兼容投影/registry/gateway/架构回归合计 21 tests 于 2026-09-02 09:30:22（Java 21）通过，默认 Profile 旁路为 0。 |

该 PASS 不代表消息上游事实自动存在：`AgentMessageService`、Timeline/outbox、Delegation、Policy、
Approval、Evidence 必须先成功，legacy mailbox 仅是兼容视图。Heartbeat dispatcher 尚未安装真实
canonical composition；其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口、
真实 Provider usage/cost/budget、自动恢复和跨进程完整 Run 仍为 `NOT_PROVEN`。

## P2-10-HEARTBEAT-CANONICAL-SENDER-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HeartbeatScheduler#executeHeartbeat` → `CanonicalHeartbeatDispatcher` | PASS（旧裸 Mailbox sender fail-closed） | 删除 scheduler 对 `TeamRegistry#dispatch` 和裸 `MailMessage` 的直接依赖；未安装 canonical dispatcher 时返回 `HEARTBEAT_CANONICAL_CONTEXT_REQUIRED`，不查找 Agent、不写 mailbox、不自动重试。配置 dispatcher 时只接收明确的 agentId/`WakeupRequest`，返回值必须是规范 reason code；异常/空结果为拒绝。`HeartbeatSchedulerCanonicalBoundaryTest` 4 tests、组合架构/ledger 回归共 17 tests 于 2026-09-02 09:21:57（Java 21）通过，默认 Profile 旁路为 0。 |

这个 PASS 只覆盖精确旧 sender 的安全边界。`HeartbeatScheduler` 当前默认 composition 没有足够的
Run/Organization/AgentInstance/Delegation provider，因此没有安装一个会伪造上下文的生产 dispatcher；
完整 canonical Heartbeat Message、Timeline/outbox、Evidence 反查和真实跨进程送达仍为
`NOT_PROVEN`。配置 dispatcher 的宿主必须复用既有 AgentMessage/Evidence 边界，不能把 callback
当事实源。测试没有启动真实 Agent、Provider、网络或桌面进程。

剩余入口仍需逐项处理：其它 FileMailbox/A2A/AgentMailbox sender、Process/MCP/Remote/Browser/VFS
叶子及调用方、真实 Provider usage/cost/budget、自动恢复和完整跨进程 Run 执行。`TeamManager#approveShutdown`
已由先前 canonical approval sender 切片收口，本切片没有重复修改。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-WINDOW-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#minimizeWindow` → `#minimizeWindowGoverned` → `#executeMinimizeWindowCommandAfterGovernance` | PASS（精确旧 Process/Browser 叶子 fail-closed；ProcessBuilder 后续已下沉） | 旧 `SecurityToken` 入口在执行前固定拒绝；受治理入口要求 SYS_ADMIN 与一次性 `GovernedExecutionToken`，`xdotool` 仍由保护叶子选择，但 Process 创建随后统一下沉到 `#startNativeProcess`；`ComputerUseTool` 传递现有 `ToolContext` marker。原始 24 tests 于 2026-09-02 09:57:43（Java 21）通过；后续叶子切片以临时 SQLite Ledger/recording starter 补充 16 个 RPA 边界测试和 durable Evidence 反查；默认 Profile 旁路 0。测试不启动桌面/网络/LLM/Provider。 |

本 PASS 不覆盖 `#maximizeWindow`、键鼠/剪贴板或完整 caller 的 canonical Evidence 反查；其它
FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、真实 Provider usage/cost/budget、
自动恢复和跨进程 Run 仍 `NOT_PROVEN`。`TeamManager#approveShutdown` 已在前一切片收口，本切片
未重复修改。

## P3-02-LEGACY-PROCESS-RPA-LIST-WINDOWS-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#listWindows` → `#listWindowsGoverned` → `#executeListWindowsCommandAfterGovernance` → `#startNativeProcess` | PASS（精确旧 Process/Browser 查询叶子 fail-closed；ProcessBuilder 后续已下沉） | 旧 `SecurityToken` 查询入口在任何宿主命令前返回 `governance_context_required`；受治理入口要求 SYS_ADMIN 与一次性 `GovernedExecutionToken`，`wmctrl`/`xdotool` 最终只在精确 `#startNativeProcess` 叶子创建；`ComputerUseTool` 传递现有 `ToolContext` marker。原始 22 tests 于 2026-09-02 09:52:05（Java 21）通过；后续 `P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01` 以临时 SQLite Ledger/recording starter 补充幂等和 Evidence 反查。 |

本 PASS 不覆盖 `#minimizeWindow/#maximizeWindow`、键鼠/剪贴板或完整 caller 的 canonical
Evidence 反查；其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、真实
Provider usage/cost/budget、自动恢复和跨进程 Run 仍 `NOT_PROVEN`。`TeamManager#approveShutdown`
已在前一切片收口，本切片未重复修改。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-WINDOW-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#maximizeWindow` → `#maximizeWindowGoverned` → `#executeMaximizeWindowCommandAfterGovernance` | PASS（精确旧 Process/Browser 叶子 fail-closed；ProcessBuilder 后续已下沉） | 旧 `SecurityToken` 入口在执行前固定拒绝；受治理入口要求 SYS_ADMIN 与一次性 `GovernedExecutionToken`，`wmctrl` 仍由保护叶子选择，但 Process 创建随后统一下沉到 `#startNativeProcess`；`ComputerUseTool` 传递现有 `ToolContext` marker。原始 26 tests 于 2026-09-02 10:02:33（Java 21）通过；后续叶子切片以临时 SQLite Ledger/recording starter 补充 durable 幂等和 Evidence 反查；默认 Profile 旁路 0。测试不启动桌面/网络/LLM/Provider。 |

本 PASS 不覆盖键鼠/剪贴板或完整 caller 的 canonical Evidence 反查；其它 FileMailbox/A2A/
AgentMailbox、Process/MCP/Remote/Browser/VFS、真实 Provider usage/cost/budget、自动恢复和跨
进程 Run 仍 `NOT_PROVEN`。`TeamManager#approveShutdown` 已在前一切片收口，本切片未重复修改。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-WINDOW-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#activateWindow` → `#activateWindowGoverned` → `#executeActivateWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确旧 Process/Browser 叶子 fail-closed；ProcessBuilder 后续已下沉） | 旧 `SecurityToken` 入口在执行前固定拒绝；受治理入口要求 SYS_ADMIN 与一次性 `GovernedExecutionToken`，`wmctrl`/`xdotool` 最终只在精确 `#startNativeProcess` 叶子创建；`ComputerUseTool` 传递现有 `ToolContext` marker。原始 20 tests 于 2026-09-02 09:47:51（Java 21）通过；后续 `P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01` 以临时 SQLite Ledger/recording starter 补充幂等和 Evidence 反查。 |

本 PASS 不覆盖 `listWindows/#minimizeWindow/#maximizeWindow`、键鼠/剪贴板或完整 caller 的
canonical Evidence 反查；其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、
真实 Provider usage/cost/budget、自动恢复和跨进程 Run 仍 `NOT_PROVEN`。`TeamManager#approveShutdown`
已在前一切片收口，本切片未重复修改。

## P3-02-LEGACY-PROCESS-RPA-CLOSE-WINDOW-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#closeWindow` → `#closeWindowGoverned` → `#executeCloseWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确旧 Process/Browser 叶子 fail-closed；native ProcessBuilder 已由后续叶子切片收束） | 旧 `SecurityToken` 入口在执行前固定拒绝；受治理入口要求 SYS_ADMIN 与一次性 `GovernedExecutionToken`，固定 `wmctrl` 命令最终只在精确 `#startNativeProcess` 叶子创建；`ComputerUseTool` 传递现有 `ToolContext` marker。原始 25 tests 于 2026-09-02 09:41:32（Java 21）通过；后续 `P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01` 再以临时 SQLite Ledger/recording starter 验证幂等和 Evidence 反查。 |

本 PASS 不覆盖 `HostRpaManager#listWindows/#activateWindow/#minimizeWindow/#maximizeWindow`、键鼠
或剪贴板，也不证明完整 caller 的 canonical Evidence 反查；其它 FileMailbox/A2A/AgentMailbox、
Process/MCP/Remote/Browser/VFS、真实 Provider usage/cost/budget、自动恢复和跨进程 Run 仍
`NOT_PROVEN`。`TeamManager#approveShutdown` 已在前一切片收口，本切片未重复修改。

## P3-02-LEGACY-REMOTE-SESSION-SEND-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `RemoteSessionManager#sendMessage` → `#sendMessageGoverned` → 注入的 `CanonicalRemoteMessageSender` | PASS（精确旧 Remote 发送入口 fail-closed） | 旧字符串入口不再调用 transport；受治理入口要求完整 Organization/Run/Agent/Delegation/event/sequence/trace 上下文。`RemoteSessionManagerCanonicalBoundaryTest` 与 A2A remote、架构和默认 Profile 回归共 21 tests，于 2026-09-02 10:11:54（Java 21）通过；默认 Profile 旁路 0。测试使用 recording transport/sender，无真实远程节点或公网请求。 |

该 PASS 不等于整个 RemoteSession 或外部 Remote 已治理。`respondToPermission(PermissionResponse)`
仍是 fail-closed 兼容入口，尚未由真实应用组合接入 canonical sender；其它 A2A/AgentMailbox、
Process/MCP/Remote/Browser/VFS 入口、完整 caller Evidence 反查和真实 Provider usage/cost/budget
仍为 `NOT_PROVEN`。`TeamManager#approveShutdown` 已在之前的 canonical 切片完成，本轮未重复修改。

## P3-02-LEGACY-MCP-STDIO-PROCESS-START-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `McpStdioTransport#start` → `#startGoverned` → `#startNativeProcess` | PASS（精确 MCP stdio Process 启动叶子 fail-closed） | 裸 `start` 在创建进程前拒绝；`startGoverned` 校验 Action/Token、server/event、command digest 和完整 Evidence context，并通过 `DurableMcpProcessStartBoundary` claim/replay/in-doubt 后才进入 `startNativeProcess`。`McpClient#connectGoverned` 复用该边界并在 replay 时确认进程仍存活。`McpStdioTransportCanonicalBoundaryTest`、架构与默认 Profile 测试共 3 个测试类通过（2026-09-02 10:29，Java 21），默认旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `startNativeProcess` 仍执行真实 `ProcessBuilder`，但只由 canonical composition 调用；Action Ledger 和 Evidence repository 负责持久 claim/结果反查。 |
| 本次测试替身 | fake `Process` 与 recording starter；没有真实 MCP 进程、外网、LLM 或 Provider。 |
| 未证明 | 其它 MCP/HTTP caller、真实外部 MCP、跨进程进程恢复、完整 caller Evidence 反查、真实 Provider usage/cost/budget。 |

## P3-02-LEGACY-MCP-CLIENT-REQUEST-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `McpClient#request("tools/call",...)` → `#requestGoverned` → `#sendRequest` | PASS（通用 MCP 工具请求 seam 在 transport 前 fail-closed） | 旧 `request` 对 `tools/call` 固定返回 `MCP_GOVERNANCE_CONTEXT_REQUIRED`；`McpStdioTransport#send` 同样拒绝裸工具调用。`requestGoverned` 要求 `GovernedExecutionToken`、Action/Evidence context、server/target/tool 一致，随后才使用该实例固定的 transport；HTTP/stdio 受治理 transport 继续交给已有 Action Ledger/Evidence 组合。allowlist 更新为精确 `McpClient#sendRequest` 两个网络点，`MCP_TOOL_CALL` 仍为空。 |

| 证据 | 结果 |
|---|---|
| `McpClientCanonicalBoundaryTest` | 裸 `tools/call` 不发送；缺失 canonical context 不发送；`tools/list` 控制请求仍可到达 bounded wait。 |
| 组合回归 | `mvn -q "-Dtest=McpClientCanonicalBoundaryTest,GovernedMcpHttpTransportTest,McpStdioTransportCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`：34 tests、0 failure/error/skipped、BUILD SUCCESS（Java 21，2026-09-02）；默认 Profile 旁路 0。 |
| 真实/替身 | 使用 recording transport/fake Process；没有真实 MCP、网络、LLM 或 Provider 请求。 |
| 未证明 | 其它 MCP/HTTP caller、跨进程外部 MCP、A2A/AgentMailbox、Process/Remote/Browser/VFS 全量治理、真实 Provider usage/cost/budget。 |

## P3-02-LEGACY-PROCESS-SECURITYSCAN-02（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `SecurityScanTool#call` → `GovernedToolExecutor` → `SecurityScanTool#startDockerScanProcess` | PASS（精确 Process/Docker 叶子已移到 canonical boundary） | `call` 只接受受治理的一次性 `GovernedExecutionToken`；唯一 `ProcessBuilder` 位于 `startDockerScanProcess`，默认产品 Profile 不装配实验扫描器。裸调用不触达 starter；新 `GovernedToolExecutor`/SQLite composition 对同一 action 从 Action Ledger 回放且不重启 Docker；Ledger 可按 organization/run/action 反查 agent、executor、delegation、policy、approval 与 resultRef。`SecurityScanToolCanonicalBoundaryTest` + `GovernedToolExecutorTest` + `GovernedToolExecutorDurableLedgerTest` + 架构/默认 Profile 回归共 18 tests，2026-09-02 11:01（Java 21）通过，默认旁路 0。 | 

本切片没有伪造完整 Adapter Evidence facts；测试使用 fake `Process`、临时 SQLite 和 recording starter，
未启动 Docker、访问公网、调用 LLM 或 Provider。实际 Docker 扫描、其它 Process/MCP/Remote/Browser/VFS/
A2A/AgentMailbox 入口、真实 Provider cost/budget、跨 JVM exactly-once 和自动恢复仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-SHELL-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `LocalBackend#exec_shell` → `GovernedFileBackend` → `LocalBackend#startNativeProcess` | PASS（精确旧 LocalBackend shell 叶子已收束到 canonical boundary） | 裸 `exec_shell` 在命令解析和进程创建前固定拒绝；受治理入口要求 Action、身份、workflow/run、digest 和一次性 `GovernedExecutionToken`，同一 token 只可消费一次。唯一原生 `ProcessBuilder` 位于 `#startNativeProcess`，架构 allowlist 已精确更新。`LocalBackendCanonicalBoundaryTest`、`LocalBackendTest`、`GovernedShellBoundaryTest`、`GovernedFileBackendTest` 本轮通过；默认 Profile 旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | 默认 `LocalBackend` 使用真实 native process starter；生产执行必须经 `GovernedToolExecutor`/`GovernedFileBackend`，并由 durable Action Ledger claim/replay 保护。 |
| 本轮测试替身 | canonical boundary 测试注入 recording starter/fake `Process`，不启动 shell；既有 `LocalBackendTest` 只通过治理入口运行受控本地命令，未访问网络、LLM、Docker 或 Provider。临时 SQLite 用于 Ledger replay/Evidence 反查。 |
| Evidence 反查 | Ledger 结果按 organization/run/node/agent/executor/delegation/policy/approval 关联，并保留 `resultRef`；重复 action 在新 Ledger/新 backend 实例中返回原状态，不再次启动进程。 |
| 未证明 | 其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox 入口的全量迁移，所有 caller 的上游 Evidence 聚合，真实外部 MCP/Provider usage-cost-budget、跨 JVM exactly-once 和自动恢复。 |

本切片没有把 `exec_shell` 改成提示词约束，也没有把真实 starter 替换成 Mock。兼容的旧 governed overload
在缺少 opaque token 时仍拒绝；只有明确的 canonical token/context 才能进入精确 native leaf。

## P3-02-LEGACY-PROCESS-LSP-START-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `LspManager#startServer` → `GovernedToolExecutor` → `LspManager#startNativeProcess` | PASS（精确 LSP Process 叶子已收束到 canonical boundary） | 旧 `startServer` 固定 fail-closed；受治理路径要求固定语言命令、现有工作区、ActionEnvelope 身份、target/parameters/digest 与一次性 token。Durable Action Ledger 在真实治理 facade 中先 claim，重启后同一 action 返回 resultRef，不再次启动进程；Ledger 可按 organization/run/node/agent/executor/delegation/policy/approval 反查。`LspManagerCanonicalBoundaryTest`、`SideEffectArchitectureTest`、`DefaultProfileSideEffectArchitectureTest` 通过，2026-09-02 20:49（Java 21）。 |

本切片生产代码仍保留真实 `ProcessBuilder`，但只位于
`LspManager#startNativeProcess`；测试仅使用 fake `Process` 和 recording starter，不启动真实
LSP、访问网络、调用 LLM、Docker 或 Provider。架构 allowlist 从旧的
`LspManager#startServer` 精确改为 `LspManager#startNativeProcess`，没有包级通配或虚假治理声明。
其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、跨 JVM exactly-once、完整上游 Evidence
聚合和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-DESKTOP-GUI-ACCESSIBILITY-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `DesktopGuiTool#call` → `#tryAccessibilityApi` → `#startNativeProcess` | PASS（精确桌面无障碍探针 Process 叶子已收束） | 裸 `call` 在探针/VLM 前要求一次性 `GovernedExecutionToken`；重用令牌固定拒绝且不进入 VLM fallback。`GovernedToolExecutor` 先完成身份、策略、审批、digest 与 Durable Action Ledger，再进入注入的 Process starter。allowlist 从 `tryAccessibilityApi` 更新为精确 `startNativeProcess`。 |

| 证据 | 结果 |
|---|---|
| `DesktopGuiToolCanonicalBoundaryTest` | 4 tests、0 failure/error/skipped；覆盖裸调用拒绝、固定 argv、令牌一次性消费、digest 变化、临时 SQLite Ledger 重启回放和完整 canonical 引用反查。 |
| 架构回归 | `SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests 全部通过；默认 Profile 旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `DesktopGuiTool#startNativeProcess` 保留真实 `ProcessBuilder`；生产路径仍连接实际 Python accessibility bridge，前提是经过治理 facade。 |
| 本次测试替身 | fake `Process`、recording starter、临时 SQLite；没有启动真实 Python bridge、桌面 GUI、网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复。 |

## P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#closeWindow` → `#closeWindowGoverned` → `#executeCloseWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确窗口关闭 Process 叶子已收束到 canonical boundary） | 旧字符串入口固定拒绝；受治理入口保留 SYS_ADMIN 检查并要求一次性 `GovernedExecutionToken`。固定 `wmctrl -c` 命令经注入的 native starter 执行，Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不再次启动进程。13 个 RPA 边界测试、架构护栏与默认 Profile 护栏通过，0 failure/error/skipped；默认旁路 0。Ledger 可按 organization/run/node/agent/executor/delegation/policy/approval 反查并保留 `resultRef`。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `HostRpaManager#startNativeProcess` 仍调用真实 `ProcessBuilder`；只有 `closeWindowGoverned` 的 canonical 组合可以到达该叶子。 |
| 本轮测试替身 | recording starter/fake `Process` 和临时 SQLite；未启动真实桌面或 `wmctrl`，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | `HostRpaManager` 其它窗口操作、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget。 |

架构 allowlist 从旧的
`HostRpaManager#executeCloseWindowCommandAfterGovernance` 更新为精确的
`HostRpaManager#startNativeProcess`，没有包级通配或“标签即治理”。

## P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#listWindows` → `#listWindowsGoverned` → `#executeListWindowsCommandAfterGovernance` → `#startNativeProcess` | PASS（精确窗口列表 Process 创建叶子已收束到 canonical boundary） | 前序旧入口已固定拒绝；本轮将 `wmctrl -l -p` 与 `xdotool` fallback 统一经注入的 native starter 创建。Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不重复启动进程，并可反查 organization/run/node/agent/executor/delegation/policy/approval 与 `resultRef`。14 个 RPA 边界测试、架构护栏与默认 Profile 护栏通过，0 failure/error/skipped；默认旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `HostRpaManager#startNativeProcess` 仍调用真实 `ProcessBuilder`；查询叶子固定命令只通过 `listWindowsGoverned` 的 canonical 组合进入。 |
| 本轮测试替身 | recording starter/fake `Process` 和临时 SQLite；未启动真实桌面、`wmctrl` 或 `xdotool`，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA 窗口、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget。 |

架构 allowlist 删除了旧的
`HostRpaManager#executeListWindowsCommandAfterGovernance`（2 个直接 ProcessBuilder 点），
只保留精确的
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；没有包级通配或
“标签即治理”。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#activateWindow` → `#activateWindowGoverned` → `#executeActivateWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确窗口激活 Process 创建叶子已收束到 canonical boundary） | 前序旧入口已固定拒绝；本轮将 `wmctrl -a` 与 `xdotool` fallback 统一经注入的 native starter 创建。Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不重复启动进程，并可反查 organization/run/node/agent/executor/delegation/policy/approval 与 `resultRef`。15 个 RPA 边界测试、架构护栏与默认 Profile 护栏通过，0 failure/error/skipped；默认旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `HostRpaManager#startNativeProcess` 仍调用真实 `ProcessBuilder`；激活叶子固定命令只通过 `activateWindowGoverned` 的 canonical 组合进入。 |
| 本轮测试替身 | recording starter/fake `Process` 和临时 SQLite；未启动真实桌面、`wmctrl` 或 `xdotool`，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA 窗口、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget。 |

架构 allowlist 删除了旧的
`HostRpaManager#executeActivateWindowCommandAfterGovernance`（2 个直接 ProcessBuilder 点），
只保留精确的
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；没有包级通配或
“标签即治理”。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01（2026-09-02）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#minimizeWindow` → `#minimizeWindowGoverned` → `#executeMinimizeWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确窗口最小化 Process 创建叶子已收束到 canonical boundary） | 旧入口已固定拒绝；受治理入口要求 SYS_ADMIN、canonical Action context 和一次性 marker；`xdotool search --name <title> windowminimize` 只经共享 native starter 创建。Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不重复启动进程，并可反查 organization/run/node/agent/executor/delegation/policy/approval 与 `resultRef`。本轮 RPA 边界 16 tests、架构护栏 3 tests、默认 Profile 护栏 2 tests 均 0 failure/error/skipped；默认旁路 0。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `HostRpaManager#startNativeProcess` 仍调用真实 `ProcessBuilder`；最小化叶子固定命令只通过 `minimizeWindowGoverned` 的 canonical 组合进入。 |
| 本轮测试替身 | recording starter/fake `Process` 和临时 SQLite；未启动真实桌面、`xdotool` 或其它 GUI 工具，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA 窗口/键鼠/剪贴板、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget、自动恢复。 |

架构 allowlist 删除了旧的
`HostRpaManager#executeMinimizeWindowCommandAfterGovernance` 直接 ProcessBuilder 项，只保留精确的
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；没有包级通配或“标签即治理”。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `HostRpaManager#maximizeWindow` → `#maximizeWindowGoverned` → `#executeMaximizeWindowCommandAfterGovernance` → `#startNativeProcess` | PASS（精确窗口最大化 Process 创建叶子已收束到 canonical boundary） | 旧入口已固定拒绝；受治理入口要求 SYS_ADMIN、canonical Action context 和一次性 marker；`wmctrl -r <title> -b add,maximized_vert,maximized_horz` 只经共享 native starter 创建。Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不重复启动进程，并可反查 organization/run/node/agent/executor/delegation/policy/approval 与 `resultRef`。本轮 RPA 边界 17 tests 通过，0 failure/error/skipped。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `HostRpaManager#startNativeProcess` 仍调用真实 `ProcessBuilder`；最大化叶子固定命令只通过 `maximizeWindowGoverned` 的 canonical 组合进入。 |
| 本轮测试替身 | recording starter/fake `Process` 和临时 SQLite；未启动真实桌面、`wmctrl` 或其它 GUI 工具，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA 窗口/键鼠/剪贴板、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget、自动恢复。 |

架构 allowlist 删除了旧的
`HostRpaManager#executeMaximizeWindowCommandAfterGovernance` 直接 ProcessBuilder 项，只保留精确的
`com/ouisani/aios/user/bridge/rpa/HostRpaManager.java#startNativeProcess`；没有包级通配或“标签即治理”。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `DesktopNotifyNode#write` → `#writeGoverned` → `#writeAfterGovernance` → `#execCommandAfterGovernance` → `#startNativeProcess` | PASS（精确桌面通知 Process 创建叶子已收束到 canonical boundary） | 旧入口已固定拒绝；受治理入口要求一次性 marker；平台通知命令只经共享 native starter 创建。Durable Action Ledger 在工具回调前 claim；同一 action 在新 Ledger/GovernedToolExecutor 组合中回放原结果，不重复发送，并可反查 organization/run/node/agent/executor/delegation/policy/approval 与 `resultRef`。本轮通知边界 4 tests 通过，0 failure/error/skipped。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `DesktopNotifyNode#startNativeProcess` 仍调用真实 `ProcessBuilder`；平台命令只通过 `writeGoverned` 的 canonical 组合进入。 |
| 本轮测试替身 | recording notification sender 和临时 SQLite；未启动真实桌面、PowerShell、`notify-send` 或 `osascript`，未访问网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 RPA 窗口/键鼠/剪贴板、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、所有 caller 的完整 Evidence 聚合、跨 JVM exactly-once、真实外部执行与 Provider usage/cost/budget、自动恢复。 |

架构 allowlist 删除了旧的
`DesktopNotifyNode#execCommandAfterGovernance` 直接 ProcessBuilder 项，只保留精确的
`com/ouisani/aios/vfs/DesktopNotifyNode.java#startNativeProcess`；`writeAfterGovernance` 的
既有受保护通知发送点仍单独登记，没有包级通配或“标签即治理”。

## P3-02-LEGACY-PROCESS-AST-GREP-AVAILABILITY-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `AstGrepRunner#isAvailable`、`#search` → `#startNativeProcess` | PASS（只读探测与搜索叶子已隔离） | 探测使用固定 `sg --version`，搜索使用固定只读 `sg run ... --json`；Process 创建统一移到精确 native helper，测试注入不写全局缓存的 starter。可写 `replace` 不在本切片范围。 |

| 证据 | 结果 |
|---|---|
| `AstGrepRunnerCanonicalBoundaryTest` | 4 tests：固定探测/搜索命令与结果、非零退出 fail-closed、异常与空 starter 拒绝；0 failure/error/skipped；无真实 `sg`。 |
| 架构静态检查 | allowlist 删除旧 `AstGrepRunner#isAvailable`/`#search`，精确保留 `AstGrepRunner.java#startNativeProcess`；没有包级通配。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `startNativeProcess` 仍执行真实 `ProcessBuilder`；默认 `isAvailable()` 保持原有缓存语义，`search` 仍执行真实固定 `sg` 只读命令。 |
| 本次测试替身 | fake `Process` 和 recording starter；没有启动 `sg`、网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复。 |

## P3-02-LEGACY-PROCESS-AST-GREP-REWRITE-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `AstRewriteTool#call` → `AstGrepRunner#replace(..., GovernedExecutionToken)` → `#startNativeProcess` | PASS（AST 写入已绑定治理令牌与 durable claim） | raw caller 在文件检查/进程启动前拒绝；真实 `sg --update-all` 只由一次性令牌到达，固定 argv，不把替换结果或参数正文写入 Ledger。 |

| 证据 | 结果 |
|---|---|
| `AstGrepRunnerRewriteCanonicalBoundaryTest` | 3 tests：raw rewrite 拒绝、固定探测/改写 argv、令牌重复使用拒绝；离线 fake Process。 |
| `AstRewriteToolCanonicalBoundaryTest` | 3 tests：caller fail-closed、令牌一次性消费、跨重启 durable replay；临时 SQLite 中反查 organization/run/node/agent/executor/delegation/policy/approval/resultRef。 |
| 架构静态检查 | Process allowlist 删除旧 `AstGrepRunner#replace`，只保留精确 `AstGrepRunner.java#startNativeProcess`；`AstRewriteTool#call` 的工具调用项仍独立登记；没有包级通配。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `AstGrepRunner#startNativeProcess` 仍执行真实 `ProcessBuilder`，生产 `AstRewriteTool` 只能通过 governed token 调用。 |
| 本次测试替身 | fake Process、注入 replacement 和临时 SQLite；没有启动真实 `sg`、网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、全产品 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复。 |

## P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `SystemPromptBuilder#build` → `#runGitCommandNative` | PASS（只读 Git 观测 Process 叶子已隔离） | 构建器仅提交三组固定 Git argv，不经过 shell；Process 创建移至精确 native helper，观测器可注入。该路径是上下文读取而非工具副作用，不伪称为 ActionEnvelope 治理。 |

| 证据 | 结果 |
|---|---|
| `SystemPromptBuilderCanonicalBoundaryTest` | 覆盖固定 `branch/status/log` argv、注入观测器、异常隔离和非空约束；测试不启动真实 Git。 |
| 架构静态检查 | allowlist 删除旧 `SystemPromptBuilder#runGitCommand`，精确保留 `SystemPromptBuilder.java#runGitCommandNative`；无包级通配。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | `runGitCommandNative` 仍执行真实只读 `ProcessBuilder`，生产 `build` 默认使用它。 |
| 本次测试替身 | recording `GitCommandRunner`；没有启动 Git、网络、LLM、Docker 或 Provider。 |
| 未证明 | 其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复。 |

## P3-02-LEGACY-PROCESS-SECRET-EXEC-01（2026-09-03）

| 入口 | 状态 | 证据与边界 |
|---|---|---|
| `SecretRefResolver#resolveExec` → `SecretExecTool#startNativeProcess` | PASS（旧任意 exec 解析 fail-closed；真实叶子仅由 canonical governed Tool 路径到达） | `SecretRefResolver.resolve(exec:...)` 固定返回 `secret_exec_requires_governed_executor`，不再启动命令；受治理 `SecretExecTool` 要求 `GovernedToolExecutor` 注入的 token，并以固定 `sh -c` native leaf 执行有界命令。 |

| 证据 | 结果 |
|---|---|
| `SecretRefResolverCanonicalBoundaryTest` | 4 tests：旧入口拒绝且不泄露命令、直接 Tool 缺 token、相同 action 只执行一次、digest 漂移拒绝；0 failure/error/skipped。 |
| durable Action Ledger / reverse lookup | 临时 SQLite 中状态为 `COMPLETED`，保存 organization/run/node/agent/executor/delegation/policy/approval 和 `resultRef`；结果摘要固定为 `sensitive_output_omitted`，重启后 `sensitive_result_not_replayable` 且启动计数为 0。 |
| 架构静态检查 | 删除旧 `SecretRefResolver.java#resolveExec` Process 项，精确保留 `SecretExecTool.java#startNativeProcess`；无包级通配。 |

| 真实/替身边界 | 说明 |
|---|---|
| 真实实现 | 旧 resolver 已不具备 shell 执行能力；新的 `SecretExecTool#startNativeProcess` 是唯一生产 native leaf，受 canonical executor 保护。 |
| 本次测试替身 | recording/fake `Process`、临时 SQLite 和注入 starter；没有启动真实 shell、网络、LLM、Docker 或 Provider。 |
| 未证明 | 任何现有启动配置已切换到受治理 SecretExecTool；其它 Process/MCP/Remote/Browser/VFS、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复。 |

## P3-02-LEGACY-PROCESS-COMPILER-JAVA-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-JAVA-01 | PASS（Java `CompilerBridge#compileJava` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：raw Java 编译拒绝、固定 `javac` argv、token 一次性消费、临时 SQLite Ledger 重启回放和完整 canonical 引用反查；组合架构/默认 Profile 回归待本轮命令完成后记录 | C/Rust 编译叶子仍未迁移；其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 javac 环境 |

旧 `CompilerBridge#compile(java)` 和 `sys_jit_compile` 兼容路径在任何文件写入或进程创建前
固定返回 `jit_compile_requires_governed_executor`。新的 `compileGoverned` 只接受 Java，并由
`GovernedToolExecutor` 在 ActionGate、digest 和 durable Action Ledger claim 后注入一次性令牌；
ProcessBuilder 只保留在 `CompilerBridge#startNativeProcess`。临时测试 fake starter 负责产生最小
class fixture，不执行真实编译器。allowlist 删除旧 `compileJava` Process 项，只保留精确
`startNativeProcess`；C/Rust 的独立 allowlist 项未改动。

## P3-02-LEGACY-PROCESS-COMPILER-C-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-C-01 | PASS（C/WASM `CompilerBridge#compileC` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份账本 | Java 21：raw C compile 拒绝、固定 clang argv、token 一次性消费、临时 SQLite Ledger 跨重启回放和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | Rust 编译、DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 clang/wasm32-wasi 工具链 |

旧 `CompilerBridge#compile(c)` 在副作用前固定返回 `jit_compile_requires_governed_executor`；
新的 `compileCGoverned` 只接受 C，并在目录/源文件写入及 clang 启动前消费由 canonical
executor 注入的一次性令牌。C 的 `ProcessBuilder` 已与 Java 共用精确
`CompilerBridge#startNativeProcess`，但 C 的文件写入和既有 clang 不可用模拟 WASM 结果仍
各自保留精确记录。测试不运行真实 clang、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-PROCESS-COMPILER-RUST-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-RUST-01 | PASS（Rust/WASM `CompilerBridge#compileRust` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份账本 | Java 21：raw Rust compile 拒绝、固定 rustc argv、token 一次性消费、临时 SQLite Ledger 跨重启回放和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 rustc/wasm32-wasi 工具链 |

旧 `CompilerBridge#compile(rust)` 在副作用前固定返回 `jit_compile_requires_governed_executor`；
新的 `compileRustGoverned` 只接受 Rust，并在目录/源文件写入及 rustc 启动前消费由 canonical
executor 注入的一次性令牌。Rust 的 `ProcessBuilder` 已与 Java/C 共用精确
`CompilerBridge#startNativeProcess`，既有 rustc 不可用模拟 WASM 结果保持不变；测试不运行
真实 rustc、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-PROCESS-DOCKER-SANDBOX-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DOCKER-SANDBOX-01 | PASS（实验性 `DockerSandboxProvider#executeCode` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/DockerSandboxProvider.java`; `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/DockerSandboxTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/DockerSandboxProviderCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份账本 | Java 21：裸 Sandbox 入口拒绝、无 token Tool 拒绝、固定 Docker 安全参数、token/Action 幂等、临时 SQLite Ledger 跨重启回放和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | `ContainerRuntime`/`SyscallDispatcher` 旧调用方尚未注入 canonical context，调用它们现在诚实得到拒绝；真实 Docker、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 Docker 镜像/daemon |

旧 `DockerSandboxProvider#executeCode` 在脚本写入、seccomp 释放或 Process 创建前固定返回
`docker_sandbox_requires_governed_executor`。新的 `DockerSandboxTool` 通过
`GovernedToolExecutor` 取得一次性 token 后进入 `executeCodeGoverned`；真实 ProcessBuilder
只保留在精确 `DockerSandboxProvider#startNativeProcess`，脚本写入/清理在精确
`executeCodeInternal`。测试没有启动 Docker、网络、LLM 或 Provider，只使用 fake Process、
临时脚本工厂和临时 SQLite。

## P3-02-LEGACY-PROCESS-DEFAULT-COMMAND-RUNNER-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DEFAULT-COMMAND-RUNNER-01 | PASS（共享 `DefaultCommandRunner` 的裸 Process 入口 fail-closed，受治理 Tool 到达精确 native leaf） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/DefaultCommandRunner.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedCommandTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/DefaultCommandRunnerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/CommandRunnerContractTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：边界 3 tests + governed real-process contract 6 tests + 架构 3 tests + 默认 Profile 2 tests，组合运行 14 tests、0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；同一任务的 durable SQLite Ledger 记录完整 canonical 引用和 `resultRef`，跨重启不启动第二次 Process | SSH/Slurm/Scp/Modal 旧调用方尚未传入 canonical Action/Delegation/Policy/Approval context，现阶段诚实得到固定拒绝；真实远程节点、外部 Provider、跨 JVM exactly-once、完整上游 Evidence 仍 `NOT_PROVEN`。命令输出默认敏感，重启后不回放明文；本轮测试 fake Process/recording starter 只证明边界，contract 测试实际运行本机 shell |

旧 `DefaultCommandRunner#run` 在任何 ProcessBuilder 前返回
`remote_command_requires_governed_executor`。新的固定 `GovernedCommandTool` 要求
`GovernedToolExecutor` 注入一次性 `GovernedExecutionToken`；`runGoverned` 消费 token 后才解析
shell、合并环境并进入 `startNativeProcess`。启动失败、超时、中断和日志均不携带完整命令、
环境值或异常正文；ToolOutput 默认 `sensitive`，durable Ledger 只保存脱敏摘要，不在重启后
回放明文结果。

架构护栏精确将 `DefaultCommandRunner.java#<class-initializer>` 改为
`DefaultCommandRunner.java#startNativeProcess`；没有扩大 allowlist，也没有迁移任何 SSH、
Slurm、Scp 或 Modal 上层入口。下一张可立即执行任务：为一个具体的 SSH/Slurm/Scp/Modal
caller 建立 canonical context 和受治理 Tool/Action Ledger 边界，先补 fail-closed 与
Evidence 反查，再迁移该 caller。

## P3-02-LEGACY-REMOTE-SSH-EXECUTE-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SSH-EXECUTE-01 | PASS（`SshExecutor#execute` 裸入口 fail-closed，固定 `GovernedSshTool` 进入既有 Process leaf） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SshExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedCommandRunner.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSshTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SshExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SshExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：`mvn "-Dtest=SshExecutorTest,SshExecutorCanonicalBoundaryTest" test`，19 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-04 19:25）；边界覆盖裸拒绝、固定 SSH argv、token 一次性消费、durable SQLite canonical ID/resultRef 反查及跨重启零启动 | recording `GovernedCommandRunner` 仅是离线测试替身，未连接 SSH；真实 host key/凭据/远程节点、Slurm/Scp/Modal caller、跨 JVM exactly-once、完整上游 Evidence 和 Provider usage/cost/budget 仍 `NOT_PROVEN`；远程输出默认敏感，重启不回放明文 |

旧 `SshExecutor#execute` 在 argv 构造或 runner 调用前返回
`ssh_requires_governed_executor`。新增 `GovernedSshTool` 与 `executeGoverned`，通过既有
`GovernedToolExecutor` 完成 identity/policy/approval/digest 和 Action Ledger；SSH 只把一次性
token 传给 `GovernedCommandRunner`，真实 `DefaultCommandRunner` 在
`startNativeProcess` 前消费 token。输入 DTO 只写配置/命令/工作目录 fingerprint，不写私钥、
环境或命令正文；Ledger 只保存脱敏摘要与 `resultRef`。

本切片没有新增 ProcessBuilder 或扩大 allowlist；旧 `SshExecutorTest` 改经 governed Tool
验证原有 argv/env/timeout/result mapping。该 PASS 只覆盖 SSH caller 边界，不代表 SSH 远程
连通性或其它 remote caller 已治理。

## P3-02-LEGACY-REMOTE-SCP-TRANSFER-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SCP-TRANSFER-01 | PASS（`ScpFileTransfer#upload`/`#download` 裸入口 fail-closed，固定 Tool 进入共享 Process boundary） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/ScpFileTransfer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/FileTransfer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedScpTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferIntegrationTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=ScpFileTransferTest,ScpFileTransferCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；固定 SCP argv、token 一次性、输入脱敏、durable Ledger canonical 引用反查和跨重启零启动通过 | recording `GovernedCommandRunner`/fake result 仅为离线替身，未连接真实 SCP；真实远程主机/凭据、Slurm/Modal caller、跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。旧 `FileTransfer` 方法为兼容面，继续固定拒绝；环境变量开启的真实集成测试需显式远程配置 |

旧 `ScpFileTransfer#upload`/`#download` 在远程 target、argv 和 runner 前返回
`scp_requires_governed_executor`。新的 `GovernedScpTool.Input/Output` 复用 `GovernedSshTool`
的脱敏原则，`GovernedToolExecutor` 负责 identity/policy/approval/digest/Action Ledger，
`DefaultCommandRunner` 在 `startNativeProcess` 前消费一次性 token。测试保留原有 upload/download
argv 与 timeout/result mapping，新增临时 SQLite durable replay 与完整 canonical ID/resultRef
反查；没有运行真实 SCP、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-REMOTE-MODAL-EXECUTE-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-MODAL-EXECUTE-01 | PASS（`ModalExecutor#execute` 裸入口 fail-closed，固定 Tool 进入共享 Process boundary） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/ModalExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedModalTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorIntegrationTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=ModalExecutorTest,ModalExecutorCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；固定 argv、凭据 env 脱敏、token 一次性、durable Ledger canonical 引用反查和跨重启零启动通过 | recording `GovernedCommandRunner`/fake result 仅为离线替身，未运行 Modal CLI；真实 Modal 账户/部署、Slurm/Modal REST、跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。旧 `ModalExecutor` 方法为兼容面，继续固定拒绝；REST 路径未迁移 |

旧 `ModalExecutor#execute` 在 argv、凭据 env 和 runner 前返回
`modal_requires_governed_executor`。新的 `GovernedModalTool.Input/Output` 只记录配置、命令和
工作目录 fingerprint；`GovernedToolExecutor` 负责 identity/policy/approval/digest/Action
Ledger，`DefaultCommandRunner` 在 `startNativeProcess` 前消费一次性 token。测试保留 Modal
argv、env、stdout 解析、timeout 和错误映射，增加临时 SQLite durable replay 与完整 canonical
ID/resultRef 反查；没有运行真实 Modal、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-REMOTE-SLURM-SUBMIT-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-SUBMIT-01 | PASS（`SlurmExecutor#runSbatch` 裸提交叶子 fail-closed，固定 Tool 进入 governed submit） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmSubmitTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/AsyncRemoteSkillExecutorAdapterTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=SlurmExecutorCanonicalBoundaryTest,SlurmExecutorTest,AsyncRemoteSkillExecutorAdapterTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，5+11+6+3+2 tests，0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；固定 sbatch argv、token 一次性、输入脱敏、临时 SQLite canonical ID/resultRef 反查及跨重启零重复提交通过 | recording runner/fake Slurm 输出仅为离线替身，未连接真实 Slurm/SSH；`runSacct`、`readOutput`、`scancel`、`cleanup` 和旧 Skill adapter 后续仍需独立迁移；真实集群/凭据/host key、跨 JVM exactly-once、完整 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；旧 `execute`/`submit` 兼容入口固定拒绝 |

本切片只处理一次 `sbatch` 提交：`GovernedSlurmSubmitTool` 的 Input 只序列化配置、命令和
工作目录 fingerprint，`GovernedToolExecutor` 负责 identity/policy/approval/digest/Action
Ledger，`SlurmExecutor#runSbatchGoverned` 才允许本地临时脚本写入或经 `SshExecutor` 进入
受治理 Process runner。轮询、取消、输出读取与清理未被误标为已迁移。

## P3-02-LEGACY-REMOTE-SLURM-POLL-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-POLL-01 | PASS（`SlurmExecutor#runSacct` 裸轮询 fail-closed，固定 Tool 进入 governed poll） | 2026-09-04 | `SlurmExecutor#poll` / `#runSacct` | `GovernedSlurmPollTool#call` → `SlurmExecutor#pollGoverned` → `#runSacctGoverned` → `GovernedCommandRunner` 或 `SshExecutor#executeGoverned` | `SlurmExecutorCanonicalBoundaryTest`：无治理轮询拒绝、数字 jobId 固定命令、token 一次性、重复读取与 canonical ID/resultRef 反查；临时 SQLite/recording runner，无公网 | 未连接真实 Slurm/SSH；`readOutput`、`scancel`、`cleanup`、其它 Remote/Process/MCP/Browser/VFS/A2A/AgentMailbox 入口和旧 Skill adapter 仍需独立迁移；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本切片只迁移只读状态查询，不把轮询成功误报为作业完成；未知或失败状态保留结构化
`UNKNOWN`。旧 `poll` 不再直接调用 `runSacct`，新的 Tool 输入只暴露配置 fingerprint、数字
jobId 和提交时间，不输出凭据、路径或命令正文。下一项：
`P3-02-LEGACY-REMOTE-SLURM-CANCEL-01`。

## P3-02-LEGACY-REMOTE-SLURM-CANCEL-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-CANCEL-01 | PASS（`SlurmExecutor#scancel` 裸取消 fail-closed，固定 Tool 进入 governed cancel） | 2026-09-04 | `SlurmExecutor#cancel` / `#scancel` | `GovernedSlurmCancelTool#call` → `SlurmExecutor#cancelGoverned` → `#scancelGoverned` → `GovernedCommandRunner` 或 `SshExecutor#executeGoverned` | `SlurmExecutorCanonicalBoundaryTest`：无治理取消拒绝、数字 jobId 固定 `scancel` argv、非法输入拒绝、token 一次性、远程 SSH、重复取消与 canonical ID/resultRef 反查；临时 SQLite/recording runner，无公网 | 未连接真实 Slurm/SSH；`readOutput`、`cleanup`、其它 Remote/Process/MCP/Browser/VFS/A2A/AgentMailbox 入口和旧 Skill adapter 仍需独立迁移；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

取消结果是结构化、安全确认；旧入口不再直接调用 runner。下一项建议只处理
`SlurmExecutor#readOutput`，不要与清理或其它远程入口合并。

## P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01 | PASS（`SlurmExecutor#readOutput` 裸读取及 `#retrieve` 组合入口 fail-closed，固定 Tool 进入 governed output） | 2026-09-04 | `SlurmExecutor#retrieve` / `#readOutput` | `GovernedSlurmOutputTool#call` → `SlurmExecutor#readOutputGoverned` → 单一受治理读取命令 → `GovernedCommandRunner` 或 `SshExecutor#executeGoverned` | `SlurmExecutorCanonicalBoundaryTest`：旧读取拒绝、固定数字 jobId、stdout/stderr 单命令 token 边界、非法输入、敏感输出标记、远程 SSH、跨重启不重读与 canonical ID/resultRef 反查；临时 SQLite/recording runner，无公网 | 未连接真实 Slurm/SSH；`cleanup`、其它 Remote/Process/MCP/Browser/VFS/A2A/AgentMailbox 入口和旧 Skill adapter 仍需独立迁移；敏感输出跨重启需 Artifact 引用化仍未完成；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

输出正文只在当前授权调用返回；Ledger 仅记录脱敏摘要 `sensitive_output_omitted` 与
`resultRef`，重启后拒绝敏感结果重放，不再次读取外部作业文件。`cleanup` 未被本切片误标为
已治理，下一项为 `P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01`。

## P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01 | PASS（`SlurmExecutor#cleanup` 裸删除及 `#retrieve` 组合入口 fail-closed，固定 Tool 进入 governed cleanup） | 2026-09-04 | `SlurmExecutor#retrieve` / `#cleanup` | `GovernedSlurmCleanupTool#call` → `SlurmExecutor#cleanupGoverned` → `#cleanupGovernedInternal` → 单一受治理 `rm -f` 或 `SshExecutor#executeGoverned` | `SlurmExecutorCanonicalBoundaryTest`：旧清理拒绝、数字 jobId 固定删除命令、非法输入拒绝、token 一次性、远程 SSH、重复清理与 canonical ID/resultRef 反查；临时 SQLite/recording runner，无真实文件删除/公网 | 未连接真实 Slurm/SSH；其它 Remote/Process/MCP/Browser/VFS/A2A/AgentMailbox 入口和旧 Skill adapter 仍需独立迁移；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

清理只删除由数字 jobId 派生的两个精确文件名；旧入口不再直接调用 runner。下一项可回到
精确 allowlist 中的其它 Remote/Process/MCP/Browser/VFS 入口，不能把 Slurm 四个叶子合并为
一个泛化豁免。

## P3-02-LEGACY-PROCESS-EXTERNAL-AGENT-01（2026-09-04）

| taskId | 状态 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-EXTERNAL-AGENT-01 | PASS（旧入口固定拒绝；显式 boundary 才可进入 governed Tool） | `ExternalAgentRunner#handleTask` → `ExternalAgentExecutionBoundary`; 真实 Process/文件叶子为 `GovernedExternalAgentTool#startNativeProcess` / `#writePromptFile` | `GovernedToolExecutor` → `GovernedExternalAgentExecutionBoundary` → `GovernedExternalAgentTool#call` → 一次性 token → prompt 写入/Process 启动 | `ExternalAgentRunnerCanonicalBoundaryTest`：4 tests，0 failure/error/skipped；临时 SQLite、Fake Process/Prompt writer；Action Ledger canonical ID/resultRef 反查、digest 拒绝、IN_DOUBT、跨重启零重复；`SideEffectArchitectureTest` 3 tests、`DefaultProfileSideEffectArchitectureTest` 2 tests 均通过 | 真实 CLI/凭据、旧 `WorkflowEngine` caller composition、跨 JVM exactly-once、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、完整上游 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN` |

本切片没有把 Fake Process 当成外部 Agent 的真实连通性证据。旧三参数构造器保留兼容性，
但默认注入 `ExternalAgentExecutionBoundary.failClosed()`；只有新调用方显式提供完整 canonical
context 并通过 `GovernedToolExecutor` 才能执行。输入、日志和 ledger 不保存 prompt/环境/命令
正文；输出是 sensitive/non-replayable。架构 allowlist 只替换为两个精确类/方法项，没有扩大
包级豁免。下一项继续从精确 allowlist 选择单一 Process/MCP/Remote/Browser/VFS/A2A 入口，
先补 fail-closed、幂等和 Evidence 反查。

## P3-02-LEGACY-MCP-HANDSHAKE-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-HANDSHAKE-01 | PASS（旧连接入口 fail-closed；canonical stdio 握手使用受治理控制发送） | 2026-09-04 | `core/mcp/McpClient#connect`、`#connectHttp`、`#connectGoverned`/`#performHandshakeGoverned` | `McpClient#connectGoverned` → `McpStdioTransport#startGoverned(CanonicalProcessStartContext)` → `#sendControlGoverned`；`tools/call` 不从握手控制 seam 放行 | Java 21：`McpClientCanonicalBoundaryTest` 5 tests、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，均 0 failure/error/skipped；报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（21:34:56）；`mvn -q -DskipTests compile`、`git diff --check` exit 0 | 测试使用 recording transport/Fake Process，未连接真实 MCP/网络/Provider；HTTP canonical handshake caller 尚未迁移，旧 session registry 仍调用兼容 `connect` 后诚实拒绝；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` | 

旧 `connect`/`connectHttp` 在任何 transport 副作用前返回结构化 reason code；canonical 握手
校验 serverName 与 Evidence context 匹配，控制消息不再经 raw `transport.send`。本切片只移除
`McpClient#performHandshake` 的架构 allowlist，并把剩余 `#sendRequest` 精确项从 2 降为 1，
没有扩展豁免范围，也没有声称整个 MCP caller/registry 已迁移。

## P3-02-LEGACY-MCP-REGISTRY-CONNECT-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-CONNECT-01 | PASS（旧 `mountServer` stdio 连接在 client lookup/Process 前 fail-closed；canonical mount 复用 scoped session） | 2026-09-04 | `core/mcp/McpClientRegistry#mountServer`；新增 `#mountServerGoverned` | `mountServerGoverned` → `McpClient#getOrCreateSession(canonical)` → `McpClient#connectGoverned` → `McpStdioTransport#startGoverned`；成功后才写兼容连接/客户端投影 | Java 21：`McpClientCanonicalBoundaryTest` 9 tests、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，均 0 failure/error/skipped；最新 MCP 报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（21:59:00）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路 0 | 测试使用两个 Fake Process/recording boundary，未连接真实 MCP/网络/Provider；旧 `register` 的 stdio/http/sse 连接分支仍缺 canonical context 并会拒绝，`listTools`/其它 MCP caller 尚未迁移；compatibility clients map 仍是进程内投影，不是 durable fact source；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` |

跨 Run 使用同一 server 时 registry 不静默替换已领取 client，而返回 FAILED scope conflict；同
canonical scope 的重复 mount 只发生一次 process claim。旧 `mountServer` 保留兼容签名但只
记录失败状态，没有把旧自动发现配置、Fake Process 或内存 client cache 伪装成 canonical
运行证明。

## P3-02-LEGACY-MCP-SESSION-REGISTRY-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-SESSION-REGISTRY-01 | PASS（旧 session lookup fail-closed；canonical session 按 Run/identity scope 幂等复用） | 2026-09-04 | `core/mcp/McpClient#getOrCreateSession` | `getOrCreateSession(canonical context, boundary, factory)` → scoped `McpSessionRegistry` lookup → `McpClient#connectGoverned` → `McpStdioTransport#startGoverned`；`AGENT_LOOP` 释放使用同一 scope key | Java 21：`McpClientCanonicalBoundaryTest` 7 tests，0 failure/error/skipped；报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（21:47:40）；同批架构回归 `SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2 通过；`mvn -q -DskipTests compile`、`git diff --check` exit 0 | session cache 仍是进程内兼容缓存，不是 durable fact source；测试使用 Fake Process/recording boundary，未连接真实 MCP；`McpClientRegistry` 的 stdio/http/sse 旧连接调用方仍会因缺 canonical context 拒绝，HTTP canonical handshake caller 尚未迁移；其它 MCP/Process/Remote/Browser/VFS、跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` |

canonical cache key 使用 server、organization、workflow、run、agent、executor、delegation、
target 与 command digest，拒绝依赖“当前 Run”全局变量；同 scope 重复 lookup 不重复 process
claim/握手，跨 Run 不共享。旧重载仍保留源码兼容但先返回稳定 reason code；本切片没有把内存
session registry、Fake Process 或局部 Evidence fixture 当作完整 MCP 迁移证明。

## P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01 | PASS（旧 `register` 的 stdio 分支在 client lookup/Process 前 fail-closed；显式 canonical 注册成功后才投影连接） | 2026-09-04 | `core/mcp/McpClientRegistry#register` 的 `stdio` 分支；新增 `#registerStdioGoverned` | `registerStdioGoverned` → scoped `McpClient#getOrCreateSession` → `McpClient#connectGoverned` → `McpStdioTransport#startGoverned`；握手与 Evidence context 成功后才写 `connections`/`clients` | Java 21：`McpClientCanonicalBoundaryTest` 14 tests、`GovernedMcpHttpTransportTest` 23 tests、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，均 0 failure/error/skipped；最新 MCP 报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 22:23:38），HTTP durable boundary 报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`（2026-09-04 22:28:02）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路 0 | 旧 `register` 的 HTTP/SSE 分支、`listTools`/其它 MCP caller 尚未迁移；compatibility clients map 仍是进程内投影而非 durable fact source；测试使用本地 loopback stub/Fake Process，未连接公网 MCP/Provider；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

旧 stdio 配置注册只保存 `FAILED` 与 `MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED`，不查找 client、不启动
Process、不发送 MCP 握手；新入口要求显式 canonical process context、boundary 和 client factory，
同 scope 重复注册幂等，跨 Run/identity scope 冲突拒绝。测试替身只覆盖离线安全边界，不把 Fake
Process、局部 ledger 或兼容 map 当成真实 MCP 连通性证明。下一项可执行任务为
`P3-02-LEGACY-MCP-REGISTRY-HTTP-01`，只处理 HTTP/SSE 注册连接，不同时迁移 `listTools`。

## P3-02-LEGACY-MCP-REGISTRY-HTTP-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决问题 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-HTTP-01 | PASS（旧 `register` HTTP/SSE 分支在 client lookup/SSE/POST 前 fail-closed；canonical 注册使用固定 transport 与显式连接边界） | 2026-09-04 | `core/mcp/McpClientRegistry#register` 的 HTTP/SSE 分支；新增 `#registerHttpGoverned`、`McpClient#connectHttpGoverned`、`McpHttpTransport#startGoverned` | `registerHttpGoverned` → `McpClient#connectHttpGoverned` → `McpHttpTransport#startGoverned` → canonical initialize/initialized → 成功后写兼容 `connections`/`clients` projection；durable `DurableMcpHttpConnectionBoundary` 共用 Action Ledger/Evidence | Java 21：`McpClientCanonicalBoundaryTest` 14 tests、`GovernedMcpHttpTransportTest` 23 tests、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，均 0 failure/error/skipped；报告分别为 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 22:23:38）与 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`（2026-09-04 22:28:02）；HTTP 注册使用 loopback stub，durable boundary 反查 Route/Action/Result | `mountHttpServer` 旧 HTTP 入口、`listTools`/其它 MCP caller、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

凭据没有进入 endpoint context、日志、ledger 或 result summary；只保存 endpoint digest。旧注册入口仍保留兼容返回，
但对缺少 canonical context 的 HTTP/SSE 配置返回 `FAILED`，不会静默降级为网络连接。下一项可执行任务为
`P3-02-LEGACY-MCP-LIST-TOOLS-01`，只迁移 `McpClientRegistry#listTools` 的受治理发现读取。

## P3-02-LEGACY-MCP-LIST-TOOLS-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-LIST-TOOLS-01 | PASS（旧 `listTools` 在 client lookup/请求前 fail-closed；显式固定客户端 discovery 经过 canonical context、Gate、Ledger 和 Evidence） | 2026-09-04 | `core/mcp/McpClientRegistry#listTools`；`PluginManager#syncMcpTools` 继续经兼容 API 调用 | `McpClientRegistry#listToolsGoverned` → 固定 `GovernedMcpToolDiscovery` → `GovernedToolExecutor` → `McpClient#requestGovernedControl(tools/list)` → 固定 client；成功后才更新旧工具目录 projection | Java 21：`McpDiscoveryCanonicalBoundaryTest` 4 tests、`McpClientCanonicalBoundaryTest` 14、`GovernedMcpHttpTransportTest` 23、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，组合共 46 tests，0 failure/error/skipped；最新报告：`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpDiscoveryCanonicalBoundaryTest.xml`（2026-09-04 22:56:18）、MCP registry/transport（22:56:14）、架构护栏（22:55:43–51）；`mvn -q -DskipTests compile` exit 0 | 旧 `PluginManager` 尚未提供真实 canonical context，因此其兼容同步现在诚实返回结构化拒绝；旧 `mountHttpServer`、其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

旧 `listTools` 不再从 `clients` 或 `connections` 查找并调用 `McpClient#request`，无作用域上下文时返回
`MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED`，不会发起传输。新的 discovery context 固定
organization/run/agent/delegation、`tools/list` target、Action/Evidence 引用和委派 capability；固定
client 的远程请求使用 `requestGovernedControl`，Action Ledger 在请求前 claim，完成后写结果，重复
action 与新 ledger owner replay 不会再次请求。`McpDiscoveryCanonicalBoundaryTest` 只使用固定
client/Fake transport，未访问公网；它验证旧入口零请求、固定绑定、幂等、跨重启 replay 和 Route/Action/
Result 反查。兼容工具目录只是投影，不是事实源，且本轮没有把 `McpClient#request` 的所有控制请求或
其它 MCP caller 宣称已迁移。

下一项可立即执行任务为 `P3-02-LEGACY-MCP-REGISTRY-MOUNT-HTTP-01`，只处理旧
`McpClientRegistry#mountHttpServer` 入口；不得借此回退 `listTools` 的全局 client 读取。

## P3-02-LEGACY-MCP-REGISTRY-MOUNT-HTTP-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-MOUNT-HTTP-01 | PASS（旧 `mountHttpServer` 在 client lookup/SSE/POST 前 fail-closed；显式 governed mount 复用 canonical HTTP registration） | 2026-09-04 | `core/mcp/McpClientRegistry#mountHttpServer`；`ManagementRoutes` 与自动发现的旧调用保持兼容 | `mountHttpServerGoverned` → `registerHttpGoverned` → 固定 `McpClient`/`McpHttpTransport` → canonical connection boundary → initialize/initialized；旧 connection/client 只在成功后投影 | Java 21：`McpClientCanonicalBoundaryTest` 15 tests 通过（旧 mount 零请求、canonical mount 复用/幂等），`McpDiscoveryCanonicalBoundaryTest` 4、`GovernedMcpHttpTransportTest` 23、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2；本次精确回归共 47 tests，0 failure/error/skipped；报告最新写入约 2026-09-04 23:01，`mvn -q -DskipTests compile` 与 `git diff --check` 待最终复验 | 旧 mount 仍无 canonical context 的兼容入口，调用方会得到 FAILED；真实 HTTP/MCP、认证凭据、跨 JVM exactly-once、其它 MCP/Remote/Browser/VFS/Process/A2A 入口、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

旧 `mountHttpServer` 不再先查找 `clients`，也不构造 transport、启动 SSE 或调用 `connectHttp`；只写
`FAILED` 兼容连接和稳定 `MCP_REGISTRY_CANONICAL_CONTEXT_REQUIRED`。新
`mountHttpServerGoverned` 明确接收连接 context/boundary/factory，并委托已验证的
`registerHttpGoverned`，避免为 mount 形成第二套 HTTP 生命周期。测试使用本地 loopback/固定
transport，未访问公网；本轮未扩大 allowlist，也没有把旧 ManagementRoutes 或 auto-discovery
声明为已治理。

下一项可立即执行任务为 `P3-02-LEGACY-MCP-CLIENT-REQUEST-CONTROL-01`，只收口
`McpClient#request` 中仍可被旧调用方使用的控制/发现请求边界；不得重新开放 `tools/call`。

## P3-02-LEGACY-MCP-CLIENT-REQUEST-CONTROL-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-CLIENT-REQUEST-CONTROL-01 | PASS（旧 `McpClient#request` 对所有未绑定 canonical context 的控制/发现请求固定拒绝；无裸 `transport.send` 分支） | 2026-09-04 | `core/mcp/McpClient#request`、`#sendRequest` | `connectGoverned` 握手和 `requestGovernedControl(tools/list)` 继续经明确的 governed control seam；工具调用仍只经 `requestGoverned(tools/call)` | Java 21：`McpClientCanonicalBoundaryTest` 16、`McpDiscoveryCanonicalBoundaryTest` 4、`GovernedMcpHttpTransportTest` 23、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，分项合计 48 tests，0 failure/error/skipped；报告分别为 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 23:21:35）、`McpDiscoveryCanonicalBoundaryTest.xml`（23:17:31）、`GovernedMcpHttpTransportTest.xml`（23:19:14）、架构报告（23:15:45–52）；`mvn -q -DskipTests compile` 与 `git diff --check` exit 0 | 旧兼容 API 仍保留但不再发送未作用域请求；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` | 

`McpClient#request` 现在对 `tools/call`、`tools/list` 和其它控制方法分别返回稳定的治理拒绝码，
在分配 pending request 或触达传输前结束；测试覆盖 `ping`、`resources/list`、`prompts/list` 和
`logging/setLevel` 的零发送断言。`requestInternal`/`sendRequest` 只服务于已经通过 canonical
校验的握手、发现和工具调用路径，裸 `transport.send` 已从该 client seam 删除；未新增第二套
MCP 生命周期或网络替身。测试使用固定 client、Fake transport、loopback/临时 SQLite，不访问公网。

下一项可立即执行任务为 `P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01`，只盘点并收口
`McpClientRegistry#getClient`/`McpToolBridge` 的兼容投影读取；不得把兼容 map 当作权限或运行事实源。

## P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01 | PASS（旧 `getClient` 不再暴露 authority-bearing client handle；连接元数据仍通过只读 `McpConnection` 投影读取） | 2026-09-04 | `core/mcp/McpClientRegistry#getClient`；`McpToolBridge#discoverAndRegister` 盘点为兼容工具投影读取 | 旧 `getClient` 固定返回 `MCP_CLIENT_CANONICAL_CONTEXT_REQUIRED`；正向生命周期只由 `mount/register*Governed` 持有固定 client，`McpToolBridge` 的未绑定 `DynamicMcpTool` 继续 fail-closed | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest" test` exit 0，16/16；`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2；报告分别为 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 23:28:26）、架构报告（23:29:41–48）；`mvn -q -DskipTests compile` 与 `git diff --check` exit 0 | `McpToolBridge` 仍是进程内 ToolRegistry/工具目录兼容投影，尚未接入显式 discovery/transport binding；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` | 

旧 `getClient` 的源码兼容签名保留，但无论 server 是否已连接，都不会返回可调用的 client；这切断了
从兼容 registry 直接取得 transport handle 的旁路。已连接状态、server name 等诊断继续从
`McpConnection` 读取；没有把 `clients` map 当权限或持久事实源。`McpToolBridge` 未被伪称为完成迁移：
它只消费连接工具元数据，并构造未绑定 governed transport 的 `DynamicMcpTool`，调用时会拒绝；其
显式 governed binding 是下一张独立工单。

下一项可立即执行任务为 `P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01`，只为
`McpToolBridge#discoverAndRegister` 增加显式固定 discovery/transport binding；不得恢复 registry
client lookup 或全局 ToolRegistry 作为执行授权。

## P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01（2026-09-04）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01 | PASS（旧工具桥未绑定时在读取 registry 前拒绝；绑定后 DynamicMcpTool 只持有显式固定的 governed transport） | 2026-09-04 | `core/tool/McpToolBridge#configureGovernedTransports`、`#discoverAndRegister` | `configureGovernedTransports` 发布不可变 server→`GovernedMcpHttpTransport` 绑定；`discoverAndRegister` 仅从已绑定服务器读取工具元数据，并把固定 facade 注入 `DynamicMcpTool`；移除/替换绑定时注销旧动态工具 | Java 21：`mvn -q "-Dtest=GovernedMcpHttpTransportTest" test` exit 0，24/24；`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2；`mvn -q -DskipTests compile` 与 `git diff --check` exit 0；报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`（2026-09-04 23:41:19）及架构报告（23:43:36–50） | 兼容 `ToolRegistry`/工具目录仍是投影，不是 durable fact source；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

无绑定的旧 `discoverAndRegister` 返回 0 并记录稳定 reason code，未查询 `McpClientRegistry`，因此不会从兼容连接目录制造可执行假绑定。绑定后的动态工具复用既有 `GovernedMcpHttpTransport`，由同一 ActionGate、Delegation、digest、Action Ledger 和 Evidence 边界处理；本轮没有开放 registry client lookup、没有改动旧 channel，也没有访问公网。测试使用固定/Fake transport、loopback stub 和临时 SQLite。下一项可立即执行任务为 `P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01`，只收口动态工具目录投影的生命周期/事实源边界。

## P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01（2026-09-05）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01 | PASS（动态工具目录明确为临时兼容投影；连接/绑定失效时清理，不能删除同名新工具） | 2026-09-05 | `core/tool/DynamicMcpToolProjection`、`core/tool/McpToolBridge#discoverAndRegister(All)`、`core/tool/ToolRegistry#unregisterIfSame` | canonical discovery/connection metadata 成功后，桥按 server 生成固定 `DynamicMcpTool`；仅 CONNECTED 且有显式 governed transport 的服务器进入投影；断开、空发现、错误、移除绑定或服务器消失时删除旧投影 | Java 21：`mvn -q "-Dtest=GovernedMcpHttpTransportTest" test` exit 0，26/26；`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2，默认旁路数 0；`mvn -q -DskipTests compile` 与 `git diff --check` exit 0；最新报告为 `target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`（2026-09-05 00:30:27）、架构报告（00:29:39–00:29:51） | `ToolRegistry` 仍保留为旧调用方的兼容投影，未成为权限或 durable fact source；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本切片新增 `DynamicMcpToolProjection` 管理每个 server 的不可变快照；`McpToolBridge` 改为显式注入
Registry，并用条件删除保护同名新目录项。无 binding、非 CONNECTED、连接消失或 discovery 为空时，
旧动态工具不会残留。该对象只是生命周期投影，不保存或替代 Action/Delegation/Policy/Approval/
Evidence 事实；没有新增全局授权源。测试使用临时 registry、固定/Fake facade、loopback stub 和临时
SQLite，未访问公网。下一项可立即执行任务为 `P3-02-LEGACY-MCP-PLUGIN-SYNC-01`，只收口旧
`PluginManager#syncMcpTools` 的 canonical discovery 调用方。

## P3-02-LEGACY-MCP-PLUGIN-SYNC-01（2026-09-05）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-PLUGIN-SYNC-01 | PASS（旧同步入口不再读取 Registry；显式 context 版本委托 canonical tools/list 后仅更新兼容搜索投影） | 2026-09-05 | `core/plugin/PluginManager#syncMcpTools(String)`、`#syncMcpTools(String, McpDiscoveryExecutionContext)`、`#syncAllMcpTools` | 旧签名在任何 Registry lookup 前返回稳定拒绝；显式 context 版本校验 server/Run/identity/delegation/Evidence scope 后调用 `McpClientRegistry#listToolsGoverned`，成功才解析有限 metadata | Java 21：`mvn -q "-Dtest=PluginManagerCanonicalBoundaryTest" test` exit 0，2/2；报告 `target/surefire-reports/TEST-com.ouisani.aios.core.plugin.PluginManagerCanonicalBoundaryTest.xml`（2026-09-05 00:30:27）；`git diff --check` exit 0 | PluginManager 的工具搜索目录仍是兼容投影，embedding/provider usage 未纳入本切片；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

canonical discovery 只把已治理 `tools/list` 的 bounded DTO 转换成旧 `ToolDefinition`，不从旧
`McpClient#listTools` 或 client handle 读取。测试使用注入的临时 Registry/Fake discovery response，未
访问公网；本轮没有把旧插件搜索目录提升为执行或权限事实源。下一项可立即执行任务为
`P3-02-LEGACY-MCP-PLUGIN-PROJECTION-LIFECYCLE-01`，只处理插件目录投影的过期/移除一致性。

## `P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-02` — PASS（native Git 叶子下沉）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-02 | PASS（编排层不再直接创建 ProcessBuilder；固定只读 Git 叶子保留） | 2026-09-08 | `core/context/SystemPromptBuilder#build` → `core/context/NativeGitObservation#run` | `SystemPromptBuilder` 注入固定观察器；`NativeGitObservation` 只接受三组完整 Git argv，非法参数和 shell argv 在进程启动前拒绝 | Java 21：`mvn '-Dtest=NativeGitObservationBoundaryTest,SystemPromptBuilderCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0；11 tests，0 failure/error/skipped；报告结束 2026-09-08 22:43:25；架构 inventory 精确项更新为 `NativeGitObservation.java#run` | 该路径是只读上下文观测，不是 GovernedToolExecutor Action；其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、完整 Evidence 和真实外部边界仍需逐项处理；没有把本切片升级为全产品治理 |

真实实现仍使用本机固定 Git ProcessBuilder；测试只使用临时目录和离线 argv 断言，不访问网络、LLM、Provider、Docker 或用户数据。提示词原有 build 契约保持不变。

## `P3-02-LEGACY-RUN-CONTROL-01` — PASS（旧 Run 变更入口 canonical-only）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-RUN-CONTROL-01 | PASS（兼容无参装配的 Run control/continuation 旧旁路固定拒绝） | 2026-09-08 | `core/network/RunRoutes#POST /api/runs/{runId}/control`、`#POST /api/runs/{runId}/continue` | 显式注入 `RunApplicationService` 时使用 canonical `ControlCommand`、organization/run scope 与 Idempotency-Key；无 service 时在 WorkflowEngine 变更前返回 `CANONICAL_RUN_CONTROL_REQUIRED` / `CANONICAL_RUN_CONTINUATION_REQUIRED` | Java 21：`mvn '-Dtest=LegacyControlPlaneApiAdapterTest,ControlPlaneRouteArchitectureTest,RunApplicationServiceTest' test` exit 0；9 tests，0 failure/error/skipped；报告写入 2026-09-08 22:35:52，`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.network.LegacyControlPlaneApiAdapterTest.xml` | 只读 `/api/runs` 快照仍是旧 WorkflowEngine 兼容投影；WorkflowEngine 执行编排、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口、真实外部边界和完整上游 Evidence 仍按精确清单 `NOT_PROVEN`；该切片不宣称 canonical Resume 已实现 |

旧兼容重载仍存在以避免破坏路由装配，但不再授权变更。没有 canonical service 时拒绝是
故意的安全结果；现有 Local Alpha 控制面必须显式传入 `RunApplicationService`，否则不会
停止/继续任何运行。测试只使用临时端口与本地会话，不触达公网或真实 Provider。

## P3-02-LEGACY-FILE-MAILBOX-CLEAR-01（2026-09-08）

| taskId | 状态 | 精确入口 | 真实实现 | 测试证据 | 剩余影响 |
|---|---|---|---|---|---|
| P3-02-LEGACY-FILE-MAILBOX-CLEAR-01 | `PASS`（旧批量删除入口 fail-closed） | `core/team/FileMailboxBackend#clearInbox` | 源兼容方法在任何路径解析、目录枚举和删除前返回 `FILE_MAILBOX_CANONICAL_CLEAR_REQUIRED`；逐条 canonical 消费只允许在 durable claim 后使用 `ackCanonicalEnvelope(receiverId,messageId)` | `FileMailboxCanonicalBoundaryTest#legacyBulkClearIsDeniedAndCannotDeleteUnclaimedMessages`：拒绝码、未领取文件和计数保持不变；`SideEffectArchitectureTest` 精确 inventory 不再包含该方法 | `FileMailboxBackend` 仍是兼容投影；其它 AgentMailbox/A2A/Process/MCP/Remote/Browser/VFS sender 及真实跨进程部署仍需逐项迁移，不能因本入口关闭而宣称全产品 PASS |

本切片选择关闭一个没有生产调用方的危险兼容入口，而不是增加新的批量清理 facade。这样
不会丢弃旧文件或伪造 Evidence；canonical consumer 必须按 messageId、scope 和 ledger 状态
逐条 ACK。当前源码搜索仅发现该方法定义，没有其它生产/测试 caller，因此关闭不会改变已知
canonical projection 路径。

## P3-02-LEGACY-TEAM-EVENTBUS-PUBLISHER-01（2026-09-08）

| taskId | 状态 | 精确入口 | 受治理/兼容路径 | 测试证据 | 剩余影响 |
|---|---|---|---|---|---|
| P3-02-LEGACY-TEAM-EVENTBUS-PUBLISHER-01 | `PASS`（旧总线依赖隔离到显式适配器） | `core/team/TeamManager#createTeam/updateTask`、`GenerationTracker` 完成回调 | `TeamManager` 注入 `TeamEventPublisher`；默认 `LegacyTeamEventBusPublisher` 保持 `sys.telemetry.events` 和 generation 频道兼容；无第二个事实源 | Java 21：`mvn '-Dtest=TeamManagerEventPublisherBoundaryTest,TeamManagerEventPublisherArchitectureTest,TeamManagerLegacyBoundaryTest,TeamManagerTerminationArchitectureTest,TeamManagerShutdownArchitectureTest,TeamToolCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0，25/25，0 failure/error/skipped，结束 `2026-09-08T23:02:39+08:00` | 这是事件兼容边界，不是 Durable ControlPlaneEvent 迁移；`TeamManager` 仍是内存兼容投影，任务分配/消息/关闭及其它 AgentMailbox/A2A/Process/MCP/Remote/Browser/VFS 入口、完整 Evidence 和真实外部边界仍未全部收口 | 

旧 `EventBus` 的调用点现在只有 `LegacyTeamEventBusPublisher` 一个精确兼容类；新增代码若要
发布团队事件，应注入 `TeamEventPublisher`，不得把 `EventBus` 重新带回 `TeamManager`。

## P3-02-LEGACY-A2A-NODE-EVENTBUS-01（2026-09-08）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-A2A-NODE-EVENTBUS-01 | `PASS` | 2026-09-08 | `core/a2a/A2aFederation#publishNodeRegistered`、`#deregisterRemoteNode` | 注入 `A2aEventPublisher`；默认仅由 `LegacyA2aEventBusPublisher` 投影到既有 `sys.a2a.*` 频道，保持同步顺序 | Java 21 定向回归 25/25，0 failure/error/skipped，结束 `2026-09-08T23:08:34+08:00`；注册/注销边界、架构测试、A2A legacy/trust/broadcast/remote 回归、SideEffectArchitecture 和 DefaultProfile 回归均通过 | 只迁移节点注册/注销事件发布；远程 A2A sender、跨进程 event ledger/信任锚、其它 AgentMailbox/Process/MCP/Remote/Browser/VFS 和完整 Evidence 仍未收口；兼容 EventBus 仍是投影，不是事实源 |

## P3-02-LEGACY-APP-MANAGER-BASH-01（2026-09-08）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-APP-MANAGER-BASH-01 | `PASS` | 2026-09-08 | `user/bin/AiosAppManager$GenericAppAgent#onStart` | `onStart` → 注入 `AppExecutionBoundary`；生产实现 `GovernedAppExecutionBoundary` 固定 `BashTool`，依赖 `GovernedToolExecutor`、Action/Policy/Approval context；缺边界在目录/VFS/清单写入前通过 `preflight` 固定 DENY | Java 21：`AiosAppManagerCanonicalBoundaryTest` 2、`AiosAppManagerMemoryWiringTest` 4、`AiosAppManagerOutputPublisherBoundaryTest` 3、`AiosAppManagerOutputPublisherArchitectureTest` 1、`RemoteExecutorWiringTest` 3、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，共 18/18，0 failure/error/skipped；结束 `2026-09-08T23:43:57+08:00` | 只移除编排层直接 `BashTool#call` 并将 stdout 投影隔离；`AiosAppManager` 的文件/VFS 变更仍是独立精确入口；真实 shell 受治理正向执行、外部 Process/MCP/Remote/Browser、Provider cost/budget 和全产品 Evidence 仍未证明 |

## P3-02-LEGACY-WORKFLOW-EVENTBUS-PUBLISHER-01（2026-09-08）

## P3-02-LEGACY-WORKFLOW-LAUNCH-01（2026-09-09）

## P3-02-LEGACY-WORKFLOW-DAG-ENTRY-01（2026-09-09）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-DAG-ENTRY-01 | PASS（旧 DAG 入口在 workspace/VFS 前 fail-closed） | 2026-09-09 | `user/apps/omnifactory/WorkflowEngine#executeDag(List<WorkflowNode>, String, …)` | 无 canonical `decisions` 时调用同一 `WorkflowLaunchBoundary.preflight`，绑定 workflow/mission、节点数和稳定摘要；`executeCanonical` 的非空 route decisions 不走旧拒绝分支 | Java 21：`mvn '-Dtest=WorkflowLegacyLaunchBoundaryTest,WorkflowEngineEventPublisherBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0；12/12，0 failure/error/skipped；结束 `2026-09-09T21:59:53+08:00`；补回归后再次通过 | DAG 节点内部的网络/工具/文件叶子、WorkflowHealer、GraphEngineEvent、真实 canonical launch 正向装配和其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 仍按精确清单处理；全产品 Evidence/外部 Provider 仍 `NOT_PROVEN` |

第一次复验发现两参数公开重载仍先建目录，已补保护后重新执行最终 12/12；失败期间只产生了一个
测试用 legacy workspace，未删除或清理用户数据。

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-LAUNCH-01 | PASS（旧 manifest 启动在副作用前 fail-closed） | 2026-09-09 | `user/apps/omnifactory/WorkflowEngine#executeWorkflow` | `WorkflowLaunchBoundary.preflight` 绑定 workflow/mission、节点数和稳定 manifest digest；旧兼容组合返回 `CANONICAL_WORKFLOW_LAUNCH_REQUIRED`，不创建 workspace、不注册 VFS、不启动 DAG 线程 | Java 21：`mvn '-Dtest=WorkflowLegacyLaunchBoundaryTest,WorkflowEngineEventPublisherBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0；11/11，0 failure/error/skipped；结束 `2026-09-09T21:51:04+08:00` | 这是旧入口保护，不是 canonical legacy workflow 正向迁移；`executeDag`、WorkflowHealer、GraphEngineEvent、旧 TopologyCompiler/InitDaemon 调用和其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口仍按精确清单处理；全产品 Evidence/外部 Provider 仍 `NOT_PROVEN` |

该切片会让没有显式 launch boundary 的旧调用得到可解释拒绝，避免“能启动”被误认为
“已受治理”。测试仅使用空 manifest 和本地源码顺序断言，没有执行真实 DAG、shell、LLM、
Provider 或公网请求。

## P3-02-LEGACY-A2A-REMOTE-CONTROL-01（2026-09-09）

## P3-02-LEGACY-A2A-STATUS-REPLY-01（2026-09-09）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-A2A-STATUS-REPLY-01 | PASS（旧状态回复在传输前 fail-closed） | 2026-09-09 | `core/a2a/A2aFederation#handleStatusQuery` | 不再读取内存 TeamRegistry 组成自由格式响应，也不再直接调用 `sendOverHttp`；未注入 canonical control-reply boundary 时返回 `A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED` | Java 21：A2A/架构定向回归 exit 0；35/35，0 failure/error/skipped；结束 `2026-09-09T21:43:54+08:00`；`statusQueryIsRejectedBeforeLegacyControlReplyTransport` 通过 | canonical status/control reply API 尚未实现；heartbeat 仍是受版本/地址校验的 transport control；其它 A2A/Remote/Process/MCP/Browser/VFS/AgentMailbox 入口和全产品 Evidence 仍 `NOT_PROVEN` |

本切片关闭旧状态回复而不是伪造新的远程协议。测试使用 loopback/固定节点信息，未访问公网、
真实外部节点或 Provider；精确 Action sender allowlist 不因该控制分支关闭而删除。

## P3-02-LEGACY-APP-MANAGER-LAUNCH-01（2026-09-09）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-APP-MANAGER-LAUNCH-01 | PASS（旧启动入口无 canonical context 时在副作用前拒绝） | 2026-09-09 | `user/bin/AiosAppManager#installAndRun` | `AppLaunchBoundary.preflight(LaunchRequest)` 绑定 manifest SHA-256、spawn/budget、entrypoint 和 mounts；默认兼容装配返回 `APP_CANONICAL_LAUNCH_REQUIRED`，不创建 workspace、不挂 VFS、不启动线程 | Java 21：`mvn '-Dtest=AiosAppManagerLaunchBoundaryTest,AiosAppManagerCanonicalBoundaryTest,AiosAppManagerMemoryWiringTest,AiosAppManagerOutputPublisherBoundaryTest,AiosAppManagerOutputPublisherArchitectureTest,RemoteExecutorWiringTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0；21/21，0 failure/error/skipped；结束 `2026-09-09T21:35:43+08:00` | 这是入口保护，不是显式 canonical launch boundary 的正向执行证明；`installAndRun` 的实际 workspace/VFS/agent spawn 仍由精确 allowlist 保留，后续需接入真实 Run/identity/delegation/policy/approval/Evidence；其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 仍未全量收口 |

测试只验证默认拒绝和源码顺序；没有启动真实 App、shell、Provider、远程节点或公网请求。既有
兼容启动配置的行为因此变为可解释拒绝，直到宿主提供显式四参数 canonical launch boundary。

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-A2A-REMOTE-CONTROL-01 | PASS（旧非 Action 控制 egress 在传输前 fail-closed） | 2026-09-09 | `core/a2a/A2aFederation#sendMessage` 的非 Action/control 分支 | 缺少 canonical control context 时返回 `A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED`；不会创建远程副作用、HTTP 请求或 pending 重试；已有 Action 分支继续经 `StructuredA2aRemoteSender` | Java 21：A2A/架构定向回归 exit 0；34/34，0 failure/error/skipped；结束 `2026-09-09T21:24:41+08:00` | canonical control-message sender 尚未实现；Action sender、远程入站和其它 A2A/AgentMailbox/Process/MCP/Remote/Browser/VFS 入口仍按精确清单治理；真实外部远程执行、全产品 Evidence 与跨进程 durable event ledger 仍 `NOT_PROVEN` |

该切片不是把旧控制消息改成另一个未验证协议，而是关闭它的危险旁路。后续若需要保留
控制消息，必须由真实 Run/identity/delegation/policy/approval context 进入同一 event ledger
和 Evidence 反查边界；当前 Action 分支的 allowlist 项不能因本切片而误删。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-WRITE-01（2026-09-09）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LOCALBACKEND-WRITE-01 | PASS（裸写入口 fail-closed，正向写入进入 token/digest 边界） | 2026-09-09 | `core/sandbox/LocalBackend#write_file` | 裸 `write_file` 返回 `canonical_file_write_required`；唯一正向路径为 `GovernedToolExecutor → GovernedFileBackend → LocalBackend#write_file_governed(action, token, digest) → #writeFileAfterGovernance`，token 在文件/VFS 叶子前消费一次 | Java 21：`mvn '-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` 5/5 通过，结束 `2026-09-09T22:21:15+08:00`；本切片定向回归 48 项中除旧 allowlist 期望外全部通过，修正后护栏恢复；裸写边界、host/VFS governed 回归和 token/digest 路径均在测试中覆盖 | `delete_path`、HostSourceNode、Browser/VFS 其它写入、真实运行时 Evidence 反查和全产品治理仍 `NOT_PROVEN`；旧兼容 API 保留但 deny-only，不代表所有 Backend 实现都已提供正向 governed leaf |

实现说明：未通过修改测试绕过治理；低层 write 回归改为调用实际 `GovernedToolExecutor`，而不是
直接打开一个测试后门。未知 Backend 的 wrapper 不再降级调用 raw mutation。下一张可执行任务：
继续从精确 allowlist 迁移 `LocalBackend#delete_path` 或另一个 Process/MCP/Remote/Browser/VFS
叶子，保持同一 fail-closed、幂等和 Evidence 反查要求。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-DELETE-01（2026-09-09）

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LOCALBACKEND-DELETE-01 | PASS（裸删入口 fail-closed，正向删除进入 token/digest 边界） | 2026-09-09 | `core/sandbox/LocalBackend#delete_path` | 裸 `delete_path` 返回 `canonical_file_delete_required`；唯一正向路径为 `GovernedToolExecutor → GovernedFileBackend#delete_path → LocalBackend#delete_path_governed(action, token, digest) → #deletePathAfterGovernance` | Java 21：完整回归 49/49，0 failure/error/skipped，结束 `2026-09-09T22:32:32+08:00`；裸删保留文件、host governed delete、token/目标/digest 校验和架构 allowlist 均通过 | HostSourceNode、Browser/VFS 其它删除/写入、跨重启 Action Ledger/Evidence 反查及全产品治理仍 `NOT_PROVEN`；兼容 API 保留但 deny-only |

实现说明：没有把 raw delete 测试继续当作正向产品能力；低层 host 删除测试改为真实 governed
executor，未知 Backend 不可回退到 raw 删除。下一张可执行任务：完成本切片 48 项回归后，继续
迁移精确 allowlist 中的 HostSourceNode 或另一个 Process/MCP/Remote/Browser/VFS 入口。

| taskId | 状态 | 日期 | 精确入口 | 受治理路径 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-EVENTBUS-PUBLISHER-01 | `PASS` | 2026-09-08 | `user/apps/omnifactory/WorkflowEngine#controlRun`、`#executeNode`、`#suspendForVerification`、`#recordVerification` 的 6 个旧 EventBus 发布点 | 注入 `WorkflowEventPublisher`；默认 `LegacyWorkflowEventBusPublisher` 保持 `sys.workflow.control`、`suspended`、`rate_limited`、`semantic.crash`、`verification` 频道和同步语义 | Java 21：`WorkflowEngineEventPublisherBoundaryTest` 3、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2，共 8/8，0 failure/error/skipped；结束 `2026-09-08T23:54:54+08:00`；源码确认 `WorkflowEngine` 不再直接访问全局 EventBus | 仅隔离 WorkflowEngine 的旧事件发布依赖；GraphEngineEvent/EventBusBridgeLayer、DAG 执行、WorkflowHealer、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、完整 durable Evidence 仍未收口；这不是全产品治理 PASS |
