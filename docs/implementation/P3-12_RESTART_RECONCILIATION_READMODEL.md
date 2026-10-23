# P3-12 Restart Reconciliation Read Model

状态：`PASS`（重启后待确认状态只读视图；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- `RunResumeDispatchQueryService` 读取同一持久 SQLite 中的 Run、dispatch、resolution 和
  Evidence 事实，并在 `QueryResult` 中返回 `organizationId`、`runId`、当前持久 `runStatus`
  和分页结果；即使没有 dispatch，`INTERRUPTED` 也不会丢失。
- Run 的重启边界仍由 `SqliteRunControlJournal.recoverAfterStartup()` 负责：非终态 Run 只会
  变为 `INTERRUPTED`（已经确认暂停的保持 `PAUSED`），不复用旧 Lease/Approval，不启动 Adapter。
- Dispatch 状态保持事实语义：未 ACK 为 `DISPATCHED`，人工处置后显示 `IN_DOUBT`；查询不会
  把它转成成功/失败，也不会因为 Run 被中断而自动重试。
- 新 `/api/v1/runs/{runId}/resume-dispatches` 返回稳定 `DispatchPage`，同时展示 Run 状态和
  dispatch/evidence 状态；跨组织返回结构化拒绝，查询只认证、分页和映射。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest,RunControlRouteArchitectureTest' test
# 17 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:36:53+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,RunControlRouteArchitectureTest' test
# 46 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:37:32+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:38:21+08:00

git diff --check
# clean
# 2026-08-26T14:38:21+08:00
```

测试使用临时 SQLite、真实 migration/repository/journal、固定 Clock 和本地测试身份；没有公网、
真实 LLM、外部 HTTP、后台 worker 或用户运行数据。

## 未解决范围

- 这是重启后的观察模型，不是恢复执行器；没有自动继续、status/poll、有限重试、跨进程
  exactly-once、完整 Checkpoint/Resume 或副作用重放。
- 真实 Provider 的失联/限流恢复、成本预算、P0-11 剩余旁路、Legacy Mission/Policy/Approval/
  AgentMailbox 全量迁移和生产 Adapter 的 Resume Conformance 仍为 `NOT_PROVEN`。

## 下一步

`P3-13-RUN-INTERRUPTED-LEASE-INVALIDATION-01`：只增加重启时旧 Assignment/Resume Lease 的
统一查询与失效证明，确保所有旧回调/审批在 `INTERRUPTED` 后仍拒绝；不签发新 Lease，不自动恢复。
