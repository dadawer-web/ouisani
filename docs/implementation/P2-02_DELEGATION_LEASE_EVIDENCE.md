# P2-02 Delegation Lease 依赖闭环证据

日期：2026-08-24（Asia/Shanghai）

状态：`PASS`（canonical control-plane Action Gate 范围）。

## 已验证不变量

- `DelegationLeaseService` 持久化 root/child lease，并校验父链存在、无环、Organization/Run/AgentInstance 一致。
- 子 Capability、Resource Scope、预算和 TTL 只能收窄；父级撤销/过期会使全部后代失效。
- 恢复后的旧 ACTIVE lease 在新 Service 构造时被撤销，必须重新签发，不自动继续。
- 注入 `DelegationLeaseService` 的 `ActionGate`/`GovernedToolExecutor` 在执行前校验完整链，在允许后原子消费祖先预算，并把 `DelegationChainSummary` 写入 Gate/Audit 结果。
- 缺失、伪造、跨 Run/Organization、Capability/Resource 扩大、预算/TTL 越界、环和过期路径的危险动作执行计数均为 0。

## 可复制复验

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test
# Tests run: 15, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# Finished at: 2026-08-24T15:02:46+08:00
```

P2-01 OrganizationVersion、P2-03 AgentMessage 和 P2-04 ExecutorRouter 的依赖回归也在本轮通过；P2-05/P2-06 使用的 canonical control-plane 边界因此可复验。

## 范围声明

旧 QueryEngine/legacy facade 保留兼容构造器；它们不是本工单的 canonical DelegationLease 证明，后续迁移仍必须逐入口补齐显式 ActionContext。该边界不扩大新控制面权限，也不把旧路径标记为 GOVERNED。
