# P2-08 三 Agent、两类 Executor 协作 E2E

状态：`PASS`（确定性 Local Alpha 验收切片）  
验收时间：2026-08-25 08:23:30 +08:00

本工单只增加验收夹具和证据，不增加调度、恢复或 Provider 能力。测试通过真实的组织版本、Mission/Plan、Router、Run 控制、DelegationLease、AgentMessage、Approval、AdapterExecutionService、Artifact/Evidence、usage/budget facts 和 SQLite Repository；Executor/Tool 传输与副作用叶子是确定性 Fake，仅用于离线验收。独立真实 HTTP Executor 的证据位于 Local Alpha 测试，不由本测试把 Fake 提升为生产 Provider。

## 可复现命令

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -Dtest=P2_08ThreeAgentHeterogeneousE2ETest test
```

结果：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS`。本次报告写入时间为 `2026-08-25 08:23:30 +08:00`：

- [P2-08 Surefire report](../../neuron-java/target/surefire-reports/com.ouisani.aios.core.controlplane.integration.P2_08ThreeAgentHeterogeneousE2ETest.txt)
- [P2-08 test fixture](../../neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P2_08ThreeAgentHeterogeneousE2ETest.java)

测试创建 JUnit 临时目录中的 SQLite 数据库和 ResourceSpace；测试结束后不写源码树数据库，不访问公网、真实 LLM、真实 Provider 或用户数据。

2026-08-25 09:04:28 的收紧后回归再次运行该 E2E（与
`MissionApplicationServiceTest`、`DefaultProfileSideEffectArchitectureTest`、
`SideEffectArchitectureTest` 等合计 23 项，0 failure/error/skipped）。本次收口还验证：
挂载 canonical PolicyVersion 的默认 composition 对无绑定 P1 fallback 返回
`POLICY_BINDING_REQUIRED`；这不改变本夹具使用临时 SQLite/Fake Executor 的边界。

## 需求—事件—数据库—UI—测试证据矩阵

| 需求 | 事件/协议证据 | 持久事实源 | UI/查询证据 | 测试断言 |
|---|---|---|---|---|
| 三 Agent、三 Role、两类 Executor | `AgentInstanceRef`、Router route event、v1 `AgentAdapter` DTO；Builtin 为 `GOVERNED`，HTTP reference 为 `MANAGED` | `organization_versions`、profiles/assignments、`agent_instances`、run journal | `OrganizationOperationsQueryService` 可按 Organization/Run 查询既有事实 | PUBLISHED 版本含 3 Role、3 Profile、至少 5 个主/备用 Assignment；20 个 Run 各创建 coordinator/collector/verifier |
| 固定非代码 Mission 协作 | `PlanVersion` 三个结构化节点：coordinate → collect → verify | Mission/Plan/Run Repository；每个 Run 固定同一 `organizationVersionId` | 不依赖 ChatSurface；本工单不改 UI | 20 次 `NodeExecutionStatus.SUCCEEDED`，不调用真实模型 |
| 结构化 Handoff 与最小委派 | `AgentMessageEnvelope v1`、`TASK_HANDOFF`、父/子 DelegationLease；Schema 校验 | `agent_messages`、delivery/audit、delegation lease、timeline/outbox | 查询层读取结构化消息，不解析自然语言状态 | 越权 `admin` Capability 返回 `DELEGATION_CAPABILITY_MISSING`；合法 `CAP_VERIFY` Handoff 发送成功 |
| Artifact、Memory、Evidence 血缘 | `RESULT` 消息含 ArtifactRef；Evidence 记录保存 route/delegation/policy/approval/action/result 引用 | `ArtifactEvidenceApplicationService`、Evidence Repository、临时 SQLite Memory | Operations 聚合只读取持久事实 | 每 Run 恰好 1 个 Artifact；Evidence 可反查 Adapter result；Memory 按 AgentInstance 精确隔离 |
| 高风险 Action 全局审批与只执行一次 | Adapter `ActionRequest` → Approval WAITING → 人工 coordinator `ALLOW_ONCE` → consume → result | `approval_requests`、policy/action/result evidence、timeline/outbox | Approval 状态可由现有控制面查询 | 20 个 `CONSUMED`、0 个 waiting；每 Run Fake HTTP `resultCallsFor(runId) == 1`，重复 command 不增加调用 |
| 主 Executor 禁用与人工备用 | `QUARANTINED`/route decision reason；新 AgentInstance/AssignmentLease | Executor Registry、Run route、AgentInstance/Lease | 备用选择理由来自 Router explanation | 第 20 次 Builtin 隔离；manual reassign 选择 HTTP；旧/新 instance 和 lease 均不同，候选理由含 `EXECUTOR_NOT_AVAILABLE_QUARANTINED` |
| 跨 Run 隔离 | 消息 Envelope 的 organization/run scope 与 Delegation chain 校验 | 每个 Run 独立 timeline、messages、leases、artifact、memory refs | Operations 仅按请求 scope 聚合 | 伪造跨 Run result 被 `DELEGATION_ORGANIZATION_OR_RUN_MISMATCH` 拒绝；每个 Run 消息均归属于自身 runId；无跨 Run Memory 内容 |
| 成本/风险/Evidence 可追踪 | Action/Approval/Result/Usage/预算结构化记录 | `execution_*`、`control_plane_usage_facts`、`control_plane_budget_facts`、approval、artifact/evidence、timeline | Operations snapshot | 20 个 high-risk action、20 个 consumed approval；Fake Adapter 显式写入 20 份 usage 与 budget fact，token 220/140、cost USD 0.05、预算 20/60；没有 Provider fact 的运行仍为 `UNKNOWN` |

