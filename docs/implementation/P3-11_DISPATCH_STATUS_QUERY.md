# P3-11 Dispatch Status Query

状态：`PASS`（待确认 dispatch 只读查询切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- `RunResumeDispatchQueryService` 以 Organization/Run 为强制作用域，只读组合
  `RunResumeAdapterDispatchRepository`、`RunResumeAdapterDispatchResolutionRepository` 和
  `EvidenceRepository` 的持久事实。
- 默认查询只返回尚未 ACK 的 dispatch；`DISPATCHED` 保留为待外部确认，已经人工标记的项以
  `IN_DOUBT` 返回。`includeAcknowledged=true` 仅用于明确读取历史 ACK，不开放任何写操作。
- 输出是稳定 metadata DTO：包含 dispatch/result/lease/checkpoint/node/agent/executor/adapter、
  digest、时间、处置和 evidence 状态；不包含参数正文、凭据、idempotency key 或 Throwable。
- Evidence 通过实际持久 EvidenceRecord 反查。记录缺失时返回 `EVIDENCE_GAP` 与
  `EVIDENCE_NOT_FOUND`，不从派生字符串伪造 evidenceId；resolution 原因沿用既有脱敏边界。
- 新增只读路由 `/api/v1/runs/{runId}/resume-dispatches`，复用现有认证、Run 组织作用域、
  cursor 分页和统一错误响应；路由不调用 Adapter、不 ACK、不启动线程。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 14 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:29:53+08:00

mvn '-Dtest=RunResumeLeaseConsumptionServiceTest,RunControlRouteArchitectureTest' test
# 17 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:31:25+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,RunControlRouteArchitectureTest' test
# 46 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:32:17+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:32:48+08:00

git diff --check
# clean
```

测试使用临时 SQLite、真实 migration/repository/journal 和固定 Clock；没有公网、真实 LLM、
外部 HTTP、后台 worker 或用户运行数据。查询回归删除的 Evidence 仅属于临时测试库。

## 未解决范围

- 该接口只提供人工核对输入，不提供 status/poll、确认外部成功/失败、重试、自动恢复或副作用
  重放；`IN_DOUBT` 仍应阻止再次调用。
- 全部生产 Adapter 的跨进程幂等、限流/失联恢复、完整 Checkpoint/Resume、真实 Provider
  cost/budget、P0-11 剩余旁路和 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍为
  `NOT_PROVEN`。

## 下一步

`P3-12-RESTART-RECONCILIATION-READMODEL-01`：只验证重启后待确认 dispatch/resolution 查询
仍可按 Organization/Run 恢复读取，并把非终态 Run 与 dispatch 视图的 `INTERRUPTED`/`IN_DOUBT`
关系固定在只读 DTO；不接自动继续或外部重试。
