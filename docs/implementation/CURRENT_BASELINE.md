# CURRENT_BASELINE

| 字段 | 值 |
|---|---|
| taskId | P0-01 |
| 状态 | PASS：基线已真实、可复现地记录；不代表 Stage 0 已通过 |
| 采集日期 | 2026-08-21 |
| 时区 | Asia/Shanghai |
| 核心测试运行时间 | 2026-08-21 15:33:07 +08:00 |
| 本工单产品代码修改 | 无 |

## 1. 基线原则

本文件只记录本次实际读取或运行得到的结果。历史 target/surefire-reports 不作为本次测试证据；本次测试证据来自 Maven 实时输出及本次运行生成的报告文件时间戳。

当前工作树在 P0-01 开始前已存在未提交修改。P0-01 先阅读了完整的 neuron-java/pom.xml diff：现有 diff 只有 SQLite JDBC 依赖，未覆盖 GraalVM、JUnit/Surefire 或 shade 配置。P0-01 未修改 pom.xml、产品源码或测试源码。

## 2. 实际工具版本

| 工具 | 实际结果 | 基线判断 |
|---|---|---|
| Maven | Apache Maven 3.9.9 | 可用 |
| Maven 实际 JVM | Java 21.0.9，Microsoft，runtime D:\JDKS | PASS |
| 直接 java | Java 21.0.9，Microsoft，runtime D:\JDKS | PASS：新进程 PATH 首项为 JDK 21 |
| Node | v24.19.0 | PASS：满足 lockfile 的受支持分支 |
| npm | 11.6.2 | 可用 |

直接 Java 的 Windows PATH 顺序如下：

~~~text
1:  D:\JDKS\bin
2:  e:\Trae CN\bin
...
42: D:\JDKS\bin
43: C:\Program Files\Common Files\Oracle\Java\javapath
~~~

新的 PowerShell 进程中 PATH 首个 Java 为 D:\JDKS；桌面进程若在 PATH 修复前已启动，仍可能保留旧环境快照，需重新打开终端后再复制直接命令。

前端依赖约束：

~~~text
package.json engines: node ^20.19.0 || ^22.13.0 || >=24.0.0; npm >=10
package-lock.json lockfileVersion: 3
package-lock.json root engines: node ^20.19.0 || ^22.13.0 || >=24.0.0; npm >=10
eslint-visitor-keys@5.0.1:
  node: ^20.19.0 || ^22.13.0 || >=24
~~~

Node v24.19.0 满足 lockfile 的 `^20.19.0 || ^22.13.0 || >=24` 分支。此前 v22.12.0 的 EBADENGINE 已通过官方 Node MSI 安全修复；没有使用 `--force`、`--ignore-engines` 或依赖降级。

## 3. 可复现命令

以下命令适用于当前 Windows PowerShell 环境：

~~~powershell
Set-Location E:\ouisani\neuron-java
mvn -version
mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
~~~

PowerShell 中必须引用包含逗号的 -Dtest 参数；未引用形式会在 shell 解析阶段失败，Maven 不会启动。CMD、Git Bash 等环境可使用：

~~~text
mvn -Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest test
~~~

lockfile 读取及依赖环境检查：

~~~powershell
Set-Location E:\ouisani\neuron-workflow-ui
npm ls --package-lock-only --depth=0 --json --loglevel=warn
npm ls --depth=0
npm ci --dry-run --offline --ignore-scripts --no-audit --no-fund
Get-Process -Name vite,rollup,node
~~~

P0-01 采集时的 `npm ls --package-lock-only` 退出码为 0；P0-FE-TEST-01 在 Node v24.19.0 下完成依赖安装，当前 `npm ls --depth=0` 退出码为 0，并运行了前端 check/lint/test/build。最终未发现本项目 Vite/Rollup 进程锁。

Git 空白检查：

~~~powershell
Set-Location E:\ouisani
git diff --check
~~~

本次运行无输出。

## 4. 本次核心测试证据

实际运行命令：

~~~text
mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
~~~

Maven 实时结果：

~~~text
ActionGateTest:             Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
MissionManagerTest:         Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
ToolPermissionChannelTest:  Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
Total:                      Tests run: 14, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at:                2026-08-21T15:33:07+08:00
~~~

本次运行生成的 Surefire 报告文件及时间戳：

~~~text
target/surefire-reports/TEST-com.ouisani.aios.core.action.ActionGateTest.xml
  2026-08-21 15:33:06
target/surefire-reports/TEST-com.ouisani.aios.core.mission.MissionManagerTest.xml
  2026-08-21 15:33:06
target/surefire-reports/TEST-com.ouisani.aios.core.permission.ToolPermissionChannelTest.xml
  2026-08-21 15:33:07
~~~

这些结果只引用本次命令的实时输出和本次生成时间戳；未读取旧报告作为本次结果。

## 5. 测试分类与边界

### 已运行的 Unit/Core Integration

本次指定的三组测试属于离线 core 基线：ActionGate、ToolPermissionChannel、MissionManager。测试没有调用真实 LLM、SSH、Slurm、容器或公共网络。

测试虽然全部通过，但 ToolPermissionChannelTest 当前包含“无 subscriber 允许”和“未知值归一为允许”的既有行为断言。这是当前安全风险的证据，不是 fail-closed 出口证据；应作为 P0-02 独立修复项保留。

### 未运行且不纳入本次绿色结果的套件

| 类别 | 代表位置/测试 | 外部依赖或风险 | 本次状态 |
|---|---|---|---|
| 真实 LLM | src/test/java/**/RealLlmEvaluationRunner.java、RealLlmSpawnEscalationRunner.java | API key、网络、非确定性模型调用 | 未运行 |
| SSH | SshExecutorIntegrationTest | 真实 SSH 主机、用户、密钥 | 未运行 |
| Slurm | SlurmExecutorIntegrationTest | 真实 Slurm 集群和调度命令 | 未运行 |
| 容器 | Docker sandbox 相关测试 | Docker/container runtime | 未运行 |
| 本地模型 | LocalOnnxEmbedderTest | 本地 ONNX 模型文件 | 未运行 |
| Benchmark/论文评估 | red-team、benchmark、paper evaluation runners | 可能访问网络、模型、容器或写入评估文件 | 未运行 |
| 前端 | neuron-workflow-ui/package.json；P0-FE-TEST-01 | Vitest/jsdom/Testing Library；2 个离线测试 | 2 项通过 |
| 全量 Maven | mvn test | 测试范围混合，外部依赖边界尚未完全分层 | 未运行 |

没有通过 Maven 默认排除全部失败测试，也没有添加会伪造绿色状态的 profile、tag、include 或 exclude。

## 6. 当前通过、失败与阻塞

### 当前通过

- Maven 3.9.9 能用 Java 21.0.9 完成项目编译和指定核心测试。
- 指定核心测试共 14 项全部通过。
- Node v24.19.0 和 npm 11.6.2 满足前端 lockfile engine；P0-FE-TEST-01 的 check/lint/test/build 均通过。
- npm 能解析 package-lock.json。
- 当前没有 Vite/Rollup/Node 进程锁。
- git diff --check 无输出。

### 当前失败

- 未发现 ENV-01 工具链失败项；全量 Maven 测试和真实外部依赖套件仍未运行，不因本门通过而冒充绿色。

### 当前阻塞或未验证