## 20 次运行结果

| 指标 | 实际结果 |
|---|---:|
| 预期终态 Run（三个 RunNode、Adapter Result 和 RunControlStatus 均为 `SUCCEEDED`） | 20/20 |
| Fake Adapter start 调用 | 20 |
| 高风险 result/副作用叶子调用 | 20；每个 Run 1 次 |
| 重复相同 execution command 造成的额外副作用 | 0 |
| 越权委派成功 | 0 |
| 跨 Run 消息成功 | 0 |
| 跨 Run Memory 内容读取 | 0 |
| Artifact/Run | 每个 Run 1/1 |
| Approval `CONSUMED` | 20 |
| 等待中的 Approval | 0 |

Run 终态由 `RunApplicationService` 根据注册的 expected node IDs 和持久化 node outcome 推导，并写入 `run.completed` / `RUN_COMPLETED` 事件；测试逐次断言 `RunControlStatus.SUCCEEDED`，不以 Adapter Result 单独冒充 Run 终态。

## 真实实现与测试替身边界

真实执行边界包括 `ExecutorRegistry`、`OrganizationVersionApplicationService`、`MissionApplicationService`、`ExecutorRouter`、`RunApplicationService`、`DelegationLeaseService`、`AgentMessageService`、`ApprovalService`、`AdapterExecutionService`、`ArtifactEvidenceApplicationService`、`SqliteMemoryProvider` 及 SQLite migration/repository。它们在本测试中均通过注入的临时 SQLite 和实际应用服务执行。

`BuiltinFakeAdapter` 与 `HttpFakeAdapter` 是两个明确的 Fake Executor fixture；其 Fake Tool/副作用计数只验证调用次数、幂等和拒绝路径。它们不替代生产 HTTP 适配器、真实进程、LLM 或 Provider。独立真实 Python HTTP Executor 已由 `LocalAlphaHeterogeneousE2ETest` 启动并通过真实 `HttpAgentAdapter` 完成一次本地 HTTP 结果和 usage/budget 写回；这仍不是生产 Provider 证明。Checkpoint/Resume、进程重启后继续和自动替换仍按现有阶段边界标为 `NOT_PROVEN`。
