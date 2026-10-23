# P3-14 Restart Lease Invalidation API

状态：`PASS`（只读 Lease 失效关系 API 局部切片；阶段 3 尚未验收）

日期：2026-08-26

## 已完成

- `RunResumeLeaseQueryService` 作为唯一新查询边界读取 Run、Resume Lease 和 v29
  `run_resume_lease_invalidations`；结果同时给出 Run 状态、Resume Lease、Assignment Lease、
  旧 Assignment Lease、AgentInstance、Authorization 和失效原因。
- 新增 `GET /api/v1/runs/{runId}/resume-leases`。路由只做会话认证、组织作用域校验、查询和
  稳定 DTO 映射；不存在 Run 返回 404，跨组织查询返回 403，不启动线程、不调用 Adapter、不
  改变 Lease/Approval/Run 状态。
- API 不暴露参数正文、Secret、数据库对象或 Throwable；失效理由只来自已持久化事实。
- 重启失效与 API 查询共享同一 SQLite 数据库，不以“当前 Run”全局变量、进程内缓存或
  ThreadLocal 作为事实来源。

## 证据

```text
cd E:\\ouisani\\neuron-java
$env:Path = 'D:\\JDKS\\bin;' + $env:Path
mvn '-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest,RunResumeLeaseConsumptionServiceTest' test
# 19 tests, 0 failures/errors/skipped; BUILD SUCCESS
# 2026-08-26T14:58:21+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21 module-path compile
# 2026-08-26T14:59:08+08:00

git diff --check
# clean
```

测试覆盖 API 未知 Run 的会话/404 处理、路由无执行入口、DTO 脱敏约束，以及重启后真实
`REVOKED` Lease/v29 失效事实的查询关系。使用临时 SQLite、固定时钟和离线测试身份；未访问
公网、真实 LLM、外部 Provider 或用户运行数据。

## 未解决范围

- API 是只读观察边界，不提供 Resume、ACK、重试、自动恢复或副作用重放。
- 跨进程 exactly-once、外部 status/poll、真实 Provider 限流/失联、成本/预算上报、完整
  Checkpoint/Resume、P0-11 剩余旁路和 Legacy 生命周期全量迁移仍为 `NOT_PROVEN`。

## 下一步

`P3-15-RESTART-APPROVAL-LEASE-CROSSCHECK-01`：为控制台查询补一个只读的 Approval/Lease
交叉校验结果，明确旧 Approval 在重启后不可消费；不得创建第二套 Approval 生命周期或接入
自动恢复。