- 前端测试基础设施已由 P0-FE-TEST-01 建立，但仅包含离线 smoke/pure-function 测试。
- 全量 Maven 测试尚未分层或运行。
- 真实 LLM、SSH、Slurm、容器、Benchmark、论文评估均未运行。
- 固定密钥、URL token、ToolPermissionChannel fail-open 和 QueryEngine 全局 Registry fallback 仍属于后继工单风险。
- 当前工作树仍有用户既有修改、运行数据和新增源码，不能作为 clean baseline。

## 9. ENV-01 重新验证（2026-08-22 13:08，新 PowerShell 进程）

为避免桌面终端继承旧 PATH，本次在子 PowerShell 中按 User PATH + Machine PATH 重建 PATH 后执行，未修改用户环境变量：

~~~text
where.exe java
D:\JDKS\bin\java.exe
C:\Program Files\Common Files\Oracle\Java\javapath\java.exe

java -version
openjdk version "21.0.9" 2025-10-21 LTS

mvn -version
Apache Maven 3.9.9
Java version: 21.0.9, vendor: Microsoft, runtime: D:\JDKS

node --version
v24.19.0

npm --version
11.6.2
~~~

`package.json` 与 `package-lock.json` root engines 均为 `node: ^20.19.0 || ^22.13.0 || >=24.0.0`、`npm: >=10`；lockfile 中触发过 EBADENGINE 的 `@asamuzakjp/css-color` 要求 `^22.13.0 || >=24.0.0`，当前 Node 24.19.0 满足。npm 可读 lockfile，`Get-CimInstance Win32_Process` 未发现本项目 Vite/Rollup/Node 进程。未使用 `--force`、`--ignore-engines` 或依赖降级。

## 7. P0-03 后复核（2026-08-22）

- Node 已为 v24.19.0、npm 11.6.2；lockfile engine 满足，未使用 `--force`、
  `--ignore-engines` 或依赖降级。
- P0-03 前端 `check`、`lint`、Vitest（4 files/7 tests）和 `build` 均退出 0；
  后端以 `D:\JDKS` 的 Java 21 完成 compile，认证/架构测试 6 项全部通过。
- 前端 `AIOS-SUPER-SECRET-KEY|[?&]token=`、后端
  `queryParam("token")|extractFromQuery`、通配 CORS 均无命中；未启动真实 LLM、
  SSH、Slurm、容器、公网或发行流程。
- 直接 `java` 的 PATH 首项仍为 `C:\Users\lone\Java\jdk-17\bin`，所以直接 Jar、
  全栈启动和发行门仍为 BLOCKED；这不是用 Maven 的 Java 21 编译结果冒充直接运行通过。

## 8. P0-10 复核（2026-08-22）

- `.nvmrc` 固定 Node `24.19.0`，package engines 允许 `20.19+`、`22.13+` 或 `24+`，
  npm 要求 `>=10`；当前 Node `24.19.0`、npm `11.6.2`，lockfile 可读。
- 新增最小 CI：前端 check/lint/Vitest/build，后端 Java 21 编译并运行三项核心测试；
  CI YAML 解析通过，workflow 不上传构建产物或运行日志，也不包含 Secret 正文。
- 新增无第三方依赖的 loopback Fake backend 及浏览器测试环境示例；实际 health、短期
  Cookie session 和 Wiki 查询验证为 200/201/200。完整 Playwright E2E 留 Local Alpha。
- 本次 Vitest 为 5 个文件/9 个测试；全程未访问真实后端、LLM、模型或公网。
- P0-09 的严格依赖仍受直接 `java` PATH 首项 Java 17 阻塞；Maven 实际 JVM Java 21
  的核心测试通过不等于直接 Jar 门禁通过。

## 10. ENV-01 / 默认 Profile / 双 Run / P0-14 最新复核（2026-08-22 13:46:14）

旧章节中的 Java 17/P0-09 BLOCKED 文本是历史执行记录；本节是当前工具链和默认产品组合的最新证据：

~~~text
where.exe java
D:\JDKS\bin\java.exe
C:\Program Files\Common Files\Oracle\Java\javapath\java.exe

java -version
openjdk version "21.0.9" 2025-10-21 LTS

mvn -version
Apache Maven 3.9.9
Java version: 21.0.9, vendor: Microsoft, runtime: D:\JDKS

node --version
v24.19.0

npm --version
11.6.2
~~~

在 `E:\ouisani\neuron-java` 执行：

~~~text
mvn "-Dtest=GovernedFileBackendTest,GovernedVfsWriteBoundaryTest,GovernedToolExecutorTest,GovernedShellBoundaryTest,CleanLocalStartupTest,RunIsolationLedgerTest,DefaultProductProfileTest,DefaultProfileSideEffectArchitectureTest,SideEffectArchitectureTest,NeuronConfigTest,AgentAdapterContractTest,AssignmentLeaseTest,AgentAdapterArchitectureTest" test
P0-11-D default-profile side-effect bypass count: 0
Tests run: 51, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-08-22T13:46:14+08:00
~~~

这次启动测试使用 JUnit 临时数据根和 loopback session：SQLite baseline migration 自动到 v3，health 返回 200，local 默认的 MCP/Remote/Browser/App/Mission/Run/VFS/Snapshot 代表路由均未注册，服务器安全停止。`RunIsolationLedgerTest` 同时验证 run-A/run-B 的资源、审批、取消、事件、全局 eventId 和重启摘要不串线。`P0-14_GOVERNANCE_MATRIX.md` 列出了现有 Agent/A2A/Remote/MCP/Browser 接入；未运行真实外部 Provider 的项均为 `NOT PROVEN`，不进入默认绿色门禁。

## P1-03 最新后端证据（2026-08-22 16:31:08）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest" test
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-08-22T16:31:08+08:00
```

P1-03 还以 Fake SDK/Fake Tool 验证了真实 `BuiltinQueryAgentAdapter` 生产构造器：QueryEngine 使用 adapter 拥有的稳定 runId，ToolSet 在构造期冻结，`includeGlobalTools=false`，事件和取消映射为结构化 DTO。Fake 只替代 LLM/Tool/线程执行器；没有外部模型、SSH、Slurm、容器或公网调用，因此真实 Provider 仍为 `NOT_PROVEN`。

## P0-10 最新本机 CI 门禁（2026-08-22 16:39:56）

```text
cd E:\ouisani\neuron-workflow-ui
npm run ci:toolchain       # EXIT_CODE=0, Node 24.19.0, npm 11.6.2
npm run check              # EXIT_CODE=0
npm run lint               # EXIT_CODE=0
npm run test:run           # EXIT_CODE=0, 5 files / 9 tests passed
npm run build              # EXIT_CODE=0, 1833 modules transformed

cd E:\ouisani\neuron-java
mvn "-Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
# Tests run: 19, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at 2026-08-22T16:38:54+08:00

cd E:\ouisani
python -c "from pathlib import Path; import yaml; yaml.safe_load(Path('.github/workflows/ci.yml').read_text(encoding='utf-8')); print('CI YAML OK')"
# CI YAML OK
```

`node scripts/fake-backend.mjs --check` 返回 `host=127.0.0.1 port=18080 origin=http://localhost:5173`。本次没有运行真实 LLM、Provider、SSH、Slurm、容器或公网；构建生成的 `dist` 属于忽略目录，工作区扫描没有 tracked CI artifacts、固定 Secret、URL token 或项目 Node/Vite/Rollup 进程。

