# P3-18 — explicit external-status query API

状态：PASS（API 接入局部切片；阶段 3 仍未整体验收）  
日期：2026-08-26

## API 边界

新增：

```text
POST /api/v1/runs/{runId}/resume-dispatches/{dispatchId}/status
```

请求必须通过现有 Session、Run/Organization 作用域校验，并提供 `Idempotency-Key`、
`resumeLeaseId` 和 `executorId`。路由只把稳定输入映射为
`ManualExternalStatusQueryService.QueryCommand`，不直接调用 Adapter、WorkflowEngine 或
Thread。未显式挂载 `RunExternalStatusPort` 时返回结构化
`EXTERNAL_STATUS_PORT_NOT_CONFIGURED`；Local Alpha 配置了 HTTP reference endpoint 时，
`LocalAdapterComposition` 同时挂载 P3-17 的 `HttpExternalStatusPort`。

响应使用 `ApiV1ExternalStatusDtos.Result`，只包含 outcome、稳定身份、状态、观测时间、错误码
和人工处理标记。`UNKNOWN` 始终要求人工处理；`REJECTED` 返回冲突状态，不被当作成功。查询
不写数据库，不消费 Lease，不改变 Approval/dispatch/Evidence，不触发重试或自动恢复。旧
`/api` 路由和其他控制面路径保持不变。

## 验证证据

```text
cd E:\ouisani\neuron-java
$env:Path='D:\JDKS\bin;'+$env:Path
mvn '-Dtest=RunControlRouteArchitectureTest,RunControlRouteTest,HttpExternalStatusPortTest,RunResumeLeaseConsumptionServiceTest' test
```

2026-08-26 15:29:37 +08:00：28 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。
其中包含 API 未知 Run/Session 的 fail-closed 回归、路由架构约束、HTTP status transport
（本机 stub）以及持久 Resume Lease/Approval/dispatch 重启边界。没有公网请求或真实 Provider
调用。

```text
mvn -DskipTests compile
git diff --check
```

编译与差异检查在本切片收口时通过。API 可配置挂载真实 port，但本轮没有声明真实外部服务
通过；跨进程 exactly-once、真实限流/失联策略、后台恢复、Checkpoint/Resume 完整闭环、真实
cost/budget、P0-11 剩余旁路及 Legacy Mission/Policy/Approval/AgentMailbox 全量迁移仍为
`NOT_PROVEN`。

