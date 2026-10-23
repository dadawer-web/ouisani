# P3-02-LEGACY-MCP-HTTP-LEAF-01：MCP HTTP tools/call Durable Ledger 迁移

状态：`PASS`（仅限本文件列出的一个精确 MCP HTTP 叶子；P3-02 Epic 仍为 `PARTIAL`）
日期：2026-08-27（Asia/Shanghai）

## 精确范围

本切片选择 `com.ouisani.aios.core.mcp.McpHttpTransport#send` 中的 JSON-RPC
`tools/call` POST。`initialize`、`notifications/initialized` 和 `tools/list` 等连接/发现
控制消息保留兼容；旧 `tools/call` 直发路径改为 fail-closed。没有迁移
`McpClientRegistry` 或其它 MCP 调用方，也没有迁移 Stdio、Process、Browser 或其它
Remote 叶子；`McpTool#call` 与 `DynamicMcpTool#call` 的固定 facade 迁移分别见调用方
切片文档。

## 实际实现

- `McpHttpTransport#send` 校验 JSON-RPC method；旧工具调用返回结构化 IOException，
  不发送 HTTP POST。原始 MCP 请求、响应正文、SSE data、Session ID 和 URL 不再写入本切片
  的发送日志。
- 新增 `GovernedMcpHttpTransport`。它固定一个 `McpHttpTransport` 与一个固定 Tool，执行顺序
  为身份/委派 → 固定 Tool → ActionGate/Policy → durable claim → 二次 digest →
  `sendGoverned` → Ledger complete/fail/IN_DOUBT → Evidence result。
- 同一 `organizationId/runId/idempotencyKey` 且 digest/context 相同的已完成 MCP action
  在新 repository/wrapper 组合中 replay；不会重复 POST 或再次消费 Delegation budget。
  digest、身份、Executor、Policy、Delegation、Action 或作用域变化均拒绝。
- 网络异常按副作用可能已经发生处理为 `IN_DOUBT`，不提供自动重试。
- `AdapterExecutionEvidenceRepository#findExecutionEvidenceByAction` 被用于反查
  Route/Action/Result，并校验组织、Run、Agent、Executor、Delegation、Policy 和 Action
  引用一致性。MCP payload 只进入 digest，Ledger/Evidence 只保存有界摘要和引用。

## 可复制证据

执行目录：`E:\ouisani\neuron-java`。命令显式使用 Java 21；测试只使用临时 SQLite 和
本地 JVM loopback HTTP stub，不访问公网或真实 MCP Provider。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn '-Dtest=GovernedMcpHttpTransportTest' test
# 2026-08-27T22:46:00+08:00：7 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-27T22:56:25+08:00：50 tests，0 failure/error/skipped，BUILD SUCCESS

mvn -DskipTests compile
# 2026-08-27T22:56:41+08:00：BUILD SUCCESS

git diff --check
# no output
```

回归断言包括：旧直发零 POST、缺少委派/证据零 POST、策略拒绝零 POST、digest 变化零
POST、同一 action 只产生一次 POST、跨重启完成结果 replay、重启后 `EXECUTING` 转
`IN_DOUBT` 且零 POST，以及 Action → Evidence 反查完整 lineage。

## 未收口项

`McpClientRegistry#callTool` 及其它 MCP/Process/Remote 入口仍未逐入口接入 canonical
context 与 facade；本切片之后，`McpTool#call` 和 `DynamicMcpTool#call` 已在独立调用方
工单中接入固定 `GovernedMcpHttpTransport`，详见 `P3-02_LEGACY_MCP_CALLER.md` 与
`P3-02_LEGACY_DYNAMIC_MCP_CALLER.md`。真实外部 MCP、
跨 JVM exactly-once、人工 IN_DOUBT reconciler、自动恢复和其它副作用叶子仍为
`NOT_PROVEN`。