## P1-02 最新后端证据（2026-08-22 16:08:26）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest" test
Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-08-22T16:08:26+08:00
```

本次实现使用临时 SQLite 数据库真实验证 v1–v4 migration、幂等注册、协议版本冲突、乱序心跳、严格状态转换、QUARANTINED 后不可调度、外键约束和服务重启恢复。`RecordingPublisher` 只在测试中收集结构化事件；没有启动真实 Agent、Tool、网络或外部 Provider。

### P1-02 最新验收证据（2026-08-22 17:24:24）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,SqliteMigrationRunnerTest" test
# Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:24:20+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T17:24:24+08:00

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

P1-02 仍只持久化最新 Registry 状态；高频同状态心跳不生成领域事件，Telemetry 管道留后续工单。P0-08 v1–v3 基线未修改，P1-02 只追加独立 v4 `executor_registry`/`executor_capabilities` 表。

## P1-04 Local Alpha 编排边界（2026-08-22 17:16:32）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:15:39+08:00

mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
# Tests run: 45, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:16:00+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T17:16:32+08:00

git diff --check
# No output
```

该切片把 `ExecutorRegistry`、Organization/Profile/Role/Assignment/Lease、`MissionGateway`、`DomainEventPublisher` 和 `AgentAdapter` 连接到一个无全局单例、无后台线程的 `ExecutorRunCoordinator`。测试用临时 SQLite 注册库，并用确定性 adapter/mission double 替代模型和旧 JSON mission 写入；没有真实 LLM、网络、SSH、Slurm、容器或控制台启动证据。控制台/API、跨进程 Run/Assignment 持久账本和真实 Provider 仍是后续阶段 1 工作，不能由本次绿色离线测试推断为完成。

### P1-04 修复后复核（2026-08-22 17:20:49）

取消 idempotency key 的结果按 key 独立保存；修复后的目标测试 5 项、前置回归 38 项均为 0 failure/error/skipped，`mvn -DskipTests compile` 和 `git diff --check` 通过。该复核仍是离线 Local Alpha 证据，不包含控制台/API、跨进程 Run 账本或真实 Provider。

## P1-03 最新高风险复核（2026-08-22 17:34:19）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest,ExecutorRegistryTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
# Tests run: 70, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:34:00+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T17:34:19+08:00

git diff --check
# No output
```

本次修复为 run-scoped `AgentAdapter.events(runId, cursor)` 兼容默认方法和 Builtin 覆盖，
让 `ExecutorRunCoordinator` 不会把同一 adapter 的其他 Run 事件返回给调用方；同时将
QueryEngine 的结构化 `ERROR` 事件转换为终态 `FAILED`/`StructuredError`，防止错误后返回
正常文本而被误报为成功。架构扫描在 adapter/Coordinator 中没有发现 Registry、EventBus、
HTTP、进程执行或后台线程依赖；`QueryEngine.java:213` 的唯一命中是旧兼容构造器的显式
构造期全局工具快照，不是 adapter 执行阶段 fallback，Builtin 始终传入固定 ToolSet 和
`includeGlobalTools=false`。

本证据是 Fake SDK/Fake Tool/Fake QueryEngine 的离线 Local Alpha 回归；没有真实 LLM、
Provider、SSH、Slurm、容器、公网或控制台/API 启动证据。checkpoint/resume 仍明确不支持，
因此不能标记 `RECOVERABLE`；真实 Provider 与端到端治理证据为 `NOT_PROVEN`。

## P1-09/P1-GOV-01 最新后端证据（2026-08-22 19:12:35）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRouterTest,ExecutorRouterArchitectureTest" test
# Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T18:56:18+08:00

mvn "-Dtest=ApprovalServiceTest,ApprovalArchitectureTest" test
# Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:10:30+08:00

mvn "-Dtest=ControlPlaneCommonTest,ExecutorCapabilityDomainTest,OrganizationProfileDomainTest,ResourceLeaseDomainTest,ControlPlaneDomainArchitectureTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,LegacyEventBusAdapterTest,SqliteMigrationRunnerTest,AgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,AgentAdapterConformanceTestBase,ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,RunIsolationLedgerTest,OrganizationApplicationServiceTest,OrganizationApplicationArchitectureTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,HttpAgentAdapterConformanceTest,FileResourceConnectorArchitectureTest,ApprovalServiceTest,ApprovalArchitectureTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest" test
# Tests run: 152, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:12:35+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Java 21 target

git diff --check
# No output
```

P1-09 的 Router 已验证新控制面路由和 Lease/回调边界，但旧 WorkflowEngine canonical
manifest 尚未接线；P1-GOV-01 已建立 v8 持久 Approval/PolicyDecision 边界，但旧
`ToolPermissionChannel`/`PermissionApprovalRoutes` 尚未适配，以上两项均保持 `PARTIAL`/`NOT_PROVEN`。
所有测试替身仅用于离线故障注入；没有启动真实 LLM、远程 Agent、SSH、Slurm、容器、公网或 UI。

## P1-04 HTTP Adapter 最新验收（2026-08-22 19:19:45）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=HttpAgentAdapterTest" test
# Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:19:34+08:00

mvn "-Dtest=HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,HttpAgentAdapterConformanceTest" test
# Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:19:19+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T19:19:45+08:00

git diff --check
# No output
```

P1-04 的 stub 只监听 loopback 临时端口；没有公网请求。HTTP Adapter 的真实端点、真实
Provider、真实 Secret 和控制台接入仍为 `NOT_PROVEN`。治理等级上限 `MANAGED`，因为
Neuron 无法拦截外部 Agent 自己执行的副作用。

## P1-04 正式 HTTP Agent Adapter 与 P1-05 Conformance（2026-08-22 18:00:23）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest" test
# Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:53:48+08:00

mvn "-Dtest=AgentAdapterConformanceTestBase,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test
# Tests run: 12, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T17:59:50+08:00

mvn "-Dtest=HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,AgentAdapterConformanceTestBase,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest,ExecutorRegistryTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest" test
# Tests run: 89, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T18:00:23+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Java 21 compiler target
```

正式 P1-04 是 `HttpAgentAdapter`，前文同编号的 `ExecutorRunCoordinator` 保留为额外的 Local
Alpha 应用编排切片。HTTP Adapter 通过 loopback stub 验证 401、超时、断流、重复/乱序事件、
取消、伪造身份、过期 Lease、Artifact/Evidence 和敏感字段脱敏；它不把 SecretRef 正文放入
URL、日志、事件或错误，外部动作不可拦截所以最高只能 `MANAGED`。P1-05 使用同一个
`AgentAdapterConformanceTestBase` 分别报告 Builtin=`GOVERNED`、HTTP=`MANAGED`；没有真实
LLM、远程 Provider、公网或控制台/API 证据，均不据此宣称生产接入。

## P1-08 最新后端证据（2026-08-22 18:45:09）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest" test
# Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T18:44:32+08:00

