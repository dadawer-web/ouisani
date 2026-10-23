# P1-13 Local Alpha 异构 E2E 证据矩阵

日期：2026-08-23（Asia/Shanghai）
状态：**PARTIAL**

本工单只增加离线 E2E fixture 和证据，不新增产品功能。后端控制面、Registry、Router、两个 Adapter、GovernedToolExecutor、Approval、Artifact/Evidence 和 SQLite 都走真实实现；Fake LLM、HTTP stub、临时 SQLite、临时 ResourceSpace 和测试审批订阅者只用于本地回归。所有外部连接均绑定 `127.0.0.1`，没有公网、真实 Provider 或用户数据。

## 需求—事件—数据库—UI—测试矩阵

| 需求 | 事件/契约证据 | SQLite/ResourceSpace 事实 | UI 证据 | 测试证据与状态 |
|---|---|---|---|---|
| 注册 Builtin 与 HTTP reference Executor | `EXECUTOR_REGISTERED`、`EXECUTOR_HEALTH_CHANGED`；两个 Adapter 都返回 `describe`/`health` | `executor`、`capability` 表记录 `executor-builtin-p1-13` 与 `executor-http-p1-13` | 既有 Agent Network 页面能展示控制面 Executor，但没有本 fixture 的非空浏览器录制 | `LocalAlphaHeterogeneousE2ETest` 注册并验证 AVAILABLE；**后端 PASS，UI fixture NOT_PROVEN** |
| 互补 Capability 与治理等级 | Builtin：`cap-read-p1-13` / `GOVERNED`；HTTP：read + `cap-write-p1-13` / `MANAGED` | Registry 持久化 adapter type、protocol、manifest 和治理等级 | 页面已有治理等级解释；本 fixture 未注入页面 | P1-13 断言同一 read requirement 可由两者满足，write 只能由 HTTP 满足；**PASS（离线）** |
| Organization、两个 Profile、ResourceSpace、默认拒绝 Policy | 注册、Profile/Assignment/Policy 使用领域对象；节点事件带组织、Profile、Run 关联 | `organization`、`agent_profile`、`executor_assignment`、`resource_space`、`policy_set/version/binding` 表；ResourceSpace 是 JUnit 临时目录 | P1-11/P1-12 已有创建/读取页面，但不是本次 fixture 的非空证据 | fixture 创建 reader/writer Profile、主/备用 Assignment、只允许 `read` 的 Policy；**PASS（离线）** |
| 非代码 Mission 与固定 Plan | `Mission → PlanVersion → Run`，Plan 节点为 read/reference/backup，固定依赖不调用真实 LLM | `mission_specs`、`plan_versions`、`control_plane_runs`、`run_nodes` | Mission Wizard 已有固定 Plan 页面；本次未在浏览器创建该 Mission | `MissionApplicationService` 创建并确认 version 1，Run 使用独立 runId；**PASS（离线）** |
| 两个 Executor 按依赖协作 | Builtin 输出结构化 progress；HTTP 输出 action/event/result；`AGENT_INSTANCE_STARTED` 关联 Run/Profile/Lease | `agent_instances`、Run control journal、transactional outbox 记录应用服务事实 | 没有本 fixture 的 Timeline 浏览器截图 | read 节点实际走 Builtin，reference 节点实际走本地 HTTP stub，均通过 Router/Run service；**PASS（离线）** |
| 低风险读取通过，高风险写入等待审批 | HTTP ActionRequest 携带 capability、身份、scope、digest；Approval 使用 WAITING → ALLOW_ONCE | `policy_decisions`/approval 记录请求、决定、消费状态和 digest | P1-12-C 只证明真实空态与 EVIDENCE_GAP，不证明本 fixture 的非空待审批页面 | `GovernedToolExecutor` 无订阅者时 DENY；持久 Approval WAITING；**PASS（离线）** |
| 拒绝无副作用，ALLOW_ONCE 仅执行一次 | `RUN_APPROVAL_DECIDED`；ActionGate 保留 reason code；重复 action 在进程内幂等 | 不把工具正文写入 SQLite；side-effect 由测试计数器观测 | 未在浏览器点击本 fixture 的审批按钮 | DENY 路径叶子调用数为 0；ALLOW_ONCE 消费后第二次 DENY；实际允许的叶子调用数为 1；**PASS（离线）** |
| 禁用 Executor 与人工选择兼容备用 | Registry quarantine/health 状态；新 AgentInstance/Lease 事件只指向 HTTP；旧 callback 校验失败 | 新 Assignment/Lease 作用域含 Run/Node；旧事实未被覆盖 | P1-11 有禁用影响预览，但没有本 fixture 的非空浏览器证据 | 先路由到 Builtin，再 quarantine；`manualReassign(preferred=http)` 成功，旧 Lease/callback 被拒；**PASS（离线）** |
| Artifact、Memory、PolicyDecision、Evidence 聚合 | Artifact/Evidence DTO 只保存稳定引用与摘要；Evidence 状态可为 `VERIFIED`/`EVIDENCE_GAP` | 临时 ResourceSpace 写入非代码 `alpha-result.json`；Artifact metadata 保存 digest/location；SqliteMemoryProvider 重开后读回；Evidence 关联 decision/approval/action | P1-12-C 有 EVIDENCE_GAP 截图，但不是本 fixture 的非代码 Artifact 页面 | digest 校验、ArtifactMetadata、EvidenceRecord、MemoryRecord 和重开读取均通过；Action 可反查 instance/executor/digest/result；**PASS（离线）** |
| 页面刷新/事件重连与后端重启边界 | 事件以 eventId/Run/Lease 作用域记录；不复用旧 Approval/Lease | 重开 Mission/Plan/Run/Evidence/Memory repository；PAUSED 控制事件持久存在 | 真实临时 fixture 的 Control Tower 首次读取、`tab.reload()`、断线态和重连态均有截图 | Service/repository composition reopen、浏览器刷新/Realtime 断线重连和真实 jar 重启均已验证；**PASS（浏览器 fixture）** |
| 非终态 Run 重启后标记 PAUSED/INTERRUPTED，不自动继续 | 当前测试记录 PAUSED journal，断言 HTTP stub `startCalls == 1`；`recoverAfterStartup()` 不启动 Adapter | v10 `control_plane_run_status` 保存 PAUSED/INTERRUPTED，`MissionPlanRepository` 读取 canonical 状态 | 重启后 Run 深链显示 `INTERRUPTED`，没有自动继续提示 | 模拟启动边界与真实 jar 重启均将非终态归一为中断；旧 Approval/Lease 不复用；**PASS（本地）** |

