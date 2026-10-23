# P3-17 — HTTP external-status port

状态：PASS（本地 HTTP 适配器局部切片；阶段 3 仍未整体验收）  
日期：2026-08-26

## 实现边界

新增 `HttpExternalStatusPort`，实现 P3-16 的 `RunExternalStatusPort`。它只查询
`POST /runs/{runId}/status`，请求体携带 schema、Organization/Run/dispatch/Lease/Executor
身份和幂等键；凭据来自 `SecretRef`，只放在 `Authorization` header，不进入 URL、请求体、
状态 DTO 或异常文本。端点拒绝 query、fragment、userinfo 和非 HTTP(S) 地址。

适配器固定连接超时、单请求读取超时、总任务超时和最多 3 次重试。只有 408、429、5xx 和
传输失败进入有限重试；401/403 直接返回 `REJECTED`。线程中断返回 `UNKNOWN`，总超时、空/畸形
响应、schema 不兼容和状态约束错误都保持 `UNKNOWN`，不被转换成成功。响应中的五组身份和
`schemaVersion` 在适配器边界校验，伪造身份返回稳定的作用域拒绝。该类没有 scheduler、后台
线程、状态写入或动作重放；实际恢复决策仍由上层人工/后续应用服务处理。

## 离线测试证据

```text
cd E:\ouisani\neuron-java
$env:Path='D:\JDKS\bin;'+$env:Path
mvn '-Dtest=HttpExternalStatusPortTest,RunResumeLeaseConsumptionServiceTest' test
```

2026-08-26 15:20:55 +08:00：24 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。
测试只使用 JDK `com.sun.net.httpserver.HttpServer` 绑定 `127.0.0.1`，无公网请求、无真实
Provider、无真实凭据；Fake resolver 仅用于把 SecretRef 转为本地 stub 的 header 值。

覆盖确认回写格式、重复幂等键透传、有限重试、401、伪造 Executor、畸形响应、连接/读取/总
超时和显式线程中断。与 P3-16 服务组合的恢复 Lease、dispatch 持久事实及 API 架构回归同时
通过；测试替身不构成跨进程 exactly-once、真实外部 Executor 或自动恢复证明。

