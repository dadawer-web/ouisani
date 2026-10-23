# P3-04 Resume Lease Issuance

状态：`PASS`（重新授权后的新 Lease 事实切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v24 `run_resume_leases` migration；没有修改已发布的 v1-v23 migration。
- `RunResumeLease` 是带 checksum 的不可变、一次性控制事实，要求新的
  `AgentInstanceRef` 和 `AssignmentLease` 身份；旧 AgentInstance 与旧 AssignmentLease ID
  不能复用，Lease TTL 不得超过 Resume authorization、Assignment 或当前时钟边界。
- `RunResumeLeaseService` 只接受已持久化的、未过期的只读 Resume authorization，并再次检查
  checkpoint、Approval 状态、旧 Agent 身份、Role/Profile、Assignment 组织范围、Executor
  AVAILABLE 和 Capability/operation。Executor 不可用、跨组织 Assignment、旧身份或 TTL 越界均
  fail-closed。
- 新 AgentInstance、Resume Lease、Timeline、transactional outbox 和 Evidence 通过
  `SqliteRunControlJournal` 的同一事务写入；同一 authorization 重试返回 `IDEMPOTENT`，冲突请求
  不产生第二个 Lease。Run 状态保持 `INTERRUPTED/PAUSED`，没有调用 Adapter、消费 Approval、
  改变 Run 状态或重放 Action。
- `ControlPlaneGatewayComposition` 注入 `RunResumeLeaseService`；本轮没有新增用户可见 Resume
  路由，也没有后台线程或自动恢复。

## 证据

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseServiceTest' test
# 3 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:35:02+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 29 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:33:40+08:00

mvn -DskipTests compile
# Java 21; BUILD SUCCESS
# 2026-08-26T12:35:42+08:00
```

测试使用真实 migration runner、临时 SQLite、事务边界、Repository checksum 和离线 Executor
Registry；Clock、publisher、固定 Agent/Tool 数据和本地临时目录是确定性测试替身。没有访问公网、真实
LLM、真实 Provider 或用户数据。

## 未解决范围

- 本切片只签发新 Lease 事实，不把它接到 Adapter 执行、RunApplicationService 当前节点替换或
  Lease 消费/撤销流程；后续执行层仍必须在消费前检查一次性状态。
- 旧运行时的 AssignmentLease 尚未全部持久化，因此本轮通过显式旧 Lease ID 与新身份不相等、以及
  新 Lease 的唯一约束阻止身份复用；跨进程旧回调拒绝和真正的 Lease 消费需要独立工单。
- 限流/退避、失联后的跨进程续租、工具重放、自动恢复、Checkpoint/Resume 完整生命周期、真实
  Provider cost/budget 和旧 Workflow/Continuation 全量迁移仍 `NOT_PROVEN`。
