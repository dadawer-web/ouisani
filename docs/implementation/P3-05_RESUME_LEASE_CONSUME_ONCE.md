# P3-05 Resume Lease Consume Once

状态：`PASS`（重新授权 Lease 的一次性消费/回调门；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v25 `run_resume_lease_consumptions` migration；没有修改已发布的 v1-v24
  migration。消费记录使用 `resume_lease_id` 和 `(organization_id, run_id,
  idempotency_key)` 唯一约束，并带 checksum 和完整作用域。
- `RunResumeLeaseConsumption` 是不可变消费事实。消费前再次验证 Resume Lease 的
  Organization/Run、Authorization、AgentInstance、AssignmentLease 和 action digest；只
  接受 `ISSUED` 且处于 TTL 内的 Lease。
- `SqliteRunControlJournal` 在同一事务中写入消费事件、Timeline、transactional outbox、
  Evidence，并原子地将 Lease 从 `ISSUED` 更新为 `CONSUMED`、插入消费事实。消费写入失败时
  整个事务回滚。
- 同一消费事实重复提交返回 `IDEMPOTENT`；不同消费事实或 idempotency key 冲突被拒绝。已
  消费、过期、撤销、旧身份、旧 AssignmentLease、错误 digest 和跨作用域回调均 fail-closed。
- `RunResumeLeaseConsumptionService#validateCallback` 提供未来 Runtime 使用的精确回调门；
  本切片没有启动 Adapter、Tool、WorkflowEngine，没有消费 Approval 以外的副作用，也没有
  后台线程或自动恢复。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 2 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:51:14+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 31 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:52:47+08:00
```

测试使用真实 SQLite migration runner、临时数据库、Repository checksum、事务 Journal 和
回调校验；固定 Clock、测试身份/Assignment/Policy 数据和本地 publisher 是确定性离线测试
替身。没有访问公网、真实 LLM、真实 Provider 或用户数据。

安全跟进：消费事务现在在标记 Resume Lease 为 `CONSUMED` 前重新读取并核验对应
`approval_requests`/`policy_decisions` 的 Organization/Run、Delegation、Policy、Capability、
Resource、digest、`ALLOW_ONCE`、状态和两个 TTL。Lease 签发后发生撤销或过期时不会产生消费
事实，Lease 保持 `ISSUED`。

## 未解决范围

- 本切片只记录并校验一次性消费，不把消费结果接到 Adapter 的执行调用、Run 节点替换或
  副作用重放；当前仍不能宣称 Resume 已执行。
- 旧运行时 AssignmentLease、旧回调和所有 Runtime 入口尚未统一使用此消费门；跨进程
  Lease/回调、服务崩溃恢复和真实 Lease 租约续期仍 `NOT_PROVEN`。
- 限流/退避、失联重连、自动恢复、完整 Checkpoint/Resume、真实 Provider cost/budget、旧
  Workflow/Continuation 与 P0-11 剩余副作用迁移仍 `NOT_PROVEN`。

## 下一步

`P3-06-RUNTIME-RESUME-CALLBACK-BIND-01`：将新 Lease 消费/回调门接到只读 Runtime 的
callback boundary，保留一次性消费和旧身份拒绝；不得在同一切片加入副作用重放或自动恢复。
