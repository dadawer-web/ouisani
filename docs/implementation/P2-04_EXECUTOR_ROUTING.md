# P2-04 Capability Router、备用 Executor 与解释结果

日期：2026-08-25  
状态：PASS（canonical 应用路由边界；真实 Runtime/Provider 与跨进程恢复仍 NOT_PROVEN）

## 边界

`ExecutorRouter` 是只负责选择的应用服务。它接收 `RouteRequest`、
`CapabilityRequirement` 和显式 `ExecutorRoutingConstraints`，只读取已持久化的
Organization/Profile/Assignment、ExecutorRegistry、ResourceSpace/Policy 和 Mission
事实；它不启动 Adapter、WorkflowEngine 或 Runtime，也不按产品/模型品牌分支。

成本、延迟、并发容量和运行时 Policy eligibility 通过注入的
`ExecutorRoutingFacts.Provider` 提供。旧六参数构造器保留无界请求的兼容行为；一旦
请求声明成本、延迟或并发约束，缺少遥测 facts 就拒绝，不把缺失事实伪造成成本 0、
无限容量或策略允许。需要硬门禁的 composition 应显式注入 provider。

## 硬约束与排序

候选先按以下顺序拒绝：Assignment 有效期和人工首选范围、注册存在性、健康状态
（只有 `AVAILABLE`）、协议 schema/version、注册级治理等级与 capability descriptor、
运行时 Policy eligibility、成本上限、延迟上限、并发容量。资源/Policy 的组织、
Mission/Profile binding 和 operation 关系在候选筛选前统一验证，缺失即拒绝。

剩余候选按稳定规则排序：

1. Assignment `priority`（主执行者约定为较低的显式 priority，备用者为较高值）；
2. `costUnits`；
3. latency tier；
4. executorId；
5. assignmentId。

没有兼容候选时返回 `BLOCKED_NO_EXECUTOR`，不查全局 Registry、不启动内置 Agent，
并保留所有候选的拒绝 reason code。人工选择备用 Executor 只缩小候选集，仍执行
同一组硬约束。

## 解释和替换不变量

`ExecutorRouteExplanation`/`ExecutorCandidateExplanation` 是稳定 DTO，包含：

- SHA-256 派生的稳定 `decisionId`；
- `RULES_VERSION=executor-router.v2`；
- 每个 assignment 的 priority、非敏感运行时 facts、`ELIGIBLE`/`REJECTED` 和
  reason codes；
- `RouteDecision` 中的已选 Assignment、AgentInstance、AssignmentLease 和
  PolicyLease。

相同 routing input 在本进程重试返回相同 decision/explanation；同一命令的
idempotency key 还绑定 constraints 和人工 preference。已有有效 Lease 的节点返回
`NODE_LEASE_ALREADY_ACTIVE`。被撤销/过期节点重新路由时，如果复用旧 Agent/Lease
身份则返回 `ROUTE_REPLACEMENT_IDENTITY_REUSED`；合法替换必须产生新的
AgentInstance/Lease，并在发布的 `AGENT_INSTANCE_STARTED` payload 中携带
`replacedDecisionId` 因果字段。旧 callback 仍按当前 node route、AgentInstance 和
Lease 身份校验。

显式约束下的缺失事实使用稳定的 `ROUTING_FACTS_UNAVAILABLE` reason code；注入的
facts provider 返回 `policyEligible=false` 时，策略拒绝也保留在候选解释中。

## 证据命令

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=ExecutorRouterP204Test,ExecutorRouterTest,ExecutorRouterArchitectureTest" test
mvn -DskipTests compile
git diff --check
```

`ExecutorRouterP204Test` 使用临时 SQLite 和确定性 Registry/Organization/Mission/
Resource/Policy fixture；facts provider、RecordingPublisher 和注册 Executor 只用于
离线测试，不替代生产 Runtime 或外部 Executor。它覆盖主/备用、成本、延迟、并发、
禁用/离线、协议/Capability schema、治理不足、策略拒绝、缺少 facts 的 fail-closed、
无候选、人工备用、幂等稳定解释以及注册状态变化时不静默替换。真实 Provider、跨进程
Runtime 遥测、持久化活动 Lease 恢复和自动恢复不在本工单内，继续标记 `NOT_PROVEN`。