mvn "-Dtest=ControlPlaneCommonTest,ExecutorCapabilityDomainTest,OrganizationProfileDomainTest,ResourceLeaseDomainTest,ControlPlaneDomainArchitectureTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,LegacyEventBusAdapterTest,SqliteMigrationRunnerTest,AgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,AgentAdapterConformanceTestBase,ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,RunIsolationLedgerTest,OrganizationApplicationServiceTest,OrganizationApplicationArchitectureTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,HttpAgentAdapterConformanceTest,FileResourceConnectorArchitectureTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest" test
# Tests run: 142, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T18:45:09+08:00
```

P1-08 的新应用边界不导入旧 MissionManager、VersionedPlanStore、WorkflowEngine 或 EventBus；
固定 Plan 以不可变版本落库，Run 使用独立 runId 和 organization/mission/idempotency 复合作用域，
事务同时写状态、timeline 和 outbox。legacy 读取只通过 `LegacyMissionAdapter`，未将旧 JSON
导入或删除，也未把旧 HTTP 路由宣称为新控制平面 API。

## P1-06/P1-07 最新后端证据（2026-08-22 18:29:55）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ControlPlaneCommonTest,ExecutorCapabilityDomainTest,OrganizationProfileDomainTest,ResourceLeaseDomainTest,ControlPlaneDomainArchitectureTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,LegacyEventBusAdapterTest,SqliteMigrationRunnerTest,AgentAdapterArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,AgentAdapterConformanceTestBase,ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRunCoordinatorTest,ExecutorRunCoordinatorArchitectureTest,RunIsolationLedgerTest,OrganizationApplicationServiceTest,OrganizationApplicationArchitectureTest,ResourceSpaceApplicationServiceTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,HttpAgentAdapterConformanceTest,FileResourceConnectorArchitectureTest,ActionGateTest,ToolPermissionChannelTest,MissionManagerTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,QueryEngineProfileTest,QueryEngineGovernedToolSetTest" test
# Tests run: 136, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T18:29:55+08:00
```

本次目录从空临时库应用 v1–v6；v6 为 ResourceSpace/Policy/Binding/Lease 的独立追加，未修改
P0-08 v1–v3。资源叶子只使用临时目录进行真实本地文件读写，策略默认 DENY，必须有匹配
Organization/Resource/Run/TTL PolicyLease；路径穿越、禁止范围、符号链接越界、过期和跨资源
Lease 均拒绝。未运行真实远程 Agent、MCP、SSH、Slurm、LLM、公网或控制台。

## P1-05 Adapter Conformance 最新证据（2026-08-22 19:24:46）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest" test
# Tests run: 12, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:24:29+08:00

mvn "-Dtest=AgentAdapterConformanceTestBase,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,AgentAdapterArchitectureTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterArchitectureTest" test
# Tests run: 16, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:24:46+08:00
```

同一 Conformance 基类对两个 Adapter 使用同一公共断言；结果分别为 Builtin=`GOVERNED`、
HTTP=`MANAGED`，能力 flags 均为 `EVENTS/CANCEL`，Checkpoint/Resume 均明确不支持。没有
访问真实模型、公网或远程 Provider。

## P1-06 持久数字组织模型最新证据（2026-08-22 19:28:11）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=OrganizationApplicationServiceTest,OrganizationApplicationArchitectureTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:27:30+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T19:28:11+08:00

git diff --check
# No output
```

该套件使用临时 SQLite，验证 Organization/Role/Profile/Assignment 的持久化、重启读取、
Capability 兼容、Executor 可分配状态、version 乐观锁、影响预览和事件发布；没有访问真实
Provider、HTTP、UI 或公网。

## P1-07 ResourceSpace 与最小 Policy Binding（2026-08-22）

最新可复现证据（Windows，`E:\ouisani\neuron-java`）：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=SqliteMigrationRunnerTest,ResourceLeaseDomainTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,FileResourceConnectorArchitectureTest,VfsManagerPathTranslationTest,GovernedVfsWriteBoundaryTest" test
# Tests run: 32, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:40:46+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T19:40:56+08:00

git diff --check
# No output
```

本切片的生产实现是可注入的 `ResourceSpaceApplicationService`、SQLite v6 顺序 migration、
`PolicySet`/`PolicyBinding`/短期 `PolicyLease` 和真实本地 `FileResourceConnector`。离线测试只使用
JUnit 临时目录和临时 SQLite，验证默认 DENY、只读/可写、TTL 过期、路径穿越、禁止范围、符号链接、
跨 ResourceSpace 隔离及既有 VFS 基础回归；没有访问真实远程资源、Secret、LLM、Provider 或公网。
Policy 图形编辑器、远程 Connector 和真实生产数据迁移不属于本工单，继续标记 `NOT_PROVEN`。

## P1-08 最新复核（2026-08-22 19:46:47）

本轮补充并验证同一 Organization/Mission/Idempotency-Key 不能选择第二个 PlanVersion；原 Run 保持唯一，
旧 JSON 仍只通过 `LegacyMissionAdapter` 读取。

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,SqliteMigrationRunnerTest,ResourceSpaceApplicationServiceTest,OrganizationApplicationServiceTest,ControlPlaneEventTest" test
# Tests run: 25, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T19:46:37+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T19:46:47+08:00

git diff --check
# No output
```

该命令未启动旧 WorkflowEngine、真实 Provider 或网络；旧 MissionRoutes/AppGateway 仍是显式 legacy 入口，
后续 API/Router 工单负责迁移，不能把本工单标为 HTTP/UI 全闭环。

## P1-09 最新复核（2026-08-22 20:21:32）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest" test
# Tests run: 85, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T20:21:32+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T20:23:37+08:00

git diff --check
# No output
```

P1-09 已将 AppGateway 的 `/api/workflow/deploy` 收口到 canonical parser、Capability Router 和
`WorkflowEnginePort`；旧 DAG 兼容桥只在 experimental profile 显式装配。MissionRoutes 的 HTTP 代码现在
只依赖注入的 `MissionRoutePort`，默认 legacy JSON 读写通过明确的弃用适配器保留兼容；这不是新 Mission
Repository 的全量迁移证据。真实 Provider、完整前端控制台注册/组队/运行/审批/验收和其他旧 Run 控制入口
仍需后续工单验证。

## P1-EVD-01 Artifact/Evidence 元数据最新证据（2026-08-22 21:18:14）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,LegacyArtifactEvidenceAdapterTest,ExecutorRegistryTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ApprovalArchitectureTest,ApprovalServiceTest,SqliteMigrationRunnerTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,MissionApplicationArchitectureTest" test
# Tests run: 54, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T21:18:01+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T21:18:14+08:00

git diff --check
# No output
```

v9 `artifact_evidence_metadata` 是独立顺序 migration，v1–v8 定义未改写。SQLite 只保存
稳定 ID、media/schema、locationRef、digest、size、时间、摘要、状态和 lineage refs；没有 BLOB、
完整日志、Java Serialization 或 Secret 正文。应用服务在写入前校验 Organization/Run scope、
Artifact/PolicyDecision/Approval 引用和 digest 验证结果；缺失正文、篡改 digest、未知引用统一为
`EVIDENCE_GAP`，不补造 ID。测试使用 JUnit 临时目录 SQLite 和临时文件 ResourceSpace，包含
`image/png` 非代码 fixture；未访问公网、LLM、真实远程 Provider 或用户数据。

旧 `ArtifactRoutes` 保持现有用户 CORS 改动和只读文件浏览行为，未增加平行 Artifact API；
`LegacyArtifactEvidenceAdapter` 仅把旧路径描述和 `UnifiedAuditLog` 中已有 ID 转成兼容读取，
缺少/非法旧 ID 时跳过，不伪造证据。生产 Connector、UI 查询/验收和 P1-GOV-01 的旧审批 UI
接线仍为 `NOT_PROVEN`，不能据此宣称 Stage 1 全闭环。

## P1-RUN-01 最新证据（2026-08-22 21:54:52）