## 可复现命令

在 `E:\ouisani\neuron-java`：

```text
mvn "-Dtest=LocalAlphaHeterogeneousE2ETest,ExecutorRegistryTest,ExecutorRouterTest,RunApplicationServiceTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest,SqliteMemoryProviderTest,BuiltinQueryAgentAdapterTest,HttpAgentAdapterTest,AgentAdapterContractTest,AssignmentLeaseTest,CleanLocalStartupTest" test
# Tests run: 53, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; Finished at: 2026-08-23T22:09:10+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Finished at: 2026-08-23T22:05:22+08:00

git diff --check
# No output; EXIT 0
```

本次 Maven 组合套件中的 `LocalAlphaHeterogeneousE2ETest` 为 1 项，0 failure/error/skipped。当前报告文件为本次运行生成的 `target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.LocalAlphaHeterogeneousE2ETest.xml`；未使用旧报告作为结果来源。

## 真实实现、测试替身与剩余边界

- 真实实现：`ExecutorRegistry`、`ExecutorRouter`、`MissionApplicationService`、`RunApplicationService`、`BuiltinQueryAgentAdapter`、`HttpAgentAdapter`、`GovernedToolExecutor`、`ActionGate`、`ApprovalService`、`ArtifactEvidenceApplicationService`、`SqliteMemoryProvider` 和 SQLite migrations。
- 测试替身：Fake QueryEngine/Fake read/write Tool、`com.sun.net.httpserver.HttpServer` loopback stub、JUnit 临时目录/数据库，以及显式 EventBus approval subscriber。它们不替代生产 adapter、权限、审计和 repository 实现。
- 未宣称：真实 LLM/Provider、公网、远程 Agent、完整浏览器非空控制台、真实 Java 进程重启操作、Checkpoint/Resume、自动替换。这些边界不属于本工单可偷偷补入的 Stage 3 功能；后端启动边界的 canonical `PAUSED/INTERRUPTED` 归一化已由 v10 与离线测试证明。

