# P3-01-C Incident Facts

状态：`PASS`（P3-01-C 原子切片；P3-01 Epic 仍为 `PARTIAL`）
日期：2026-08-27

## 实现边界

- `Incident` 是不可变 durable fact，包含明确的 `OPEN → ACKNOWLEDGED → RESOLVED`
  operator 状态机、`version` 和有限 CAS；已解决 Incident 不能被确认或重复解决，只有同一
  dedup key 的新观测可以显式 reopen 为新的 OPEN occurrence。
- `IncidentImpact` 现在保存结构化 `organizationId/runId/nodeId/agentInstanceId/leaseId`
  引用。领域校验拒绝没有 Run 的 Node/AgentInstance/Lease 关联；不会再把 Lease ID
  塞进自然语言 `currentAction` 作为唯一事实。
- v38 `incident_runtime_scope` 是追加 migration，未修改已发布 v36 `incident_facts` 或
  v37 continuation migration。它重建 Incident 表以移除 v36 的全局 `incident_key` 唯一约束，
  改为 `(organization_id, incident_key)` 作用域唯一；保留旧数据并补 `occurrence_count`、
  AgentInstance/Lease 列和关联约束。
- `IncidentRepository` 提供强制组织作用域的 `findScoped`、`findAllScoped`、Run/Node/Lease
  关联查询，以及显式 `findGlobal/findAllGlobal` 系统查询。旧 `find/findAll` 保留为已标记
  的兼容 facade，避免把全局读取误当成默认业务查询。
- 新建、实质聚合更新、确认和解决会在同一 SQLite 事务写 Incident、Timeline 和
  `transactional_outbox(PENDING)`；提交后才由 dispatcher/兼容 publisher 发送。纯重复观测只
  更新 `lastObservedAt/occurrenceCount/version`，不产生新的生命周期事件，避免事件风暴。

## 本轮修改文件

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/incident/Incident.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/incident/IncidentImpact.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/domain/incident/IncidentStatus.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/IncidentRepository.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorHealthService.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/IncidentRuntimeScopeMigrations.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/ControlPlaneMigrations.java`
- `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/IncidentRepositoryTest.java`

## 可复现证据

执行目录：`E:\ouisani\neuron-java`。命令使用显式 Java 21 PATH、临时目录 SQLite 和故障注入，
不访问公网、真实 LLM、Provider 或 Executor。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=IncidentRepositoryTest,ExecutorHealthServiceTest' test
# Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T21:21:34+08:00
```

测试覆盖：v36 数据升级到 v38、同 key 跨组织隔离、Run/Node/AgentInstance/Lease 反查、
Timeline/outbox 序列、重复告警聚合、重复生命周期命令、显式版本冲突、终态保护、作用域
拒绝和 Incident/Timeline/outbox 一起回滚。`ExecutorHealthServiceTest` 还验证离线 Executor
对 Lease/Run 的既有失效边界仍然通过。

## 未解决范围

- P3-01-D 的跨实体并发/跨进程集成仍未实施；健康事实、Registry、Runtime Lease 与 Incident
  的全局跨仓库事务仍不是一个提交边界，磁盘满/连接中断后的跨服务补偿为 `NOT_PROVEN`。
- 自动恢复、自动替换、Checkpoint/Resume 重放、真实外部 Executor/Provider 和剩余 legacy
  Mission/Policy/Approval/AgentMailbox/A2A/副作用入口不在本切片；不能据此宣称阶段 3 通过。
- 现有系统级 Executor Incident 在没有组织上下文时仍只能通过显式 global 查询读取；带有
  Run 的 Incident 必须带组织作用域，路由已使用显式 scoped/global 方法。

下一张可执行原子工单：`P3-01-D-RUNTIME-CROSS-ENTITY-CAS-01`，只收口健康→Runtime
Lease/Run→Incident 的跨实体 durable outbox/故障补偿和并发回调边界，不引入自动恢复。