```text
cd E:\ouisani\neuron-java
mvn -Dtest=RunApplicationServiceTest test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T21:54:12+08:00

mvn "-Dtest=RunApplicationServiceTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,ExecutorRunCoordinatorTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,LegacyArtifactEvidenceAdapterTest,AgentAdapterContractTest,AgentAdapterArchitectureTest,BuiltinQueryAgentAdapterTest,HttpAgentAdapterTest,ControlPlaneRouteArchitectureTest" test
# Tests run: 50, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T21:54:39+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T21:54:52+08:00

git diff --check
# No output
```

`RunApplicationService`、`ExecutorRouter` 和 `SqliteRunControlJournal` 是真实产品代码；Fake
Adapter/InMemory Journal 只出现在离线测试。SQLite 验证读取既有 RUN_STARTED 加控制事件、事件
sequence，以及同事务写入的 `EVIDENCE_GAP`。默认实验组合注入空 Adapter Resolver，任何未装配的
真实 Adapter 都会 fail-closed；这不是生产 Adapter 接入通过证据。带注入控制服务的 RunRoutes 将
`Idempotency-Key`、组织身份和 pause/cancel 命令交给 Application Service；无组合重载保留旧
WorkflowEngine 兼容路径，后续应删除或限制到显式 legacy profile。P1-GOV-01 审批 UI 接线、真实
Adapter 启动注册、Checkpoint/Resume 和完整浏览器控制台仍为 `NOT_PROVEN`。

## P1-10-A 契约层证据（2026-08-22 22:21:25）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ApiV1ContractTest,ApiV1ContractArchitectureTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T22:21:21+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T22:21:25+08:00

git diff --check
# No output
```

P1-10-A 只冻结 `/api/v1` 的 Java DTO、统一错误体、命令元数据、opaque cursor/page、事件字段、
首批资源和旧路径映射；未注册 HTTP handler，也未声称旧 `/api` 已迁移。测试未访问模型、公网或
用户数据库。P1-10-B/C/D 仍未实施，不能将 P1-10 Epic 标为 PASS。

最终旧路由映射修正后的复核：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ApiV1ContractTest,ApiV1ContractArchitectureTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T22:27:01+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T22:27:20+08:00
```

## P1-CTL-01 前端门禁证据（2026-08-22 22:58:23）

```text
cd E:\ouisani\neuron-workflow-ui
npm run check
# EXIT 0
npm run lint
# EXIT 0
npm run test:run
# Test Files 7 passed; Tests 13 passed; EXIT 0; Start at 22:57:31
npm run build
# EXIT 0; 1835 modules transformed
```

本轮默认 `/` 使用只读 Control Tower，旧 `/chat` 和 `/tools` 保留兼容工作台。Vite 本地路由 smoke
请求三个路径均返回 HTTP 200；浏览器控制运行时无法初始化，因此截图、真实刷新点击和深链点击为
`NOT_PROVEN`。由于 P1-10 尚未完成 HTTP handler，首页不会伪造控制面数据；缺失 API 显示
unavailable，预算未知与零分开。

## P1-GOV-01 / P1-10-B 最新后端证据（2026-08-22 23:35:13）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,ControlPlaneApiV1RoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest" test
# Tests run: 17, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T23:35:13+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-22T23:37:53+08:00

git diff --check
# No output
```

P1-GOV-01 的真实产品实现是 v8 持久 Approval/PolicyDecision、`LegacyApprovalAdapter` 和
`PermissionApprovalRoutes` 的安全接线。完整控制面绑定缺失时不猜测 organization/run/agent/action 等 ID，
旧等待直接 DENY；ALLOW_ONCE 在持久回填后只消费一次，`ALWAYS_TARGET`、未知决定、错误 digest、
异常和无消费者均不产生危险放行。旧 UI 要获得正向审批仍需发送完整结构化绑定，当前缺上下文的旧 payload
故意 fail-closed，不能视为旧 UI 正向闭环。

P1-10-B 的真实产品实现是 `ControlPlaneApiV1Routes`：已接入 `/api/v1/executors`、capabilities、
organizations、roles、agent-profiles、executor-assignments、resource-spaces 和 policies；路由只做
认证、组织作用域、稳定 DTO 映射和 Application Service 调用。`CleanLocalStartupTest` 在 loopback 临时
端口验证了未认证 401、认证读取、缺 `Idempotency-Key` 400、注册/组织/角色/Profile/ResourceSpace/Policy
写入、同 key 同 body 返回同一响应、同 key 不同 body 409、错误组织作用域 403；未访问公网、LLM、用户数据
或真实 Provider。进程内命令缓存不是跨重启幂等账本，P1-10-C/D 仍未完成，P1-10 Epic 不能 PASS。

启动健康端点已修复为使用 `ControlPlaneMigrations.all()`，所以干净 local 启动报告完整控制面 v9，
而不再错误报告旧 P0 基线 v3。P1-11 暂未实施；不新增前端行为。

依赖回归复核：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRegistryTest,ExecutorRegistryArchitectureTest,ExecutorRouterTest,ExecutorRouterArchitectureTest,CanonicalWorkflowApplicationServiceTest,LegacyWorkflowEngineGatewayTest,ControlPlaneWorkflowRequestParserTest,ControlPlaneRouteArchitectureTest,AgentAdapterContractTest,AssignmentLeaseTest,ExecutorRunCoordinatorTest,BuiltinQueryAgentAdapterTest,BuiltinQueryAgentAdapterArchitectureTest,HttpAgentAdapterTest,HttpAgentAdapterArchitectureTest,BuiltinQueryAgentAdapterConformanceTest,HttpAgentAdapterConformanceTest,MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ArtifactEvidenceApplicationServiceTest,ArtifactEvidenceArchitectureTest,ApprovalServiceTest,LegacyApprovalAdapterTest,ApprovalArchitectureTest,RunApplicationServiceTest,ControlPlaneEventTest,SqliteMigrationRunnerTest,ControlPlaneApiV1RoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,CleanLocalStartupTest" test
# Tests run: 117, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-22T23:39:46+08:00
```

这次回归覆盖 P1-02/P1-06/P1-08/P1-09、AgentAdapter Preview、P1-EVD-01、P1-GOV-01、P1-RUN-01 和
P1-10-A/B 的离线证据；Fake/loopback 只用于测试替身和故障注入，不替代真实 Provider。P1-10-C/D
（Mission/Run/Event/Approval/Artifact RouteModule、cursor 和旧 `/api` adapter）仍未实施，因此不能把
P1-10 Epic 或依赖它的 P1-11 标为 PASS。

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

## P1-CTL-01 后端数据与默认首页重新验收（2026-08-23 08:08:01）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ControlPlaneApiV1AdvancedRoutesArchitectureTest,CleanLocalStartupTest" test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T07:59:51+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-23T08:08:01+08:00

cd E:\ouisani\neuron-workflow-ui
npm run check
# EXIT 0
npm run lint
# EXIT 0
npm run test:run
# Test Files 7 passed; Tests 13 passed; EXIT 0; Start at 08:07:45
npm run build
# EXIT 0; 1835 modules transformed