## P1-13-BROWSER-PERSISTED-FIXTURE（2026-08-23 22:33:00 +08:00）

状态：**PASS（原子浏览器持久 fixture 验证；P1-13 总体仍 PARTIAL）**

本原子工单没有新增产品代码。使用最新 Java 21 jar、`local` profile、`127.0.0.1:8080`、Vite `localhost:5173`、短期 local cookie session 和临时数据根 `C:\\Users\\lone\\AppData\\Local\\Temp\\p1-13-browser-persisted-20260823-222009\\data`，通过既有 `/api/v1` 写入两个 Executor、Organization、两个 Profile、Assignment、ResourceSpace、默认拒绝 Policy、固定 Mission/Plan 和一个 Run。没有写入源码目录、用户数据或公网。

| 断言 | 实际证据 | 结果 |
|---|---|---|
| 控制塔非空 | `/` 真实读取两个 Executor（`GOVERNED`/`MANAGED`）和 Run；页面没有示例数据 | PASS |
| 刷新后事实不丢 | `tab.reload()` 后同一 Executor ID、Run ID 和 `SUBMITTED` 状态重新由 API 读取 | PASS |
| Realtime 断线态 | 明确停止本轮 Java PID `35212` 后，控制塔显示 `实时断线` 与 `Kernel Offline`，已有快照不被伪造成空 | PASS |
| Realtime 重连 | 用同一 jar/同一数据根启动 PID `4016` 后，控制塔恢复 `实时连接`；点击刷新重新读取 API | PASS |
| jar 重启边界 | 重启后 API 读回两个 Executor、Organization、Plan v1、Run 和 1 条 Run 事件；Run 由 `SUBMITTED` 归一为 `INTERRUPTED`，没有新 Run、自动继续或旧 Lease 复用 | PASS |
| Mission/Plan/Run/Evidence 深链 | `/missions/mission-browser-persisted` 读回 `CONFIRMED`/Plan v1；`/runs/run-94fbc560-71ca-4ce8-8dee-56cfb8e2f0a6` 读回 Timeline；Evidence 页显示 `EVIDENCE_GAP`，不补造正文 | PASS |

浏览器截图：

- `docs/evidence/P1-13-browser-persisted-control-tower.png`
- `docs/evidence/P1-13-browser-persisted-control-tower-refresh.png`
- `docs/evidence/P1-13-browser-persisted-after-restart.png`
- `docs/evidence/P1-13-browser-persisted-reconnected.png`

真实实现是现有 `/api/v1`、Cookie session、SQLite migration/read-model、Control Tower API/Realtime 和 Run recovery；本次没有使用浏览器 mock。Approval 非空记录没有伪造：当前 local 默认 composition 没有已分配 `agent_instances`，因此 `/approvals` 保持真实空态；P1-13 离线测试中的等待审批、`ALLOW_ONCE`、副作用计数、Artifact/Evidence 和 Fake/loopback Adapter 证据仍以 `LocalAlphaHeterogeneousE2ETest` 为准。完整真实 Executor 协作、非代码 Artifact UI、Checkpoint/Resume、自动替换和生产 Provider 仍 `NOT_PROVEN`。

