# P3-03 Explicit Resume Re-authorization

状态：`PASS`（人工 Resume 的重新授权安全切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v23 `run_resume_authorizations` migration；没有修改已发布的 v1-v22 migration。
- `RunResumeAuthorization` 是不可变、带 checksum 的授权事实，只接受
  `READ_ONLY_REUSABLE` checkpoint；它不是执行 token，也不启动 Adapter、不签发新 Lease、
  不消费 Approval、不改变 Run 状态、不重放 Action。
- `RunResumeAuthorizationService` 只允许 PAUSED/INTERRUPTED Run，并在授权前重新验证：
  checkpoint 作用域与 digest、Organization/Run/Agent 身份、P1 PolicySet/ResourceSpace、
  完整 Delegation 链和同一 actionDigest 的 `ALLOW_ONCE` Approval/PolicyDecision。
- 授权事实、`RUN_RESUME_AUTHORIZED` 事件、Timeline/outbox 和 Evidence 在同一 SQLite 事务中写入；
  重复请求返回幂等结果，跨组织、摘要变化、失效委派、过期或副作用 checkpoint 均 fail-closed。
- `ControlPlaneGatewayComposition` 已注入 `RunResumeAuthorizationService`，为后续应用层接入提供
  单一实例；本轮没有新增用户可见 Resume 路由或后台恢复线程。

## 证据

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=RunResumeAuthorizationServiceTest' test
# 3 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:11:22+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunCheckpointRepositoryTest,RunRestartRecoveryBoundaryTest,RunApplicationServiceTest,ApprovalServiceTest,ApprovalCenterServiceTest,LocalAlphaHeterogeneousE2ETest,CleanLocalStartupTest,ControlPlaneOutboxDispatcherTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,ArtifactEvidenceApplicationServiceTest' test
# 46 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:13:50+08:00

mvn '-Dtest=ControlPlaneEventTest,ControlPlaneEventArchitectureTest,ControlPlaneDomainArchitectureTest,SqliteMigrationRunnerTest' test
# 12 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:14:17+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,CleanLocalStartupTest' test
# 6 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:17:54+08:00

git diff --check
# no output
```

测试使用真实 migration runner、真实临时 SQLite、真实事务边界、Repository checksum 校验和
fail-closed 授权判断；固定 Clock、离线 publisher、测试 Agent/Tool 和临时目录仅用于确定性验证。
没有访问公网、真实 LLM、真实 Provider 或用户数据。

## 未解决范围

- 本切片只建立人工 Resume 的重新授权门；没有执行 Resume、重新创建 AgentInstance/Lease、工具
  重放、Checkpoint/Resume 完整生命周期或自动恢复。
- 没有实现跨进程 Lease/锁续租、限流恢复、真实 Provider token/cost/budget 上报或外部 HTTP 生产
  证明；这些仍为 `NOT_PROVEN`。
- Legacy Mission/Policy/Approval/AgentMailbox/A2A、旧 Workflow/Continuation 和 P0-11 剩余副作用
  旁路仍未全量迁移；阶段 2仍为 `PARTIAL`，阶段 3也不能据此宣称完成。
