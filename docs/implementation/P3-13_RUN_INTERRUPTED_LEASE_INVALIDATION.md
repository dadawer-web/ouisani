# P3-13 Run Interrupted Lease Invalidation

状态：`PASS`（重启后旧 Resume/Assignment Lease 失效局部切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- 新增 v29 `run_resume_lease_invalidations` migration。它是追加事实表，保存旧 Resume
  Lease、替换 Assignment Lease、AgentInstance、Authorization、Organization/Run、原因和
  checksum；不修改已发布的 v1-v28 migration。
- `SqliteRunControlJournal.recoverAfterStartup()` 在同一 SQLite 事务内处理重启边界：对
  `SUBMITTED`/`RUNNING` Run 仍执行原有 `INTERRUPTED`/`PAUSED` 判定，并对所有非终态
  `ISSUED` Resume Lease 原子更新为 `REVOKED`，同时写入 v29 失效事实。重复启动不会重复
  写事实，也不会发放新 Lease。
- `RunResumeLeaseQueryService` 读取 Run、Resume Lease 和失效事实的同一持久源，展示
  `REVOKED`、`PROCESS_RESTART`、旧/新 Assignment Lease 身份及时间，不以当前进程状态推断
  可用性。
- Lease 签发幂等路径、一次性消费、Runtime callback boundary 和只读 Adapter bridge 都
  识别失效事实；旧回调、旧消费请求和旧 Resume admission 返回结构化拒绝，不调用 Adapter，
  不产生副作用。
- Lease 与失效事实均校验 SHA-256 checksum；查询和错误不包含参数正文或 Secret。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
# 15 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:52:39+08:00

mvn '-Dtest=RunResumeAuthorizationServiceTest,RunResumeLeaseServiceTest,RunResumeLeaseConsumptionServiceTest,SqliteMigrationRunnerTest,ControlPlaneEventTest,ControlPlaneEventArchitectureTest,CleanLocalStartupTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,RunControlRouteArchitectureTest' test
# 47 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:54:27+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:54:44+08:00

git diff --check
# clean
# 2026-08-26T14:54:44+08:00
```

新增回归覆盖：重启前 Lease 为 `ISSUED`；重启后 Lease 为可校验的 `REVOKED`，v29 事实为
`ISSUED -> REVOKED` 且原因为 `PROCESS_RESTART`；Run 为 `INTERRUPTED`；重复启动只保留一条
失效事实；旧消费、callback 和 Runtime admission 均拒绝；跨边界查询能恢复相同关系。
测试使用临时 SQLite、固定身份和本地 Fake/测试 Adapter；未访问公网、真实 LLM 或用户数据。

## 未解决范围

- 这是进程边界的失效与观察闭环，不是自动恢复；没有新 Lease 自动签发、Adapter 自动重试、
  status/poll、Checkpoint/Resume 完整编排或跨进程 exactly-once。
- 真实 Provider 的限流/失联恢复、真实成本/预算上报、P0-11 剩余副作用旁路、Legacy
  Mission/Policy/Approval/AgentMailbox 全量 canonical 迁移仍为 `NOT_PROVEN`。
- 已消费 Lease 的历史 Result 不被重写；其副作用确认仍遵循现有 `IN_DOUBT` 处置边界。

## 下一步

`P3-14-RESTART-LEASE-INVALIDATION-API-01`：若需要控制台展示，增加只读的稳定 Lease
失效查询 DTO/API 与跨组织测试；不得在该切片接入自动恢复或副作用重放。