git diff --check
# No output
```

真实 local 浏览器复核使用 Java 21：

```text
D:\JDKS\bin\java.exe -jar E:\ouisani\neuron-java\target\aios.jar --profile=local --port=8080 --data-root=C:\Users\lone\AppData\Local\Temp\neuron-controltower-39f3eb2d846542afb7adf50d66c63489
# startup diagnostics: profile=local, javaMajorVersion=21, bindAddress=127.0.0.1,
# temporary dataRoot/databasePath, experimentalModules=[], validation=PASS
# Browser: / -> ONLINE + real empty backend sections; refresh PASS;
# /tools?surface=capabilities and /chat deep links PASS; return to / PASS.
```

`/api/v1/runs` 与 `/api/v1/approvals` 现在提供只读集合 DTO，并支持 `X-Organization-Id` 过滤；临时空库返回空 `items`，首页显示“暂无后端记录”，不显示 unavailable。预算仍无控制面 API，首页显示未知而非零。证据截图：[P1-CTL-01-control-tower.png](../evidence/P1-CTL-01-control-tower.png)。真实 LLM、Provider、公网和非空真实 Executor 运行未执行，标记 `NOT_PROVEN`。

## P1-07 ResourceSpace 与最小 Policy Binding 重新验收（2026-08-23 08:25:14）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ResourceSpaceApplicationServiceTest,ResourceLeaseDomainTest,FileResourceConnectorArchitectureTest,SqliteMigrationRunnerTest,VfsManagerPathTranslationTest,GovernedVfsWriteBoundaryTest" test
# Tests run: 30, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T08:24:59+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-23T08:25:14+08:00

git diff --check
# No output
```

本轮实际收紧 `FileResourceConnector`：拒绝任意 `..` 段及目标/父目录符号链接，不仅拒绝越界链接；新增租约从 SQLite 读回后在 TTL 到期时拒绝，以及 v6 `resource_policy` 独立追加且不修改 v1-v3 基线的断言。既有 P1-07 生产切片仍是 `ResourceSpace`/`PolicySet`/`PolicyBinding`/`PolicyLease`、可注入 `ResourceSpaceApplicationService`、临时 SQLite migration 和 `ProjectWorkspaceManager` 物理根适配；远程 Connector、真实 Secret、策略编辑器和生产数据迁移继续 `NOT_PROVEN`。

## P1-08 MissionApplicationService 与不可变 PlanVersion 重新验收（2026-08-23 08:31:58）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=MissionApplicationServiceTest,MissionApplicationArchitectureTest,LegacyMissionAdapterTest,VersionedPlanStoreTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ControlPlaneRouteArchitectureTest,ControlPlaneRouteModuleArchitectureTest,CleanLocalStartupTest,SqliteMigrationRunnerTest,OrganizationApplicationServiceTest,ResourceSpaceApplicationServiceTest,ControlPlaneEventTest" test
# Tests run: 40, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T08:31:58+08:00

mvn -DskipTests compile
# BUILD SUCCESS, Finished at: 2026-08-23T08:32:37+08:00

git diff --check
# No output
```

loopback `CleanLocalStartupTest` 真实验证 v1 Mission 创建、固定 Plan PUBLISH/CONFIRM、Run 提交、重复 Idempotency-Key 返回同一 Run、重启后关系读取、Event/Outbox 持久化及跨组织作用域拒绝。新应用边界不导入 `MissionManager`、`VersionedPlanStore` 或 `WorkflowEngine`；旧 JSON 和旧 HTTP 仅通过显式兼容 adapter，真实 LLM、节点执行、外部 Provider 和完整控制台仍为 `NOT_PROVEN`。

## P1-11 Agent Network 与 Organization（2026-08-23 08:59:00）

```text
cd E:\ouisani\neuron-workflow-ui
npm run ci:frontend
# check EXIT 0; lint EXIT 0; Test Files 9 passed; Tests 19 passed; build EXIT 0; Vite 1851 modules

cd E:\ouisani\neuron-java
mvn -Dtest=CleanLocalStartupTest test
# Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T08:58:20+08:00

mvn -DskipTests compile
# BUILD SUCCESS

git diff --check
# No output

rg -n 'AIOS-SUPER-SECRET-KEY|[?&]token=' neuron-workflow-ui/src
# no matches; EXIT 1
```

真实 local 证据使用 Java 21、临时数据根/SQLite 和本地 Vite：浏览器完成 Executor 注册、测试心跳、Organization/Role/AgentProfile/Assignment 创建；随后禁用 Executor，刷新 `/organizations/org-alpha`，页面从 API 恢复关系并显示 2 条 Assignment 不再可用于新 Run 的影响预览；停止本地后端刷新同一深链显示离线错误态，随后恢复后数据仍可读。截图：[P1-11-agent-network.png](../evidence/P1-11-agent-network.png)、[P1-11-organization-disabled-impact.png](../evidence/P1-11-organization-disabled-impact.png)、[P1-11-organization-error.png](../evidence/P1-11-organization-error.png)。

页面实现是实际产品 API/路由与后端控制面，不是静态样例；Vitest fetch 替身仅用于离线组件测试。默认 `/`、旧 `/chat`、`/tools` 保持兼容，服务器实体未复制进 Zustand。外部 Provider、真实 LLM、生产鉴权和无限期 Assignment 读回仍为 `NOT_PROVEN`；后者受既有 nullable `valid_until` Repository 兼容缺陷影响，前端命令显式设置一年期 TTL。

## P1-12 Epic 拆分基线（2026-08-23 09:52:00）

本轮按 Epic 要求只生成三个不重叠的原子工单，没有实施产品功能，也没有运行会改变状态的前端/后端验收套件：

- `P1-12-A_MISSION_WIZARD_READY.md`：Mission 向导、能力缺口预检、PlanVersion 确认；独占控制面前端路由表。
- `P1-12-B_RUN_CONTROL_READY.md`：Run 详情、启动/暂停/取消、Lease/Timeline；独占 v1 Run Control transport。
- `P1-12-C_APPROVAL_EVIDENCE_READY.md`：Approval allow-once/deny、digest 失效、Artifact/Evidence renderer；独占 Approval/Evidence DTO 与 Advanced route。

```text
git diff --check
# No output

rg -n 'taskId|状态|独占文件|禁止范围|验收命令' docs/implementation -g 'P1-12-*_READY.md'
# 三份 READY 文件均命中上述字段
```

P1-12-A 完成并 PASS 后才能进入 B；B 完成并 PASS 后才能进入 C。三份工单都禁止修改 ChatSurface、Zustand 服务器事实、WorkflowEngine、QueryEngine、Tool 执行路径和真实 Provider 接入。

## P1-12-A Mission Wizard 真实基线（2026-08-23 12:32:18 +08:00）

```text
cd E:\ouisani\neuron-workflow-ui
npm run check
# EXIT 0
npm run lint
# EXIT 0
npm run test:run -- --pool=threads --maxWorkers=1 src/test/missionControl.test.ts src/test/MissionWizard.test.tsx
# Test Files 2 passed; Tests 7 passed; EXIT 0
npm run test:run -- --pool=threads --maxWorkers=1
# Test Files 11 passed; Tests 26 passed; EXIT 0
npm run build
# EXIT 0; 1853 modules transformed
git diff --check
# No output
```

真实 local 验证使用现有 Java 21 后端进程的短期 local session、临时 SQLite 和
`C:\Users\lone\AppData\Local\Temp\neuron-p1-12-a-resource`；未访问公网、LLM、真实 Provider 或用户数据。
通过 v1 API 建立临时只读 `resource-mission-local`、默认拒绝 `policy-mission-default-deny`，并为预检建立
AVAILABLE 的临时 `executor-mission-builtin`、Role/Profile/Assignment。浏览器从 `/missions/new` 完成六步，
实际创建并确认 `mission-p1-12-a` 的 `PlanVersion=1`；后端查询返回 `status=CONFIRMED`，刷新
`/missions/mission-p1-12-a` 后页面仍显示只读 PlanVersion 1。证据截图：
[P1-12-A Mission Wizard](../evidence/P1-12-A-mission-wizard.png)。

本基线不把单测 mock 当作产品联调通过：mock 仅覆盖组件行为与幂等命令调用，浏览器证据走真实 local API。
本工单不启动 Run，不实现 Pause/Cancel/Approval/Evidence；P1-12-B/C 仍是后续原子工单，P1-13 不能因 A 单独完成而开始。

## P1-12-B/C 与 Epic 收口（2026-08-23 20:23:57 +08:00）

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest,ApprovalEvidenceArchitectureTest,ApprovalEvidenceRouteTest,CleanLocalStartupTest" test
# Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T20:08:24+08:00

mvn "-DskipTests" compile
# BUILD SUCCESS, Finished at: 2026-08-23T20:08:08+08:00

mvn "-DskipTests" package
# BUILD SUCCESS, Finished at: 2026-08-23T20:22:14+08:00

mvn "-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest" test
# Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS, Finished at: 2026-08-23T20:25:16+08:00

cd E:\ouisani\neuron-workflow-ui
npm run check
# EXIT 0
npm run lint
# EXIT 0
npm run test:run -- --pool=threads --maxWorkers=1
# Test Files 15 passed; Tests 37 passed; EXIT 0
npm run build
# EXIT 0; Vite 1858 modules transformed

git diff --check
# No output
```

