# P3-02 Checkpoint Facts

状态：`PASS`（不可重放摘要安全切片；阶段 3尚未验收）

日期：2026-08-26

## 已完成

- 新增 v22 `run_checkpoints` migration；没有修改已发布的 v1-v21 migration。
- `RunCheckpoint` 是不可变摘要，包含 Organization/Run/Node、Action digest、资源操作、节点状态、
  replayability、脱敏摘要、创建时间和 SHA-256 checksum。
- 只有显式 allow-list 中的成功只读操作（`artifact.read`、`filesystem.read`、`http.read`、
  `memory.read`）可标记 `READ_ONLY_REUSABLE`；未知操作和副作用结果均为 `REAUTH_REQUIRED` 或
  `SIDE_EFFECT_RETAINED`，不能靠 checkpoint 自动重放。
- `RunCheckpointRepository` 在 checksum 不匹配、作用域冲突、事件序号非法或同一 checkpoint 冲突时
  fail-closed；相同 checkpoint/event sequence 只返回幂等结果。
- `SqliteRunControlJournal.append(event, evidence, checkpoint)` 在同一 SQLite 事务中写入 Timeline、
  transactional outbox、Evidence 和 checkpoint；事务失败时不留下部分 checkpoint 事实。
- `RunApplicationService.recordOutcome` 为 canonical Run 节点结果写 checkpoint。没有实现自动 Resume、
  工具重放、旧 Lease 复用或后台恢复线程。

## 证据

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=RunCheckpointRepositoryTest,RunApplicationServiceTest' test
# 9 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T11:53:09+08:00

mvn '-Dtest=RunCheckpointRepositoryTest,RunRestartRecoveryBoundaryTest,RunApplicationServiceTest,ApprovalServiceTest,ApprovalCenterServiceTest,LocalAlphaHeterogeneousE2ETest,CleanLocalStartupTest,ControlPlaneOutboxDispatcherTest,MissionApplicationServiceTest,ArtifactEvidenceApplicationServiceTest' test
# 39 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T11:54:50+08:00

mvn -DskipTests compile
# P3-01 preceding compile: BUILD SUCCESS; Maven compiler/JVM Java 21
# 2026-08-26T11:35:08+08:00

git diff --check
# no output
```

测试使用真实 migration runner、真实临时 SQLite、真实事务边界和故障注入 checksum 篡改；固定 Clock、
测试 Adapter、临时目录和本地 publisher 仅用于离线验证。没有访问公网、真实 LLM、真实 Provider 或用户
数据。

## 未解决范围

- 本切片只记录 checkpoint 事实，不代表 Checkpoint/Resume 已完成；人工 Resume 的重新授权、旧副作用
  的确认和跨进程 lease 恢复仍需独立工单。
- 真实 Provider 的 token/cost/budget、限流恢复、跨进程执行和自动替换仍 `NOT_PROVEN`。
- Legacy Mission/Policy/Approval/AgentMailbox/A2A、旧 Workflow/Continuation 和 P0-11 剩余副作用
  旁路仍未全量迁移；阶段 2仍 `PARTIAL`。
