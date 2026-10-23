# P3-04 Checkpoint、Continuation 与恢复重新鉴权

状态：PARTIAL（canonical Checkpoint/Resume 边界已实现并通过确定性 SQLite 测试；默认 composition 的 RuntimeRebuilder 尚未接入真实 Runtime，因此不能宣称阶段 3 恢复已完成）。

日期：2026-08-27

## 已交付的真实产品代码

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunCheckpoint.java`
  定义不可变的版本化 Run 快照：`schemaVersion`、`planVersionId`、
  `organizationVersionId`、节点状态、Artifact/Memory 引用、最后事件序号、待处理
  Action 引用和 checksum。摘要经过脱敏；对象没有 Secret、线程、Provider client 或
  其他运行时句柄的字段。旧 12 字段构造器仍只读兼容旧数据。
- `RunCheckpointRepository.java` 在读取时校验 checksum、schema 和作用域；写入时把
  checkpoint 绑定到真实 Timeline event sequence，并保留 v22 旧形状的兼容读取。
- `neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunContinuationMigrations.java`
  是新增 v37 migration，没有修改已发布的 v22 checkpoint migration。它为旧表追加
  快照字段，并创建带 `(organization_id, run_id, idempotency_key)` 唯一约束的
  `run_continuation_operations` durable owner ledger。
- `RunContinuationRepository.java` 在一个 SQLite 事务中 claim continuation、使旧
  ExecutionLease、DelegationLease、ALLOW/未消费 Approval、PolicyLease 和活动
  AgentInstance 失效，并写入 Timeline/outbox/Evidence 边界事件。所有更新限定在同一
  Organization/Run；旧 facts 不会被自动复用。
- `RunContinuationService.java` 是唯一 canonical Resume application boundary：先读
  Run/Plan/OrganizationVersion/Checkpoint 和引用，再检查 pending Action。COMPLETED
  Action 只返回结果引用，UNKNOWN/IN_DOUBT 进入人工确认；其他 Action 必须由注入的
  RuntimeRebuilder 重新路由、重新签发身份/Lease、重新计算 Policy/Approval 和
  action digest。校验失败和版本不兼容会写 scoped Incident。
- `ControlPlaneGatewayComposition.java` 暴露该 canonical service。默认 composition
  使用显式 `refusingRuntime()`，返回 `CONTINUATION_RUNTIME_NOT_CONFIGURED`；这是
  故意的 fail-closed 配置，不是自动恢复实现，也不回退到旧 Adapter bridge。
- `RunResumeResultRepository.java` 读取完整新 checkpoint 字段，避免旧兼容 Resume
  查询错误地把新 checksum 判为损坏。`ControlPlaneMigrations.all()` 仅追加 v37。

## 安全与幂等边界

1. Resume 请求先以 Organization/Run/idempotency key claim。已完成请求返回保存结果；
   同一 claim 在 Runtime 结果尚未提交时返回 `IN_PROGRESS`，不会再次调用 Runtime。
2. Checkpoint checksum、schema、PlanVersion、OrganizationVersion、节点集合、Artifact
   和 Memory 引用均在任何重建前验证。默认 Memory validator 拒绝未知引用。
3. Resume boundary 使旧授权事实失效；新 Runtime 必须返回新的 AgentInstance、执行
   Lease、PolicyDecision，且旧 Approval 存在时必须返回新 Approval。旧 digest 可以在
   输入完全相同且重新决策的情况下保持相同，但必须伴随新的 PolicyDecision。
4. 已完成 Ledger Action 只复用 `resultRef`，不执行第二次；IN_DOUBT/UNKNOWN 不会进入
   Runtime，创建 `ACTION_IN_DOUBT` Incident。
5. 版本/引用/存储异常只返回稳定 reason code，不返回 Throwable 或 Secret 正文。

## 确定性证据

```powershell
cd E:\ouisani\neuron-java
mvn "-Dtest=RunContinuationServiceTest,RunCheckpointRepositoryTest" test
```

2026-08-27 19:42:07 +08:00：10 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。
测试使用临时 SQLite、固定 Clock、Fake RuntimeRebuilder 和 Fake Ledger records；没有
公网、真实 LLM、真实 Provider 或真实副作用。

覆盖：不可变快照 round-trip、脱敏、checksum 损坏、schema 不支持、缺少 Artifact、
PlanVersion 不匹配、正常 Resume、重复 Resume、未完成 claim 的 owner restart、另一
owner 并发、旧 Lease/Delegation/Approval/Policy facts 失效、COMPLETED 结果复用和
IN_DOUBT 人工确认。

旧 Resume/重启回归：

```powershell
mvn "-Dtest=RunContinuationServiceTest,RunCheckpointRepositoryTest,RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,RunRestartRecoveryBoundaryTest" test
```

2026-08-27 19:36:19 +08:00：34 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。

编译与静态差异检查：

```powershell
mvn -DskipTests compile
git diff --check -- neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunCheckpoint.java neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunCheckpointRepository.java neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunResumeResultRepository.java neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunContinuationRepository.java neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RunContinuationService.java neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java neuron-java/src/main/java/com/ouisani/aios/core/persistence/sqlite/RunContinuationMigrations.java neuron-java/src/test/java/com/ouisani/aios/core/controlplane/application/RunContinuationServiceTest.java
```

2026-08-27 19:35:35 +08:00：Java 21 module compile，`BUILD SUCCESS`；`git diff --check`
无输出。

## 未证明项与后续边界

- 默认 composition 还没有把 `RuntimeRebuilder` 连接到真实 ExecutorRouter/Runtime 的
  全量实现，因此正常测试中的 Fake Runtime 只是故障注入和离线回归替身；生产恢复、
  真实 Adapter 重建、跨进程路由和外部 Provider 仍为 `NOT_PROVEN`。
- 当前版本没有把 Resume service 接入新的 HTTP 控制面命令，也没有实现自动恢复；显式
  调用方必须使用 composition 暴露的 service。旧 Resume lease/Adapter bridge 仍是兼容
  路径，不是 canonical checkpoint 的回退。
- Checkpoint 可以引用 Memory，但默认 composition 的 MemoryReferenceValidator 是
  deny-unknown；Memory connector 的真实恢复权限需要后续独立工单。
- Action Ledger 的 `IN_DOUBT` 仍需要人工确认或 Tool Reconciler；本工单不自动重试
  非幂等副作用。

因此本工单状态为 `PARTIAL`，安全项未被降级为“可演示”；下一步应先实现并验证一个
真实、可注入的 RuntimeRebuilder/Router 适配器，再考虑 HTTP Resume 命令和跨进程恢复。
