# P3-03 心跳、租约失效与 Incident Center

状态：`PARTIAL`（本切片的实现与离线回归通过；P3-01/P3-02 上游 Epic 仍未整体收口，真实外部 Executor/Provider 不在本工单范围）
日期：2026-08-27

## 已实现边界

- `HeartbeatWindow` 使用单调纳秒窗口，默认 `30s` 进入 `SUSPECT`、`90s` 进入
  `OFFLINE`，边界采用 `>=`。窗口通过 `NeuronConfig` 的
  `heartbeat-suspect-after-seconds` / `heartbeat-offline-after-seconds` 读取，仍遵守
  命令行 > 环境变量 > 配置文件 > 安全默认值；启动校验要求两个窗口为正且 OFFLINE
  大于 SUSPECT。
- `ExecutorHealthService` 将健康事实保存为追加式 v35 `executor_health_facts`。同一
  `clockDomainId` 只比较单调时间；进程重启后使用已保存墙钟时间做一次审计判断，并把
  单调时间域、墙钟时间、原因码和 CAS version 一并保存。恢复心跳只恢复健康投影，不解决
  Incident，也不重用旧 Lease。
- 健康事实仍与旧 `ExecutorRegistry` 保持兼容投影：`HEALTHY → AVAILABLE`、
  `SUSPECT → DEGRADED`、`OFFLINE → OFFLINE`。`OFFLINE` 不满足 `isAssignable`。
  `SyscallServer` 启动成功后按已加载窗口启动单线程 daemon monitor，周期性调用
  `evaluateMissing()`；monitor 不启动 Adapter、不重放副作用、不自动恢复 Run。
- `RuntimeAgentLeaseRepository#markExecutorUnavailable` 在同一 SQLite 事务内使受影响的
  `ISSUED/ACTIVE` Lease 进入 `IN_DOUBT`，AgentInstance 进入 `INTERRUPTED`，Run 进入
  `PAUSED`，Node 进入 `INTERRUPTED`，并写 `WAITING_RECOVERY` Timeline/outbox 与
  `EVIDENCE_GAP` 观察。旧 callback 因 Lease/Agent 状态失效而拒绝；恢复需要新的人工/显式
  路由决定。
- `Incident` 与 v36/v38 `incidents` 表是唯一持久事实源，包含类型、严重度、状态、作用域、
  首次/最近时间、证据引用、建议动作、确认人/时间、解决时间、occurrenceCount 和 version。
  `organizationId + incidentKey` 合并同组织重复告警；严重度取更严重者，证据引用做有界并集；
  跨组织读取、确认和解决按作用域拒绝。状态为 `OPEN → ACKNOWLEDGED → RESOLVED`，重复确认/解决
  为幂等；纯重复观测只累计 occurrence，不重复写生命周期事件。
- `/api/v1/incidents`、详情、acknowledge、resolve 只做认证、作用域、DTO 和
  Application Service 调用。`IncidentCenter` 从统一 API 读取、筛选并展示真实的
  Organization/Run/Node/Executor、当前动作、时间、证据引用和可用操作；没有后端记录时
  显示空状态，不生成演示 Incident。

## 本轮修改文件

- `neuron-java/src/main/java/com/ouisani/aios/core/config/NeuronConfig.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/config/StartupValidator.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/SyscallServer.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorHealthService.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorHealthRepository.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/IncidentRepository.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepository.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/health/*`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/incident/*`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ExecutorHealthMigrations.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/IncidentMigrations.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`
- `neuron-java/src/main/java/module-info.java`
- `neuron-java/examples/config.template.properties`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`
- `neuron-workflow-ui/src/components/IncidentCenter.tsx`
- `neuron-workflow-ui/src/lib/incidents.ts`
- `neuron-workflow-ui/src/lib/controlCenterRoutes.ts`
- `neuron-workflow-ui/src/components/ControlCenterRoutes.tsx`
- `neuron-workflow-ui/src/components/ControlTower.tsx`
- `neuron-workflow-ui/src/test/IncidentCenter.test.tsx`
- `neuron-java/src/test/java/com/ouisani/aios/core/config/NeuronConfigTest.java`
- `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/ExecutorHealthServiceTest.java`
- `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/IncidentRepositoryTest.java`

## 可复制验证

执行目录：`E:\ouisani\neuron-java`。测试使用临时 SQLite、临时目录和 Fake/Recording
Publisher；不访问公网、真实 LLM、真实 Provider 或真实 Executor 进程。

```powershell
mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-27T18:33:28+08:00

mvn '-Dtest=ExecutorHealthServiceTest,IncidentRepositoryTest' test
# Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T18:29:10+08:00

mvn '-Dtest=ExecutorHealthServiceTest,IncidentRepositoryTest,RuntimeAgentLeaseRepositoryTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest' test
# Tests run: 22, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T18:35:04+08:00

mvn '-Dtest=NeuronConfigTest,ExecutorHealthServiceTest,IncidentRepositoryTest,RuntimeAgentLeaseRepositoryTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ControlPlaneRouteModuleArchitectureTest' test
# Tests run: 31, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T18:34:44+08:00

git diff --check
# no output
```

前端执行目录：`E:\ouisani\neuron-workflow-ui`。

```powershell
npm run check
# exit 0
npm run lint
# exit 0
npm run test:run
# Test Files 18 passed (18); Tests 42 passed (42); exit 0; 2026-08-27 18:38:15
npm run build
# exit 0; vite 6.4.3; 1862 modules transformed; 2026-08-27 18:38
```

## 未证明项与影响

- 本工单只证明本地 JVM/SQLite 的确定性健康与 Incident 边界；真实远程 Executor、跨机器
  时钟校准、Provider 成本、自动恢复、Checkpoint/Resume 和多进程运行时协调仍为
  `NOT_PROVEN`。
- 旧 Registry、健康事实、Incident、Runtime Lease 的写入目前由同一 Application Service
  顺序调用、各自使用 SQLite 事务；受影响 Run/Node 与 Timeline/outbox 的 Runtime 写入在
  同一事务内，但健康投影与 Incident 行不是同一跨仓库事务。磁盘/连接中断后的跨服务补偿仍
  是后续可靠 outbox/事务边界工单，不能宣称原子全局提交。
- Incident Center 已接入路由和组件测试，但没有在本轮启动真实浏览器并截图；浏览器刷新、
  真实事件流和多租户身份授权证据仍按 Local Alpha/Control Center E2E 记录。
