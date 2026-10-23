# P3-02-LEGACY-TOOL-PIPELINE-01：Modal REST 叶子 Durable Ledger 迁移

状态：`PASS`（仅限本文件列出的一个精确旧 Remote 叶子；P3-02 Epic 仍为 `PARTIAL`）
日期：2026-08-27（Asia/Shanghai）

## 精确范围

本切片选择旧 Remote 入口：

```text
com/ouisani/aios/core/remote/ModalRestExecutor.java#executeTransport
```

它只能从 `GovernedModalRestExecutor#ModalRestTool.call` 到达。公开的旧
`ModalRestExecutor#execute` 仍保留为兼容 facade，但因缺少 ActionEnvelope、身份、委派、
Policy、Approval、digest、幂等和 Evidence 上下文而 fail-closed，不发送 HTTP。
本切片没有批量迁移 Process、MCP、Browser、其它 Remote 或 `ToolExecutionPipeline`。

## 实际实现

- `GovernedModalRestExecutor` 的显式构造器注入同一 SQLite 的
  `ActionLedgerRepository`；旧四参数构造器也从注入的 Evidence repository 取得同一连接工厂，
  不再创建无 Ledger 的执行路径。
- Modal REST 固定 Tool 经过 `GovernedToolExecutor`。新进程在重新授权前先检查 Durable Ledger：
  已完成的相同 action/digest/context 只重放有限结果摘要，不重新消耗委派预算或发 HTTP；
  digest/context 冲突、`IN_DOUBT` 和未结算 `EXECUTING` 均结构化拒绝。
- `ActionLedgerRepository` 仍在真实副作用前原子 claim；完成结果写入不可变
  `ledger-result:<actionId>` 引用。进程重启遗留 claim 归为 `IN_DOUBT`，没有自动重试。
- `AdapterExecutionEvidenceRepository` 新增按 `actionId` 的 route/action/result 聚合反查，
  严格校验组织、Run、RouteDecision、AgentInstance、Executor、Delegation、PolicyDecision、
  Approval（适用时）、Action 和 Result 引用一致；缺少任一事实返回空结果，不生成伪造证据。
- 日志和结果摘要不包含 Modal token、完整 command 或响应正文。

## 可复制证据

执行目录：`E:\ouisani\neuron-java`。所有命令显式使用 Java 21：

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
mvn '-Dtest=GovernedModalRestExecutorTest' test
# 2026-08-27T21:58:53+08:00：7 tests，0 failure/error/skipped，BUILD SUCCESS

mvn -DskipTests compile
# 2026-08-27T22:05:27+08:00：BUILD SUCCESS（Maven JVM 21.0.9）

mvn '-Dtest=ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-27T21:59:49+08:00：35 tests，0 failure/error/skipped，BUILD SUCCESS
# 2026-08-27T22:07:22+08:00：同一套件最终复验 35 tests，0 failure/error/skipped，BUILD SUCCESS
```

测试使用 JDK loopback `HttpServer` 统计请求次数和临时 SQLite；没有公网、真实 Modal、真实
Provider 或用户数据。首个执行确实调用真实 HTTP transport，重启重放和 `IN_DOUBT` 测试均断言
请求计数不增加。

## 未收口项

此处的 `PASS` 不代表 P3-02 或产品全量副作用治理通过。旧
`ToolExecutionPipeline`、Process/Shell、MCP、Browser、A2A、其它 Remote、Artifact connector、
人工 `IN_DOUBT` 结算、真实多 JVM exactly-once 和自动恢复仍按入口清单保持
`NOT_PROVEN`/后续原子工单。`ModalRestExecutor#executeTransport` 仍是受治理固定 Tool 内的
真实传输叶子，不应从全局副作用清单中删除而冒充“所有 Remote 已治理”。
