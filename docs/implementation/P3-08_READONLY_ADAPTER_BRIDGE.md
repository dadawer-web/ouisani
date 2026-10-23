# P3-08 Read-only Adapter Resume Bridge

状态：`PASS`（显式只读 Adapter 调用边界切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 `RunResumeAdapterBridge`。它只接受已经通过 `RunResumeRuntimeCallbackBoundary`
  的 Resume Lease，并按 Lease 上的 Executor 解析一个已装配的 `AgentAdapter`；不会从全局
  Registry、当前 Run 或后台线程推断执行者。
- Adapter 必须同时声明 `RESUME`、`READ_ONLY_RESUME` 和
  `resume.read_only` capability operation。缺少任一证明时返回
  `RESUME_ADAPTER_READ_ONLY_UNPROVEN`，不消费 Lease，也不调用 Adapter。
- 调用使用已持久化消费事实中的 idempotency key；结果只写入现有 v26
  `run_resume_result_facts`，并通过 `RunResumeResultService` 以同一 Journal 事务写入
  Timeline、outbox 和 Evidence。相同作用域重复请求返回幂等结果，冲突、旧作用域和
  Adapter 异常不会进入重试循环。
- Adapter 的错误只保留结构化错误 code 和固定摘要，不把异常正文或敏感参数写入 Result/
  Evidence；结果表示只读 Resume 调用的接受/拒绝事实，不冒充 Run 或 RunNode 已完成。
- `ControlPlaneGatewayComposition` 暴露该桥接器，但没有默认发现、自动调度或自动恢复入口。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 10 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T13:36:37+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest' test
# 39 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T13:37:17+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Maven compiler target/module-path is Java 21
# 2026-08-26T13:37:32+08:00

git diff --check
# clean
```

测试使用临时 SQLite、真实 migration/repository/journal、固定 Clock 和本地确定性
`ReadOnlyResumeAdapter` fixture；fixture 不是生产 Provider，也没有公网、真实 LLM、真实
外部 HTTP 或用户运行数据。

## 未解决范围

- 当前 Builtin Query 和 HTTP reference Adapter 尚未声明 `READ_ONLY_RESUME`，因此本切片
  没有把它们伪装成已证明可恢复的生产实现；真实 Provider/外部 HTTP 的 Resume 证据仍为
  `NOT_PROVEN`。
- Adapter 调用前没有独立的 durable dispatch/ack fact；进程在外部调用与 Result fact 写入
  之间崩溃时，跨进程 exactly-once 仍未证明。idempotency key 已传入 Adapter，但外部实现
  是否持久化幂等语义仍需各自 Conformance 证明。
- 该桥接器不推进 RunNode/Run 状态、不执行副作用、不实现 Checkpoint/Resume 自动恢复、
  限流/失联恢复或后台重试；Result 是 Adapter 调用结果事实，不是完整 Run 终态。
- P0-11 剩余 Process/Remote/MCP/Browser 旁路、旧 Mission/Policy/Approval/AgentMailbox
  全量 canonical 迁移、真实 cost/budget 上报仍不在本切片内。

## 下一步

`P3-09-ADAPTER-DISPATCH-FACT-01`：先为显式只读 Adapter 调用增加 durable dispatch/ack
事实和崩溃恢复测试，解决“外部调用已发生但 Result 尚未写回”的窗口；不得引入自动恢复或
副作用重放。
