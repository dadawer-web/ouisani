# P3-09 Adapter Dispatch Fact

状态：`PASS`（只读 Adapter dispatch/ack 事实切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v27 `run_resume_adapter_dispatches` migration。每个 Resume Lease 和预期
  `resultId` 只有一个 dispatch reservation，状态仅允许 `DISPATCHED` 或
  `ACKNOWLEDGED`，并保存作用域、Executor、Adapter 类型、action digest、幂等键和
  checksum。它不保存凭据、参数正文或 Adapter 异常正文。
- 新增 `RunResumeAdapterDispatchFact`、`RunResumeAdapterDispatchRepository` 和
  `RunResumeAdapterDispatchService`。只有 SQLite 中已经 `CONSUMED` 且作用域、身份、
  Checkpoint、digest 和幂等键一致的 Resume Lease 才能创建 reservation；创建同时写入
  `RUN_RESUME_ADAPTER_DISPATCHED` Timeline、outbox 和 Evidence。
- `RunResumeAdapterBridge` 在调用外部 Adapter 之前先落 `DISPATCHED` reservation。
  已有未确认 reservation 不会被第二个调用者再次调用，而是返回
  `RESUME_ADAPTER_DISPATCH_IN_FLIGHT`；已有 Result 的重试只修复 ACK，不调用 Adapter。
- `RunResumeResultService` 在同一 SQLite 事务中写 Result/Evidence 并把 dispatch 更新为
  `ACKNOWLEDGED`。因此 Result 已提交但 ACK 尚未被调用方观察到时，重试可以修复控制事实，
  不产生第二次外部调用；结果写失败时 reservation 保持待确认状态。
- 该切片仍要求 Adapter 显式声明 `RESUME`、`READ_ONLY_RESUME` 和
  `resume.read_only` capability operation；未证明的 Adapter 不会被桥接调用。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 12 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:04:23+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 41 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:04:58+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:05:16+08:00

git diff --check
# clean
```

测试使用临时 SQLite、真实 migration/repository/journal、固定 Clock 和本地
`ReadOnlyResumeAdapter` fixture；fixture 仅用于离线故障注入和幂等验证，不是生产
Provider，没有公网、真实 LLM、外部 HTTP 或用户运行数据。

## 未解决范围

- `DISPATCHED` 表示 Neuron 已持久化调用预约，不表示外部 Adapter 已完成；进程在预约后、
  外部调用前崩溃时不会自动重试，需后续显式 reconciliation。当前 Adapter port 也没有独立
  status/poll 操作，无法在没有幂等外部协议证明时宣称跨进程 exactly-once。
- Result 仍是只读 Resume 调用结果事实，不推进 RunNode/Run，不实现自动恢复、限流/失联恢复、
  Checkpoint/Resume 完整生命周期或副作用重放。
- Builtin Query、HTTP reference 和真实 Provider 尚未提供 `READ_ONLY_RESUME` 的生产级
  Conformance 证据；真实 cost/budget、P0-11 剩余旁路及旧生命周期全量迁移仍为
  `NOT_PROVEN`。

## 下一步

`P3-10-EXPLICIT-DISPATCH-RECONCILIATION-01`：为 `DISPATCHED` 状态提供人工触发、可审计的
状态查询/确认边界，先证明外部 Adapter 幂等或查询协议，再决定是否允许有限的显式重试；不得
引入后台自动恢复或副作用重放。
