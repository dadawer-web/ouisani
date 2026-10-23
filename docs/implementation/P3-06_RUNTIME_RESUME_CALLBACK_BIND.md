# P3-06 Runtime Resume Callback Bind

状态：`PASS`（只读 Resume callback admission；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 `RunResumeRuntimeCallbackBoundary`，作为 Runtime 使用 Resume Lease 前的显式
  admission boundary。它重新读取并校验同一 Organization/Run 下的 Authorization、只读
  Checkpoint、Lease、action digest 和 TTL。
- 只有 `READ_ONLY_REUSABLE` Checkpoint、未过期 Authorization、完整绑定且可消费的 Lease
  才能得到 `ACCEPTED`；重复提交完全相同的消费命令得到 `IDEMPOTENT`。旧
  AgentInstance/Assignment、错误 digest、跨组织查询、缺失/过期授权和不可重用 Checkpoint
  都不能进入该边界。
- Boundary 已加入 `ControlPlaneGatewayComposition`，通过显式 getter 提供给后续 Runtime
  组合；没有全局 Registry、后台线程或隐式当前 Run 状态。
- 接受结果只表示“允许进入未来的只读 continuation path”，不会启动 Adapter、Tool 或
  WorkflowEngine，也不会重放副作用或自动恢复。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 3 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:58:51+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 32 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T12:59:22+08:00
```

测试使用真实 SQLite migration/repository/journal、checksum 和事务边界；固定 Clock、测试
身份/授权/Checkpoint/Lease 数据和本地 publisher 是确定性离线替身。没有访问公网、真实
LLM、真实 Provider 或用户数据。

## 未解决范围

- 本切片尚未让任何 Adapter 执行 `resume`，也未把只读 continuation 连接到节点状态推进或
  Result 写回；不存在可宣称的自动恢复。
- 跨进程 Lease/回调、服务崩溃窗口、租约续期、限流/退避、失联恢复、完整 Checkpoint/Resume、
  副作用重放、真实 Provider cost/budget、旧 Workflow/Continuation 和 P0-11 剩余副作用
  旁路仍 `NOT_PROVEN`。

## 下一步

`P3-07-READONLY-RESUME-RESULT-FACT-01`：只处理已通过该边界的只读 continuation Result
事实写回与重复 Result 幂等；不得启动副作用重放、自动恢复或跨进程 worker。
