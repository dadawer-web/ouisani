# P3-16 — Run recovery external-status query port

状态：PASS（只读、不确定结果边界；阶段 3 仍未整体验收）  
日期：2026-08-26

## 目的

为已经持久化的 Adapter dispatch 增加一个显式、一次性的外部状态观测边界。该切片不启动
Adapter、不重放动作、不改变 Run/Lease/Approval/Evidence，也不创建后台轮询器。它只允许调用方
主动查询一个已知的 `organizationId/runId/dispatchId/resumeLeaseId/executorId/idempotencyKey`
作用域。

## 契约

`RunExternalStatusPort` 是应用层 port，输入 `StatusQuery`，输出带完整身份绑定的
`StatusResult`：

- `CONFIRMED`/`FAILED` 表示外部明确观测到的结果，不能携带错误码；
- `UNKNOWN`/`REJECTED` 必须携带稳定错误码，不能被解释成成功；
- 结果必须回显并匹配 organization、run、dispatch、resume lease、executor；
- 状态 DTO 只有稳定枚举和时间戳，不序列化异常正文或 Secret。

`ManualExternalStatusQueryService` 在调用 port 前校验持久 dispatch、幂等键和重启失效事实。
任何不匹配或已被 `PROCESS_RESTART` 失效的 Lease 都直接拒绝，且不触碰外部系统；port 异常或
空结果转为 `UNCERTAIN/UNKNOWN`。每次服务调用最多调用 port 一次，没有重试、线程、定时器或
自动恢复。查询本身不写 SQLite，因此不会伪造结果或覆盖待确认 dispatch。

## 测试证据

```text
cd E:\ouisani\neuron-java
$env:Path='D:\JDKS\bin;'+$env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest,RunControlRouteArchitectureTest,RunControlRouteTest' test
```

2026-08-26 15:13:25 +08:00：22 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。

测试使用临时 SQLite、离线 dispatch fixture 和内存 Fake port，仅证明应用边界；不证明真实外部
Executor、网络超时实现、跨进程 exactly-once 或自动恢复。覆盖：异常/超时语义的 UNKNOWN、单次
调用无隐式重试、伪造 Executor 身份拒绝、正常确认观测、dispatch 持久事实不变，以及既有重启
Lease 失效和 API 架构回归。

```text
mvn -DskipTests compile
git diff --check
```

以上命令在本切片代码完成后应作为收口校验；真实 Provider、跨进程状态轮询、限流/断流适配和
自动恢复仍为 `NOT_PROVEN`，不能以本 port 的 Fake 测试替代。