## P1-13-BROWSER-PERSISTED-FIXTURE 修复复验（2026-08-24 00:55 +08:00）

状态：**PASS（浏览器持久 fixture 与非空控制面证据；P1-13 总体仍 PARTIAL）**。

上一段“local 默认 composition 没有 `agent_instances`、Approval/Artifact 保持空态”的结论已由本次复验替代。默认 composition 仍然**不自动猜测或启动 Adapter**，保持 fail-closed；本次通过显式 `/api/v1` Route/Approval/Artifact Application Service 在同一临时 SQLite 中创建了真实的 `agent_instances`、Assignment/Policy Lease、待审批和 Artifact 元数据，没有直接写库、没有伪造 UI 数据。

| 断言 | 本次证据 | 结果 |
|---|---|---|
| local composition 能形成受作用域的 AgentInstance | `ControlPlaneNodeRouteTest` 通过；浏览器 Run `run-42201d1c-95f9-4d15-b66c-73e46f483fa7` 的 `/control-state` 返回 `profile-browser-reader`、`executor-browser-builtin`、`instance-browser-facts-3`、`lease-browser-facts-3`、`policy-lease-browser-facts-3` 和 digest | PASS |
| Approval 非空且可反查 | `/runs/{runId}/approvals` 显示真实 `decision-browser-facts-4`、Organization、Run、AgentInstance、Action digest、Capability、Policy、ResourceSpace、TTL；按钮只提供 `ALLOW_ONCE`/`DENY` | PASS |
| Artifact/Evidence 非空且不伪造正文 | `/runs/{runId}/evidence` 显示 `artifact-browser-facts-4`、`EVIDENCE_GAP`、`VERIFIER_NOT_CONFIGURED`、location/digest/producer 引用；正文仍不进入 SQLite/DTO | PASS |
| Control Tower 深链进入新控制面 | `/approvals` 显示上述真实审批；阻塞 Run 的“查看证据”进入具体 `/runs/{runId}/evidence`；Mission link 进入 `/missions`，不再落到旧空 Tools Console | PASS |
| AgentProfile 显示 | Run DTO 映射补回 `agentProfileId`；浏览器显示 `profile-browser-reader`，不再显示“未知” | PASS |
| Jar 重启后持久边界 | Java 21 `/api/health` 返回 `javaMajorVersion=21`、`databaseSchemaVersion=10`；重启后旧非终态 Run 读为 `INTERRUPTED`，Approval/Artifact 仍可按 Run 查询，未自动继续、未复用旧 Lease/Approval | PASS |

本次代码修改：后端补入显式可注入 Adapter composition、Policy Binding/节点 Route/Approval/Artifact 元数据 API、可空 Lease 时间读取、Run 事件序号边界和 `agentProfileId` DTO；前端修复 `decisionId`/`WAITING` 映射、Control Tower 深链和 Mission Wizard 持久只读断言，并将 Vitest worker 限定为 Windows 可重复的单 worker。

复现命令与结果：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ControlPlaneNodeRouteTest,ExecutorRouterTest,RunApplicationServiceTest" test
# Tests run: 11, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS; 2026-08-24T00:50:29+08:00
mvn -DskipTests package
# BUILD SUCCESS; 2026-08-24T00:51:18+08:00