本轮真实 local 证据沿用 `C:\Users\lone\AppData\Local\Temp\neuron-p1-11-20260823-084724\data`，未删除或移动其中的用户数据；重启的是明确属于本项目的 8080 Java 21 jar 进程，重启前后使用同一临时数据根。浏览器通过短期 local session 在不打开 ChatSurface 的情况下启动既有已确认 Mission `mission-p1-12-a`，进入 `/runs/run-c9cfdcfe-5195-44f6-afe2-06ad6d46558b`，显示服务器 Run、Timeline、未知预算和空节点事实，点击暂停后显示 `PAUSED`；审批页显示“默认拒绝；未知决定不会放行”，Evidence 页显示 `EVIDENCE_GAP`，没有正文。证据截图：

- [P1-12-B Run Control](../evidence/P1-12-B-run-control.png)
- [P1-12-C Approval empty](../evidence/P1-12-C-approval-empty.png)
- [P1-12-C Evidence Gap](../evidence/P1-12-C-evidence-gap.png)

本轮曾发现并修复 Run Control DTO 使用 Gson 反射序列化 `java.time.Instant` 导致 Java 21 500 的真实问题；现在使用显式字符串 adapter。Approval/Evidence HTTP 测试覆盖待审批创建、`ALLOW_ONCE`/`DENY`、未知/空/`ALLOW_ALWAYS` 决定、TTL、Evidence/Artifact 查询和架构边界。浏览器没有人为伪造待审批或 Artifact：当前真实 Run 没有已分配节点/Action，页面明确展示空态；非代码 Artifact、真实 Executor 协作、Checkpoint/Resume、自动替换和公网/Provider 仍 `NOT_PROVEN`。UI fetch mock 仅用于单测，不替代上述本地 Java API。

因此 P1-12 以 `PASS (LOCAL_ALPHA)` 收口，不能作为 P1-13 异构 E2E 或生产验收证据；P1-13 仍需 Fake LLM、Builtin + HTTP 本地 stub、临时 ResourceSpace/SQLite、允许一次副作用和重启后摘要恢复矩阵。

## P1-13 Local Alpha 异构 E2E（2026-08-23 22:09:10 +08:00）

```text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=LocalAlphaHeterogeneousE2ETest,ExecutorRegistryTest,ExecutorRouterTest,RunApplicationServiceTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest,SqliteMemoryProviderTest,BuiltinQueryAgentAdapterTest,HttpAgentAdapterTest,AgentAdapterContractTest,AssignmentLeaseTest,CleanLocalStartupTest" test
# Tests run: 53, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; Finished at: 2026-08-23T22:09:10+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Finished at: 2026-08-23T22:05:22+08:00

git diff --check
# No output
```

本次 P1-13 离线测试使用 `LocalAlphaHeterogeneousE2ETest`：临时 SQLite、临时 ResourceSpace、Fake QueryEngine/Fake Tool、`127.0.0.1` HTTP reference stub 和测试审批订阅者；没有公网、真实 LLM、真实 Provider 或用户数据。真实产品实现包括 ExecutorRegistry、ExecutorRouter、BuiltinQueryAgentAdapter、HttpAgentAdapter、GovernedToolExecutor、ActionGate、ApprovalService、ArtifactEvidenceApplicationService 和 SqliteMemoryProvider。Builtin read 路径标为 `GOVERNED`，HTTP reference 标为 `MANAGED`；默认只读 Policy、无订阅者 DENY、副作用 0、ALLOW_ONCE 真实叶子调用 1、重复 action 幂等、quarantine 后人工选择兼容 HTTP 备用和旧 callback 拒绝均有断言。新增独立 v10 `control_plane_run_status` read-model，不修改 v7 Run 表；控制事件与显式启动边界保存/归一化 `PAUSED/INTERRUPTED`，注册恢复时不自动继续。

本轮新增证据矩阵：[`P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md`](P1-13_LOCAL_ALPHA_EVIDENCE_MATRIX.md)。本轮状态为 `PARTIAL`：后端异构闭环与 restart boundary 的 canonical 状态归一化已通过；尚未把该 JUnit 临时 fixture 接入浏览器做非空页面刷新/事件重连，也没有执行真实 Java jar 重启操作，因此不能把 P1-12 的空态截图扩大解释为 P1-13 UI 通过。Checkpoint/Resume、进程重启继续执行和自动替换保持在阶段 3 之外。

原子验证卡 `P1-13-BROWSER-PERSISTED-FIXTURE` 已在下方完成：只使用现有 `/api/v1` 与短期 local session 补真实控制台非空 fixture 刷新/事件重连和明确的 jar 重启证据，不引入新产品功能。

## P1-13-BROWSER-PERSISTED-FIXTURE（2026-08-23 22:33:00 +08:00）

状态：`PASS`（原子浏览器持久 fixture 验证；P1-13 总体仍 `PARTIAL`）。

使用 `D:\\JDKS\\bin\\java.exe` 的 Java 21 jar `E:\\ouisani\\neuron-java\\target\\aios.jar`，`local` profile，监听 `127.0.0.1:8080`，Vite `localhost:5173`，短期 local cookie session，以及临时根 `C:\\Users\\lone\\AppData\\Local\\Temp\\p1-13-browser-persisted-20260823-222009\\data`。通过现有 `/api/v1` 写入两个 Executor（`GOVERNED`/`MANAGED`）、Organization、Profile/Assignment、ResourceSpace、默认拒绝 Policy、固定 Mission/Plan 和 Run；没有源码目录数据库、用户数据、固定 Token 或公网请求。

证据命令与结果：

```text
cd E:\\ouisani\\neuron-java
mvn -DskipTests package
# BUILD SUCCESS; Finished at: 2026-08-23T22:29:43+08:00
```

