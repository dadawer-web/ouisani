# P3-01 Runtime State Facts

状态：`PARTIAL`（`P3-01-A` 已完成；P3-01 Epic 尚未完成）

日期：2026-08-27

## 拆分与边界

P3-01 按不重叠的原子切片执行，不在同一切片实现五类实体：

| 子工单 | 范围 | 状态 | 说明 |
|---|---|---|---|
| P3-01-A | Run、NodeRun durable state facts、状态转换、CAS、Timeline/outbox 事务、作用域查询 | PASS | 本轮完成；不包含 AgentInstance、ExecutionLease、Incident 的新事实表 |
| P3-01-B | AgentInstance 与 ExecutionLease 持久化、过期/撤销、孤儿扫描 | PASS | 见 `P3-01_AGENT_INSTANCE_LEASE_FACTS.md`；Incident 与自动恢复不在本切片 |
| P3-01-C | Incident 持久化与状态机、Run/Node/Lease 关联 | PASS | 见 `P3-01-C_INCIDENT_FACTS.md` |
| P3-01-D | A-D 集成升级、并发回调、重启扫描、故障注入和跨进程回归 | NOT_PROVEN | 尚未实施；不能用 A 的临时 SQLite 证据替代 |

## P3-01-A 实现

- v32 `runtime_state_facts` migration 新增 `runtime_run_state_facts` 和
  `runtime_node_state_facts`。v1-v31 migration 未被修改；旧状态列保留为兼容投影。
- `RuntimeStateRepository` 是本切片 Run/Node 状态的可注入 SQLite repository。读取按
  `organizationId + runId` 强制作用域，Node 读取再要求 `nodeId`。
- `RunLifecycleState` 和 `NodeRunLifecycleState` 显式定义合法转换与终态；终态不能回退。
  同步结果若没有单独的 started 事件，仍必须由明确的 durable result 事件推进，不能自动标记成功。
- 状态写入使用 `version`/CAS，事件序列按 Run 全局序号校验，重复 eventId 返回幂等结果，
  旧事件、跨作用域和乱序事件拒绝。
- 新状态改变与 Timeline、transactional outbox 在同一个 SQLite 事务内提交；事务失败时
  状态、Timeline 和新 outbox 一起回滚。
- 旧的 Approval、Policy、Resume 等合法 Run 事件即使不改变 Run 状态，也会推进 durable
  Run sequence；旧应用服务尚未全部迁移时由兼容对齐边界吸收已写入的合法 Timeline 序号，
  不放宽状态转换或终态规则。
- `MissionPlanRepository` 创建 Run/Node 时初始化 runtime facts；Run 查询优先读取
  runtime facts。旧 `control_plane_runs.status`/`run_nodes.status` 只作为兼容投影和升级来源。
- 本切片没有启动 Adapter、自动 Resume、自动替换 Executor、Checkpoint replay 或任何后台恢复线程。

## 本轮证据

执行目录：`E:\ouisani\neuron-java`

```text
$env:Path = 'D:\JDKS\bin;' + $env:Path
java -version
# openjdk version "21.0.9" 2025-10-21 LTS

mvn -version
# Apache Maven 3.9.9
# Java version: 21.0.9, vendor: Microsoft, runtime: D:\JDKS

mvn '-Dtest=RuntimeStateRepositoryTest,RunRestartRecoveryBoundaryTest,RunApplicationServiceTest,MissionApplicationServiceTest,SqliteMigrationRunnerTest,RunResumeLeaseConsumptionServiceTest,RunResumeLeaseServiceTest,RunResumeAuthorizationServiceTest' test
# Tests run: 52, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T12:39:31+08:00

mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-27T12:40:23+08:00

git diff --check
# no output
```

`RuntimeStateRepositoryTest` 使用临时目录 SQLite，覆盖空库初始化、v1-v31 到 v32 升级回填、
合法/非法转换、终态回退、CAS 冲突、重复 event、乱序、跨组织查询、跨作用域拒绝和 outbox
失败回滚。`RunRestartRecoveryBoundaryTest` 及 Resume/Mission/Run 回归覆盖既有重启边界与
兼容调用方。临时 SQLite、固定时间和测试故障注入仅是测试替身；没有访问公网、真实 LLM、
真实 Provider、外部 Executor 或容器。

## 未解决范围与影响

- P3-01-D 未完成，因而不能宣称五类 Runtime 状态已有跨实体一致提交、自动恢复或跨进程
  执行已完成。P3-01-B 已完成自己的 durable AgentInstance/ExecutionLease 边界，P3-01-C
  已完成 Incident durable facts；全量 legacy 写入迁移仍待 P3-01-D。
- 旧 `AgentInstance`/Route/Lease 仍由既有 Stage 1/2 兼容路径部分维护；跨进程 lease
  恢复、自动恢复和自动替换保持 `NOT_PROVEN`。
- 旧 Mission/Policy/Approval/AgentMailbox/A2A 与 Process/MCP/Browser/Remote 剩余旁路、
  真实 Provider 成本/预算仍是既有未收口项；本切片没有扩大其治理声明。
- 阶段 2 出口和阶段 3 出口均未因本切片改变状态。

下一张可立即执行原子工单：`P3-01-D-RUNTIME-CROSS-ENTITY-CAS-01`，只收口跨实体并发、
故障补偿和跨进程边界；不在同一轮实现自动恢复或副作用重放。
