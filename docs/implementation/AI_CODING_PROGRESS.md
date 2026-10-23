# AI_CODING_PROGRESS

本账本只记录已经发生的工作，不记录预计完成时间，也不把未运行的测试写成通过。

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-07 | PASS（本工单治理契约与本地验收；外部 Provider 不宣称通过） | 2026-08-28 | neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/memory/*；MemoryGovernanceService、MemoryMetadataRepository、MemoryGovernanceMigrations；ControlPlaneMemoryRoutes、AuthManager、LocalSessionManager、ControlPlaneGatewayComposition、ControlPlaneRouteModule；neuron-workflow-ui/src/store/memoryStore.ts、MemoryViewer.tsx、memoryStore.test.ts；P3-07_MEMORY_GOVERNANCE.md | Java 21 `mvn -DskipTests compile` 于 17:41:00 编译 1073 源文件成功；Memory/SQLite/认证/路由回归 30 项于 18:04:01 全部通过；其中 ControlPlaneMemoryRoutesTest 启动临时 local server 验证 canonical HTTP 写读、Provider/index 状态、伪造 owner 和跨组织拒绝，ControlPlaneMemoryRoutesArchitectureTest 验证窄 CORS 和 DTO 边界；前端 check/lint/test/build 于 17:59:41 开始并全部退出 0，Vitest 19 files/44 tests；canonical Memory store 测试 1 file/1 test；未访问公网或真实 Provider | 默认 content/index Provider 为 reference-only/unavailable，真实向量索引和正文读取 `NOT_PROVEN`；旧 VersionedMemoryStore/SqliteMemoryProvider/MemoryManager/旧 API 尚未全量迁移；默认 Policy deny-all；HTTP 角色/Run/grant claims 尚未接入，浏览器声明头被安全忽略 |
| P2-HARDENING-01 | PARTIAL | 2026-08-25 | Usage/Run migrations and repositories; AdapterExecutionService、AgentAdapter、HttpAgentAdapter、BuiltinQueryAgentAdapter、OpenAiAdapter；RunApplicationService、MissionApplicationService、PolicyVersionApplicationService、ExecutorRouter、ControlPlaneGatewayComposition、AppGateway、ToolExecutionPipeline、SystemPromptBuilder；P2_08ThreeAgentHeterogeneousE2ETest、LocalAlphaHeterogeneousE2ETest、MissionApplicationServiceTest、OpenAiAdapterUsageTest、UsageFactRepositoryTest；相关架构测试与两份阶段证据文档 | 合并目标命令于 2026-08-25 08:58:13 运行 30 项，0 failure/error/skipped，BUILD SUCCESS；canonical 收紧后的回归命令于 09:04:28 运行 23 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 09:07:00 使用 Java 21 BUILD SUCCESS；`npm run ci:frontend` 于 09:04:56 开始、09:06:08 前完成，check/lint/build 退出 0，Vitest 17 files/40 tests 退出 0；独立 Python HTTP Executor、20/20 完整 Run 终态、usage/budget 持久事实、OpenAI loopback usage 解析均有本次测试证据；`git diff --check` 于 09:06:08 无输出 | 默认 local/test/team composition 不再装配旧危险集成；无参 AppGateway 固定为 local；挂载 canonical PolicyVersion 的 Mission/Router 拒绝无绑定的 P1 fallback；SystemPromptBuilder 不再经 bash -c。全产品仍有 220 个历史精确旁路，P1 legacy Mission/Approval/AgentMailbox 仅限显式 experimental adapter，canonical policy 决策尚未替换所有旧 ResourceSpace PolicySet 决策；生产 Provider 计费/真实外部 HTTP、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |
| P0-04 | PASS | 2026-08-21 | docs/architecture/SIDE_EFFECT_PATHS.md；neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java；本账本 | mvn "-Dtest=SideEffectArchitectureTest" test 于 17:14:36 运行 3 项，0 failure/error/skipped，BUILD SUCCESS；inventory 为 220 个精确类/方法、345 次直接点；临时 ProcessBuilder fixture 于 17:13:34 使同一测试按预期 FAIL，删除 fixture 后恢复 PASS；git diff --check 无输出 | 220 个既有路径仍在 allowlist，未迁移、未改变工具行为；P0-05 只可删除已真实迁移的 QueryEngine entry；其余按 P0-11-A/B/C/D 和 P0-08 分批治理 |
| P0-05 | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedToolExecutor.java；neuron-java/src/main/java/com/ouisani/aios/core/tool/QueryEngine.java；GovernedToolExecutorTest.java；QueryEngineGovernedToolSetTest.java；QueryEngineOnActingBoundaryTest.java；docs/architecture/SIDE_EFFECT_PATHS.md；本账本 | `mvn "-Dtest=ActionGateTest,GovernedToolExecutorTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest" test` 于 19:15:41 运行 32 项，0 failure/error/skipped，BUILD SUCCESS；`mvn "-Dtest=SideEffectArchitectureTest" test` 于 19:15:58 运行 3 项，0 failure/error/skipped，BUILD SUCCESS；git diff --check 无输出；QueryEngine 旁路 rg 无命中 | 仅有进程内幂等账本，持久账本留 P3-02；旧兼容构造器仍可在构造期显式快照全局 Registry；ToolExecutionPipeline、文件/Shell/MCP/HTTP 等其余旁路未迁移；ENV-01/P0-03 仍阻塞前端与发行范围 |
| P0-06-A | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/common/StableId.java；SchemaVersion.java；ControlPlaneCommonTest.java | 核心基线 `mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test` 于 21:54:48 运行 19 项通过；`mvn -DskipTests compile` 于 21:56:12 BUILD SUCCESS；`mvn "-Dtest=ControlPlaneCommonTest" test` 于 21:56:42 运行 3 项，0 failure/error/skipped，BUILD SUCCESS | 仅冻结通用 ID/schema version；不接 DB、HTTP、旧 Manager；领域状态机由 B/C 具体模型定义 |
| P0-06-B | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/executor/ExecutorRegistration.java；ExecutorStatus.java；GovernanceLevel.java；CapabilityDescriptor.java；CapabilityRequirement.java；ExecutorCapabilityDomainTest.java | `mvn -DskipTests compile` 于 21:58:48 BUILD SUCCESS；`mvn "-Dtest=ExecutorCapabilityDomainTest" test` 于 21:59:18 运行 3 项，0 failure/error/skipped，BUILD SUCCESS | 兼容判断只基于稳定 ID、schema、操作集合和治理等级；无网络、模型、Provider 或持久化；注册快照不等于 Registry 服务 |
| P0-06-C | PASS | 2026-08-21 | organization/Organization.java；OrganizationStatus.java；RoleDefinition.java；AgentProfile.java；ExecutorAssignment.java；resource/ResourceSpaceRef.java；PolicySetRef.java；AgentInstanceRef.java；AssignmentLease.java；module-info.java；OrganizationProfileDomainTest.java；ResourceLeaseDomainTest.java；ControlPlaneDomainArchitectureTest.java | C1 `mvn -DskipTests compile` 于 22:01:12 BUILD SUCCESS，目标测试于 22:02:24 运行 3 项通过；C2 `mvn -DskipTests compile` 于 22:04:43 BUILD SUCCESS，目标/架构测试于 22:05:16 运行 4 项通过；汇总 `mvn "-Dtest=ControlPlaneCommonTest,ExecutorCapabilityDomainTest,OrganizationProfileDomainTest,ResourceLeaseDomainTest,ControlPlaneDomainArchitectureTest" test` 于 22:05:55 运行 13 项，0 failure/error/skipped，BUILD SUCCESS；禁用依赖 rg 无命中；git diff --check 无输出 | 当前只提供不可变 Domain 引用、替换关系和 Lease 语义；未接 Repository、API、Event 或旧生命周期 |
| P0-06 | PASS | 2026-08-21 | P0-06-A/B/C 全部文件；本账本 | A、B、C1、C2 均分别通过编译和目标测试；最终汇总 13 项通过，架构扫描无 network/Javalin/Gson/Jackson/SQLite/QueryEngine/Provider import；4 个 Domain 包已导出 | Domain 仅冻结最小纯 Java 合同，不表示已有旧 Manager 已迁移 |
| P0-07 | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/controlplane/event/ControlPlaneEvent.java；EventEnvelope.java；EventPayload.java；DomainEventPublisher.java；controlplane/integration/LegacyEventBusAdapter.java；module-info.java；3 个新增测试；本账本 | `mvn "-Dtest=ControlPlaneEventTest,LegacyEventBusAdapterTest,ControlPlaneEventArchitectureTest,EventBusUpstreamMetaTest" test` 于 22:31:12 运行 17 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 22:29:05 BUILD SUCCESS；事件包禁用依赖 rg 无命中；git diff --check 无输出 | 仅提供进程内 eventId 去重和同 Run sequence 单调性；持久化事件账本、全量旧发布方迁移和跨进程消费幂等留后续工单；旧 EventBus 的既有异步 delivery 语义未改变 |
| P0-08 | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/SqliteDatabaseConfig.java；SqliteConnectionFactory.java；SqliteTransaction.java；SqliteMigration.java；SqliteBaselineMigrations.java；SqliteMigrationRunner.java；SqliteMemoryProvider.java；module-info.java；SqliteMigrationRunnerTest.java；SqliteRepositoryTestBase.java | `mvn "-Dtest=SqliteMigrationRunnerTest,SqliteMemoryProviderTest" test` 于 22:48:07 运行 8 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 22:48:47 BUILD SUCCESS；git diff --check 无输出；仓库文件扫描无 `.db/.sqlite/.sqlite3/-wal/-shm` 产物；新基座无 Java Serialization 命中 | 迁移 runner 未自动接入启动入口，避免无授权触碰既有 memory SQLite/JSON 数据；持久化领域 Repository、旧数据导入、Mission/Continuation 双写和跨进程 outbox 发布留后续 P1/P3 工单；现有 memory provider 已委托统一连接工厂但仍保留自己的旧 memory schema |
| P0-FE-TEST-01 | PASS | 2026-08-21 | neuron-workflow-ui/package.json；package-lock.json；vitest.config.ts；src/test/setup.ts；src/test/mocks/styleMock.ts；src/test/mocks/assetMock.ts；src/test/ThemeToggle.test.tsx；src/test/utils.test.ts；本账本 | 官方 Node MSI 安装并校验 SHA-256 后，`where.exe node`=`E:\\node.exe`、`node --version`=`v24.19.0`、`npm --version`=`11.6.2`；lockfile 依赖 engine 满足；`npm run check` 退出 0；`npm run lint` 退出 0；`npm run test:run` 运行 2 个文件/2 个测试，0 failure，退出 0；`npm run build` 退出 0；`git diff --check` 无输出；无本项目 Vite/Rollup 进程，diff 不含 node_modules/dist | 测试底座只证明本地纯组件/纯函数，不覆盖真实后端、LLM 或公网；ENV-01 的直接 Jar Java 仍为 Java 17，前端本身已解除 Node 阻塞；未修改 App.tsx、store、API Client 或生产组件 |
| P0-09 | BLOCKED_BY_ENV_GATE（代码/离线验收通过） | 2026-08-22 | neuron-workflow-ui/src/lib/api.ts；src/lib/realtime.ts；App.tsx；所有网络 store/component 迁移文件；src/test/api.test.ts；src/test/realtime.test.ts；docs/implementation/P0-09_MIGRATION_INVENTORY.md | 复核于 08:55:46 开始：`npm run check`、`npm run lint`、`npm run test:run`（4 files/7 tests）、`npm run build` 均退出 0；mock 验证 401、traceId、timeout、Cookie bootstrap、URL token 拒绝、首帧鉴权、cursor 恢复、eventId 去重、ID scope、指数重连、认证失败停止重连和 dispose；迁移样板与全 src 负面 rg 无固定密钥/query token；`git diff --check` 无输出 | P0-03 严格依赖仍受 ENV-01 的直接 Java PATH 阻塞；真实浏览器后端联调、LLM/SSH/Slurm/容器/公网未运行 |
| P0-10 | BLOCKED_BY_ENV_GATE（CI/前端验收通过） | 2026-08-22 | neuron-workflow-ui/.nvmrc；package.json/package-lock.json；scripts/check-toolchain.mjs；scripts/fake-backend.mjs；src/test/api.test.ts；src/test/PermissionModeToggle.test.tsx；.github/workflows/ci.yml；.java-version；docs/ci.md；docs/browser-test.env.example；本账本 | `npm run check`、`npm run lint`、`npm run test:run`（5 files/9 tests）、`npm run build` 均退出 0；`mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test` 运行 19 项，0 failure/error/skipped，BUILD SUCCESS；CI YAML PyYAML 解析通过；Fake backend health/session/wiki 分别 200/201/200；Secret、engine bypass、产物和进程扫描通过；`git diff --check` 无输出 | P0-09 严格依赖仍为 ENV-01 Java PATH 阻塞；完整 Playwright E2E 留 Local Alpha；Maven/前端门禁未启动真实 LLM、后端、模型、SSH、Slurm、容器或公网 |
| P0-00 | PASS | 2026-08-21 | 无 | 完成只读状态、diff、版本、静态路径、状态源和测试分类审计 | 固定密钥、URL token、权限 fail-open、全局 Registry fallback、直接副作用路径仍存在 |
| ENV-01 | PASS（新进程验证） | 2026-08-22 | 无 | 新 PowerShell 进程按 User PATH + Machine PATH 重建后：`where.exe java` 首项 `D:\JDKS\bin\java.exe`；`java -version` 21.0.9；`mvn -version` JVM 21.0.9/runtime `D:\JDKS`；Node v24.19.0、npm 11.6.2；package/package-lock engines 满足；npm 可读取 lockfile；无 Vite/Rollup/Node 进程锁；未使用 bypass 或降级 | 已启动的旧桌面终端可能仍缓存旧 PATH，重新打开终端后才能直接复制命令；本次只证明工具链门，未证明全栈启动或发行套件 |
| P0-01 | PASS | 2026-08-21 | docs/implementation/CURRENT_BASELINE.md、docs/implementation/AI_CODING_PROGRESS.md | Maven 核心测试 14 项通过：ActionGate 4、MissionManager 3、ToolPermissionChannel 7；0 failure/error/skipped；BUILD SUCCESS；报告时间戳为 2026-08-21 15:33:06–15:33:07 | 核心测试通过不代表安全出口通过；ToolPermissionChannel 测试仍固化 fail-open 行为；全量测试和外部依赖套件未运行；直接 Java/Node 门仍失败 |
| P0-CFG-01 | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/config/NeuronConfig.java、RuntimeProfile.java、StartupValidator.java；AiosPaths.java、AuthManager.java、SyscallServer.java、AiosShell.java、InitDaemon.java、SqliteMemoryProvider.java；NeuronConfigTest.java；本账本 | `mvn -DskipTests compile` 于 16:03:12 BUILD SUCCESS；目标测试于 16:04:36 运行 28 项，0 failure/error/skipped，BUILD SUCCESS | ENV-01 仍失败，故前端/全栈/直接 Jar 发行阻塞；固定密钥、URL token、fail-open 和完整副作用边界仍属后续工单；旧源码根数据未移动，仅兼容告警 |
| P0-02 | PASS | 2026-08-21 | neuron-java/src/main/java/com/ouisani/aios/core/permission/ToolPermissionChannel.java、core/action/ActionGate.java、core/network/PermissionApprovalRoutes.java；ToolPermissionChannelTest.java、ActionGateTest.java | `mvn "-Dtest=ToolPermissionChannelTest,ActionGateTest" test` 于 16:18:52 运行 16 项，0 failure/error/skipped，BUILD SUCCESS；验收 rg 无 fail-open 命中；git diff --check 无输出；R-01 于 16:25:50 完成只读 diff 审查，无阻断/重要问题 | 仅完成审批通道 fail-closed；全量套件、真实外部依赖未运行；旧 WS 客户端缺少 actionDigest 时会安全拒绝；PermissionMode 的既有全局 BYPASS 能力未扩大但仍需后续审计 |
| P0-03 | BLOCKED_BY_ENV_GATE（代码/离线验收通过） | 2026-08-22 | P0-03-A/B/C/D READY cards；AuthManager、LocalSessionManager、AuthSessionRoutes、CorsSupport、AppGateway/SyscallServer/WS routes；前端 api/realtime、App、stores、components；认证/架构测试 | `mvn -DskipTests compile`（Java 21）BUILD SUCCESS；`mvn "-Dtest=AuthManagerTest,LocalSessionManagerTest,P003AuthBoundaryArchitectureTest" test` 运行 6 项，0 failure/error/skipped，BUILD SUCCESS；`npm run check/lint/test:run/build` 全部退出 0，Vitest 4 files/7 tests；前端 `AIOS-SUPER-SECRET-KEY|[?&]token=`、后端 `queryParam("token")|extractFromQuery`、通配 CORS 均无命中；`git diff --check` 无输出 | 代码路径和离线验收完成；ENV-01 直接 `java` 仍为 17，故直接 Jar/全栈/发行门不能标为 PASS；真实后端浏览器联调、LLM/SSH/Slurm/容器/公网未运行 |

## R-01 审查记录（P0-03）

- 审查结论：代码阻断问题无；直接 Jar/全栈发行仍受 ENV-01 Java PATH 阻塞。
- 复核范围：AuthManager、LocalSessionManager、AuthSessionRoutes、SyscallServer、
  AppGateway、所有网络 route 的认证/CORS diff；前端 api/realtime、App、store 和
  component 网络 diff；A/B/C/D 原子卡和本次测试输出。
- 复核证据：最终 Maven Java 21 compile 与认证/架构测试 6 项于 2026-08-22
  08:38:50 完成并通过；前端 check/lint/test/build 已通过；三组负面 rg 与
  `git diff --check` 无输出；未读取旧报告冒充结果，未启动真实 LLM、SSH、Slurm、容器或公网。
- 一般风险：`systemStore` 保留旧事件解析器，使用无 query 的 Cookie WS 并将断线重连限制为
  8 次；P0-03 不迁移旧事件 payload 语义。direct `java` 首项仍是 JDK 17，不能发布 Jar。

## P0-01 执行记录

### 目标

建立真实、可复现且不伪造绿色状态的工程基线，不修改产品行为。

### 已完成动作

- 阅读完整的 neuron-java/pom.xml 当前 diff。
- 保留既有 SQLite JDBC、GraalVM、JUnit/Surefire 和 shade 配置。
- 记录 Maven、Java、Node、npm 真实版本及 PATH 解析顺序。
- 记录 package.json 和 package-lock.json 的 engines，以及实际 EBADENGINE 依赖。
- 执行指定的三个核心测试类。
- 区分 Unit/Core Integration 与真实 LLM、SSH、Slurm、容器、Benchmark、论文评估。
- 只新增两份实现基线文档；未修改产品源码、测试源码或 pom.xml。

### 本次核心测试证据

~~~text
Command:
mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test

Finished at: 2026-08-21T15:33:07+08:00
Tests run: 14
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS
~~~

PowerShell 的逗号参数需要引用；未引用形式只会在 shell 解析阶段失败，不计入测试结果。

### 账本解释边界

本条 P0-01 PASS 只表示工程基线已经被真实、可重复地记录。它不表示以下事项已经通过：

- Stage 0 安全出口。
- 全部核心套件绿色。
- 直接 Jar 启动环境。
- 前端依赖环境或前端测试。
- 真实 LLM、SSH、Slurm、容器、Benchmark、论文评估。
- 权限 fail-closed、固定密钥清理、URL token 清理、唯一副作用执行边界。

## P0-CFG-01 执行记录

### 已完成动作

- 新增不可变的 `NeuronConfig`、`RuntimeProfile` 和 `StartupValidator`；配置解析优先级为命令行、环境变量、配置文件、安全默认值，并记录来源。
- 统一校验 Java 版本、端口、数据根、数据库路径、鉴权模式、绑定地址、会话 TTL 和实验模块；team 缺身份/Secret、local 非 loopback、远程无鉴权和不可写路径均 fail-fast。
- 将默认运行数据根切换为用户数据目录 `~/.aios`，保留旧源码根目录兼容读取并输出告警，不移动或删除旧数据。
- 通过 `AiosPaths`、`AuthManager` 兼容 facade 接入配置；`SyscallServer`、`AiosShell`、`InitDaemon` 在启动前加载、校验并输出脱敏诊断；默认不装配 research MCP。
- 保留既有 pom.xml、module-info.java 和 SyscallServer 中的用户改动；未运行真实 LLM、网络、SSH、Slurm、容器、Benchmark 或论文评估测试。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-java
mvn -DskipTests compile
Finished at: 2026-08-21T16:03:12+08:00
Result: BUILD SUCCESS

mvn "-Dtest=NeuronConfigTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
Finished at: 2026-08-21T16:04:36+08:00
Tests run: 28
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS
~~~

`NeuronConfigTest` 覆盖优先级、非法端口、不可用数据根、远程无鉴权、team 缺 Secret、local 非 loopback、脱敏、Java 版本、实验模块和旧 `AIOS_HOME` 兼容路径；测试产生的旧源码根数据告警不改变数据。

### 账本解释边界

本条 P0-CFG-01 PASS 表示配置域、启动校验、兼容接入和目标测试已真实验证；不表示 ENV-01、全量套件或 P0 阶段安全出口已经通过。

## P0-02 执行记录

### 已完成动作

- 无 `permission.tool.ask` 订阅者时立即返回 `DENY`，不再自动放行。
- 未知、空、缺失审批决策，发布异常、等待异常、超时和线程中断均返回 `DENY`；中断状态会恢复。
- 带 action digest 的审批回填现在要求精确匹配；缺失或不匹配的 digest 不会完成审批 Future。
- 保留原 EventBus channel、WS 路由、request/response payload 和 `ALWAYS_TARGET` 语义；只将缺失 decision 的 WS 回填改为安全拒绝。
- 日志改用 reason code，并避免输出审批描述、target 或其他参数正文。
- 新增 ActionGate 回归断言：无审批消费者时危险测试工具的执行计数为 0。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ToolPermissionChannelTest,ActionGateTest" test
Finished at: 2026-08-21T16:18:52+08:00
Tests run: 16
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS

rg -n "无审批订阅者.*自动放行|return ApprovalResponse.ALLOW_ONCE" src/main/java/com/ouisani/aios/core/permission
No matches (exit code 1)

git diff --check
No output
~~~

本条 P0-02 PASS 表示审批通道和 ActionGate 的 fail-closed 回归已通过；不表示全量套件、真实外部依赖或阶段 0 安全出口已经通过。

## P0-03 Epic Preflight 记录

P0-03 是 Epic，本轮只按第 5.3 节生成并逐项执行 `P0-03-A` 后端短期会话、`P0-03-B` 统一 HTTP Client、`P0-03-C` WS 一次性鉴权与重连、`P0-03-D` 删除固定/Query Token 兼容的只读 Preflight；未实施产品代码。

- `P0-03-A`：因父 Epic 要求 `ENV-01 PASS`，停止实现；后端 Maven JVM 虽为 Java 21，直接 Jar Java 仍为 17。
- `P0-03-B`：Node v22.12.0 不满足 lockfile 中 `eslint-visitor-keys@5.0.1` 的 Node 引擎，未运行 `npm run check/lint/build`；前端 HTTP 调用点超过 8 个生产文件，已拆为 B-1/B-2 白名单。
- `P0-03-C`：已盘点 `AppGateway`、系统告警/系统流/审批 WS 及前端 WS store；后端/前端批次超过 8 个生产文件，已拆为 C-1/C-2。
- `P0-03-D`：已完成固定密钥、URL token 和后端 query token 清单；后端仍有 18 个网络源码文件使用 query token，已拆为 D-1/D-2/D-3。

详细白名单、依赖、停止条件和后续验收命令见 [P0-03_SUBTASK_PLAN.md](E:/ouisani/docs/implementation/P0-03_SUBTASK_PLAN.md)。

## R-01 审查记录（P0-02）

### 审查结论

- 阻断问题：无。
- 重要问题：无。无订阅者、未知/空响应、发布/等待异常、超时和中断路径均拒绝；带 action digest 的回填要求精确匹配；ActionGate 对 null 和未知枚举分支拒绝。
- 一般问题：旧 WS 客户端若不回传 `actionDigest`，对带摘要的请求会被安全拒绝；完整持久化审批服务和既有全局 `PermissionModeRoutes` BYPASS 仍属于后续治理范围，本工单未扩大其能力。

### 审查证据

- 只审查了 P0-02 实际 diff；既有 `ActionGate` 恢复授权注入 overload 保留，未覆盖 `pom.xml`、`module-info.java`、Mission、前端或运行数据。
- P0-02 生产改动为 3 个 Java 文件；无新增依赖、数据库迁移、API/Event channel 名称变化或生命周期并行实现。
- `git diff --check` 通过；P0-02 diff 未发现固定密钥、凭据正文、`token=`、直接 `tool.call`、`ProcessBuilder` 或 `Runtime.exec`。
- `rg -n "无审批订阅者.*自动放行|return ApprovalResponse.ALLOW_ONCE" src/main/java/com/ouisani/aios/core/permission` 无命中。
- 本次未运行全量套件、WS 路由集成、真实 LLM/SSH/Slurm/容器/Benchmark/论文评估；这些不被写成 P0-02 通过证据。

## P0-05 执行记录

### 已完成动作

- 新增可注入的 `GovernedToolExecutor`；公开执行入口只接受 `ActionEnvelope`、固定 `Tool`、`ToolInput`、上下文、权限检查器和受控 middleware decorator。执行顺序为身份/委托绑定、固定 ToolSet、ActionGate/策略、审批、digest 二次校验、middleware 内的固定 tool leaf、执行记录/审计。
- 增加进程内幂等账本；同一派生 action identity 在并发竞争和重复调用下不会产生第二次 tool leaf 副作用；digest 变化返回结构化 `action_digest_changed`。
- QueryEngine 新增固定 ToolSet + 注入 executor 构造器；执行阶段只解析构造期冻结的局部工具集，缺失工具返回 `tool_not_in_fixed_tool_set` 结构化结果并保留兼容文本展示。旧构造器标记 deprecated，只有旧兼容路径可在构造期显式快照全局 Registry。
- 保留 QueryEngine 原有 on_acting middleware 顺序，但 middleware 只能包裹 facade 提供的 leaf，不能绕过 gate；没有迁移 ToolExecutionPipeline、Mission、Shell、MCP、HTTP 或其他 P0-04 旁路。
- P0-04 allowlist 只将已真实迁移的 QueryEngine 直接点移动到 `GovernedToolExecutor#invokeFixedTool`，仍为精确类/方法 entry，没有包级通配或“已全部修复”声明。
- 保留既有 QueryEngine 用户改动；本次没有修改 pom.xml、module-info.java、Prompt、数据库迁移或新增自动工具。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ActionGateTest,GovernedToolExecutorTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest" test
Finished at: 2026-08-21T19:15:41+08:00
Tests run: 32
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS

mvn "-Dtest=SideEffectArchitectureTest" test
Finished at: 2026-08-21T19:15:58+08:00
Tests run: 3
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS

rg -n "ToolRegistry\\.instance\\(\\)\\.get|\\.call\\(" src/main/java/com/ouisani/aios/core/tool/QueryEngine.java
No matches

git diff --check
No output
~~~

新增测试覆盖固定 ToolSet 缺失、合法执行、审批拒绝、digest 变化、重复 action identity，以及既有 QueryEngine acting boundary；审批拒绝测试无订阅者且固定工具 leaf 计数为 0。架构测试继续验证临时直接 ProcessBuilder fixture 会失败、删除后恢复，并不扫描 target/vendor。

## R-01 审查记录（P0-05）

### 审查结论

- 阻断问题：无。
- 重要问题：无。实际 diff 未覆盖或覆盖既有用户改动；新 QueryEngine 生产构造器要求注入 executor；全局 Registry 没有执行阶段 fallback，旧构造器的全局访问被限制在显式 deprecated 兼容快照。
- 一般问题：幂等键目前由 action envelope 的租户/工作流/run/node/attempt/agent 与 tool 名派生，仍是进程内状态，显式持久化 action ledger 留 P3-02；P0-04 其余 219 个精确路径仍是现状 allowlist；缺失局部工具在 QueryEngine 外层仍转换为兼容文本，但内部已保留结构化错误码。

### 审查证据

- 已完整复读 `CLAUDE.md`、产品总纲、AI Coding 手册、P0-05 目标与 R-01 要求，并复核 ActionEnvelope、ActionGate、ActionRecord、QueryEngine、ToolExecutionPipeline、ActionGovernor、目标测试及其当前 diff。
- `GovernedToolExecutor` 的直接 `tool.call` 只有 `invokeFixedTool` 一处；QueryEngine 的 `.call(` 与 `ToolRegistry.instance().get` 均无命中；现存 `ToolRegistry.instance().all()` 仅位于旧构造器的显式构造期快照。
- 目标测试和架构测试均为本次命令实际运行结果，不引用旧 target/surefire 报告；未启动真实 LLM、SSH、Slurm、容器、公网或发行流程。
- `git diff --check` 通过；未新增依赖、数据库迁移、API/Event channel 版本变更或跨 Mission/Run/Agent/Memory 生命周期实现。

### 未覆盖与后续边界

- 未运行全量 Maven 套件或外部依赖套件；P0-04 清单中的其他副作用入口仍需后续 P0-11 分批迁移。
- 持久化幂等账本、跨进程重启语义和完整审计模型不在 P0-05 范围，按 P3-02 处理。

## P0-06 执行记录

P0-06 已按子工单顺序完成，未接数据库、HTTP、旧 Manager 或具体模型实现。

### P0-06-A：ID/状态/common

- 新增 `StableId`：显式、非空、无展示名称空格和控制字符的稳定值对象；不自动从展示名称生成主键。
- 新增 `SchemaVersion`：不可变 major/minor 版本，支持同主版本兼容判断。
- `mvn -DskipTests compile` 于 21:56:12 BUILD SUCCESS；`mvn "-Dtest=ControlPlaneCommonTest" test` 于 21:56:42 运行 3 项，0 failure/error/skipped，BUILD SUCCESS。

### P0-06-B：Executor/Capability

- 新增 `ExecutorRegistration`、`ExecutorStatus`、`GovernanceLevel`、`CapabilityDescriptor`、`CapabilityRequirement`。
- Capability 兼容必须同时满足稳定 ID、schema 主/次版本、操作集合和最低治理等级；注册快照和能力集合不可变。
- `mvn -DskipTests compile` 于 21:58:48 BUILD SUCCESS；`mvn "-Dtest=ExecutorCapabilityDomainTest" test` 于 21:59:18 运行 3 项，0 failure/error/skipped，BUILD SUCCESS。

### P0-06-C：Organization/Resource/Lease 与架构测试

- C1 新增 `Organization`、`OrganizationStatus`、`RoleDefinition`、`AgentProfile`、`ExecutorAssignment`；同一 Profile 可绑定不同兼容 Executor，Profile 不含 executorId。
- C2 新增 `ResourceSpaceRef`、`PolicySetRef`、`AgentInstanceRef`、`AssignmentLease`；AgentInstance 必须带 Run ID，Lease 支持有效期和撤销后的不可变新快照。
- `module-info.java` 仅新增四个 Domain 包的 export，保留当前用户 diff。
- `ControlPlaneDomainArchitectureTest` 检查 Domain 不依赖 network、Javalin、Gson/Jackson、SQLite、QueryEngine 或 Provider。
- C1 compile 于 22:01:12 BUILD SUCCESS，目标测试于 22:02:24 运行 3 项通过；C2 compile 于 22:04:43 BUILD SUCCESS，目标/架构测试于 22:05:16 运行 4 项通过。
- 汇总命令于 22:05:55 运行 13 项，0 failure/error/skipped，BUILD SUCCESS；`git diff --check` 无输出；禁用依赖 `rg` 无命中。

### P0-06 汇总结论

- 状态：PASS。
- 没有修改 Mission/Run 生命周期、数据库、HTTP、EventBus 或前端。
- 未运行全量 Maven、真实 LLM、SSH、Slurm、容器或公网测试；P0-07 事件适配器只覆盖本工单显式旧 channel mapping。

## P0-07 READY 原子工单

P0-07 已按 READY 卡实施并通过验收。精确白名单、ID required/optional 矩阵、序列/幂等规则、旧 EventBus mapping 和验收命令见 [P0-07_READY.md](E:/ouisani/docs/implementation/P0-07_READY.md)。

## P0-07 执行记录

### 已完成动作

- `ControlPlaneEvent` 定义稳定事件类型及 required/optional 关联 ID 矩阵；`EventEnvelope` 统一承载 schemaVersion、eventId、type、sequence、timestamp、traceId、稳定 payload 和关联 ID，并在构造阶段拒绝非法 sequence 或缺少 required ID。
- `EventPayload.Data` 与 `EventPayload.Error` 是不可变稳定 DTO；错误事件只保留 code、message、retryable 和 details，不保存 Throwable、堆栈、内部类名或任意对象图。
- `DomainEventPublisher` 保持 Domain 纯 Java；`LegacyEventBusAdapter` 位于 integration 边界，通过显式旧 channel mapping 同步发布 JSON DTO，不改变旧 EventBus、旧 channel 或现有发布方。
- Adapter 在本进程内按 eventId 幂等，并对同一 runId 强制 sequence 严格递增；重复事件返回 DUPLICATE，冲突、缺 mapping、乱序和发布异常返回结构化 REJECTED。
- 支持同主版本 minor schema 的兼容 round-trip，并拒绝不兼容 major schema；module-info 只导出事件与 integration 公共包，保留现有用户 diff。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-java
mvn -DskipTests compile
Finished at: 2026-08-21T22:29:05+08:00
Result: BUILD SUCCESS

mvn "-Dtest=ControlPlaneEventTest,LegacyEventBusAdapterTest,ControlPlaneEventArchitectureTest,EventBusUpstreamMetaTest" test
Finished at: 2026-08-21T22:31:12+08:00
Tests run: 17
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS

rg -n "com\\.ouisani\\.aios\\.core\\.network\\.EventBus|io\\.javalin|com\\.google\\.gson|com\\.fasterxml\\.jackson|org\\.xerial\\.sqlitejdbc|QueryEngine|drivers|memory\\.providers" src/main/java/com/ouisani/aios/core/controlplane/event
No matches

git diff --check
No output
~~~

新增测试覆盖 round-trip、结构化错误、schema 兼容/major 拒绝、required ID、同 Run sequence、eventId 幂等、旧 channel 映射和 Domain 事件包禁用依赖；未运行真实 LLM、网络、容器或其他外部依赖测试。

## P0-08 执行记录

### 已完成动作

- 新增不可变 `SqliteDatabaseConfig`；生产路径只能从已加载的 `NeuronConfig.databasePath()` 派生，测试通过临时目录路径注入，不读取第二套数据库环境变量。
- 新增 `SqliteConnectionFactory`，每条连接启用 `foreign_keys=ON`、`journal_mode=WAL` 和 5000ms `busy_timeout`，并验证 pragma 生效；连接由调用方 try-with-resources 管理。
- 新增 `SqliteTransaction`，明确关闭连接、`autoCommit=false`、commit 和异常/中断 rollback 边界。
- 新增 `SqliteMigration`、`SqliteMigrationRunner` 和三个有序 baseline migrations：`database_metadata`、`timeline_events`、`transactional_outbox`；runner 在同一事务内创建 `schema_migrations`，按 version 执行并记录 name/checksum，历史不匹配、未知版本或 SQL 失败均抛出 `MigrationException`，不会继续。
- baseline 只创建 `schema_migrations`、必要 `database_metadata`、`timeline_events` 和 `transactional_outbox`；outbox 对 timeline event 使用 foreign key，event/run sequence 与唯一性由 schema 约束保护。
- 现有 `SqliteMemoryProvider` 仅委托新连接工厂；其 `memory_records/memory_state` schema、Mission JSON、Continuation JSON 和现有数据均未迁移、删除、重命名或双写。
- 新增最小 `SqliteRepositoryTestBase`，所有测试数据库均位于 JUnit 临时目录；未在源码目录生成真实数据库。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-java
mvn -DskipTests compile
Finished at: 2026-08-21T22:48:47+08:00
Result: BUILD SUCCESS

mvn "-Dtest=SqliteMigrationRunnerTest,SqliteMemoryProviderTest" test
Finished at: 2026-08-21T22:48:07+08:00
Tests run: 8
Failures: 0
Errors: 0
Skipped: 0
Result: BUILD SUCCESS

git diff --check
No output

rg --files -g '!target/**' -g '!vendor/**' -g '!evaluation/**' | rg -i "(\\.db$|\\.sqlite$|\\.sqlite3$|-wal$|-shm$)"
No matches
~~~

测试覆盖空库升级、重复迁移保持数据、WAL/foreign_keys/busy_timeout、事务 commit/rollback、中间 migration 失败全回滚、version/name/checksum 校验、foreign key/唯一约束及既有 `SqliteMemoryProviderTest` 回归。

## R-01 审查记录（P0-08）

### 审查结论

- 阻断问题：无。
- 重要问题：无。迁移失败由同一事务 rollback 并抛出 `MigrationException`；旧 memory SQLite、Mission JSON 和 Continuation JSON 没有被导入、覆盖或双写。
- 一般问题：migration runner 尚未自动接入启动入口，这是为了避免在未授权确认既有用户数据库前产生 schema 副作用；后续启动 wiring 必须显式调用 runner 并保留 fail-fast。具体领域 Repository、旧数据导入和 outbox dispatcher 不在本工单范围。

### 审查证据

- 新增生产包只依赖 Java SQL/文件/哈希 API，以及已冻结的 `NeuronConfig`；没有 Java Serialization、HTTP、EventBus、Mission/Continuation 或模型依赖。
- `SqliteMemoryProvider` 只把连接生命周期和 pragma 委托给新 `SqliteConnectionFactory`，保留 `memory_records/memory_state` 的现有表和 `SqliteMemoryProviderTest` 行为。
- `SqliteMigrationRunnerTest` 实际验证空库升级、重复迁移数据不变、中间 migration 失败后 `schema_migrations` 与 earlier/middle/last 表全部不存在、name/checksum mismatch 拒绝、foreign key/unique 约束和事务 rollback。
- `git diff --check` 通过；仓库排除 `target/vendor/evaluation` 后没有 `.db`、`.sqlite`、`.sqlite3`、WAL 或 SHM 文件；未运行真实 LLM、网络、容器或旧数据导入。

## P0-FE-TEST-01 执行记录

### 已完成动作

- 将 `E:\\node.exe` 升级为官方 Node.js `v24.19.0`，安装包 SHA-256 已与官方 `SHASUMS256.txt` 核对；当前 PATH 首个 Node 仍为 `E:\\node.exe`，未使用 `--force`、`--ignore-engines`、依赖降级或手工环境变量绕过。
- 按现有 Vite 6.4.3、React 18 和 TypeScript 5.8 组合加入 Vitest 4.1.11、Testing Library React 16.3.2、jest-dom 7.0.1、DOM 10.4.1 和 jsdom 30.0.1；只新增 `test`/`test:run` 脚本和测试依赖。
- 新增独立 Vitest 配置、setup、CSS/asset mock 和 UTC 时区设置；测试配置不加载生产专用 badge 插件，不连接后端、LLM 或公网。
- 新增 `ThemeToggle` 组件 smoke test 和 `cn` 纯函数测试；未修改 `App.tsx`、store、API Client 或生产组件。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-workflow-ui
node --version
v24.19.0

npm --version
11.6.2

npm run check
EXIT_CODE=0

npm run lint
EXIT_CODE=0

npm run test:run
Test Files  2 passed (2)
Tests       2 passed (2)
EXIT_CODE=0

npm run build
vite v6.4.3 building for production...
1883 modules transformed; build completed successfully
EXIT_CODE=0

git diff --check
No output
~~~

构建仅产生被既有忽略规则覆盖的 `dist`；`git status`/diff 未出现 `node_modules` 或 `dist`，验收后没有运行中的本项目 Vite/Rollup 进程。

## P0-09 执行记录

### 已完成动作

- 新增 `src/lib/api.ts`：统一 base URL、Cookie/Bearer 认证、10 秒超时、调用方 `AbortSignal`、JSON 错误、traceId 和 401/403 的“会话失效”结构化错误；凭据只支持内存会话，不进入 URL 或 localStorage。
- 新增 `src/lib/realtime.ts`：受控 WebSocket、Cookie/首帧 Bearer 鉴权、cursor、eventId 去重、`organizationId`/`executorId`/`runId` scope 分发、心跳、指数退避、认证失败停止重连和显式 `dispose`。
- 将 `wikiStore` 的查询/确认样板迁移到 `apiClient`，将 `alertsStore` 的系统告警流迁移到 `RealtimeClient`；保留旧 EventBus 包装格式适配。
- P0-03 后续批次已将 App.tsx 的认证启动、告警/控制 Realtime 和 VFS 请求接入统一层；保留现有导航、视觉和用户改动。`systemStore` 的旧 EventBus 解析原生 WS 仍是迁移清单中的明确遗留项。

### 本次验收证据

~~~text
cd E:\\ouisani\\neuron-workflow-ui
npm run check
EXIT_CODE=0

npm run lint
EXIT_CODE=0

npm run test:run
Test Files  4 passed (4)
Tests       7 passed (7)
EXIT_CODE=0

npm run build
1833 modules transformed
EXIT_CODE=0

git diff --check
No output
~~~

迁移样板扫描：

~~~text
rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=|new WebSocket|fetch\\(|axios" src/store/wikiStore.ts src/store/alertsStore.ts src/components/WikiViewer.tsx
No matches
~~~

全量 `rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=" src` 也无命中；已迁移的 Wiki/alerts 样板没有直接网络入口。`src/lib/api.ts`、`src/lib/realtime.ts` 是统一层的受控底层入口，`src/store/systemStore.ts` 的原生 WS 仍按迁移清单保留。

本次代码/离线验收通过，但 P0-03 仍记录为 `BLOCKED_BY_ENV_GATE`：系统 PATH 首个直接 `java` 仍为 Java 17，不能把依赖未满足的 P0-09 记为严格 PASS。Node v24.19.0、npm 11.6.2 满足 lockfile 要求；未使用 `--force`、`--ignore-engines` 或依赖降级。

## P0-11-A 执行记录

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P0-11-A | IN_PROGRESS | 2026-08-22 | `core/action/GovernedFileBackend.java`；`core/action/GovernedToolExecutor.java`；`core/sandbox/BackendBase.java`；`core/sandbox/LocalBackend.java`；`core/VfsManager.java`；`core/tool/ToolContext.java`；`core/tool/FileWriteTool.java`；`core/tool/FileEditTool.java`；`operator/tools/HashlineEditTool.java`；`GovernedFileBackendTest.java`；`GovernedVfsWriteBoundaryTest.java`；`SideEffectArchitectureTest.java`；`docs/architecture/SIDE_EFFECT_PATHS.md` | 第一批 `mvn "-Dtest=GovernedFileBackendTest,GovernedToolExecutorTest,SideEffectArchitectureTest" test` 于 2026-08-22 12:52:35 运行 12 项，0 failure/error/skipped；VFS 批次 `mvn "-Dtest=GovernedFileBackendTest,GovernedVfsWriteBoundaryTest,GovernedToolExecutorTest,SideEffectArchitectureTest" test` 于 2026-08-22 12:57:57 运行 14 项，0 failure/error/skipped，BUILD SUCCESS；新增显式 action/target/digest VFS 写入边界，legacy writeText 仅保留兼容入口并发出弃用告警 | 只完成文件工具/VFS 后端边界这一批；工作流、Mission、Skill、audit/trace、Mailbox、Snapshot、App 安装等剩余文件状态源仍在 P0-11-A 清单中，不能把 P0-11-A 或 P0-11 Epic 标为 PASS；P0-11-B/C/D、P0-13、P0-14 未完成 |
| P0-11-B | IN_PROGRESS | 2026-08-22 | `core/action/GovernedFileBackend.java`；`core/sandbox/LocalBackend.java`；`core/tool/BashTool.java`；`core/tool/GlobTool.java`；`core/tool/GrepTool.java`；`GovernedShellBoundaryTest.java` | `mvn "-Dtest=GovernedShellBoundaryTest,GovernedFileBackendTest,GovernedVfsWriteBoundaryTest,GovernedToolExecutorTest,SideEffectArchitectureTest" test` 于 2026-08-22 13:06:46 运行 16 项，0 failure/error/skipped，BUILD SUCCESS；Bash/grep/glob 的直接工具调用无 governed backend 时拒绝；批准后使用绑定 backend，重复 actionId 仅执行一次 | 仅完成 Bash/grep/glob 的受治理上下文批次；Compiler、LSP、RPA、Docker、MCP stdio、远程调度和 SDK/Syscall 旁路尚未治理或移出默认 profile；P0-11-A/C/D、P0-13、P0-14 未完成 |

## 2026-08-22 阻塞项收口复核

以下是本轮在旧执行记录之后的最新状态；旧记录保留为历史证据，不覆盖用户已有修改，也不把全局 P0-04 inventory 改写成已全部治理。

| taskId | 最新状态 | 日期 | 修改/证据文件 | 本次真实证据 | 未解决风险与边界 |
|---|---|---|---|---|---|
| ENV-01 | PASS（新 PowerShell 进程） | 2026-08-22 | 无环境变量写入；`docs/implementation/CURRENT_BASELINE.md`；本账本 | 2026-08-22 13:39:44 新子进程：`where.exe java` 首项 `D:\JDKS\bin\java.exe`；`java --version`/`mvn -version` 均为 Java 21.0.9；Node v24.19.0；npm 11.6.2；package/package-lock root engines 和 `@asamuzakjp/css-color` 要求满足；lockfileVersion 3 可读；无本项目 Vite/Rollup/Node 进程；未使用 force/ignore-engines/降级 | 已打开的旧桌面终端可能缓存旧 PATH；本记录只证明工具链门，不等于真实外部 Provider 通过 |
| P0-12 | PASS | 2026-08-22 | `core/controlplane/adapter/AgentAdapter.java`；Fake fixture；`AgentAdapterContractTest`；`AssignmentLeaseTest`；架构测试 | 2026-08-22 13:46:14：阻塞项组合命令中 AgentAdapter 架构/合同/Lease 共 10 项通过，0 failure/error/skipped，BUILD SUCCESS；无 HTTP、QueryEngine、Registry、数据库或后台线程 | 只有 Preview port/Fake fixture；生产 QueryEngine adapter 留 P1-03；不可把 fixture 标作已接入 |
| P0-11-A | PASS（默认产品组合门） | 2026-08-22 | `GovernedFileBackend.java`；`GovernedVfsWriteBoundaryTest`；`DefaultProductProfile.java`；`AppGateway.java`；`SyscallServer.java`；`AiosShell.java` | 文件工具/VFS 第一批 14 项测试曾通过；最新默认组合/启动验收 27 项通过；local 不装配 Mission/Run/VFS/Skill/App 写入路由，AiosShell local 不初始化物理 VFS/工作区 | P0-04 中 legacy Mission/Workflow/Skill/audit/trace 等精确状态写入仍是 experimental/研究路径；未宣称全局迁移完成 |
| P0-11-B | PASS（默认产品组合门） | 2026-08-22 | `GovernedFileBackend.java`；`LocalBackend.java`；`BashTool.java`；`GovernedShellBoundaryTest`；`AiosShell.java` | Bash/grep/glob 受治理边界 16 项曾通过；local Tool manifest 不装配 bash/file mutation；local 原生 Syscall 拒绝，`/syscall/spawn`/`/syscall/exec` 未注册；最新默认架构/启动验收通过 | Compiler/LSP/RPA/Docker/MCP stdio、remote 和 SDK 旧 direct dispatch 仍只在 experimental/旧 facade；真实叶子仍 `NOT PROVEN` |
| P0-11-C | PASS（默认产品组合门） | 2026-08-22 | `DefaultProductProfile.java`；`SyscallServer.java`；`AppGateway.java`；`AiosShell.java`；`CleanLocalStartupTest.java`；`P0-14_GOVERNANCE_MATRIX.md` | local 下 MCP、Remote、Browser、App、Snapshot、Mission/Run/VFS 代表路由均返回 404；默认集成 gate 测试通过；无真实 MCP/SSH/Chrome/公网调用 | 实验/研究接入仍为 `OBSERVED`/`NOT PROVEN`，没有被标签冒充 GOVERNED/RECOVERABLE |
| P0-11-D | PASS | 2026-08-22 | `DefaultProfileSideEffectArchitectureTest.java`；`SideEffectArchitectureTest.java`；`SIDE_EFFECT_PATHS.md` | 2026-08-22 13:46:14：阻塞项组合命令运行 51 项全部通过；输出 `P0-11-D default-profile side-effect bypass count: 0`；临时 `ProcessBuilder` fixture 仍使精确 allowlist 比较失败；源码扫描不触碰 target/vendor | 全局精确 inventory 仍非零，这是可见的迁移清单；只证明默认组合零旁路与防新增，不宣称 legacy 已治理 |
| P0-11 | PASS（默认产品组合门） | 2026-08-22 | P0-11-A/B/C/D 上述文件；`P0-14_GOVERNANCE_MATRIX.md` | 默认 Profile 旁路数 0；危险执行负面测试执行数为 0；实验/研究残余路径逐项列出且 `NOT PROVEN` | 进入后续工单前不得把 experimental 路径升级为 GOVERNED；P0-04 allowlist 只有真实迁移项才能删除 |
| P0-13 | PASS（隔离合同验收） | 2026-08-22 | `RunIsolationLedger.java`；`RunIsolationLedgerTest.java`；P0-08 SQLite runner | 2026-08-22 13:46:14 组合命令中 `RunIsolationLedgerTest` 4 项通过：两个并发 Run 使用相同节点名仍分别执行；审批/资源/取消隔离；交错事件 sequence 单调、跨 Run 重复 eventId 拒绝、重启后摘要/取消/global eventId 仍有效；源码门禁确认无 implicit current-run/ThreadLocal | 本阶段只持久化控制平面 timeline 摘要；旧 Mission/Workflow legacy manager 尚未全量改造成该 service，未宣称持久化所有业务状态或自动 resume |
| P0-14 | PASS（Windows/JVM 临时 clean-start） | 2026-08-22 | `CleanLocalStartupTest.java`；`P0-14_GOVERNANCE_MATRIX.md`；`DefaultProfileSideEffectArchitectureTest.java`；`NeuronConfigTest.java` | 2026-08-22 13:46:14 组合命令总计 51 项，0 failure/error/skipped，BUILD SUCCESS；临时 data root 自动 migration 到 v3、health 200、安全停止、源码 fixture 无运行数据；source `.env` 隐式依赖测试通过 | 未运行真实 LLM/SSH/Slurm/MCP/Chrome/容器/公网；治理矩阵将这些全部保留为 `NOT PROVEN`；跨平台未运行不报告通过 |

### P0-11/P0-13/P0-14 可复制命令

```powershell
$env:PATH = "D:\JDKS\bin;" + [Environment]::GetEnvironmentVariable("PATH", "User")
cd E:\ouisani\neuron-java
mvn "-Dtest=CleanLocalStartupTest,DefaultProductProfileTest,DefaultProfileSideEffectArchitectureTest,RunIsolationLedgerTest,NeuronConfigTest,SideEffectArchitectureTest" test
```

该命令只引用本次 Maven 实时输出；未读取旧 `target/surefire-reports` 作为本次结果。

## P1-02 ExecutorRegistry 与健康状态（2026-08-22）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-02 | PASS | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRegistry.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ExecutorRegistryMigrations.java`; `core/controlplane/domain/executor/ExecutorStatus.java`; `core/controlplane/event/ControlPlaneEvent.java`; `ExecutorRegistryTest.java`; `ExecutorRegistryArchitectureTest.java` | `mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest" test` 于 16:08:26 运行 7 项，0 failure/error/skipped，BUILD SUCCESS；前置合同/事件/SQLite 组合于 16:07:51 运行 41 项，0 failure/error/skipped；`mvn -DskipTests compile` 于 16:05:04 通过 | 事件在 SQLite 提交后经注入 publisher 同步发布；跨进程发布恢复与高频 Telemetry 管道留后续 outbox/telemetry 工单；本服务不启动 Agent、不执行 Tool、不依赖 UI，离线/隔离/禁用状态只允许查询，不允许新 Assignment |

P1-02 的 migration 是独立 v4，使用 P0-08 runner 的 baseline+追加列表；P0-08 v1–v3 定义未修改。`ExecutorStatus.REGISTERED/ISOLATED` 保留为 deprecated 源码兼容别名，持久化和事件只使用 `REGISTERING/QUARANTINED` canonical 值。测试中的 `RecordingPublisher` 仅验证 DomainEventPublisher 调用，不替代生产事件端口。

### P1-02 最新复核（2026-08-22）

~~~text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,SqliteMigrationRunnerTest" test
# Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:24:20+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T17:24:24+08:00

git diff --check
# No output
~~~

## P1-07 ResourceSpace 与最小 Policy Binding 最新证据（2026-08-22 19:34:58）

| taskId | 状态 | 日期 | 本轮实际修改/边界 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-07 | PASS（LOCAL_ALPHA；远程资源/真实凭据 NOT_PROVEN） | 2026-08-22 | `core/controlplane/domain/resource/{ResourceSpace,SecretRef,PolicySet,PolicySetRef,PolicyBinding,PolicyLease}`；`ResourceSpaceApplicationService`/`ResourceSpaceRepository`；`FileResourceConnector`；独立 v6 `ResourcePolicyMigrations`；`ResourceSpaceApplicationServiceTest` 本轮补充两个 ResourceSpace 互斥读写断言；新增 `fromProjectWorkspace` 物理根适配入口 | `mvn "-Dtest=SqliteMigrationRunnerTest,ResourceLeaseDomainTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,FileResourceConnectorArchitectureTest,VfsManagerPathTranslationTest,GovernedVfsWriteBoundaryTest" test` 于 19:40:46 运行 32 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 19:40:56 BUILD SUCCESS；`git diff --check` 无输出 | 只证明临时 SQLite/临时目录和真实本地 File I/O；未接远程 Connector、真实 Secret、HTTP/UI Policy 编辑器或生产数据迁移。Lease 绑定稳定 `runId` 与 TTL；Run 实体存在性由后续 Mission/Run 应用边界负责，本工单不跨模块引入该依赖 |

实现边界：ResourceSpace 保存 connector、根位置、只读/可写、禁止范围、SecretRef 和保留策略；PolicySet 默认 DENY，Binding 可按 Organization/Profile/Mission 作用域；只有匹配 Organization/Resource/Policy/Binding/Run/TTL 的 Lease 才能到达 FileResourceConnector。连接器使用真实 `java.nio.file`，并拒绝无 Lease、过期 Lease、只读写入、跨 ResourceSpace、路径穿越、禁止范围和符号链接越界。v6 只追加 Resource/Policy/Binding/Lease 表，没有修改已发布基线 migration；测试不创建源码目录数据库、不访问公网或真实 Provider。

## P1-06 持久数字组织模型最新验收（2026-08-22 19:28:11）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-06 | PASS（LOCAL_ALPHA；真实控制台/Provider NOT_PROVEN） | 本轮补充验收未改产品行为；复核 `OrganizationRepository.java`、`OrganizationApplicationService.java`、`OrganizationMigrations.java`、组织领域 DTO 和对应测试 | `mvn "-Dtest=OrganizationApplicationServiceTest,OrganizationApplicationArchitectureTest" test` 于 2026-08-22T19:27:30+08:00 运行 5 项，0 failure/error/skipped；`mvn -DskipTests compile` 于 19:28:11 BUILD SUCCESS；`git diff --check` 通过；品牌/模型/TeamRegistry/MissionManager/DELETE 扫描无生产命中 | 组织、Role、Profile、Assignment 的本地 SQLite 持久化、重启恢复、Capability 兼容、Executor 状态拒绝、乐观锁、影响预览和强类型事件已证明；真实控制台组队、跨进程调度、Evidence 外部存储和 Provider 仍 `NOT_PROVEN` |

P1-06 的事实源是 SQLite Repository，不复用进程内 TeamRegistry Agent 实例；v5 `organization_control_plane` 是独立顺序 migration，未修改 P0-08 v1–v3 或 P1-02 v4。禁用 Profile/过期 Assignment 采用版本化状态变化，影响预览保留 Evidence 引用，不做级联删除。

## P1-05 Adapter Preview Conformance 最新验收（2026-08-22 19:24:46）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-05 | PASS（LOCAL_ALPHA；真实模型/远程 Provider NOT_PROVEN） | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/adapter/AgentAdapterConformanceTestBase.java`; `BuiltinQueryAgentAdapterConformanceTest.java`; `HttpAgentAdapterConformanceTest.java`; 三个 Adapter architecture tests | `mvn "-Dtest=BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test` 于 2026-08-22T19:24:29+08:00：12 项通过；包含 architecture tests 的合并命令于 19:24:46：16 项通过；公共断言加严为正常 fixture 必须 `SUCCEEDED`；输出 Builtin=`GOVERNED`、HTTP=`MANAGED`，flags 均为 `[EVENTS, CANCEL]` | 两个 Adapter 的 checkpoint/resume 均显式拒绝，不能标 `RECOVERABLE`；Builtin 的 GOVERNED 仅证明固定 QueryEngine/GovernedToolExecutor 组合，HTTP 的 MANAGED 仍不等于外部动作可拦截；真实模型、公网、真实远程 Agent 和控制台仍 `NOT_PROVEN` |

公共基类覆盖 describe/schema、start 幂等与过期 Lease、Run-scoped cursor/eventId/sequence、ActionRequest digest/作用域、cancel 幂等、Result/Artifact/Evidence 引用、Capability flag 和敏感输出脱敏。差异只通过 capability/governance DTO 表达，没有按 Adapter 放宽成功断言。Builtin 使用 Fake QueryEngine/Fake Tool，HTTP 使用 loopback `HttpServer`；两者均为离线测试替身，不代表生产 Provider 通过。

## P1-06 Organization/Profile/Assignment 持久化（2026-08-22 18:29:55）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-06 | PASS（LOCAL_ALPHA） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/OrganizationApplicationService.java`; `OrganizationRepository.java`; `core/persistence/sqlite/OrganizationMigrations.java`; `ControlPlaneMigrations.java`; 控制平面事件契约；对应单元/架构测试 | 目标回归包含组织、角色、Profile、Assignment 的临时 SQLite 持久化/重启恢复、能力兼容、Executor 健康状态、版本冲突和影响预览；合并命令于 2026-08-22T18:29:55+08:00 运行 136 项，0 failure/error/skipped，BUILD SUCCESS | 不启动 Agent、Tool、HTTP 或 UI；Run/Assignment 跨进程账本、真实控制台组队和 Provider 仍未证明；用户证据引用只保留，不做级联删除 |

P1-06 使用中央 migration catalog 追加 v5 `organization_control_plane`，不修改 P0-08 v1–v3 或 P1-02 v4 定义；旧 v5 测试断言已同步到实际追加的 v6 目录，不覆盖既有用户修改。

## P1-07 ResourceSpace/Policy Binding 与文件连接器（2026-08-22 18:29:55）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-07 | PASS（LOCAL_ALPHA；外部资源/Provider NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/resource/ResourceSpace.java`; `PolicySet.java`; `PolicyBinding.java`; `PolicyLease.java`; `ResourceSpaceApplicationService.java`; `ResourceSpaceRepository.java`; `FileResourceConnector.java`; `ResourcePolicyMigrations.java`; 对应资源/架构测试 | 临时 SQLite/临时目录验证 v6 migration、组织/资源/策略/绑定/Run/TTL Lease、默认 DENY、过期/跨资源 Lease、读写范围、路径穿越、禁止范围和符号链接越界；同一合并命令 4 个资源服务测试和 2 个架构测试通过；总计 136 项全绿 | 文件连接器是真实本地 I/O 叶子，但本轮未接 HTTP/UI/远程/MCP/真实外部资源；SecretRef 只保存引用键；无策略 Lease 不执行，未宣称全局副作用路径已迁移 |

P1-07 的 v6 migration 由 `ControlPlaneMigrations` 顺序追加，`ResourceSpaceApplicationService` 是唯一 Lease 签发边界；`FileResourceConnector` 只在组织/资源匹配且 Lease 有效、操作被允许、真实路径位于根目录内时读写。测试中的临时目录是故障注入与离线回归替身，不代表远程或生产资源通过。

## P1-08 MissionApplicationService 与不可变 PlanVersion（2026-08-22 18:45:09）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-08 | PASS（LOCAL_ALPHA；控制台/真实 Workflow Provider NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/mission/`; `MissionApplicationService.java`; `MissionPlanRepository.java`; `MissionPlanMigrations.java`; `LegacyMissionAdapter.java`; `ControlPlaneEvent.java`; `module-info.java`; 对应测试 | `mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest" test` 于 2026-08-22T18:44:32+08:00 运行 6 项，0 failure/error/skipped；跨 v1–v7 控制平面回归于 18:45:09 运行 142 项，0 failure/error/skipped，BUILD SUCCESS | 新服务只把固定 Plan 提交到 `SUBMITTED`，不启动 WorkflowEngine/线程；旧 Mission JSON 只保留显式只读 `LegacyMissionAdapter`；现有 legacy MissionRoutes/WorkflowEngine 尚未全量迁移，HTTP/API/真实 Provider/节点执行留后续工单 |

P1-08 追加 v7 `mission_plan_run`，mission、plan_versions、control_plane_runs、run_nodes、agent_instances 与 timeline/outbox 在 SQLite 事务内建立；PlanVersion 只追加，重复 `Idempotency-Key` 返回同一 Run，冲突计划版本结构化拒绝，重启后关系可读。测试使用临时 SQLite 和固定 Plan，不访问 LLM、公网、SSH、Slurm 或容器。

## P1-09 ExecutorRouter 最小 Local Alpha 路由（2026-08-22 18:57:06）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-09 | PARTIAL（LOCAL_ALPHA；WorkflowEngine/HTTP/UI/真实 Provider NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRouter.java`; `OrganizationRepository.java`; `OrganizationApplicationService.java`; `ExecutorRouterTest.java`; `ExecutorRouterArchitectureTest.java` | `mvn "-Dtest=ExecutorRouterTest,ExecutorRouterArchitectureTest" test` 于 2026-08-22T18:56:18+08:00 运行 4 项，0 failure/error/skipped；控制平面/Adapter/权限合并回归于 18:57:06 运行 146 项，0 failure/error/skipped；`mvn -DskipTests compile` 于 18:51:13 BUILD SUCCESS | 路由已按组织/Profile/Role/Capability/ExecutorStatus/协议版本筛选，签发 Assignment/Policy Lease，生成 AgentInstanceRef，拒绝无候选、过期/撤销 Lease 和伪造回调；但尚未把旧 WorkflowEngine 的 canonical manifest/executeDag 接入新 Router，未提供 HTTP/UI 控制台或跨进程执行证据，不能宣称阶段 1 全闭环 |

P1-09 只新增注入式 Application Service，不启动 Agent、工具、WorkflowEngine、线程或全局 Registry；测试用两个临时 SQLite 注册 Executor、固定组织/策略/Run 和 Fake 回调，未访问真实 LLM、SSH、Slurm、容器、公网或远程 Provider。`BLOCKED_NO_EXECUTOR` 是结构化状态，不是静默回退。

## P1-GOV-01 最小持久 Approval 与 PolicyDecision（2026-08-22 19:12:35）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-GOV-01 | PARTIAL（离线持久边界 PASS；旧 EventBus 审批 UI 适配 NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/approval/`; `PolicyDecisionRepository.java`; `ApprovalService.java`; `ApprovalMigrations.java` v8; `module-info.java`; `ApprovalServiceTest.java`; `ApprovalArchitectureTest.java`; 更新 v1–v8 版本断言 | `mvn "-Dtest=ApprovalServiceTest,ApprovalArchitectureTest" test` 于 2026-08-22T19:10:30+08:00 运行 6 项，0 failure/error/skipped；控制平面/Adapter/权限/QueryEngine 合并回归于 19:12:35 运行 152 项，0 failure/error/skipped；`mvn -DskipTests compile` 于 19:14:27 BUILD SUCCESS | v8 migration、请求/决定/一次消费和重启恢复均已离线验证；无消费者、未知响应、空绑定、digest/身份/策略不匹配、过期和重复消费均拒绝。旧 `ToolPermissionChannel`/`PermissionApprovalRoutes` 尚未切换到该持久服务，避免在没有完整组织/Run/Action 映射时产生双写；真实 UI/跨进程审批仍 `NOT_PROVEN` |

该切片固定本地 `humanPrincipal=local-owner`，没有永久放行效果；ALLOW_ONCE 只能在同一 Organization/Run/AgentInstance/Delegation/PolicySet/version/Capability/Resource/action digest 上原子消费一次。测试只使用临时目录 SQLite，不读取旧 surefire 报告，不创建源码目录数据库。

## P1-04 HTTP Agent Adapter 最新验收（2026-08-22 19:19:45）

| taskId | 状态 | 本轮修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P1-04 | PASS（LOCAL_ALPHA；真实远程 Provider NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/HttpAgentAdapter.java`; `HttpAgentAdapterTest.java`; `HttpAgentAdapterArchitectureTest.java`; `HttpAgentAdapterConformanceTest.java`; `module-info.java`（仅补 `opens ...controlplane.adapter` 以支持独立 Conformance 反射测试） | `mvn "-Dtest=HttpAgentAdapterTest" test` 于 2026-08-22T19:19:34+08:00：6 项通过；`mvn "-Dtest=HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,HttpAgentAdapterConformanceTest" test` 于 19:19:19：13 项通过；`mvn -DskipTests compile` 于 19:19:45 BUILD SUCCESS；`git diff --check` 通过；非 loopback HTTP endpoint 扫描为空 | 本地 stub 覆盖 health/start/events/result/cancel、401、连接/读取超时、断流、有限重试边界、重复事件、乱序、Lease 过期、身份伪造、checkpoint/resume 不支持和敏感字段脱敏；真实远程 Agent/公网/生产凭据/HTTP 路由尚未运行。外部 Agent 自行执行动作不可拦截，治理等级严格为 `MANAGED`，不能标 `GOVERNED` 或 `RECOVERABLE` |

生产 Adapter 使用真实 JDK `HttpClient`、连接/读取/任务超时、有限 retry、`SecretRef` 到 Authorization header 的解析、cursor/eventId/sequence/身份/Lease/schema 校验和事件批量上限；测试 `HttpServer` 仅绑定 `127.0.0.1:0`，不访问公网。未改变 Mission Service，也未新增全局 Registry、后台线程或第二套 WebSocket。

## P1-03 最新高风险复核（2026-08-22 17:34:19）

| taskId | 状态 | 本轮实际修改/边界 | 本轮真实证据 | 未解决问题与影响范围 |
|---|---|---|---|---|
| P1-03 | PASS（LOCAL_ALPHA；真实 Provider NOT_PROVEN） | `core/controlplane/adapter/AgentAdapter.java` 增加向后兼容的 run-scoped `events(runId, cursor)`；`BuiltinQueryAgentAdapter.java` 以 run 上下文过滤事件，并把 QueryEngine `ERROR` 映射为终态 `FAILED` 结构化结果；`ExecutorRunCoordinator.java` 改用 run-scoped 事件视图；`BuiltinQueryAgentAdapterTest.java`、`ExecutorRunCoordinatorTest.java` 增加跨 Run 泄漏和错误终态回归 | `mvn "-Dtest=ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest,ExecutorRegistryTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test` 于 17:34:00 运行 70 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 17:34:19 BUILD SUCCESS；`git diff --check` 无输出；架构 rg 仅命中 `QueryEngine.java:213` 的旧构造器显式构造期 `ToolRegistry.instance().all()` 快照，adapter 和执行阶段无 Registry fallback | 没有 HTTP/UI/真实模型 Provider 证据；checkpoint/resume 明确拒绝，不能标 `RECOVERABLE`；真实 `GOVERNED` 仍依赖注入组合的 `allToolCallsGoverned=true` 证明；旧 QueryEngine 兼容构造器保留显式全局工具快照，必须继续限制为兼容路径，不能作为 adapter 执行路径 |

### R-01 审查记录（P1-03）

- 审查结论：PASS；本轮发现的两个重要边界已修复：QueryEngine `ERROR` 不再被后续正常返回覆盖为成功；Coordinator 不再读取同一 adapter 的全局事件流而泄漏另一 Run。
- 已复核：`BuiltinQueryAgentAdapter` 的身份/Assignment/Lease/ResourceScope 校验、构造期固定 ToolSet、`includeGlobalTools=false`、结构化 started/progress/action/result/error/cancelled 事件、取消传播、幂等 start、过期租约拒绝、治理等级校验和 checkpoint/resume 拒绝；`AgentAdapter` 不依赖 HTTP、Javalin、SQLite、QueryEngine 或 Provider 实现。
- 证据命令使用本次 Maven 实时输出，没有读取旧 `target/surefire-reports`；未启动真实 LLM、SSH、Slurm、容器、公网或发行流程；`git diff --check` 通过，未清理用户修改。

### R-03 产品定位检查（P1-03）

- 没有修改首页、导航、视觉或前端页面；没有新增第二套 HTTP/WebSocket 通道。
- Adapter 是 transport-neutral port，Builtin 实现只连接既有 QueryEngine；Mission/Policy/Memory/Evidence 仍通过 Assignment、ResourceScope、ArtifactRef、EvidenceRef 和应用层 port 表达，没有把对话文本当作唯一事实。
- 没有新增全局 Registry、后台线程或真实 Provider 假实现；Fake SDK/Fake Tool/Fake QueryEngine 只存在于离线测试。真实 Provider、远程执行和控制台接入继续标 `NOT_PROVEN`，不宣称阶段 1 全目标已完成。

## P1-04 正式工单：通用 HTTP Agent Adapter（2026-08-22 18:00:23）

编号澄清：前文 `P1-04 Local Alpha ExecutorRunCoordinator` 是额外的应用编排支撑切片；
正式路线中的 P1-04 是本节的 HTTP Adapter，不能用前者替代后者。

| taskId | 状态 | 修改文件 | 本次真实证据 | 未解决问题与影响范围 |
|---|---|---|---|---|
| P1-04 | PASS（LOCAL_ALPHA；真实远程 Provider NOT_PROVEN） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/HttpAgentAdapter.java`; `HttpAgentAdapterTest.java`; `HttpAgentAdapterArchitectureTest.java` | `mvn "-Dtest=HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest" test` 于 17:53:48 运行 7 项，0 failure/error/skipped，BUILD SUCCESS；合并回归命令于 18:00:23 运行 89 项，0 failure/error/skipped，BUILD SUCCESS；JDK 21 `mvn -DskipTests compile` 于 17:49:41 BUILD SUCCESS | 仅连接 loopback stub，不访问公网或真实 Agent；真实 HTTP Provider、Registry/Mission/HTTP 路由 wiring 和外部 Action Gateway 尚未证明；外部 Agent 动作不可拦截，等级上限 `MANAGED`，不允许 `GOVERNED`/`RECOVERABLE` |

实现边界：`HttpClient` 连接/读取/任务超时和最多 3 次有限重试；`SecretRef` 只解析为
Authorization header，端点拒绝 query/fragment，凭据不进入 URL、事件、错误或日志；start/cancel
使用幂等键；事件 callback 强制检查 schemaVersion、executorId、runId、nodeId、leaseId、eventId、
sequence，重复 eventId 丢弃、乱序和伪造身份结构化失败；事件批次受 `AdapterLimits` 限制。

## P1-05 Adapter Preview Conformance Suite（2026-08-22 18:00:23）

| taskId | 状态 | 修改/证据文件 | 本次真实证据 | 未解决问题与影响范围 |
|---|---|---|---|---|
| P1-05 | PASS（LOCAL_ALPHA；真实 Provider NOT_PROVEN） | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/adapter/AgentAdapterConformanceTestBase.java`; `BuiltinQueryAgentAdapterConformanceTest.java`; `HttpAgentAdapterConformanceTest.java` | `mvn "-Dtest=AgentAdapterConformanceTestBase,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test` 于 17:59:50 运行 12 项，0 failure/error/skipped，BUILD SUCCESS；同一基类覆盖 describe/schema、幂等 start/Lease、cursor/eventId/顺序、ActionRequest 作用域、cancel、Result/Artifact/Evidence、Checkpoint 能力和敏感字段；输出 Builtin=`GOVERNED`、HTTP=`MANAGED` | Conformance 使用 Fake QueryEngine/Fake Tool 和 loopback HTTP stub；未证明真实 LLM、真实远程 Agent、公网、HTTP 路由或完整控制台闭环；真实 Provider 继续为 `NOT_PROVEN` |

P1-04/P1-05 没有修改首页、导航、视觉或前端；没有新增 EventBus/WebSocket 通道、全局 Registry、
后台执行线程或固定密钥。测试替身只用于离线故障注入和合同验证，生产 HTTP Adapter 使用真实
JDK `HttpClient` 与真实认证/数据边界。

本次 13 项包含 Registry 临时 SQLite 集成、重启恢复、幂等/冲突、状态机/乱序心跳、隔离后不可调度、强类型事件、架构依赖禁门，以及 P0-08 migration runner 的重复迁移/事务回滚/校验回归。未启动 Agent、工具、UI、网络或外部 Provider。

## P1-03 BuiltinQueryAgentAdapter（2026-08-22）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-03 | PASS（LOCAL_ALPHA；真实 Provider NOT_PROVEN） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/BuiltinQueryAgentAdapter.java`; `core/tool/QueryEngine.java`; `core/tool/QueryEngineEventListener.java`; `core/controlplane/event/ControlPlaneEvent.java`; `BuiltinQueryAgentAdapterTest.java`; `BuiltinQueryAgentAdapterArchitectureTest.java`; `docs/implementation/P0-14_GOVERNANCE_MATRIX.md` | `mvn "-Dtest=BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest" test` 于 16:31:08 运行 6 项，0 failure/error/skipped，BUILD SUCCESS；P0-05/Adapter 目标回归组合于 16:30:04 运行 45 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 16:21:58 通过 | 仅接 QueryEngine adapter port；尚未接 ExecutorRegistry、Mission/UI/HTTP 或真实 LLM；checkpoint/resume 明确拒绝，不能标 RECOVERABLE；默认生产构造器固定 ToolSet、禁用全局 Registry fallback，并只在 allToolCallsGoverned=true 时报告 GOVERNED |

实现未改变 Prompt、工具轮次或旧 QueryEngine 构造器。新增 listener 默认 no-op；adapter 测试使用 Fake QueryEngine/Fake SDK/Fake Tool 和受控线程池，不把这些替身当作真实 Provider 通过。P1-03 的下一步是把该 adapter 接入 ExecutorRegistry/Mission application service，并保留真实 Provider 为 `NOT_PROVEN`，不在本工单伪造接入。

## P0-10 最新门禁复核（2026-08-22 16:39:56）

| taskId | 状态 | 日期 | 本次真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P0-10 | PASS（本机 CI 门；外部 Provider NOT_PROVEN） | 2026-08-22 | `neuron-workflow-ui`: `npm run ci:toolchain` EXIT 0（Node 24.19.0/npm 11.6.2）；`npm run check` EXIT 0；`npm run lint` EXIT 0；`npm run test:run` EXIT 0，5 files/9 tests；`npm run build` EXIT 0，Vite 1833 modules。`neuron-java`: `mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test` 于 16:38:54 运行 19 项，0 failure/error/skipped，BUILD SUCCESS。Fake backend `--check` EXIT 0；PyYAML CI YAML `CI YAML OK`；`git diff --check` 三个工作树均 EXIT 0；扫描无固定 Secret/URL token、无项目 Node/Vite/Rollup 进程、无 tracked dist/node_modules/target/db artifacts | CI 仍只验证离线 core、Fake backend 和前端构建；未启动真实后端/LLM/SSH/Slurm/容器/公网；完整 Playwright E2E 留 Local Alpha。 |

旧章节中的 `BLOCKED_BY_ENV_GATE` 保留为历史证据；本节使用新进程实际 Node 24/Java 21 工具链，不以旧终端 PATH 输出冒充当前结果，也没有使用 `--force`、`--ignore-engines` 或依赖降级。

## P1-04 Local Alpha ExecutorRunCoordinator（2026-08-22）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-04 | PASS | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRunCoordinator.java`; `core/controlplane/application/MissionGateway.java`; `core/controlplane/integration/LegacyMissionGateway.java`; `ExecutorRunCoordinatorTest.java`; `ExecutorRunCoordinatorArchitectureTest.java` | `mvn "-Dtest=ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest" test` 于 17:15:39 运行 5 项，0 failure/error/skipped，BUILD SUCCESS；前置 Registry/Adapter/Lease/权限回归组合于 17:16:00 运行 45 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 17:16:32 通过；`git diff --check` 无输出 | 新增注入式注册→能力/健康校验→Assignment/Lease→Mission port→AgentAdapter start/cancel/result/accept 编排；同一 Profile 可路由到两种 adapter 实现；run/organization/idempotency 作用域和过期 Assignment 拒绝均有离线测试。尚未有 HTTP/UI 控制台、跨进程 Assignment/Run 持久账本、真实 LLM/Provider 证据；LegacyMissionGateway 仍是显式兼容桥，不能把阶段 1 全目标标为 PASS |

本切片的生产代码是真实的 Application Service、SQLite 持久化 ExecutorRegistry 和可注入端口；测试中的 `RecordingMissionGateway` 与 `DeterministicAdapter` 仅替代旧 Mission JSON 写入及外部/模型执行，用于确定性离线回归，不作为生产接入证据。`ExecutorRunCoordinatorArchitectureTest` 将禁止 `MissionManager`、旧 EventBus、全局 ToolRegistry、进程执行和后台线程的旁路作为源码门禁。

### P1-04 幂等细节复核

取消命令的结果缓存已按 `cancel idempotency key` 分桶，重复 key 不会返回另一条取消命令的结果；`ExecutorRunCoordinatorTest` 新增了该等值断言。修复后的实时证据：

~~~text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:20:36+08:00

mvn "-Dtest=ExecutorRegistryTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
# Tests run: 38, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:20:45+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T17:20:49+08:00

git diff --check
# No output
~~~

## P1-08 最新复核（2026-08-22 19:46:47）

本轮只补充幂等冲突回归，没有迁移旧 HTTP/Workflow 路径：同一 Organization/Mission/Idempotency-Key
改用另一 PlanVersion 时返回 `IDEMPOTENCY_KEY_CONFLICT`，原 Run 保持唯一。

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,SqliteMigrationRunnerTest,ResourceSpaceApplicationServiceTest,OrganizationApplicationServiceTest,ControlPlaneEventTest" test
# Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:46:37+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T19:46:47+08:00
```

测试仍只使用临时 SQLite、固定 Plan 和只读 LegacyMissionAdapter；没有启动 WorkflowEngine、虚拟线程、
LLM、真实 Provider、SSH、Slurm、容器或公网。旧 `MissionRoutes`/`AppGateway` 的 legacy 用户入口继续
保留为后续迁移范围，不能据此宣称 HTTP 控制台闭环完成。

## P1-09 Capability Router 与 WorkflowEngine 兼容层（2026-08-22 20:21:32）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-09 | PASS（LOCAL_ALPHA；真实 Provider/完整控制台 NOT_PROVEN） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/mission/RunNode.java`; `CanonicalRunManifest.java`; `CanonicalWorkflowApplicationService.java`; `ExecutorRouter.java`; `WorkflowEnginePort.java`; `MissionPlanRepository.java`; `MissionApplicationService.java`; `LegacyWorkflowEngineGateway.java`; `ControlPlaneGatewayComposition.java`; `ControlPlaneWorkflowRequestParser.java`; `AppGateway.java`; `MissionRoutes.java`; `SyscallServer.java`; `WorkflowEngine.java`; 对应 P1-09 tests | `mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest" test` 于 20:21:32 运行 85 项，0 failure/error/skipped，BUILD SUCCESS；Router/应用服务使用临时 SQLite，`git diff --check` 无输出 | Router 只选择 AVAILABLE、角色/Capability/协议/资源/Policy/Lease/Budget 兼容 Executor；无候选返回 `BLOCKED_NO_EXECUTOR`，不调用 WorkflowEngine；canonical launch 同一 idempotency key 只执行一次；AgentInstance、PolicyLease 和结构化事件落地；旧 `/api/workflow/deploy` 不再直接调用 `WorkflowEngine` 或启动线程，缺少 canonical 控制平面上下文直接拒绝；旧 Mission CRUD 仍通过显式 `LegacyMissionRouteAdapter` 兼容，尚未声明为新 Mission Repository 全量迁移 | 测试中的 Recording WorkflowEngine、Mockito engine 和临时 SQLite/loopback Adapter 仅为离线故障注入与合同验证；`LegacyWorkflowEngineGateway` 只在 experimental composition 装配并输出弃用告警；真实 LLM、真实远程 Executor、公网和完整 UI 注册/组队/验收闭环继续 `NOT_PROVEN`；`RunRoutes`/InitDaemon 等其他旧运行控制入口不在本切片批量迁移范围 |

P1-09 的新边界是 `CanonicalRunManifest -> RunNode(roleId + CapabilityRequirement) -> ExecutorRouter -> resolved Assignment/Lease -> WorkflowEnginePort`。
旧 DAG 兼容实现只能从 `LegacyWorkflowEngineGateway` 接收 canonical manifest 和已解析节点决定，不能自行选择 Executor；AppGateway 旧部署负载不再自动升级为全局 Agent。默认 local/test/team 不装配该实验兼容执行器。

## P1-EVD-01 最小 Artifact 与 Evidence 元数据（2026-08-22 21:18:14）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P1-EVD-01 | PASS（LOCAL_ALPHA；生产 Provider/控制台 NOT_PROVEN） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/evidence/`；`ArtifactContentVerifier.java`；`ArtifactEvidenceApplicationService.java`；`ArtifactMetadataRepository.java`；`EvidenceRepository.java`；`ArtifactEvidenceMigrations.java` v9；`FileArtifactContentVerifier.java`；`FileResourceConnector.java`；`LegacyArtifactEvidenceAdapter.java`；`module-info.java`；新增应用/架构/legacy 测试 | `mvn "-Dtest=ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,LegacyArtifactEvidenceAdapterTest,ExecutorRegistryTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ApprovalArchitectureTest,ApprovalServiceTest,SqliteMigrationRunnerTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,MissionApplicationArchitectureTest" test` 于 21:18:01 运行 54 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 21:18:14 BUILD SUCCESS；`git diff --check` 无输出；源码树无 `.db/.sqlite/.sqlite3/-wal/-shm` | 正文/完整日志/Secret 不进入 SQLite；File verifier 只在 Connector 边界短暂读取临时文件并比较 SHA-256；真实远程 Artifact Connector、HTTP/UI 接入、跨进程证据消费未运行。P1-GOV-01 旧审批 UI/EventBus 适配仍是既有 `PARTIAL/NOT_PROVEN`，本工单不伪造其通过 |

本切片冻结 `ArtifactMetadata`、`ArtifactRecord`、`EvidenceRecord`、`ArtifactLineage` 和 `EVIDENCE_GAP` 状态；v9 只新增 `artifact_metadata`、`artifact_lineage`、`evidence_records`，不修改 v1–v8 migration。`ArtifactEvidenceApplicationService` 要求 Artifact Connector 注入；未配置验证器只返回 `VERIFIER_NOT_CONFIGURED/EVIDENCE_GAP`，不会自动宣称已验证。跨组织读取、错误 Run、过期/缺失正文、digest 篡改、未解析 Action/Delegation/AgentMessage/Memory 引用均拒绝或显式返回 gap。摘要在构造时脱敏，旧 `ArtifactRoutes` 和 `UnifiedAuditLog` 仅由 `LegacyArtifactEvidenceAdapter` 只读兼容，不新增第二套用户可见 Artifact 路由。

## P1-RUN-01 Run pause/cancel/manual reassign（2026-08-22 21:54:52）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-RUN-01 | PASS（LOCAL_ALPHA 后端控制切片；真实 Adapter/UI/生产启动 NOT_PROVEN） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunApplicationService.java`; `RunControlJournal.java`; `InMemoryRunControlJournal.java`; `SqliteRunControlJournal.java`; `ExecutorRouter.java`; `AgentAdapter.java`; `ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/RunRoutes.java`; `AppGateway.java`; `SyscallServer.java`; `RunApplicationServiceTest.java` | `mvn -Dtest=RunApplicationServiceTest test` 于 21:54:12 运行 5 项，0 failure/error/skipped；SQLite journal round-trip、Timeline/Evidence 写入包含在该套件。`mvn "-Dtest=RunApplicationServiceTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,ExecutorRunCoordinatorTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,LegacyArtifactEvidenceAdapterTest,AgentAdapterContractTest,AgentAdapterArchitectureTest,BuiltinQueryAgentAdapterTest,HttpAgentAdapterTest,ControlPlaneRouteArchitectureTest" test` 于 21:54:39 运行 50 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 21:54:52 BUILD SUCCESS；`git diff --check` 无输出 | `RunApplicationService` 通过注入 Resolver 接收 Adapter；当前 `ControlPlaneGatewayComposition` 的默认 Resolver 为空，故未证明真实 Builtin/HTTP Adapter 已由生产启动注册。测试中的 ControllableAdapter、InMemoryJournal 和临时目录 SQLite 仅用于离线故障注入/隔离，不替代生产执行器；P1-GOV-01 旧审批 UI/EventBus 接线仍为既有 PARTIAL/NOT_PROVEN。未实现 Checkpoint/Resume 或自动恢复。`RunRoutes.attachTo(app)` 的无组合重载仍保留旧 WorkflowEngine 兼容路径；实验组合使用带 `RunApplicationService` 的重载，控制命令不会直接操作 WorkflowEngine。 |

本切片新增显式 `PAUSE -> PAUSING -> PAUSED/INTERRUPTED`、`CANCEL -> CANCELLED/INTERRUPTED` 控制状态；暂停只在 Adapter 返回 `SAFE_POINT` 确认时进入 `PAUSED`，不支持安全点时 fail-closed 为 `INTERRUPTED`。取消传播确认或记录 `CANCEL_CONFIRMATION_TIMEOUT`，旧 Lease 由 Router 撤销。人工重新分配只接受 `NOT_STARTED` 或有明确 Evidence ID 的 `FAILED_SAFE_TO_RETRY` 节点；`IN_DOUBT`、旧回调、旧审批均拒绝，且偏好 Executor 仍重新经过 Router 的可用性、Capability、协议、Resource/Policy 和 Lease 校验。所有控制决定写入 `RunControlJournal`：SQLite 实现把结构化 Timeline 与脱敏的 `EVIDENCE_GAP/CONTROL_EVENT_SOURCE_UNLINKED` 证据放在同一事务，未伪造 Route/Action/Approval 引用。

## P1-10-A /api/v1 公共契约冻结（2026-08-22 22:21:25）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-10-A | PASS（契约层；HTTP 接线 NOT_STARTED） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiError.java`; `ApiErrorResponse.java`; `ApiCommandMetadata.java`; `ApiCursor.java`; `ApiPage.java`; `ApiEventDto.java`; `ApiV1ResourceDtos.java`; `ApiV1RouteCatalog.java`; `ApiV1Text.java`; `module-info.java`; `ApiV1ContractTest.java`; `ApiV1ContractArchitectureTest.java` | `cd E:\\ouisani\\neuron-java`; `mvn "-Dtest=ApiV1ContractTest,ApiV1ContractArchitectureTest" test` 于 22:21:21 运行 5 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 22:21:25 BUILD SUCCESS；`git diff --check` 无输出 | 仅冻结 DTO、错误、幂等元数据、opaque cursor/page、事件字段和首批资源/旧路由映射；没有新增 Javalin handler、认证接线或 Application Service 调用。旧 `/api` 尚未由新 adapter 委托；401/403、真实 JSON 序列化、数据库/HTTP 集成由后续子工单验证。 |

本工单的生产实现是真实、不可变的 Java 21 API contract，不是 Mock；测试只验证契约和依赖方向。`ApiError` 固定 `code/message/retryable/traceId/details` 并在构造时脱敏，命令元数据固定 `Idempotency-Key`/traceId，列表和事件使用 opaque cursor，事件 DTO 只允许稳定字符串 payload 和显式关联 ID。公共 DTO 包不依赖 Javalin、Gson/Jackson、SQLite、QueryEngine、WorkflowEngine 或线程编排。

P1-10-B 未实施（待 P1-GOV-01 等 Epic 依赖 PASS）：在 A 冻结契约上接入 Executor/Organization/Resource 的 RouteModule、认证/作用域校验、DTO mapper 和 Application Service port；不实现 Mission/Run 控制。

P1-10-C 未实施（2026-08-22 历史记录，已由下方 2026-08-23 最新条目 supersede）：接入 Mission/Plan/Run/Event/Approval/Artifact RouteModule、命令幂等和事件 cursor；依赖 B 及各对应 Application Service。

P1-10-D 未实施（待 C）：由 AppGateway 按 RouteModule 组合，增加旧 `/api` adapter、401/403/非法作用域/幂等/cursor 契约集成测试；不删除旧路由、不在路由启动虚拟线程。P1-10 Epic 尚未 PASS。

## P1-CTL-01 最小 Control Tower 首页（2026-08-22 22:58:23）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-CTL-01 | PARTIAL（前端只读切片；P1-10 后端依赖 NOT_PROVEN） | 2026-08-22 | `neuron-workflow-ui/src/App.tsx`; `src/components/ControlTower.tsx`; `src/lib/controlTower.ts`; `src/test/ControlTower.test.tsx`; `src/test/controlTower.test.ts` | `npm run check` EXIT 0；`npm run lint` EXIT 0；`npm run test:run` 于 22:57:31 运行 7 files/13 tests，0 failure；`npm run build` EXIT 0，Vite 1835 modules；本地 Vite route smoke：`/`、`/chat`、`/tools?surface=capabilities` 均 HTTP 200；`git diff --check` 无输出 | P1-10 当前只有 A 契约，没有 `/api/v1` handler，故 Executor/Run/Approval 查询会诚实显示 unavailable，预算显示“未知”而非 0；浏览器控制运行时初始化失败，未取得截图/真实点击证据；完整后端数据、刷新、深链和实时事件需 P1-10 B-D 接通后复验。 |

默认 `/` 现在只挂载 `ControlTower`，不挂载 `ChatSurface` 或权限模式切换；旧 Chat/Tools 工作台保留在 `/chat` 和 `/tools?surface=...`。页面只调用统一 `apiClient` 与现有 `RealtimeClient`，Realtime 使用真实 `/api/system/stream`、事件 ID 去重和有限重连；没有本地示例 Executor、Run、Approval、预算或 KPI。API/Realtime 测试替身只用于组件/纯函数测试，不是产品数据替代。

## P1-GOV-01 最新闭环证据（2026-08-22 23:35:13）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-GOV-01 | PASS（持久边界与旧通道安全适配；缺少完整控制面上下文的旧 payload 按设计 DENY） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyApprovalAdapter.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/PermissionApprovalRoutes.java`; `ControlPlaneGatewayComposition.java`; `AppGateway.java`; `SyscallServer.java`; `LegacyApprovalAdapterTest.java` | `mvn "-Dtest=ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,ControlPlaneApiV1RoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest" test` 于 2026-08-22T23:35:13+08:00：17 项，0 failure/error/skipped，BUILD SUCCESS；持久 ALLOW_ONCE 回填后一次消费，永久允许、错误 digest、缺字段、未知决定和无消费者均不放行 | 旧 EventBus 生产者只有在提供 organization/run/agentInstance/action/delegation/policy/resource 等完整绑定时才能进入持久 Approval；旧 payload 缺字段不会被猜测或双写，而是唤醒旧等待为 DENY。旧 UI 的正向审批需后续调用方补齐上下文；这不是自动放行路径。 |

本轮把旧审批 WS 作为显式 adapter 接到持久 `ApprovalService`，并让 local/test/team 的控制面组合拥有同一注入式 Approval 边界；`LegacyWorkflowEngineGateway` 仍只在 experimental 装配。`SyscallServer` 健康端点改为报告完整控制面 migration 最新版本 v9，而不是旧 P0 基线 v3。

## P1-10-B Executor/Organization/Resource RouteModule（2026-08-22 23:35:13）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-10-B | PASS（B 子工单；P1-10-C/D 尚未实施） | 2026-08-22 | `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java`; `ControlPlaneGatewayComposition.java`; `ExecutorRegistry.java`; `OrganizationRepository.java`; `OrganizationApplicationService.java`; `ResourceSpaceRepository.java`; `ResourceSpaceApplicationService.java`; `SyscallServer.java`; `ControlPlaneApiV1RoutesArchitectureTest.java`; `CleanLocalStartupTest.java` | 上述 23:35:13 命令包含 401、认证读取、缺少 `Idempotency-Key`、注册/组织/角色/Profile/ResourceSpace/Policy 的 loopback HTTP 调用、重复命令返回同一 DTO、同 key 不同 body 返回 409、错误组织作用域返回 403；`mvn "-Dtest=ControlPlaneApiV1RoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest" test` 于 23:28:49 运行 7 项通过；`mvn -DskipTests compile` 于 23:37:53 BUILD SUCCESS；`git diff --check` 无输出 | B 的幂等缓存是进程内命令缓存，跨进程/重启持久幂等账本留给后续工单；B 只接 Executor/Organization/Resource，不声称 Mission/Run/Event cursor/Approval/Artifact API 完成。旧 `/api` 尚未全部通过新 adapter 委托，P1-10 Epic 仍为 PARTIAL |

B 路由只执行认证、作用域校验、JSON 校验、稳定 DTO 映射和注入的 Application Service；没有直接打开 SQLite、序列化 Domain 对象、启动 Workflow/虚拟线程或调用 Tool。未完成的 P1-10-C/D 与 P1-11 不在本轮修改范围。

依赖回归复核：`mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,RunApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest,ControlPlaneApiV1RoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest" test` 于 2026-08-22T23:39:46+08:00 运行 117 项，0 failure/error/skipped，BUILD SUCCESS。该套件只使用临时 SQLite、loopback stub、Fake Adapter/Workflow 和本地 HTTP；没有真实 LLM、Provider、公网、SSH、Slurm 或容器。

## P1-10-C Mission/Plan/Run/Event/Approval/Artifact RouteModule（2026-08-23 00:04:48）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-10-C | PASS（C 子工单；P1-10-D 尚未实施） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`; `ControlPlaneEventQueryService.java`; `ControlPlaneCursor.java`; `MissionPlanRepository.java`; `MissionApplicationService.java`; `PolicyDecisionRepository.java`; `ApprovalService.java`; `ArtifactMetadataRepository.java`; `ArtifactEvidenceApplicationService.java`; `ControlPlaneGatewayComposition.java`; `SyscallServer.java`; `ControlPlaneApiV1AdvancedRoutesArchitectureTest.java`; `CleanLocalStartupTest.java` | `mvn "-Dtest=ControlPlaneApiV1AdvancedRoutesArchitectureTest,CleanLocalStartupTest" test` 于 2026-08-23T00:04:48+08:00 运行 5 项，0 failure/error/skipped，BUILD SUCCESS；loopback 临时启动验证 C 路由 401、缺幂等键 400、Mission 创建/查询、Plan PUBLISH/CONFIRM、Run 启动幂等、Run 查询、Event DTO/合法 cursor/非法 cursor、Approval/Artifact 查询、跨组织读写 403；架构测试确认无数据库直连（Javalin 仅用于 transport 绑定）、WorkflowEngine、Tool.call 或路由线程编排 | C 使用进程内命令缓存，跨进程/重启幂等账本和旧 `/api` 全量 adapter 留给 P1-10-D；真实 LLM、真实 Executor、Provider、公网和浏览器控制台未运行，仍为 `NOT_PROVEN`；Plan 确认沿冻结 catalog 的 POST plans `action=CONFIRM` 表达，没有新增未冻结公共路径 |

本切片的生产代码是真实的 Javalin transport module、稳定 v1 DTO 映射、注入式 Application Service 调用和
run-scoped SQLite event query；测试只使用 loopback HTTP、临时 SQLite 和已存在的本地 session/Fake 数据，
不把 Fake/loopback 当作远程 Provider 通过。`ControlPlaneApiV1AdvancedRoutes` 已由 `SyscallServer`
装配，并与 P1-10-B route module 并存；没有删除旧 `/api` 路由、没有启动 WorkflowEngine 线程，也没有
改变前端页面。P1-10-D 仍负责旧路由委托、跨模块公共契约集和最终 Epic 验收，P1-11 继续不执行。
合并回归复核（追加 C 架构测试并重新执行前置套件）：

```text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,RunApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest,ControlPlaneApiV1RoutesArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest" test
# Tests run: 120, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T00:07:58+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-23T00:08:23+08:00

git diff --check
# No output
```

## P1-10-D RouteModule 组合与旧 `/api` 兼容适配（2026-08-23 00:19:34）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-10-D | PASS（RouteModule/兼容边界；完整 experimental 旧业务路由仍为 NOT_PROVEN） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneRouteModule.java`; `LegacyControlPlaneApiAdapter.java`; `AppGateway.java`; `SyscallServer.java`; `ControlPlaneRouteModuleArchitectureTest.java`; `LegacyControlPlaneApiAdapterTest.java`; 更新 `ControlPlaneApiV1RoutesArchitectureTest.java`、`ControlPlaneApiV1AdvancedRoutesArchitectureTest.java` | `mvn "-Dtest=ControlPlaneRouteModuleArchitectureTest,ControlPlaneApiV1RoutesArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ControlPlaneRouteArchitectureTest,LegacyControlPlaneApiAdapterTest,CleanLocalStartupTest" test` 于 2026-08-23T00:17:32+08:00 运行 10 项，0 failure/error/skipped；loopback 验证 local v1 仍可用、local 旧 `/api` 保持关闭、显式兼容 adapter 的旧 Mission API 返回 401/认证读取 200 并输出弃用告警；完整前置回归于 00:19:21 运行 124 项通过；`mvn -DskipTests compile` 于 00:19:34 BUILD SUCCESS；`git diff --check` 无输出 | 旧 `/api` 仍是 experimental 兼容入口，未改写为第二套 v1 业务源；AppGateway 其他实验性历史路由（含非控制面线程编排）留在后续迁移清单，不宣称整个旧 AppGateway 已治理；真实 LLM/Provider/公网未运行，仍为 `NOT_PROVEN` |

本工单将 v1 B/C RouteModule 统一收口到 `AppGateway`，`SyscallServer` 不再直接重复装配。`LegacyControlPlaneApiAdapter` 集中装配旧 Mission/Run/Approval 路径并标记弃用；只有 `EXPERIMENTAL` profile 安装该 adapter，local/test/team 仍 fail-closed 不暴露旧副作用入口。测试使用 loopback Javalin、临时目录 SQLite/Legacy Mission JSON 和本地 session，不访问真实 Provider，也未删除旧路由或修改前端。

合并回归命令：

```text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,ControlPlaneRouteModuleArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,RunApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest,ControlPlaneApiV1RoutesArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest,LegacyControlPlaneApiAdapterTest,DefaultProfileSideEffectArchitectureTest" test
# Tests run: 124, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T00:19:21+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-23T00:19:34+08:00

git diff --check
# No output
```

## P1-CTL-01 后端数据与默认首页重新验收（2026-08-23 08:08:01）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-CTL-01 | PASS（真实 local 控制面空数据、默认首页和兼容深链） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/MissionPlanRepository.java`; `MissionApplicationService.java`; `PolicyDecisionRepository.java`; `ApprovalService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/CleanLocalStartupTest.java`; `neuron-workflow-ui/src/components/ControlTower.tsx`; `src/test/ControlTower.test.tsx`; `src/test/controlTower.test.ts`; `docs/evidence/P1-CTL-01-control-tower.png` | `mvn "-Dtest=ControlPlaneApiV1AdvancedRoutesArchitectureTest,CleanLocalStartupTest" test`：5 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile`：BUILD SUCCESS；`npm run check`、`npm run lint`、`npm run test:run`：7 files/13 tests PASS；`npm run build`：1835 modules transformed、EXIT 0；`git diff --check` 无输出；浏览器 local backend + Vite 真实验证刷新、`/tools?surface=capabilities`、`/chat` 深链、回到 `/`、实时连接和空数据态 | 临时 local 数据库没有注册 Executor、Run 或 Approval，因此首页显示“暂无后端记录”；预算 API 尚未存在，显示“未知”而不是 0。真实 LLM、Provider、公网和完整非空控制台操作未运行，仍为 `NOT_PROVEN`。 |

本轮补齐 `/api/v1/runs` 和 `/api/v1/approvals` 只读集合查询，并支持 `X-Organization-Id` 过滤；首页不再把这两个真实路由误报为 unavailable。`SUBMITTED` Run 在首页归入“运行中”，预算卡片消费结构化 `BudgetSummary`，未知与已确认零值保持分离。默认 `/` 仍只挂载只读 `ControlTower`，`/chat` 与 `/tools` 保留兼容工作台；没有新增 Incident、聊天输入、代码编辑器或虚构 KPI。

浏览器证据：[P1-CTL-01-control-tower.png](../../docs/evidence/P1-CTL-01-control-tower.png)。测试使用临时数据根和真实 local Java 21 进程；Fake/loopback 仅用于离线回归，不替代真实 Provider。

## P1-07 ResourceSpace 与最小 Policy Binding 重新验收（2026-08-23 08:25:14）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-07 | PASS（LOCAL_ALPHA；远程 Connector/真实凭据 NOT_PROVEN） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/FileResourceConnector.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/ResourceSpaceApplicationServiceTest.java` | `mvn "-Dtest=ResourceSpaceApplicationServiceTest,ResourceLeaseDomainTest,FileResourceConnectorArchitectureTest,SqliteMigrationRunnerTest,VfsManagerPathTranslationTest,GovernedVfsWriteBoundaryTest" test` 于 08:24:59 运行 30 项，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 08:25:14 BUILD SUCCESS；`git diff --check` 无输出 | 只证明临时 SQLite 和本地目录 Connector；远程 Resource、真实 Secret、Policy UI、生产数据迁移未运行，继续标记 `NOT_PROVEN`。 |

本轮在既有 v6 `resource_policy` migration、`ResourceSpaceApplicationService` 和 `FileResourceConnector` 基础上收紧路径边界：任意 `..` 路径段、目标符号链接和父目录符号链接均拒绝；新增持久租约过期后不可继续授权的断言，并验证 v6 在组织 migration v5 后独立追加、未进入 P0-08 基线。测试使用临时目录/SQLite，未访问公网、LLM、Provider 或真实用户数据。

## P1-08 MissionApplicationService 与不可变 PlanVersion 重新验收（2026-08-23 08:31:58）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-08 | PASS（LOCAL_ALPHA；真实 Workflow/Provider/控制台 NOT_PROVEN） | 2026-08-23 | 本轮未改变产品代码；复核既有 `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/MissionApplicationService.java`; `MissionPlanRepository.java`; `MissionPlanMigrations.java`; `domain/mission/`; `LegacyMissionAdapter.java`; `MissionRoutes.java`; `AppGateway.java`; 对应测试与账本 | `mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,VersionedPlanStoreTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ControlPlaneRouteArchitectureTest,ControlPlaneRouteModuleArchitectureTest,CleanLocalStartupTest,SqliteMigrationRunnerTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest" test` 于 08:31:58 运行 40 项，0 failure/error/skipped，BUILD SUCCESS；loopback 验证固定 Plan 的 Mission→Plan→Run、重复 Idempotency-Key、旧 JSON 读取、跨重启读取和 v1 路由；`git diff --check` 无输出 | 新服务只提交 `SUBMITTED` Run，不启动 LLM/WorkflowEngine；旧 JSON、旧 MissionRoutes 和旧 VersionedPlanStore 保持显式兼容边界；真实节点执行、完整 UI 和外部 Provider 继续 `NOT_PROVEN`。 |

`mvn -DskipTests compile` 于 08:32:37 BUILD SUCCESS。

本次复核确认 v7 `mission_plan_run` 只追加 `mission_specs`、`plan_versions`、`control_plane_runs`、`run_nodes`、`agent_instances`；状态、timeline 和 transactional outbox 在同一 SQLite 事务内写入。PlanVersion 只追加，Run 记录独立 `runId` 和 `(organizationId, missionId, idempotencyKey)` 作用域；旧 MissionManager 仅由兼容 adapter 读取/承接旧 `/api`，新 `/api/v1` Mission/Plan/Run 路径调用 `MissionApplicationService`。

## P1-11 Agent Network 与 Organization（2026-08-23 08:59:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-11 | PASS（LOCAL_ALPHA；真实 Provider/生产部署 NOT_PROVEN） | 2026-08-23 | `neuron-workflow-ui/src/App.tsx`; `src/components/AgentNetwork.tsx`; `src/components/OrganizationWorkspace.tsx`; `src/components/ControlCenterRoutes.tsx`; `src/components/ControlTower.tsx`; `src/lib/controlCenter.ts`; `src/lib/controlCenterRoutes.ts`; `src/lib/api.ts`; `src/test/AgentNetwork.test.tsx`; `src/test/OrganizationWorkspace.test.tsx`; `src/test/api.test.ts`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java`; `docs/evidence/P1-11-agent-network.png`; `docs/evidence/P1-11-organization-disabled-impact.png`; `docs/evidence/P1-11-organization-error.png` | `cd E:\ouisani\neuron-workflow-ui && npm run ci:frontend`：check/lint/build EXIT 0，Vitest 9 files/19 tests PASS，Vite 1851 modules；`cd E:\ouisani\neuron-java && mvn -Dtest=CleanLocalStartupTest test`：3 tests，0 failure/error/skipped，BUILD SUCCESS（2026-08-23T08:58:20+08:00）；`mvn -DskipTests compile`：BUILD SUCCESS（2026-08-23T09:00:34+08:00）；`git diff --check` 无输出；`rg` 扫描前端固定密钥和 URL token 无命中（EXIT 1）；真实 local Java 21 + 临时 SQLite + Vite 浏览器验证注册 Executor、测试心跳、创建 Organization/Role/Profile/Assignment、刷新深链、禁用影响预览和后端停止后的离线错误态 | 真实本地控制面与浏览器路径已验证；Vitest 的 fetch/API 替身只用于离线组件回归，不替代产品 API。`OrganizationRepository` 仍有旧的 nullable `valid_until` 读取缺陷，前端创建命令显式发出一年期 TTL 规避该兼容问题；无限期 Assignment 读回需独立修复卡。真实 LLM、远程 Agent、生产鉴权和公网未运行，继续 NOT_PROVEN。 |

本轮通过增量 `ControlCenterRoutes` 接入 `/agent-network`、`/organizations` 和 `/organizations/:organizationId`，默认 `/` 与旧 `/chat`、`/tools` 路径保持原有边界。服务器实体只保存在页面局部 React 状态，不复制到 Zustand；所有读取和命令均经过统一 `apiClient`/`controlCenter`，命令带 `Idempotency-Key` 和组织作用域。治理等级提供解释，`MANAGED/OBSERVED` 不显示为全链路受控；不可用 Executor 的 Assignment 会显示新 Run 拒绝和人工重新分配影响。后端新增测试心跳命令入口仅委托 `ExecutorRegistry`，没有在 Registry 或路由启动 Agent、执行工具或依赖前端。

浏览器证据：[Agent Network](../evidence/P1-11-agent-network.png)、[Organization 禁用影响预览](../evidence/P1-11-organization-disabled-impact.png)、[Organization 离线错误态](../evidence/P1-11-organization-error.png)。

## P1-12 Epic 子工单拆分（2026-08-23 09:52:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-12 | PARTIAL（按要求完成拆分，未实施功能） | 2026-08-23 | `docs/implementation/P1-12-A_MISSION_WIZARD_READY.md`; `P1-12-B_RUN_CONTROL_READY.md`; `P1-12-C_APPROVAL_EVIDENCE_READY.md` | `git diff --check` 无输出；三份文档均含 taskId、依赖、独占文件白名单、禁止范围、验收命令和真实/替身边界 | A/B/C 尚未执行，未产生 Mission、Run、Approval 或 Evidence 页面；A 独占新增控制面路由表，B 独占 v1 Run Control transport，C 独占 Approval/Evidence DTO 与 Advanced route，后续不得跨白名单修改。 |

P1-12-A 负责 Mission 向导与 Plan 确认；P1-12-B 依赖 A，负责 Run 详情、启动、暂停、取消、Lease/Timeline 读取；P1-12-C 依赖 B，负责 ALLOW_ONCE/DENY、digest 失效和通用 Artifact/Evidence renderer。三者均禁止打开 ChatSurface 作为容器，测试替身只限离线回归，不替代 local 控制面或真实外部 Provider。READY 文件：[P1-12-A](P1-12-A_MISSION_WIZARD_READY.md)、[P1-12-B](P1-12-B_RUN_CONTROL_READY.md)、[P1-12-C](P1-12-C_APPROVAL_EVIDENCE_READY.md)。

## P1-12-A Mission Wizard 与不可变 Plan 确认（2026-08-23 12:32:18 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-12-A | PASS（LOCAL_ALPHA；P1-12-B/C 尚未执行） | 2026-08-23 | `neuron-workflow-ui/src/components/MissionWizard.tsx`; `src/lib/missionControl.ts`; `src/components/ControlCenterRoutes.tsx`; `src/lib/controlCenterRoutes.ts`; `src/test/MissionWizard.test.tsx`; `src/test/missionControl.test.ts`; `docs/evidence/P1-12-A-mission-wizard.png` | `npm run check` EXIT 0；`npm run lint` EXIT 0；`npm run test:run -- --pool=threads --maxWorkers=1 src/test/missionControl.test.ts src/test/MissionWizard.test.tsx`：2 files/7 tests PASS；`npm run test:run -- --pool=threads --maxWorkers=1`：11 files/26 tests PASS；`npm run build` EXIT 0，1853 modules transformed；`git diff --check` 无输出。真实 local Java 后端 + 临时 SQLite + 临时 ResourceSpace 浏览器验证：读取 `org-alpha`，创建/读取只读 ResourceSpace 与默认拒绝 Policy，能力预检拒绝 disabled Executor，注册并启用临时 builtin Executor 后预检通过，创建固定 Mission，发布/确认 PlanVersion 1，刷新 `/missions/mission-p1-12-a` 后仍为 `CONFIRMED`；后端查询返回同一 Mission 与 Plan。`docs/evidence/P1-12-A-mission-wizard.png` | 本轮只建立 Mission → PlanVersion 闭环，不启动 Run、不调用 LLM、不进入 ChatSurface；真实 Run 控制、Approval/Evidence 页面留给 P1-12-B/C。前端单测的 API mock 仅用于离线回归，生产页面走真实 `apiClient`/v1 API；真实 Provider、公网和发行环境仍 `NOT_PROVEN`。既有 `executor-alpha` 仍保持 `DISABLED`，临时 `executor-mission-builtin` 只存在于本地验证数据。 |

Mission Wizard 的步骤是目标/验收 → Organization → ResourceSpace → Policy/预算 → Capability 预检 → 固定 Plan 确认。预算事实缺失时明确显示“未知”，必须显式确认，不把未知转换为 0；预检没有 AVAILABLE、兼容 Capability 和有效 Assignment 时 fail-closed。确认后的 Plan 输入控件只读，重复命令沿用稳定 Idempotency-Key；路由支持 `/missions/new` 和 `/missions/:missionId` 深链，未修改 App.tsx、ChatSurface、Zustand 服务器事实或后端执行路径。

## P1-12-B Run Control（2026-08-23 20:23:57 +08:00）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-12-B | PASS（LOCAL_ALPHA；真实 Executor 执行与 Provider 仍 NOT_PROVEN） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1RunControlDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneRouteModule.java`; `neuron-workflow-ui/src/lib/runControl.ts`; `neuron-workflow-ui/src/components/RunControl.tsx`; `neuron-workflow-ui/src/components/ControlCenterRoutes.tsx`; `neuron-workflow-ui/src/components/MissionWizard.tsx`; `src/test/runControl.test.ts`; `src/test/RunControl.test.tsx`; `neuron-java/src/test/java/com/ouisani/aios/core/network/RunControlRouteArchitectureTest.java`; `RunControlRouteTest.java`; `docs/evidence/P1-12-B-run-control.png` | `mvn "-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest,ApprovalEvidenceArchitectureTest,ApprovalEvidenceRouteTest,CleanLocalStartupTest" test` 于 20:08:24：9 项，0 failure/error/skipped，BUILD SUCCESS；修复后 `mvn "-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest" test` 于 20:25:16：3 项，0 failure/error/skipped，BUILD SUCCESS；`mvn "-DskipTests" compile` 于 20:08:08：BUILD SUCCESS；前端合并门禁 `npm run check; npm run lint; npm run test:run -- --pool=threads --maxWorkers=1; npm run build`：check/lint/test/build 均 EXIT 0，Vitest 15 files/37 tests，Vite 1858 modules；重打包后的 Java 21 jar 真实 local 浏览器启动 Run、读取 Timeline/Lease 空态、PAUSE 后显示 PAUSED，截图已保存 | 首次真实联调发现旧 jar 未加载 B/C 路由，重启同一项目 8080 进程后发现并修复 `Instant` Gson 序列化 500；`mvn "-DskipTests" package` 于 20:22:14 BUILD SUCCESS。当前 Run 只有 SUBMITTED→PAUSED 控制事实，没有真实节点/Lease 执行；不实现 Checkpoint/Resume/自动恢复。控制面使用临时 local 数据根；真实 LLM、远程 Agent、Provider、公网继续 NOT_PROVEN。 |

B 的真实生产边界是 `RunApplicationService` 注入式控制服务、稳定 DTO、组织作用域、Idempotency-Key、Pause/Cancel 委托和结构化 Timeline/Evidence；路由不启动线程、不调用工具、不直接操作 WorkflowEngine。`ControlCenterRoutes.tsx` 仅作最小增量接入；原 route table 在 A 已冻结但实际缺少 B/C 入口，因此只补入 Run/Approval/Evidence 三类页面路径，`App.tsx`、ChatSurface 与现有用户前端修改未被覆盖。UI 单测中的 fetch mock 只验证离线组件行为，浏览器证据走本地真实 Java API 和持久临时 SQLite。

## P1-12-C Approval / Evidence（2026-08-23 20:23:57 +08:00）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-12-C | PASS（LOCAL_ALPHA；非代码 Artifact 与真实 Executor 证据链仍 NOT_PROVEN） | 2026-08-23 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ApprovalEvidenceDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/EvidenceRepository.java`; `ArtifactEvidenceApplicationService.java`; `neuron-workflow-ui/src/lib/approvalEvidence.ts`; `src/lib/artifactRenderers.ts`; `src/components/ApprovalEvidence.tsx`; `src/components/ControlCenterRoutes.tsx`; `src/test/approvalEvidence.test.ts`; `src/test/ApprovalEvidence.test.tsx`; `neuron-java/src/test/java/com/ouisani/aios/core/network/ApprovalEvidenceRouteTest.java`; `ApprovalEvidenceArchitectureTest.java`; `docs/evidence/P1-12-C-approval-empty.png`; `P1-12-C-evidence-gap.png` | 同一后端命令的 13 项 Approval/Evidence/架构测试：0 failure/error/skipped，BUILD SUCCESS；HTTP 测试覆盖创建、ALLOW_ONCE/DENY、未知决定、ALLOW_ALWAYS、空响应、TTL、Evidence/Artifact 查询；前端 C 定向 2 files/5 tests 与合并 15 files/37 tests 通过；浏览器真实 local 页面显示无待审批时默认拒绝/未知决定不放行，Evidence 明确显示 `EVIDENCE_GAP`，不展示正文，截图已保存 | 浏览器当前 Run 没有真实待审批 Action，因此浏览器只验证安全空态；ALLOW_ONCE/DENY、digest/TTL 和敏感信息不进入 DTO 由本轮 HTTP/单元测试验证，未伪造非空审批。Artifact renderer 只消费元数据与引用；正文、真实非代码 Artifact、外部 Provider 仍留给后续 Alpha E2E。永久允许在 UI 明确禁用。 |

C 使用稳定 Approval/Artifact/Evidence/Lineage DTO；SQLite 只保存引用、摘要、digest、血缘和 `EVIDENCE_GAP`，不序列化 Secret、正文、内部类名或 Throwable。审批只接受 `ALLOW_ONCE`/`DENY`，缺 TTL、未知决定、空响应和 `ALLOW_ALWAYS` 均结构化拒绝；旧 `/api` 与 ChatSurface 保持兼容边界。

## P1-12 Epic 完成（2026-08-23 20:23:57 +08:00）

| taskId | 状态 | 日期 | 本次修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-12 | PASS（LOCAL_ALPHA；P1-13 异构执行、真实 Provider、完整非代码 Artifact 与发行部署 NOT_PROVEN） | 2026-08-23 | P1-12-A/B/C 上述文件；新增 `docs/evidence/P1-12-B-run-control.png`、`P1-12-C-approval-empty.png`、`P1-12-C-evidence-gap.png` | A 的 Mission→PlanVersion、B 的真实 Run→Pause、C 的审批/Evidence 路由与前端组件、Java 21 编译、前端 check/lint/test/build 均有本轮或前置真实证据；本地浏览器未打开 ChatSurface 即完成已确认 Mission 的启动、暂停、Run 详情刷新/深链、审批空态与 Evidence Gap 页面 | 本 Epic 冻结的是 Local Alpha 控制面闭环，不宣称两个 Executor 已完成异构协作；非终态重启只展示“不自动继续”的事实，Checkpoint/Resume、自动替换和完整 P1-13 明确留后续工单。 |

P1-12 的唯一用户可见入口是控制面页面；Mission 向导、Run Control、Approval/Evidence 均通过统一 `apiClient` 和 realtime 基座，服务器事实未复制进 Zustand，默认首页和旧 Chat/Tools 路由未被无关重写。下一张可立即执行的任务是 `P1-13 Local Alpha 异构 E2E`，但必须继续把真实 Executor 协作、非代码 Artifact、允许一次副作用和后端重启后的摘要恢复标为待证明项，不能将本轮空节点/空审批浏览器证据扩大解释为完整 Alpha 通过。

## P1-13 Local Alpha 异构 E2E（2026-08-23 22:09:10 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-13 | PARTIAL（后端离线异构闭环与重启状态归一化 PASS；UI 非空 fixture 与真实进程重启 NOT_PROVEN） | 2026-08-23 | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/LocalAlphaHeterogeneousE2ETest.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunControlStatusMigrations.java`; `SqliteRunControlJournal.java`; `MissionPlanRepository.java`; `RunApplicationService.java`; `ControlPlaneGatewayComposition.java`; 相关 migration 断言；`docs/implementation/P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`; 本段账本与 `CURRENT_BASELINE.md` | `mvn "-Dtest=LocalAlphaHeterogeneousE2ETest,ExecutorRegistryTest,ExecutorRouterTest,RunApplicationServiceTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest,SqliteMemoryProviderTest,BuiltinQueryAgentAdapterTest,HttpAgentAdapterTest,AgentAdapterContractTest,AssignmentLeaseTest,CleanLocalStartupTest" test`：53 项，0 failure/error/skipped，BUILD SUCCESS（22:09:10）；`LocalAlphaHeterogeneousE2ETest` 1/1 通过；`mvn -DskipTests compile` BUILD SUCCESS（22:05:22）；临时 SQLite、ResourceSpace、Fake LLM、loopback HTTP stub、真实 Registry/Router/Adapter/GovernedToolExecutor/Approval/Evidence/Memory provider 均在测试中闭环 | v10 status read-model 已证明 service/repository 重开时保留 `PAUSED`，非终态启动边界归一为 `INTERRUPTED` 且不自动 start；但没有把 fixture 数据接入浏览器做刷新/重连，也没有实际重启 Java jar；Checkpoint/Resume、自动替换和真实 Provider 仍不在范围内。 |

本轮完成的测试切片注册两个不同实现方式的 Executor：Builtin 为 `GOVERNED` read，HTTP reference 为 `MANAGED` read/write；创建两个 Profile、主/备用 Assignment、临时 File ResourceSpace、只允许 `read` 的默认拒绝 Policy 和固定非代码 Plan。读取通过 Builtin，HTTP 节点产生结构化 ActionRequest；无审批订阅者的 GovernedToolExecutor 路径副作用计数为 0，`ALLOW_ONCE` 后真实叶子调用计数为 1，重复 action 被进程内幂等拒绝。Builtin quarantine 后，只有显式选择且重新通过 Router 检查的 HTTP 备用 Assignment 可以继续，旧 callback 被拒绝。非代码 Artifact digest、Memory、PolicyDecision、Approval 和 Evidence 可在同一临时 SQLite 重开后查询，Action 可反查 AgentInstance/Executor/digest/result。新增独立 v10 `control_plane_run_status` read-model：不修改 v7 Run 表，控制事件与 restart boundary 通过 journal 保存/归一化 PAUSED/INTERRUPTED，注册恢复时不自动继续。

需求—事件—数据库—UI—测试矩阵见 [`P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`](P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md)。本轮只做 E2E 所暴露的状态持久化修复，没有实现 Resume/自动恢复、没有访问公网或用户数据；Fake/loopback 只用于离线回归。原子验证卡 `P1-13-BROWSER-PERSISTED-FIXTURE` 已在下方完成，补充了真实 local jar 重启与控制台非空 fixture 刷新/重连证据。

## P1-13-BROWSER-PERSISTED-FIXTURE（2026-08-23 22:33:00 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-13-BROWSER-PERSISTED-FIXTURE | PASS（原子浏览器持久 fixture；P1-13 总体仍 PARTIAL） | 2026-08-23 | `docs/evidence/P1-13-browser-persisted-control-tower.png`; `docs/evidence/P1-13-browser-persisted-control-tower-refresh.png`; `docs/evidence/P1-13-browser-persisted-after-restart.png`; `docs/evidence/P1-13-browser-persisted-reconnected.png`; `docs/implementation/P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`; 本段账本与 `CURRENT_BASELINE.md` | `mvn -DskipTests package`：Java 21 jar 重打包，BUILD SUCCESS，22:29:43；真实 `/api/v1` + 短期 local cookie + 临时 SQLite fixture；浏览器在 `localhost:5173` 读取非空 Control Tower，刷新后保留两个 Executor/Run；停止本轮 PID `35212` 后显示 `实时断线`/`Kernel Offline`；同一 jar/同一数据根启动 PID `4016` 后恢复 `实时连接`，刷新读回 `INTERRUPTED` Run；Mission/Plan、Run/Timeline、Evidence 深链均读回 | 未伪造 Approval/Artifact：local 默认 resolver 没有 `agent_instances`，审批列表真实为空；P1-13 后端离线套件已证明等待审批/ALLOW_ONCE/Artifact/Evidence，生产远程 Executor、真实 LLM/Provider、完整非代码 Artifact UI、Checkpoint/Resume 和自动替换仍 `NOT_PROVEN`。临时数据根和日志位于 `%TEMP%`，不进入源码树。 |

本原子工单只验证现有产品边界，不新增功能、不改变首页或 ChatSurface；证据矩阵见 `P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`。

## P1-13-BROWSER-PERSISTED-FIXTURE 修复复验（2026-08-24 00:55:00 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-13-BROWSER-PERSISTED-FIXTURE-RECHECK | PASS（本地非空控制面 fixture；P1-13 总体 PARTIAL） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/OrganizationRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRouter.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunApplicationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/ControlPlaneNodeRouteTest.java`; `neuron-workflow-ui/src/lib/controlTower.ts`; `neuron-workflow-ui/src/components/ControlTower.tsx`; `neuron-workflow-ui/src/test/ControlTower.test.tsx`; `neuron-workflow-ui/src/test/MissionWizard.test.tsx`; `neuron-workflow-ui/vitest.config.ts` | Java 21 后端 11 项目标回归通过；`mvn -DskipTests package` BUILD SUCCESS；`npm run ci:frontend` check/lint/build EXIT 0，Vitest 15 files/37 tests 通过；真实浏览器 `/`、`/runs/{runId}`、`/approvals`、`/runs/{runId}/evidence` 显示 AgentInstance、Lease、待审批和 EVIDENCE_GAP Artifact；同一临时 Jar 重启后 Run=INTERRUPTED、Approval/Artifact 可读 | 默认 local composition 仍 fail-closed，不根据 `adapterType` 自动执行 Adapter；本次仅通过显式 API Route 产生有身份/作用域的元数据与等待审批，不宣称真实 Provider 执行。Checkpoint/Resume、自动替换和生产 Provider 继续 NOT_PROVEN；临时数据根位于 `%TEMP%`，未触碰用户数据。 | 

本轮修复将“没有 AgentProfile/Approval/Artifact UI 证据”从当前 fixture 阻塞项移除：Route API 现在能在真实事务边界创建并读取 AgentInstance 与两类 Lease；前端 Approval 映射接受稳定后端 `decisionId`，`WAITING` 不再被误判为空；Control Tower 深链不再跳到旧空 Tools Console；Run DTO 传递 `agentProfileId`。旧版 22:33 记录保留为历史审计，不作为当前状态依据。

## P2-01 Organization Version 与 Run 绑定（2026-08-24 09:03:00 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-01 | PARTIAL（代码切片与离线测试通过；阶段 1退出依赖未满足） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/organization/OrganizationVersion.java`; `OrganizationVersionStatus.java`; `OrganizationVersionRepository.java`; `OrganizationVersionApplicationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/OrganizationVersionMigrations.java`; `ControlPlaneMigrations.java`; `MissionPlanRepository.java`; `MissionApplicationService.java`; `RunRecord.java`; `ControlPlaneEvent.java`; `OrganizationVersionApplicationServiceTest.java`; `OrganizationVersionArchitectureTest.java` | Java 21 `mvn -DskipTests compile`：BUILD SUCCESS（08:58:12）；`mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ApprovalArchitectureTest,ArtifactEvidenceApplicationServiceTest,ExecutorRegistryTest" test`：25 tests，0 failure/error/skipped，BUILD SUCCESS（09:01:55）；`git diff --check` 无输出 | PUBLISHED 快照只读、草稿乐观锁、发布后旧版本 RETIRED、旧 P1 行迁移 marker、Capability/Assignment 校验和新 Run 的 `organizationVersionId` 已实现。阶段 1退出仍因证据链缺口和独立真实 HTTP Executor 未证明而不能 PASS；完整 P2-02 DelegationLease、结构化 Handoff、全局 Approval 与成本视图尚未实施。 |

本切片新增独立 v11 `organization_versions` migration，不修改 v1-v10 定义；旧 Organization 行由首次使用时生成首个 PUBLISHED 快照并绑定未绑定旧 Run。MissionApplicationService 创建新 Run 前固定当前 PUBLISHED OrganizationVersion；历史版本保留可读，不删除 Evidence 或 Run 引用。领域模型不依赖网络、Javalin、SQLite 或具体模型，测试使用临时 SQLite 和确定性 Executor fixture。

## P2-01 正式验收复验（2026-08-24 09:13:30 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-01 | PARTIAL（P2-01 代码与离线验收通过；阶段 1 退出前置仍未 PASS） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/OrganizationVersionRepository.java`; `OrganizationVersionApplicationService.java`; 新增 `OrganizationVersionDiff.java`; `OrganizationVersionApplicationServiceTest.java` | `PATH=D:\JDKS\bin;...` 下 `mvn -DskipTests compile`：BUILD SUCCESS（09:10:37）；`mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest" test`：4 tests，0 failure/error/skipped，BUILD SUCCESS（09:13:04）；跨模块 `mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ExecutorRegistryTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest" test`：28 tests，0 failure/error/skipped，BUILD SUCCESS（09:13:30）；`git diff --check` 待本轮收尾执行 | 阶段 1退出审查仍缺完整受管 Evidence 链和独立真实 HTTP/Python Executor 证明，因此依赖门不能被本工单伪造为 PASS；未实现 P2-02 Delegation/Handoff/全局 Approval/成本风险视图。 |

本轮将旧数据导入从“首次调用用例时懒迁移”前移到 `OrganizationVersionRepository` 启动构造：v11 安装后扫描既有 P1 Organization 行，在同一事务创建首个 `PUBLISHED` 快照、写 migration marker 并绑定 NULL `organization_version_id` 的旧 Run；新建 Organization 仍保留应用服务兜底。新增 stable-ID-only 版本 diff，避免把 instructions/Secret 暴露给审查 DTO；发布校验要求每个 active Profile 有 priority=0 主 Assignment，priority>0 才能作为备用。测试覆盖启动迁移幂等、草稿/发布/重复发布、版本差异、主执行者缺失、两服务实例 stale write 冲突、历史 Run 固定旧版本与重启恢复。

## P2-01 旧生命周期闸门复验（2026-08-24 09:17:33 +08:00）

旧 `OrganizationApplicationService` 现作为只读/初始化兼容 facade：已有 PUBLISHED 快照的组织，旧 P1 create/update role/profile/assignment、组织 update、deactivate 和 expire 写路径返回 `ORGANIZATION_VERSION_IMMUTABLE`，只能通过新 draft → publish 边界改变配置；尚无版本的新组织仍可完成旧初始化。新增 P2-01 回归断言覆盖该闸门。

```text
cd E:\ouisani\neuron-java
$env:PATH = 'D:\JDKS\bin;' + $env:PATH
mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ExecutorRegistryTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest" test
# Tests run: 28, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:17:33+08:00

mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-24T09:18:10+08:00
```

## P2-02 Delegation Lease 最小权限委派（2026-08-24 09:41:59 +08:00）

| taskId | 状态 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P2-02 | PARTIAL（实现与离线验收通过；P2-01 依赖未达 PASS） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/delegation/DelegationLease.java`; `DelegationLeaseStatus.java`; `DelegationBudget.java`; `DelegationResourceScope.java`; `DelegationChainSummary.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/DelegationLeaseService.java`; `DelegationLeaseRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/DelegationLeaseMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/ActionGate.java`; `GovernedToolExecutor.java`; `module-info.java`; `DelegationLeaseServiceTest.java`; `DelegationLeaseArchitectureTest.java`; 更新 v12 迁移期望的既有控制面测试 | `mvn "-Dtest=DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test`：15 tests，0 failure/error/skipped，BUILD SUCCESS（09:41:55）；同一命令随后 `mvn -DskipTests compile`：BUILD SUCCESS（09:41:59）；此前合并 P2-01/控制面回归 45 tests，0 failure/error/skipped，BUILD SUCCESS（09:39:38）；`git diff --check` 无输出 | P2-01 阶段 1退出依赖仍是 PARTIAL，故本工单不能标 PASS；旧 QueryEngine/AdapterExecutionService 的历史调用方尚未全部携带显式 DelegationLease.ActionContext，不能宣称全产品路径已迁移；结构化 Handoff、全局 Approval 和成本风险视图留在后续 P2 工单。 |

本轮新增独立 v12 `delegation_leases` migration，未修改 v1-v11；Repository 启用 foreign key 关联 Organization/Run/AgentInstance/ResourceSpace，原子消费 root-to-leaf 全链 action budget。Service 对 capability 只能取父集、ResourceSpace/grant 只能收窄、预算/TTL 只能落在父级剩余范围内，并对缺失父链、环、撤销、过期、跨 Organization/Run、AgentInstance 归属错误和非法时钟 fail-closed。新进程启动会撤销旧 ACTIVE lease，必须重新签发，不自动恢复。

`ActionGate` 保留旧 4 参数 `GateResult`/authorize 兼容构造；只有注入 `DelegationLeaseService` 的新边界要求 envelope delegationId 与显式 ActionContext 匹配，在权限/审批放行前验证完整链，并在 ALLOW 前原子消费每个祖先预算。`GateResult.delegationChain()` 和 `UnifiedAuditLog` 的稳定摘要记录 root-to-leaf 链，不记录 Secret 或参数正文。测试中的 Tool、SQLite 和 mutable Clock 是确定性离线夹具；SQLite Repository、ActionGate 和 GovernedToolExecutor 代码是真实实现，不访问公网/LLM/Provider。

## P2-03 结构化 AgentMessage 与 Handoff（2026-08-24 10:03:07 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-03 | PARTIAL（本工单实现与离线验收通过；依赖账本未达 PASS） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/message/AgentMessageEnvelope.java`; `AgentMessageType.java`; `AgentMessagePayload.java`; `TaskHandoffPayload.java`; `ResultPayload.java`; `QuestionPayload.java`; `AnswerPayload.java`; `ControlPayload.java`; `AgentMessagePublisher.java`; `AgentMessageDelegationAuthorizer.java`; `AgentMessageReferenceAuthorizer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AgentMessageCodec.java`; `AgentMessageRepository.java`; `AgentMessageService.java`; `DelegationLeaseAgentMessageAuthorizer.java`; `ArtifactEvidenceAgentMessageReferenceAuthorizer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyAgentMessageEventAdapter.java`; `AgentMessageMigrations.java`; `ControlPlaneMigrations.java`; `ControlPlaneEvent.java`; `DelegationLeaseService.java`; `module-info.java`; `AgentMessage*Test.java`; `ApprovalArchitectureTest.java`; `ArtifactEvidenceApplicationServiceTest.java`; `docs/implementation/P2-03_AGENT_MESSAGE_EVIDENCE.md` | `mvn "-Dtest=SqliteMigrationRunnerTest,EventBusUpstreamMetaTest,AgentMessageContractTest,AgentMessageArchitectureTest,AgentMessageServiceTest,DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test`：35 tests，0 failure/error/skipped，BUILD SUCCESS（10:05:16）；`mvn -DskipTests compile`：BUILD SUCCESS，Java 21（10:03:07）；`git diff --check` 无输出 | P2-01/P2-02 仍 PARTIAL；旧 AgentMailbox/MailMessage、A2A 和团队工具调用方尚未全量迁移，故不能宣称产品所有消息路径已统一。Memory 真实 checker/Provider 接入未证明；未注入 checker 默认 DENY。 |

本轮 v13 migration 只追加 `agent_messages`、`agent_message_deliveries`、`agent_message_audit`，不修改 v1-v12。Repository 将结构化 message、同一 Run 的 `AGENT_MESSAGE` timeline event 和 transactional outbox 在一个 transaction 中提交；失败整体回滚。AgentMessageService 先验证当前时间、payload ref 声明、Delegation chain 和引用授权，再持久化并调用注入 Publisher；发布结果和 legacy conversion 进入 audit。Domain/Application 不依赖 EventBus，`LegacyAgentMessageEventAdapter` 仅作为旧 channel 适配器。

完整设计/证据矩阵见 [`P2-03_AGENT_MESSAGE_EVIDENCE.md`](P2-03_AGENT_MESSAGE_EVIDENCE.md)。

## P2-04 Capability Router、备用 Executor 与解释结果（2026-08-25）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-04 | PASS（canonical 应用路由边界；真实 Runtime/Provider/跨进程恢复 NOT_PROVEN） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRouter.java`; `ExecutorRoutingFacts.java`; `ExecutorRoutingConstraints.java`; `ExecutorCandidateExplanation.java`; `ExecutorRouteExplanation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/ExecutorRouterP204Test.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/ExecutorRegistryTest.java`; `docs/implementation/P2-04_EXECUTOR_ROUTING.md` | `mvn "-Dtest=ExecutorRouterP204Test" test`：10 tests，0 failure/error/skipped，BUILD SUCCESS（11:29:43）；P2-02/P2-03/P2-05/Registry/Organization/Resource/Mission/SQLite 合并回归：71 tests，0 failure/error/skipped，BUILD SUCCESS（11:35:17）；`mvn -DskipTests compile`：Java 21、BUILD SUCCESS（11:39:48）；`git diff --check`：无输出（11:39:48） | Router 只在应用层选择并解释，不执行 Runtime；真实遥测、跨进程调度、持久化活动 Lease 恢复、自动恢复和真实 Provider 未证明。旧无界组合保持兼容；显式成本/延迟/并发约束在缺少 facts 时 fail-closed。`ExecutorRegistryTest` 只修正过时的 migration 版本硬编码，未修改 migration 定义。 |

本轮增加 `RoutingRequest` 与可注入运行时 facts provider，并将旧 compatibility facts 在显式约束下收紧为 `ROUTING_FACTS_UNAVAILABLE`。硬约束覆盖 schema/version、注册级 Governance、Capability、AVAILABLE 健康状态、Resource/Policy scope、Policy eligibility、成本、延迟和并发容量；排序固定为 Assignment priority → cost → latency → executorId → assignmentId。`RouteDecision`/`RouteResult` 输出稳定 SHA-256 `decisionId`、规则版本、候选及 reason codes；无候选为 `BLOCKED_NO_EXECUTOR`，人工备用仍走同一门禁。有效 Lease 不静默替换；撤销/过期后的合法替换必须使用新 Agent/Lease 身份，并通过 `replacedDecisionId` 写入因果事件。测试使用临时 SQLite、Fake facts 和 RecordingPublisher，仅是离线故障注入，不替代生产 Executor。

## P2-05 Policy Version、模拟与 Diff（2026-08-25）

| taskId | 状态 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P2-05 | PASS（canonical PolicyVersion 范围；旧 P1 PolicySet 投影和全产品强制绑定仍 NOT_PROVEN） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/resource/PolicyVersion.java`; `PolicyVersionBinding.java`; `PolicyRule.java`; `PolicyDecisionEngine.java`; `PolicyVersionDiff.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/PolicyVersionApplicationService.java`; `ExecutorRouter.java`; `PolicyVersionRepository.java`; `PolicyVersionMigrations.java`; `PolicyDecisionEngineTest.java`; `PolicyVersionDiffTest.java`; `PolicyVersionApplicationServiceTest.java`; `ArtifactEvidenceApplicationServiceTest.java`; `docs/implementation/P2-05_POLICY_VERSION_EVIDENCE.md` | `mvn "-Dtest=PolicyDecisionEngineTest,PolicyVersionDiffTest,PolicyVersionApplicationServiceTest" test`：11 tests，0 failure/error/skipped，BUILD SUCCESS（12:36:11）；P2-05/SQLite/Resource/Mission/Router/OrganizationVersion/Delegation/Approval/Evidence/Event 合并回归：64 tests，0 failure/error/skipped，BUILD SUCCESS（12:39:53）；`mvn -DskipTests compile`：Java 21、BUILD SUCCESS（12:41:00）；`git diff --check`：无输出（12:41:00） | 旧 P1 ResourceSpace policy 仍是兼容 facade，尚未全量切换到规则型 PolicyVersion；旧非 canonical Mission 启动入口不会自动绑定新版本。真实 Provider、成本/预算、自动恢复和跨进程执行仍 NOT_PROVEN。 |

本轮追加独立 v14 `policy_versions` migration，不修改 v1-v13。PolicyVersion 发布保留来源版本、操作者、时间、校验摘要和生效范围；绑定及 Run 绑定为唯一事实记录，旧 Run 在新版本发布后仍指向旧版本。纯模拟器只消费不可变版本和脱敏 `PolicyAction`，不会调用 Tool、Approval、预算或写 lease；测试使用临时 SQLite、固定 Clock 和确定性 RecordingPublisher。

完整设计、边界和可复制命令见 [`P2-05_POLICY_VERSION_EVIDENCE.md`](P2-05_POLICY_VERSION_EVIDENCE.md)。

## P2-06 全局 Approval Center、撤销与职责分离（2026-08-24 12:50:00 +08:00）

| taskId | 状态 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|
| P2-06 | PARTIAL（本工单实现与本地验收通过；P2-02/P2-05 依赖仍为 PARTIAL） | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/approval/ApprovalRequest.java`; `ApprovalStatus.java`; `PolicyDecisionRecord.java`; `ApprovalService.java`; `PolicyDecisionRepository.java`; `ApprovalCenterMigrations.java`; `ControlPlaneMigrations.java`; `ApiV1ApprovalEvidenceDtos.java`; `ControlPlaneApiV1AdvancedRoutes.java`; `ApiV1RouteCatalog.java`; `AdapterExecutionService.java`; `neuron-workflow-ui/src/lib/approvalEvidence.ts`; `neuron-workflow-ui/src/components/ApprovalEvidence.tsx`; `ApprovalCenterServiceTest.java`; `ApprovalEvidenceRouteTest.java`; 前端审批测试；`docs/implementation/P2-06_APPROVAL_CENTER_EVIDENCE.md` | `mvn -version` 使用 Java 21.0.9；审批专项 9 tests、路由/契约 7 tests 均 0 failure/error/skipped；`mvn -DskipTests package` BUILD SUCCESS；前端 check/lint/test/build 全部 exit 0，Vitest 15 files/37 tests；Windows 临时 jar 启动 `LOCAL_ALPHA_STARTED`，schema v15、Builtin GOVERNED/HTTP MANAGED 握手通过；浏览器真实验证筛选、拒绝、职责分离、ALLOW_ONCE、受限 Lease、撤销/STALE；`git diff --check` 无输出 | P2-02/P2-05 依赖未达 PASS；旧兼容调用方的缺失正式身份使用显式 legacy 标记，不能算全产品治理证明；直接无前缀 java 仍为 17.0.10；真实 Provider/公网/真实 Tool 副作用不在本轮范围。 |

本轮在原 ApprovalService/表上增量完成 v15 additive migration，没有新建第二套生命周期。`ALLOW_ONCE` 消费现在精确绑定 Action digest、参数摘要、身份链、Capability、资源目标、PolicySet/Version/Rule、Requester、Approver Role 和 Organization/Run/AgentInstance；无消费者、未知/空/异常、过期、撤销、重启、重复消费及跨 scope 均 fail-closed。Timeline、outbox、Evidence 在同一事务写入，前端 Approval Center 支持全局过滤和受限 TTL Lease，禁止永久/全局免确认。完整设计与证据矩阵见 [`P2-06_APPROVAL_CENTER_EVIDENCE.md`](P2-06_APPROVAL_CENTER_EVIDENCE.md)。

## P1-EVIDENCE-HTTP-01 / P1-14-DOCKER-01（2026-08-24 14:35 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P1-EVIDENCE-HTTP-01 | PASS（本地 Local Alpha 证据切片） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterExecutionService.java`; `AdapterExecutionEvidenceRepository.java`; `EvidenceRecord.java`; `AdapterExecutionEvidenceMigrations.java`; `EvidenceRepository.java`; `ArtifactEvidenceApplicationService.java`; `PolicyDecisionRepository.java`; `ApprovalService.java`; `ControlPlaneGatewayComposition.java`; `ControlPlaneApiV1AdvancedRoutes.java`; `ApiV1RunControlDtos.java`; `scripts/python-http-executor.py`; `LocalAlphaHeterogeneousE2ETest.java`; `docs/implementation/P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md` | Java 21 下相关回归 42 tests，0 failure/error/skipped，BUILD SUCCESS；其中独立 Python HTTP Executor 进程测试通过，结果文件和 result-call 计数均反查为 1；Evidence 持久化并可反查 organization/run/route/delegation/policy/approval/action/result/agent/executor 引用；拒绝和重复消费保持 fail-closed；Python 脚本 `py_compile` 通过；不访问公网 | HTTP reference Executor 仍是本地独立进程的 Local Alpha 证明，不是生产 Provider；HTTP 治理等级保持 MANAGED；正文 verifier 未配置时 Evidence 诚实为 `EVIDENCE_GAP`；真实第三方 Provider、Checkpoint/Resume 和自动替换仍 NOT_PROVEN |
| P1-14-DOCKER-01 | NOT_PROVEN（代码修复完成，运行证据受外部网络阻断） | 2026-08-24 | `neuron-java/Dockerfile`; `docker-compose.yml`; `neuron-java/scripts/start-local.ps1`; `neuron-java/scripts/start-local.sh`; `docs/implementation/P1-14_LOCAL_ALPHA_RELEASE.md` | Compose 外部身份/Secret 配置校验 exit 0；禁止项扫描无 `latest`、Docker Socket、固定密钥和 URL token；Docker daemon 版本 28.4.0；Windows 临时数据根启动 `LOCAL_ALPHA_STARTED`、schema 16、Java 21、Builtin/HTTP handshake 通过并安全停止；release SHA-256 清单 21/21 匹配；Debian 容器执行 `bash -n scripts/start-local.sh` exit 0 | Docker build 在拉取 `eclipse-temurin:21-jre-jammy` 时因 Docker Hub token 网络错误未完成，容器启动和容器内双 Adapter handshake 保持 NOT_PROVEN；本地 Linux 容器仅有 bash 语法校验且不含 Java，Linux/macOS 应用启动保持 NOT_PROVEN；直接无前缀 `java` 仍为 17，直接 Jar 启动需显式 Java 21 PATH |

本轮没有清理或覆盖用户修改；deterministic Java stub/Fake LLM 仍仅用于离线测试，独立 Python HTTP 进程才用于真实异构路径复验。完整命令和输出见 [`P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`](P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md) 与 [`P1-14_LOCAL_ALPHA_RELEASE.md`](P1-14_LOCAL_ALPHA_RELEASE.md)。

## P2-02 / P2-05 / P2-06 依赖闭环复验（2026-08-24 15:06:15 +08:00）

| taskId | 当前状态 | 本轮真实证据 | 影响范围/边界 |
|---|---|---|---|
| P2-01 backend prerequisite | PASS（P2 后端依赖范围） | 组织版本、历史 Run 固定版本、发布/乐观锁相关测试包含在本轮 87 项合并回归中 | 阶段 1 Linux/Docker 发行证据仍是独立 NOT_PROVEN，不因本项被伪造为 PASS |
| P2-02 | PASS（canonical control-plane） | 15 tests，0 failure/error/skipped，15:02:46；新增 [`P2-02_DELEGATION_LEASE_EVIDENCE.md`](P2-02_DELEGATION_LEASE_EVIDENCE.md) | legacy QueryEngine/facade 仍是兼容边界，未宣称全产品旧入口已迁移 |
| P2-03 | PASS（依赖复验） | 29 tests，0 failure/error/skipped，15:05:09 | Memory/外部 A2A Provider 仍未证明 |
| P2-04 | PASS（依赖复验） | 13 tests，0 failure/error/skipped，15:05:37 | 真实遥测、自动恢复和外部 Provider仍 NOT_PROVEN |
| P2-05 | PASS（canonical control-plane） | 22 tests，0 failure/error/skipped，15:03:12；PolicyVersion 依赖闭合 | 旧 P1 PolicySet 投影尚未全量切换 |
| P2-06 | PASS（canonical control-plane） | 26 tests，0 failure/error/skipped，15:03:54；合并控制面回归 87 tests，0 failure/error/skipped，14:59:08；Java 21 compile 15:06:15；当前前端 `npm run ci:frontend` check/lint/build exit 0、Vitest 15 files/37 tests | 阶段 2整体不因此通过；旧兼容路径、真实 Provider、成本视图和自动恢复另行跟踪 |

本轮还修正了三个因 v16 additive evidence migration 造成的旧测试迁移目录期望（ApprovalArchitectureTest、MissionApplicationServiceTest、OrganizationApplicationServiceTest）；没有修改 v1-v15 migration 定义，也没有清理用户数据或覆盖用户源码改动。

## P2-08 三 Agent、两类 Executor 协作 E2E（2026-08-24 21:59:48 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-08 | PASS（确定性 Local Alpha 协作验收） | 2026-08-24 | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P2_08ThreeAgentHeterogeneousE2ETest.java`; `docs/implementation/P2-08_THREE_AGENT_HETEROGENEOUS_E2E.md` | Java 21 PATH 下 `mvn -Dtest=P2_08ThreeAgentHeterogeneousE2ETest test`：1 test，0 failure/error/skipped，BUILD SUCCESS（21:59:48）；20/20 Run 的三节点与 Adapter Result 成功；20 个高风险 Action 各仅 1 次 result/副作用调用；越权、跨 Run 消息、跨 Run Memory 均为 0；20 个 Approval `CONSUMED`、waiting 为 0；第 20 次 quarantine 后人工切换到 HTTP 备用通过；`git diff --check` 无输出 | `BuiltinFakeAdapter`/`HttpFakeAdapter`/Fake Tool 是离线测试替身，不是生产 Provider；RunApplicationService 当前没有新增 Run-level completion 命令，证据按三个 RunNode + Adapter Result 终态计数；真实 Python/公网 Provider、Checkpoint/Resume、进程重启续跑和自动替换仍 `NOT_PROVEN` | |

本轮没有修改产品代码、没有新增线程/恢复机制、没有访问公网或用户数据。完整需求—事件—数据库—UI—测试矩阵和真实/替身边界见 [`P2-08_THREE_AGENT_HETEROGENEOUS_E2E.md`](P2-08_THREE_AGENT_HETEROGENEOUS_E2E.md)。

## P2-07 组织成本、风险和治理覆盖视图（2026-08-24 20:04:48 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-07 | PASS（本工单控制面聚合与前端视图） | 2026-08-24 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/OrganizationOperationsQueryService.java`; `ControlPlaneGatewayComposition.java`; `ControlPlaneApiV1AdvancedRoutes.java`; `ControlPlaneApiV1AdvancedRoutesArchitectureTest.java`; `OrganizationOperationsQueryServiceTest.java`; `neuron-workflow-ui/src/lib/operations.ts`; `OrganizationOperations.tsx`; `ControlCenterRoutes.tsx`; `controlCenterRoutes.ts`; `ControlTower.tsx`; `operations.test.ts`; `OrganizationOperations.test.tsx`; `docs/implementation/P2-07_ORGANIZATION_OPERATIONS.md`; `docs/implementation/evidence/P2-07-operations-real-local.png`; `docs/implementation/evidence/P2-07-operations-offline.png` | Java 21 目标测试：5 tests，0 failure/error/skipped，BUILD SUCCESS（19:56:20）；`mvn -DskipTests package` BUILD SUCCESS（20:03:34）；`npm run ci:frontend` check/lint/build exit 0、Vitest 17 files/40 tests（20:04:48）；浏览器真实 local API 显示 ONLINE、Approval 状态聚合、治理覆盖 40.0% 和 unknown 成本/预算，错误态截图也已保存 | 当前 SQLite 没有 Provider token/cost 或 Run budget 持久事实，API/UI 诚实显示 `UNKNOWN`，不制造估算；真实 Provider usage 上报和计费仍不在本工单范围。 |

本轮没有新增计费模型或多租户；Operations 查询只消费已有 `execution_*`、`approval_requests`、`timeline_events`、`executor_*` 事实。Realtime 接受新 eventId/Run sequence 后只触发服务器快照刷新，避免前端形成第二事实源。完整来源、命令和边界见 [`P2-07_ORGANIZATION_OPERATIONS.md`](P2-07_ORGANIZATION_OPERATIONS.md)。

## P2-03 结构化 AgentMessage 与 Handoff 增量收口（2026-08-25 11:14:13 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-03 | PASS | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/DelegationLeaseService.java`; `DelegationLeaseAgentMessageAuthorizer.java`; `AgentMessageEnvelope.java`; `AgentMessageRepository.java`; `AgentMessageService.java`; 新增 `LegacyAgentMailboxProjection.java`; `AgentMessageContractTest.java`; `AgentMessageServiceTest.java`; `AgentMessageArchitectureTest.java`; 新增 `LegacyAgentMailboxProjectionTest.java`; `docs/implementation/P2-03_AGENT_MESSAGE_EVIDENCE.md` | Java 21 PATH 下结构化消息/委派/E2E 目标命令 16 tests，0 failure/error/skipped，BUILD SUCCESS（11:14:13）；含 EventBus 实际订阅投递、五类 payload round-trip、wire schema 拒绝、重复/乱序/跨 scope/失效委派/未授权 Artifact、重启读取和 20 次异构 E2E；独立消息架构/兼容命令 18 tests，0 failure/error/skipped（11:10:13）；合并 SQLite/架构/委派/ActionGate/Executor 回归 39 tests，0 failure/error/skipped，BUILD SUCCESS（11:18:37）；`mvn -DskipTests compile` BUILD SUCCESS（11:17:14） | 旧 AgentMailbox/MailMessage、A2A 和团队工具调用方仍是 legacy 兼容面；Memory checker 未注入时保持 DENY；真实外部 A2A/Provider、自动恢复和 Checkpoint/Resume 不由本工单证明。 |

本轮新增的 Handoff TTL 校验不会让子 Lease 延长父级授权；提交 source 经过白名单化后进入审计；旧 Mailbox 只能接收 Envelope 的稳定 JSON 单向投影。未修改既有 v1-v12 migration，也没有清理用户数据或把 Fake/Stub 当作生产 Provider 证据。

## P0-11-B Remote 叶子、P2-03 A2A 入站与 P2-06 依赖收口（2026-08-25 14:36 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮真实证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P0-11-B-REMOTE-01 | PASS（一个 Remote 叶子） | 2026-08-25 | neuron-java/src/main/java/com/ouisani/aios/core/remote/ModalRestExecutor.java; GovernedModalRestExecutor.java; ModalRestExecutorTest.java; GovernedModalRestExecutorTest.java; src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java; docs/architecture/SIDE_EFFECT_PATHS.md; docs/implementation/P0-11-B_REMOTE_MODAL_LEAF.md | mvn -Dtest=ModalRestExecutorTest,GovernedModalRestExecutorTest test：14 tests，0 failure/error/skipped；组合 Remote/A2A/架构命令：22 tests，0 failure/error/skipped，BUILD SUCCESS（14:36:13） | 仅移除 ModalRestExecutor#execute 旁路；Process、MCP、Browser、其他 Remote、A2aFederation#sendOverHttp 和旧 Tool 入口仍 allowlisted，P0-11 Epic 仍 PARTIAL |
| P2-03-A2A-INGRESS-01 | PARTIAL（一个 canonical 入站入口） | 2026-08-25 | StructuredA2aMessageIngress.java; A2aFederation.java; StructuredA2aMessageIngressTest.java; docs/implementation/P2-03_A2A_INGRESS_EVIDENCE.md | mvn -Dtest=StructuredA2aMessageIngressTest,SideEffectArchitectureTest test：8 tests，0 failure/error/skipped；canonical 消息先校验再单向投影旧 mailbox | outbound A2A、未结构化旧调用方和全部 AgentMailbox/MailMessage 尚未迁移，不能宣称全量结构化消息已完成 |
| P2-06-DEPENDENCY-RECHECK | PASS（canonical 依赖闭合） | 2026-08-25 | PolicyVersionApplicationService.java; ControlPlaneApiV1Routes.java; PolicyVersionApplicationServiceTest.java; 本进度账本 | mvn -Dtest=DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ExecutorRouterP204Test,ExecutorRouterTest,ExecutorRouterArchitectureTest,PolicyDecisionEngineTest,PolicyVersionDiffTest,PolicyVersionApplicationServiceTest,ApprovalServiceTest,ApprovalCenterServiceTest,ApprovalArchitectureTest,ApprovalEvidenceRouteTest,ApprovalEvidenceArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest test：54 tests，0 failure/error/skipped，BUILD SUCCESS（14:35:41） | 旧 P1 PolicySet 仅由显式 /policy-bindings 兼容入口导入 canonical PUBLISHED 版本；旧 Mission/Policy 其他调用方、真实 Provider 成本上报、自动恢复和跨进程执行仍 NOT_PROVEN |

本轮修复了一个实际兼容断层：旧 P1 policy-binding 写入现在保留旧表投影，同时在同一应用服务组合中导入一次 immutable canonical PolicyVersion 并建立 canonical binding；导入具备确定性规则 ID、PUBLISHED 状态和幂等返回。没有修改已发布 migration、删除用户数据或放宽 Run 的 canonical policy binding 门。

完整边界见 P0-11-B_REMOTE_MODAL_LEAF.md 和 P2-03_A2A_INGRESS_EVIDENCE.md。

## P2-10-LEGACY-ENTRY-INVENTORY 与 Approval WS 双写收口（2026-08-25）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-LEGACY-ENTRY-INVENTORY | PARTIAL（盘点完成；Approval WS 双写收口；阶段 2仍不可出口） | 2026-08-25 19:37:10 +08:00 | `neuron-java/src/main/java/com/ouisani/aios/core/network/PermissionApprovalRoutes.java`; 新增 `neuron-java/src/test/java/com/ouisani/aios/core/network/PermissionApprovalCanonicalBoundaryTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21 下 `mvn '-Dtest=PermissionApprovalCanonicalBoundaryTest,LegacyApprovalAdapterTest,ApprovalServiceTest,ApprovalCenterServiceTest,ApprovalArchitectureTest,ApprovalEvidenceRouteTest,LegacyControlPlaneApiAdapterTest,SideEffectArchitectureTest' test`：19 tests，0 failure/error/skipped，BUILD SUCCESS；SideEffectArchitectureTest 仍保留既有精确旁路清单 | 旧 Workflow/Mission、P1 PolicySet、AgentMailbox/非结构化 A2A、旧 Tool/Process/MCP/Browser/Remote 仍未全量 canonical；真实 Provider cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN` |

本轮从 `PermissionApprovalRoutes` 删除 `MissionManager` 审批请求/解决双写；缺少 canonical `ApprovalService` 时旧 transport 只能 DENY。下一条原子工单是 `P2-10-POLICY-CANONICAL-FIRST-01`，只迁移 `ControlPlaneApiV1Routes#createPolicy`，不扩大到其他 Policy/Memory/Agent 路径。完整入口矩阵见 [`P2-10_LEGACY_ENTRY_INVENTORY.md`](P2-10_LEGACY_ENTRY_INVENTORY.md)。

## P2-09-LEGACY-MISSION-01 Legacy Mission 单入口 canonical 迁移切片（2026-08-25 15:23:24 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-09-LEGACY-MISSION-01 | PARTIAL（Legacy Mission 一个边界完成；全量迁移未完成） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyMissionRouteAdapter.java`; `LegacyMissionCanonicalImporter.java`; `LegacyMissionMigrationRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/LegacyMissionMigrations.java`; `ControlPlaneMigrations.java`; `MissionApplicationService.java`; 新增 `LegacyMissionRouteAdapterTest.java`; `LegacyMissionCanonicalImporterTest.java`; 更新 v20 migration 版本断言；`docs/implementation/P2-09_LEGACY_MISSION_CANONICAL_MIGRATION.md` | Java 21 下 `mvn '-Dtest=LegacyMissionRouteAdapterTest,LegacyMissionCanonicalImporterTest,LegacyMissionAdapterTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,LegacyControlPlaneApiAdapterTest' test`：15 tests，0 failure/error/skipped，BUILD SUCCESS（15:23:24）；`mvn -DskipTests compile`：BUILD SUCCESS（15:19:44）；`git diff --check`：收尾无 whitespace error | 旧 Mission 读取兼容仍存在；`LegacyMissionGateway` 等旧调用方尚未全部改为 canonical importer。Policy/Approval/AgentMailbox 仍是后续切片；迁移本身没有 Tool Action，故不能伪造 Action Evidence，当前以 Timeline/Outbox/marker 反查。阶段 2出口仍不能 PASS。 |

本轮将旧 Mission 路由 mutation 改为 fail-closed；显式 importer 只用稳定 ID、关系校验和源引用写 canonical Mission/Plan/确认事件，v20 marker 使重复导入幂等且不复制/移动旧 JSON。测试中的 SQLite、Clock、Publisher 是离线替身，旧 JSON、canonical repository、migration 和 application service 是真实实现。完整边界见 [`P2-09_LEGACY_MISSION_CANONICAL_MIGRATION.md`](P2-09_LEGACY_MISSION_CANONICAL_MIGRATION.md)。

## P2-10-POLICY-CANONICAL-FIRST-01（2026-08-25 22:50:52 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-POLICY-CANONICAL-FIRST-01 | PASS（`createPolicy` 单入口原子切片；阶段 2仍 PARTIAL） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java`; `PolicyVersionApplicationService.java`; `PolicyVersionRepository.java`; `ResourceSpaceRepository.java`; `ControlPlaneApiV1RoutesArchitectureTest.java`; `PolicyCanonicalFirstRouteTest.java`; 新增 `PolicyCanonicalProjectionTransactionTest.java`; `docs/implementation/P2-10_POLICY_CANONICAL_FIRST.md` | Java 21：`PolicyCanonicalProjectionTransactionTest`、canonical/API/契约/架构组合共 47 tests，0 failure/error/skipped，BUILD SUCCESS（22:50:52）；包含运行时投影异常与连接中断回滚断言；`mvn -DskipTests compile` 已通过；`git diff --check` 无输出 | 其他 P1 PolicySet writer、Legacy Mission/Workflow/AgentMailbox/A2A/旧副作用入口未迁移；提交后事件补发、真实 Provider cost/budget、自动恢复和跨进程执行仍 NOT_PROVEN |

## P2-10 原子迁移切片（2026-08-25 22:39:45 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-POLICY-ATOMICITY-01 | PASS | 2026-08-25 | `PolicyVersionApplicationService.java`; `PolicyVersionRepository.java`; `ResourceSpaceRepository.java`; `ControlPlaneApiV1Routes.java`; `ControlPlaneApiV1RoutesArchitectureTest.java`; `PolicyCanonicalProjectionTransactionTest.java` | `mvn '-Dtest=PolicyCanonicalProjectionTransactionTest,PolicyCanonicalFirstRouteTest,ControlPlaneApiV1RoutesArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,PolicyVersionApplicationServiceTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,ControlPlaneNodeRouteTest,CleanLocalStartupTest,LegacyControlPlaneApiAdapterTest,SideEffectArchitectureTest' test`：47 tests，0 failure/error/skipped，BUILD SUCCESS（22:50:52）；Maven JVM Java 21.0.9；`git diff --check` 无输出 | 仅 `createPolicy` 入口共享事务；其他 P1 PolicySet writer 未迁移；提交后 EventBus 通知失败的补发和真实磁盘耗尽仍另行处理 |
| P2-10-LEGACY-MISSION-GATEWAY-01 | PASS（仅 `ensureForRun`） | 2026-08-25 | `MissionApplicationService.java`; `MissionGateway.java`; `LegacyMissionGateway.java`; `LegacyMissionGatewayCanonicalTest.java`; `LegacyMissionGatewayArchitectureTest.java` | `mvn '-Dtest=LegacyMissionGatewayCanonicalTest,LegacyMissionGatewayArchitectureTest,MissionApplicationServiceTest,LegacyMissionCanonicalImporterTest,ExecutorRunCoordinatorTest' test`：16 tests，0 failure/error/skipped，BUILD SUCCESS；同一组合包含真实临时 SQLite/legacy fixture | `observeRun`/`accept` 仍是 deprecated compatibility projection；Legacy Workflow、AgentMailbox、A2A、Process/MCP/Browser/Remote 等其他入口未迁移；阶段 2仍不可 PASS |

本切片在 `createPolicy` 中先执行只读组织/资源校验和投影冲突检查，再幂等导入 immutable、PUBLISHED `PolicyVersion`，最后写 P1 projection。重复请求不增加任何行；跨组织资源、版本缺口和投影冲突均在 canonical 写入前拒绝。Run 创建仍必须绑定 canonical `PolicyVersionBinding`，测试通过 `findRunBinding(runId)` 反查同一策略版本。完整边界见 [`P2-10_POLICY_CANONICAL_FIRST.md`](P2-10_POLICY_CANONICAL_FIRST.md)。

## P2-10-LEGACY-MISSION-OBSERVATION-01（2026-08-25 23:26:53 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-LEGACY-MISSION-OBSERVATION-01 | PASS（`observeRun/accept` 单入口切片；阶段 2仍 PARTIAL） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/MissionApplicationService.java`; `MissionPlanRepository.java`; `SqliteRunControlJournal.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyMissionGateway.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/LegacyMissionGatewayCanonicalTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21 定向回归：11 tests，0 failure/error/skipped，BUILD SUCCESS（23:22:11）；阶段 2相关回归：49 tests，0 failure/error/skipped，BUILD SUCCESS（23:26:53）；`mvn -DskipTests compile` BUILD SUCCESS（23:18:11） | WorkflowEngine/iCAN 仍直接使用旧 MissionManager；其他 P1 PolicySet writer、AgentMailbox/A2A/旧副作用入口未迁移；提交后 EventBus 失败的 outbox 补发、真实 Provider cost/budget、自动恢复和跨进程执行仍 NOT_PROVEN |

该切片以 `runId + traceId` 生成稳定事实 ID；重复 observation/accept 幂等，摘要/状态冲突拒绝。Canonical
Run Timeline、transactional outbox、derived status、Evidence 和 Mission completion 在一个 SQLite 事务内写入；
提交后的 publisher 失败保留 durable outbox，补发另立任务。Deprecated `MissionManager` 构造器只保留源兼容，
命令 fail-closed。测试使用真实 SQLite/migration/repository；固定 Clock、临时目录和本地 publisher 仅是离线测试替身。
下一张可执行任务为 `P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01`，范围限定为 `TeamRegistry#dispatch` 的一个结构化消息边界。

## P2-10-POLICY-BINDING-ATOMICITY-01 与 P2-10-EVENT-OUTBOX-DISPATCH-01（2026-08-25 23:52:39 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-POLICY-BINDING-ATOMICITY-01 | PASS（`createPolicyBinding` 单入口切片；阶段 2仍 PARTIAL） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java`; `PolicyVersionApplicationService.java`; `PolicyVersionRepository.java`; `ResourceSpaceRepository.java`; `ResourceSpaceApplicationService.java`; `PolicyCanonicalProjectionTransactionTest.java`; `PolicyCanonicalFirstRouteTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：9 tests，0 failure/error/skipped，BUILD SUCCESS（23:47:08）；覆盖 projection failure rollback、canonical/P1 一致幂等、HTTP retry 200、Run policy binding 反查 | `ControlPlaneApiV1AdvancedRoutes`/其他 P1 PolicySet writer、旧 Mission/AgentMailbox/A2A/副作用入口仍未全量迁移；真实 Provider cost/budget、自动恢复和跨进程执行仍 NOT_PROVEN |
| P2-10-EVENT-OUTBOX-DISPATCH-01 | PASS（显式 drain；未自动装配） | 2026-08-25 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ControlPlaneOutboxDispatcher.java`; `SqliteRunControlJournal.java`; 新增 `ControlPlaneOutboxDispatcherTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：`mvn '-Dtest=ControlPlaneOutboxDispatcherTest' test`：2 tests，0 failure/error/skipped，BUILD SUCCESS（23:52:39）；随后阶段 2相关组合回归 53 tests，0 failure/error/skipped，BUILD SUCCESS（23:56:28）；PENDING/FAILED、异常重试、DUPLICATE ack 和 attempt_count 证据 | 旧 publisher 尚未全部在即时发布成功后标记 outbox PUBLISHED；进程崩溃窗口仍允许 eventId redelivery，消费者必须幂等；本切片未启动后台线程或宣称真实跨进程 dispatcher |

Policy binding 使用真实 canonical/P1 repositories 和单一 SQLite transaction；outbox drain 使用真实 migration、
timeline/outbox 表和本地 publisher 故障注入。固定 Clock、临时目录和 publisher/stub 仅为离线测试替身。下一张
可执行任务为 `P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01`，只处理 `TeamRegistry#dispatch` 的一个结构化消息边界。

## P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01 与 SEND-TOOL-01（2026-08-26）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01 | PASS（canonical A2A/TeamRegistry 单边界） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamRegistryMessageGateway.java`; `StructuredA2aMessageIngress.java`; `CanonicalTeamRegistryMessageGatewayTest.java`; `P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：消息/A2A/gateway 目标命令 19 tests，0 failure/error/skipped，BUILD SUCCESS（00:07:19） | 只收口 canonical A2A ingress 的单向旧投影；TeamManager、HandoffTool、WorkflowEngine、FileMailboxBackend、A2aFederation 非结构化入口仍未迁移，真实 A2A/Provider/跨进程执行仍 NOT_PROVEN |
| P2-10-AGENT-MESSAGE-SEND-TOOL-01 | PASS（SendMessageTool 单入口；旧默认上下文安全拒绝） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `ToolContext.java`; `SendMessageTool.java`; `CanonicalToolMessageSender.java`; `SendMessageToolCanonicalBoundaryTest.java`; `P2-10_LEGACY_ENTRY_INVENTORY.md` | `mvn '-Dtest=SendMessageToolCanonicalBoundaryTest' test`：5 tests，0 failure/error/skipped，BUILD SUCCESS（07:58:41）；消息/QueryEngine/权限/Mission/副作用合并回归：52 tests，0 failure/error/skipped，BUILD SUCCESS（08:01:57）；SideEffectArchitectureTest 仍通过精确 allowlist | SendMessageTool 需要调用方注入完整 canonical context；默认旧 ToolContext 现在 DENY，不能冒充功能已迁移。HandoffTool、TeamManager、FileMailbox、WorkflowEngine 和旧 A2A 仍 NOT_PROVEN；真实 Provider cost/budget、自动恢复、跨进程继续执行仍 NOT_PROVEN |

本轮 `ToolMessageContext` 只允许显式稳定 ID、Run/Organization/Plan/AgentInstance、sequence、correlation 和
canonical sender；`SendMessageTool` 不再直接构造/投递 `MailMessage` 或使用 TeamRegistry。真实组合
`CanonicalToolMessageSender` 先调用 canonical message service，再经 gateway 单向投影；单元测试中的 sender、
dispatcher、固定时间和临时数据库仅为离线替身。`SideEffectArchitectureTest` 的既有精确旁路清单没有被扩大，
因此本轮没有把兼容投影错误标成新的未治理旁路。

下一张可立即执行的原子工单：`P2-10-AGENT-MESSAGE-HANDOFF-01`，只迁移 `HandoffTool#call`，复用
`ToolMessageContext` 构造带 acceptance/Capability/Resource Scope/Delegation/TTL 的 `TASK_HANDOFF`
Envelope；缺失上下文或过期 Lease fail-closed，成功后才允许旧 mailbox 单向投影。

## P2-10-AGENT-MESSAGE-HANDOFF-01（2026-08-26）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-AGENT-MESSAGE-HANDOFF-01 | PASS（HandoffTool 单入口；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `HandoffTool.java`; 新增 `HandoffToolCanonicalBoundaryTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：handoff/send 目标 10 tests，0 failure/error/skipped，BUILD SUCCESS（08:06:56）；消息/权限/Mission/QueryEngine/副作用合并回归 57 tests，0 failure/error/skipped，BUILD SUCCESS（08:07:20） | 只收口 HandoffTool；TeamManager、WorkflowEngine、FileMailboxBackend、SecurityAuditorAgent、HeartbeatScheduler 和非结构化 A2A 仍未迁移；真实 Provider cost/budget、自动恢复、跨进程执行仍 NOT_PROVEN |

本轮为 `ToolMessageContext` 增加显式 `HandoffScope`，由调用方提供 acceptance、input refs、Capability、
Resource Scope 和 expiresAt；`HandoffTool` 的 reason/context 只保留为调用输入，不得替代授权字段。缺少
canonical context/delegation、过期 TTL、源身份不匹配和非稳定目标均 fail-closed；`TASK_HANDOFF` 先经
canonical sender，只有 SENT/重复才允许旧 mailbox 单向投影。测试 sender 是离线替身，真实 `AgentMessageService`
和 gateway 组合代码未连接真实 Provider。

下一条可立即执行原子工单：`P2-10-AGENT-MESSAGE-TEAM-TOOL-01`，只处理实际生产调用方
`TeamTool#handleSendMessage`；不得把不存在的 `TeamManager#sendTask` 当作入口。

## P2-10-AGENT-MESSAGE-TEAM-TOOL-01（2026-08-26 08:13:45 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-AGENT-MESSAGE-TEAM-TOOL-01 | PASS（TeamTool send_message 单入口；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/operator/tools/TeamTool.java`; `neuron-java/src/test/java/com/ouisani/aios/operator/tools/TeamToolCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：定向 27 tests，0 failure/error/skipped，BUILD SUCCESS（08:13:14）；消息/权限/Mission/QueryEngine/副作用合并 60 tests，0 failure/error/skipped，BUILD SUCCESS（08:13:36）；`mvn -DskipTests compile` BUILD SUCCESS（08:13:45）；新增旁路只登记精确 `TeamTool#handleSendMessage`，未使用包通配 | TeamManager 的 `task_create` 指定 assignee、delete/shutdown、WorkflowEngine、FileMailboxBackend、SecurityAuditorAgent、HeartbeatScheduler 和非结构化 A2A 仍未迁移；真实 Provider cost/budget、事件跨进程补发、自动恢复和跨进程执行仍 `NOT_PROVEN` |

`TeamTool#handleSendMessage` 现在复用 `SendMessageTool` 的 canonical 边界。没有显式消息上下文时返回
`MESSAGE_CONTEXT_MISSING`；广播返回 `MESSAGE_BROADCAST_SCOPE_MISSING`；只有 canonical sender 返回 SENT 或
DUPLICATE 才报告成功。TeamManager 其它行为保持兼容，未在本轮扩大迁移范围。测试 sender、临时消息和旧
mailbox 是故障注入替身，不是外部 Agent/Provider 证据。

下一张可立即执行原子工单：`P2-10-AGENT-MESSAGE-TEAM-TASK-CREATE-01`，只迁移实际的
`TeamTool#handleTaskCreate` → `TeamManager#createTask` 指定 assignee 投递；先固定任务描述、幂等关联和
canonical `TASK_HANDOFF` 的失败语义，再处理旧 mailbox 投影。

## P2-10-AGENT-MESSAGE-TEAM-TASK-CREATE-01（2026-08-26 08:25:14 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-AGENT-MESSAGE-TEAM-TASK-CREATE-01 | PASS（指定 assignee 的 task_create 单入口；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/message/TaskHandoffPayload.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AgentMessageCodec.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/TeamTool.java`; `neuron-java/src/test/java/com/ouisani/aios/operator/tools/TeamToolCanonicalBoundaryTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：task/message 12 tests，0 failure/error/skipped，BUILD SUCCESS（08:21:32）；边界/消息/权限合并 18 tests，0 failure/error/skipped，BUILD SUCCESS（08:25:14）；消息/权限/Mission/QueryEngine/副作用合并 64 tests，0 failure/error/skipped，BUILD SUCCESS（08:26:07）；`mvn -DskipTests compile` BUILD SUCCESS（08:26:17） | 无 assignee 的旧 task-list、TeamManager delete/shutdown/status/update、WorkflowEngine、FileMailboxBackend、SecurityAuditorAgent、HeartbeatScheduler 和非结构化 A2A 仍未迁移；真实 Provider cost/budget、事件跨进程补发、自动恢复和跨进程执行仍 `NOT_PROVEN` |

指定 assignee 的任务不再由新 TeamTool 分支直接投递 `MailMessage`。canonical sender 失败会在任务写入前
拒绝；messageId 派生稳定 taskId，重复调用返回既有任务。`TaskHandoffPayload` 新增可选结构化
`taskDescription` 并保持既有五参数构造兼容；无 assignee 路径仍明确标为 legacy，因为本轮只迁移消息投递，
没有重写 TeamManager 的完整任务生命周期。测试使用本地 sender/TeamManager 内存 fixture，不是外部
Provider 或跨进程证据。

下一张可立即执行原子工单：`P2-10-AGENT-MESSAGE-TEAM-TASK-LIFECYCLE-01`，只处理
`TeamTool#handleTaskUpdate` 触发的任务完成/状态通知边界，先确定结构化 `RESULT/CONTROL` Envelope、状态
幂等和旧 EventBus 投影，再改该入口。

## P2-10-A2A-LEGACY-LOCAL-DENY-01（2026-08-26 08:30:54 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-LEGACY-LOCAL-DENY-01 | PASS（非结构化本地 A2A 默认 DENY；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationLegacyBoundaryTest.java`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：A2A/消息/架构定向 14 tests，0 failure/error/skipped，BUILD SUCCESS（08:30:54）；A2A/TeamTool/消息/权限/Mission/QueryEngine/副作用合并 67 tests，0 failure/error/skipped，BUILD SUCCESS（08:31:47）；`mvn -DskipTests compile` BUILD SUCCESS（08:31:57） | 远程 `sendOverHttp`、非结构化远端回调、FileMailboxBackend、WorkflowEngine、SecurityAuditorAgent、HeartbeatScheduler 和其它旧 A2A 仍未迁移；真实 Provider cost/budget、事件跨进程补发、自动恢复和跨进程执行仍 `NOT_PROVEN` |

`A2aFederation` 的 canonical ingress 仍优先处理结构化 Envelope；非结构化 `TASK_DELEGATE/BROADCAST` 默认
不会进入 `TeamRegistry`，只有显式 `configureLegacyA2aCompatibility(true)` 的兼容组合才开启旧本地桥接。
测试用临时匿名 Agent 观察 Mailbox 是否收到消息，属于离线安全边界证明，不是外部 A2A 或 Provider 证明。

下一张可立即执行原子工单：`P2-10-A2A-REMOTE-INGRESS-01`，只处理 `A2aFederation#sendOverHttp` 的
远程发送/回调边界，先补身份、runId、eventId、schemaVersion、超时和重试的 fail-closed 测试。

## P3-01-RESTART-BOUNDARY-01（2026-08-26 11:40:33 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-01-RESTART-BOUNDARY-01 | PASS（重启边界安全切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunRecoveryMigrations.java`; `ControlPlaneMigrations.java`; `SqliteRunControlJournal.java`; `PolicyDecisionRepository.java`; `ApprovalService.java`; `ControlPlaneGatewayComposition.java`; `RunRestartRecoveryBoundaryTest.java`; `MissionApplicationServiceTest.java`; `docs/implementation/P3-01_RESTART_BOUNDARY.md` | Java 21：单切片 1 test，0 failure/error/skipped，BUILD SUCCESS（11:38:13）；恢复/审批/Local Alpha/启动/迁移组合 36 tests，0 failure/error/skipped，BUILD SUCCESS（11:40:33）；`mvn -DskipTests compile` BUILD SUCCESS（11:35:08）；`git diff --check` 无输出 | Checkpoint/Resume、跨进程执行、自动替换、限流恢复、真实 Provider 成本、旧 Workflow/Continuation JSON 和全量 legacy/副作用迁移仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本切片新增 v21 `run_recovery_boundaries`，启动边界只对非终态 Run 一次性写入稳定恢复事实：状态、`run.recovered` Timeline、transactional outbox 和 `RUN_RECOVERY` Evidence gap 在同一 SQLite 事务提交。组合启动先执行该边界，再构造 ApprovalService；PAUSED/INTERRUPTED Run 的 WAITING/ALLOW_ONCE 旧审批被撤销并保留可审计历史，不能跨进程消费。没有启动 Adapter、复用 Lease、自动 Resume 或后台线程。测试中的 Clock、临时 SQLite 和固定数据是离线替身；migration、repository、状态/审批/Evidence 逻辑为真实实现。

下一张可立即执行原子工单：`P3-02-CHECKPOINT-FACTS-01`，只为 canonical Run 增加不可变、带 checksum 的节点/Action 摘要 checkpoint 表和写入边界；先禁止副作用结果被标记为可重放，再处理显式人工 Resume。

## P3-02-CHECKPOINT-FACTS-01（2026-08-26 11:54:50 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-CHECKPOINT-FACTS-01 | PASS（不可重放摘要安全切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunCheckpointMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunCheckpoint.java`; `RunCheckpointRepository.java`; `RunControlJournal.java`; `InMemoryRunControlJournal.java`; `SqliteRunControlJournal.java`; `RunApplicationService.java`; `RunCheckpointRepositoryTest.java`; `RunApplicationServiceTest.java`; `docs/implementation/P3-02_CHECKPOINT_FACTS.md` | Java 21：checkpoint/Run 定向 9 tests，0 failure/error/skipped，BUILD SUCCESS（11:53:09）；恢复/审批/Local Alpha/启动/迁移组合 39 tests，0 failure/error/skipped，BUILD SUCCESS（11:54:50）；`git diff --check` 无输出 | 只记录不可变 checkpoint 摘要，未实现人工 Resume、重新授权、工具重放、跨进程 Lease 恢复或自动恢复；真实 Provider cost/budget、限流恢复、旧 canonical/legacy 全量迁移、副作用旁路仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本轮将 v22 `run_checkpoints` 加入顺序 migration。所有 checkpoint 都带作用域、节点结果、资源操作和
checksum；只有明确的成功只读操作可标记 `READ_ONLY_REUSABLE`，副作用和未知操作必须保留或重新授权。
checkpoint 与 Timeline/outbox/Evidence 通过 `SqliteRunControlJournal` 的同一事务写入，重复写入幂等，
checksum 篡改读取失败。临时 SQLite、固定 Clock、测试 Adapter 和 publisher 是离线测试替身；migration、
repository、事务和 fail-closed 校验是实际生产代码。没有宣称 Resume 或自动恢复已经存在。

下一张可立即执行原子工单：`P3-03-EXPLICIT-RESUME-RAUTH-01`，只增加人工 Resume 的显式重新授权门：
读取 checkpoint、重新验证 Run/Organization/Policy/Delegation/Approval，副作用 checkpoint 默认拒绝，
 不启动后台自动恢复、不复用旧 Lease。

## P3-03-EXPLICIT-RESUME-RAUTH-01（2026-08-26 12:17:54 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-03-EXPLICIT-RESUME-RAUTH-01 | PASS（人工 Resume 重新授权门；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeAuthorizationMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeAuthorization.java`; `RunResumeAuthorizationRepository.java`; `RunCheckpointRepository.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `RunResumeAuthorizationService.java`; `ControlPlaneEvent.java`; `ControlPlaneGatewayComposition.java`; `RunResumeAuthorizationServiceTest.java`; `docs/implementation/P3-03_EXPLICIT_RESUME_RAUTH.md` | Java 21：授权定向 3 tests，0 failure/error/skipped，BUILD SUCCESS（12:11:22）；授权/恢复/审批/Local Alpha/启动/迁移组合 46 tests，0 failure/error/skipped，BUILD SUCCESS（12:13:50）；事件/架构/迁移组合 12 tests，0 failure/error/skipped，BUILD SUCCESS（12:14:17）；组合启动复验 6 tests，0 failure/error/skipped，BUILD SUCCESS（12:17:54）；`git diff --check` 无输出 | 只建立授权事实，不执行 Resume、不签发新 Lease、不消费 Approval、不重放 Action；跨进程 Lease、限流恢复、真实 Provider cost/budget、legacy 全量迁移、P0-11 剩余副作用旁路和阶段 3出口仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本轮新增 v23 `run_resume_authorizations`，把人工 Resume 的安全前置条件固化为不可变、可校验的
SQLite 事实。授权服务要求 Run 为 PAUSED/INTERRUPTED，checkpoint 必须是成功的只读可复用摘要，
并重新验证精确 Policy/ResourceSpace、完整 Delegation 链、身份和同一 digest 的 ALLOW_ONCE
Approval/PolicyDecision。授权事件、Evidence、Timeline/outbox 与授权事实同一事务写入；重复请求
幂等，跨组织、digest 变化、过期/撤销委派、过期/未知审批和副作用 checkpoint 均拒绝。真实生产
代码使用临时 SQLite 进行了集成验证；Clock、publisher、测试 Agent/Tool 是离线测试替身，未宣称
真实 Provider 或跨进程执行已通过。

下一张可立即执行原子工单：`P3-04-RESUME-LEASE-ISSUANCE-01`，只在已授权的只读 checkpoint 上签发
新的、一次性的 AgentInstance/Lease 并验证旧 Lease/Approval 不复用；不得在同一工单加入副作用重放、
自动恢复或跨进程调度。

## P3-04-RESUME-LEASE-ISSUANCE-01（2026-08-26 12:35:02 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-04-RESUME-LEASE-ISSUANCE-01 | PASS（重新授权后的新 Lease 事实；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeLeaseMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLease.java`; `RunResumeLeaseRepository.java`; `RunResumeLeaseService.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `ControlPlaneEvent.java`; `ControlPlaneGatewayComposition.java`; `RunResumeLeaseServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-04_RESUME_LEASE_ISSUANCE.md` | Java 21：Lease 定向 3 tests，0 failure/error/skipped，BUILD SUCCESS（12:35:02）；授权/Lease/事件/架构/迁移/启动/Mission/Organization 组合 29 tests，0 failure/error/skipped，BUILD SUCCESS（12:33:40）；`mvn -DskipTests compile` BUILD SUCCESS（12:35:42） | Lease 尚未接入 Adapter 消费、Run 节点替换或自动恢复；旧 AssignmentLease 全量持久化、跨进程旧回调拒绝、限流/失联续租、真实 Provider cost/budget、工具重放、Checkpoint/Resume 完整生命周期和 legacy 全量迁移仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本轮将 Resume authorization 后的重新签发边界固化为 v24 `run_resume_leases`。服务要求旧 Run/Checkpoint/
Authorization 绑定仍有效，Assignment 属于同一 Organization/Profile/Role，Executor 当前 AVAILABLE
且声明精确 Capability/operation；新 AgentInstance、AssignmentLease、Timeline/outbox/Evidence
同一事务提交。重复 authorization 只返回同一 Lease，冲突、新旧身份复用、跨组织 Assignment、Executor
不可用和 TTL 越界均拒绝。这个切片没有启动 Adapter、消费 Approval、改变 Run 状态或重放副作用。

下一张可立即执行原子工单：`P3-05-RESUME-LEASE-CONSUME-ONCE-01`，只增加新 Resume Lease 的持久
消费/撤销一次性门和旧回调拒绝，不启动真实工具；完成后再接 RunApplicationService 的只读节点续接。

## P3-05-RESUME-LEASE-CONSUME-ONCE-01（2026-08-26 12:52:47 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-05-RESUME-LEASE-CONSUME-ONCE-01 | PASS（Resume Lease 一次性消费/回调门；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeLeaseConsumptionMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLease.java`; `RunResumeLeaseConsumption.java`; `RunResumeLeaseRepository.java`; `RunResumeLeaseConsumptionService.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `ControlPlaneEvent.java`; `ControlPlaneGatewayComposition.java`; `RunResumeLeaseConsumptionServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-05_RESUME_LEASE_CONSUME_ONCE.md` | Java 21：定向 2 tests，0 failure/error/skipped，BUILD SUCCESS（12:51:14）；授权/Lease/消费/事件/架构/迁移/启动/Mission/Organization 组合 31 tests，0 failure/error/skipped，BUILD SUCCESS（12:52:47） | 只建立消费事实与 Runtime callback guard，尚未调用 Adapter、Tool 或 WorkflowEngine，未实现节点续接/副作用重放；旧 AssignmentLease/Runtime 入口、跨进程回调、限流/失联恢复、真实 Provider cost/budget、自动恢复、Checkpoint/Resume 完整生命周期和 P0-11 剩余旁路仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本轮新增 v25 `run_resume_lease_consumptions`。`RunResumeLeaseConsumptionService` 只接受作用域、
Authorization、AgentInstance、AssignmentLease、digest 和 TTL 完全匹配的 `ISSUED` Lease；Journal 在同一
SQLite 事务中写入 `RUN_RESUME_LEASE_CONSUMED` Timeline、transactional outbox、Evidence，更新 Lease
为 `CONSUMED` 并保存消费事实。相同请求幂等，冲突、过期、撤销、旧身份和旧 Assignment 均拒绝；测试使用
真实 migration/repository/journal/事务与临时 SQLite，固定 Clock、publisher 和测试身份是离线替身，没有公网、
真实 LLM、Provider 或用户数据。

下一张可立即执行原子工单：`P3-06-RUNTIME-RESUME-CALLBACK-BIND-01`，只把消费/回调门接到只读 Runtime
callback boundary；不得在同一切片加入副作用重放或自动恢复。

## P3-06-RUNTIME-RESUME-CALLBACK-BIND-01（2026-08-26 12:59:22 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-06-RUNTIME-RESUME-CALLBACK-BIND-01 | PASS（只读 Runtime Resume callback admission；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeRuntimeCallbackBoundary.java`; `ControlPlaneGatewayComposition.java`; `RunResumeLeaseConsumptionServiceTest.java`; `docs/implementation/P3-06_RUNTIME_RESUME_CALLBACK_BIND.md` | Java 21：Resume Lease consumption/boundary 定向 3 tests，0 failure/error/skipped，BUILD SUCCESS（12:58:51）；授权/Lease/消费/事件/架构/迁移/启动/Mission/Organization 组合 32 tests，0 failure/error/skipped，BUILD SUCCESS（12:59:22） | 只读 admission 尚未连接 Adapter resume、节点推进或 Result 写回；副作用重放、自动恢复、跨进程 Lease/回调、限流/失联恢复、真实 Provider cost/budget、Checkpoint/Resume 完整生命周期和 P0-11 剩余旁路仍 `NOT_PROVEN`；阶段 2仍 `PARTIAL` |

本轮新增 `RunResumeRuntimeCallbackBoundary`。它在一次性消费前重新从 SQLite 验证授权仍有效、
Checkpoint 仍为 `READ_ONLY_REUSABLE`、Lease/digest/作用域一致；通过后调用已有消费服务，精确重试
返回 `IDEMPOTENT`，旧身份或冲突命令拒绝。结果仅是只读 continuation 的 admission 事实，不调用
Adapter、Tool 或 WorkflowEngine。测试使用真实 migration/repository/journal/事务和临时 SQLite，
固定 Clock、publisher 及测试身份是离线替身。

下一张可立即执行原子工单：`P3-07-READONLY-RESUME-RESULT-FACT-01`，只写入已通过 admission
的只读 Result 事实并保证重复幂等；不得加入副作用重放、自动恢复或跨进程 worker。

## P3-05-SAFETY-APPROVAL-REVALIDATION-01（2026-08-26 13:07:45 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-05-SAFETY-APPROVAL-REVALIDATION-01 | PASS（消费事务安全跟进；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseRepository.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `docs/implementation/P3-05_RESUME_LEASE_CONSUME_ONCE.md` | Java 21：5 tests，0 failure/error/skipped，BUILD SUCCESS（13:07:45）；覆盖 Lease 签发后 Approval 撤销/过期，消费和 Lease 均不改变 | Adapter Resume、跨进程 worker、限流/失联恢复、自动恢复、真实 Provider cost/budget、P0-11 剩余旁路仍 `NOT_PROVEN` |

## P3-07-READONLY-RESUME-RESULT-FACT-01（2026-08-26 13:25:29 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-READONLY-RESUME-RESULT-FACT-01 | PASS（只读 Result 事实与 Evidence 反查；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeResultMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeResultFact.java`; `RunResumeResultRepository.java`; `RunResumeResultService.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `ControlPlaneEvent.java`; `ControlPlaneGatewayComposition.java`; `RunResumeLeaseConsumptionServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-07_READONLY_RESUME_RESULT_FACT.md` | Java 21：Resume/Result 定向 8 tests，0 failure/error/skipped，BUILD SUCCESS（13:24:13）；授权/Lease/消费/Result/事件/架构/迁移/启动/Mission/Organization 组合 37 tests，0 failure/error/skipped，BUILD SUCCESS（13:25:29） | 结果仍是控制事实，不调用 Adapter、不推进 Node、不自动恢复；跨进程 Resume、限流/失联、真实 Provider cost/budget、完整 Checkpoint/Resume、P0-11 剩余旁路和阶段 3 出口仍 `NOT_PROVEN` |

本轮新增 v26 `run_resume_result_facts` 与只读 Result 写回服务。写入要求已消费的 Resume Lease、
完整 admission/Checkpoint checksum、只读 replayability、同 Organization/Run 的 Artifact 引用；
Journal 同一事务写 Timeline/outbox/Evidence/Result fact。Result 与 Lease 一对一，重复请求幂等，
缺失/跨作用域 Artifact 拒绝；正文不入库，已有但未验证的 Artifact 保留 `EVIDENCE_GAP`。

下一张可立即执行原子工单：`P3-08-READONLY-ADAPTER-BRIDGE-01`，只接入已通过 admission 的
只读 Adapter Resume 调用和失败证据；不得加入副作用重放或自动恢复。

## P3-08-READONLY-ADAPTER-BRIDGE-01（2026-08-26 13:37:32 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-08-READONLY-ADAPTER-BRIDGE-01 | PASS（显式只读 Adapter Resume 调用边界；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/adapter/AgentAdapter.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeAdapterBridge.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/adapter/FakeAgentAdapter.java`; `docs/implementation/P3-08_READONLY_ADAPTER_BRIDGE.md` | Java 21：Resume/Result/Adapter bridge 定向 10 tests，0 failure/error/skipped，BUILD SUCCESS（13:36:37）；授权/Lease/消费/Result/事件/架构/迁移/启动/Mission/Organization 组合 39 tests，0 failure/error/skipped，BUILD SUCCESS（13:37:17）；`mvn -DskipTests compile` 与 `git diff --check` 通过（13:37:32） | 仅显式声明 `RESUME`+`READ_ONLY_RESUME`+`resume.read_only` 的 Adapter 可调用；Builtin/HTTP reference 尚未达到该证明。外部调用到 Result 写回之间仍无 durable dispatch/ack，跨进程 exactly-once、自动恢复、限流/失联、真实 Provider cost/budget、P0-11 剩余旁路和旧生命周期全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮新增显式只读 Adapter bridge：它复用已消费 Lease 的 idempotency key，二次沿用既有 admission，
只写 v26 Result/Evidence 事实，不推进 Run/Node、不执行副作用、不启动后台线程。未声明只读能力、旧
Lease、重复调用、作用域冲突和 Adapter 异常均拒绝或幂等；错误只保留结构化 code，不写异常正文。
测试中的 Adapter 是离线 fixture，不是生产 Provider。

下一张可立即执行原子工单：`P3-09-ADAPTER-DISPATCH-FACT-01`，先补 durable dispatch/ack 事实和
崩溃窗口测试，再考虑任何恢复编排；不得引入自动恢复或副作用重放。

## P3-09-ADAPTER-DISPATCH-FACT-01（2026-08-26 14:05:16 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-09-ADAPTER-DISPATCH-FACT-01 | PASS（只读 Adapter dispatch/ack 事实；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeAdapterDispatchMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeAdapterDispatchFact.java`; `RunResumeAdapterDispatchRepository.java`; `RunResumeAdapterDispatchService.java`; `RunResumeResultService.java`; `RunResumeAdapterBridge.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `ControlPlaneEvent.java`; `RunResumeLeaseConsumptionServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-09_ADAPTER_DISPATCH_FACT.md` | Java 21：dispatch/ack/崩溃窗口定向 12 tests，0 failure/error/skipped，BUILD SUCCESS（14:04:23）；授权/Lease/消费/dispatch/Result/事件/架构/迁移/启动/Mission/Organization 组合 41 tests，0 failure/error/skipped，BUILD SUCCESS（14:04:58）；`mvn -DskipTests compile` 与 `git diff --check` 通过（14:05:16） | 只读 Adapter 调用前已落 durable reservation；未确认 reservation 不会被并发调用者重复调用，但当前没有后台 reconciliation、外部 status/poll 或跨进程 exactly-once 证明。Builtin/HTTP/真实 Provider 的只读 Resume Conformance、自动恢复、限流/失联、真实 cost/budget、P0-11 剩余旁路和旧生命周期全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮把“外部调用已发出但 Result 未写回”的边界显式化：v27 reservation 在调用前进入 SQLite，
Result/Evidence 与 ACK 在同一 Journal 事务提交；重启/重复请求不会静默再次调用，待确认状态留给后续
显式 reconciliation。新增测试证明 Adapter 调用前 reservation 已存在、待确认 reservation fail-closed，
以及成功/失败结果和 dispatch 只各写一次。所有外部 Adapter 和运行数据仍未被测试替身伪装通过。

下一张可立即执行原子工单：`P3-10-EXPLICIT-DISPATCH-RECONCILIATION-01`，先增加人工触发的待确认
dispatch 查询/确认与审计，不做后台自动恢复或副作用重放。

## P3-10-EXPLICIT-DISPATCH-RECONCILIATION-01（2026-08-26 14:20:45 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-10-EXPLICIT-DISPATCH-RECONCILIATION-01 | PASS（人工 IN_DOUBT 处置边界；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeAdapterResolutionMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeAdapterDispatchResolutionFact.java`; `RunResumeAdapterDispatchResolutionRepository.java`; `RunResumeAdapterDispatchResolutionService.java`; `RunResumeAdapterBridge.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `ControlPlaneEvent.java`; `RunResumeLeaseConsumptionServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-10_EXPLICIT_DISPATCH_RECONCILIATION.md` | Java 21：定向 13 tests，0 failure/error/skipped，BUILD SUCCESS（14:19:14）；授权/Lease/消费/dispatch/Result/IN_DOUBT/事件/架构/迁移/启动/Mission/Organization 组合 42 tests，0 failure/error/skipped，BUILD SUCCESS（14:20:45）；`mvn -DskipTests compile` 与 `git diff --check` 通过 | `IN_DOUBT` 只冻结待核对事实，不证明外部结果；没有 status/poll、跨进程 exactly-once、自动重试或恢复。真实 Provider/成本预算、限流/失联、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |`

本轮新增 v28 人工处置事实。只能对同一 Organization/Run 中仍为 `DISPATCHED` 的 dispatch
标记 `IN_DOUBT`；Journal 同一事务写 Timeline/outbox/Evidence/resolution，Evidence 使用
`EVIDENCE_GAP`，原因脱敏。相同命令幂等，冲突、未知、已 ACK 和跨作用域请求拒绝。Bridge 在
调用前看到该事实即 fail-closed，不再次调用 Adapter、不推进 Run/Node、不启动后台恢复。

下一张可立即执行原子工单：`P3-11-DISPATCH-STATUS-QUERY-01`，只提供按 Organization/Run
查询待确认 dispatch 与 `IN_DOUBT` 证据的只读边界；不允许恢复调用、后台 worker 或副作用重放。

## P3-11-DISPATCH-STATUS-QUERY-01（2026-08-26 14:32:48 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-11-DISPATCH-STATUS-QUERY-01 | PASS（待确认 dispatch/Evidence 只读查询；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeAdapterDispatchRepository.java`; `RunResumeAdapterDispatchResolutionRepository.java`; `RunResumeDispatchQueryService.java`; `ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `RunResumeLeaseConsumptionServiceTest.java`; `RunControlRouteArchitectureTest.java`; `docs/implementation/P3-11_DISPATCH_STATUS_QUERY.md` | Java 21：查询/dispatch 定向 14 tests，0 failure/error/skipped，BUILD SUCCESS（14:29:53）；查询/路由架构 17 tests，0 failure/error/skipped，BUILD SUCCESS（14:31:25）；阶段 3局部组合 46 tests，0 failure/error/skipped，BUILD SUCCESS（14:32:17）；`mvn -DskipTests compile` 与 `git diff --check` 通过（14:32:48） | 查询只读，不确认外部结果、不重试、不恢复、不重放副作用；生产 Adapter 跨进程幂等、限流/失联、真实 Provider cost/budget、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |`

本轮把待核对外部 dispatch 暴露为按 Organization/Run 作用域的只读查询。默认只返回未 ACK
事实，`IN_DOUBT` 由真实 resolution 与真实 Evidence 反查；缺失 Evidence 显示 gap 而不补造 ID。
新增 `/api/v1/runs/{runId}/resume-dispatches` 仅认证、作用域校验、分页和 DTO 映射，不调用
Adapter 或改变 Lease/Run 状态。测试覆盖跨组织隔离、原因脱敏、重读和 Evidence 缺失。

下一张可立即执行原子工单：`P3-12-RESTART-RECONCILIATION-READMODEL-01`，只验证重启后
待确认 dispatch/resolution 仍能按 Organization/Run 读取，并固定 `INTERRUPTED`/`IN_DOUBT`
只读关系；不接自动继续或外部重试。

## P3-12-RESTART-RECONCILIATION-READMODEL-01（2026-08-26 14:37:32 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-12-RESTART-RECONCILIATION-READMODEL-01 | PASS（重启后 Run/dispatch 只读关系；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeDispatchQueryService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `ControlPlaneGatewayComposition.java`; `RunResumeAdapterDispatchRepository.java`; `RunResumeAdapterDispatchResolutionRepository.java`; `RunResumeLeaseConsumptionServiceTest.java`; `RunControlRouteArchitectureTest.java`; `docs/implementation/P3-12_RESTART_RECONCILIATION_READMODEL.md` | Java 21：查询/路由定向 17 tests，0 failure/error/skipped，BUILD SUCCESS（14:36:53）；阶段 3局部组合 46 tests，0 failure/error/skipped，BUILD SUCCESS（14:37:32）；`mvn -DskipTests compile` 与 `git diff --check` 通过（14:38:21） | 只读模型不自动继续、不重试、不重放副作用；跨进程 exactly-once、真实 Provider 失联/限流、成本预算、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |`

本轮将重启后的持久 Run 状态带入 dispatch 查询封套。测试先建立 `DISPATCHED` 与人工
`IN_DOUBT` 事实，再执行真实 `recoverAfterStartup()`；重新查询得到 `runStatus=INTERRUPTED`，
dispatch/resolution/Evidence 仍按同一 Organization/Run 关联且不触发 Adapter。API 仅提供只读
`DispatchPage`，跨组织/不存在 Run 不泄漏数据。

下一张可立即执行原子工单：`P3-13-RUN-INTERRUPTED-LEASE-INVALIDATION-01`，只增加重启时
旧 Assignment/Resume Lease 的统一查询与失效证明，确保旧回调/审批继续拒绝；不签发新 Lease，
不自动恢复。

## P3-13-RUN-INTERRUPTED-LEASE-INVALIDATION-01（2026-08-26 14:54:44 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-13-RUN-INTERRUPTED-LEASE-INVALIDATION-01 | PASS（重启后旧 Resume/Assignment Lease 失效与查询局部切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunResumeLeaseInvalidationMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseInvalidationFact.java`; `RunResumeLeaseInvalidationRepository.java`; `RunResumeLeaseRepository.java`; `RunResumeLeaseQueryService.java`; `SqliteRunControlJournal.java`; `RunResumeLeaseService.java`; `RunResumeLeaseConsumptionService.java`; `RunResumeRuntimeCallbackBoundary.java`; `RunResumeAdapterBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `MissionApplicationServiceTest.java`; `OrganizationApplicationServiceTest.java`; `docs/implementation/P3-13_RUN_INTERRUPTED_LEASE_INVALIDATION.md` | Java 21：Lease invalidation 定向 15 tests，0 failure/error/skipped，BUILD SUCCESS（14:52:39）；阶段 3 Resume/重启/事件/迁移/启动/Mission/Organization 组合 47 tests，0 failure/error/skipped，BUILD SUCCESS（14:54:27）；`mvn -DskipTests compile` 与 `git diff --check` 通过（14:54:44） | 不自动恢复、不签发新 Lease、不重放副作用；跨进程 exactly-once、真实 Provider 限流/失联、真实 cost/budget、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮新增 v29 失效事实与校验和。启动恢复在同一 SQLite 事务中把非终态 Run 的所有 `ISSUED`
Resume Lease 更新为 `REVOKED`，保存旧 Assignment Lease/AgentInstance/Authorization 关系和
`PROCESS_RESTART` 原因；重复启动幂等。`RunResumeLeaseQueryService` 提供只读关系查询，消费、
Runtime callback 和 Adapter bridge 在旧 Lease 路径统一返回结构化拒绝，不调用 Adapter。测试证明
重启后 Run=`INTERRUPTED`、Lease checksum 可验证、失效事实只有一条、旧消费/callback/admission
均为 0 次副作用；测试使用临时 SQLite 和离线 fixture，不代表真实 Provider 通过。

下一张可立即执行原子工单：`P3-14-RESTART-LEASE-INVALIDATION-API-01`，只读暴露 Lease 失效
关系给控制台并补跨组织 API 契约；不接自动恢复或副作用重放。

## P3-14-RESTART-LEASE-INVALIDATION-API-01（2026-08-26 14:59:08 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-14-RESTART-LEASE-INVALIDATION-API-01 | PASS（只读 Lease 失效关系 API 局部切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseQueryService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeLeaseDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/RunControlRouteArchitectureTest.java`; `RunControlRouteTest.java`; `docs/implementation/P3-14_RESTART_LEASE_INVALIDATION_API.md` | Java 21：API/Lease/重启定向 19 tests，0 failure/error/skipped，BUILD SUCCESS（14:58:21）；P3-13 的 15/47 组合回归仍为绿色（14:52:39/14:54:27）；`mvn -DskipTests compile` 与 `git diff --check` 通过（14:59:08） | API 只读；不恢复、不 ACK、不重试、不重放副作用；跨进程 exactly-once、外部 status/poll、真实 Provider 限流/失联、真实 cost/budget、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮为 P3-13 的持久失效事实增加了控制面只读出口 `GET /api/v1/runs/{runId}/resume-leases`。
查询返回 Run 状态与 Lease/Assignment/AgentInstance/Authorization 关系，并显示已验证的
`PROCESS_RESTART` 失效事实；路由复用现有会话和组织校验，不触发 Adapter 或任何写入。未知
Run、跨组织、路由架构、DTO 脱敏和重启事实由真实临时 SQLite 测试覆盖。

下一张可立即执行原子工单：`P3-15-RESTART-APPROVAL-LEASE-CROSSCHECK-01`，只读交叉展示
重启后 Approval/Lease 不能消费；不创建第二套 Approval 生命周期，不接自动恢复。

## P3-15-RESTART-APPROVAL-LEASE-CROSSCHECK-01（2026-08-26 15:04:01 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-15-RESTART-APPROVAL-LEASE-CROSSCHECK-01 | PASS（只读 Approval/Lease 交叉校验局部切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseQueryService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeLeaseDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/RunControlRouteArchitectureTest.java`; `docs/implementation/P3-15_RESTART_APPROVAL_LEASE_CROSSCHECK.md` | Java 21：Approval/Lease/重启/API 定向 19 tests，0 failure/error/skipped，BUILD SUCCESS（15:04:01）；`mvn -DskipTests compile` 通过（14:59:08；本轮代码由上述 testCompile 重新编译）；`git diff --check` 通过 | 只读交叉校验；不自动恢复、不 ACK、不重试、不重放副作用；跨进程 exactly-once、外部 status/poll、真实 Provider 限流/失联、真实 cost/budget、完整 Checkpoint/Resume、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮将 ApprovalRequest/PolicyDecision 与 Lease 的作用域和 digest 交叉检查接入既有 Lease
查询/API。v29 重启失效事实优先级最高，旧 Approval 即便仍暂存 `ALLOWED_ONCE` 也不会被标为
可消费；实际消费边界未改变为查询替身，仍由原事务校验拒绝。测试使用真实临时 SQLite 和离线
fixture，验证失效后的 `approvalCanConsume=false`、稳定拒绝原因和旧回调/Runtime admission
零副作用。

下一张可立即执行原子工单：`P3-16-RUN-RECOVERY-STATUS-POLL-PORT-01`，只冻结外部状态核对
port 和不确定结果 DTO；不得接入后台自动恢复。

## P3-16-RUN-RECOVERY-STATUS-POLL-PORT-01（2026-08-26 15:13:25 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-16-RUN-RECOVERY-STATUS-POLL-PORT-01 | PASS（只读外部状态观测 port 与不确定结果边界；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunExternalStatusPort.java`; `ManualExternalStatusQueryService.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `docs/implementation/P3-16_RUN_RECOVERY_STATUS_POLL_PORT.md` | Java 21：恢复 Lease/外部状态/API 定向 22 tests，0 failure/error/skipped，BUILD SUCCESS（15:13:25） | port 仅允许显式单次查询，不启动、不重试、不写状态；真实 HTTP/Provider 超时、限流、断流、跨进程 exactly-once、自动恢复、真实 cost/budget、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮冻结了 `RunExternalStatusPort` 与 `ManualExternalStatusQueryService`。服务先核对持久
dispatch 和 `PROCESS_RESTART` 失效事实，再最多调用一次外部 port；异常/空结果保持
`UNCERTAIN/UNKNOWN`，伪造身份返回结构化拒绝，确认结果只作为只读观测，不改变 dispatch、Run、
Lease、Approval 或 Evidence。新增回归使用临时 SQLite 和 Fake port，明确不等同于真实外部
Executor 证据。`CONFIRMED/FAILED` 的正常观测允许无 errorCode；不确定/拒绝结果仍强制有稳定
错误码。

下一张可立即执行原子工单：`P3-17-EXTERNAL-STATUS-PORT-ADAPTER-01`，只为一个本地 HTTP
reference Executor 实现连接/读取/总超时和有限显式调用边界；不得接入后台自动恢复或重放副作用。

## P3-17-EXTERNAL-STATUS-PORT-ADAPTER-01（2026-08-26 15:20:55 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-17-EXTERNAL-STATUS-PORT-ADAPTER-01 | PASS（本地 HTTP 外部状态观测适配器；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/HttpExternalStatusPort.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ManualExternalStatusQueryService.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/HttpExternalStatusPortTest.java`; `docs/implementation/P3-17_EXTERNAL_STATUS_HTTP_PORT.md` | Java 21：HTTP status/恢复 Lease 定向 24 tests，0 failure/error/skipped，BUILD SUCCESS（15:20:55） | 只提供显式查询；真实跨进程 exactly-once、真实 Provider/网络、限流后的调度策略、自动恢复、Checkpoint/Resume 完整闭环、真实 cost/budget、P0-11 剩余副作用旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮为 P3-16 port 增加了真实 JDK HTTP transport 边界：SecretRef header、无 URL token、身份/schema
校验、连接/读取/总超时、有限重试、401/403 fail-closed、畸形响应 UNKNOWN 和线程中断取消。
`ManualExternalStatusQueryService` 对 port 的 `REJECTED` 结果现在返回稳定拒绝，不会把拒绝当作
正常观测。HTTP 适配器不写控制面事实，不启动后台任务，也不触发恢复或动作重放；本轮仅证明
本地 stub 的协议与安全边界。

下一张可立即执行原子工单：`P3-18-EXTERNAL-STATUS-QUERY-API-01`，只把显式状态观测接入
现有控制面只读 API，并保持 UNKNOWN/REJECTED 和跨组织校验；不得增加自动轮询或恢复编排。

## P3-18-EXTERNAL-STATUS-QUERY-API-01（2026-08-26 15:29:37 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-18-EXTERNAL-STATUS-QUERY-API-01 | PASS（显式外部状态查询 API 局部切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ExternalStatusDtos.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ManualExternalStatusQueryService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `LocalAdapterComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/RunControlRouteArchitectureTest.java`; `RunControlRouteTest.java`; `docs/implementation/P3-18_EXTERNAL_STATUS_QUERY_API.md` | Java 21：API/HTTP status/Lease 重启定向 28 tests，0 failure/error/skipped，BUILD SUCCESS（15:29:37） | API 只在显式请求时查询；未挂载 port fail-closed，UNKNOWN/REJECTED 不放行；真实外部服务、跨进程 exactly-once、自动恢复/Checkpoint/Resume、真实 Provider 限流/失联、真实 cost/budget、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮把 P3-16/P3-17 的 status port 接到 `/api/v1`：现有 Session 和持久 Run/Organization
作用域先校验，随后由应用服务执行一次查询；没有配置 transport 时返回结构化 503，不会偷偷
回退到 Adapter 或 Registry。Local Alpha 的显式 HTTP endpoint 同时挂载 status transport；
关闭 composition 会关闭该 transport。DTO 不暴露异常正文、凭据或数据库对象，路由没有线程、
WorkflowEngine、Tool 或恢复编排。

下一张可立即执行原子工单：`P3-19-RESTART-EVIDENCE-CONTINUITY-01`，只补一次重启后
Resume/dispatch/Approval/Evidence 的端到端反查报告和缺失证据 gap；不得实现后台自动恢复。

## P3-19-RESTART-EVIDENCE-CONTINUITY-01（2026-08-26 15:33:34 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-19-RESTART-EVIDENCE-CONTINUITY-01 | PASS（Result/Evidence/Lease/Approval 重启反查局部切片；阶段 3未验收） | 2026-08-26 | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunResumeLeaseConsumptionServiceTest.java`; `docs/implementation/P3-19_RESTART_EVIDENCE_CONTINUITY.md` | Java 21：Result/Evidence/Restart 定向 19 tests，0 failure/error/skipped，BUILD SUCCESS（15:33:34） | 已消费 Result/Evidence 可跨重启读取且不重放；未确认外部结果仍为 EVIDENCE_GAP；跨进程 exactly-once、真实 Provider 失联/限流、自动恢复、完整 Checkpoint/Resume、真实 cost/budget、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍 `NOT_PROVEN`；阶段 3仍 `PARTIAL` |

本轮补齐了一个端到端持久反查证据：合法 Resume 消费写入 Result 后，真实启动恢复只把 Run
归一为 `INTERRUPTED`，不撤销已消费事实、不创建新 Lease、不重复写 Evidence。重启后 Result
checksum、Approval/PolicyDecision、Delegation、Action、Result 引用均保持一致，Evidence 仍
只有一条。该测试不声明外部执行成功；网络未知结果仍必须人工处理。

下一张可立即执行原子工单：`P3-20-RECOVERY-CHECKPOINT-REPLAYABILITY-01`，只审计并冻结
Checkpoint 的可重用性、Action digest 和资源/Policy 作用域，先补过期/跨 Run/摘要变化拒绝
测试；不得实现自动重放。

## P2-10-A2A-REMOTE-INGRESS-01（2026-08-26 19:37:19 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-REMOTE-INGRESS-01 | PASS（远程 A2A 发送/回调单入口切片；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aMessage.java`; `A2aFederation.java`; 新增 `A2aRemoteMessageValidator.java`; `A2aRemoteHttpTransport.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ManagementRoutes.java`; 新增 `A2aRemoteHttpTransportTest.java`; `A2aFederationRemoteIngressTest.java`; `A2aRemoteIngressArchitectureTest.java`; `SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：远程 A2A、结构化 ingress、旧本地 DENY、精确旁路组合 26 tests，0 failure/error/skipped，BUILD SUCCESS（19:37:19）；回环 HttpServer 覆盖成功、有限重试、401 不重试、超时、query credential 拒绝、schema/run/event/身份/重复/跨 Run/非结构化拒绝；`SideEffectArchitectureTest` 通过 | 只证明本地回环 stub 与结构化边界；远程节点注册/凭据的真实信任锚、真实外部 A2A、跨进程持久 event-id exactly-once、其余非结构化 A2A sender、FileMailbox/WorkflowEngine 全量迁移、真实 Provider cost/budget、自动恢复仍 `NOT_PROVEN`；阶段 2不能出口 | |

本轮将 `A2aFederation#sendOverHttp` 收敛为有界 HTTP transport，远程任务/结果/广播在入站和出站均要求
显式 schema、event、Run、node/Agent 身份，并由 `StructuredA2aMessageIngress` 先 canonical 持久边界、后
兼容 mailbox 单向投影。Heartbeat/status 保留为仅传输控制消息；非结构化 Agent payload 不会回退旧本地
TeamRegistry。没有把测试 stub 或默认拒绝误报为真实外部治理通过。

下一张可立即执行任务：为远程节点注册与 callback 增加真实凭据/信任锚和持久 event-id 去重边界，再逐个
迁移剩余非结构化 A2A sender；保持 `FileMailboxBackend` 与 `WorkflowEngine` 不在同一切片改写。

## P2-10-A2A-REMOTE-INGRESS-01 接线补充（2026-08-26 19:47:20 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-REMOTE-INGRESS-01 | PASS（默认服务组合已实际挂载 canonical ingress；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/SyscallServer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aRemoteIngressArchitectureTest.java` | `mvn '-Dtest=A2aRemoteHttpTransportTest,A2aFederationRemoteIngressTest,A2aRemoteIngressArchitectureTest,StructuredA2aMessageIngressTest,A2aFederationLegacyBoundaryTest,SideEffectArchitectureTest' test`：27 tests，0 failure/error/skipped，BUILD SUCCESS（2026-08-26 19:46:59）；`mvn -DskipTests compile`：BUILD SUCCESS（2026-08-26 19:47:20）；`git diff --check`：无输出 | 真实远程节点信任/凭据、跨进程持久 event-id exactly-once、其余非结构化 A2A sender、FileMailbox/WorkflowEngine 全量迁移、真实 Provider cost/budget、自动恢复仍 `NOT_PROVEN` | |

组合现在创建 `AgentMessageService`（委派链 + Artifact 引用授权 + EventBus 兼容发布），并由 `SyscallServer`
显式调用 `mountStructuredA2aIngress`；关闭时只清理仍属于该组合的 ingress，避免旧 server 误卸载新 server。
Memory 引用没有现成授权器时保持 DENY。该接线不等于远程身份已可信，也不把 A2A 远程叶子升级为
`GOVERNED`。

## P2-10-A2A-REMOTE-TRUST-EVENT-BOUNDARY-01（2026-08-26 20:07:12 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-REMOTE-TRUST-EVENT-BOUNDARY-01 | PASS（远程信任锚与跨进程 eventId 持久去重局部切片；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `A2aMessage.java`; `A2aNodeDescriptor.java`; 新增 `A2aTrustAnchorSigner.java`; 新增 `SqliteA2aRemoteBoundaryRepository.java`; 新增 `core/persistence/sqlite/A2aRemoteBoundaryMigrations.java`; `A2aRemoteHttpTransport.java`; `ManagementRoutes.java`; `ControlPlaneGatewayComposition.java`; `A2aRemoteIngressArchitectureTest.java`; 新增 `SqliteA2aRemoteBoundaryRepositoryTest.java`; 新增 `A2aFederationTrustBoundaryTest.java`; `A2aRemoteHttpTransportTest.java` | `mvn '-Dtest=SqliteA2aRemoteBoundaryRepositoryTest,A2aFederationTrustBoundaryTest,A2aRemoteHttpTransportTest,A2aFederationRemoteIngressTest,A2aRemoteIngressArchitectureTest,StructuredA2aMessageIngressTest,A2aFederationLegacyBoundaryTest,SideEffectArchitectureTest' test`：34 tests，0 failure/error/skipped，BUILD SUCCESS（20:06:11）；`mvn '-Dtest=CleanLocalStartupTest#cleanLocalProfileMigratesTempDatabaseServesHealthAndStops' test`：1 test，0 failure/error/skipped，BUILD SUCCESS（20:07:12）；`git diff --check`：无输出 | HMAC 目前使用 SecretRef 解析的本地密钥，不是跨机器 mTLS/公钥轮换；真实 Secret Manager、外部节点、所有旧 A2A sender、Provider 成本、自动恢复和完整 Checkpoint/Resume 仍 `NOT_PROVEN`；远程叶子仍不是 GovernedToolExecutor 证明 | 

本轮在启动组合中创建并加载持久远程边界；节点注册先保存 trust-anchor reference，HTTP 回调在
canonical ingress 前验证签名与作用域，SQLite event ledger 以 `PENDING/ACCEPTED/REJECTED` 提供
重启后 claim、同作用域重试、已处理去重和跨作用域冲突拒绝。旧的无签名 Java 直接回调方法只保留
进程内兼容用途，HTTP 路由不调用它；没有持久信任仓时，带信任锚的远程注册和安全 HTTP 入站均拒绝。
测试中的 Secret、节点和 HTTP server 都是临时离线 fixture，不是生产凭据或外部节点证明。

## P2-10-A2A-LEGACY-SENDER-01（2026-08-26 21:23:33 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-LEGACY-SENDER-01 | PASS（A2aFederation 远程 action sender canonical-only 局部切片；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aProtocol.java`; `A2aRemoteMessageValidator.java`; `A2aFederation.java`; 新增 `StructuredA2aRemoteSender.java`; `StructuredA2aMessageIngress.java`; `ControlPlaneGatewayComposition.java`; `A2aRemoteIngressArchitectureTest.java`; 新增 `StructuredA2aRemoteSenderTest.java`; `SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | 远程边界与 sender 套件 38 tests，0 failure/error/skipped，BUILD SUCCESS（21:22:29）；干净 local 启动/临时 SQLite/健康检查 1 test，0 failure/error/skipped，BUILD SUCCESS（21:22:57）；`mvn -DskipTests compile` BUILD SUCCESS（21:23:33）；`git diff --check` 无输出 | 旧 WorkflowEngine/TeamManager/SecurityAuditorAgent/FileMailbox sender 仍缺少可证明 canonical context；真实外部节点、Secret Manager、mTLS/key rotation、Provider cost、自动恢复和远程动作的完整 GovernedToolExecutor 证据仍 `NOT_PROVEN` | 

本轮将远程 action 出口收敛为 `AgentMessageEnvelope -> AgentMessageService -> event ledger claim ->
signed bounded HTTP`。旧 `A2aFederation#sendMessage(A2aMessage)` 对 action-bearing type fail-closed，
Heartbeat/status 保持控制消息兼容；跨进程重启后的已接受 event 在 claim 阶段直接 duplicate，不重新
canonical publish 或 HTTP。测试中的 canonical sender、Secret、节点和 server 均为离线/回环 fixture，
不是生产外部节点证明。

## P2-10-A2A-LEGACY-SENDER-02（2026-08-26 22:35:25 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-A2A-LEGACY-SENDER-02 | PASS（WorkflowEngine#executeNode 的 TASK_ASSIGN 单叶 canonical 迁移；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/WorkflowEnginePort.java`; `CanonicalWorkflowApplicationService.java`; `ArtifactEvidenceApplicationService.java`; `EvidenceRepository.java`; `CanonicalTeamRegistryMessageGateway.java`; 新增 `WorkflowTaskMessageSender.java`; `LegacyWorkflowEngineGateway.java`; `ControlPlaneGatewayComposition.java`; `WorkflowEngine.java`; `OperatorAgent.java`; `ExternalAgentRunner.java`; `SubAgent.java`; `OmniMotherAgent.java`; 新增 `WorkflowTaskMessageSenderTest.java`; 新增 `WorkflowEngineTaskBoundaryArchitectureTest.java`; `AgentMessageServiceTest.java`; `SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：canonical sender、真实 SQLite Evidence 反查、WorkflowEngine 架构护栏和受影响回归 16 tests，0 failure/error/skipped，BUILD SUCCESS（22:35:03）；显式 `mvn -DskipTests compile` BUILD SUCCESS（22:35:25）；`git diff --check` 无输出 | WorkflowEngine POISON_PILL、旧 Mission、TeamManager、SecurityAuditorAgent、HeartbeatScheduler、FileMailbox、其他 A2A sender/副作用入口、真实 Provider cost、自动恢复与跨进程完整运行仍 `NOT_PROVEN`；不代表阶段 2出口 | |

本轮为 WorkflowEngine 注入显式 `CanonicalExecutionContext` 与逐节点 `HandoffGrant`。缺少
Organization/Run/PlanVersion/AgentInstance/Delegation/Capability/ResourceScope/TTL/RouteDecision
时，在旧 Agent 创建前拒绝；canonical message 通过 `AgentMessageService` 后才写 Evidence，最后
才允许带原始 `TaskPayload` 的旧 TeamRegistry 单向兼容投影。相同 messageId 不重复投递，Evidence
可按 organization/run/message 反查。测试 sender 使用本地故障注入 writer/dispatcher；Evidence 反查
使用真实临时 SQLite 与现有消息服务，没有公网或真实 Provider。

下一张可立即执行任务：`P2-10-LEGACY-POISON-PILL-CONTROL-01`，只审查/迁移
`WorkflowEngine#executeNode` 的 POISON_PILL 生命周期控制出口；先定义 canonical CONTROL 消息、
取消/终止证据和幂等边界，不要同时改 TeamManager、FileMailbox 或所有 WorkflowEngine Mission 写入。

## P2-10-LEGACY-POISON-PILL-CONTROL-01（2026-08-26 23:27:45 +08:00）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-LEGACY-POISON-PILL-CONTROL-01 | PASS（WorkflowEngine POISON_PILL 生命周期控制单叶 canonical 迁移；阶段 2仍 PARTIAL） | 2026-08-26 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/message/ControlPayload.java`; `AgentMessageRepository.java`; `AgentMessageService.java`; `WorkflowControlMessageSender.java`; `CanonicalTeamRegistryMessageGateway.java`; `LegacyWorkflowEngineGateway.java`; `ControlPlaneGatewayComposition.java`; `TeamRegistry.java`; `WorkflowEngine.java`; 新增 `WorkflowControlMessageSenderTest.java`; `AgentMessageServiceTest.java`; `WorkflowEngineTaskBoundaryArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：CONTROL/POISON_PILL fail-closed、持久 projection claim/accepted/failed、真实临时 SQLite Evidence 反查及受影响回归 20 tests，0 failure/error/skipped，BUILD SUCCESS（23:27:24）；`mvn -DskipTests compile` BUILD SUCCESS（23:27:45）；`git diff --check` 无输出 | TeamManager、FileMailbox、SecurityAuditorAgent、HeartbeatScheduler、其他 A2A sender、旧 Mission/Policy/Approval 调用方、Process/MCP/Browser/Remote 旁路、真实 Provider cost、自动恢复与跨进程继续执行仍 `NOT_PROVEN`；不代表 P2-10 或阶段 2出口 | |

本轮要求 WorkflowEngine 只使用已注入的 `WorkflowControlMessageSender`；缺少 canonical task context、目标
身份、Delegation、Evidence 或 projection claim 时不向旧 Mailbox 发送任何控制消息。CONTROL envelope
从 TASK_HANDOFF 继承 Run/identity/delegation/correlation/causation，终止 reason 只允许固定代码。成功投影
后通过 `TeamRegistry#retireAfterCanonicalTermination` 移除进程内兼容 Agent，不再调用会隐式发送第二枚
POISON_PILL 的 `unregister`。已接受或未决 claim 在重复调用时分别返回幂等或 IN_DOUBT，不盲目重放。

单元 writer/dispatcher 为离线故障注入替身；canonical message、audit claim、CONTROL round-trip、真实
SQLite 和 Evidence 反查为产品实现。`P2-10-AGENT-MESSAGE-TEAM-REGISTRY-01` 已在前序记录中 PASS；
下一步应从入口清单选择一个尚未迁移的 TeamManager/FileMailbox/其他 A2A sender 具体调用点，单独补齐
canonical context、fail-closed 和 Evidence 反查，不扩大到多个 sender。

## P2-10-LEGACY-TEAMMANAGER-TASK-ASSIGN-01 / P2-10-FILE-MAILBOX-CANONICAL-01 / P2-10-PROVIDER-USAGE-COST-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-LEGACY-TEAMMANAGER-TASK-ASSIGN-01 | PASS（TeamManager 已分配任务旧入口 fail-closed；canonical TeamTool 路径保持可用） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerLegacyBoundaryTest.java` | TeamManager/TeamTool/架构组合 12 tests，0 failure/error/skipped，BUILD SUCCESS（07:55:46） | TeamManager 的 deleteTeam、sendMessage、requestShutdown 及其它旧调用方仍未全量 canonical 迁移；状态只覆盖分配任务叶子 |
| P2-10-FILE-MAILBOX-CANONICAL-01 | PASS（canonical Envelope 文件投影与持久消费 ledger 局部切片） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/team/FileMailboxBackend.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalFileMailboxProjection.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/CanonicalFileMailboxProjectionRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/CanonicalFileMailboxMigrations.java`; `ControlPlaneMigrations.java`; `AgentMessageRepository.java`; `ControlPlaneGatewayComposition.java`; `FileMailboxCanonicalBoundaryTest.java`; `SideEffectArchitectureTest.java` | `mvn "-Dtest=FileMailboxCanonicalBoundaryTest,TeamManagerLegacyBoundaryTest,TeamToolCanonicalBoundaryTest,OpenAiAdapterUsageTest,SideEffectArchitectureTest" test`：17 tests，0 failure/error/skipped，BUILD SUCCESS（08:17:56） | 两个 JVM/节点的实际部署验证、FileMailbox 全量调用方迁移、故障后人工重试/运维流程仍未证明；legacy MailMessage 写入/读取/Watcher 已拒绝，但其它 AgentMailbox/A2A 入口仍存在 |
| P2-10-PROVIDER-USAGE-COST-01 | PARTIAL（只接受 Provider 明确上报的 usage.cost/currency） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/drivers/llm/OpenAiAdapter.java`; `OpenAiAdapterUsageTest.java` | 回环 JDK HttpServer 返回的 provider usage cost 解析 2 tests，0 failure/error/skipped，BUILD SUCCESS（07:59:15） | 没有访问真实 Provider 账户/账单；真实 token/cost/budget 上报、跨组织聚合与计费校验仍 `NOT_PROVEN`；不按 token、延迟、响应长度或模型名估算 |

本轮实际完成三个边界切片。`TeamManager#createTask` 的旧四参数分配入口在没有 canonical
上下文时于任务和 Mailbox 变更前拒绝；未分配任务仍保持兼容，canonical `TeamTool` 路径不变。
`FileMailboxBackend` 的旧 `MailMessage` 写入、读取和 Watcher 入口 fail-closed；新的显式
`CanonicalFileMailboxProjection` 只接受已持久化、作用域一致的 `AgentMessageEnvelope`，并以
v31 `PENDING/PUBLISHED/CONSUMED/FAILED` SQLite ledger 跨进程文件投影和消费去重，回调失败不自动
重放。测试使用临时目录、临时 SQLite 和离线端口，两个独立 backend 实例验证持久 duplicate；
这不是两个真实 OS/JVM 进程的部署证据。

Provider 侧只解析远端 response 中明确存在的成本字段；当前测试是本机回环 HttpServer，不代表
真实账户、供应商账单或生产预算闭环。启动重启边界仍只把非终态 Run 标记为 `INTERRUPTED/PAUSED`
并使旧 Lease 失效，不实现自动恢复、Checkpoint/Resume 或副作用重放。

下一张可立即执行原子工单：`P2-10-TEAMMANAGER-LIFECYCLE-01`，只迁移
`TeamManager#deleteTeam`、`sendMessage` 或 `requestShutdown` 中的一个具体旧副作用入口；先补
canonical context、fail-closed 和 Evidence 反查测试，不与其它 sender、真实 Provider 或恢复编排
混做。

## P2-10-TEAMMANAGER-MESSAGE-DENY-01 / P2-10-FILE-MAILBOX-CROSS-JVM-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMMANAGER-MESSAGE-DENY-01 | PASS（旧 TeamManager 消息入口 fail-closed） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `TeamManagerLegacyBoundaryTest.java` | 统一切片回归中 TeamManager 3 tests、TeamTool 7 tests、架构 3 tests 均通过 | `deleteTeam`、`requestShutdown` 仍有旧 Mailbox/Registry 路径；本轮没有伪造 canonical Team lifecycle context |
| P2-10-FILE-MAILBOX-CROSS-JVM-01 | PASS（真实独立 Java 21 子 JVM 的 canonical 文件消费/持久去重） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/team/FileMailboxBackend.java`; `FileMailboxCanonicalCrossProcessTest.java` | 父 JVM 发布，两个独立子 JVM 分别消费与 duplicate 检查，1 test，0 failure/error/skipped，BUILD SUCCESS（08:29:01）；本轮统一切片回归总计 19 tests，0 failure/error/skipped，BUILD SUCCESS（2026-08-27，本轮命令） | 这只证明 FileMailbox transport/ledger 跨 JVM，不证明完整 Agent 执行、跨机器传输、自动恢复或恢复后重放；其它副作用入口仍 `NOT_PROVEN` |

本轮还修正了 `FileMailboxBackend.enable(Path)` 对注入根目录失效的问题：现在只创建注入的
mailbox root，不再尝试默认 `/vfs/mailbox`。`TeamManager#sendMessage` 的旧点对点/广播签名
保留但立即返回 `TEAM_MESSAGE_CANONICAL_DELIVERY_REQUIRED`，在成员查找和 Mailbox 变更前拒绝；
canonical `TeamTool -> SendMessageTool -> AgentMessageService` 路径继续通过。

跨 JVM 测试使用 Maven 实际 Java 21 `java.home` 启动两个真实子进程；父进程在临时 SQLite
保存 canonical AgentMessage 并发布临时文件，第一子进程消费并 ACK，父进程只重建同一 canonical
文件，第二子进程从共享 v31 ledger 读到 `CONSUMED` 并跳过 consumer。该证据不启动 Agent、
不访问公网，也不把 FileMailbox 的 at-most-once 消费误称为完整 exactly-once 业务执行。

下一张可立即执行原子工单：`P2-10-TEAMMANAGER-DELETE-CONTROL-01`，为
`TeamManager#deleteTeam` 建立显式 canonical CONTROL/终止 Evidence 投影；如果调用方仍没有
完整 Run/AgentInstance/Delegation/Policy 上下文，继续在旧入口 DENY，不绕过治理边界。

## P3-01-A-RUNTIME-RUN-NODE-STATE-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-01-A-RUNTIME-RUN-NODE-STATE-01 | PASS（Run/NodeRun durable state facts 局部切片；P3-01 Epic 仍 PARTIAL） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/RunLifecycleState.java`; `NodeRunLifecycleState.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeStateRepository.java`; `SqliteRunControlJournal.java`; `MissionPlanRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/mission/RunStatus.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RuntimeStateMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/module-info.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RuntimeStateRepositoryTest.java`; `MissionApplicationServiceTest.java`; `docs/implementation/P3-01_RUNTIME_STATE_FACTS.md` | Java 21：Run/Node 状态、重启边界、Mission/Resume/SQLite 回归 52 tests，0 failure/error/skipped，BUILD SUCCESS（12:39:31）；`mvn -DskipTests compile` BUILD SUCCESS（12:40:23）；`git diff --check` 无输出 | AgentInstance/ExecutionLease/Incident durable facts、过期 Lease/孤儿扫描、跨进程恢复、自动恢复/替换、旧 Mission/Policy/Approval/AgentMailbox/A2A 全量迁移、剩余副作用旁路、真实 Provider cost/budget 仍 `NOT_PROVEN`；P3-01 Epic 与阶段 3均未通过 |

本轮将 Run/Node 的可变状态收口到 v32 runtime facts；旧 status 列只作兼容投影。状态变更使用
显式状态机和 version/CAS，Timeline/outbox 与状态更新同事务；旧 Approval/Policy/Resume 等
不改变状态的合法 Run 事件也推进 durable sequence，避免重启边界误判乱序。测试使用临时 SQLite
和故障注入，不访问真实 Provider/LLM/公网，不实现自动 Resume 或自动替换。

下一张可立即执行原子工单：`P3-01-B-AGENT-INSTANCE-LEASE-FACTS-01`，只处理 AgentInstance 与
ExecutionLease 的 durable facts、过期/撤销、孤儿观察和旧回调拒绝，Incident 留给 P3-01-C。

## P3-01-B-AGENT-INSTANCE-LEASE-FACTS-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-01-B-AGENT-INSTANCE-LEASE-FACTS-01 | PASS（AgentInstance/ExecutionLease durable facts 局部切片；P3-01 Epic 仍 PARTIAL） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/AgentInstanceLifecycleState.java`; `ExecutionLeaseLifecycleState.java`; `AgentInstanceStateFact.java`; `ExecutionLease.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RuntimeAgentLeaseMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepository.java`; `RunControlJournal.java`; `SqliteRunControlJournal.java`; `RunApplicationService.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepositoryTest.java`; `docs/implementation/P3-01_AGENT_INSTANCE_LEASE_FACTS.md`; `docs/implementation/P3-01_RUNTIME_STATE_FACTS.md` | Java 21：新增切片 7 tests，0 failure/error/skipped，BUILD SUCCESS（14:35:21）；A/B 与 Run/Resume/Mission/SQLite 回归 59 tests，0 failure/error/skipped，BUILD SUCCESS（14:36:12）；Local Alpha/P2-08/Outbox 回归 6 tests，0 failure/error/skipped，BUILD SUCCESS（14:37:44） | Incident durable facts、P3-01-D 并发/跨进程集成、自动恢复/自动替换、Checkpoint/Resume 重放、全量 legacy/副作用迁移、真实 Provider cost/budget 仍 `NOT_PROVEN`；旧 `agent_instances` 兼容投影尚未全量下线 |

本轮新增 v33 追加 migration 和两个不可变 runtime fact 模型。Journal 在同一 SQLite 连接
事务内应用 route/start/result/cancel/reassign 事件；路由写入前校验 Run/Profile/Role/
Assignment/Executor/PolicyLease 的跨组织归属与有效期，每个 Node 最多一个活动 lease。
启动只导入旧 AgentInstance 兼容行、关闭过期 lease、标记无活动 lease 的 AgentInstance
为 `ORPHANED` 并写 `EVIDENCE_GAP` 观察，不启动 Adapter、不复用旧 lease/approval。旧回调
必须通过 durable instance、lease 和 PolicyLease 交叉校验；替换后的旧 identity 均拒绝。
确定性同步结果可直接从 CREATED/ISSUED 收口，但必须由真实结果事件驱动。

下一张可立即执行原子工单：`P3-01-C-INCIDENT-FACTS-01`，只处理 Incident durable
facts、状态机和关联查询；P3-01-D 再处理跨实体并发/跨进程集成，不能把自动恢复混入。

## P3-02-ACTION-LEDGER-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-ACTION-LEDGER-01 | PARTIAL（durable claim/完成/失败/IN_DOUBT 与 GovernedToolExecutor 注入切片；P3-01/P3 阶段仍未收口） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/action/ActionLedgerState.java`; `.../domain/action/ActionRecord.java`; `.../persistence/sqlite/ActionLedgerMigrations.java`; `.../persistence/sqlite/ControlPlaneMigrations.java`; `.../controlplane/application/ActionLedgerRepository.java`; `.../core/action/ActionEnvelope.java`; `.../core/action/GovernedToolExecutor.java`; `.../controlplane/integration/ControlPlaneGatewayComposition.java`; `.../controlplane/integration/LocalAdapterComposition.java`; `neuron-java/src/main/java/module-info.java`; 新增 `ActionLedgerRepositoryTest.java`; `GovernedToolExecutorDurableLedgerTest.java`; `docs/implementation/P3-02_ACTION_LEDGER.md` | Java 21：Ledger/Executor 11 tests，0 failure/error/skipped，BUILD SUCCESS（17:11:43）；ActionGate/QueryEngine/文件后端与 Ledger 48 tests，0 failure/error/skipped，BUILD SUCCESS（17:12:04）；Local Alpha/Builtin Adapter 10 tests，0 failure/error/skipped，BUILD SUCCESS（17:12:38）；`mvn -DskipTests compile` BUILD SUCCESS（17:14:18）；`git diff --check` 无输出 | 旧 `ToolExecutionPipeline`、SDK/研究/Forge/其它 legacy 副作用入口仍是兼容构造器；大对象 Artifact connector、Tool Reconciler、人工 IN_DOUBT 结算、完整多 JVM exactly-once、P3-01-C/D 和自动恢复仍 `NOT_PROVEN` | |

本轮新增 v34 `action_ledger`。相同 `organizationId + runId + idempotencyKey` 只允许一个
owner 在真实 Tool leaf 前进入 `EXECUTING`；digest/context 冲突拒绝，已完成状态重放有限摘要
和结果引用，旧 owner/异常/结果写入失败进入 `IN_DOUBT`，不自动重试。`ActionEnvelope` 增加
显式 action/idempotency/Executor/Policy/Approval 引用并保留旧构造器；控制平面 composition
现在持有可注入 Ledger。测试使用临时 SQLite 和 Fake Tool，不访问公网/真实 Provider。

下一张可执行原子工单：`P3-02-LEGACY-TOOL-PIPELINE-01`，只迁移一个仍使用兼容构造器的
真实副作用入口（优先 `GovernedModalRestExecutor` 或明确的 Process/Remote leaf），先补
跨重启 claim、IN_DOUBT 和 Evidence 反查测试；不得批量改写 legacy facade。

## P3-03-HEARTBEAT-INCIDENTS-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-03-HEARTBEAT-INCIDENTS-01 | PARTIAL（健康窗口、离线失效、持久 Incident 和 Incident Center 已实现并验证；上游 P3-01/P3-02 Epic 未整体 PASS） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/config/NeuronConfig.java`; `StartupValidator.java`; `SyscallServer.java`; `ControlPlaneGatewayComposition.java`; `ExecutorHealthService.java`; `ExecutorHealthRepository.java`; `IncidentRepository.java`; `RuntimeAgentLeaseRepository.java`; `core/controlplane/domain/health/*`; `core/controlplane/domain/incident/*`; `ExecutorHealthMigrations.java`; `IncidentMigrations.java`; `ControlPlaneMigrations.java`; `module-info.java`; `examples/config.template.properties`; `ControlPlaneApiV1AdvancedRoutes.java`; `neuron-workflow-ui/src/components/IncidentCenter.tsx`; `src/lib/incidents.ts`; `src/lib/controlCenterRoutes.ts`; `src/components/ControlCenterRoutes.tsx`; `src/components/ControlTower.tsx`; `src/test/IncidentCenter.test.tsx`; `NeuronConfigTest.java`; `ExecutorHealthServiceTest.java`; `IncidentRepositoryTest.java`; `docs/implementation/P3-03_HEARTBEAT_INCIDENTS.md` | Java 21：最终配置/健康/Incident/Runtime/API 架构组合 31 tests，0 failure/error/skipped，BUILD SUCCESS（18:34:44）；Action Ledger/Executor 11 tests，0 failure/error/skipped，BUILD SUCCESS（18:35:04）；`mvn -DskipTests compile` BUILD SUCCESS（18:33:28）；前端 `npm run ci:frontend` 中 check/lint/test:run（18 files/42 tests）/build 全部 exit 0（18:38）；`git diff --check` 无输出 | 上游 P3-01/P3-02 未整体收口；健康事实、旧 Registry 投影和 Incident 写入仍非一个跨仓库事务；真实远程 Executor/Provider、跨机器时钟校准、自动恢复、Checkpoint/Resume、多进程运行时协调和真实浏览器截图仍 `NOT_PROVEN` | |

本轮把心跳窗口从一次加载的 `NeuronConfig` 注入健康服务，并在成功启动的 `SyscallServer` 中按窗口启动
daemon monitor。健康事实使用单调时间域，进程域变化后使用持久墙钟时间作审计基准；迟到/重复心跳不覆盖新事实。
OFFLINE 会使活动 Lease 进入 `IN_DOUBT`、AgentInstance 进入 `INTERRUPTED`，Run/Node 进入
`PAUSED/INTERRUPTED`，并写带证据引用的 `WAITING_RECOVERY` 观察；恢复心跳不自动解决 Incident 或复用旧
Lease。Incident 以唯一 key 聚合，支持作用域查询、确认、解决和幂等操作。前端只展示后端 Incident DTO，空状态
不生成假故障。

测试替身仅为临时 SQLite、Fake/Recording Publisher 和前端组件 mock；健康/Incident/Lease/Run 状态机、迁移、
API DTO 和运行时失效路径为真实产品代码。没有把外部 Executor、真实 Provider 或自动恢复伪装成已验证。

下一张可执行原子工单：`P3-01-D-RUNTIME-CROSS-ENTITY-CAS-01`，先把健康→Lease/Run/Incident 的跨仓库
提交边界与故障补偿做成可证明的 durable outbox/事务切片；不引入自动恢复或副作用重放。

## P3-04-CHECKPOINT-CONTINUATION-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-04-CHECKPOINT-CONTINUATION-01 | PARTIAL（版本化 Checkpoint、显式 Resume claim/失效边界和重新鉴权 port 已实现；真实 RuntimeRebuilder/跨进程恢复尚未证明） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunCheckpoint.java`; `RunCheckpointRepository.java`; `RunResumeResultRepository.java`; `RunContinuationRepository.java`; `RunContinuationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunContinuationMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunContinuationServiceTest.java`; `docs/implementation/P3-04_CHECKPOINT_CONTINUATION.md` | Java 21：`RunContinuationServiceTest` + `RunCheckpointRepositoryTest` 10 tests，0 failure/error/skipped，BUILD SUCCESS（2026-08-27 19:42:07）；含旧 Resume authorization/lease/consumption/restart 回归 34 tests，0 failure/error/skipped，BUILD SUCCESS（19:36:19）；`mvn -DskipTests compile` BUILD SUCCESS（19:35:35）；目标文件 `git diff --check` 无输出 | 默认 composition 的 RuntimeRebuilder 明确 fail-closed 为 `CONTINUATION_RUNTIME_NOT_CONFIGURED`；真实 Adapter/Provider 重建、跨进程恢复、HTTP Resume、Memory connector 权限和 IN_DOUBT reconciler 仍 `NOT_PROVEN`；自动恢复不在本工单范围 |

本轮新增 v37 additive migration：为旧 v22 checkpoint 追加 schema/version refs、节点状态、
Artifact/Memory/pending Action 引用和事件序号，并建立以 Organization/Run/idempotency key
唯一约束的 continuation owner ledger。Resume 在重建前校验 checksum/schema/PlanVersion/
OrganizationVersion/引用完整性；一个 SQLite 事务使旧 ExecutionLease、DelegationLease、
ALLOW/未消费 Approval、PolicyLease 和活动 AgentInstance 失效并写 Timeline/outbox/Evidence。
COMPLETED Action 只复用结果引用，IN_DOUBT/UNKNOWN 创建 Incident 并要求人工确认；未结算
claim 在重启/重复请求时只返回 `IN_PROGRESS`，防止 Runtime 被第二次调用。

测试替身仅为临时 SQLite、固定 Clock、Fake RuntimeRebuilder 和 Fake Ledger；Checkpoint
Repository、owner claim、授权事实失效、Incident 与 composition wiring 是真实产品代码，
未把 fake 恢复调用宣称成生产恢复。

下一张可立即执行原子工单：`P3-04-RUNTIME-REBUILDER-ROUTER-01`，只将一个真实 canonical
Runtime/ExecutorRouter 路径接入 `RunContinuationService.RuntimeRebuilder`，补新 AgentInstance/
ExecutionLease/PolicyDecision/Approval 的持久化反查和崩溃后人工 reconcile；通过前不得开放
默认自动 Resume 或宣称跨进程恢复。

## P3-01-C-INCIDENT-FACTS-01（2026-08-27）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-01-C-INCIDENT-FACTS-01 | PASS（Incident durable facts、作用域状态机和事务事件边界完成；P3-01 Epic 仍 PARTIAL） | 2026-08-27 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/incident/Incident.java`; `IncidentImpact.java`; `IncidentStatus.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/IncidentRepository.java`; `ExecutorHealthService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/IncidentRuntimeScopeMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/IncidentRepositoryTest.java`; `docs/implementation/P3-01-C_INCIDENT_FACTS.md`; `P3-01_RUNTIME_STATE_FACTS.md` | Java 21：`IncidentRepositoryTest,ExecutorHealthServiceTest` 7 tests，0 failure/error/skipped，BUILD SUCCESS（21:21:34）；覆盖 v36→v38 升级、同 key 跨组织隔离、Run/Node/Agent/Lease 反查、事件序列、重复告警无事件风暴、CAS、终态保护和事务回滚 | P3-01-D 跨实体/跨进程 CAS 与故障补偿仍 NOT_PROVEN；健康/Registry/Runtime Lease/Incident 的全局跨仓库事务、自动恢复/替换、真实 Provider/Executor 和剩余 legacy/副作用入口仍未收口 |

本轮在不改 v36/v37 已发布 migration 的前提下追加 v38：重建 Incident 表以移除全局 key 唯一约束，改为组织作用域 key；补充 `agent_instance_id`、`lease_id`、`occurrence_count` 和 Run 关联约束。Incident Repository 的新建、实质更新、确认、解决与 Timeline/outbox 共用一个 SQLite 事务；纯重复观测仅累计 durable occurrence，不重复广播。旧查询/构造器保留为兼容 facade，但新路由和新查询使用显式 scoped/global 方法。测试替身仅是临时 SQLite 与故障注入；Incident/迁移/状态/CAS/事件持久化为真实产品实现。

下一张可立即执行原子工单：`P3-01-D-RUNTIME-CROSS-ENTITY-CAS-01`，只收口健康→Runtime Lease/Run→Incident 的跨实体提交、故障补偿、并发回调和跨进程回归，不引入自动恢复。
## P3-02-LEGACY-TOOL-PIPELINE-01 — PASS（精确 Modal REST 叶子）

- 日期：2026-08-27。
- 范围：只迁移 `com.ouisani.aios.core.remote.ModalRestExecutor#executeTransport` 这一条旧副作用叶子；未宣称 `ToolExecutionPipeline`、Process/Shell、MCP、Browser、A2A 或其它 Remote 入口已迁移。
- 实际修改：`GovernedModalRestExecutor` 注入 durable `ActionLedgerRepository`；`GovernedToolExecutor` 在授权前读取同作用域 Ledger，跨进程恢复 `COMPLETED/FAILED/CANCELLED` 结果、拒绝冲突 digest、执行中和 `IN_DOUBT`；`AdapterExecutionEvidenceRepository` 增加按 organization/run/action 的 Action→Evidence 反查及作用域校验。
- 测试证据：`mvn -Dtest=GovernedModalRestExecutorTest test`（7/7）；`mvn -Dtest=ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest test`（35/35，最终复验于 22:07:22）。另有 `mvn -DskipTests compile`（Java 21，22:05:27）成功。测试使用本地 loopback `HttpServer` 与临时 SQLite，不访问公网或真实 Provider。
- 反查断言：重启后的新 executor/wrapper 不再次发出 HTTP 请求；Ledger 保留 action/executor/delegation/policy/result 引用；Evidence 查询按 Action 返回完整 lineage。执行中进程重启转 `IN_DOUBT`，不再次调用 HTTP。
- 未解决风险：其它旧副作用旁路仍在架构清单中；真实外部 Provider、跨 JVM exactly-once、人工 reconciler/自动恢复仍为 `NOT_PROVEN`。下一切片应选择另一条精确 Process/Remote/MCP 叶子，先补 fail-closed、幂等和 Evidence 反查再迁移。

## P3-02-LEGACY-MCP-HTTP-LEAF-01 — PASS（精确 MCP HTTP tools/call 叶子）

- 日期：2026-08-27。
- 范围：只迁移 `com.ouisani.aios.core.mcp.McpHttpTransport#send` 的 JSON-RPC `tools/call` POST；旧直发 fail-closed，连接控制消息保持兼容。未宣称 MCP Registry/Tool 全量、Stdio、Process、Browser、A2A 或其它 Remote 入口已迁移。
- 实际修改：`McpHttpTransport` 增加 JSON-RPC method 校验、旧 `tools/call` 拒绝和无正文日志；新增 `GovernedMcpHttpTransport` 固定 Tool 与 durable `ActionLedgerRepository` 组合；复用 `AdapterExecutionEvidenceRepository` 的 Action→Evidence 反查及作用域校验。
- 测试证据：`mvn -Dtest=GovernedMcpHttpTransportTest test` 于 22:46:00 运行 7 tests，0 failure/error/skipped，BUILD SUCCESS；随后组合回归 `mvn -Dtest=GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest test` 于 22:56:25 运行 50 tests，0 failure/error/skipped，BUILD SUCCESS。测试覆盖旧直发零 POST、缺上下文/策略拒绝、digest 变化、重复 action、跨重启 replay、重启 `IN_DOUBT` 和 Evidence lineage 反查。使用本地 loopback HTTP 与临时 SQLite，不访问公网或真实 MCP Provider。
- 编译/质量：`mvn -DskipTests compile` 于 22:56:41（Java 21）成功；`git diff --check` 无输出。
- 未解决风险：旧 `McpClientRegistry#callTool`、`McpTool`/`DynamicMcpTool` 调用方及其它副作用旁路尚未逐入口接入 facade；真实外部 MCP、跨 JVM exactly-once、人工 IN_DOUBT reconciler 和自动恢复仍为 `NOT_PROVEN`。P3-02 Epic 仍为 `PARTIAL`。

## P3-02-LEGACY-MCP-CALLER-01 — PASS（精确 McpTool 调用方）

- 日期：2026-08-27。
- 范围：只迁移 `com.ouisani.aios.core.tool.McpTool#call`；`DynamicMcpTool`、`McpClientRegistry#callTool`、`SyscallDispatcher#executeMcpTool` 和其它 MCP/Process/Remote 入口仍未迁移。
- 实际修改：`McpTool` 改为构造时固定 server→`GovernedMcpHttpTransport` 绑定，不再回退全局 Registry；新增不可变 `McpToolExecutionContext`，并由 `ToolContext` 显式承载 canonical Action/Delegation/Evidence context。缺 context/绑定时 fail-closed。
- 调用方证据：`GovernedMcpHttpTransportTest` 扩展为 10/10（23:18:26）；覆盖无上下文、无固定绑定、注入 facade 成功、重复调用只发一次 POST，以及 Action→Evidence 反查。随后组合回归于 23:26:08 运行 53 tests，0 failure/error/skipped，BUILD SUCCESS。测试使用本地 loopback HTTP 与临时 SQLite，不访问公网或真实 MCP Provider。
- 架构结果：已从 P0-04 精确 MCP allowlist 移除 `com/ouisani/aios/core/tool/McpTool.java#call`；剩余 MCP_TOOL_CALL 为 3 个精确入口。未扩大通配符。
- 编译证据：`mvn -DskipTests compile` 于 23:26:50（Java 21）BUILD SUCCESS；`git diff --check` 无输出。
- 未解决风险：旧 Registry/DynamicMcpTool/SyscallDispatcher 和其它副作用旁路仍未逐入口迁移；真实外部 MCP、跨 JVM exactly-once、人工 reconciler、自动恢复仍为 `NOT_PROVEN`。P3-02 Epic 仍为 `PARTIAL`。

## P3-02-LEGACY-MCP-CALLER-02 — PASS（精确 DynamicMcpTool 调用方）

- 日期：2026-08-27。
- 范围：只迁移 `com.ouisani.aios.core.tool.DynamicMcpTool#call`；`McpClientRegistry#callTool`、`SyscallDispatcher#executeMcpTool`、SubAgent 和其它 MCP/Process/Remote 入口仍未迁移。
- 实际修改：`DynamicMcpTool` 增加固定 `GovernedMcpHttpTransport` 注入构造器；旧四参数构造器保留但无 facade，调用阶段缺少 canonical `McpToolExecutionContext` 或固定 facade 时 fail-closed，不再访问全局 `McpClientRegistry`。参数只生成固定 server/tool 的 action-bound JSON-RPC `tools/call`，治理 facade 统一承担 ActionGate、digest、Durable Action Ledger、`IN_DOUBT` 和 Evidence 写回。
- 调用方证据：`GovernedMcpHttpTransportTest` 于 23:37:42 运行 13 tests，0 failure/error/skipped，BUILD SUCCESS；覆盖 DynamicMcpTool 无上下文、无固定 facade、注入 facade 成功、重复调用只发一次 HTTP POST 和 Action→Evidence 反查。测试使用本地 loopback HTTP 与临时 SQLite，不访问公网或真实 MCP Provider。
- 架构结果：`SideEffectArchitectureTest` 于 23:40:16 运行 3 tests，0 failure/error/skipped，BUILD SUCCESS；从 P0-04 精确 MCP allowlist 移除 `com/ouisani/aios/core/tool/DynamicMcpTool.java#call`，MCP_TOOL_CALL 从 3 个/3 次降为 2 个/2 次，总清单为 218 个 entry、343 次直接点；未扩大通配符。
- 编译/质量：上述命令使用 `D:\JDKS\bin` 首位的 Java 21；本切片相关变更的 `git diff --check` 应在最终组合门禁复验。默认未完成 composition 的动态 MCP 工具安全降级为拒绝，不伪造默认可用。
- 未解决风险：旧 Registry、SyscallDispatcher、SubAgent 和其它副作用旁路仍需逐入口迁移；真实外部 MCP、跨 JVM exactly-once、人工 `IN_DOUBT` reconciler、自动恢复及其它 Process/Remote/Browser 叶子仍为 `NOT_PROVEN`。P3-02 Epic 仍为 `PARTIAL`。

## P3-02-LEGACY-MCP-CALLER-03 — PASS（精确 SyscallDispatcher MCP 调用方）

- 日期：2026-08-28。
- 范围：只迁移 `com.ouisani.aios.core.syscall.SyscallDispatcher#executeMcpTool`；`McpClientRegistry#callTool`、SubAgent 和其它 MCP/Process/Remote 入口仍未迁移。
- 实际修改：`SyscallDispatcher` 增加显式 `McpToolExecutionContext` 重载和固定 server→`GovernedMcpHttpTransport` 组合配置；旧两参数 `execute` 的 MCP 请求没有 canonical context 时在 Registry/HTTP 之前 fail-closed。执行阶段不再查找 `McpClientRegistry`，由治理 facade 统一承担 ActionGate、委派链、digest 二次校验、Durable Action Ledger、`IN_DOUBT` 和 Evidence 结果写回。
- 调用方证据：`GovernedMcpHttpTransportTest` 于 2026-08-28T00:18:21+08:00 运行 17 tests，0 failure/error/skipped，BUILD SUCCESS；覆盖无 context、固定 server 未绑定、伪造 agent 的零 POST 拒绝，以及注入 context 的重复 Syscall 只发一次 POST和 Action→Evidence 反查。
- 架构结果：`SideEffectArchitectureTest` 于 2026-08-28T00:20:21+08:00 运行 3 tests，0 failure/error/skipped，BUILD SUCCESS；从 MCP 精确 allowlist 移除 `com/ouisani/aios/core/syscall/SyscallDispatcher.java#executeMcpTool`，MCP_TOOL_CALL 从 2 个/2 次降为 1 个/1 次，总清单为 217 个 entry、342 次直接点；未扩大通配符。
- 编译证据：`mvn -DskipTests compile` 于 2026-08-28T00:14:25+08:00 使用 `D:\JDKS\bin` 首位的 Java 21 BUILD SUCCESS。
- 未解决风险：旧 `McpClientRegistry#callTool`、SubAgent 和其它副作用旁路仍未逐入口迁移；真实外部 MCP、跨 JVM exactly-once、人工 `IN_DOUBT` reconciler、自动恢复及其它 Process/Remote/Browser 叶子仍为 `NOT_PROVEN`。P3-02 Epic 仍为 `PARTIAL`。

## P3-02-LEGACY-MCP-CALLER-04（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-CALLER-04 | PASS（精确 `McpClientRegistry#callTool` 迁移；P3-02 Epic 仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`; `McpClientRegistry.java`; `GovernedMcpHttpTransport.java`; `neuron-java/src/test/java/com/ouisani/aios/core/mcp/GovernedMcpHttpTransportTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P3-02_ACTION_LEDGER.md`; `docs/implementation/P3-02_LEGACY_MCP_REGISTRY_CALLER.md` | Java 21：`GovernedMcpHttpTransportTest` 22 tests，0 failure/error/skipped，BUILD SUCCESS（08:07:40）；组合 `GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest` 65 tests，0 failure/error/skipped，BUILD SUCCESS（08:08:46）；`SideEffectArchitectureTest` 独立 3 tests，0 failure/error/skipped，BUILD SUCCESS（08:09:48），inventory 218 个精确 entry/343 次直接点，MCP_TOOL_CALL 1/1、受治理 MCP leaf 计入 NETWORK_WRITE 59/115；`mvn -DskipTests compile` BUILD SUCCESS（08:09:14）；`git diff --check` 无输出 | 真实外部 MCP、MCP Stdio/Process、`SubAgent#executeSingleSkill`、其它 Browser/Remote/A2A/副作用入口、跨 JVM exactly-once、人工 IN_DOUBT reconciler、自动恢复仍 `NOT_PROVEN`；本切片未宣称 P3-02 Epic 或阶段 3 出口完成 | |

本切片将 Registry 的副作用职责收敛为显式 `server → GovernedMcpHttpTransport` 绑定。旧三参数
API 仍可编译但没有 canonical `McpToolExecutionContext` 时稳定 DENY；四参数入口严格校验
server/tool target、Action digest、身份、委派和 Evidence 作用域，再由固定 `McpClient` 或
HTTP transport 进入同一 Action Ledger。相同 action 重复调用只执行一次，固定客户端返回的
结构化结果可通过 organization/run/action 反查到 Executor、Delegation、PolicyDecision、Action
和 Result；未绑定、参数变化和跨 server/tool 均为 0 次副作用。

本轮实现代码和测试替身的边界：`McpClient.serverName()`、Registry binding、目标校验、
治理 facade、Ledger/Evidence 写回是真实产品代码；测试使用临时 SQLite、loopback HTTP 和
匿名 `McpClient` 响应替身，不访问公网或真实外部 MCP。`SideEffectArchitectureTest` 的新增
allowlist 项精确指向 `GovernedMcpHttpTransport.java#call` 这个受治理固定 leaf，不是对旧
旁路的豁免；`SubAgent#executeSingleSkill` 已在下一原子切片中移除其 MCP_TOOL_CALL 直接点。

## P3-02-LEGACY-MCP-CALLER-05（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-CALLER-05 | PASS（精确 `SubAgent#executeSingleSkill` 迁移；P3-02 Epic 仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/SubAgent.java`; `WorkflowEngine.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/WorkflowEnginePort.java`; `neuron-java/src/main/java/com/ouisani/aios/core/mcp/SubAgentSkillExecutionPort.java`; `GovernedSubAgentSkillExecutor.java`; `neuron-java/src/test/java/com/ouisani/aios/user/apps/omnifactory/SubAgentMcpExecutionTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P3-02_ACTION_LEDGER.md`; `docs/implementation/P3-02_LEGACY_SUBAGENT_MCP_CALLER.md` | Java 21：`mvn -DskipTests compile` 于 14:07:11 BUILD SUCCESS；`SubAgentMcpExecutionTest` 于 14:11:47 运行 5 tests，0 failure/error/skipped，BUILD SUCCESS；组合 `SubAgentMcpExecutionTest,GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,ActionGateTest,SideEffectArchitectureTest` 于 14:19:01 运行 54 tests，0 failure/error/skipped，BUILD SUCCESS；`SideEffectArchitectureTest` 报告 `MCP_TOOL_CALL={}`，临时 fixture 检测仍通过；`git diff --check` 无输出 | 真实外部 MCP、MCP Stdio/Process、其它 Browser/Remote/A2A/Process 入口、跨 JVM exactly-once、人工 IN_DOUBT reconciler、完整 Checkpoint/Resume 和自动恢复仍 `NOT_PROVEN`；本项只清零 SubAgent 的 MCP direct-call，不宣称全产品 Action 已治理 | |

本轮真实产品实现是：`SubAgent` 通过显式 `SubAgentSkillExecutionPort` 调用，旧构造器默认
拒绝；`WorkflowEnginePort.CanonicalExecutionContext` 按 node 保存固定 skill boundary，
`GovernedSubAgentSkillExecutor` 只接受 `mcp.<server>.<tool>`，并委托固定
`GovernedMcpHttpTransport`，因此 ActionGate、委派验证、digest 二次校验、Action Ledger
claim 和 Evidence 写回仍只有一个执行边界。SubAgent 不再读取 `ToolRegistry` 作为执行
权威，也不再调用 `AiosSdk.callTool`。

测试替身只包含临时 SQLite、固定时间和 loopback HTTP MCP stub；它证明 fail-closed、伪造
身份/参数 digest 拒绝、相同 action 仅一次 POST、跨 Ledger repository 重启 replay，以及
Action→Evidence 反查到 Executor/AgentInstance/Delegation/PolicyDecision/Action/Result。
真实外部 MCP 和其它 MCP Stdio/Process 传输没有被测试替身冒充。

下一张可立即执行原子工单：`P3-02-LEGACY-MCP-STDIO-01`，选择一个精确 Stdio/Process
入口，先建立 canonical context、fail-closed、幂等和 Evidence 反查，再迁移其执行叶子；
不得把 `SubAgent` 本项的 loopback 证据外推为外部 MCP 通过。

## P3-05 Provider 429 全局熔断与健康状态（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-05 | PARTIAL（按 provider/account/model 的 Provider 熔断、持久健康、节点 WAITING_PROVIDER、Incident/Evidence 反查和前端诊断完成；canonical 人工恢复/Provider 切换命令未接通） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/llm/ProviderFailureCategory.java`; `ProviderCircuitKey.java`; `ProviderCircuitState.java`; `ProviderCallContext.java`; `LlmCallContext.java`; `ProviderCircuitSnapshot.java`; `ProviderCircuitStateStore.java`; `InMemoryProviderCircuitStateStore.java`; `ProviderCircuitBreaker.java`; `LlmRateLimitException.java`; `LlmCallGate.java`; `LlmProvider.java`; `neuron-java/src/main/java/com/ouisani/aios/drivers/llm/OpenAiAdapter.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/SqliteProviderCircuitStateStore.java`; `ProviderCircuitMigrations.java`; `ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ProviderCircuitIncidentCoordinator.java`; `Incident.java`; `IncidentImpact.java`; `IncidentType.java`; `IncidentRepository.java`; `RuntimeStateRepository.java`; `NodeRunLifecycleState.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `ControlPlaneApiV1AdvancedRoutes.java`; `neuron-workflow-ui/src/lib/incidents.ts`; `neuron-workflow-ui/src/components/IncidentCenter.tsx`; `neuron-workflow-ui/src/components/RunControl.tsx`; corresponding tests; `docs/implementation/P3-05_PROVIDER_CIRCUIT_BREAKER.md` | Java 21：`ProviderCircuitBreakerTest,ProviderCircuitIncidentCoordinatorTest,IncidentRepositoryTest,LlmCallGateTest,OpenAiAdapterUsageTest,RuntimeStateRepositoryTest,ExecutorHealthServiceTest` 26 tests，0 failure/error/skipped，BUILD SUCCESS（13:20:39）；`mvn -DskipTests compile` BUILD SUCCESS（13:23:09）；前端 Node 24.19.0/npm 11.6.2：check/lint/test/build 退出码 0，Vitest 18 files/43 tests 全通过；`git diff --check` 无输出 | 真实 Provider/公网 429 未触发（按要求）；canonical UI 目前提供受影响 Run、Retry-After、组织过滤、暂停/取消和 Provider/Executor 导航，但恢复仍需 P3-04 显式重新鉴权/Checkpoint/Lease 重签发，切换不是静默自动替换；其它 legacy 副作用和跨 JVM exactly-once 不在本卡 | |

本轮真实产品实现是：ProviderFailureCategory 分类、按 provider/account/model 的 circuit 状态机与 SQLite v39/v40 migration、OpenAI 请求前阻断、Retry-After/半开探针/抖动、`WAITING_PROVIDER` Runtime 状态、Provider Incident 及 Evidence 反查、API/UI 诊断。Fake Provider、固定 Clock、临时 SQLite 和 loopback HTTP 只用于离线故障注入与回归，不作为生产 Provider 证据。

下一张可立即执行原子工单：`P3-05-MANUAL-PROVIDER-RESUME-01`，只补 canonical 的人工 Provider 选择与显式恢复入口；恢复必须重新校验 Organization/Policy/Delegation/Checkpoint、废止旧 Lease/Approval，并在恢复前通过有限 Provider probe，禁止自动切换或无头重试。

## P3-06-EXECUTOR-REPLACEMENT-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-06-EXECUTOR-REPLACEMENT-01 | PASS（失联后的单 Node 受控替换；阶段 3仍未完成） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorReplacementService.java`; `ExecutorRouter.java`; `RuntimeAgentLeaseRepository.java`; `ControlPlaneGatewayComposition.java`; `ExecutorReplacementServiceP306Test.java`; `docs/implementation/P3-06_EXECUTOR_REPLACEMENT.md` | Java 21：`mvn -DskipTests compile` 于 16:19:27 BUILD SUCCESS；`mvn -Dtest=ExecutorReplacementServiceP306Test test` 于 16:19:03 运行 4 tests，0 failure/error/skipped，BUILD SUCCESS；Router/Runtime/Action Ledger 组合于 16:19:03 运行 32 tests，0 failure/error/skipped，BUILD SUCCESS；`git diff --check` 无输出 | 真实外部 Executor/Provider、跨 JVM exactly-once、自动恢复、完整 Checkpoint/Resume、自动故障切换和新的 UI/API 命令面仍 `NOT_PROVEN`；本切片未宣称整个 P3-02/P3 阶段通过 |

本切片新增 durable `ExecutorReplacementService`：只接受失联后已失效的旧 Lease，按 Run
绑定的 OrganizationVersion snapshot、原 Role Capability requirements、PolicyVersion、
ResourceSpace 和健康/兼容性重新路由。成功替换创建新 AgentInstance/ExecutionLease/
DelegationLease，撤销旧 Delegation，并在 `run.node.reassigned` journal 事务中将旧 runtime
身份置为 `ORPHANED`；旧 callback、已完成 Action、IN_DOUBT/UNKNOWN/EXECUTING Action、
跨作用域引用和跨治理要求均 fail-closed。无候选只形成持久 `WAITING_EXECUTOR`/`BLOCKED`
事实，不启动 Adapter、不重跑 Mission。

测试使用固定 Clock、临时 SQLite、临时 ResourceSpace 和本地 Fake/记录边界；没有把 Fake
Executor 或 Fake Tool 当作真实外部执行证明。Evidence 反查保存 RouteDecision、Delegation、
Action（如有）、Artifact/Memory 引用和替换连续性；Memory 引用在默认 composition 未有
授权实现时保持拒绝。

下一张可立即执行原子工单：`P3-06-REPLACEMENT-DURABLE-ATOMICITY-01`，只收口 Router
租约/legacy AgentInstance、Delegation、Runtime journal 的跨事务补偿或可靠 outbox，并
补进程崩溃窗口测试；不得借此引入自动恢复或把 replacement 变成无头重试。

## P3-08-EVIDENCE-REPLAY-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-08-EVIDENCE-REPLAY-01 | PASS（本地确定性 Replay、Artifact 血缘校验与脱敏导出） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/EvidenceReplayService.java`; `ArtifactContentReader.java`; `EvidenceReplayMigrations.java`; `ArtifactMetadata.java`; `ArtifactMetadataRepository.java`; `AdapterExecutionEvidenceRepository.java`; `DelegationLeaseRepository.java`; `ControlPlaneApiV1AdvancedRoutes.java`; `ControlPlaneGatewayComposition.java`; `AdapterExecutionService.java`; `neuron-workflow-ui/src/lib/evidenceReplay.ts`; `EvidenceReplayPanel.tsx`; `RunControl.tsx`; corresponding tests; `docs/implementation/P3-08_EVIDENCE_REPLAY.md` | Java 21：`mvn -DskipTests compile`；`mvn -Dtest=EvidenceReplayServiceTest,ApprovalEvidenceRouteTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest test`：8 tests，0 failure/error/skipped，BUILD SUCCESS；前端 `npm run check`、`npm run lint`、`npm run test:run`：20 files/46 tests passed；`npm run build` exit 0；`git diff --check` 无输出 | 真实 Artifact Connector、外部 MCP/HTTP/Provider、跨 JVM exactly-once、完整 Checkpoint/Resume、自动恢复、剩余 legacy 副作用和真实浏览器截图仍 `NOT_PROVEN`；未注入内容读取器时历史 Artifact 仅显示元数据并标正文未校验 gap，不冒充字节级验证 |

本切片新增 Run-scoped 只读 `EvidenceReplayService`，从既有持久 Repository 聚合版本、身份链、
路由、委派、Policy/Approval、Action Ledger、结构化消息、Memory 引用、Artifact 和 Evidence；
Timeline 按 `eventId` 去重并报告冲突/sequence gap。v42 仅添加 Artifact 的可空 ResourceSpace/
retention 元数据和 export audit，不创建第二套领域事实源。Replay 不调用 LLM、Tool、Adapter、
EventBus 或网络；Bundle checksum 可重算验证，Artifact 正文只有显式注入的只读 reader 才校验 digest。
导出生成稳定 manifest 与受限内容/引用文件，默认脱敏并审计操作者和范围；API 为只读 replay 与带
Idempotency-Key 的 export，前端 Run Control 增量展示因果链、缺口和 Artifact 元数据。

下一张可立即执行原子工单：`P3-09-FAULT-INJECTION-SHORT-01`，使用 Fake Provider/Executor/Tool
和临时数据目录验证重启、失联、429、超时、重复/乱序事件、busy、Artifact 不可用及审批过期；不得
把短模式结果扩展为真实 Provider 或自动恢复通过。

## P3-07-LEGACY-MEMORY-CANONICAL-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-LEGACY-MEMORY-CANONICAL-01 | PASS（精确迁移 `MemoryManager#processMemorySyscall(String, MemoryPayload)`；P3-07 全量旧入口仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/LegacyMemoryCanonicalGateway.java`; `MemoryManager.java`; `EvidenceRepository.java`; `ControlPlaneGatewayComposition.java`; `SyscallServer.java`; `LegacyMemoryCanonicalGatewayTest.java`; `SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P3-07_LEGACY_MEMORY_CANONICAL.md`; 本账本 | Java 21：`mvn -DskipTests compile` 于 22:41:45 BUILD SUCCESS；组合 `mvn "-Dtest=LegacyMemoryCanonicalGatewayTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` 于 22:41:24 运行 20 tests，0 failure/error/skipped，BUILD SUCCESS；新增 gateway test 4 tests；`DefaultProfileSideEffectArchitectureTest` 旁路数 0；`git diff --check` 无输出 | `MemoryManager#processMemorySyscall(MemoryPayload)`、AiosAppManager、Chat/VersionedMemoryStore、其它 Memory 入口未迁移；正文连接器与 canonical metadata 跨存储原子性/跨 JVM exactly-once 未证明；canonical delete/tombstone 仍 fail-closed；真实 vector/external Provider 和公网仍 NOT_PROVEN |

本切片的真实实现是一个显式、可注入的兼容网关：挂载到活动 `SyscallServer` 组成边界后，旧的带 Agent 身份 Memory syscall 先验证签名 IPC 的 Organization/Run/Agent 与 memory 能力，再由 `MemoryGovernanceService` 写入 RUN-scoped canonical metadata；旧 `MemoryProvider` 仅作为正文连接器。读取先查 canonical metadata 和作用域，删除不再调用旧 namespace clear；成功写入会持久化 `memoryRefId`、`sourceRef` 和内容摘要，并支持 `EvidenceRepository.findByMemoryRef` 反查。无上下文、跨组织、未知 Run、重复写和删除路径均有 fail-closed/幂等测试。

测试替身仅用于离线回归：`RecordingBody` 是可计数的内存正文 connector，固定 Clock、临时 SQLite 和拒绝型 Policy/Index provider 只用于验证边界；生产组成仍注入实际选定的旧 `MemoryProvider`，没有访问公网、真实 LLM 或外部 Provider。

下一张可立即执行原子工单：`P3-07-LEGACY-MEMORY-UNSCOPED-ENTRY-01`，选择 `MemoryManager#processMemorySyscall(MemoryPayload)` 或一个明确的 `AiosAppManager` Memory 调用方；先补显式身份/Run 缺失拒绝和 Evidence 反查，再迁移，禁止恢复默认 namespace 或全局 Provider 回退。

## P3-07-LEGACY-MEMORY-UNSCOPED-ENTRY-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-LEGACY-MEMORY-UNSCOPED-ENTRY-01 | PASS（精确迁移 `MemoryManager#processMemorySyscall(MemoryPayload)`；P3-07 全量旧入口仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/LegacyMemoryCanonicalGateway.java`; `MemoryManager.java`; `LegacyMemoryCanonicalGatewayTest.java`; `docs/implementation/P3-07_LEGACY_MEMORY_UNSCOPED_ENTRY.md`; 本账本 | Java 21：`mvn "-Dtest=LegacyMemoryCanonicalGatewayTest" test` 于 22:50:03 运行 5 tests，0 failure/error/skipped，BUILD SUCCESS；组合 `mvn "-Dtest=LegacyMemoryCanonicalGatewayTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` 于 22:50:46 运行 21 tests，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 22:52:08 BUILD SUCCESS；`git diff --check` 通过；默认旁路数 0 | `AiosAppManager`、`ChatRoutes`、`VersionedMemoryStore`、`SharedMemoryManager` 及其它 Memory 入口尚未迁移；正文 connector 与 canonical metadata 跨存储原子性、跨 JVM exactly-once、canonical delete/tombstone、真实 vector/external Provider 和跨进程 Evidence/Event ledger 仍 NOT_PROVEN |

本切片复用上一切片的 canonical gateway 和 Evidence 事实源：无 Agent overload 现在只接受当前 IPC 提供的 Agent、Organization、Run；没有上下文或仅有 Agent/Organization 而没有 Run 时拒绝，不访问旧 `default` namespace。有效写入仍生成 RUN-scoped canonical candidate、稳定 memory/source ID 和 `EvidenceRecord.memoryRefId`，并可按 Organization/Run 反查到 sourceRefs；delete 仍 fail-closed，不调用旧 namespace clear。

测试替身是临时 SQLite、固定 Clock、拒绝型 Policy/Index provider 和计数型 `RecordingBody`；生产组成继续使用显式注入的旧 `MemoryProvider` 作为正文 connector，未访问公网、真实 LLM 或外部 Memory Provider。

下一张可立即执行原子工单：`P3-07-LEGACY-MEMORY-AIOSAPP-ENTRY-01`，选择 `AiosAppManager` 的一个精确 Memory 写入/读取调用方；先补 canonical context 缺失拒绝、跨 Run/Organization 隔离和 Evidence 反查，再迁移，禁止批量改写 `SharedMemoryManager` 或 Chat 生命周期。

## P3-07-LEGACY-MEMORY-AIOSAPP-ENTRY-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-LEGACY-MEMORY-AIOSAPP-ENTRY-01 | PASS（精确收口 `AiosAppManager#wirePrimaryMemoryStore` 的 canonical 启动边界；P3-07 全量旧 Memory 入口仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/memory/MemoryManager.java`; `neuron-java/src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/LegacyMemoryCanonicalGatewayTest.java`; `docs/implementation/P3-07_LEGACY_MEMORY_AIOSAPP_ENTRY.md`; 本账本 | Java 21：目标 `LegacyMemoryCanonicalGatewayTest,AiosAppManagerMemoryWiringTest` 10 tests，0 failure/error/skipped，BUILD SUCCESS（23:10:54）；组合 `LegacyMemoryCanonicalGatewayTest,AiosAppManagerMemoryWiringTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest` 26 tests，0 failure/error/skipped，BUILD SUCCESS（23:12:27）；`mvn -DskipTests compile` BUILD SUCCESS（23:11:54）；`git diff --check` 无输出 | `MemoryViewerRoutes`、`VersionedMemoryStore`、Chat/SharedMemoryManager 及其它旧 Memory 入口尚未全量迁移；canonical body connector 与 metadata 跨存储原子性、真实 vector/external Provider、跨 JVM exactly-once、canonical delete/tombstone 和跨进程 Evidence/Event ledger 仍 `NOT_PROVEN`；P3-07 Epic 仍 PARTIAL | |

本切片处理启动竞态：旧 shell 先注入的 primary store 会在 `MemoryManager#configureCanonicalGateway` 挂载时被撤销，且后续 `AiosAppManager.configure` 不会在 canonical gateway 下重新安装无作用域投影；只清理进程内引用，不删除 provider 数据。无 canonical gateway 的旧/experimental 兼容路径保留。新增回归通过 `MemoryManager` canonical 入口写入并按 organization/Run 反查 Evidence，同时覆盖跨组织/未知 Run 和旧 body provider 零调用。

下一张可立即执行原子工单：`P3-07-LEGACY-MEMORY-CHAT-ENTRY-01`，选择一个精确 Chat/VersionedMemoryStore 读写入口；先补显式 canonical context、跨组织/Run 隔离和 Evidence 反查，再迁移，禁止批量改写 Chat 生命周期或恢复全局 primary fallback。

## P3-07-LEGACY-MEMORY-CHAT-ENTRY-01（2026-08-28）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-LEGACY-MEMORY-CHAT-ENTRY-01 | PASS（精确迁移带 canonical composition 的 Chat Memory 读写；P3-07 全量旧入口仍 PARTIAL） | 2026-08-28 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/CanonicalChatMemoryService.java`; `ChatRoutes.java`; `AppGateway.java`; `CanonicalChatMemoryServiceTest.java`; `ChatMemoryCanonicalBoundaryTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P3-07_LEGACY_MEMORY_CHAT_ENTRY.md`; 本账本 | Java 21：定向 `mvn "-Dtest=CanonicalChatMemoryServiceTest,ChatMemoryCanonicalBoundaryTest" test` 于 23:38:24 运行 5 tests，0 failure/error/skipped，BUILD SUCCESS；组合 `mvn "-Dtest=CanonicalChatMemoryServiceTest,ChatMemoryCanonicalBoundaryTest,LegacyMemoryCanonicalGatewayTest,AiosAppManagerMemoryWiringTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` 于 23:39:21 运行 31 tests，0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests compile` 于 23:39:39 BUILD SUCCESS；最终 `git diff --check` 无输出 | 无 composition 的旧 Chat 兼容重载、`VersionedMemoryStore`/`MemoryLifecycleRuntime` 其它入口、正文/向量 Provider、跨存储原子性、跨进程 exactly-once 和真实外部 Provider 仍 `NOT_PROVEN`；P3-07 Epic 仍 PARTIAL |

本切片的真实实现是注入式 `CanonicalChatMemoryService`：canonical Chat 需要已认证 principal、Organization、Run、AgentInstance 和服务端 turn id；读写均先做 Run/Organization 作用域校验，不回退全局 `VersionedMemoryStore`。回合只产生 RUN-scoped candidate metadata，摘要只含 digest/长度，Evidence 保存 memory/source/principal/AgentInstance 反查引用；同一 turn 幂等，Evidence 失败明确为 `EVIDENCE_GAP`。旧无 composition 重载仍是显式兼容路径，没有新增全局 Registry。

测试替身仅为固定 Clock、临时 SQLite、计数型本地 content/index connector；未访问公网、真实 LLM 或外部 Memory Provider。下一张可立即执行原子工单：`P3-07-LEGACY-MEMORY-VERSIONED-STORE-ENTRY-01`，选择一个精确 `VersionedMemoryStore`/`MemoryLifecycleRuntime` 入口，先补 canonical context、作用域和 Evidence 反查，再迁移。

## P3-07-LEGACY-MEMORY-VERSIONED-STORE-ENTRY-01（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-07-LEGACY-MEMORY-VERSIONED-STORE-ENTRY-01 | PASS（精确迁移 `MemoryLifecycleRuntime#recall`；P3-07 全量旧入口仍 PARTIAL） | 2026-08-29 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/LegacyVersionedMemoryStoreRecallGateway.java`; `neuron-java/src/main/java/com/ouisani/aios/core/memory/MemoryLifecycleRuntime.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/SyscallServer.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/LegacyVersionedMemoryStoreRecallGatewayTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P3-07_LEGACY_MEMORY_VERSIONED_STORE_ENTRY.md`; 本账本 | Java 21：`mvn "-Dtest=LegacyVersionedMemoryStoreRecallGatewayTest" test` 于 08:04:11 运行 2 tests，0 failure/error/skipped，BUILD SUCCESS；测试用 throwing legacy Provider 证明旧 VMS 未被触达；`mvn -DskipTests compile` 于 08:06:48 BUILD SUCCESS；Memory/旧入口/架构组合于 08:07:23 运行 33 tests，0 failure/error/skipped，BUILD SUCCESS；`git diff --check` 本轮无输出 | `VersionedMemoryStore` 旧 capture pipeline、MemoryViewerRoutes、SharedMemoryManager、无 composition 兼容路径和其它旧入口仍 `NOT_PROVEN`；正文/向量 Provider、跨存储原子性、跨 JVM exactly-once、canonical delete/tombstone、跨进程 Event/Evidence ledger 和真实外部 Provider 仍未证明；P3-07 Epic 仍 PARTIAL |

本切片真实实现是 composition-owned `LegacyVersionedMemoryStoreRecallGateway`：canonical recall 要求当前签名 Agent/Organization/Run 和 memory-read delegation，验证 Run 作用域后只读取 canonical metadata；只有同 Organization + Run 的 `EvidenceRepository#findByMemoryRef` 反查成功才投影到旧 `RecallResult`。旧 VMS provider 仅保留给尚未迁移的兼容 capture/无 composition 路径；已挂载 canonical recall 不初始化、不读取旧 VMS pipeline，loadout/跨作用域/缺上下文均 fail-closed，投影只含脱敏、有上限的 metadata 摘要。

测试替身仅为固定 Clock、临时 SQLite、no-op index 和 throwing legacy Provider 探针；未访问公网、真实 LLM 或外部 Provider。下一张可立即执行原子工单：`P3-07-LEGACY-MEMORY-VMS-CAPTURE-ENTRY-01`，选择一个精确 capture 写入入口；先补 canonical write/Evidence 反查和旧 provider 零调用测试，再迁移，禁止批量改写 `MemoryLifecycleRuntime` 或恢复全局 primary fallback。

## P3-09-FAULT-INJECTION-SHORT-01（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-09-FAULT-INJECTION-SHORT-01 | PASS（20 轮 × 12 场景的短模式确定性门禁；P3-09 Epic 仍 PARTIAL，24 小时 soak 为 NOT_PROVEN） | 2026-08-29 | `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/P309FaultInjectionScenarioRunner.java`; `P309FaultInjectionShortTest.java`; `P309FaultInjectionSoakSuite.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeStateRepository.java`; `neuron-java/pom.xml`（保留既有 sqlite-jdbc 用户改动，仅增加 opt-in profile）；`docs/implementation/P3-09_FAULT_INJECTION.md`; 本账本 | Java 21：`mvn "-Dtest=P309FaultInjectionShortTest" test` 于 2026-08-29 12:44:06 完成，1 test，0 failure/error/skipped，BUILD SUCCESS，20 轮/240 边界；安全边界成功率 100%，重复副作用 0，旧授权复用 0，事实丢失 0，永久 RUNNING 0，429 自愈调用 0，替换证据缺口 0；首轮包含真实子 JVM `Runtime.halt` 进程边界；随后组合回归 40 tests、`mvn -DskipTests compile`、`mvn -Pp3-09-soak validate` 和 `git diff --check` 均通过 | 24 小时 `p3-09-soak` 实例已于 13:03:33 启动（PID 3140），最终报告尚未产生；长时恢复率、真实外部 Provider/Executor、生产部署/跨主机网络和跨 JVM exactly-once 仍 NOT_PROVEN；短模式只证明本地安全边界，不宣称完整阶段 3 出口 | |

本切片实现的是确定性故障注入验收 harness，不新增运行时恢复策略：12 类故障都使用临时目录、Fake
Provider/Executor/Tool 或拒绝型 verifier；真实生产边界仍通过现有 Runtime/Action Ledger/Incident/
Circuit/Approval/Artifact/Evidence 实现验证。`P309FaultInjectionSoakSuite` 显式要求 `soak` 和
至少 86400 秒，普通 Maven 测试不会等待 24 小时。P3-09 不是因为短模式通过就自动 PASS；必须在受控
环境完成 soak 并保留本次时间戳报告后再收口。

最终复验补充：组合回归共 40 tests，0 failure/error/skipped，`mvn -DskipTests compile`、
`mvn -Pp3-09-soak validate` 与 `git diff --check` 均通过；以上结果均为本轮命令输出，不读取旧
`target/surefire-reports` 作为结果来源。

确定性时间戳收口后的最终短模式复验：`mvn "-Dtest=P309FaultInjectionShortTest" test` 于
2026-08-29 12:44:06 完成，1 test，0 failure/error/skipped，BUILD SUCCESS；20 轮/240 边界
仍全部通过，指标维持 100%/全零。

长时 soak 实例更新（2026-08-29 13:03:33）：已用 Java 21 和 `-Pp3-09-soak` 启动 Maven PID
`3140`，受控根目录为 `C:\Users\lone\AppData\Local\Temp\neuron-p3-09-soak-20260829-final`，
Surefire fork 的 `java.io.tmpdir` 已通过 `argLine` 固定到该目录；启动观察时进程仍运行、stderr
为空，至少 12 个 batch 已完成，最终 24 小时 `Report[...]` 尚未产生，故长时结果仍为
`NOT_PROVEN`，不能更新为 PASS。

下一张可立即执行原子工单：`P3-09-24H-SOAK-01`，在受控临时数据目录运行显式 24 小时 profile，
保留每个故障场景的首个失败与指标；若失败，生成对应 `P3-09-<SCENARIO>-BOUNDARY-01` 最小修复卡，
不得修改普通 `mvn test` 使其等待 soak。

## P4-01-B/C/D + P4-02（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-01-B | PASS（ControlPlaneEvent v1 Schema、关联 ID 矩阵和 golden） | 2026-08-29 | `neuron-java/src/main/resources/contracts/control-plane-event/v1/control-plane-event-v1.schema.json`; `neuron-java/src/main/resources/contracts/control-plane-event/v1/golden/*.json`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/event/ControlPlaneEventV1SchemaTest.java`; `docs/contracts/control-plane-event-v1.md` | Java 21：`mvn "-Dtest=ControlPlaneEventV1SchemaTest" test`，4 tests，0 failure/error/skipped，BUILD SUCCESS（17:46:24） | 外部消费者的真实部署/升级仍未证明；Schema golden 不是 Provider 或生产认证 |
| P4-01-C | PASS（REST route inventory、可重复 OpenAPI 生成和兼容测试） | 2026-08-29 | `docs/contracts/rest-v1.routes.json`; `scripts/generate_public_contracts.py`; `neuron-java/src/main/resources/contracts/rest/v1/openapi.json`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/api/v1/RestV1OpenApiContractTest.java`; `docs/contracts/rest-v1.md` | `python scripts/generate_public_contracts.py` 生成 49 unique paths/63 registrations；Java `RestV1OpenApiContractTest,ApiV1ContractTest,ApiV1ContractArchitectureTest` 共 9 tests，0 failure/error/skipped，BUILD SUCCESS（17:49:56） | OpenAPI 生成物只描述当前本地 `/api/v1`；真实外部客户端迁移与生产认证仍 NOT_PROVEN |
| P4-01-D | PASS（Preview→v1 adapter、版本/弃用/fixture 兼容矩阵） | 2026-08-29 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/adapter/PreviewToV1Adapter.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/adapter/PreviewToV1AdapterTest.java`; `docs/contracts/compatibility-matrix-v1.md`; `docs/contracts/agent-adapter-v1.md`; `docs/contracts/fixtures/{typescript,python}/agent-adapter-v1/*` | A/B/C/D 全量：6 classes/22 tests，0 failure/error/skipped，BUILD SUCCESS（17:56:56）；`git diff --check` 无输出；契约目录 forbidden scan 无输出 | 仍未声称外部 Preview 客户端、真实 Provider 或生产 Executor 已完成迁移 |
| P4-02 | PASS（独立 Python SDK v1：本地/离线范围） | 2026-08-29 | `aios-sdk-python/neuron_executor_v1/{protocol.py,errors.py,client.py,transport.py,executor.py,diagnostics.py,__init__.py,__main__.py}`; `aios-sdk-python/tests/*`; `aios-sdk-python/examples/*`; `aios-sdk-python/pyproject.toml`; `aios-sdk-python/README.md`; `docs/contracts/python-executor-sdk-v1.md` | CPython 3.13.3：`python -m unittest discover -s tests -t .`，21 tests，0 failure/error/skipped，exit 0；`python -m examples.structured_text_executor` 注册/心跳/执行/Artifact/cancel exit 0；`python -m neuron_executor_v1 --json` exit 0；Java golden 与 TS/Python fixture 对跑通过 | Windows `python3` 解析到 Microsoft Store stub，`python3 -m unittest` exit 1；实际 `python` 为 `D:\Scripts\python.exe`/CPython 3.13.3，未修改全局 PATH。真实远程控制平面、外部 Executor conformance、生产凭据、跨主机网络和打包发布安装仍 NOT_PROVEN；FakeTransport/loopback server/StructuredTextExecutor 仅为离线测试与示例替身 |

本次 P4-01 父 Epic 在本地契约范围达到 `PASS`：Adapter、Event、REST 分别冻结后才执行兼容矩阵；没有把三套协议合并成一套内部 DTO，也没有修改旧 `aios-sdk-python/aios.py`。P4-02 的生产实现使用标准库 HTTP transport、SecretRef、结构化 DTO、有限重试、request/trace 关联、cursor/eventId 去重、显式能力标志和 context-manager dispose；Tool Action 没有本地执行旁路。

可复制验证：

```powershell
cd E:\ouisani
python scripts/generate_public_contracts.py
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=AgentAdapterV1SchemaTest,ControlPlaneEventV1SchemaTest,RestV1OpenApiContractTest,PreviewToV1AdapterTest,ApiV1ContractTest,ApiV1ContractArchitectureTest" test
cd E:\ouisani\aios-sdk-python
python -m unittest discover -s tests -t .
python -m examples.structured_text_executor
```

下一张可立即执行任务：`P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01`，使用本地控制平面和独立进程
跑 Python SDK 的完整 Adapter conformance；不得把本地 Fake 结果扩展为真实 Provider 或生产部署通过。

## P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01 | PASS（Java SDK v1 包边界、Tool/Runner SPI、本地 reference conformance） | 2026-08-29 | `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/*.java`; `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/spi/{ActionClient,AgentRunner,GovernedTool,ToolDescriptor,ToolRequest,ToolResult}.java`; `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/reference/ReferenceExecutor.java`; `neuron-java/src/main/java/module-info.java`（仅新增 3 个 SDK export）；`neuron-java/src/test/java/com/ouisani/aios/sdk/v1/{JavaSdkApiCompatibilityTest,ReferenceExecutorConformanceTest,SdkArchitectureTest,JavaSdkMavenExampleTest,SdkTestFixtures}.java`; `docs/architecture/ADR-P4-03-JAVA-SDK-PACKAGE-BOUNDARY.md`; `docs/contracts/java-executor-sdk-v1.md` | Java 21：`mvn -DskipTests compile`，BUILD SUCCESS，20:28:30；`mvn "-Dtest=JavaSdkApiCompatibilityTest,ReferenceExecutorConformanceTest,SdkArchitectureTest,JavaSdkMavenExampleTest" test`，14 tests，0 failure/error/skipped，BUILD SUCCESS，20:29:05；本次 Surefire 报告：`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.sdk.v1.*.xml`，20:29:05；SDK 架构扫描 `NO_FORBIDDEN_SDK_IMPORTS`；`git diff --check` 无输出 | 当前仍是单 Maven 主模块中的独立包边界，拆出独立 `neuron-executor-sdk-java` artifact 由 ADR 记录为后续隔离变更；`ReferenceExecutor`、注入式 `ActionClient` 和 Maven 示例是本地确定性测试/示例替身，不是远程进程、真实 Provider、生产凭据或跨主机认证证明；旧内部 Adapter、Repository、EventBus、QueryEngine 未迁移 |

本轮设计边界：公开 SDK 只依赖 Java SE 与自身 `v1` 包，模块导出 `com.ouisani.aios.sdk.v1`、`.spi`、`.reference`；Action 只能通过宿主注入的 `ActionClient` 进入治理边界，ReferenceExecutor 不创建线程、不访问网络、不调用本地 Tool。治理等级由枚举、验证状态、方法和证据码组成；声明 `MANAGED/GOVERNED/RECOVERABLE` 时执行相应证据约束。Checkpoint/Resume 不支持时返回 `UNSUPPORTED_CAPABILITY` 和 `capabilitySupported=false`，不抛运行时 UnsupportedOperationException。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -DskipTests compile
mvn "-Dtest=JavaSdkApiCompatibilityTest,ReferenceExecutorConformanceTest,SdkArchitectureTest,JavaSdkMavenExampleTest" test
git diff --check
```

下一张可立即执行任务：独立进程 Java/Python SDK 与本地控制平面真实传输的 v1 conformance；必须继续保持公网/真实 Provider 隔离，待独立进程证据完成前不得宣称跨进程生产接入 PASS。

## P4-03-SDK-PROCESS-CONFORMANCE-01（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-SDK-PROCESS-CONFORMANCE-01 | PASS（Java/Python SDK 与本地 loopback v1 wire peer 的独立进程 conformance） | 2026-08-29 | `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/{RequestContext,SecretRef}.java`; `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/transport/{HttpTransport,HttpTransportException,HttpExecutorClient,JsonCodec,WireResponse}.java`; `neuron-java/src/main/java/module-info.java`（新增 SDK transport export，保留其余现有 diff）；`neuron-java/src/test/java/com/ouisani/aios/sdk/v1/transport/{JavaSdkLoopbackWorker,HttpTransportContractTest}.java`; `aios-sdk-python/neuron_executor_v1/{__init__,client,protocol,transport}.py`; `aios-sdk-python/tests/{loopback_control_plane,process_worker,process_conformance,test_protocol}.py`; `scripts/run-sdk-process-conformance.{ps1,sh}`；`docs/contracts/sdk-process-conformance.md`；本账本 | Windows/Java 21：`scripts/run-sdk-process-conformance.ps1` 于 21:21 左右先校验 Maven `Java version: 21.0.9`，`mvn -DskipTests test-compile` BUILD SUCCESS，再运行 `mvn "-Dtest=HttpTransportContractTest,SdkArchitectureTest" test`，5 tests、0 failure/error/skipped、BUILD SUCCESS；随后同一脚本运行 `python -m unittest tests.process_conformance -v`，2 tests、0 failure/error/skipped、OK；独立 Python SDK 回归 `python -m unittest discover -s tests -t .`，22 tests、0 failure/error/skipped、OK；此前 P4-03 Java SDK 回归 14 tests、0 failure/error/skipped、BUILD SUCCESS；`git diff --check` 无输出；worker 摘要和 loopback metrics 证明 Java/Python 各自完成 describe/register/health/start/events/result/cancel，start/cancel 重放稳定，事件去重后成功页 3 条、cursor 恢复页 0 条，checkpoint 未声明时本地拒绝，认证错误不回显凭据，未知可选字段被 v1 reader 接受 | loopback server 是标准库确定性测试替身，仅绑定 `127.0.0.1`、内存保存状态；真实 Neuron `SyscallServer/ControlPlaneApiV1Routes` 是否直接暴露同一 SDK operation endpoint、真实外部 HTTP/TLS/Provider、跨主机信任和生产凭据仍 `NOT_PROVEN`；Java SDK 尚未拆成独立 Maven artifact；测试未访问公网或用户数据 | |

本轮真实实现包括 Java 标准库 HTTP transport、v1 response decoder、header-only SecretRef、有限重试、request/trace 关联、optional capability gate，以及 Python 客户端的 `describe` 对等调用和统一 ID 规则。测试替身只负责 deterministic loopback control-plane state machine；它不是产品控制平面替代品。独立进程关系、边界断言和可复制命令见 `docs/contracts/sdk-process-conformance.md`。

下一张可立即执行任务：将真实本地 Neuron 控制平面挂接到同一 v1 operation boundary 并运行独立 Java/Python worker；在该生产组合证据完成前，跨进程生产接入继续 `NOT_PROVEN`。

## P4-03-EXECUTOR-CONFORMANCE-REAL-NEURON-01（2026-08-29）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-EXECUTOR-CONFORMANCE-REAL-NEURON-01 | PASS（真实 Neuron local Javalin v1 operation boundary 与独立 Java/Python worker 传输 conformance） | 2026-08-29 | `neuron-java/src/main/java/com/ouisani/aios/core/network/AgentAdapterV1Routes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LocalAdapterV1OperationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/SyscallServer.java`; `aios-sdk-python/tests/real_neuron_conformance.py`; `scripts/run-sdk-real-neuron-conformance.ps1`; `scripts/run-sdk-real-neuron-conformance.sh`; `docs/contracts/sdk-real-neuron-conformance.md`; 本账本 | Windows/Java 21：`scripts/run-sdk-real-neuron-conformance.ps1` 完成 `mvn -DskipTests package` BUILD SUCCESS（22:07:28），随后启动真实 `target/aios.jar` 于随机端口和临时 data root；`python -m unittest tests.real_neuron_conformance -v` 运行 2 tests、0 failure/error/skipped、OK。两个独立 worker 均完成 describe/register/health/start/events（事件去重后 3 条、cursor 重放 0 条）/result/cancel（确认、3 条事件、CANCELLED）；真实 `/api/v1/executors` 返回两个 `AVAILABLE` 注册；真实内置 adapter handshake 存在；真实边界 401 不泄露凭据、未知可选字段被接受；单独 `mvn -DskipTests compile` 已 BUILD SUCCESS；测试使用随机进程 Secret、仅 `127.0.0.1` 和临时 SQLite/data root，未访问公网/真实 Provider | operation boundary 的 start/events/result 状态是进程内协议验证状态，不是 durable Mission/Run 事实；它不执行 Tool/LLM/MCP，也不证明跨进程重启后的 operation state 恢复、外部 HTTP/TLS/Provider、跨主机信任或生产部署；真实 Local Adapter composition 的内置 QueryEngine 仍由既有受管绑定负责，Java/Python worker 是外部 SDK 客户端，不应据此宣称完整 Local Alpha/E2E 或生产治理 `PASS`；Linux/macOS 脚本仅提供入口，未在本机运行，仍 `NOT_PROVEN` |

本切片真实实现是 Neuron 自己的 `SyscallServer` LOCAL/TEST 组合挂载的 `/api/v1/adapter/{operation}`：请求只接受 v1 JSON envelope、header-only Authorization、request/trace correlation 和稳定 ID；`register`/`health` 进入 composition-owned `ExecutorRegistry`/`ExecutorHealthService`，其余操作由同一边界服务执行 scope、lease、idempotency、cursor/eventId 和结构化结果检查。没有新增全局 Registry、URL token、外部请求或副作用执行器；`LocalAdapterV1OperationService` 的确定性结果明确标为协议边界验证，不冒充持久运行事实。

可复制验证：

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
.\scripts\run-sdk-real-neuron-conformance.ps1
```

补充回归：在同一显式 Java 21 PATH 下，既有 `python -m unittest tests.process_conformance -v` 运行 2 tests、0 failure/error/skipped、OK；未切换 PATH 的直接 `java` 仍解析到 Java 17，因此脚本和该回归都不隐式改变机器级环境。

上一轮 loopback fixture 仍保留，用于无产品进程的快速传输回归；本轮报告只引用真实 Neuron 进程命令。下一张可立即执行任务：若要把该边界提升到完整生产接入，需另立原子工单持久化 adapter operation 与 canonical Run/Evidence 事实并补真实外部 Executor/TLS；在此之前不把当前 PASS 扩大为生产 Provider、跨主机或重启恢复 PASS。

## P4-03-OPERATION-LEDGER-01（2026-08-30）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-OPERATION-LEDGER-01 | PASS（v1 operation durable ledger、真实 Neuron 重启重放和 canonical Run/Evidence bridge） | 2026-08-30 | `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/AdapterOperationLedgerMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterOperationLedgerRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LocalAdapterV1OperationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/AgentAdapterV1Routes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/SyscallServer.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/AdapterOperationLedgerRepositoryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/sdk/v1/transport/JavaSdkLoopbackWorker.java`; `aios-sdk-python/tests/process_worker.py`; `aios-sdk-python/tests/real_neuron_conformance.py`; `docs/contracts/adapter-operation-ledger-v1.md` | Java 21：`mvn -DskipTests package` BUILD SUCCESS（09:15:46）；随后同一最终 Jar 下 `mvn "-Dtest=AdapterOperationLedgerRepositoryTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test`，24 tests，0 failure/error/skipped，BUILD SUCCESS（09:14:57）；CPython：`python -m unittest discover -s tests -t . -v`，22 tests，0 failure/error/skipped，exit 0；最终 Jar 真实 Neuron：`python -m unittest -v tests.real_neuron_conformance`，3 tests，0 failure/error/skipped，exit 0（14.983s）；两轮真实 Java/Python 独立 worker 在服务重启前后均完成 start/events/result/cancel，durable ledger metrics 与 canonical reverse-link 回归通过；所有数据库均为 JUnit/进程临时目录，未访问公网/真实 Provider | v1 SDK 请求只有在已有 canonical Run、节点和作用域匹配时才桥接；SDK-only conformance 明确记录 `UNLINKED`，不创建虚假 Mission/Run/Evidence。adapter v1 请求不携带 RouteDecision/Delegation/PolicyDecision/Approval/Action，因此桥接 Evidence 保留 `EVIDENCE_GAP`，不宣称完整受管 Action 证据；真实外部 Provider、TLS/跨主机 Executor、完整 Mission runtime 仍 `NOT_PROVEN`。 |

本切片还修复了真实重启回归暴露的路由边界问题：`dispatch()` 的不可变响应 Map 在补充 `requestId/traceId` 前复制为可写 Map；跨进程重放 fixture 固定同一语义 start/cancel 时间，避免把合法的新 Lease 请求误当作同一幂等操作。生产层仍对相同 key + 不同语义 digest 返回 `IDEMPOTENCY_CONFLICT`。完整设计、表、事务和限制见 `docs/contracts/adapter-operation-ledger-v1.md`。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -DskipTests package
mvn "-Dtest=AdapterOperationLedgerRepositoryTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test
cd E:\ouisani\aios-sdk-python
$env:JAVA = "D:\JDKS\bin\java.exe"
python -m unittest discover -s tests -t . -v
python -m unittest -v tests.real_neuron_conformance
```

下一张可立即执行任务：若继续扩大该边界，应先给 adapter 请求增加经验证的 canonical Action/Delegation/PolicyDecision/Approval context，再独立补完整 Evidence 反查；不得把当前 v1 operation PASS 扩大为全产品副作用治理或生产 Provider PASS。

## P4-03-OPERATION-CANONICAL-CONTEXT-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-OPERATION-CANONICAL-CONTEXT-01 | PASS（v1 operation 的 canonical Action/Delegation/PolicyDecision/Approval context 验证与 Evidence 双向反查） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/operation/CanonicalGovernanceContext.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterOperationLedgerRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/{AdapterOperationLedgerMigrations,ControlPlaneMigrations}.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LocalAdapterV1OperationService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/network/AgentAdapterV1Routes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/adapter/AgentAdapter.java`; `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/{CanonicalGovernanceContext,RunnerContext}.java`; `neuron-java/src/main/resources/contracts/agent-adapter/v1/agent-adapter-v1.schema.json`; `aios-sdk-python/neuron_executor_v1/{protocol.py,__init__.py}`; 对应 Java/Python 回归测试；`docs/contracts/adapter-operation-ledger-v1.md` | Java 21：`mvn "-Dtest=AdapterOperationLedgerRepositoryTest,AgentAdapterV1SchemaTest,JavaSdkApiCompatibilityTest" test`，16 tests，0 failure/error/skipped，BUILD SUCCESS（00:01:42）；结果 digest JOIN 加固后 `mvn "-Dtest=AdapterOperationLedgerRepositoryTest" test`，7 tests，0 failure/error/skipped，BUILD SUCCESS（00:23:26）；最终扩展 Adapter 回归 `mvn "-Dtest=AdapterOperationLedgerRepositoryTest,AgentAdapterV1SchemaTest,JavaSdkApiCompatibilityTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test`，36 tests，0 failure/error/skipped，BUILD SUCCESS（00:19:37）；`mvn -version` 显示 Maven 3.9.9 / Java 21.0.9（`D:\JDKS`），最终 `mvn -DskipTests package` BUILD SUCCESS（00:18:11）；Python `python -m unittest discover -s tests -t . -v`，24 tests，0 failure/error/skipped，exit 0；最终 Jar 上 `JAVA=D:\JDKS\bin\java.exe; python -m unittest -v tests.real_neuron_conformance`，3 tests，0 failure/error/skipped，35.604s，exit 0；`git diff --check` 无输出 | `governanceContext` 是引用与摘要，不是 SDK 自授权；只有同一 SQLite 事务内精确命中组织/Run/节点/AgentInstance/Executor/ResourceSpace、Action digest、完整活动 Delegation parent chain、PolicyDecision 与 Approval 的状态/TTL 后才写 `VERIFIED` Evidence。缺 context 或不匹配的 canonical Run 保持 `EVIDENCE_GAP`/拒绝，不伪造 ID；result 只有完整作用域唯一命中真实 `execution_result_facts` 与匹配的 canonical `execution_action_facts.action_digest` 才补链。SDK-only 请求仍 `UNLINKED`；真实外部 Provider、TLS/跨主机信任、全产品旧副作用入口和完整 Mission runtime 仍 `NOT_PROVEN` | |

本切片把 canonical context 同时加入 Java/Python v1 start wire、追加 migration v44/v45 和 durable operation/run facts；Action digest 被单独持久化并参与反查。`EvidenceRepository` 与 adapter operation ledger 都提供按 operation、Action、Delegation、PolicyDecision、Approval、Result 的组织/Run 作用域反查。回归覆盖跨组织/跨 Run、digest 不一致在任何 operation fact 提交前拒绝、重启读取、唯一真实 Result 反查、重复 idempotency 和 evidence link 双向一致性。Java/Python 使用同一引用摘要向量测试，未把自报 resultId、Throwable、Secret 或自然语言状态当作证据。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn "-Dtest=AdapterOperationLedgerRepositoryTest,AgentAdapterV1SchemaTest,JavaSdkApiCompatibilityTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test
mvn -DskipTests package
cd E:\ouisani\aios-sdk-python
$env:JAVA = "D:\JDKS\bin\java.exe"
python -m unittest discover -s tests -t . -v
python -m unittest -v tests.real_neuron_conformance
```

下一张可立即执行任务：若继续扩大 v1 operation，应将 canonical context 从真实 `AdapterExecutionService`/Run application boundary 传入并覆盖剩余 legacy sender；不得把本切片的 `VERIFIED` 证据扩大为全产品 Action 治理或真实外部 Provider `PASS`。

## P4-03-REAL-RUN-CANONICAL-CONTEXT-A2A-SENDER-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-REAL-RUN-CANONICAL-CONTEXT-A2A-SENDER-01 | PASS（真实 AdapterExecutionService/Run 边界接入 canonical context；`A2aFederation#bridgeToLocalAgent` 精确旧 sender fail-closed 收口） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterExecutionService.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterOperationLedgerRepository.java`; `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/LocalAlphaHeterogeneousE2ETest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationLegacyBoundaryTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; 本账本 | Java 21：`mvn \"-Dtest=LocalAlphaHeterogeneousE2ETest,A2aFederationLegacyBoundaryTest,A2aFederationRemoteIngressTest\" test`，13 tests，0 failure/error/skipped，BUILD SUCCESS（01:16，13:06:06）。独立 Python Executor 的 3 个 Local Alpha 测试仍通过；同一测试直接反查已完成 `ActionRecord` 的 Action digest、Delegation、PolicyDecision、Approval，以及 operation ledger 按 Action/Delegation/PolicyDecision/Approval/Evidence 的 VERIFIED 引用；A2A 兼容开关开启时 `TASK_DELEGATE` mailbox 仍为 0。 | `AdapterExecutionService` 的 adapter `start` 仍是 hold/preflight 假设，真正受管 result 请求前才进入 durable Action claim；外部 HTTP/MCP/Browser/Process、其它 A2A sender、完整跨进程 canonical Run 执行和生产 Provider 仍 `NOT_PROVEN`。`broadcastToLocalAgents` 仍是显式兼容旁路，不能把本轮单 sender 收口解释为全产品 100% 治理。 |

本轮真实边界流程为：RunApplicationService 提供已解析 Route/AgentInstance/Lease，
AdapterExecutionService 从 adapter 返回的结构化 ActionRequest 结合真实 delegation/policy/
approval 引用构造 `CanonicalGovernanceContext`；同一 SQLite composition 注入的 Action
Ledger 先 claim，operation ledger 再验证并持久化 context，result 只接受同一作用域和 action
digest 的 canonical result fact。所有失败保持 fail-closed，`IN_DOUBT` 不自动重试。A2A 的
旧 `bridgeToLocalAgent` 不再直接调用 TeamRegistry；未携带 canonical AgentMessageEnvelope
的 `TASK_DELEGATE` 即使启用兼容开关也拒绝，结构化 ingress 继续作为唯一投影入口。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=LocalAlphaHeterogeneousE2ETest,A2aFederationLegacyBoundaryTest,A2aFederationRemoteIngressTest" test
```

下一张可立即执行任务：按相同 canonical Run/identity/delegation 边界迁移
`A2aFederation#broadcastToLocalAgents` 或下一个精确旧 sender；其它入口继续逐项补 fail-closed、
幂等和 Evidence 反查，不扩大本轮 PASS 范围。

补充收口证据（同一工作日）：`mvn \"-Dtest=LocalAlphaHeterogeneousE2ETest\" test` 于
13:15:38 运行 3 tests、0 failure/error/skipped；`mvn \"-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,A2aFederationLegacyBoundaryTest,AdapterOperationLedgerRepositoryTest\" test`
于 13:17:54 运行 15 tests、0 failure/error/skipped；之后 `mvn -DskipTests package`
于 13:17:20 BUILD SUCCESS。第二次边界回归实际从两个独立测试 Executor 的同一临时 SQLite
读取 Action/operation/Evidence；它不是只检查源代码存在性。

## P4-03-REAL-RUN-CANONICAL-CONTEXT-A2A-BROADCAST-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-REAL-RUN-CANONICAL-CONTEXT-A2A-BROADCAST-01 | PASS（`A2aFederation#broadcastToLocalAgents` 精确旧 sender 已迁移到 canonical message/evidence 边界） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/StructuredA2aMessageIngress.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationBroadcastBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationLegacyBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aRemoteIngressArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md` | Java 21：`mvn "-Dtest=A2aFederationBroadcastBoundaryTest,A2aFederationLegacyBoundaryTest,A2aRemoteIngressArchitectureTest,AdapterOperationLedgerRepositoryTest" test` 于 20:37:15 完成，33 tests、0 failure/error/skipped，BUILD SUCCESS；`mvn -DskipTests package` 于 15:03:15 BUILD SUCCESS；此前同一源码的扩展回归 43 tests、0 failure/error/skipped（14:53:05）；`mvn -version` 为 Maven 3.9.9 / Java 21.0.9；`git diff --check` 无输出 | raw broadcast 即使打开 legacy flag 也返回 `A2A_CANONICAL_CONTEXT_REQUIRED`，mailbox 投递和 Action Ledger 写入均为 0；canonical broadcast 先经 AgentMessageService 的 Run/Organization/AgentInstance/Delegation/sequence 校验，再写 composition 注入的 Evidence（可按 `agent_message_id` 和 Delegation 反查），最后才做单向旧 mailbox projection；广播没有 ActionRequest/RouteDecision/PolicyDecision/Approval，故不伪造 Action Ledger 行，真实受管 Action 仍必须进入 GovernedToolExecutor/AdapterExecutionService | 这是一个精确旧 sender 的收口，不代表其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口或全产品 Action 已治理；跨主机真实 A2A、外部 Provider/TLS 和完整跨进程 Run 执行仍 `NOT_PROVEN`。Evidence 写入失败会保留 canonical message 事实并阻止兼容投影，等待后续补偿边界，不自动重放副作用 |

本轮边界：`broadcastToLocalAgents` 不再调用 `TeamRegistry.broadcast`。结构化 `AgentMessageEnvelope` 的持久消息是唯一消息事实源，`ArtifactEvidenceApplicationService` 负责同一作用域的 Evidence 反查；旧 TeamRegistry 只作为 canonical message 成功后的兼容投影。测试证明同一 messageId 重复输入只产生一条投影和一条 Evidence，且不会凭空 claim Action Ledger；无 Run/身份/委派作用域的 raw payload 不会进入任何投递路径。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=A2aFederationBroadcastBoundaryTest,A2aFederationLegacyBoundaryTest,A2aRemoteIngressArchitectureTest,AdapterOperationLedgerRepositoryTest" test
mvn -DskipTests package
git diff --check
```

下一张可立即执行任务：按同一 canonical context、event ledger 和 Evidence 反查边界迁移下一个精确旧 A2A/AgentMailbox sender；继续逐入口收口，不能把本切片扩大为全产品治理 PASS。

## P2-10-TEAMMANAGER-DELETE-CONTROL-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMMANAGER-DELETE-CONTROL-01 | PASS（`TeamManager#deleteTeam` 精确旧 sender 已接入 canonical context、durable event ledger 与 Evidence 反查边界） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamTerminationMessageSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamTerminationSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamTerminationSenderTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerTerminationArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn "-Dtest=CanonicalTeamTerminationSenderTest,TeamManagerLegacyBoundaryTest,TeamManagerTerminationArchitectureTest,WorkflowControlMessageSenderTest,AgentMessageServiceTest,CanonicalTeamRegistryMessageGatewayTest,SideEffectArchitectureTest" test`，26 tests，0 failure/error/skipped，BUILD SUCCESS（21:21:21）；`mvn -DskipTests compile`，BUILD SUCCESS（21:21:30）；`git diff --check` 无输出 | `TeamManager#requestShutdown`、其它旧 A2A/AgentMailbox sender、Process/MCP/Remote/Browser/VFS 入口、真实 Provider 成本和全产品 Action 治理仍为 `NOT_PROVEN`。本切片的 recording gateway 只是真实旧投影的测试替身；生产 composition 使用 `CanonicalTeamRegistryMessageGateway`。控制终止消息不是 Tool Action，故不凭空写 Action Ledger；受管副作用仍须走 GovernedToolExecutor。 |

本切片的正向流程要求 TeamManager 为每个成员提供完整 CONTROL/POISON_PILL Envelope；sender 按 sequence 稳定排序，先由 `AgentMessageService` 原子写入 AgentMessage、Timeline 和 transactional outbox，再由 `ArtifactEvidenceApplicationService` 写入带 `agentMessageId`/`delegationId` 的 Evidence，随后以 `agent_message_audit` 持久 claim 才执行旧 Mailbox 单向投影。投影失败不删除团队；已接受 claim 在 sender 重建后只返回幂等结果，不重复投递。旧两参数 `deleteTeam` 在任何 Registry/Mailbox 访问前拒绝。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=CanonicalTeamTerminationSenderTest,TeamManagerLegacyBoundaryTest,TeamManagerTerminationArchitectureTest,WorkflowControlMessageSenderTest,AgentMessageServiceTest,CanonicalTeamRegistryMessageGatewayTest,SideEffectArchitectureTest" test
mvn -DskipTests compile
git diff --check
```

下一张可立即执行任务：迁移 `TeamManager#requestShutdown` 或 inventory 中下一个精确旧 A2A/AgentMailbox sender；继续补 fail-closed、event/message 幂等和 Evidence 反查，不扩大本切片的 PASS 范围。

## P2-10-TEAMMANAGER-SHUTDOWN-REQUEST-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMMANAGER-SHUTDOWN-REQUEST-01 | PASS（`TeamManager#requestShutdown` 精确旧 sender 已接入 canonical context、durable event ledger 与 Evidence 反查边界） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamShutdownRequestMessageSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownRequestSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/TeamTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownRequestSenderTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerShutdownArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn "-Dtest=CanonicalTeamShutdownRequestSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerLegacyBoundaryTest,TeamToolCanonicalBoundaryTest,CanonicalTeamTerminationSenderTest,WorkflowControlMessageSenderTest,AgentMessageServiceTest,CanonicalTeamRegistryMessageGatewayTest,SideEffectArchitectureTest" test`，39 tests，0 failure/error/skipped，BUILD SUCCESS（22:18:54）；`mvn -DskipTests compile`，BUILD SUCCESS（22:19:51）；`git diff --check` 无输出 | `TeamManager#approveShutdown` 仍通过旧 delete 兼容签名并因此 fail-closed；`rejectShutdown` 及其它旧 A2A/AgentMailbox sender、Process/MCP/Remote/Browser/VFS 入口、真实 Provider 成本和全产品 Action 治理仍为 `NOT_PROVEN`。recording gateway 仅为离线测试替身，生产 composition 注入真实 `CanonicalTeamShutdownRequestSender`/`CanonicalTeamRegistryMessageGateway`。控制请求是 AgentMessage 生命周期，不凭空写 Action Ledger；受管副作用仍须走 GovernedToolExecutor。 |

本切片将旧 QUESTION 发送改为：`ToolMessageContext.question(...)` 生成不可变 QUESTION envelope，
`TeamManager#requestShutdownWithCanonicalContext` 做成员/source/lead/delegation 预检，随后
`CanonicalTeamShutdownRequestSender` 先调用 `AgentMessageService` 原子写 AgentMessage、
Timeline 与 transactional outbox，再写带 `agentMessageId`/`delegationId` 的 Evidence，最后以
`agent_message_audit` claim 执行旧 Mailbox 单向 QUESTION projection。重复 sender 读取
ACCEPTED claim 返回幂等结果；FAILED/CLAIMED 返回 `TEAM_SHUTDOWN_PROJECTION_IN_DOUBT`，不自动
重放；旧三参数入口在 Registry/Mailbox 访问前返回
`TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED`。`TeamTool#shutdown_request` 已迁移到新入口。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=CanonicalTeamShutdownRequestSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerLegacyBoundaryTest,TeamToolCanonicalBoundaryTest,CanonicalTeamTerminationSenderTest,WorkflowControlMessageSenderTest,AgentMessageServiceTest,CanonicalTeamRegistryMessageGatewayTest,SideEffectArchitectureTest" test
mvn -DskipTests compile
git diff --check
```

下一张可立即执行任务：迁移 inventory 中下一个精确旧 A2A/AgentMailbox sender；若继续处理
`TeamManager#approveShutdown`，必须先设计带审批/lead 身份和同一 Team termination context 的
canonical 命令入口，不能直接恢复旧 `deleteTeam` 调用。

## P2-10-TEAMMANAGER-SHUTDOWN-APPROVAL-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMMANAGER-SHUTDOWN-APPROVAL-01 | PASS（`TeamManager#approveShutdown` 精确旧 sender 已接入 canonical request/approval、durable event ledger 与 Evidence 反查边界） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamShutdownApprovalMessageSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/TeamTool.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownApprovalSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownApprovalSenderTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerShutdownArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn "-Dtest=CanonicalTeamShutdownApprovalSenderTest,CanonicalTeamShutdownRequestSenderTest,CanonicalTeamTerminationSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerTerminationArchitectureTest,TeamToolCanonicalBoundaryTest" test` 于 22:37:54 完成，27 tests、0 failure/error/skipped，BUILD SUCCESS；此前 `mvn -DskipTests compile` 于 22:33:29 BUILD SUCCESS；本轮最终 `git diff --check` 待执行 | `TeamManager#rejectShutdown`、其它 TeamManager/FileMailbox/A2A sender、Process/MCP/Remote/Browser/VFS 入口、真实 Provider 成本和全产品 Action 治理仍为 `NOT_PROVEN`。本切片的 recording gateway 只是离线测试替身；生产 composition 注入真实 canonical sender/gateway。Team shutdown 是控制消息，不凭空写 Action Approval/PolicyDecision；受管副作用仍须走 GovernedToolExecutor。 |

本切片将旧 approval 路径改为：`TeamManager#approveShutdown(String,String)` 在任何删除或
Mailbox 访问前固定返回 `TEAM_SHUTDOWN_APPROVAL_CANONICAL_CONTEXT_REQUIRED`；新的
`approveShutdownWithCanonicalContext` 只接收已持久化 QUESTION 的稳定 messageId，以及由 lead
发送、以该请求为 causation 的 ANSWER/`ALLOW_ONCE` envelope。`CanonicalTeamShutdownApprovalSender`
校验 lead、成员、Organization/Run/Plan、请求因果、Delegation 和 canonical delivery，先写
AgentMessage、Timeline、transactional outbox，再写带 `agentMessageId`/`delegationId` 的 Evidence，
用 durable projection claim 后才向旧 mailbox 投影；随后复用既有 `CanonicalTeamTerminationSender`
发送确定性派生的 CONTROL/POISON_PILL。重复 approval/termination 不重复投递；投影或终止失败
进入 in-doubt，团队不删除、不自动重放。`TeamTool#shutdown_approve` 已要求显式 message context
和请求目标，禁止调用旧签名。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn "-Dtest=CanonicalTeamShutdownApprovalSenderTest,CanonicalTeamShutdownRequestSenderTest,CanonicalTeamTerminationSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerTerminationArchitectureTest,TeamToolCanonicalBoundaryTest" test
mvn -DskipTests compile
git diff --check
```

下一张可立即执行任务：继续迁移精确清单中的 `TeamManager#rejectShutdown` 或下一个
`AgentMailbox`/A2A sender；仍需沿同一 canonical context、event ledger 和 Evidence 反查边界
逐项推进，不能把本切片扩大为全产品治理 PASS。

## P2-10-TEAMMANAGER-SHUTDOWN-REJECTION-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMMANAGER-SHUTDOWN-REJECTION-01 | PASS（`TeamManager#rejectShutdown` 精确旧 sender 已接入 canonical context、durable event ledger 与 Evidence 反查边界） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamShutdownRejectionMessageSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolMessageContext.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/TeamTool.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownRejectionSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamShutdownApprovalSenderTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerShutdownArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -DskipTests compile` 于 22:47:05 BUILD SUCCESS；`mvn "-Dtest=CanonicalTeamShutdownApprovalSenderTest,CanonicalTeamShutdownRequestSenderTest,CanonicalTeamTerminationSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerTerminationArchitectureTest,TeamToolCanonicalBoundaryTest" test` 于 22:48:39 完成，31 tests、0 failure/error/skipped、BUILD SUCCESS；`mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,TeamManagerShutdownArchitectureTest,CanonicalTeamShutdownApprovalSenderTest" test` 于 22:49:14 完成，18 tests、0 failure/error/skipped、BUILD SUCCESS；输出 `P0-11-D default-profile side-effect bypass count: 0`；本轮 `git diff --check` 在文档更新后复跑 | `canonicalRejectionPersistsAnswerEvidenceAndDoesNotTerminateTeam` 验证 DENY Answer、真实 agentMessageId/delegationId Evidence 反查和 no-termination；duplicate、missing request、wrong causation/approver、projection in-doubt、旧签名 fail-closed 均有覆盖。测试中的 RecordingGateway 仅是旧 mailbox 的离线替身，生产 composition 注入 `CanonicalTeamRegistryMessageGateway`。 | 其它 TeamManager/FileMailbox/A2A sender、Process/MCP/Remote/Browser/VFS 入口、真实 Provider 成本和全产品 Action 治理仍为 `NOT_PROVEN`；本切片的 Team shutdown 控制消息不伪造 Action/Policy/Approval 事实。默认旁路数量保持现状，未借测试减少 allowlist。 |

本轮边界：`TeamManager#rejectShutdown` 旧调用在任何 mailbox 副作用前拒绝；canonical sender 读取已持久化 QUESTION，要求 lead 的结构化 `ANSWER/DENY` 与同一 Request/Organization/Run/Plan/Delegation 链，先持久化 AgentMessage、Timeline、outbox 和 Evidence，再以 durable claim 单向投影旧 mailbox。拒绝结果保持团队，拒绝重复只返回幂等结果；投影失败保持 in-doubt，不自动重放。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn "-Dtest=CanonicalTeamShutdownApprovalSenderTest,CanonicalTeamShutdownRequestSenderTest,CanonicalTeamTerminationSenderTest,TeamManagerShutdownArchitectureTest,TeamManagerTerminationArchitectureTest,TeamToolCanonicalBoundaryTest" test
mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,TeamManagerShutdownArchitectureTest,CanonicalTeamShutdownApprovalSenderTest" test
mvn -DskipTests compile
git diff --check
```

下一张可立即执行任务：按精确 allowlist 迁移下一个 `TeamManager`/`FileMailbox`/A2A sender；继续复用
canonical context、event ledger 和 Evidence 反查边界，不扩大本切片或阶段出口的 PASS 范围。

## P2-10-SECURITY-AUDIT-REPORT-CANONICAL-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-SECURITY-AUDIT-REPORT-CANONICAL-01 | PASS（仅 `SecurityAuditorAgent#sendVulnerabilityReports` 的旧报告 sender 精确切片） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/security/redteam/SecurityAuditReportMessageSender.java`; `neuron-java/src/main/java/com/ouisani/aios/core/security/redteam/SecurityAuditReportContext.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalSecurityAuditReportSender.java`; `neuron-java/src/main/java/com/ouisani/aios/user/apps/redteam/SecurityAuditorAgent.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/CanonicalSecurityAuditReportSenderTest.java`; `neuron-java/src/test/java/com/ouisani/aios/user/apps/redteam/SecurityAuditorAgentCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -DskipTests compile` 于 22:59:06 BUILD SUCCESS；`mvn "-Dtest=CanonicalSecurityAuditReportSenderTest,SecurityAuditorAgentCanonicalBoundaryTest" test` 于 23:00:24 运行 6 tests，0 failure/error/skipped，BUILD SUCCESS；补登记精确 allowlist 后 `mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,CanonicalSecurityAuditReportSenderTest,SecurityAuditorAgentCanonicalBoundaryTest" test` 于 23:11:39 运行 11 tests，0 failure/error/skipped，BUILD SUCCESS；输出 `P0-11-D default-profile side-effect bypass count: 0`；该架构扫描最新 inventory 为 229 个精确类/方法、362 次直接点；`git diff --check` 待本记录完成后执行 | `reportPersistsStructuredResultAndReverseLinkableEvidence` 验证真实 agentMessageId/delegationId 反查与敏感正文不出现在编码结果；重复 report 不二次投影；投影失败转 `SECURITY_REPORT_PROJECTION_IN_DOUBT` 且不自动重放；无 canonical context 在 Mailbox 前拒绝；源码架构测试确认旧 `MailMessage`、`TeamRegistry.getInstance().dispatch` 和 direct dispatch 已移除。测试使用临时 SQLite、本地 RecordingGateway 和 Fake verifier；未运行红队扫描、真实网络、LLM 或 Provider。 |

本切片将 `SecurityAuditorAgent#sendVulnerabilityReports` 的旧自由文本 Mailbox 发送改为显式注入的
`SecurityAuditReportContext` 与 `CanonicalSecurityAuditReportSender`。Context 固定
Organization/Run/Plan/AgentInstance/Delegation/sequence，RESULT 的 messageId 确定性派生；
`AgentMessageService` 先持久化结构化消息、Timeline/outbox，Evidence 记录真实消息与委派引用，
随后 durable claim 才允许单向旧 mailbox projection。缺少上下文、身份不一致、重复消息或投影
不确定时均不发送/不重放。该报告不是 Tool Action，不凭空创建 Approval/PolicyDecision/Action ID。

静态扫描器对 `CanonicalSecurityAuditReportSender#send` 及多行方法声明下的
`SecurityAuditorAgent#<class-initializer>` 各记录 1 个 `NETWORK_WRITE`；二者均以精确类/方法
allowlist 登记，不能解释为已经治理全部网络或研究副作用。默认 Profile bypass 仍为 0，旧
SecurityAuditor 的 Process/LLM/VFS 扫描仍不在本切片内。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn -DskipTests compile
mvn "-Dtest=CanonicalSecurityAuditReportSenderTest,SecurityAuditorAgentCanonicalBoundaryTest" test
mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,CanonicalSecurityAuditReportSenderTest,SecurityAuditorAgentCanonicalBoundaryTest" test
git diff --check
```

下一张可立即执行任务：按精确 allowlist 选择下一条旧 AgentMailbox/A2A 或副作用叶子（优先
`TeamRegistry#unregister`、`SecurityScanTool#call` 等单一入口），先补 fail-closed、幂等和
Evidence 反查；其它 Process/MCP/Remote/Browser/VFS、真实 Provider cost/budget、自动恢复和
全产品 Action 治理继续保持 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-SECURITYSCAN-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SECURITYSCAN-01 | PASS（`SecurityScanTool#call` 精确 Process/Docker 叶子已在直接入口 fail-closed；受治理 facade 才能注入一次性 token） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedExecutionToken.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolContext.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedToolExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/SecurityScanTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/tool/SecurityScanToolCanonicalBoundaryTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -DskipTests compile` 于 22:59:06 BUILD SUCCESS；`mvn "-Dtest=SecurityScanToolCanonicalBoundaryTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test` 于 23:23:03 运行 11 tests、0 failure/error/skipped、BUILD SUCCESS；`mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,SecurityScanToolCanonicalBoundaryTest,GovernedToolExecutorDurableLedgerTest" test` 于 23:24:52 运行 12 tests、0 failure/error/skipped、BUILD SUCCESS；输出 `P0-11-D default-profile side-effect bypass count: 0`；本轮 `git diff --check` 待文档更新后执行 | 直接调用拒绝发生在 `ProcessBuilder` 之前；token 与 actionId/digest 匹配且单次消费；Durable Ledger 既有跨崩溃/IN_DOUBT 回归通过。测试只用内存 probe 与临时 SQLite，未启动 Docker、访问网络、调用 LLM 或 Provider；本切片没有凭空添加 Evidence 记录，真实 Evidence 反查依赖已存在的 executor ledger boundary | `SecurityScanTool` 实际 Docker 扫描未运行，不能宣称该实验工具完整 GOVERNED/RECOVERABLE；其它 Process/MCP/Remote/Browser/VFS 入口、全产品 Action 证据、真实 Provider cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN`；默认 Profile 仍不装配该研究工具 |

本切片的唯一行为改变是为 Process/Docker 叶子增加治理 marker 边界：`GovernedToolExecutor` 在 Gate
（及已配置的 Durable Action Ledger claim）之后把不可构造的 `GovernedExecutionToken` 传入
`ToolContext`；`SecurityScanTool#call` 验证匹配的 action facts 并消费一次。旧/直接调用不再有任何
创建进程机会，返回结构化拒绝文本。未迁移的其它副作用入口没有被改动或隐藏，静态清单仍保持完整。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn -DskipTests compile
mvn "-Dtest=SecurityScanToolCanonicalBoundaryTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test
mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,SecurityScanToolCanonicalBoundaryTest,GovernedToolExecutorDurableLedgerTest" test
git diff --check
```

下一张可立即执行任务：按精确 allowlist 继续迁移一个未收口的 A2A/AgentMailbox 或
Process/MCP/Remote/Browser/VFS 入口；迁移前仍须补 fail-closed、幂等和 Evidence 反查。真实
Provider 成本必须另开真实 usage/cost boundary 工单，不能用 Fake Provider 结果冒充。

## P2-10-TEAMREGISTRY-UNREGISTER-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMREGISTRY-UNREGISTER-01 | PASS（`TeamRegistry#unregister` 旧 POISON_PILL 叶子已在 registry/mailbox 查找前 fail-closed；canonical termination cleanup 保持单向无二次信号） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamRegistry.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamRegistryUnregisterCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationLegacyBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationBroadcastBoundaryTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn "-Dtest=TeamRegistryUnregisterCanonicalBoundaryTest,A2aFederationLegacyBoundaryTest,A2aFederationBroadcastBoundaryTest,CanonicalTeamTerminationSenderTest,CanonicalTeamRegistryMessageGatewayTest,TeamManagerShutdownArchitectureTest" test` 于 23:37:25 运行 22 tests、0 failure/error/skipped、BUILD SUCCESS；旧调用拒绝、Agent 保持在线、mailbox 无新增消息、canonical cleanup 和 A2A 回归均通过；本轮 `git diff --check` 待文档更新后执行 | 该 slice 未持久化整个 TeamRegistry 生命周期；其它 FileMailbox/A2A/AgentMailbox sender、Process/MCP/Remote/Browser/VFS 入口、全产品 Action 证据、真实 Provider cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN`。A2A 测试清理改用已有 canonical cleanup helper；未启动真实 Agent/Provider/网络服务 |

本切片把旧 `TeamRegistry#unregister` 变为只读拒绝边界：没有 canonical Run/身份/委派/事件账本/
Evidence 上下文时，不查找 Agent、不投递旧 `POISON_PILL`、不移除 registry 项。真正的终止仍沿
`CanonicalTeamTerminationSender -> AgentMessageService -> Evidence -> durable projection claim ->
CanonicalTeamRegistryMessageGateway`，完成后只调用 `retireAfterCanonicalTermination` 做兼容清理。
这一步收口的是一个精确 lifecycle leaf，不是对所有 Team/FileMailbox/A2A 路径的总体声明。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn "-Dtest=TeamRegistryUnregisterCanonicalBoundaryTest,A2aFederationLegacyBoundaryTest,A2aFederationBroadcastBoundaryTest,CanonicalTeamTerminationSenderTest,CanonicalTeamRegistryMessageGatewayTest,TeamManagerShutdownArchitectureTest" test
git diff --check
```

下一张可立即执行任务：继续按精确 allowlist 迁移一个仍有真实执行调用的
FileMailbox/A2A/Process/MCP/Remote/Browser/VFS 入口；先补 fail-closed、幂等和 Evidence 反查。
真实 Provider 成本需另建 usage/cost 采集与持久归属边界，不能由本地 Fake 结果直接通过。

## P2-10-TEAMREGISTRY-DISPATCH-01（2026-09-01）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-TEAMREGISTRY-DISPATCH-01 | PASS（裸 `dispatch/broadcast` 已在查找/遍历前 fail-closed；canonical gateway 使用带上下文 projection，offline pending 保留上下文） | 2026-09-01 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamRegistry.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/CanonicalTeamRegistryMessageGateway.java`; 新增 `TeamRegistryDispatchCanonicalBoundaryTest` 并扩展 Gateway 测试；两份架构文档 | Java 21：定向回归于 23:54:18 运行 36 tests、0 failure/error/skipped、BUILD SUCCESS；架构/默认 Profile 于 23:55:16 运行 16 tests、0 failure/error/skipped、BUILD SUCCESS；`P0-11-D default-profile side-effect bypass count: 0`；本轮 `git diff --check` 待文档更新后重跑 | `HeartbeatScheduler` 仍调用旧 dispatch，现按 fail-closed 记录失败，需另开 canonical Run context 心跳迁移；其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、真实 Provider usage/cost/budget、自动恢复/跨进程完整 Run 仍 `NOT_PROVEN` |

本切片没有修改 P0-04 全局旁路数字或扩大 allowlist；`CanonicalTeamRegistryMessageGateway` 仍是兼容投影，不是事实源，canonical MessageService、Timeline/outbox、Evidence 和 durable claim 必须先成功。由于 `HeartbeatScheduler` 尚未具备相同上下文，不能把本轮 fail-closed 变更解释为 Heartbeat 已迁移。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=TeamRegistryDispatchCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,CanonicalTeamTerminationSenderTest,CanonicalTeamShutdownRequestSenderTest,CanonicalTeamShutdownApprovalSenderTest,CanonicalSecurityAuditReportSenderTest,A2aFederationLegacyBoundaryTest,A2aFederationBroadcastBoundaryTest" test
mvn "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,TeamRegistryDispatchCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,CanonicalTeamTerminationSenderTest" test
git diff --check
```

下一张可立即执行任务：迁移 `HeartbeatScheduler` 的精确旧 dispatch sender，先补 canonical Run/身份/sequence 上下文、fail-closed 与 Evidence 反查；随后继续 FileMailbox/A2A/Process/MCP/Remote/Browser/VFS 的单入口。真实 Provider 成本仍需独立的真实 usage/cost 采集证据，不能用 Fake Provider 或解析测试冒充。

## P3-02-LEGACY-BROWSER-VFS-CHROME-BRIDGE-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-BROWSER-VFS-CHROME-BRIDGE-01 | PASS（旧 `ChromeBridgeNode#write` 裸 WebSocket 叶子 fail-closed；`BrowserTool` 通过一次性 governed token 进入真实发送叶子） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/vfs/ChromeBridgeNode.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/BrowserTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/ChromeBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 两份迁移/架构文档 | Java 21：`mvn "-Dtest=ChromeBridgeCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test` 于 00:13:34 运行 16 tests、0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路计数 0；静态精确 allowlist 已更新 | 测试无浏览器扩展、网络或真实 Provider，只证明 token 边界；`BrowserWorkspaceManager#navigate`、其它 Browser/VFS/A2A/AgentMailbox/Process/MCP/Remote 入口及真实 Provider usage/cost/budget 仍 `NOT_PROVEN`；`git diff --check` 需在文档写入后重跑 |

本切片不声称全产品副作用已治理；实际网络发送仍是生产代码中的 `writeAfterGovernance`，
并由 `ToolContext` 注入的一次性 token 保护。旧入口继续作为兼容 API 但固定拒绝，避免没有
canonical Action/Policy/Approval/Evidence 时意外触发浏览器副作用。
## P3-02-LEGACY-VFS-HTTPNODE-01 / P3-02-LEGACY-VFS-WEBSOCKETNODE-01 / P3-02-LEGACY-REMOTE-VFS-DEVICE-WRITE-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-VFS-HTTPNODE-01 | PASS（旧 HTTP VFS 写入 fail-closed；真实发送仅在 governed leaf） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/vfs/HttpNode.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/HttpNodeCanonicalBoundaryTest.java`; allowlist 与两份边界文档 | 同一组合命令中的 `HttpNodeCanonicalBoundaryTest` 2 tests；组合总计 13 tests、0 failure/error/skipped、BUILD SUCCESS，Java 21 | 无公网请求；完整 VFS 调用方和真实 HTTP Connector 治理仍 `NOT_PROVEN` |
| P3-02-LEGACY-VFS-WEBSOCKETNODE-01 | PASS（旧 WebSocket VFS 写入及断线重放 fail-closed） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/vfs/WebSocketNode.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/WebSocketNodeCanonicalBoundaryTest.java`; allowlist 与两份边界文档 | 同一组合命令中的 `WebSocketNodeCanonicalBoundaryTest` 2 tests；组合总计 13 tests、0 failure/error/skipped、BUILD SUCCESS | 无真实 WebSocket 连接；`SyscallServer`/上层 canonical context 尚未迁移，完整 Browser/Remote/VFS 仍 `NOT_PROVEN` |
| P3-02-LEGACY-REMOTE-VFS-DEVICE-WRITE-01 | PASS（旧远程设备写入、离线缓冲和重连重放 fail-closed） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/vfs/RemoteDeviceMountNode.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/RemoteDeviceMountNodeCanonicalBoundaryTest.java`; allowlist 与两份边界文档 | 同一组合命令中的 `RemoteDeviceMountNodeCanonicalBoundaryTest` 2 tests；组合总计 13 tests、0 failure/error/skipped、BUILD SUCCESS | 无真实远程设备/跨进程连接；信任锚、A2A/AgentMailbox 及真实 Remote 仍 `NOT_PROVEN` |

组合验证命令：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn "-Dtest=RemoteDeviceMountNodeCanonicalBoundaryTest,WebSocketNodeCanonicalBoundaryTest,HttpNodeCanonicalBoundaryTest,ChromeBridgeCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test
git diff --check
```

本组实现是生产代码中的真实 leaf boundary 加本地负面测试，不是用 Mock 替代生产网络；
测试只避免实际连接和副作用。`HeartbeatScheduler`、其它 A2A/AgentMailbox、Process/MCP/Remote/
Browser/VFS 入口与真实 Provider usage/cost/budget 仍需逐入口处理。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-01 | PASS（精确 `DesktopNotifyNode` Process/VFS 叶子 fail-closed；真实通知调用仅在一次性 governed token 后） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/vfs/DesktopNotifyNode.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/DesktopNotifyNodeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | `mvn "-Dtest=DesktopNotifyNodeCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`：Java 21，2026-09-02 09:09:10，17 tests、0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；本次报告为 `target/surefire-reports` 当前运行生成 | 生产默认 sender 仍可调用真实平台通知，但本次未启动宿主命令；测试使用本地 recording sender。完整上层 canonical Evidence 反查、其它 A2A/AgentMailbox/Process/MCP/Remote/Browser/VFS、真实 Provider cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN` |

行为摘要：raw `write` 不解析、不计数、不启动宿主进程；`writeGoverned` 先消费不可伪造的一次性
`GovernedExecutionToken`，再执行 payload/通知；token 缺失、重复或 payload 非法时真实调用计数为
0。该历史切片的 ProcessBuilder 当时仍登记在 `execCommandAfterGovernance`，随后由
`P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01` 下沉到精确的 `startNativeProcess`；
`SideEffectArchitectureTest` 的 allowlist 只增加精确方法项，没有包通配或 target/vendor 扫描。
`TeamManager#approveShutdown` 仍保持前一切片的 canonical approval/evidence 边界和旧入口拒绝，
本轮未覆盖它。

可复制验证：

```powershell
cd E:\ouisani\neuron-java
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -version
mvn "-Dtest=DesktopNotifyNodeCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test
git diff --check
```

下一张可立即执行任务：继续从精确 allowlist 迁移 `HeartbeatScheduler` 的 canonical Run/身份/
sequence dispatch，或选择下一个单一 Process/MCP/Remote/Browser/VFS/A2A sender；真实 Provider
成本必须另设真实 usage/cost/accounting boundary，并在具备受控凭据和 Provider 回报后验证，不能
用 Fake Provider 或本地解析冒充 PASS。

## P2-10-AGENT-MAILBOX-DELIVERY-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-AGENT-MAILBOX-DELIVERY-01 | PASS（裸 `AgentMailbox#deliver` 已拒绝；canonical projection 才能入队） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/team/AgentMailbox.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamRegistry.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyAgentMailboxProjection.java`; 新增 `neuron-java/src/test/java/com/ouisani/aios/core/team/AgentMailboxCanonicalBoundaryTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=AgentMailboxCanonicalBoundaryTest,LegacyAgentMailboxProjectionTest,TeamRegistryDispatchCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,HeartbeatSchedulerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` 于 2026-09-02 09:30:22，21 tests、0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；Surefire 报告为本次运行生成 | legacy mailbox 仍只是内存兼容投影，不是事实源；Heartbeat 的真实 canonical dispatcher 尚未安装；其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口、真实 Provider usage/cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN` |

本切片完成一个精确 AgentMailbox 执行叶子的防旁路收口。`CanonicalDelivery` 只携带摘要性关联
字段，不能替代上游 AgentMessage/Evidence 持久化；测试替身没有访问外部 Agent、网络、LLM 或
Provider。`TeamManager#approveShutdown` 的 canonical approval/evidence 切片已在先前任务完成，
本轮仅收口其下游 mailbox 叶子。

下一张可立即执行任务：继续从精确 allowlist 迁移一个尚未收口的 Process/MCP/Remote/Browser/VFS
入口（优先带现有调用方 seam 的叶子），或在拥有真实 Run/identity/delegation provider 后安装
Heartbeat canonical composition；真实 Provider 成本必须单独建立受控 usage/cost/accounting 证据边界。

## P2-10-HEARTBEAT-CANONICAL-SENDER-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P2-10-HEARTBEAT-CANONICAL-SENDER-01 | PASS（`HeartbeatScheduler#executeHeartbeat` 不再直接构造/投递裸 MailMessage；无 canonical dispatcher 时拒绝且不重试） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/lifecycle/HeartbeatScheduler.java`; `neuron-java/src/test/java/com/ouisani/aios/core/lifecycle/HeartbeatSchedulerCanonicalBoundaryTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn "-Dtest=HeartbeatSchedulerCanonicalBoundaryTest,TeamRegistryDispatchCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorDurableLedgerTest" test` 于 2026-09-02 09:21:57 运行 17 tests、0 failure/error/skipped、BUILD SUCCESS；`P0-11-D default-profile side-effect bypass count: 0`；本次 Surefire 报告为本轮生成 | 默认 composition 尚未安装真正的 canonical Heartbeat dispatcher，因为 scheduler 没有可验证的 Run/Organization/AgentInstance/Delegation provider；因此完整 Heartbeat Message/Timeline/outbox/Evidence 送达仍 `NOT_PROVEN`。其它 FileMailbox/A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、真实 Provider usage/cost/budget、自动恢复和跨进程执行仍 `NOT_PROVEN`；测试替身没有访问外部服务 |

本切片保留旧 scheduler 的调度/失败计数语义，但把旧 Mailbox 副作用替换成显式
`CanonicalHeartbeatDispatcher` port。缺少 dispatcher、空/异常返回和非法 reason code 都不能被当作
成功；`onHeartbeatFailure` 对 canonical context 缺失/dispatch 结果无效采用终止拒绝，不进行旧 sender
重试。已配置 dispatcher 的完整 canonical 验证与 Evidence 反查由后续拥有真实上下文的 composition
工单负责，不能由本地 callback 测试代替。

下一张可立即执行任务：在存在真实 canonical Run/identity/delegation provider 的前提下安装
Heartbeat dispatcher，或继续选择精确 allowlist 中的下一个 Process/MCP/Remote/Browser/VFS/A2A
入口；真实 Provider 成本仍需独立的受控 usage/cost/accounting 采集与外部证据。

## P3-02-LEGACY-PROCESS-RPA-CLOSE-WINDOW-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-CLOSE-WINDOW-01 | PASS（`HostRpaManager#closeWindow` 精确旧桌面/Process 叶子已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/ComputerUseTool.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=HostRpaManagerCanonicalBoundaryTest,AgentMailboxCanonicalBoundaryTest,LegacyAgentMailboxProjectionTest,TeamRegistryDispatchCanonicalBoundaryTest,CanonicalTeamRegistryMessageGatewayTest,HeartbeatSchedulerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，25 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 09:41:32）；默认 Profile 旁路 0；`git diff --check` 本轮文档补写后复验 | 仅 `closeWindow` 叶子通过；其它 RPA、Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`。测试使用 recording sender/禁用 AWT，不是桌面或 Provider 真实运行；真实 Provider usage/cost/budget 仍没有外部账户证据。 |

本切片将旧 `closeWindow(SecurityToken,String)` 改为执行前拒绝，实际宿主 `wmctrl` 仅能从
`closeWindowGoverned` 进入，并要求既有 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`。`ComputerUseTool`
不创建新凭据，只传递 `ToolContext` marker；后续叶子收口已将唯一 `ProcessBuilder` 下沉到精确的
`HostRpaManager#startNativeProcess`（原 `executeCloseWindowCommandAfterGovernance` 仅保留受治理后的等待），没有包级豁免。边界测试覆盖旧入口、
缺失/重复 marker、空标题和非 SYS_ADMIN，真实宿主调用计数均为 0。`TeamManager#approveShutdown`
及其 canonical approval/evidence 切片已在先前任务完成，本轮不重复修改。

下一张可立即执行任务：继续从精确 allowlist 收口 `HostRpaManager#activateWindow` 或
`#listWindows` 等单一 RPA/Process 叶子；真实 Provider 成本需另设受控 usage/cost/accounting
边界，并在有真实凭据和 Provider 回报时取得外部证据，不能由 Fake/回环测试替代。

## P3-02-LEGACY-PROCESS-RPA-LIST-WINDOWS-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-LIST-WINDOWS-01 | PASS（`HostRpaManager#listWindows` 精确旧桌面/Process 查询叶子已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/ComputerUseTool.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`，22 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 09:52:05）；默认 Profile 旁路 0；本次 Surefire 报告由该运行生成 | 仅 `listWindows` 叶子通过；其它 RPA、Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`。测试使用 recording sender/禁用 AWT，不是桌面或 Provider 真实运行；真实 Provider usage/cost/budget 没有外部账户证据。 |

本切片把旧 `listWindows(SecurityToken)` 改为执行前拒绝，实际 `wmctrl`/`xdotool` 只从
`listWindowsGoverned` 进入，并要求既有 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`。
`ComputerUseTool` 不创建新凭据，只传递 `ToolContext` marker；后续叶子收口已将唯一
`ProcessBuilder` 下沉到精确的 `HostRpaManager#startNativeProcess`，原
`executeListWindowsCommandAfterGovernance` 只保留受治理后的查询/等待，没有包级豁免。测试覆盖旧入口、
缺失 marker 及既有 close/activate 边界，真实宿主调用计数为 0。`TeamManager#approveShutdown`
及其 canonical approval/evidence 切片已在先前任务完成，本轮不重复修改。

下一张可立即执行任务：继续从精确 allowlist 收口 `HostRpaManager#minimizeWindow` 或
`#maximizeWindow` 等单一 RPA/Process 叶子；真实 Provider 成本需另设受控 usage/cost/accounting
边界，并在有真实凭据和 Provider 回报时取得外部证据，不能由 Fake/回环测试替代。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-WINDOW-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-WINDOW-01 | PASS（`HostRpaManager#maximizeWindow` 精确旧桌面/Process 叶子已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/ComputerUseTool.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`，26 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 10:02:33）；默认 Profile 旁路 0；本次 Surefire 报告由该运行生成 | 仅 `maximizeWindow` 叶子通过；其它 RPA、Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`。测试使用 recording sender/禁用 AWT，不是桌面或 Provider 真实运行；真实 Provider usage/cost/budget 没有外部账户证据。 |

本切片把旧 `maximizeWindow(SecurityToken,String)` 改为执行前拒绝，实际 `wmctrl` 只从
`maximizeWindowGoverned` 进入，并要求既有 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`。
`ComputerUseTool` 不创建新凭据，只传递 `ToolContext` marker；该历史切片的 allowlist 曾精确
登记 `HostRpaManager#executeMaximizeWindowCommandAfterGovernance`，随后由叶子收口切片迁移到共享
`HostRpaManager#startNativeProcess`，没有包级豁免。测试覆盖旧入口、缺失 marker 及既有 close/
activate/list/minimize 边界，真实宿主调用计数为 0。`TeamManager#approveShutdown`
及其 canonical approval/evidence 切片已在先前任务完成，本轮不重复修改。

下一张可立即执行任务：继续从精确 allowlist 收口下一条单一 Process/MCP/Remote/Browser/VFS 或
A2A/AgentMailbox 入口；真实 Provider 成本需另设受控 usage/cost/accounting 边界，并在有真实凭据
和 Provider 回报时取得外部证据，不能由 Fake/回环测试替代。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-WINDOW-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-ACTIVATE-WINDOW-01 | PASS（`HostRpaManager#activateWindow` 精确旧桌面/Process 叶子已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/ComputerUseTool.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`，20 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 09:47:51）；默认 Profile 旁路 0；本次 Surefire 报告由该运行生成 | 仅 `activateWindow` 叶子通过；其它 RPA、Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`。测试使用 recording sender/禁用 AWT，不是桌面或 Provider 真实运行；真实 Provider usage/cost/budget 没有外部账户证据。 |

本切片把旧 `activateWindow(SecurityToken,String)` 改为执行前拒绝，实际 `wmctrl`/`xdotool` 只从
`activateWindowGoverned` 进入，并要求既有 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`。
`ComputerUseTool` 不创建新凭据，只传递 `ToolContext` marker；后续叶子收口已将唯一
`ProcessBuilder` 下沉到精确的 `HostRpaManager#startNativeProcess`，原
`executeActivateWindowCommandAfterGovernance` 只保留受治理后的命令编排，没有包级豁免。测试覆盖旧入口、
缺失/重复 marker、空标题和既有非 SYS_ADMIN 约束，真实宿主调用计数为 0。`TeamManager#approveShutdown`
及其 canonical approval/evidence 切片已在先前任务完成，本轮不重复修改。

下一张可立即执行任务：继续从精确 allowlist 收口 `HostRpaManager#listWindows` 或
`#minimizeWindow` 等单一 RPA/Process 叶子；真实 Provider 成本需另设受控 usage/cost/accounting
边界，并在有真实凭据和 Provider 回报时取得外部证据，不能由 Fake/回环测试替代。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-WINDOW-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-MINIMIZE-WINDOW-01 | PASS（`HostRpaManager#minimizeWindow` 精确旧桌面/Process 叶子已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/ComputerUseTool.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`，24 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 09:57:43）；默认 Profile 旁路 0；本次 Surefire 报告由该运行生成 | 仅 `minimizeWindow` 叶子通过；其它 RPA、Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`。测试使用 recording sender/禁用 AWT，不是桌面或 Provider 真实运行；真实 Provider usage/cost/budget 没有外部账户证据。 |

本切片把旧 `minimizeWindow(SecurityToken,String)` 改为执行前拒绝，实际 `xdotool` 只从
`minimizeWindowGoverned` 进入，并要求既有 SYS_ADMIN 身份和一次性 `GovernedExecutionToken`。
`ComputerUseTool` 不创建新凭据，只传递 `ToolContext` marker；该历史切片的 allowlist 曾精确
登记 `HostRpaManager#executeMinimizeWindowCommandAfterGovernance`，随后由叶子收口切片迁移到共享
`HostRpaManager#startNativeProcess`，没有包级豁免。测试覆盖旧入口、缺失 marker 及既有 close/
activate/list 边界，真实宿主调用计数为 0。`TeamManager#approveShutdown`
及其 canonical approval/evidence 切片已在先前任务完成，本轮不重复修改。

下一张可立即执行任务：继续从精确 allowlist 收口 `HostRpaManager#maximizeWindow` 等单一
RPA/Process 叶子；真实 Provider 成本需另设受控 usage/cost/accounting 边界，并在有真实凭据和
Provider 回报时取得外部证据，不能由 Fake/回环测试替代。

## P3-02-LEGACY-REMOTE-SESSION-SEND-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SESSION-SEND-01 | PASS（`RemoteSessionManager#sendMessage` 精确旧 Remote 发送叶子已移到显式 canonical boundary） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/RemoteSessionManager.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/RemoteSessionManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与架构/迁移文档 | Java 21：`mvn "-Dtest=RemoteSessionManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,StructuredA2aRemoteSenderTest,A2aFederationRemoteIngressTest" test`，21 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 10:11:54）；默认 Profile 旁路 0；allowlist 仅有精确 `sendMessageGoverned` 点；本次文档补写后另行执行 `git diff --check` | 仅 raw `sendMessage` 叶子通过；旧 permission-response overload 仍 fail-closed 但未接入真实 canonical composition。其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS 入口与完整 caller Evidence 反查仍 `NOT_PROVEN`；真实 Provider usage/cost/budget、真实 Remote 执行仍没有外部证据。 |

本切片把远程消息的 transport 写入收束到一个注入的 `CanonicalRemoteMessageSender`。字符串旧入口
只记录脱敏原因并拒绝；`sendMessageGoverned` 验证不可变的 Organization/Run/Agent/Delegation/
event/sequence/trace 上下文后才委托。sender 的契约要求应用组合层先完成授权、durable event ledger
claim 和 Evidence，再实际发送；测试 sender/transport 只是离线替身，不代表真实远程或 Provider 通过。

下一张可立即执行任务：继续从精确 allowlist 处理 `McpStdioTransport#doStart` 或
`A2aFederation#sendMessage` 之一，先为该入口补 fail-closed、幂等和 Evidence 反查测试；真实
Provider 成本必须另设受控 usage/cost/accounting 任务，只有有授权的真实 Provider 回报才能取得
外部证据。

## P3-02-LEGACY-MCP-STDIO-PROCESS-START-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-STDIO-PROCESS-START-01 | PASS（`McpStdioTransport#start` 精确旧 MCP Process 叶子已收束到 canonical boundary） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpStdioTransport.java`; `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`; `neuron-java/src/main/java/com/ouisani/aios/core/mcp/DurableMcpProcessStartBoundary.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/McpStdioTransportCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与架构/迁移文档 | `mvn -q "-Dtest=McpStdioTransportCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`：3 个测试类通过、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 10:29，Java 21）；默认 Profile 旁路 0 | 仅 stdio Process 启动叶子通过；其它 MCP/HTTP、A2A/AgentMailbox、Process、Remote、Browser/VFS caller 与真实外部 MCP 仍 `NOT_PROVEN`。测试使用 fake Process/recording starter，不是外部 Provider/网络证据；真实 Provider usage/cost/budget 仍没有授权账户和账单证据。 |

真实 `ProcessBuilder` 只在 `McpStdioTransport#startNativeProcess` 保留；旧 `start` 在任何宿主进程
创建前拒绝。`startGoverned` 要求 action/token/server/event/command digest 及完整 Evidence
context，调用 `DurableMcpProcessStartBoundary` 进行 Action Ledger claim/replay/in-doubt；重复
action 不再创建第二个进程。`McpClient#connectGoverned` 复用同一入口，握手失败只返回脱敏 reason code。

下一张可立即执行任务：从精确 allowlist 迁移 `A2aFederation#sendMessage` 或另一个单一 MCP/Remote/
Browser/VFS 叶子；先补 fail-closed、幂等和 Evidence 反查测试。真实 Provider 成本需另设 usage/cost/
accounting 接口，并在用户提供授权凭据、可审计的 Provider usage 回报后进行外部验证；当前不能由
Fake/loopback 结果升级为真实 PASS。

## P3-02-LEGACY-MCP-CLIENT-REQUEST-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-CLIENT-REQUEST-01 | PASS（`McpClient#request("tools/call")` 与 stdio 裸 send 已收束） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`; `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpStdioTransport.java`; `neuron-java/src/main/java/com/ouisani/aios/core/mcp/GovernedMcpHttpTransport.java`; `neuron-java/src/test/java/com/ouisani/aios/core/mcp/McpClientCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/mcp/GovernedMcpHttpTransportTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与两份架构/迁移文档 | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest,GovernedMcpHttpTransportTest,McpStdioTransportCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，34 tests、0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；本次失败先修复了稳定 reason code 与精确 allowlist，再获得该结果 | 只覆盖通用 MCP client 工具请求 seam；测试为 recording transport/fake Process，无真实 MCP/网络/LLM/Provider。其它 MCP/HTTP、A2A/AgentMailbox、Process/Remote/Browser/VFS 入口、完整 caller Evidence 反查和真实 Provider usage/cost/budget 仍 `NOT_PROVEN`。 |

本轮实际行为：裸 `tools/call` 在 pending request/transport 前拒绝；非工具控制/发现请求仍兼容；
`requestGoverned` 必须带同一 Action/Evidence/server/tool 作用域，不能仅凭字符串进入传输层；
HTTP/stdio 受治理 transport 复用已有 Action Ledger/Evidence 边界。allowlist 从旧的
`McpClient#request` 精确改为实际 `McpClient#sendRequest`，未扩大任何通配符。

下一张可立即执行任务：从精确 allowlist 迁移 `A2aFederation#sendMessage` 的单一远程控制发送
分支或另一个明确的 MCP/Remote/Browser/VFS 叶子；继续先补 fail-closed、幂等和 Evidence 反查。
真实 Provider usage/cost/budget 仍需授权账户、真实回报与脱敏外部证据，Fake/loopback 只能作为
本地实现测试，不能提升为 PASS。

## P3-02-LEGACY-PROCESS-SECURITYSCAN-02（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SECURITYSCAN-02 | PASS（精确 `SecurityScanTool#call` Process/Docker 叶子已移到 `#startDockerScanProcess`） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/tool/SecurityScanTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/tool/SecurityScanToolCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=SecurityScanToolCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest" test`，5 个测试类、18 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-02 11:01:11）；默认 Profile 旁路 0；当前 allowlist 精确指向 `SecurityScanTool#startDockerScanProcess`；预期的“旧 allowlist 指向 `#call`”失败已在更新精确 allowlist 后复验通过 | 测试只用 fake `Process`、recording starter 和临时 SQLite；没有启动 Docker、访问公网、调用 LLM 或真实 Provider。Action Ledger 可按 organization/run/action 反查 agent、executor、delegation、policy、approval 与 resultRef，但本切片没有伪造完整 Adapter Evidence facts；实际 Docker 扫描、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口、真实 Provider cost/budget、跨 JVM exactly-once 与自动恢复仍 `NOT_PROVEN` | 

生产代码保留真实 `ProcessBuilder`，但只位于 `startDockerScanProcess` 精确叶子；默认产品 Profile
不装配攻击性 SecurityScan 工具。`call` 的直接调用、无治理 token、重复 token 均不能到达 starter；
受治理调用经过 `GovernedToolExecutor` 的 identity/policy/approval/digest（配置 Durable Ledger 时再
claim）边界。未迁移的旁路没有被隐藏或改写为已治理，`TeamManager#approveShutdown` 也没有重复修改。

下一张可立即执行任务：按精确 allowlist 继续迁移一个未收口的 A2A/AgentMailbox、Process、MCP、
Remote、Browser 或 VFS 入口，仍先补 fail-closed、幂等和 Evidence 反查。真实 Provider 成本需要
真实授权账户、Provider usage 回报和可审计脱敏证据；当前只能维持 `NOT_PROVEN`。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-SHELL-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LOCALBACKEND-SHELL-01 | PASS（`LocalBackend#exec_shell` 精确旧 shell 入口已移到显式治理边界） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/LocalBackend.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedFileBackend.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedToolExecutor.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/LocalBackendCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/LocalBackendTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本与架构/迁移文档 | Java 21：`mvn -q "-Dtest=LocalBackendCanonicalBoundaryTest,LocalBackendTest,GovernedShellBoundaryTest,GovernedFileBackendTest,GovernedToolExecutorTest,GovernedToolExecutorDurableLedgerTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`；本轮目标测试与架构护栏通过，0 failure/error/skipped；默认 Profile 旁路 0；随后 `git diff --check` 无输出 | 生产默认 native starter 仍能执行真实本地 shell，但仅从精确 `#startNativeProcess` 叶子进入；其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox 与完整 caller Evidence 反查仍 `NOT_PROVEN`。真实 Provider usage/cost/budget、跨 JVM exactly-once、外部 MCP 和自动恢复没有本轮证据。 |

本轮行为：裸 `LocalBackend#exec_shell` 在任何命令解析或 `ProcessBuilder` 前返回 `shell_requires_governed_executor`；
`GovernedToolExecutor` 给 `GovernedFileBackend` 和真实叶子传递同一个一次性 opaque token。Token 缺失、身份/运行上下文
缺失、digest 变化、过期或重复消费均拒绝；durable Ledger 重放按完整 canonical context 和 `resultRef` 返回原结果，
不重启进程。测试中的 recording starter/fake `Process` 是离线故障注入替身；`LocalBackendTest` 的回归 shell 命令
仍走真实本机进程，但不访问网络、LLM、Docker 或 Provider。

下一张可立即执行任务：继续从精确 allowlist 迁移一条未收口的 Process/MCP/Remote/Browser/VFS 或
A2A/AgentMailbox 入口（例如 `P3-02-LEGACY-PROCESS-LSP-START-01`）；真实 Provider 成本必须另设受控
usage/cost/accounting 边界，并在具备授权账户和 Provider 回报后取得外部证据，不能由 Fake/loopback 结果升级为 PASS。

## P3-02-LEGACY-PROCESS-LSP-START-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LSP-START-01 | PASS（`LspManager#startServer` 已迁移到精确 canonical Process boundary） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/core/lsp/LspManager.java`; `neuron-java/src/test/java/com/ouisani/aios/core/lsp/LspManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=LspManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`；5 个 LSP 边界测试、架构测试、默认 Profile 测试通过，0 failure/error/skipped，BUILD SUCCESS；默认 Profile 旁路 0；当前 allowlist 精确指向 `LspManager#startNativeProcess` | 生产默认 starter 仍执行真实 LSP `ProcessBuilder`，但仅由带 canonical ActionEnvelope/一次性 token 的受治理调用进入；本轮测试使用 fake Process/recording starter，不启动真实 LSP。其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、自动恢复和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。 |

本轮先让旧 `startServer` 在启动前固定拒绝，再将固定语言命令表下沉到
`startNativeProcess`；受治理调用在 `GovernedToolExecutor` 的 ActionGate、digest 和可选 durable
Action Ledger claim 后消费一次性 `GovernedExecutionToken`。测试验证 action 的 organization/run/node/
agent/executor/delegation/policy/approval 引用和 `resultRef` 可从 Ledger 反查，重启后完成 action 只回放，
不再次启动进程；参数或工作区变化在叶子前拒绝。没有扩大架构 allowlist，也没有宣称完整 LSP/Provider
生产集成已经通过。

## P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-CLOSE-LEAF-01 | PASS（`HostRpaManager#executeCloseWindowCommandAfterGovernance` 已迁移到精确 canonical Process 叶子） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`；13 个 RPA 边界测试、架构护栏和默认 Profile 护栏通过，0 failure/error/skipped；输出 `P0-11-D default-profile side-effect bypass count: 0`；`git diff --check` 无输出 | 真实 `ProcessBuilder` 仍在 `#startNativeProcess`，但生产入口要求 SYS_ADMIN、canonical Action context、Policy/Approval/digest 和一次性 token；本轮未启动桌面/`wmctrl`。RPA 其它窗口操作、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、自动恢复和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。 |

本轮先以临时 SQLite Ledger 证明 fail-closed、幂等和证据反查，再移动 ProcessBuilder：裸
`closeWindow` 不再执行；`closeWindowGoverned` 只接受固定 `wmctrl -c` 参数，并由
`GovernedToolExecutor` 在工具回调前完成 durable claim。重启等价的新 Ledger 实例对已完成 action
只回放 `resultRef`，不会第二次启动进程。架构护栏的 allowlist 仅保留精确
`HostRpaManager#startNativeProcess`。

下一张可立即执行任务：继续迁移精确 allowlist 中另一个单一 Process/MCP/Remote/Browser/VFS
入口（可选 `HostRpaManager#executeListWindowsCommandAfterGovernance`），同样先补
fail-closed、幂等和 Evidence 反查测试；真实 Provider 成本仍需授权账户、真实 usage 回报和
可审计脱敏证据，不能由 fake/loopback 结果升级为 PASS。

## P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-ACTIVATE-LEAF-01 | PASS（`HostRpaManager#executeActivateWindowCommandAfterGovernance` 已迁移到精确 canonical Process 叶子） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`；15 个 RPA 边界测试、3 个架构测试类和 2 个默认 Profile 测试类通过，0 failure/error/skipped；输出 `P0-11-D default-profile side-effect bypass count: 0`；`git diff --check` 无输出 | 真实 `ProcessBuilder` 仍只在 `#startNativeProcess`，激活入口要求 SYS_ADMIN、canonical Action context、Policy/Approval/digest 和一次性 token；本轮未启动桌面、`wmctrl` 或 `xdotool`。其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、自动恢复和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。 |

本轮将 `wmctrl -a` 和 `xdotool ... windowactivate` 的 Process 创建从
`executeActivateWindowCommandAfterGovernance` 移到共享 `startNativeProcess`；旧
`activateWindow` 仍固定拒绝，`activateWindowGoverned` 保留 SYS_ADMIN 与一次性 marker。测试
通过临时 SQLite Action Ledger claim，再以新 Ledger 实例重复请求，确认结果回放、完整 canonical
引用和 `resultRef` 反查，Process 启动计数保持 1。allowlist 仅保留精确
`HostRpaManager#startNativeProcess`，未扩大到包级豁免。

下一张可立即执行任务：继续迁移精确 allowlist 中另一个单一 Process/MCP/Remote/Browser/VFS
入口（例如 `HostRpaManager#executeMaximizeWindowCommandAfterGovernance`），同样先补
fail-closed、幂等和 Evidence 反查测试；真实 Provider 成本仍需授权账户、真实 usage 回报和
可审计脱敏证据，不能由 fake/loopback 结果升级为 PASS。

## P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-LIST-LEAF-01 | PASS（`HostRpaManager#executeListWindowsCommandAfterGovernance` 已迁移到精确 canonical Process 叶子） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`；14 个 RPA 边界测试、3 个架构测试类和 2 个默认 Profile 测试类通过，0 failure/error/skipped；输出 `P0-11-D default-profile side-effect bypass count: 0`；`git diff --check` 无输出 | 真实 `ProcessBuilder` 仍只在 `#startNativeProcess`，查询入口要求 SYS_ADMIN、canonical Action context、Policy/Approval/digest 和一次性 token；本轮未启动桌面、`wmctrl` 或 `xdotool`。其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、自动恢复和真实 Provider usage/cost/budget 仍为 `NOT_PROVEN`。 |

本轮将 `wmctrl -l -p` 和 `xdotool` fallback 的 Process 创建从
`executeListWindowsCommandAfterGovernance` 移到 `startNativeProcess`；旧 `listWindows` 仍
固定拒绝，`listWindowsGoverned` 保留 SYS_ADMIN 与一次性 marker。测试先通过临时 SQLite
Action Ledger claim，再以新 Ledger 实例重复请求，确认结果回放、完整 canonical 引用和
`resultRef` 反查，Process 启动计数保持 1。allowlist 仅保留精确
`HostRpaManager#startNativeProcess`，未扩大到包级豁免。

下一张可立即执行任务：继续迁移精确 allowlist 中另一个单一 Process/MCP/Remote/Browser/VFS
入口（例如 `HostRpaManager#executeMaximizeWindowCommandAfterGovernance`），同样先补
fail-closed、幂等和 Evidence 反查测试；真实 Provider 成本仍需授权账户、真实 usage 回报和
可审计脱敏证据，不能由 fake/loopback 结果升级为 PASS。

## P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01（2026-09-02）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-MINIMIZE-LEAF-01 | PASS（`HostRpaManager#executeMinimizeWindowCommandAfterGovernance` 已迁移到共享精确 native Process 叶子） | 2026-09-02 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，RPA 边界 16 tests、架构护栏 3 tests、默认 Profile 护栏 2 tests，0 failure/error/skipped、BUILD SUCCESS；输出默认 Profile 旁路数 0；`git diff --check` 无输出 | 仅最小化窗口叶子完成；其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。测试使用 recording starter/fake `Process`/临时 SQLite，不代表真实桌面或 Provider。 |

本轮把 `xdotool search --name <title> windowminimize` 的原生进程创建从
`executeMinimizeWindowCommandAfterGovernance` 移到共享 `startNativeProcess`；旧
`minimizeWindow(SecurityToken,String)` 仍在宿主调用前固定拒绝，受治理路径保留 SYS_ADMIN 与
一次性 marker。`GovernedToolExecutor` 在工具回调前通过临时 SQLite Action Ledger claim；新
Ledger 实例重复请求只回放完成结果，保存并反查完整 organization/run/node/agent/executor/
delegation/policy/approval 引用和 `resultRef`，recording starter 的进程启动计数为 1。

架构护栏移除了旧 minimize allowlist 项，只保留精确的
`HostRpaManager.java#startNativeProcess`，并确认默认 Profile 旁路为 0。生产 native starter
仍是真实 `ProcessBuilder`；本轮 fake `Process`、recording starter 和临时 SQLite 只是离线测试替身，
没有启动真实桌面/`xdotool`，没有访问网络、LLM、Docker 或 Provider。完整上游 Evidence、跨 JVM
exactly-once、其它未迁移副作用和真实 Provider cost/budget 仍不能由本轮结果证明。

下一张可立即执行任务：`HostRpaManager#executeMaximizeWindowCommandAfterGovernance`；继续沿用
精确 allowlist、fail-closed、幂等和 Evidence 反查边界。

## P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-RPA-MAXIMIZE-LEAF-01 | PASS（`HostRpaManager#executeMaximizeWindowCommandAfterGovernance` 已迁移到共享精确 native Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/user/bridge/rpa/HostRpaManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bridge/rpa/HostRpaManagerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=HostRpaManagerCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，RPA 边界 17 tests、架构护栏 3 tests、默认 Profile 护栏 2 tests，0 failure/error/skipped、BUILD SUCCESS；默认 Profile 旁路 0；`git diff --check` 无输出 | 仅最大化窗口叶子完成；其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。测试使用 recording starter/fake `Process`/临时 SQLite，不代表真实桌面或 Provider。 |

本轮把 `wmctrl -r <title> -b add,maximized_vert,maximized_horz` 的原生进程创建从
`executeMaximizeWindowCommandAfterGovernance` 移到共享 `startNativeProcess`；旧
`maximizeWindow(SecurityToken,String)` 仍在宿主调用前固定拒绝，受治理路径保留 SYS_ADMIN 与
一次性 marker。`GovernedToolExecutor` 在工具回调前通过临时 SQLite Action Ledger claim；新
Ledger 实例重复请求只回放完成结果，保存并反查完整 organization/run/node/agent/executor/
delegation/policy/approval 引用和 `resultRef`，recording starter 的进程启动计数为 1。

架构护栏移除了旧 maximize allowlist 项，只保留精确的
`HostRpaManager.java#startNativeProcess`，并确认默认 Profile 旁路为 0。生产 native starter
仍是真实 `ProcessBuilder`；本轮 fake `Process`、recording starter 和临时 SQLite 只是离线测试替身，
没有启动真实桌面/`wmctrl`，没有访问网络、LLM、Docker 或 Provider。完整上游 Evidence、跨 JVM
exactly-once、其它未迁移副作用和真实 Provider cost/budget 仍不能由本轮结果证明。

下一张可立即执行任务：继续迁移精确 allowlist 中下一个单一 Process/MCP/Remote/Browser/VFS 或
A2A/AgentMailbox 入口，保持 fail-closed、幂等和 Evidence 反查边界。

## P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-01 | PASS（`SystemPromptBuilder#runGitCommand` 已迁移到 bounded native observer） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/context/SystemPromptBuilder.java`; `neuron-java/src/test/java/com/ouisani/aios/core/context/SystemPromptBuilderCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份架构/实现账本 | `mvn -q "-Dtest=SystemPromptBuilderCanonicalBoundaryTest" test`；待组合回归完成后记录 architecture/default-profile 结果；无真实 Git/网络/LLM | 仅只读 Git 观测 Process 叶子完成；其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider cost/budget 和自动恢复仍 `NOT_PROVEN`。 |

本轮为 `SystemPromptBuilder#build` 注入 `GitCommandRunner`，只允许固定的 `branch --show-current`、
`status --short` 和 `log --oneline -5` argv；真实默认实现保留在精确 `runGitCommandNative`，不经过
shell。测试只使用 recording observer，因此不把离线测试替身写成真实外部证明。

## P3-02-LEGACY-PROCESS-DESKTOP-GUI-ACCESSIBILITY-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DESKTOP-GUI-ACCESSIBILITY-01 | PASS（`DesktopGuiTool#tryAccessibilityApi` 已迁移到受治理的精确 native Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/operator/tools/DesktopGuiTool.java`; `neuron-java/src/test/java/com/ouisani/aios/operator/tools/DesktopGuiToolCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份架构/实现账本 | Java 21：`mvn -q "-Dtest=DesktopGuiToolCanonicalBoundaryTest" test` 为 4 tests、0 failure/error/skipped；组合架构回归为 3+2 tests，默认 Profile 旁路 0；`git diff --check` 无输出 | 仅桌面无障碍探针 Process 叶子完成；其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。 |

本轮将 `python3 scripts/os_ui_bridge.py find ...` 的 Process 创建从 `tryAccessibilityApi` 移到
注入的 `startNativeProcess`；裸 `DesktopGuiTool#call`、缺失/复用令牌均 fail-closed，治理失败不会
进入 VLM fallback。Durable Action Ledger 测试确认完整 organization/run/node/agent/executor/
delegation/policy/approval 引用和 `resultRef` 可反查，重启后重复 action 不再次启动探针。

生产实现保留真实 `ProcessBuilder`；fake Process、recording starter 和临时 SQLite 仅为离线测试替身，
未执行真实 Python bridge、桌面 GUI、网络、LLM、Docker 或 Provider。下一张可立即执行任务：继续迁移
精确 allowlist 中下一个单一 Process/MCP/Remote/Browser/VFS 或 A2A/AgentMailbox 入口。

## P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DESKTOP-NOTIFY-LEAF-01 | PASS（`DesktopNotifyNode#execCommandAfterGovernance` 已迁移到共享精确 native Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/vfs/DesktopNotifyNode.java`; `neuron-java/src/test/java/com/ouisani/aios/core/action/DesktopNotifyNodeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md`; 本账本 | Java 21：`mvn -q "-Dtest=DesktopNotifyNodeCanonicalBoundaryTest" test`，4 tests、0 failure/error/skipped、BUILD SUCCESS；组合架构回归随后通过并确认默认 Profile 旁路 0；`git diff --check` 无输出 | 仅桌面通知 Process 叶子完成；其它 RPA、Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整上游 Evidence 聚合、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。测试使用 recording sender/临时 SQLite，不代表真实桌面或 Provider。 |

本轮把平台通知命令的 Process 创建从 `execCommandAfterGovernance` 移到共享
`startNativeProcess`；旧 `DesktopNotifyNode#write` 继续固定拒绝，`writeGoverned` 仍只接受一次性
marker。`GovernedToolExecutor` 在工具回调前通过临时 SQLite Action Ledger claim；新 Ledger 实例
重复请求只回放完成结果，保存并反查 organization/run/node/agent/executor/delegation/policy/
approval 引用和 `resultRef`，受治理通知调用计数保持 1。

架构护栏删除旧 Process allowlist 项，只保留精确的
`DesktopNotifyNode.java#startNativeProcess`；`writeAfterGovernance` 的既有受保护通知发送点仍
单独登记。生产 native starter 仍是真实 `ProcessBuilder`；本轮 recording sender 和临时 SQLite
只是离线测试替身，没有启动真实桌面、PowerShell、`notify-send` 或 `osascript`，没有访问网络、
LLM、Docker 或 Provider。

下一张可立即执行任务：继续迁移精确 allowlist 中下一个单一 Process/MCP/Remote/Browser/VFS 或
A2A/AgentMailbox 入口，保持 fail-closed、幂等和 Evidence 反查边界。

## P3-02-LEGACY-PROCESS-AST-GREP-AVAILABILITY-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-AST-GREP-AVAILABILITY-01 | PASS（`AstGrepRunner#isAvailable` 与只读 `#search` 已迁移到固定 starter/native leaf） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/ast/AstGrepRunner.java`; `neuron-java/src/test/java/com/ouisani/aios/core/ast/AstGrepRunnerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份架构/实现账本 | 4 个边界测试与组合架构回归通过；默认 Profile 旁路 0 | 只读探测/搜索 Process 叶子完成；AST 写入由独立 `P3-02-LEGACY-PROCESS-AST-GREP-REWRITE-01` 收口；其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider cost/budget 与自动恢复仍 `NOT_PROVEN`。 |

本轮保持生产 `isAvailable()` 缓存行为，把固定 `sg --version` 与只读 `sg run ... --json` 的
Process 创建统一移到可注入 `startNativeProcess`；离线测试使用 fake Process，不把测试替身当作
真实 `sg` 可用性证明。

## P3-02-LEGACY-PROCESS-AST-GREP-REWRITE-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-AST-GREP-REWRITE-01 | PASS（`AstRewriteTool#call` 已通过 governed token 进入 `AstGrepRunner#startNativeProcess`） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/ast/AstGrepRunner.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/tools/AstRewriteTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/ast/AstGrepRunnerRewriteCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/operator/tools/AstRewriteToolCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份架构/实现账本 | 两组各 3 tests 通过；组合架构回归通过；默认 Profile 旁路 0；临时 SQLite 证明跨重启回放不重写且引用可反查 | `AstGrepRunner#replace` 的 raw 入口已 fail-closed，但真实 `sg`/外部 Provider 未运行；其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、全产品 Evidence、跨 JVM exactly-once、真实 Provider cost/budget 与自动恢复仍 `NOT_PROVEN`。 |

本轮把 AST 写入的真实 `ProcessBuilder` 保留在精确 `startNativeProcess`，并要求
`AstRewriteTool` 在调用前携带由 `GovernedToolExecutor` 注入的 opaque token；缺 token、重复
token、Ledger replay 和完整 Action identity 引用均有离线证据。测试替身是 fake Process/
replacement 与临时 SQLite，不把它们当成真实 `sg` 或生产环境证明。

## P3-02-LEGACY-PROCESS-SECRET-EXEC-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SECRET-EXEC-01 | PASS（旧 `SecretRefResolver#resolveExec` 已 fail-closed；exec-backed 解析仅保留 governed Tool 边界） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/operator/secrets/SecretRefResolver.java`; `neuron-java/src/main/java/com/ouisani/aios/operator/secrets/SecretExecTool.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/Tool.java`; `neuron-java/src/main/java/com/ouisani/aios/core/tool/ToolOutput.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedToolExecutor.java`; `neuron-java/src/test/java/com/ouisani/aios/operator/secrets/SecretRefResolverCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 三份账本 | Java 21：`mvn -q "-Dtest=SecretRefResolverCanonicalBoundaryTest" test`，4 tests，0 failure/error/skipped；`mvn -q "-Dtest=SecretRefResolverCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，9 tests，0 failure/error/skipped，输出 `P0-11-D default-profile side-effect bypass count: 0`；`git diff --check` 无输出 | Secret 正文只在当前授权调用者内存中可见；Ledger 只存脱敏摘要，重启不重放。现有 `SecretsSnapshot`/`RemoteExecutorConfigFactory` 尚未自动构造完整 canonical Action context，因此旧配置场景继续拒绝 exec 并由上层报告缺失凭据；其它 Process/MCP/Remote/Browser/VFS、全产品 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。 |

本轮把任意 `SecretRef(exec:...)` 的旧 Process 入口从 resolver 中删除。新的 `SecretExecTool` 是固定 Tool，要求 `GovernedToolExecutor` 的 ActionGate、digest、一次性 token 和 durable claim；`ToolOutput.sensitive()` 防止 Secret 正文进入 Ledger，`replayableOutput() == false` 防止重启后把脱敏摘要误当作凭据。测试使用 fake Process/recording starter 和临时 SQLite，验证单次执行、digest 漂移、Secret 脱敏、完整 canonical ID 反查及跨重启零重放；没有启动真实 shell、网络、LLM、Docker 或 Provider。

下一张可立即执行任务：继续精确迁移 `CompilerBridge#compileJava`、`DefaultCommandRunner`、`ExternalAgentRunner`、`DockerSandboxProvider` 或尚未收口的 MCP/Remote/Browser/VFS 入口；保持先补 fail-closed、幂等和 Evidence 反查，不能把本切片升级为全产品治理 PASS。

## P3-02-LEGACY-PROCESS-COMPILER-JAVA-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-JAVA-01 | PASS（Java JIT 编译的旧 Process 入口 fail-closed，受治理路径进入精确 native leaf） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | raw Java compile、固定 argv、token 重用拒绝、临时 SQLite durable replay 和 canonical ID/resultRef 反查；组合架构回归待本轮命令完成后补入 | 只覆盖 Java 编译叶子；C/Rust、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` |

实现说明：`CompilerBridge#compile(java)` 与 `sys_jit_compile` 旧路径在副作用前固定拒绝；
`compileGoverned` 要求 `GovernedExecutionToken`，目录/源文件写入和 `javac` 均在 token 之后，
ProcessBuilder 集中到 `#startNativeProcess`。测试只使用 fake Process、recording starter 和临时
SQLite；没有运行真实 `javac`、网络、LLM、Docker 或 Provider。allowlist 仅把精确 Java Process
项从 `#compileJava` 移到 `#startNativeProcess`，没有扩大豁免范围。

## P3-02-LEGACY-PROCESS-COMPILER-C-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-C-01 | PASS（C/WASM `CompilerBridge#compileC` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：raw C compile 拒绝、固定 clang argv、token 一次性消费、临时 SQLite durable replay 和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | Rust 编译、DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 clang 工具链 |

本轮将 C `ProcessBuilder` 下沉至精确 `CompilerBridge#startNativeProcess`，并新增
`compileCGoverned`。旧 C 入口在任何文件或进程副作用前拒绝；测试仅使用临时目录、fake
Process、recording starter 和临时 SQLite，证明 fail-closed、固定 argv、token 重用拒绝、
跨重启 Ledger 回放及 canonical 引用反查，没有运行真实 clang、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-PROCESS-COMPILER-RUST-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-COMPILER-RUST-01 | PASS（Rust/WASM `CompilerBridge#compileRust` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/CompilerBridge.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/CompilerBridgeCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：raw Rust compile 拒绝、固定 rustc argv、token 一次性消费、临时 SQLite durable replay 和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | DefaultCommandRunner、ExternalAgentRunner、DockerSandboxProvider、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 rustc 工具链 |

本轮将 Rust `ProcessBuilder` 下沉至精确 `CompilerBridge#startNativeProcess`，并新增
`compileRustGoverned`。旧 Rust 入口在任何文件或进程副作用前拒绝；测试仅使用临时目录、fake
Process、recording starter 和临时 SQLite，证明 fail-closed、固定 argv、token 重用拒绝、
跨重启 Ledger 回放及 canonical 引用反查，没有运行真实 rustc、网络、LLM、Docker 或 Provider。

## P3-02-LEGACY-PROCESS-DOCKER-SANDBOX-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DOCKER-SANDBOX-01 | PASS（实验性 `DockerSandboxProvider#executeCode` 已收束到受治理 Process 叶子） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/DockerSandboxProvider.java`; `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/DockerSandboxTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/sandbox/DockerSandboxProviderCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：裸 Sandbox 入口拒绝、无 token Tool 拒绝、固定 Docker 安全参数、token/Action 幂等、临时 SQLite Ledger 跨重启回放和 canonical ID/resultRef 反查；组合架构/默认 Profile 回归通过 | `ContainerRuntime`/`SyscallDispatcher` 旧调用方尚未注入 canonical context，调用它们现在诚实得到拒绝；真实 Docker、其它 Process/MCP/Remote/Browser/VFS、A2A/AgentMailbox、完整 Evidence、跨 JVM exactly-once、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；fake Process 不证明真实 Docker 镜像/daemon |

本轮将真实 Docker 的 `ProcessBuilder` 下沉到精确 `DockerSandboxProvider#startNativeProcess`，
增加 `DockerSandboxTool` 作为受治理适配器，并将脚本副作用置于 `executeCodeInternal`。旧
SandboxProvider 入口在任何脚本/进程副作用前拒绝；测试仅使用 fake Process、临时脚本工厂和
临时 SQLite，证明 fail-closed、固定安全参数、token/Action 幂等、跨重启 Ledger 回放及
canonical 引用反查，没有启动 Docker、网络、LLM 或 Provider。

## P3-02-LEGACY-PROCESS-DEFAULT-COMMAND-RUNNER-01（2026-09-03）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-DEFAULT-COMMAND-RUNNER-01 | PASS（`DefaultCommandRunner#run` 已 fail-closed，`GovernedCommandTool` 进入精确 `startNativeProcess`） | 2026-09-03 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/DefaultCommandRunner.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedCommandTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/DefaultCommandRunnerCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/CommandRunnerContractTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=DefaultCommandRunnerCanonicalBoundaryTest,CommandRunnerContractTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，14 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-03 22:07）；输出 `P0-11-D default-profile side-effect bypass count: 0`；`git diff --check` 待本轮最终命令补录 | 仅共享本地 Process 叶子完成；SSH/Slurm/Scp/Modal caller 的 canonical context、真实远程节点/Provider、跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`；命令输出默认敏感，重启不回放明文；fake Process/recording starter 仅为离线边界替身，6 个 contract 测试实际运行本机 shell |

旧 `run` 入口现在在 shell 解析、环境合并和 `ProcessBuilder` 前固定返回
`remote_command_requires_governed_executor`。新增固定 `GovernedCommandTool.Input/Output`，由
`GovernedToolExecutor` 注入一次性 token；`runGoverned` 消费 token 后才进入 `runInternal` 和
精确 `startNativeProcess`。输出默认标记 sensitive，Ledger 只保留
`sensitive_output_omitted` 与稳定 `resultRef`，跨重启不会重新启动已完成的命令，也不会把
命令或环境正文写入日志。

本轮同时将原 `CommandRunnerContractTest` 的真实 ProcessBuilder contract 改为经由 governed
Tool 执行，保留 echo、非零退出、超时、环境、空命令和大输出验证；它是本机 shell 的真实适配
测试，不是远程/Provider 证明。架构 allowlist 仅将精确项从
`DefaultCommandRunner.java#<class-initializer>` 更新为 `#startNativeProcess`，没有包级豁免。

下一张可立即执行任务：选择一个具体 SSH/Slurm/Scp/Modal 上层 caller，注入完整 canonical
Action/Delegation/Policy/Approval context 并将其接入同一 `GovernedCommandTool`/Action Ledger；
先补 fail-closed、幂等和 Evidence 反查测试，不能把本轮共享叶子 PASS 扩大为远程执行 PASS。

## P3-02-LEGACY-REMOTE-SSH-EXECUTE-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SSH-EXECUTE-01 | PASS（`SshExecutor#execute` 裸入口 fail-closed，`GovernedSshTool` 进入既有 Process boundary） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SshExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedCommandRunner.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSshTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SshExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SshExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：`mvn "-Dtest=SshExecutorTest,SshExecutorCanonicalBoundaryTest" test`，19 tests、0 failure/error/skipped、BUILD SUCCESS（2026-09-04 19:25）；裸入口、固定 argv、token 一次性消费、durable Ledger canonical 反查和跨重启零启动通过 | 本轮未连接真实 SSH；host key/凭据、Slurm/Scp/Modal callers、跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN`。recording runner 是测试替身；远程结果默认 sensitive 且不在重启后回放明文 |

本轮将 `SshExecutor#execute` 的原始调用固定拒绝为
`ssh_requires_governed_executor`，避免可注入的旧 `CommandRunner` 绕过治理。新增固定
`GovernedSshTool.Input/Output`；输入只以 fingerprint 参与 digest，私钥、环境和命令正文不写
Ledger/日志；`GovernedToolExecutor` 负责 identity/policy/approval/digest/Action Ledger，
`DefaultCommandRunner` 在 `startNativeProcess` 前消费一次性 token。旧 SSH 单测通过 Tool
重放原有构造与结果映射断言，未把 fake 结果当作远程通过证据。

下一张可立即执行任务：选择 `SlurmExecutor#runSbatch` 或 `ScpFileTransfer#runTransfer` 的
单一 caller，复用同一 canonical context、Governed command boundary 和 Evidence 反查，先补
fail-closed、幂等测试；不要同时迁移多个远程入口。

## P3-02-LEGACY-REMOTE-SCP-TRANSFER-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SCP-TRANSFER-01 | PASS（`ScpFileTransfer#upload`/`#download` 已迁移到固定 governed Tool 边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/ScpFileTransfer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/FileTransfer.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedScpTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ScpFileTransferIntegrationTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=ScpFileTransferTest,ScpFileTransferCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，BUILD SUCCESS，0 failure/error/skipped；输出 `P0-11-D default-profile side-effect bypass count: 0`；SCP 单测/边界测试、架构回归通过 | 本轮没有连接真实 SCP 主机；测试使用 recording runner/fake result，真实远程连通性、host-key/凭据、Slurm/Modal、跨 JVM exactly-once、完整 Evidence、Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` |

本轮将旧 `upload/download` 在任何远程 argv 或 runner 副作用前固定拒绝；新增
`GovernedScpTool`，输入只记录配置和路径 fingerprint，输出标记 sensitive/non-replayable。
通过真实 `GovernedToolExecutor` 的 ActionGate、digest、一次性 token 和可选 durable Action
Ledger 后，才进入 `uploadGoverned`/`downloadGoverned` 与共享 `startNativeProcess`。临时
SQLite 证明 organization/run/node/agent/executor/delegation/policy/approval/resultRef 可反查，
重启不会重复启动已完成 SCP；没有把 fake 远程结果当作真实 SCP PASS。

下一张可立即执行任务：继续精确迁移 `SlurmExecutor#runSbatch` 的一个提交/轮询叶子，或先
盘点其多阶段 side effect 并拆成单一边界；保持先补 fail-closed、幂等和 Evidence 反查，不要
将 Slurm 真实集群连通性混入本切片。

## P3-02-LEGACY-REMOTE-MODAL-EXECUTE-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-MODAL-EXECUTE-01 | PASS（`ModalExecutor#execute` 已迁移到固定 governed Tool 边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/ModalExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedModalTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/ModalExecutorIntegrationTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=ModalExecutorTest,ModalExecutorCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，BUILD SUCCESS，0 failure/error/skipped；默认 Profile 旁路 0；12 个 Modal 单测/边界测试及架构回归通过 | 本轮未连接 Modal CLI/账户；真实部署与 token、Modal REST、Slurm、跨 JVM exactly-once、完整 Evidence、Provider usage/cost/budget 和自动恢复仍 `NOT_PROVEN` |

本轮将旧 `execute` 在任何 Modal argv、凭据 env 或 runner 副作用前固定拒绝；新增
`GovernedModalTool`，输入只记录配置/命令/工作目录 fingerprint，输出标记 sensitive/non-
replayable。真实 `GovernedToolExecutor` 的 ActionGate、digest、一次性 token 和可选 durable
Action Ledger 之后，才进入 `executeGoverned` 与共享 `startNativeProcess`；临时 SQLite 证明
organization/run/node/agent/executor/delegation/policy/approval/resultRef 可反查，重启不会
重复启动已完成 Modal action。测试替身没有被当作真实 Provider 证据。

下一张可立即执行任务：继续盘点 `SlurmExecutor#runSbatch` 的多阶段提交边界，优先拆出只负责
一次 `sbatch` 提交的 governed operation；轮询、取消和输出清理另建独立迁移卡，不在同一切片
修改。

## P3-02-LEGACY-REMOTE-SLURM-SUBMIT-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-SUBMIT-01 | PASS（`SlurmExecutor#runSbatch` 的一次提交叶子已进入固定 governed Tool 边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmSubmitTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/AsyncRemoteSkillExecutorAdapterTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 本账本 | Java 21：`mvn -q "-Dtest=SlurmExecutorCanonicalBoundaryTest,SlurmExecutorTest,AsyncRemoteSkillExecutorAdapterTest" test`，5+11+6=22 tests，0 failure/error/skipped、BUILD SUCCESS；架构回归：`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，3+2=5 tests，0 failure/error/skipped、BUILD SUCCESS；输出 `P0-11-D default-profile side-effect bypass count: 0`；`mvn -q -DskipTests compile`、`git diff --check` 均 exit 0 | 测试使用 recording runner/fake Slurm 输出，没有真实集群、SSH、host key 或凭据；`runSacct`、`readOutput`、`scancel`、`cleanup` 及旧 Skill adapter 仍未迁移；跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本轮实际改动：旧同步/异步 Slurm `execute`/`submit` 在任何 runner、临时脚本或 SSH heredoc
前固定拒绝；新增 `GovernedSlurmSubmitTool` 和 `submitGoverned`，仅在
`GovernedToolExecutor` 完成 identity/policy/approval/digest/Action Ledger 后进入
`runSbatchGoverned`。输入仅保留 fingerprint，结果仅保留经校验的 job reference；架构
allowlist 从精确 `SlurmExecutor.java#runSbatch` 更新为 `#runSbatchGoverned`，没有包级豁免。

下一张可立即执行任务：`P3-02-LEGACY-REMOTE-SLURM-POLL-01`，只迁移
`SlurmExecutor#runSacct`，先补无治理上下文拒绝、固定 jobId/作用域、幂等读取和 Evidence
反查；不得同时迁移取消、输出读取或清理。

## P3-02-LEGACY-REMOTE-SLURM-POLL-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-POLL-01 | PASS（`SlurmExecutor#runSacct` 已进入固定 governed Tool 边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmPollTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：轮询/提交/兼容测试、架构旁路测试和 `mvn -q -DskipTests compile`；数字 jobId、固定 sacct argv、token 一次性、临时 SQLite canonical 反查和重复回调不重复 runner；`git diff --check` | recording runner/fake sacct 输出仅为离线替身，未连接真实 Slurm/SSH；`readOutput`、`scancel`、`cleanup` 及其它旧执行入口仍未收口；跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本轮把旧 `poll` 在副作用边界前固定拒绝，并新增 `GovernedSlurmPollTool`。只有
`GovernedToolExecutor` 完成 identity/policy/approval/digest/Action Ledger 后，才允许
`pollGoverned` 执行本地 `sacct` 或受治理 SSH 查询；输入只保留 jobId 与 fingerprint，结果
只保留安全状态快照。默认 Profile 旁路回归保持 0。

下一张可立即执行任务：`P3-02-LEGACY-REMOTE-SLURM-CANCEL-01`，只迁移精确
`SlurmExecutor#scancel` 叶子；输出读取和清理另行拆卡。

## P3-02-LEGACY-REMOTE-SLURM-CANCEL-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-CANCEL-01 | PASS（`SlurmExecutor#scancel` 已进入固定 governed Tool 边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmCancelTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：取消/提交/轮询/兼容测试、架构旁路测试和 `mvn -q -DskipTests compile`；数字 jobId、固定 `scancel` argv、非法输入拒绝、token 一次性、远程 SSH、临时 SQLite canonical 反查和跨重启零重复取消通过；`git diff --check` | recording runner/fake Slurm 输出仅为离线替身，未连接真实 Slurm/SSH；`readOutput`、`cleanup` 及其它旧执行入口仍未收口；跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本轮把旧 `cancel`/`scancel` 在副作用边界前固定拒绝，并新增
`GovernedSlurmCancelTool`。只有 `GovernedToolExecutor` 完成 identity/policy/approval/digest/
Action Ledger 后，才允许 `cancelGoverned` 执行本地 `scancel` 或受治理 SSH；输入只保留配置、
jobId digest、合法性标志和工作目录 fingerprint，结果只保留安全确认。默认 Profile 旁路回归
保持 0。

下一张可立即执行任务：`P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01`，只迁移精确
`SlurmExecutor#readOutput` 叶子；清理另行拆卡。

## P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-OUTPUT-01 | PASS（`SlurmExecutor#readOutput` 与会触发读取/清理的旧 `retrieve` 已封住，输出经固定 governed Tool） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmOutputTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：输出/取消/提交/轮询/兼容测试、架构旁路测试和 `mvn -q -DskipTests compile`；stdout/stderr 共用一个受治理命令/token、非法 jobId 拒绝、敏感摘要省略、远程 SSH、临时 SQLite canonical 反查和跨重启不重读通过；`git diff --check` | recording runner/fake Slurm 输出仅为离线替身，未连接真实 Slurm/SSH；`cleanup` 及其它旧执行入口仍未收口；敏感输出尚未通过 Artifact 引用跨重启恢复；跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本轮把旧 `retrieve` 固定拒绝，避免 raw `poll` 被拒绝后仍继续读取输出并清理；新增
`GovernedSlurmOutputTool`，只有 `GovernedToolExecutor` 完成 identity/policy/approval/digest/
Action Ledger 后才可读取。输出 DTO 标记 sensitive 且不可重放，Ledger 只保存
`sensitive_output_omitted` 与 `resultRef`，默认 Profile 旁路回归保持 0。

下一张可立即执行任务：`P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01`，只迁移精确
`SlurmExecutor#cleanup` 叶子；不要与其它 Remote/Process 入口合并。

## P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-REMOTE-SLURM-CLEANUP-01 | PASS（`SlurmExecutor#cleanup` 与会触发清理的旧 `retrieve` 已封住，删除经固定 governed Tool） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/remote/SlurmExecutor.java`; `neuron-java/src/main/java/com/ouisani/aios/core/remote/GovernedSlurmCleanupTool.java`; `neuron-java/src/test/java/com/ouisani/aios/core/remote/SlurmExecutorCanonicalBoundaryTest.java`; 本账本 | Java 21：清理/输出/取消/提交/轮询/兼容测试、架构旁路测试和 `mvn -q -DskipTests compile`；固定数字 jobId 删除命令、非法输入拒绝、token 一次性、远程 SSH、临时 SQLite canonical 反查和跨重启零重复清理通过；`git diff --check` | recording runner/fake Slurm 输出仅为离线替身，未删除真实用户文件或连接真实 Slurm/SSH；其它旧执行入口仍未收口；跨 JVM exactly-once、完整上游 Evidence、Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

本轮把旧 `cleanup`/`retrieve` 在副作用边界前固定拒绝，并新增
`GovernedSlurmCleanupTool`。只有 `GovernedToolExecutor` 完成 identity/policy/approval/digest/
Action Ledger 后，才允许删除数字 jobId 对应的 `.out`/`.err` 文件；结果是安全确认，跨重启
可回放而不再次删除。默认 Profile 旁路回归保持 0。

下一张可立即执行任务：从精确 allowlist 选择其它 Remote/Process/MCP/Browser/VFS 入口；
Slurm submit/poll/cancel/output/cleanup 四条叶子已分别收口，不再合并泛化豁免。

## P3-02-LEGACY-PROCESS-EXTERNAL-AGENT-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-EXTERNAL-AGENT-01 | PASS（旧 `ExternalAgentRunner` 入口 fail-closed；显式 canonical boundary 才能执行） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/ExternalAgentRunner.java`; `ExternalAgentExecutionBoundary.java`; `GovernedExternalAgentTool.java`; `GovernedExternalAgentExecutionBoundary.java`; `ExternalAgentRunnerCanonicalBoundaryTest.java`; `SideEffectArchitectureTest.java`; 本账本与副作用路径清单 | `ExternalAgentRunnerCanonicalBoundaryTest`：4 tests，0 failure/error/skipped（报告 `target/surefire-reports/TEST-com.ouisani.aios.user.apps.omnifactory.ExternalAgentRunnerCanonicalBoundaryTest.xml`，21:03:35）；`SideEffectArchitectureTest`：3 tests，0 failure/error/skipped；默认 Profile 架构回归随后复验；临时 SQLite/Fake Process 验证 digest、IN_DOUBT、Action Ledger canonical 反查和跨重启零启动 | 真实外部 Agent CLI/凭据/LLM、旧 `WorkflowEngine` caller composition、跨 JVM exactly-once、其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、完整上游 Evidence、Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN` |

本轮将 prompt 写入和 ProcessBuilder 收敛到固定 `GovernedExternalAgentTool` 叶子；旧三参数
构造器保留兼容性但默认注入 `failClosed`，没有为了测试替换生产实现。Fake Process、Fake
prompt writer 和临时 SQLite 只用于离线安全回归；生产代码仍连接真实文件系统和外部进程，
但本轮未声称真实 CLI 连通。输入/日志/ledger 只保留 fingerprint 和安全摘要，输出标记
sensitive/non-replayable。架构 allowlist 只更新两个精确方法。下一项继续选择一个精确
Process/MCP/Remote/Browser/VFS/A2A 入口，先补 fail-closed、幂等和 Evidence 反查。

## P3-02-LEGACY-MCP-HANDSHAKE-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-HANDSHAKE-01 | PASS（旧 `McpClient#connect/connectHttp` 在传输前 fail-closed；canonical stdio 握手只走受治理控制发送） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`; `McpStdioTransport.java`; `McpHttpTransport.java`; `McpClientCanonicalBoundaryTest.java`; `SideEffectArchitectureTest.java`; 三份账本 | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，5+3+2=10 tests，0 failure/error/skipped；报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 21:34:56）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路数 0 | 生产 canonical stdio 边界已实现，但测试仅用 recording transport/Fake Process；未连接真实 MCP/HTTP server、网络或 Provider。旧 `McpSessionRegistry` 仍调用兼容 `connect` 并会诚实拒绝，HTTP canonical handshake caller 尚未迁移；其它 MCP caller、跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN` |

本轮新增 `performHandshakeGoverned`：握手要求匹配 serverName 的 canonical ProcessStartContext，
`initialize`/`notifications/initialized` 走 package-private governed control seam，禁止在受治理
握手中回退 raw `transport.send`；`tools/call` 仍由既有 governed request seam 处理。旧连接 API
保留源码兼容但在副作用前返回 reason code。架构 allowlist 删除 `McpClient#performHandshake`，
`McpClient#sendRequest` 精确登记从 2 调整为 1，没有使用包级通配或把测试替身当真实 MCP 证据。

下一张可立即执行任务：`P3-02-LEGACY-MCP-SESSION-REGISTRY-01`，只迁移
`McpClient#getOrCreateSession` 的 canonical 连接组合；先补缺失 context/重复 session 的
fail-closed、幂等和 Evidence 反查测试，再决定是否新增受治理 session factory。

## P3-02-LEGACY-MCP-SESSION-REGISTRY-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-SESSION-REGISTRY-01 | PASS（旧 `McpClient#getOrCreateSession` 先 fail-closed；canonical session 只按显式 Run/identity scope 幂等复用） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`; `McpSessionRegistry.java`; `McpClientCanonicalBoundaryTest.java`; 三份账本 | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，7+3+2=12 tests，0 failure/error/skipped；报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 21:47:40）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路数 0 | 内存 session cache 不是 durable fact source；测试使用 recording boundary/Fake Process，未连接真实 MCP/HTTP server 或 Provider。`McpClientRegistry` 的旧 stdio/http/sse 连接组合仍缺 canonical context 并会诚实拒绝，HTTP canonical handshake caller 尚未迁移；其它 MCP/Process/Remote/Browser/VFS、跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN` |

本轮保留旧静态重载以维持源码兼容，但在读取全局兼容 cache 前返回
`MCP_SESSION_CANONICAL_CONTEXT_REQUIRED`；新增显式 boundary/factory 重载，scope key 绑定
server、organization、workflow、run、agent、executor、delegation、target 和 command digest。
同 scope 重复 lookup 只进行一次 process claim/握手，不同 Run 不共享 session；`AGENT_LOOP`
释放按同一 scope key 处理。没有扩大架构 allowlist，也没有把 Fake Process 当真实 MCP 证据。

下一张可立即执行任务：`P3-02-LEGACY-MCP-REGISTRY-CONNECT-01`，只迁移
`McpClientRegistry#connectStdio`（或其精确 stdio 分支）到显式 canonical session factory；
先补缺失 context、重复连接和 Evidence 反查测试，不同时迁移 HTTP/SSE 分支。

## P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01 | PASS（旧 `McpClientRegistry#register` stdio 分支 fail-closed；canonical 注册在成功握手后投影） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClientRegistry.java`; `McpClient.java`; `McpSessionRegistry.java`; `McpClientCanonicalBoundaryTest.java`; 三份账本 | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，11+3+2=16 tests，0 failure/error/skipped；最新 MCP 报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 22:05:59）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路数 0 | 旧 HTTP/SSE 注册、`listTools` 和其它 MCP caller 未迁移；session/client map 仍是兼容投影；未连接真实 MCP/网络/Provider；跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

旧 stdio 配置入口不再在治理上下文缺失时查找 client 或启动 Process；只记录稳定拒绝 reason code。
`registerStdioGoverned` 显式接收 canonical context/boundary/factory，沿用 scoped session key，成功握手
后才写旧连接投影，同 scope 幂等、跨 Run/identity 冲突拒绝。Fake Process 与 recording boundary
仅用于离线 fail-closed/idempotency/Evidence 反查测试，不代表真实 MCP 连接。下一项可立即执行任务：
`P3-02-LEGACY-MCP-REGISTRY-HTTP-01`，只迁移 HTTP/SSE 注册连接。

## P3-02-LEGACY-MCP-REGISTRY-CONNECT-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-CONNECT-01 | PASS（旧 `McpClientRegistry#mountServer` stdio 连接在 client lookup/Process 前 fail-closed；canonical mount 复用 scoped session） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClientRegistry.java`; `McpClient.java`; `McpSessionRegistry.java`; `McpClientCanonicalBoundaryTest.java`; 三份账本 | Java 21：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test`，9+3+2=14 tests，0 failure/error/skipped；最新 MCP 报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 21:59:00）；`mvn -q -DskipTests compile`、`git diff --check` exit 0；默认 Profile 旁路数 0 | 测试仅使用 recording boundary/Fake Process；未连接真实 MCP、网络或 Provider。旧 `McpClientRegistry#register` 的 stdio/http/sse 分支和 `listTools` 仍未注入 canonical context；compatibility clients map 仍为进程内投影，不是 durable fact source；其它 MCP/Process/Remote/Browser/VFS、跨 JVM exactly-once、完整上游 Evidence、真实 Provider usage/cost/budget 与自动恢复仍 `NOT_PROVEN` |

本轮把裸 `mountServer` 变为在 client lookup/Process 前记录 FAILED 的固定拒绝；新增
`mountServerGoverned`，显式接收 `CanonicalProcessStartContext`、boundary 和 factory，成功握手
后才更新兼容 projection。同一 server 的同 scope 重复挂载只发生一次 claim；不同 Run/identity
scope 返回 scope conflict，不静默替换旧 client。旧自动发现与旧 `register` 没有被升级为治理
路径，也没有扩大 allowlist。

下一张可立即执行任务：`P3-02-LEGACY-MCP-REGISTRY-REGISTER-STDIO-01`，只收口
`McpClientRegistry#register` 的 stdio 分支，先补旧配置 fail-closed、显式 canonical 注册和
Evidence 反查测试；HTTP/SSE 分支另行拆卡。

## P3-02-LEGACY-MCP-REGISTRY-HTTP-01（2026-09-04）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P3-02-LEGACY-MCP-REGISTRY-HTTP-01 | PASS（旧 `McpClientRegistry#register` HTTP/SSE 分支 fail-closed；canonical HTTP 注册使用固定 transport 与显式连接边界） | 2026-09-04 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpHttpTransport.java`; `McpClient.java`; `McpClientRegistry.java`; `DurableMcpHttpConnectionBoundary.java`; `McpClientCanonicalBoundaryTest.java`; `GovernedMcpHttpTransportTest.java`; 三份账本 | Java 21：`McpClientCanonicalBoundaryTest` 14 tests、`GovernedMcpHttpTransportTest` 23 tests、0 failure/error/skipped；前者覆盖旧 HTTP 注册零请求、canonical initialize/initialized、endpoint digest 拒绝与幂等；后者覆盖 durable Action Ledger/Evidence 反查；报告分别 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（2026-09-04 22:23:38）和 `target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml`（2026-09-04 22:28:02）；`mvn -q -DskipTests compile`、`git diff --check` exit 0 | 旧 `mountHttpServer`、`listTools`/其它 MCP caller、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN` |

实现事实：`register(http|sse)` 在查 client、启动 SSE 线程和 POST 之前写入 `FAILED`/稳定 reason code；
`registerHttpGoverned` 校验 server/config/endpoint digest 与完整 action/evidence context，使用注入的
connection boundary，在成功 start/握手后才写兼容 `connections`/`clients` projection。同一 canonical
scope 幂等，跨 Run/identity scope 冲突拒绝；endpoint 原文、Authorization 和其它凭据不进入 context、
日志、ledger 或结果摘要。loopback server 仅是确定性测试替身，不代表真实 MCP 连通性。下一张可立即执行任务：
`P3-02-LEGACY-MCP-LIST-TOOLS-01`，只迁移 `McpClientRegistry#listTools` 的受治理发现读取。

## P3-02-LEGACY-MCP-LIST-TOOLS-01（2026-09-04）

- 状态：`PASS`（旧 `McpClientRegistry#listTools` 无 canonical context 时在 client lookup/传输前拒绝；显式 discovery 使用固定 client 与 durable governance boundary）。
- 实际修改：`McpDiscoveryExecutionContext.java`、`GovernedMcpToolDiscovery.java`、`McpClient.java`、`McpClientRegistry.java`、`McpDiscoveryCanonicalBoundaryTest.java`，以及本账本、架构路径清单和 legacy inventory。
- 行为闭环：旧 `listTools` 固定返回 `MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED`；新 `listToolsGoverned` 只使用注入的固定 facade，强制 Action/Delegation/Policy/Evidence scope，经过 `GovernedToolExecutor` claim 后调用 `McpClient#requestGovernedControl("tools/list")`，成功才更新旧工具目录 projection。重复 action、跨重启 replay 和未绑定/错 scope 均不触达 client。
- 测试证据（Java 21，2026-09-04）：`mvn -q "-Dtest=McpDiscoveryCanonicalBoundaryTest,McpClientCanonicalBoundaryTest,GovernedMcpHttpTransportTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，共 46 tests，0 failure/error/skipped；新测试报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpDiscoveryCanonicalBoundaryTest.xml` 为 4/4，最后写入 `2026-09-04T22:56:18.0448555+08:00`；相关报告为 14/14、23/23、3/3、2/2；`mvn -q -DskipTests compile` exit 0，默认 Profile 旁路计数 0。
- 真实实现与测试替身：生产代码仍可由固定 `McpClient` 连接真实 MCP；本轮没有访问外部 MCP，测试使用临时 SQLite、固定 client/Fake transport，仅证明 fail-closed、幂等、跨重启 Ledger replay 和 Evidence Route/Action/Result 反查。
- 未解决风险：`PluginManager#syncMcpTools` 尚无 canonical context，兼容同步现在诚实拒绝；`mountHttpServer`、其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一张任务为 `P3-02-LEGACY-MCP-REGISTRY-MOUNT-HTTP-01`。

## P3-02-LEGACY-MCP-CLIENT-REQUEST-CONTROL-01（2026-09-04）

- 状态：`PASS`。收口精确旧入口 `McpClient#request`：`tools/call`、`tools/list` 和所有其它控制方法在任何 pending request、序列化发送或 transport 触达前固定拒绝；移除 `#sendRequest` 的裸 `transport.send` 分支。握手、discovery 和已治理工具调用仍沿用显式 governed control/tool seam。
- 实际修改文件：`neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClient.java`、`neuron-java/src/test/java/com/ouisani/aios/core/mcp/McpClientCanonicalBoundaryTest.java`、`neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`，以及三份账本。
- 测试证据（Java 21，2026-09-04）：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest" test` exit 0，16/16；`mvn -q "-Dtest=McpDiscoveryCanonicalBoundaryTest" test` exit 0，4/4；`mvn -q "-Dtest=GovernedMcpHttpTransportTest" test` exit 0，23/23；`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2。分项合计 48 tests，0 failure/error/skipped。报告：`target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml`（`2026-09-04T23:21:35.0666649+08:00`）、`McpDiscoveryCanonicalBoundaryTest.xml`（`2026-09-04T23:17:31.0351115+08:00`）、`GovernedMcpHttpTransportTest.xml`（`2026-09-04T23:19:14.4512553+08:00`）、架构报告（`23:15:45–23:15:52`）；`mvn -q -DskipTests compile` 与 `git diff --check` exit 0，默认 Profile 旁路计数为 0。
- 真实实现与测试替身：生产 `McpClient` 仍可由显式 canonical `connectGoverned`/`requestGoverned*` 连接真实 MCP；本轮未访问外部 MCP。测试使用 recording/Fake transport、固定 client、loopback stub 和临时 SQLite，仅证明零发送 fail-closed、治理控制 seam、幂等/反查回归与架构 finding 收口。
- 未解决问题及影响范围：旧兼容 API 保留但需要 canonical context 的正向 control facade 仍限于握手/discovery 专用方法；`McpClientRegistry`/`PluginManager` 的兼容投影、其它 MCP/Process/Remote/Browser/VFS/A2A sender、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一张可执行任务：`P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01`，只盘点 `getClient`/`McpToolBridge` 的投影读取，不把内存 map 当作权限或事实源。

## P3-02-LEGACY-MCP-REGISTRY-CLIENT-PROJECTION-01（2026-09-04）

- 状态：`PASS`。精确收口 `McpClientRegistry#getClient`：无论连接状态如何，旧签名都返回 `MCP_CLIENT_CANONICAL_CONTEXT_REQUIRED`，不暴露可操作的 client handle；连接诊断仍可从 `McpConnection` 只读投影获得。`McpToolBridge#discoverAndRegister` 已完成入口盘点，但没有被伪称为治理迁移。
- 实际修改文件：`neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpClientRegistry.java`、`neuron-java/src/test/java/com/ouisani/aios/core/mcp/McpClientCanonicalBoundaryTest.java`，以及三份账本。
- 测试证据（Java 21，2026-09-04）：`mvn -q "-Dtest=McpClientCanonicalBoundaryTest" test` exit 0，16/16，报告 `target/surefire-reports/TEST-com.ouisani.aios.core.action.McpClientCanonicalBoundaryTest.xml` 最后写入 `2026-09-04T23:28:26.7987169+08:00`；`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2，报告写入 `23:29:41–23:29:48`，默认 Profile 旁路计数为 0；`mvn -q -DskipTests compile` exit 0；`git diff --check` exit 0。
- 真实实现与测试替身：生产注册/挂载仍由显式 canonical 方法持有固定 client；旧 `getClient` 不再可达 transport。测试使用本地 Fake/recording transport、loopback stub 和临时 SQLite，未访问公网或真实 Provider。
- 未解决问题及影响范围：`McpToolBridge` 仍维护进程内 ToolRegistry/工具目录兼容投影，未接入显式固定 discovery/transport binding；未绑定的 `DynamicMcpTool` 调用会拒绝。其它 MCP/Process/Remote/Browser/VFS/A2A sender、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一张可执行任务：`P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01`，只治理 `McpToolBridge#discoverAndRegister`，不恢复 client lookup 或全局授权。

## P3-02-LEGACY-MCP-TOOL-BRIDGE-BINDING-01（2026-09-04）

- 状态：`PASS`。`McpToolBridge#discoverAndRegister` 现在必须使用显式固定 `GovernedMcpHttpTransport`；缺少 binding 时在读取兼容 registry 前返回 0，稳定 reason code 为 `MCP_TOOL_BRIDGE_GOVERNED_BINDING_REQUIRED`。
- 实际修改文件：`neuron-java/src/main/java/com/ouisani/aios/core/tool/McpToolBridge.java`、`neuron-java/src/test/java/com/ouisani/aios/core/mcp/GovernedMcpHttpTransportTest.java`，以及本进度账本、架构路径清单和 legacy inventory。
- 真实实现：绑定 map 发布为不可变快照；动态工具捕获固定 governed facade。binding 移除或替换时注销旧动态工具，避免旧工具继续持有过期 transport。没有恢复 `McpClientRegistry#getClient`，没有把 `ToolRegistry` 变成授权源。
- 测试证据（Java 21，2026-09-04）：`mvn -q "-Dtest=GovernedMcpHttpTransportTest" test` exit 0，24/24；报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.mcp.GovernedMcpHttpTransportTest.xml` 最后写入 `2026-09-04T23:41:19.9364918+08:00`。`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2，默认 Profile 旁路计数 0；架构报告最后写入 `23:43:36–23:43:50`。`mvn -q -DskipTests compile`、`git diff --check` exit 0。
- 测试替身：测试使用固定/Fake transport、loopback stub 和临时 SQLite，未访问公网、真实 MCP 或 Provider；生产 MCP facade 仍可连接真实端点，但本轮没有把 loopback 证据扩大为外部连通性证明。
- 未解决问题及影响范围：兼容 `ToolRegistry`/工具目录仍是投影；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一项可立即执行任务：`P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01`。

## P3-02-LEGACY-MCP-DYNAMIC-TOOL-PROJECTION-01（2026-09-05）

- 状态：`PASS`。动态 MCP 工具现在由显式 `DynamicMcpToolProjection` 管理为按 server 的临时兼容投影；它不承担权限、执行或持久事实职责。
- 实际修改文件：`neuron-java/src/main/java/com/ouisani/aios/core/tool/DynamicMcpToolProjection.java`、`ToolRegistry.java`、`McpToolBridge.java`、`neuron-java/src/test/java/com/ouisani/aios/core/mcp/GovernedMcpHttpTransportTest.java`，以及本进度账本、架构路径清单和 legacy inventory。
- 真实实现：`McpToolBridge` 支持显式注入 `McpClientRegistry`/兼容工具目录；仅在 server 有固定 governed transport 且连接为 `CONNECTED` 时创建动态工具。服务器断开、消失、发现为空/异常或 binding 被移除时清理旧投影；条件注销保证旧投影不会移除后来注册的同名工具。
- 测试证据（Java 21，2026-09-05）：`mvn -q "-Dtest=GovernedMcpHttpTransportTest" test` exit 0，26/26；报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.GovernedMcpHttpTransportTest.xml` 最后写入 `2026-09-05T00:30:27.3122944+08:00`。`mvn -q "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test` exit 0，3/3 + 2/2，默认 Profile 旁路计数 0；架构报告最后写入 `00:29:39–00:29:51`。`mvn -q -DskipTests compile`、`git diff --check` exit 0。
- 测试替身：投影生命周期使用临时 `McpClientRegistry`、固定/Fake facade、loopback stub 和临时 SQLite；未访问公网、真实 MCP 或 Provider。生产动态工具仍通过真实 governed facade 连接真实 MCP，但本轮不把离线替身当作外部连通性证明。
- 未解决问题及影响范围：兼容 `ToolRegistry`/工具目录仍是投影；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一项可立即执行任务：`P3-02-LEGACY-MCP-PLUGIN-PROJECTION-LIFECYCLE-01`。

## P3-02-LEGACY-MCP-PLUGIN-SYNC-01（2026-09-05）

- 状态：`PASS`。旧 `PluginManager#syncMcpTools(String)` 与 `#syncAllMcpTools` 在 Registry lookup 前固定拒绝；新增的 context 版本只委托 canonical `tools/list`，成功后才更新旧搜索目录投影。
- 实际修改文件：`neuron-java/src/main/java/com/ouisani/aios/core/plugin/PluginManager.java`、`neuron-java/src/test/java/com/ouisani/aios/core/plugin/PluginManagerCanonicalBoundaryTest.java`，以及本进度账本、架构路径清单和 legacy inventory。
- 真实实现：`PluginManager` 注入 `McpClientRegistry`；canonical 入口校验 server 与 `McpDiscoveryExecutionContext` 一致，再调用 `listToolsGoverned`。旧 `ToolDefinition` 目录只保存 bounded discovery metadata，不暴露 client/transport，也不授予 MCP 执行权。
- 测试证据（Java 21，2026-09-05）：`mvn -q "-Dtest=PluginManagerCanonicalBoundaryTest" test` exit 0，2/2；报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.plugin.PluginManagerCanonicalBoundaryTest.xml` 最后写入 `2026-09-05T00:30:27.3991972+08:00`；`git diff --check` exit 0。
- 测试替身：旧入口使用注入的拒绝断言 Registry；canonical 入口使用 Fake `listToolsGoverned` 响应，未访问公网、真实 MCP 或 Provider。此前 `GovernedMcpHttpTransportTest` 26/26 与架构 3/2 仍保持通过。
- 未解决问题及影响范围：旧插件搜索目录仍为兼容投影，embedding/provider usage 未纳入本切片；其它 MCP/Process/Remote/Browser/VFS/A2A 入口、真实外部 MCP/Provider、跨 JVM exactly-once、完整上游 Evidence、usage/cost/budget、自动恢复和 Checkpoint/Resume 仍 `NOT_PROVEN`。下一项可立即执行任务：`P3-02-LEGACY-MCP-PLUGIN-PROJECTION-LIFECYCLE-01`。

## P4-03-JAVA-SDK-ARTIFACT-EXTRACTION-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-JAVA-SDK-ARTIFACT-EXTRACTION-01 | PASS（独立 Maven artifact 已可单独构建；主应用保留兼容源码副本） | 2026-09-05 | `neuron-java/executor-sdk/pom.xml`、`executor-sdk/src/main/java/module-info.java`、`executor-sdk/src/main/java/com/ouisani/aios/sdk/v1/**`、`executor-sdk/src/test/java/com/ouisani/aios/sdk/v1/**`、`executor-sdk/src/main/resources/contracts/agent-adapter/v1/**`、`executor-sdk/README.md`；主应用 POM/JPMS 接线保持原状；更新 Java SDK contract、ADR 和本账本 | Java 21：`cd neuron-java/executor-sdk; mvn -q clean package` exit 0，17 tests，0 failure/error/skipped；主应用 `mvn -q -DskipTests clean compile` exit 0；主应用 SDK 兼容回归 14 tests，0 failure/error/skipped；`jdeps --multi-release 21 --print-module-deps target/neuron-executor-sdk-java-1.0.0.jar` 输出 `java.base,java.net.http`；JAR 无主应用内部类；`git diff --check` exit 0 | 为保持既有 `cd neuron-java; mvn ...` 入口，主应用暂保留同包名兼容副本，因此本轮不宣称主应用已消费该 artifact；后续可单独删除兼容副本并改为显式依赖。artifact 不证明真实 Provider、远程 Executor、跨主机认证或生产部署 |

artifact 坐标为 `com.ouisani:neuron-executor-sdk-java:1.0.0`，包含 v1 DTO、Tool/Runner SPI、ReferenceExecutor、Java HTTP transport 和 Agent Adapter v1 schema；不继承主应用 POM，不依赖 Javalin、SQLite、QueryEngine、EventBus、Repository 或 Provider。主应用兼容副本不是第二个授权或持久事实源。下一张可执行任务：`P4-03-JAVA-SDK-COMPATIBILITY-COPY-REMOVAL-01`，仅在主应用 Reactor/发行流程准备好后删除兼容副本并改用 artifact。

## P4-03-JAVA-SDK-SPI-REVALIDATION-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-JAVA-SDK-SPI-REVALIDATION-01 | PASS（按 ADR 采用独立包边界，未在主应用内同时拆 Maven 模块） | 2026-09-05 | 复验现有 `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/**`、`module-info.java`、对应 SDK 测试；补充本账本当前证据 | Java 21：`mvn -q -DskipTests compile` exit 0；`mvn -q "-Dtest=JavaSdkApiCompatibilityTest,ReferenceExecutorConformanceTest,SdkArchitectureTest,JavaSdkMavenExampleTest" test`，14 tests，0 failure/error/skipped，exit 0；报告最后写入 `2026-09-05T19:53:36+08:00`；`git diff --check` 在文档写入后复验 | 当前 SDK 仍与主应用共用一个 Maven artifact；ADR 明确记录后续拆分 `neuron-executor-sdk-java` 的路径。ReferenceExecutor、ActionClient、GovernedTool 和 Maven 示例是本地确定性替身，不证明远程生产 Executor、真实 Provider、跨主机认证或独立发布物已完成 |

本轮确认公开边界只包含 `com.ouisani.aios.sdk.v1`、`.spi`、`.reference`（以及既有 transport 包），生产 SDK 源码不导入 Neuron Domain、Repository、EventBus、Javalin、SQLite、QueryEngine 或 Provider。副作用只能由宿主注入的 `ActionClient`/治理 Tool 边界处理；ReferenceExecutor 不创建线程、不访问网络、不持有全局 Registry，也不直接执行 Tool。

下一张可立即执行任务：若需要独立发布，执行 `P4-03-JAVA-SDK-ARTIFACT-EXTRACTION-01`，只把已冻结包抽成独立 Maven artifact；在此之前不把当前主应用内包边界宣称为独立发行物。

## P4-03-JAVA-SDK-COMPATIBILITY-COPY-REMOVAL-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-JAVA-SDK-COMPATIBILITY-COPY-REMOVAL-01 | PASS（兼容源码副本已删除；主应用改为显式依赖独立 SDK artifact） | 2026-09-05 | 根 `pom.xml`（workspace reactor）；`neuron-java/pom.xml`；`neuron-java/src/main/java/module-info.java`；删除 `neuron-java/src/main/java/com/ouisani/aios/sdk/v1/**` 与 `neuron-java/src/test/java/com/ouisani/aios/sdk/v1/**` 的 50 个兼容副本文件；新增 `JavaSdkCompatibilityCopyRemovalArchitectureTest.java`；更新 `SideEffectArchitectureTest.java`、`neuron-java/executor-sdk/README.md`、Java SDK contract、ADR 和本账本 | Java 21：workspace `mvn -q -DskipTests clean compile` 与 `mvn -q -DskipTests package` 均 exit 0（SDK reactor module 先于主应用）；独立模块 `mvn -q test` exit 0，17 tests，0 failure/error/skipped，报告最后写入 `2026-09-05T20:52:53+08:00`；架构聚焦 `mvn -q -pl neuron-java -am "-Dtest=SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest,JavaSdkCompatibilityCopyRemovalArchitectureTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0，7 tests，0 failure/error/skipped，报告最后写入 `2026-09-05T20:54:18+08:00`；`jdeps --multi-release 21 --print-module-deps target/neuron-executor-sdk-java-1.0.0.jar` 为 `java.base,java.net.http`；JAR 不含主应用内部类；`git diff --check` exit 0 | 直接执行 `cd neuron-java; mvn ...` 不再是完整构建入口，规范入口是 `cd E:\ouisani; mvn ...` workspace reactor；全量主应用 package 未作为本工单绿色证据，曾进入长 benchmark/集成套件并被安全中止，且暴露若干既有非 SDK 失败；真实 Provider、远程 Executor、跨主机认证仍 `NOT_PROVEN` |

本轮保持 SDK 包名、v1 Schema、JPMS 导出和公开 API 不变，仅删除主应用中的生产/测试源码副本。主应用 `module-info.java` 通过 `requires com.ouisani.executor.sdk` 绑定 artifact；根 reactor 保证从干净本地 Maven 构建顺序可复现。`ReferenceExecutor` 和 SDK conformance 测试仍是离线确定性测试替身，不代表真实外部 Executor 或 Provider 连通性。

全量 `mvn package` 未被伪称为 PASS：该命令进入长时间 benchmark/多实例集成套件，已安全中止；此前输出还包含 migration 版本断言、P2-08 和 Ican 等与本切片无关的历史失败。它们不影响本切片的 artifact/JPMS/主应用 compile 结论，但仍影响全产品 package 绿灯。

下一张可立即执行任务：`P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01` 或用户指定的下一项；不再保留 Java SDK 主应用兼容副本。

## P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01（2026-09-05，artifact extraction 后复验）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-03-EXECUTOR-CONFORMANCE-LOOPBACK-01 | PASS（独立 Java SDK artifact 与 Python SDK 的 loopback 进程 conformance 已恢复并通过） | 2026-09-05 | `aios-sdk-python/tests/process_conformance.py`；`aios-sdk-python/tests/real_neuron_conformance.py`；`scripts/run-sdk-process-conformance.ps1`、`.sh`；`scripts/run-sdk-real-neuron-conformance.ps1`、`.sh`；`docs/contracts/sdk-process-conformance.md`；`docs/contracts/sdk-real-neuron-conformance.md`；本账本 | Windows/Java 21：`$env:Path = 'D:\JDKS\bin;' + $env:Path; .\scripts\run-sdk-process-conformance.ps1` exit 0，Python loopback 2/2 OK；该脚本先以 workspace reactor 编译 `neuron-java/executor-sdk`，再运行 Java transport/architecture tests。`neuron-java/executor-sdk; mvn -q test` 17 tests，0 failure/error/skipped，报告最后写入 `2026-09-05T20:59:49+08:00`；`aios-sdk-python; python -m unittest discover -s tests -t .` 24 tests，0 failure/error/skipped，OK；`$env:Path = 'D:\JDKS\bin;' + $env:Path; .\scripts\run-sdk-real-neuron-conformance.ps1` exit 0，真实本地 Neuron Javalin 边界 3/3 OK（含服务重启后 operation/run facts、401、未知可选字段）；Java worker classpath 已切换至独立 artifact module 的 `target/test-classes` + `target/classes` | loopback peer 是仅绑定 `127.0.0.1` 的标准库本地测试替身；真实 Neuron 测试只使用本机临时 data root、临时 SQLite 和随机进程 Secret，不访问公网、真实 Provider、外部 HTTP Executor 或生产凭据；Linux/macOS shell 入口本机未执行（当前 Windows 环境无可用 `/bin/bash`），保持 `NOT_PROVEN`；跨主机 TLS/信任锚、生产部署和真实外部 Provider 仍 `NOT_PROVEN` |

本轮修复的根因是 Java SDK 兼容副本删除后，两个 conformance 测试仍从 `neuron-java/target` 查找旧 worker。现在 Java worker 只从 `neuron-java/executor-sdk` 的独立 artifact 测试输出加载；真实 Neuron 应用 JAR 仍只负责服务端，未重新引入 SDK 源码副本。Shell 脚本已同步改为 workspace reactor 构建，但未在本机伪造 Linux 通过。

下一张可立即执行任务：`P4-04` 或用户指定的下一项；若继续做跨平台发行，应先在真实 Linux/容器环境运行对应 shell conformance。

## P4-04-CONFORMANCE-KIT-GOVERNANCE-CERTIFICATION-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-04-CONFORMANCE-KIT-GOVERNANCE-CERTIFICATION-01 | PASS（独立套件、分级认证、机器报告、摘要和违规 fixture 已真实运行） | 2026-09-05 | `neuron-java/executor-sdk/src/main/java/com/ouisani/aios/sdk/v1/conformance/ConformanceLevel.java`、`ConformanceCase.java`、`ConformanceProbeResult.java`、`ConformanceTarget.java`、`ConformanceReport.java`、`ConformanceKit.java`、`executor-sdk/src/main/java/module-info.java`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/BuiltinQueryAgentAdapter.java`；`neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P4ConformanceKitIntegrationTest.java`；`scripts/run-p4-04-conformance.ps1`、`.sh`；`docs/contracts/p4-04-conformance-kit.md`；本账本 | Java 21 workspace：`mvn -q -pl neuron-java -am '-Dtest=P4ConformanceKitIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` exit 0，3 tests，0 failure/error/skipped；同一套件三实现报告：Builtin `GOVERNED`（15/18），HTTP/Python-compatible `MANAGED`（11/18），Java reference `MANAGED`（11/18）。违规 fixture 的跨 Run 事件和无确认 cancel 均失败，认证低于 MANAGED；报告写入 `neuron-java/target/conformance/p4-04/*.json`，摘要 `summary.md`；独立 SDK `mvn -q -f neuron-java/executor-sdk/pom.xml test` exit 0，17 tests；`git diff --check` exit 0 | HTTP/Python-compatible 使用本地 127.0.0.1 stub，不证明真实 Python 外部进程；Builtin/Reference 的 RECOVERABLE 用例未通过，不能声称 Checkpoint/Resume、重启替换或证据连续；Linux/macOS 脚本本机未运行，保持 `NOT_PROVEN`；全产品历史旁路、真实 Provider 和外部部署不由本工单升级 |

认证结果只由必测 case 的实际结果计算，并在 `ConformanceReport.displayLevel` 中校验过期时间和协议版本；descriptor 的 `declaredLevel` 不等于认证。下一张可执行任务：`P4-05`（若已冻结其依赖）或按报告逐项补齐 RECOVERABLE/真实 Python 进程证据，不得把本地 stub 结果扩大为生产通过。

## P4-05-MCP-GOVERNED-GATEWAY-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-05-MCP-GOVERNED-GATEWAY-01 | PASS（离线确定性 conformance、canonical MCP boundary 与架构护栏通过；真实外部 MCP 不宣称通过） | 2026-09-05 | `neuron-java/src/main/java/com/ouisani/aios/core/mcp/McpGovernanceBoundary.java`、`McpJsonCanonicalizer.java`、`McpSchemaValidator.java`、`McpCapabilityDescriptor.java`、`McpCapabilityManifest.java`、`GovernedMcpGateway.java`；`McpClientRegistry.java`；`neuron-java/src/test/java/com/ouisani/aios/core/mcp/McpGatewayConformanceTest.java`；`docs/contracts/p4-05-mcp-governed-gateway.md`；`docs/architecture/SIDE_EFFECT_PATHS.md`；`SideEffectArchitectureTest.java` | Windows/Java 21：`mvn -q -pl neuron-java -am "-Dtest=McpGatewayConformanceTest,GovernedMcpHttpTransportTest,McpClientCanonicalBoundaryTest,McpDiscoveryCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0，58 tests，0 failure/error/skipped；分项为 7/7、26/26、16/16、4/4、3/3、2/2；最新 XML 报告写入 `neuron-java/target/surefire-reports/`，`McpGatewayConformanceTest.xml` 为 `2026-09-05 22:42:42 +08:00`；`mvn -q -pl neuron-java -am -DskipTests compile` exit 0；`git diff --check` exit 0；默认 Profile 旁路数 0 | 真实生产 MCP、凭据代理、跨 JVM exactly-once、MCP Server 内部不可拦截副作用、Linux/macOS 和真实 Provider 仍 `NOT_PROVEN`；既有其它 Process/Remote/Browser/VFS/A2A 旁路仍按精确清单存在，本工单只增加一个明确治理边界，不宣称全产品旁路归零 |

生产实现将 `tools/list` 固化为带 server identity、protocol、schema digest 和 `McpGovernanceBoundary` 的不可变 `McpCapabilityManifest`；参数先 schema 校验与确定性规范化，再物化 `ActionEnvelope`/`actionDigest`，调用前复核 schema、身份、委派、Evidence、超时、连接和唯一 response id。`McpClientRegistry` 只接受显式不可变 gateway binding，缺 binding 不回退旧 client、ToolRegistry 或全局 Registry。Secret 只传 `SecretRef`，wire、错误、摘要和测试报告不含 Secret 正文；只读等级由注入 verifier 与 canonical CallPort 共同证明，MCP 自报 `readOnly` 不作为信任源。

测试替身为本地恶意/不兼容 Fake MCP Server、recording CallPort、loopback governed transport 和临时 SQLite；没有公网、真实 MCP、LLM、Provider 或用户数据。`McpGatewayConformanceTest` 覆盖读取、审批写入边界、拒绝、参数篡改、schema 变化、断线、超时、重复响应、未知工具、非法身份和 Secret 脱敏。

下一张可执行任务：补真实独立 MCP/Python Executor 进程 conformance；在真实外部端点、凭据代理和跨进程持久去重证据出现前，不把 P4-05 扩大为生产 MCP 全面通过。

## P4-05-PROCESS-CONFORMANCE-01（2026-09-05）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-05-PROCESS-CONFORMANCE-01 | PASS（独立 Python MCP 进程和独立 Python Executor 进程均已通过 canonical v1 operation boundary） | 2026-09-05 | `aios-sdk-python/tests/mcp_http_process_server.py`；`neuron-java/src/test/java/com/ouisani/aios/core/action/McpPythonProcessConformanceTest.java`；`scripts/run-p4-05-process-conformance.ps1`、`.sh`；`docs/contracts/p4-05-process-conformance.md`；本账本 | Windows/Java 21：统一脚本 exit 0；MCP Java 生产侧对独立 Python MCP 子进程 `McpPythonProcessConformanceTest` 1/1，最后一次组合回归报告 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpPythonProcessConformanceTest.xml` 写入 `2026-09-05 23:14:00 +08:00`；P4-05 组合回归 59/59、0 failure/error/skipped；独立 Python Executor SDK worker ↔ 真实 Neuron shaded Jar `tests.real_neuron_conformance` 3/3、0 failure/error/skipped、16.620s；覆盖 MCP discover/read、无审批写拒绝、重复 response→`action_in_doubt`、schema 漂移、断线、Action Ledger/Evidence 反查，以及 Python/Java worker 重启后持久 operation/run facts、401 和未知可选字段 | Python MCP 是本地标准库独立进程测试 fixture，不是第三方生产 MCP；Python Executor 是独立 SDK worker，Neuron 是真实本地 Jar，但不证明公网/真实 Provider/外部 HTTP Executor。Linux/macOS shell、远程 TLS/信任锚、跨 JVM exactly-once、MCP Server 内部不可拦截副作用、凭据代理生产部署仍 `NOT_PROVEN`；未运行真实外部端点，不把本地证据扩大为生产 MCP PASS |

生产侧仍通过固定 `McpClient`、`McpHttpTransport`、canonical connection boundary、`GovernedMcpToolDiscovery`、`GovernedMcpHttpTransport`、`GovernedMcpGateway`、Action Gate、Delegation、Action Ledger 和 Evidence repository；fixture 只提供独立 wire peer。所有测试进程绑定 `127.0.0.1`，使用临时目录/SQLite/随机短期 Secret，脚本不安装依赖、不访问公网、不提交运行数据。下一张可执行任务：受控真实外部 MCP/Python Executor 环境 conformance（先建立网络/信任锚/凭据代理边界），或按 P4-04 认证报告补齐真实 RECOVERABLE 证据。

## P4-06-THIRD-PARTY-LANGGRAPH-ADAPTER-01（2026-09-06）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-06-THIRD-PARTY-LANGGRAPH-ADAPTER-01 | PASS（真实可选 LangGraph 适配器、独立 Python 进程和 Java P4-04 Conformance Kit 已通过；认证等级为 MANAGED） | 2026-09-06 | `docs/contracts/p4-06-framework-selection.md`；`aios-sdk-python/examples/langgraph_adapter/{adapter.py,README.md,requirements.txt}`；`aios-sdk-python/tests/{test_langgraph_adapter.py,langgraph_adapter_server.py}`；`neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P4LangGraphAdapterConformanceTest.java`；`scripts/run-p4-06-langgraph-conformance.ps1`、`.sh`；`docs/contracts/p4-06-langgraph-adapter.md`；本账本 | Windows/Java 21：`python -m unittest tests.test_langgraph_adapter -v` 5/5，0 failure/error/skipped；`mvn -Dtest=P4LangGraphAdapterConformanceTest test` 1/1，0 failure/error/skipped，Java Conformance Kit 报告 `neuron-java/target/conformance/p4-06/langgraph-process.json` 为 18 cases、`declaredLevel=MANAGED`、`certifiedLevel=MANAGED`，11 个 CONNECTED/OBSERVED/MANAGED 全通过；两个独立进程任务 E2E（data-processing、software-verification）均 SUCCEEDED 并返回 Artifact/Evidence 引用；同一 canonical Organization/Profile/Role/ResourceSpace/Policy scope 可替换 Java ReferenceExecutor；`git diff --check` exit 0 | LangGraph framework Tool 没有接入 Action Gateway，故 GOVERNED 不声明；第三方 checkpoint API 未映射到 Neuron Checkpoint/重新鉴权，故 RECOVERABLE 不声明；真实 Provider、真实外部 Tool、远程 TLS/信任锚、Linux/macOS 和生产部署仍 `NOT_PROVEN`；上游 LangGraph import 仅有 deprecation warning，不影响退出码 |

适配器不修改核心 Runtime、Mission 或 Policy；第三方框架只存在于可选 Python 示例目录。Conformance 使用 loopback HTTP 独立进程，不把本地测试替身扩大为生产接入证明。下一张可执行任务：若需要提升治理等级，先为 LangGraph Tool 节点建立真实 canonical `ToolActionGateway`/Action Ledger/Evidence 反查，再单独申请 GOVERNED Conformance；否则继续接入另一种真实框架前先保持当前 MANAGED 边界。
## P4-06-GOVERNED-TOOL-GATEWAY-01（2026-09-06）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-06-GOVERNED-TOOL-GATEWAY-01 | PASS（LangGraph 显式 Tool 节点已接入宿主 canonical Action Gate、Action Ledger 和 Evidence 反查边界；本切片不提升适配器整体认证等级） | 2026-09-06 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LangGraphToolGateway.java`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`；`neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/LangGraphToolGatewayTest.java`；`aios-sdk-python/neuron_executor_v1/{executor.py,__init__.py}`；`aios-sdk-python/examples/langgraph_adapter/{adapter.py,README.md}`；`aios-sdk-python/tests/test_langgraph_adapter.py`；`docs/contracts/p4-06-governed-tool-gateway.md`；本账本 | Java 21：`mvn -q -pl neuron-java -am "-Dtest=LangGraphToolGatewayTest,P4LangGraphAdapterConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0；gateway 4/4，LangGraph 独立进程 conformance 1/1；Python `python -m unittest discover -s tests -t .` exit 0，32/32；`python -m py_compile neuron_executor_v1/executor.py examples/langgraph_adapter/adapter.py` exit 0；`mvn -q -pl neuron-java -am -DskipTests compile` exit 0；`git diff --check` exit 0。Gateway 报告为 `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.LangGraphToolGatewayTest.xml`，4 tests、0 failure/error；LangGraph 报告为 `neuron-java/target/conformance/p4-06/langgraph-process.json`，18 cases，整体仍 `MANAGED` | Java gateway 是真实生产 facade，并在临时 SQLite 上复用了 `GovernedToolExecutor`、ActionGate、DelegationLeaseService、Action Ledger 和 `AdapterExecutionEvidenceRepository`；Python LangGraph 是真实第三方框架，但 Python 测试中的 canonical gateway 是内存 fake，不是跨进程生产 Action endpoint；未访问公网、真实 LLM、MCP 或 Provider | LangGraph 适配器的任意框架 Tool 尚未全部纳入该边界，P4-04 的 `GOVERNED_*` case 仍诚实失败，因此整体认证不能写 GOVERNED；跨进程 Python→Java action operation、真实外部 Tool/MCP、Provider、Checkpoint/Resume、远程 TLS/信任锚和 Linux/macOS 仍 `NOT_PROVEN`。本切片只证明显式 `governed-tool` 节点在宿主提供完整 canonical context 时 fail-closed、审批拒绝不执行、digest 变化拒绝、完成动作重启后不重放且可反查 Evidence。 |

实现边界：LangGraph 节点不注册任意框架 Tool，也不接受 caller 自报的 allow/identity/digest；它只构造带 `CanonicalGovernanceContext` 的 `ActionRequest` 并调用注入的 `CanonicalToolActionGateway`。Java `LangGraphToolGateway` 校验固定 Tool、身份、委派、Evidence scope、operation/digest，先落 Route/Action facts，再进入现有 Gate/Ledger，最后写 Result fact 并按 `organizationId/runId/actionId` 反查完整 Evidence。缺少 context/gateway、身份或摘要不一致均在真实副作用前拒绝；同一 action 在新 gateway/新进程生命周期下从 Ledger 复用结果。

下一张可立即执行任务：`P4-06-GOVERNED-TOOL-GATEWAY-PROCESS-CONFORMANCE-01`，为 Python LangGraph worker 与真实本地 Neuron operation boundary 增加独立进程 Action 请求协议；在该协议和真实跨进程 Evidence 反查通过前，不提升整体 GOVERNED 等级。

## P4-06-GOVERNED-TOOL-GATEWAY-PROCESS-CONFORMANCE-01（2026-09-06）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-06-GOVERNED-TOOL-GATEWAY-PROCESS-CONFORMANCE-01 | PASS（显式 LangGraph governed-tool 节点已通过真实本地 Neuron operation boundary；适配器整体仍为 MANAGED） | 2026-09-06 | `neuron-java/src/main/java/com/ouisani/aios/core/network/AgentAdapterV1Routes.java`; `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LangGraphToolActionOperationService.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P4LangGraphToolGatewayProcessConformanceTest.java`; `aios-sdk-python/neuron_executor_v1/transport.py`; `aios-sdk-python/tests/langgraph_tool_process_worker.py`; `docs/contracts/p4-06-governed-tool-gateway-process-conformance.md`; 本账本 | Windows/Java 21：先 `mvn -q -pl neuron-java -am -DskipTests package`，再独立进程测试 exit 0；组合回归 `mvn -q -pl neuron-java -am "-Dtest=LangGraphToolGatewayTest,P4LangGraphAdapterConformanceTest,P4LangGraphToolGatewayProcessConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0，共 6 tests（4+1+1），0 failure/error/skipped。Python `python -m py_compile neuron_executor_v1/transport.py examples/langgraph_adapter/adapter.py tests/langgraph_tool_process_worker.py` exit 0；`python -m unittest discover -s tests -t .` exit 0，32 tests，0 failure/error/skipped。新报告：`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.P4LangGraphToolGatewayProcessConformanceTest.xml` 1/1；过程报告 `neuron-java/target/conformance/p4-06/langgraph-process.json` 保持 18 cases、认证 MANAGED；`git diff --check` 待文档写入后复验 | 真实跨进程证据限于本机 loopback、临时 SQLite、固定只读 `langgraph.safe_action`、随机短期 Secret 和本地已安装 LangGraph；未证明真实外部 Tool/MCP/Provider、远程 TLS/信任锚、Linux/macOS、Checkpoint/Resume 或任意框架 Tool 的 GOVERNED；全产品副作用旁路仍按精确清单审查 | 

本切片的生产边界是 `Python LangGraph worker → HttpTransport（Bearer header，不进 URL/payload）→ /api/v1/adapter/action → LangGraphToolActionOperationService → LangGraphToolGateway → ActionGate/Delegation/Action Ledger/Evidence`。首次请求完成一次副作用，第二个独立 worker 请求返回 durable replay；重启后已完成 Ledger/Evidence 可反查，但旧 Delegation/Approval 被启动边界失效化，旧授权请求 fail-closed；摘要篡改不产生新 Action/Result/Evidence。操作只接受固定安全读叶子，不查全局 ToolRegistry，不执行任意框架 Tool；因此不把本地单叶闭环扩大为整体 GOVERNED。下一张可执行任务：若要继续提升治理等级，先把 LangGraph 任意 Tool 映射到逐工具固定 host binding 并补真实外部进程/信任锚证据；否则保持当前 MANAGED 认证边界。

## P4-06-GOVERNED-TOOL-HOST-BINDING-CONFORMANCE-01（2026-09-06）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-06-GOVERNED-TOOL-HOST-BINDING-CONFORMANCE-01 | PASS（固定 `langgraph.safe_action` host binding 已取得作用域为单工具的 GOVERNED conformance；LangGraph 适配器整体仍 MANAGED） | 2026-09-06 | `aios-sdk-python/examples/langgraph_adapter/adapter.py`、`__init__.py`、`README.md`；`aios-sdk-python/neuron_executor_v1/transport.py`；`aios-sdk-python/tests/langgraph_tool_process_worker.py`、`tests/test_langgraph_adapter.py`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LangGraphToolActionOperationService.java`；`neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P4LangGraphToolGatewayProcessConformanceTest.java`；`docs/contracts/p4-06-langgraph-adapter.md`、`docs/contracts/p4-06-governed-tool-gateway-process-conformance.md`；本账本 | Java 21：`mvn -q -pl neuron-java -am "-Dtest=P4LangGraphToolGatewayProcessConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0，1/1；组合回归 `mvn -q -pl neuron-java -am "-Dtest=LangGraphToolGatewayTest,P4LangGraphAdapterConformanceTest,P4LangGraphToolGatewayProcessConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` exit 0，共 6 tests（4+1+1），0 failure/error/skipped；Python `python -m unittest tests.test_langgraph_adapter` exit 0，11/11；`python -m unittest discover -s tests -t .` exit 0，35/35；`python -m py_compile neuron_executor_v1/transport.py examples/langgraph_adapter/adapter.py tests/langgraph_tool_process_worker.py` exit 0；机器报告 `neuron-java/target/conformance/p4-06/langgraph-safe-action.json` 的 `declaredLevel=GOVERNED`、`certifiedLevel=GOVERNED`，4/4 GOVERNED case 通过；`git diff --check` 待本轮账本写入后复验 | 真实实现是固定 binding 校验、真实本地 Neuron operation boundary、ActionGate/Delegation/Action Ledger/Evidence 和独立 Python LangGraph worker；测试替身仅为固定只读 Tool、临时 SQLite/ResourceSpace、loopback 进程和随机短期 Secret。首次动作、重复 durable replay、过期 Approval、binding/capability 替换均在真实本地 Java 进程边界验证；没有访问公网、真实 Provider、真实外部 MCP 或用户数据 | `GOVERNED` 只对 `neuron.langgraph.safe-action.v1`（`langgraph.safe_action`、`read`、`resource://langgraph-safe`、固定 schema digest）生效；未绑定/任意框架 Tool 仍为 `MANAGED`，不能用该报告升级整个 LangGraph。Checkpoint/Resume、远程 TLS/信任锚、Linux/macOS、真实外部 Tool/Provider 和全产品副作用旁路仍 `NOT_PROVEN` | 

实现要点：Python `LangGraphToolBinding.safe_action()` 是唯一可注入的绑定工厂；绑定模式才增加 `GOVERNED` capability 和 `ACTION_GATE`/`ACTION_LEDGER`/`AUDIT_EVIDENCE` 证据码。Java `LangGraphToolActionOperationService` 对同一 binding id/schema digest 再校验，固定 Tool 不查 Registry；任一绑定替换在副作用前拒绝。`langgraph-process.json` 仍保留适配器整体 18-case `MANAGED` 报告，新增 `langgraph-safe-action.json` 是只认证单个 Tool binding 的作用域报告。下一张可立即执行任务：若要扩展 GOVERNED，逐工具新增精确 host binding 和独立真实进程证据；不要把任意 LangGraph Tool 或整体适配器自动升为 GOVERNED。

## P4-07-ONBOARDING-DIAGNOSTICS-COLD-START-01（2026-09-06）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| P4-07-ONBOARDING-DIAGNOSTICS-COLD-START-01 | `PARTIAL`（Windows 冷启动和文档/诊断闭环通过；Linux 运行证据 `NOT_PROVEN`） | 2026-09-06 | `docs/adapter-protocol.md`、`docs/conformance.md`、`docs/adapter-versioning.md`、`docs/adapter-diagnostics.md`、`docs/quickstart-python.md`、`docs/quickstart-java.md`；`docs/implementation/P4-07-COLD-START-REPORT.md`；`aios-sdk-python/tools/fake_control_plane.py`、`tools/neuron_adapter_diagnose.py`、`tools/__init__.py`、`examples/quickstart_executor.py`、`tests/test_p4_07_tools.py`；`neuron-java/executor-sdk/examples/com/ouisani/aios/sdk/v1/quickstart/QuickstartExecutor.java`；`scripts/run-p4-07-sandbox.ps1`、`.sh`、`run-p4-07-cold-start.ps1`、`.sh`；本账本 | Windows/Java 21/Python 3.13.3：`.\scripts\run-p4-07-cold-start.ps1` exit 0，`COLD_START_RESULT=PASS elapsedMs=7051 blockers=0 network=not-contacted`；诊断 7/7（handshake/schema/auth/heartbeat/cursor/cancel/action-gate）；Python P4-07 工具测试 2/2；Python SDK 全套 `python -m unittest discover -s tests -t .` 37/37；Java SDK `mvn -q -f neuron-java/executor-sdk/pom.xml test` 17/17；Java quickstart 编译运行返回 `SUCCEEDED` 和 Artifact；`git diff --check` exit 0 | Fake Control Plane、FakeTransport、Python StructuredTextExecutor 和 Java ReferenceExecutor 是离线/内存测试替身；没有访问公网、LLM、Provider 或用户数据。Linux/macOS 未运行：WSL 没有可用 Linux 用户空间，Docker Engine 未启动，因此 shell 入口保留 `NOT_PROVEN`。真实远程凭据、真实外部 Executor、生产部署和第三方 Provider 不由本工单证明 |

交付边界：协议文档固定 v1 operation、错误、Idempotency、cursor、鉴权、版本/弃用和治理等级语义；Python/Java quickstart 只使用公开 SDK；标准库 Fake Control Plane 实现 `/ready`、`/schema`、describe/register/health/start/events/result/cancel/action，Action 默认 DENY 且不产生副作用；诊断命令支持 `--mode fake` 和使用环境变量名的 `--mode live`。冷启动从新建临时空目录开始，实际首个 Artifact 回写和取消均已验证。下一张可立即执行任务：在真实 Linux 主机或可用 Linux 容器执行 `run-p4-07-cold-start.sh`，再决定是否把 P4-07 从 `PARTIAL` 提升为跨平台 `PASS`；同时继续保持 Fake/Reference 证据不等同于生产 Provider 证明。

## NONSOAK-EXTERNAL-BOUNDARY-CLOSURE-20260908（2026-09-08）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| NONSOAK-EXTERNAL-BOUNDARY-CLOSURE-20260908 | `PARTIAL` | 2026-09-08 | `neuron-java/scripts/python-http-executor.py`；`aios-sdk-python/tests/langgraph_adapter_server.py`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ApprovalEvidenceDtos.java`；`ControlPlaneApiV1AdvancedRoutes.java`；`neuron-workflow-ui/src/lib/approvalEvidence.ts`、`src/components/ApprovalEvidence.tsx`、`src/lib/runControl.ts`、`src/components/RunControl.tsx`；`FileMemoryContentProvider.java`、`MemoryGovernanceService.java`、`ControlPlaneGatewayComposition.java`、`OpenAiAdapter.java`、`RoleSelector.java`、`StartupValidator.java`、`AiosShell.java`、`LocalAdapterComposition.java`；新增对应 Java/Python 测试；`docs/integration/EXTERNAL_BOUNDARY_INPUTS.md`；本证据记录 | Java 21：`mvn -q clean test` exit 0，fresh XML 390 files / 2373 tests / 0 failures / 0 errors / 11 skips；`mvn -q -DskipTests compile` exit 0；`mvn -q -DskipTests package` exit 0。Python `python -m unittest discover -s tests -t .` 为 37/37，`python -m unittest tests.real_neuron_conformance -v` 为 3/3、16.172s。前端 `npm run check/lint/test:run/build` 均 exit 0，20 files / 47 tests。Java 真实本地边界验证了独立 Python worker、401、协议、重启 durable facts；新临时目录启动报告 schema 46、Java 21、Builtin/HTTP 两个 Adapter AVAILABLE 并安全停止；`git diff --check` 待本账本写入后复验 | 本地 File Memory/SQLite index 和 Artifact verifier 是 `LOCAL_ALPHA`，不是外部 Provider；Python/HTTP 是 loopback 独立进程，外部部署仍 `NOT_PROVEN`。没有真实 Provider endpoint/model/key、MCP trust anchor/credential、SSH/Slurm host/key/known_hosts、Browser Remote 或 Docker daemon；真实 token/cost 仍 `UNKNOWN`，完整 legacy side-effect inventory 仍非零；P3-09 24h profile 按要求未运行，不能写 PASS。默认 PATH 首个 java 仍为 JDK17，但进程级 `D:\JDKS` Java21 可复验 Maven/启动，不改系统 PATH |

本轮修复了旧 Python HTTP worker 与 Java `HttpAgentAdapter` 的 404/协议缺口；Provider 配置的
SecretRef 解析失败改为启动前 fail-fast，外部 embedding 错误不再伪造向量，费用不再按字符/模型
名估算；本地 Memory 正文改为文件型 digest-verified provider，外部引用没有正文时明确标记
`REFERENCE_ONLY_UNMOUNTED`；启动组合显式注册 Builtin/HTTP Executor；Approval DTO 现在带
真实 execution result。`ALLOW_ONCE → Result → Evidence` 只有在测试/操作员提供完整 canonical
Delegation、PolicyDecision、Approval 和 AgentInstance context 时执行，缺 context 仍拒绝。

本账本写入完成后再次执行 `git diff --check`，exit 0。

本记录遵循 Neuron 主推进文档；`ICAN_PROJECT_PLAN.md` 仅为 fixture/回归资料。缺少外部凭据、
主机、信任锚或 daemon 时不能把本地测试替身升级为生产证据，也没有启动 24 小时 soak。

下一张可立即执行任务：用户提供一套非生产、最小权限的 Provider 或外部 Executor/MCP/SSH
测试边界后，按 `docs/integration/EXTERNAL_BOUNDARY_INPUTS.md` 逐项执行真实 conformance；
在外部输入到位前，保留本任务 `PARTIAL`，不宣称 Neuron 全产品或阶段 3/4 外部出口通过。

## PROVIDER-REAL-CONNECTION-20260908（2026-09-08）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| PROVIDER-REAL-CONNECTION-20260908 | `PARTIAL` | 2026-09-08 | 未修改产品代码；补充 `docs/implementation/NONSOAK_EXTERNAL_BOUNDARY_RECHECK_20260908.md` 与 `docs/integration/EXTERNAL_BOUNDARY_INPUTS.md` 的真实 Provider 证据 | 从 `E:\ouisani\.env` 仅在当前进程注入 endpoint/model/key；Java 21 `jshell --class-path E:\ouisani\neuron-java\target\aios.jar` 发出一次最小请求，实际 endpoint host `api.siliconflow.cn`、model `Qwen/Qwen2.5-72B-Instruct`，响应 `OK`，usage 29 input/1 output，cost=null，exit 0；密钥未输出 | 这是单次非生产 Provider 连通性证明，不是完整 Mission/Run/Action 账单证明；Provider 未返回 cost，真实费用和预算仍 `UNKNOWN/NOT_PROVEN`；没有执行 Tool/MCP/SSH/Slurm/Browser/Docker；`OPENAI_API_KEY` 只因用户明确授权才读取，未写入配置或日志 |

本次证明了 `.env` 里的真实 Provider endpoint/model/key 能被 OpenAiAdapter 使用；不把 Provider
usage 伪装成费用，也不把一次模型请求扩展为全产品外部边界通过。`git diff --check` 在本记录
写入后仍需复验。

## PROVIDER-RUN-BOUNDARY-20260908（2026-09-08）

| taskId | 状态 | 日期 | 本轮实际修改文件 | 本轮测试证据 | 未解决风险与影响范围 |
|---|---|---|---|---|---|
| PROVIDER-RUN-BOUNDARY-20260908 | `PASS`（真实 Provider 已进入 Run/Application boundary；canonical context、Action、Result、Evidence 回写均反查通过） | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/adapter/AgentAdapter.java`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/AdapterExecutionService.java`；`neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ProviderAgentAdapter.java`；`neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/RealProviderRunBoundaryTest.java`；本账本；`docs/implementation/NONSOAK_EXTERNAL_BOUNDARY_RECHECK_20260908.md`；`docs/integration/EXTERNAL_BOUNDARY_INPUTS.md` | Java 21：`mvn '-Dtest=RealProviderRunBoundaryTest' '-Daios.real.provider.run=true' test` exit 0，1/1，0 failure/error/skipped，`BUILD SUCCESS`，结束 `2026-09-08T21:24:58+08:00`；真实 Provider 在未审批阶段调用 0 次，`ALLOW_ONCE` 后调用 1 次；Provider 实际收到 canonical organization/run/node/agentInstance/executor/action context；ActionLedger `COMPLETED`、Result fact、UsageFact 和 `AdapterExecutionEvidenceRepository#findExecutionEvidenceByAction` 反查通过，Evidence `VERIFIED`；受影响本地回归 24/24 通过；`git diff --check` 待本轮文档写入后复验 | `CountingProvider` 只做调用计数和上下文捕获，模型调用委托真实 `OpenAiAdapter`；本次证明为一次非生产真实网络 Run，不证明 Provider cost/budget（cost 未返回，仍 `UNKNOWN`）、Artifact 正文、生产稳定性、外部 MCP/SSH/Slurm/Browser/Docker 或全产品 legacy 治理；普通 Maven 测试保持不访问真实 Provider，集成测试需显式 opt-in |

实现边界：`ProviderAgentAdapter#start` 只生成结构化、审批前 Action，不在 start 阶段调用模型；`AdapterExecutionService#continueAfterApproval` 重新校验 action digest、canonical Delegation/PolicyDecision/Approval 和 Evidence scope，然后调用 `AgentAdapter#result(runId, canonicalContext)`。`ProviderAgentAdapter` 用短期 `ProviderCallContext` 传入真实 `LlmProvider`，结果和 usage 经现有事实源回写；没有 cost 时保留 null，不估算。为兼容外部长 ID，审批 decision ID 超过 StableId 限制时使用引用哈希，不降低 fail-closed 校验。

下一张可立即执行任务：接入真实 Provider 的 cost/budget 计量或在用户提供外部 Executor/MCP/SSH
边界后运行对应 conformance；本切片已完成，不应把单次 Provider Run 证据扩大为阶段 3/4
外部出口 PASS。

## P3-02-LEGACY-RUN-CONTROL-01（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-RUN-CONTROL-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/network/RunRoutes.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/LegacyControlPlaneApiAdapterTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/network/ControlPlaneRouteArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21 定向回归 9/9，0 failure/error/skipped：`mvn '-Dtest=LegacyControlPlaneApiAdapterTest,ControlPlaneRouteArchitectureTest,RunApplicationServiceTest' test`；旧 control/continue HTTP 入口实测 503 结构化拒绝；`git diff --check` 待最终复验 | 该切片只移除 RunRoutes 的两个旧变更旁路；只读 WorkflowEngine 快照、执行编排和其它 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 入口仍需逐项处理；全产品治理、真实外部边界、Provider cost/budget、自动恢复和 24h soak 仍未证明 |

实现说明：显式注入 `RunApplicationService` 的 `/control` 路径保留组织/Run/幂等键校验；
无 service 的旧兼容重载不再调用 `WorkflowEngine#controlRun` 或 `#continueRun`，分别返回
`CANONICAL_RUN_CONTROL_REQUIRED` 与 `CANONICAL_RUN_CONTINUATION_REQUIRED`。测试通过本地
loopback Javalin 和临时会话验证，不使用真实 LLM、MCP、SSH、Docker 或公网。

下一张可执行任务：从精确清单迁移下一个仍未收口的旧 Process/Remote/Browser/VFS 或
AgentMailbox caller；先补 fail-closed、幂等与 Evidence 反查，再删除对应旧变更调用，禁止
扩大 allowlist。

## P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-02（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-SYSTEM-PROMPT-GIT-02 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/context/NativeGitObservation.java`; `neuron-java/src/main/java/com/ouisani/aios/core/context/SystemPromptBuilder.java`; `neuron-java/src/test/java/com/ouisani/aios/core/context/NativeGitObservationBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/context/SystemPromptBuilderCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; 两份架构/迁移账本 | Java 21：固定 Git 观察、非法 argv、编排层无 ProcessBuilder、精确 inventory 和默认 Profile 回归共 11/11，0 failure/error/skipped；`BUILD SUCCESS`，结束 2026-09-08 22:43:25 | 只收口只读 Git 观测编排；其它 legacy Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox 和完整 Action/Evidence 反查仍不是全产品 PASS；真实外部边界、Provider cost/budget、自动恢复与 24h soak 不受本切片改变 |

实现说明：生产 `SystemPromptBuilder` 现在通过 `NativeGitObservation::run` 使用固定只读
argv；测试替身是临时目录和离线非法参数断言，未访问网络、模型、Provider、Docker 或用户数据。
没有删除精确 allowlist，只把其所有权从编排类更新到 native leaf。

## P3-02-LEGACY-FILE-MAILBOX-CLEAR-01（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-FILE-MAILBOX-CLEAR-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/team/FileMailboxBackend.java`; `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/FileMailboxCanonicalBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/architecture/SideEffectArchitectureTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21：`mvn '-Dtest=FileMailboxCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest' test` exit 0；9 tests，0 failure/error/skipped；结束 `2026-09-08T22:53:07+08:00`；`FileMailboxCanonicalBoundaryTest` 4、`SideEffectArchitectureTest` 3、`DefaultProfileSideEffectArchitectureTest` 2；`clearInbox` 拒绝且未领取文件保持不变 | 只关闭无上下文的 FileMailbox 批量删除；没有新增清理能力。其它旧 AgentMailbox/A2A/Process/MCP/Remote/Browser/VFS、Workflow 编排、完整 Action/Evidence 反查、真实外部边界和 Provider cost/budget 仍未完成 |

实现说明：`clearInbox` 现在是显式拒绝边界；消息只能在 canonical durable consumption claim
之后按 messageId ACK。测试中的临时目录和 `.msg` 文件仅验证删除不会发生，不是生产数据替身。

## P3-02-LEGACY-TEAM-EVENTBUS-PUBLISHER-01（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-TEAM-EVENTBUS-PUBLISHER-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamManager.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/TeamEventPublisher.java`; `neuron-java/src/main/java/com/ouisani/aios/core/team/LegacyTeamEventBusPublisher.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerEventPublisherBoundaryTest.java`; `neuron-java/src/test/java/com/ouisani/aios/core/team/TeamManagerEventPublisherArchitectureTest.java`; 本清单与 `SIDE_EFFECT_PATHS.md` | Java 21 定向回归 25/25，0 failure/error/skipped；`TeamManager` 注入发布器测试通过；源码护栏确认旧 `EventBus` 只存在于显式适配器；默认 Profile 旁路数 0；结束 `2026-09-08T23:02:39+08:00` | 仅隔离 TeamManager 的旧事件发布依赖；未把内存 TeamState 变成持久 canonical 事实，也未迁移任务分配/消息/关闭或其它 Process/MCP/Remote/Browser/VFS/A2A 入口；全产品治理、真实外部边界、Provider cost/budget、自动恢复和 24h soak 仍不是 PASS | 

实现说明：生产默认适配器仍同步广播旧频道，测试注入捕获器只是离线验证替身；没有访问
公网、真实 Provider、Docker 或用户数据。下一项可执行任务为从精确 inventory 选择仍可触达的
Process/Remote/Browser/VFS/A2A/AgentMailbox caller，先补 fail-closed、幂等与 Evidence 反查。

## P3-02-LEGACY-A2A-NODE-EVENTBUS-01（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-A2A-NODE-EVENTBUS-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `A2aEventPublisher.java`; `LegacyA2aEventBusPublisher.java`; `A2aFederationEventPublisherBoundaryTest.java`; `A2aFederationEventPublisherArchitectureTest.java`; 两份架构/迁移账本 | Java 21 定向回归 25/25，0 failure/error/skipped；`A2aFederation` 注册/注销使用注入发布器，精确兼容频道和顺序保持；结束 `2026-09-08T23:08:34+08:00` | 仅收口 A2A 节点旧 EventBus 发布依赖；没有迁移远程 sender、跨进程 ledger 或其它副作用入口，也没有把 EventBus 投影当持久事实 |

实现说明：默认生产适配器仍同步使用 `LegacyA2aEventBusPublisher` 保持旧消费者兼容，测试
使用捕获发布器，不访问公网、真实远程节点、Provider 或用户数据。下一张继续选择精确
inventory 项，禁止用 A2A/Process/Remote/Browser/VFS 包通配替代逐入口证据。

## P3-02-LEGACY-APP-MANAGER-BASH-01（2026-09-08）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-APP-MANAGER-BASH-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java`; `AppExecutionBoundary.java`; `GovernedAppExecutionBoundary.java`; `AppOutputEventPublisher.java`; `LegacyAppOutputEventBusPublisher.java`; `AiosAppManagerCanonicalBoundaryTest.java`; `AiosAppManagerOutputPublisherBoundaryTest.java`; `AiosAppManagerOutputPublisherArchitectureTest.java`; `SideEffectArchitectureTest.java`; 两份架构/迁移账本 | Java 21：18/18 定向回归通过（0 failure/error/skipped），结束 `2026-09-08T23:43:57+08:00`；默认装配在 `flushVfsToPhysicalWorkspace` 前拒绝；源码护栏确认 `onStart` 不再直接调用 `BashTool` 或全局 EventBus | 只迁移 `GenericAppAgent#onStart` 的 direct Bash call，并隔离 stdout EventBus 投影；文件/VFS 写入仍需单独任务；真实 shell 正向 Action、完整 Evidence、其它 legacy Process/MCP/Remote/Browser/VFS 和全产品治理仍 `NOT_PROVEN` |

默认 `configure(TaskScheduler)` 使用拒绝边界，避免旧调用方静默取得 shell 能力；显式
`configure(TaskScheduler, AppExecutionBoundary, AppOutputEventPublisher)` 才允许宿主接入真实治理
实现和事件投影。`preflight` 现在在所有旧目录/VFS 准备前拒绝无上下文调用。测试替身只覆盖
拒绝、固定输入、频道兼容和 wiring，不代替真实 shell/Provider/外部服务证明。下一张可执行任务：
迁移精确 inventory 中下一条仍可触达的 Process/Remote/Browser/VFS 叶子，并先补 fail-closed、
幂等和 Evidence 反查测试。

## P3-02-LEGACY-WORKFLOW-EVENTBUS-PUBLISHER-01（2026-09-08）

## P3-02-LEGACY-WORKFLOW-LAUNCH-01（2026-09-09）

## P3-02-LEGACY-WORKFLOW-DAG-ENTRY-01（2026-09-09）

| taskId | 状态 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-DAG-ENTRY-01 | PASS | `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java`; `neuron-java/src/test/java/com/ouisani/aios/user/apps/omnifactory/WorkflowLegacyLaunchBoundaryTest.java`; 两份迁移账本 | Java 21 最终回归 12/12，0 failure/error/skipped，结束 `2026-09-09T21:59:53+08:00`；公开两参数 DAG 重载与带 mission 私有兼容重载均在文件/VFS 前拒绝；canonical decisions 路径保留 | 只迁移旧 DAG launch gate；节点执行、工具/网络/文件叶子、WorkflowHealer、真实正向 launch、外部 Provider cost/budget、全产品 Evidence 仍 `NOT_PROVEN` |

实现说明：初次回归捕获了公开重载遗漏，修复后以最终组合命令重新验证；未用测试替身伪造
canonical route 或副作用成功。下一张可立即执行任务：从精确 allowlist 继续选择 Process/MCP/
Remote/Browser/VFS/AgentMailbox 入口，或为显式 canonical Workflow launch 接入真实 Evidence。

| taskId | 状态 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-LAUNCH-01 | PASS | `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowLaunchBoundary.java`; `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java`; `neuron-java/src/test/java/com/ouisani/aios/user/apps/omnifactory/WorkflowLegacyLaunchBoundaryTest.java`; 两份迁移账本 | Java 21 定向回归 11/11，0 failure/error/skipped，结束 `2026-09-09T21:51:04+08:00`；legacy `executeWorkflow` 在 workspace/VFS/DAG 前返回 `CANONICAL_WORKFLOW_LAUNCH_REQUIRED`；默认 Profile 旁路仍 0 | 尚无真实 canonical legacy launch decision；`executeDag` 及旧 TopologyCompiler/InitDaemon 仍需独立迁移；全产品旧副作用、Provider cost/budget、真实外部执行和 Evidence 反查仍 `NOT_PROVEN` |

实现说明：`WorkflowLaunchBoundary.Request` 只携带稳定摘要与 SHA-256，不把清单正文或敏感
参数写入诊断。原有三参数构造器保持兼容但 deny-only，四参数构造器是显式注入点。没有修改
Prompt、DAG 逻辑或测试为假成功。下一张可立即执行任务：迁移 `WorkflowEngine#executeDag`
旧入口或精确清单中的下一个 Process/MCP/Remote/Browser/VFS 叶子。

## P3-02-LEGACY-A2A-REMOTE-CONTROL-01（2026-09-09）

## P3-02-LEGACY-A2A-STATUS-REPLY-01（2026-09-09）

| taskId | 状态 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|
| P3-02-LEGACY-A2A-STATUS-REPLY-01 | PASS | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationRemoteIngressTest.java`; 两份迁移账本 | Java 21 A2A/架构回归 35/35，0 failure/error/skipped，结束 `2026-09-09T21:43:54+08:00`；旧 status query 不再读取 TeamRegistry 或进入 HTTP 发送 | canonical control-reply/status API 尚未接入；此项仅 fail-closed，真实远程 status、跨进程 event ledger、外部 A2A 和全产品治理仍 `NOT_PROVEN` |

实现说明：`handleStatusQuery` 现在明确拒绝未有 scope 的 legacy control response，避免把本地
内存 Agent 状态变成未审计的远程事实。测试为离线回归，不代表真实外部节点可用。下一张可立即
执行任务：继续从精确 allowlist 选择 Process/MCP/Remote/Browser/VFS 或 AgentMailbox sender。

## P3-02-LEGACY-APP-MANAGER-LAUNCH-01（2026-09-09）

| taskId | 状态 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|
| P3-02-LEGACY-APP-MANAGER-LAUNCH-01 | PASS | `neuron-java/src/main/java/com/ouisani/aios/user/bin/AppLaunchBoundary.java`; `neuron-java/src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java`; `neuron-java/src/test/java/com/ouisani/aios/user/bin/AiosAppManagerLaunchBoundaryTest.java`; 两份架构/迁移账本 | Java 21 定向回归 21/21，0 failure/error/skipped，结束 `2026-09-09T21:35:43+08:00`；默认 legacy launch 在 workspace/VFS/thread 前返回 `APP_CANONICAL_LAUNCH_REQUIRED`；`git diff --check` 待本轮最终复验 | 正向 canonical launch 尚未接入真实 Run/Evidence；allowlist 中仍保留 install/VFS/spawn 叶子；其它旧副作用、真实外部边界、Provider cost/budget 和全产品治理仍 `NOT_PROVEN` |

实现说明：`AppLaunchBoundary.LaunchRequest` 对 manifest 做稳定 digest 绑定并防止 mount map 被
外部修改；四参数 `configure` 是唯一显式注入点，旧重载继续 deny-only。测试没有使用 shell、
真实 Provider、Docker 或用户数据来伪造正向结果。下一张可立即执行任务：选择下一个精确
allowlist 的 Process/MCP/Remote/Browser/VFS 入口，先补 fail-closed、幂等和 Evidence 反查。

| taskId | 状态 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|
| P3-02-LEGACY-A2A-REMOTE-CONTROL-01 | PASS | `neuron-java/src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java`; `neuron-java/src/test/java/com/ouisani/aios/core/a2a/A2aFederationRemoteIngressTest.java`; `docs/architecture/SIDE_EFFECT_PATHS.md`; `docs/implementation/P2-10_LEGACY_ENTRY_INVENTORY.md` | Java 21 定向 A2A/架构回归 34/34，0 failure/error/skipped，结束 `2026-09-09T21:24:41+08:00`；旧非 Action 控制消息在 HTTP 前返回 `A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED`；Action 发送和信任边界保持通过 | 这是 fail-closed 收口，不是 canonical control-message sender 实现；其它 A2A/AgentMailbox、Process/MCP/Remote/Browser/VFS、真实外部执行、全产品 Evidence 和跨进程 durable event ledger 仍 `NOT_PROVEN` |

实现说明：`A2aFederation#sendMessage` 的旧控制分支不再直接调用 `sendOverHttp`。测试使用
loopback 失败端点验证传输未发生；没有访问公网或真实远程节点，也没有把测试替身当作生产治理证明。
下一张可立即执行任务：继续从精确 allowlist 选择一个仍可达的 Process/Remote/Browser/VFS 或
AgentMailbox 叶子，先补 fail-closed、幂等和 Evidence 反查测试。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-WRITE-01（2026-09-09）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LOCALBACKEND-WRITE-01 | `PASS` | 2026-09-09 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/LocalBackend.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedFileBackend.java`; `LocalBackendTest.java`; `LocalBackendCanonicalBoundaryTest.java`; `SideEffectArchitectureTest.java`; 两份迁移账本 | Java 21：架构与默认 Profile 护栏 5/5 通过，结束 `2026-09-09T22:21:15+08:00`；裸 `LocalBackend#write_file` 无文件副作用；host/VFS 正向测试经真实 `GovernedToolExecutor`，token、目标和 digest 校验在叶子前执行 | 只收口 LocalBackend 写入；删除、HostSourceNode、Browser/VFS 其它叶子、canonical Run/Evidence 全链路、真实外部 Provider 和全产品治理仍 `NOT_PROVEN` |

实现说明：`write_file` 继续保留源码兼容性但 deny-only；旧四参数 `write_file_governed` 也 deny-only，
新增五参数 governed 入口要求一次性 `GovernedExecutionToken`。未知 Backend 不再调用 raw 写入。
低层测试没有新增 bypass，而是改用受治理执行器。下一张可立即执行任务：迁移精确 allowlist 中的
`LocalBackend#delete_path` 或另一个未收口 Process/MCP/Remote/Browser/VFS 入口。

## P3-02-LEGACY-PROCESS-LOCALBACKEND-DELETE-01（2026-09-09）

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-PROCESS-LOCALBACKEND-DELETE-01 | `PASS` | 2026-09-09 | `neuron-java/src/main/java/com/ouisani/aios/core/sandbox/LocalBackend.java`; `neuron-java/src/main/java/com/ouisani/aios/core/action/GovernedFileBackend.java`; `LocalBackendTest.java`; `LocalBackendCanonicalBoundaryTest.java`; `SideEffectArchitectureTest.java`; 两份迁移账本 | Java 21：完整回归 49/49，0 failure/error/skipped，结束 `2026-09-09T22:32:32+08:00`；裸删保留文件，host governed delete 经 token/目标/digest 边界，架构与默认 Profile 护栏通过 | 只收口 LocalBackend 删除；HostSourceNode、Browser/VFS 其它叶子、canonical Run/Evidence 全链路、真实外部 Provider 和全产品治理仍 `NOT_PROVEN` |

实现说明：裸 `delete_path` 现在 deny-only，正向删除要求 `GovernedExecutionToken`、身份、目标、
过期与 digest 校验后才进入精确叶子；未知 Backend 不调用 raw delete。下一张可执行任务：继续
迁移精确 allowlist 中的 HostSourceNode 或其它 Process/MCP/Remote/Browser/VFS 入口。

| taskId | 状态 | 日期 | 修改文件 | 测试证据 | 未解决风险 |
|---|---|---|---|---|---|
| P3-02-LEGACY-WORKFLOW-EVENTBUS-PUBLISHER-01 | `PASS` | 2026-09-08 | `neuron-java/src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java`; `WorkflowEventPublisher.java`; `LegacyWorkflowEventBusPublisher.java`; `WorkflowEngineEventPublisherBoundaryTest.java`; 两份架构/迁移账本 | Java 21：8/8 定向回归通过（0 failure/error/skipped），结束 `2026-09-08T23:54:54+08:00`；6 个旧事件发布点均经注入端口，旧限流频道 payload 回归通过 | 只收口 WorkflowEngine 的 EventBus 兼容依赖；不等同于迁移 GraphEngineEvent、恢复器或 DAG 执行，其他 Process/MCP/Remote/Browser/VFS/A2A/AgentMailbox、真实外部边界、Provider cost/budget 和全产品治理仍 `NOT_PROVEN` |

实现说明：默认构造器使用显式 `LegacyWorkflowEventBusPublisher` 保持现有消费者兼容，
测试使用本地 EventBus 捕获器和源码护栏；没有访问公网、真实 Provider、Docker 或用户数据。
下一张继续选择精确 inventory 项，先补负面边界、幂等和 Evidence 反查再迁移。