浏览器 `http://localhost:5173/` 首次和 `tab.reload()` 后均显示真实非空 Executor/Run；停止本轮 Java PID `35212` 后页面显示 `实时断线` 与 `Kernel Offline`；使用同一 jar、同一数据根启动 PID `4016` 后 Realtime 显示 `实时连接`，刷新从 API 读回同一 Executor、Organization、Plan v1、Run 和 Timeline。重启边界将未完成的 `SUBMITTED` Run 读为 `INTERRUPTED`，没有自动继续或创建第二个 Run。Mission、Run 和 Evidence 深链也已分别验证；Evidence 在无正文时显示 `EVIDENCE_GAP`。

截图证据：`docs/evidence/P1-13-browser-persisted-control-tower.png`、`P1-13-browser-persisted-control-tower-refresh.png`、`P1-13-browser-persisted-after-restart.png`、`P1-13-browser-persisted-reconnected.png`。本工单没有伪造非空 Approval 或 Artifact；local 默认 composition 没有 `agent_instances`，审批空态是后端真实结果。Fake LLM、loopback stub、审批决定、副作用计数和非代码 Artifact 的离线证明仍只来自 `LocalAlphaHeterogeneousE2ETest`；真实 Provider、完整非代码 Artifact UI、Checkpoint/Resume 和自动替换继续 `NOT_PROVEN`。
## P1-13 浏览器持久 fixture 修复复验（2026-08-24 00:55:00 +08:00）

历史空态结论已由本次真实复验替代：使用 Java 21 `target\\aios.jar`、`local` profile、`127.0.0.1:8080` 和 `%TEMP%\\p1-13-browser-persisted-20260823-222009\\data`，通过 `/api/v1` 创建显式 Run Node Route。控制面真实返回 `agentProfileId=profile-browser-reader`、`executorId=executor-browser-builtin`、`agentInstanceId=instance-browser-facts-3`、Assignment/Policy Lease 和 action digest；浏览器 `/approvals` 显示 `decision-browser-facts-4` 的 WAITING 审批，Run Evidence 显示 `artifact-browser-facts-4` 的 `EVIDENCE_GAP/VERIFIER_NOT_CONFIGURED` 元数据，不伪造正文。

```text
cd E:\\ouisani\\neuron-java
mvn "-Dtest=ControlPlaneNodeRouteTest,ExecutorRouterTest,RunApplicationServiceTest" test
# 11 passed; BUILD SUCCESS; 2026-08-24T00:50:29+08:00
mvn -DskipTests package
# BUILD SUCCESS; 2026-08-24T00:51:18+08:00

cd E:\\ouisani\\neuron-workflow-ui
npm run ci:frontend
# check/lint/build EXIT 0; Vitest 15 files / 37 tests passed
```

同一数据根的 Jar 重启后 `/api/health` 返回 `javaMajorVersion=21`、`databaseSchemaVersion=10`；原非终态 Run 变为 `INTERRUPTED`，Approval 与 Artifact 仍可查询，没有自动继续或复用旧 Lease/Approval。默认 composition 不自动装配或执行 Adapter，真实 Provider、Checkpoint/Resume、自动替换仍 `NOT_PROVEN`。

## 2026-08-24 P2-01 版本化 Organization 快照切片

本轮新增独立 v11 `organization_versions` migration，并将新建 Run 绑定
`organization_version_id`。Java 21 编译与目标后端测试真实通过：

```text
mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-24T08:58:12+08:00

mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ApprovalArchitectureTest,ArtifactEvidenceApplicationServiceTest,ExecutorRegistryTest" test
# Tests run: 25, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:01:55+08:00

git diff --check
# No output
```

PUBLISHED OrganizationVersion 不原地编辑；草稿更新使用乐观锁，发布后上一版本只转为
RETIRED，历史快照可读。首次使用时从现有 P1 Organization/Role/Profile/Assignment 行创建
`legacy-p1-migration` 首个版本，并通过 migration marker 记录；未移动或删除旧用户数据。
阶段 1安全证据链缺口和独立真实 HTTP/Python Executor 仍未解决，因此本切片状态为
`PARTIAL`，不能据此宣称阶段 1或阶段 2出口通过。

## 2026-08-24 P2-01 正式验收复验

```text
cd E:\ouisani\neuron-java
$env:PATH = 'D:\JDKS\bin;' + $env:PATH
mvn -DskipTests compile
# BUILD SUCCESS; Java 21 compiler target; 2026-08-24T09:10:37+08:00

mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest" test
# Tests run: 4, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:13:04+08:00

mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ExecutorRegistryTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest" test
# Tests run: 28, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:13:30+08:00
```

P2-01 现在在 v11 安装后的 repository 构造阶段导入旧 P1 Organization 快照；版本差异只输出稳定 ID；active Profile 必须有 priority=0 主 Assignment。上述证据是临时 SQLite/确定性 Executor 的离线证据，不是阶段 1退出证明；受管 Evidence 链与独立真实 HTTP/Python Executor 仍为 NOT_PROVEN。

旧 `OrganizationApplicationService` 在已有 PUBLISHED 快照后只保留读取与初始化兼容边界；其旧成员/组织写入口返回 `ORGANIZATION_VERSION_IMMUTABLE`，防止产生第二套 Organization 生命周期。新建且尚未发布首个版本的组织仍允许旧初始化，随后由版本服务接管。

最后一次独立编译：`mvn -DskipTests compile`，Java 21，BUILD SUCCESS，2026-08-24T09:18:10+08:00；`git diff --check` 无输出。

## 2026-08-24 P2-02 Delegation Lease 基线

```text
cd E:\ouisani\neuron-java
$env:PATH = 'D:\JDKS\bin;' + $env:PATH
mvn "-Dtest=DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test
# Tests run: 15, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:41:55+08:00

mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-24T09:41:59+08:00

mvn "-Dtest=OrganizationVersionApplicationServiceTest,OrganizationVersionArchitectureTest,OrganizationApplicationServiceTest,MissionApplicationServiceTest,ExecutorRegistryTest,ApprovalServiceTest,ApprovalArchitectureTest,ArtifactEvidenceApplicationServiceTest,DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test
# Tests run: 45, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T09:39:38+08:00
```

v12 `delegation_leases` 是 P2-02 独立 append-only migration；测试数据库均在 JUnit 临时目录，未在源码树创建运行数据库。默认旧调用方仍通过兼容 facade，不因本轮测试替身而宣称 QueryEngine、HTTP Provider 或全局 Approval 已全量接入 DelegationLease。P2-01 依赖仍为 PARTIAL，阶段 2继续不能宣称出口通过。

## 2026-08-24 P2-03 结构化消息基线

最新后端编译和 P2-03 回归结果：

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=SqliteMigrationRunnerTest,EventBusUpstreamMetaTest,AgentMessageContractTest,AgentMessageArchitectureTest,AgentMessageServiceTest,DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test
# 35 tests, 0 failures/errors/skipped; BUILD SUCCESS; 2026-08-24T10:05:16+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Maven compiler target/JVM Java 21; 2026-08-24T10:03:07+08:00
```

v13 `agent_messages` migration、结构化 Envelope v1、五类 typed payload、scope/sequence/idempotency、DelegationLease 与 Artifact/Memory reference authorizer、delivery/audit 以及旧 EventBus adapter 均有真实代码和临时 SQLite 测试。消息写入、timeline 和 outbox 是同一事务；敏感文本在 payload DTO 进入 JSON 前脱敏。旧 AgentMailbox/MailMessage 路径仍是未迁移的兼容面，不纳入本次绿色结论；P2-01/P2-02 依赖、真实 Memory Provider 和全量旧调用方迁移仍 `NOT_PROVEN/PARTIAL`。