cd E:\ouisani\neuron-workflow-ui
npm run ci:frontend
# check/lint/build EXIT 0; Test Files 15 passed / Tests 37 passed; 1858 modules
```

真实实现是 SQLite migration/repository、Run/Router/Application Service、稳定 API DTO、Cookie session 和浏览器通过本地 Java API 的读取。Fake LLM、loopback HTTP stub、测试审批订阅者仍只属于离线回归；本次浏览器非空数据没有使用前端 mock。真实 Provider、完整 Checkpoint/Resume、自动替换以及外部 Agent 自行执行动作仍可被 Neuron Gateway 拦截的生产证据仍为 **NOT_PROVEN**。

## P1-13-EVIDENCE-HTTP-01 修复复验（2026-08-24 14:35 +08:00）

状态：**PASS（证据写回修复与独立 Python Executor 进程复验；P1-13 总体仍 PARTIAL）**。

本轮修复不把旧 Java `HttpServer` fixture 当作真实 Executor 证明。`AdapterExecutionService` 现在要求显式、已持久化的 DelegationLease；执行前记录真实 Route fact，ActionRequest 后记录 Action fact 和 PolicyDecision，ALLOW_ONCE 后记录 Result fact，再把六类引用写入 Evidence。v16 是追加 migration，未修改 v1-v15；`EvidenceRecord.resultId` 为显式 Result 引用，未知 route/delegation/action/result 不能写成已验证证据。

| 断言 | 证据 | 结果 |
|---|---|---|
| Evidence 写回不是展示文本 | `AdapterExecutionEvidenceRepository` 的 `execution_route_facts`、`execution_action_facts`、`execution_result_facts` 与 `evidence_records.result_id` | PASS |
| 身份/委派/Policy/Approval/Action/Result 可反查 | `LocalAlphaHeterogeneousE2ETest.adapterExecutionWritesRealLineageReferencesThatCanBeQueriedBack` 逐项断言 RouteDecision、DelegationLease、PolicyDecision、Approval、ActionRequest、Result fact 与 Evidence 一致 | PASS |
| 独立真实 HTTP/Python Executor | `scripts/python-http-executor.py` 由 JUnit `ProcessBuilder` 启动为独立进程；真实 HTTP health/start/events/result；结果只在 terminal result 请求时写入临时目录 | PASS（LOCAL_ALPHA） |
| ALLOW_ONCE 只请求一次结果 | Python 进程 `result-calls-{runId}.txt=1`，结果文件存在；Evidence 关联真实 resultId | PASS |
| 公网/用户数据隔离 | Python 进程只绑定 `127.0.0.1`，root 为 JUnit 临时目录；测试未访问公网 | PASS |
| 真实第三方 Provider/Checkpoint/Resume/自动替换 | 本轮未宣称 | NOT_PROVEN |

可复制命令（Java 21）：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=LocalAlphaHeterogeneousE2ETest#adapterExecutionWritesRealLineageReferencesThatCanBeQueriedBack' test
# Tests run: 1, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS; 2026-08-24T14:21:04+08:00
mvn '-Dtest=LocalAlphaHeterogeneousE2ETest#independentPythonExecutorProcessCompletesTheHeterogeneousActionPath' test
# Tests run: 1, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS; 2026-08-24T14:26:15+08:00
mvn '-Dtest=ActionGateTest,ToolPermissionChannelTest,AgentAdapterContractTest,AssignmentLeaseTest,ApprovalServiceTest,ApprovalCenterServiceTest,ArtifactEvidenceApplicationServiceTest,LocalAlphaHeterogeneousE2ETest' test
# Tests run: 42, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS; 2026-08-24T14:35:20+08:00
mvn '-Dtest=LocalAlphaHeterogeneousE2ETest#adapterExecutionWritesRealLineageReferencesThatCanBeQueriedBack,LocalAlphaHeterogeneousE2ETest#independentPythonExecutorProcessCompletesTheHeterogeneousActionPath' test
# Tests run: 2, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS; 2026-08-24T14:52:32+08:00
# 新增反查：从 execution_route_facts / execution_result_facts 读回真实 agentProfile/agentInstance/executor 及全部关联 ID
```

真实产品实现是 AdapterExecutionService、SQLite v16 migration、facts repository、ApprovalService 和 ArtifactEvidenceApplicationService；Python Executor 是独立的本地 Alpha reference process，不是生产 Provider。旧 Java loopback stub 仍仅作为确定性协议测试替身，不能替代上述进程证据。
