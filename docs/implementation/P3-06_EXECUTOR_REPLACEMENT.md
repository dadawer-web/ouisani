# P3-06 Executor Replacement

状态：`PASS`（受控替换原子切片；不代表阶段 3 出口完成）  
日期：2026-08-28

## 边界

`ExecutorReplacementService` 是失联后的显式 replacement boundary。它只处理一个
Run/Node，不启动 Adapter、不重建整个 Mission、不自动恢复 Checkpoint，也不实现自动
故障切换。

替换命令先读取 durable Run、Node、旧 AgentInstance、ExecutionLease、DelegationLease、
Action Ledger、Run 绑定的 `OrganizationVersion` 和 `PolicyVersion`。旧 ExecutionLease
必须已经由失联健康边界失效，旧 callback 必须被拒绝；旧 DelegationLease 必须仍能证明
替换请求的身份链，然后才允许建立新的身份链。

## 实现

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorReplacementService.java`
  提供同步、可重启幂等的 replacement application service。
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRouter.java`
  增加以不可变 `OrganizationVersion` 的 Profile/Role/Assignment snapshot 路由的入口；
  健康、Capability、Policy、Resource 和租约校验仍由 Router 执行。
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/RuntimeAgentLeaseRepository.java`
  在 `run.node.reassigned` 的同一 journal 事务中显式将旧 AgentInstance 置为
  `ORPHANED`；旧活动 Lease 在尚未失效时置为 `REVOKED`，P3-03 已置为 `IN_DOUBT` 的
  Lease 不会被重新激活。
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java`
  挂载唯一 replacement service，复用当前控制平面 SQLite、Router、Delegation、Ledger、
  Evidence 和 Checkpoint repository。

## 安全不变量

1. `NOT_STARTED` 才能无额外结果证明替换；`SAFE_TO_RETRY` 和
   `RECONCILED_SAFE_TO_RETRY` 必须带已验证 Evidence。Node 为 `IN_DOUBT`，或其 Action
   为 `COMPLETED`、`EXECUTING`、`UNKNOWN`、`IN_DOUBT` 时拒绝，因而不会重放已完成或
   结果不确定的副作用。
2. 路由只能使用 Run 绑定的 OrganizationVersion assignment allow-list、原 Role 的
   Capability requirements、Run 绑定的 PolicyVersion、原 Mission ResourceSpace 和同一
   Run/Organization 作用域。人工 `preferredExecutorId` 只是候选过滤，仍经过健康、版本、
   Capability、Policy 和资源检查。
3. 成功替换一定产生新的 AgentInstance、ExecutionLease、PolicyLease 和
   DelegationLease；旧 DelegationLease 被撤销，旧 callback 继续 fail-closed。
4. Checkpoint 只接受校验和/schema/PlanVersion/OrganizationVersion 完整且声明为
   read-only reusable 的快照。Artifact 引用经过注入的 scoped read 重新授权；默认
   composition 对 Memory 引用保持拒绝，避免把未实现的 Memory 授权冒充成功。
5. Timeline 的 `run.node.reassigned` 与 Evidence 记录包含旧/新 Executor、AgentInstance、
   Lease、Delegation、RouteDecision、OrganizationVersion、PolicyVersion、恢复点和
   artifact/memory 引用。没有候选时只写 `WAITING_EXECUTOR`/`BLOCKED` 事实和
   `EVIDENCE_GAP`，不产生新执行身份。
6. `replacementId` 写入事件并在 SQLite journal 中扫描，重复请求在进程重启后返回
   `IDEMPOTENT`，不会再路由或签发第二条身份链。

## 可复现证据

执行目录：`E:\ouisani\neuron-java`。以下命令将 `D:\JDKS\bin` 放在本次进程 PATH
首位，使用固定时间、临时 SQLite、临时 ResourceSpace、Fake Tool/Adapter 边界和本地
记录 publisher；不访问公网、真实 LLM、Provider 或外部 Executor。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -DskipTests compile
# BUILD SUCCESS; Java 21; 2026-08-28T16:19:27+08:00

mvn -Dtest=ExecutorReplacementServiceP306Test test
# Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-28T16:19:03+08:00

mvn -Dtest=ExecutorReplacementServiceP306Test,ExecutorRouterTest,ExecutorRouterP204Test,RuntimeAgentLeaseRepositoryTest,ActionLedgerRepositoryTest test
# Tests run: 32, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-28T16:19:03+08:00

git diff --check
# no output
```

回归覆盖：读取型 Node 失联后手工选择兼容备用 Executor；新的三类身份和 Evidence
连续性；旧 Lease/callback/Delegation 无效；相同 replacement key 重启可幂等；已完成
Action 不重放；`IN_DOUBT` Action 和未重新授权的引用阻断；无候选持久化为
`WAITING_EXECUTOR`；跨治理等级要求不允许通过。

## 未证明范围

- 真实外部 Executor、真实 Provider、跨 JVM exactly-once、自动恢复、完整 Checkpoint/
  Resume 和自动替换策略仍为 `NOT_PROVEN`。
- 当前 composition 的 replacement 入口已挂载为 application service，但尚未增加新的
  UI/API 命令面；人工调用必须由已有受认证控制平面调用方提供完整 canonical context。
- Router 的历史 assignment snapshot 选择已隔离于 live assignment 列表；若后续允许物理
  删除仍被 Run 引用的 assignment，需要单独的历史 assignment fact migration，不能在本切片
  静默放宽 Runtime 外键检查。
