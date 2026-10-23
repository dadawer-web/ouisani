# P3-01-B AgentInstance / ExecutionLease durable facts

状态：`PASS`（P3-01-B 原子切片；P3-01 Epic 仍为 `PARTIAL`）  
日期：2026-08-27

## 边界

本切片只收口 Run 内 `AgentInstance` 与 `ExecutionLease` 的持久事实、状态转换、
过期/撤销和启动观察。`Incident`、自动恢复、自动替换、Checkpoint/Resume 重放和
跨进程执行不在本切片内。

## 实现

- 新增追加式 v33 `runtime_agent_execution_facts` migration，创建
  `runtime_agent_instance_state_facts` 与 `runtime_execution_lease_facts`；v1-v32
  migration 未修改。
- `AgentInstanceLifecycleState` 与 `ExecutionLeaseLifecycleState` 明确定义可达状态、
  终态、有效期和非法转换。同步适配器可以用一个明确的结果事件从 `CREATED/ISSUED`
  直接收口，不会由仓库虚构 `started` 事件。
- `RuntimeAgentLeaseRepository` 按 `organizationId + runId + nodeId` 读取，写入使用
  `version`/`last_event_sequence` CAS。路由、启动、结果、取消/替换事件在
  `SqliteRunControlJournal` 同一连接事务中同时写 Timeline、outbox、Evidence 和事实。
- 路由插入前校验 Run、Mission、ResourceSpace、PolicySet、Profile、Role、Assignment、
  Executor 和 ALLOW `PolicyLease` 的归属及有效期；每个 Run/Node 同时最多一个
  `ISSUED/ACTIVE` lease。替换会撤销旧 lease、将旧 instance 标记 `ORPHANED`，并要求
  新的 instance/lease 身份。
- 启动观察只会导入旧 `agent_instances` 的兼容行、过期 lease 并标记无活动 lease 的
  instance 为 `ORPHANED`，写入 `EVIDENCE_GAP` 观察；不会启动 Adapter、复用旧 lease
  或自动继续执行。重复观察使用确定性 event/evidence ID，不重复写事实。
- 回调边界校验组织、Run、Node、AgentInstance、ExecutionLease、PolicyLease 和有效期；
  过期、撤销、替换、终态和身份不完整的回调均拒绝。旧 `agent_instances` 表仍是
  兼容投影来源，完整 legacy 写入迁移留给后续 P3 集成切片。

## 本轮修改文件

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/AgentInstanceLifecycleState.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/ExecutionLeaseLifecycleState.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/AgentInstanceStateFact.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/runtime/ExecutionLease.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RuntimeAgentLeaseMigrations.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepository.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunControlJournal.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/SqliteRunControlJournal.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunApplicationService.java`
- `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepositoryTest.java`

## 可复现证据

执行目录：`E:\ouisani\neuron-java`。命令只使用 Java 21、临时 SQLite 和 JUnit fixture，
不访问真实 LLM、Provider、外部 Executor 或公网。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=RuntimeAgentLeaseRepositoryTest' test
# Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T14:35:21+08:00

mvn '-Dtest=RuntimeAgentLeaseRepositoryTest,RuntimeStateRepositoryTest,RunApplicationServiceTest,MissionApplicationServiceTest,RunRestartRecoveryBoundaryTest,SqliteMigrationRunnerTest,RunResumeLeaseConsumptionServiceTest,RunResumeLeaseServiceTest,RunResumeAuthorizationServiceTest' test
# Tests run: 59, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T14:36:12+08:00

mvn '-Dtest=LocalAlphaHeterogeneousE2ETest,P2_08ThreeAgentHeterogeneousE2ETest,ControlPlaneOutboxDispatcherTest' test
# Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T14:37:44+08:00
```

覆盖项包括：空库 v33 升级与 legacy identity gap、路由/启动/结果持久化、事务回滚、
跨组织 PolicyLease 拒绝、乱序/终态保护、重启时 lease 过期与孤儿观察、旧回调拒绝、
替换时旧 lease/instance 失效，以及既有 Run/Resume/Local Alpha 回归。

## 未解决范围

P3-01-C 的 Incident 事实、P3-01-D 的并发/跨进程集成、自动恢复/自动替换、真实 Provider
成本和全量 legacy Mission/Policy/Approval/AgentMailbox/A2A/副作用入口仍为
`NOT_PROVEN`；本切片不能单独宣称阶段 3 或 P3-01 Epic 通过。

下一张可执行原子工单：`P3-01-C-INCIDENT-FACTS-01`，只处理 Incident 持久事实与状态机，
不得把自动恢复策略混入本工单。
