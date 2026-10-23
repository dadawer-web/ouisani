# P3-07 Read-only Resume Result Fact

状态：`PASS`（只读 Resume Result 事实切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v26 `run_resume_result_facts` migration。结果只保存稳定引用、状态、脱敏摘要、
  Artifact 引用和 checksum；不保存正文、凭据或工具输入。
- 新增 `RunResumeResultFact`、`RunResumeResultRepository` 和
  `RunResumeResultService`。只有已经通过 Runtime admission、且 Resume Lease 已一次性
  `CONSUMED` 的只读 Checkpoint 才能写入 Result；结果与 Lease、Authorization、Checkpoint、
  Organization、Run、Node、AgentInstance、AssignmentLease 和 action digest 绑定。
- Repository 在 Journal 同一 SQLite 事务中再次核验 admission/消费 checksum、Checkpoint
  checksum/replayability、作用域和 Artifact 引用；缺失或跨 Run/Organization Artifact 拒绝。
- Timeline、transactional outbox、Evidence（含 `result_id` 反查）和 Result fact 在同一事务
  写入。重复结果返回幂等结果，第二个 Result 不得复用同一 Resume Lease。
- 新增 `RUN_RESUME_RESULT_RECORDED` 强类型事件；不改变 Run 状态、不调用 Adapter/Tool/
  WorkflowEngine，不引入自动恢复。Artifact metadata 已存在但正文未验证时，Evidence 明确
  标记 `EVIDENCE_GAP`。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 8 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T13:24:13+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 37 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T13:25:29+08:00
```

测试使用临时 SQLite、真实 migration/repository/journal、固定 Clock 和本地确定性
Artifact metadata；没有公网、真实 LLM、真实 Provider 或用户运行数据。

## 未解决范围

- 本切片仍不让任何 Adapter 执行 Resume，不推进 RunNode，不重放副作用；跨进程 worker、
  崩溃窗口、限流/失联恢复、自动恢复和完整 Checkpoint/Resume 仍为 `NOT_PROVEN`。
- 真实 Provider cost/budget、旧 Workflow/Continuation/legacy 全量迁移和 P0-11 剩余旁路
  不在本切片内。

## 下一步

`P3-08-READONLY-ADAPTER-BRIDGE-01`：只为已通过相同 admission 的 Adapter 增加显式、可
撤销的只读 Resume 调用边界，并先补 Adapter 调用幂等/失败证据；不得加入副作用重放或
自动恢复。
