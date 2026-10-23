# P3-10 Explicit Dispatch Reconciliation

状态：`PASS`（人工 `IN_DOUBT` 处置边界；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v28 `run_resume_adapter_dispatch_resolutions` migration。它是只追加、每个
  `dispatchId` 一条的人工处置事实，当前唯一状态为 `IN_DOUBT`，保存作用域、原因、操作者、
  时间和 checksum；原因经过既有 Evidence 脱敏，不保存凭据或外部异常正文。
- 新增 `RunResumeAdapterDispatchResolutionFact`、Repository 和 Service。处置前必须找到同一
  Organization/Run 的 `DISPATCHED` dispatch，并精确匹配 result/lease；已 ACK 或未知 dispatch
  均拒绝。相同作用域和内容重复提交返回 `IDEMPOTENT`，冲突拒绝。
- 处置命令在同一 SQLite journal 事务中写入 Timeline、transactional outbox、Evidence 和
  resolution fact。Evidence 明确使用 `EVIDENCE_GAP` / `EXTERNAL_OUTCOME_UNCONFIRMED`，不把
  `IN_DOUBT` 伪装成成功或失败结果。
- `RunResumeAdapterBridge` 在预约前检查 resolution；已经处置的 dispatch 返回
  `RESUME_ADAPTER_DISPATCH_IN_DOUBT`，不会再次调用 Adapter。该边界不改变 Run/Node 终态，
  不启动后台线程，也不自动重试或恢复。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 13 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:19:14+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 42 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:20:45+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Maven compiler target/module-path is Java 21

git diff --check
# clean
```

测试使用临时 SQLite、真实 migration/repository/journal 和固定 Clock；Adapter 是离线故障注入
fixture，不是生产 Provider，没有公网、真实 LLM、外部 HTTP 或用户运行数据。

## 未解决范围

- `IN_DOUBT` 只是人工冻结事实，不证明外部调用成功或失败，也没有 status/poll、可验证的外部
  幂等协议或跨进程 exactly-once 证据；本工单没有开放重试。
- 仍未实现自动恢复、限流/失联恢复、完整 Checkpoint/Resume、Run/Node 自动推进、真实 Provider
  cost/budget、P0-11 剩余副作用旁路和 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移。
- Builtin Query、HTTP reference 和真实 Provider 尚未提供生产级 `READ_ONLY_RESUME`
  Conformance；这些范围继续为 `NOT_PROVEN`。

## 下一步

`P3-11-DISPATCH-STATUS-QUERY-01`：只增加按 Organization/Run 查询待确认 dispatch 及其
`IN_DOUBT` 证据的只读应用服务/API 契约；不允许恢复调用、后台 worker 或副作用重放，先为人工
核对提供可追溯输入。
