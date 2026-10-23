# P3-01 Restart Boundary

状态：`PASS`（重启边界安全切片；阶段 3尚未验收）

日期：2026-08-26

## 已完成

- 新增 v21 `run_recovery_boundaries` migration；没有修改已发布的 v1-v20 migration。
- `SqliteRunControlJournal.recoverAfterStartup()` 对 `SUBMITTED/RUNNING` Run 只执行一次进程边界处理：写入稳定 `recoveryId`，将状态归一为 `INTERRUPTED`（仅保留已持久化 PAUSED 事实时为 `PAUSED`），并在同一 SQLite 事务写入 `run.recovered` Timeline、transactional outbox 和 `RUN_RECOVERY/EVIDENCE_GAP` 记录。
- `ControlPlaneGatewayComposition` 先执行 Run 恢复边界，再构造 `ApprovalService`。
- ApprovalService 启动时撤销已恢复 Run 的 `WAITING/ALLOW_ONCE` 请求；旧 Approval 只能作为历史读取，不能消费或重新决定。恢复后必须由后续明确的恢复用例创建新授权。
- 没有启动 Adapter、复用旧 Lease、自动 Resume 或后台恢复线程。

## 证据

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=RunRestartRecoveryBoundaryTest' test
# 1 test, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T11:38:13+08:00

mvn '-Dtest=RunRestartRecoveryBoundaryTest,RunApplicationServiceTest,ApprovalServiceTest,ApprovalCenterServiceTest,LocalAlphaHeterogeneousE2ETest,CleanLocalStartupTest,ControlPlaneOutboxDispatcherTest,MissionApplicationServiceTest,ArtifactEvidenceApplicationServiceTest' test
# 36 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T11:40:33+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Maven compiler/JVM Java 21
# 2026-08-26T11:35:08+08:00
```

`RunRestartRecoveryBoundaryTest` 使用真实临时 SQLite、真实 migration runner、timeline/outbox/evidence/approval repository；固定 Clock 和临时目录仅是离线故障注入。没有使用真实 Provider、外部 HTTP、Checkpoint/Resume 或自动替换。

## 未解决范围

- 这是重启边界和旧授权失效，不是自动恢复。Checkpoint/Resume、跨进程执行、自动替换和限流恢复仍 `NOT_PROVEN`。
- AssignmentLease 仍由当前 Router 管理；新进程不会重建旧 Route，旧 callback 因缺少当前 route 被拒绝，但完整跨进程 lease repository 尚未完成。
- 旧 Workflow/Continuation JSON、Legacy Mission/Policy/AgentMailbox/A2A 和副作用旁路仍未全量迁移；阶段 2继续 `PARTIAL`。
