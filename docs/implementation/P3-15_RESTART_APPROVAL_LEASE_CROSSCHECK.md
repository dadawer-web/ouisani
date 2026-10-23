# P3-15 Restart Approval/Lease Cross-check

状态：`PASS`（只读 Approval/Lease 资格交叉校验局部切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- `RunResumeLeaseQueryService` 现在同时读取 Lease、ApprovalRequest 和 PolicyDecisionRecord，
  输出 `approvalStatus`、`policyDecisionEffect`、`approvalCanConsume` 和结构化
  `approvalIneligibilityReason`。
- v29 `PROCESS_RESTART` Lease 失效事实优先于旧 Approval 行，因此在启动恢复与 Approval
  状态更新之间的短暂窗口内也不会显示为可消费；实际消费/Runtime callback/Adapter bridge
  仍复用同一 fail-closed 失效检查。
- 交叉校验只比较 Organization、Run、旧 AgentInstance、Delegation、Policy、Capability、
  ResourceSpace 和 Action digest；不把新 AgentInstance 当作旧 Approval 身份，也不暴露参数或
  Secret。
- `GET /api/v1/runs/{runId}/resume-leases` 已携带该稳定交叉结果，路由仍为只读。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest,RunControlRouteArchitectureTest,RunControlRouteTest' test
# 19 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T15:04:01+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:59:08+08:00（本轮变更由上述 Maven test 的 Java 21 testCompile 编译）

git diff --check
# clean
```

回归验证重启后 Lease 为 `REVOKED`、交叉结果为 `approvalCanConsume=false` 且理由为
`RESUME_LEASE_INVALIDATED_AFTER_RESTART`；旧消费、callback、Runtime admission 仍为拒绝，
重复启动不新增失效事实。测试使用临时 SQLite、固定测试身份和离线 Adapter fixture，未访问
公网或真实 Provider。

## 未解决范围

- 仍没有自动恢复、跨进程 exactly-once、外部 status/poll、真实 Provider 限流/失联恢复或
  完整 Checkpoint/Resume。
- 真实成本/预算、P0-11 剩余副作用旁路和 Legacy Mission/Policy/Approval/AgentMailbox
  全量 canonical 迁移仍为 `NOT_PROVEN`；阶段 3仍 `PARTIAL`。

## 下一步

`P3-16-RUN-RECOVERY-STATUS-POLL-PORT-01`：只冻结外部状态核对 port 与结果 DTO，先用本地
Fake/故障注入证明超时和不确定结果不会重试；不得接入后台自动恢复。
