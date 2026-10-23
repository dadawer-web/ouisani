# P3-02-LEGACY-MCP-CALLER-04：McpClientRegistry callTool Ledger 迁移

状态：`PASS`（仅限 `com.ouisani.aios.core.mcp.McpClientRegistry#callTool`；P3-02 Epic 仍为 `PARTIAL`）

日期：2026-08-28（Asia/Shanghai）

## 精确范围

本切片选择旧 `McpClientRegistry#callTool`。旧实现会从全局 `clients` 查找
`McpClient`，直接请求 `tools/call`，找不到 client 时还会返回旧的
`status=dispatched` stub。现在 Registry 只保留发现/连接和兼容查询职责；副作用调用
必须使用调用方显式提供的 `McpToolExecutionContext`，并从构造/组合时固定的
`server → GovernedMcpHttpTransport` 绑定中执行。

公共三参数 `callTool(serverName, toolName, args)` 保持源码兼容，但没有 canonical
context 时稳定返回 `MCP_GOVERNANCE_CONTEXT_REQUIRED`。它不读取 client、connection，
也不返回旧 stub。四参数重载不从当前 Run、线程、单例或展示名称猜身份；目标必须精确为
`mcp://{serverName}/{toolName}`，绑定缺失、作用域不符、digest 变化或治理拒绝均在
真实 MCP 客户端调用前结束。

## 实际实现

- `McpClient#serverName()` 提供稳定的构造期 server binding；新增
  `McpClientRegistry(boolean autoDiscover)` 只供同包测试建立无自动发现 Registry，生产
  singleton 的自动发现行为保持兼容。
- `McpClientRegistry#configureGovernedMcpCallBindings` 对 binding key、facade 和固定
  server 做校验后复制发布；call 阶段不再从 `clients`/`connections` 选择执行器。
- Registry 将结构化参数通过 `McpTool.toJsonRpcMessage` 绑定到 actionId，再委托
  `GovernedMcpHttpTransport`。该 facade 使用同一 `ActionGate`、委派链、digest 二次校验、
  Durable Action Ledger、`IN_DOUBT` 语义和 `AdapterExecutionEvidenceRepository`。
- `GovernedMcpHttpTransport` 对 JSON-RPC shape、server binding 和精确 target/tool 做
  fail-closed 校验；固定 `McpClient` 只是 facade 内的执行器，Registry 不能越过治理边界
  直接 request。
- 日志和兼容错误只输出稳定 reason code 或有限状态，不输出 MCP 参数、响应正文或凭据。

## 测试与证据

执行目录：`E:\ouisani\neuron-java`。测试使用临时 SQLite、固定 Clock、本地 loopback
HTTP stub 和匿名 `McpClient` 响应替身；没有公网或真实外部 MCP Provider 请求。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Maven JVM: Java 21.0.9，runtime: D:\JDKS

mvn '-Dtest=GovernedMcpHttpTransportTest' test
# 2026-08-28T08:07:40+08:00：22 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=SideEffectArchitectureTest' test
# 2026-08-28T08:09:48+08:00：3 tests，0 failure/error/skipped，BUILD SUCCESS
# MCP_TOOL_CALL 仍为 1/1（SubAgent）；NETWORK_WRITE 为 59/115；总 inventory 218/343

mvn '-Dtest=GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-28T08:08:46+08:00：65 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-DskipTests' compile
# 2026-08-28T08:09:14+08:00：BUILD SUCCESS；Java 21

git diff --check
# no output
```

Registry 专项断言包括：

1. 旧三参数入口无 canonical context 时 0 次 MCP 调用；
2. 没有固定 server binding 时拒绝，不回退 Registry client/connection/stub；
3. 跨 server、跨 tool canonical target 和参数 digest 变化均在 transport 前拒绝；
4. 固定 `McpClient` 成功返回结构化结果，重复相同 action 只有 1 次 client call；
5. 同一临时 SQLite 中 Action Ledger 为 `COMPLETED`，Action→Evidence 反查包含
   Executor、Delegation、PolicyDecision、Action 和 Result 引用。

`McpClient` 测试替身只替代远端响应，不替代生产治理实现；固定 client 的真实调用仍位于
`GovernedMcpHttpTransport` 的 Tool leaf 之后。`SideEffectArchitectureTest` 新增的
allowlist 项精确到 `GovernedMcpHttpTransport.java#call`，它是已治理固定 leaf，不是
旁路；旧 `SubAgent#executeSingleSkill` 仍保留为唯一 MCP_TOOL_CALL 未迁移项。

## 未收口项

真实外部 MCP、MCP Stdio/Process、`SubAgent#executeSingleSkill`、Browser、其它 Remote/
A2A/旧副作用入口、跨 JVM exactly-once、人工 `IN_DOUBT` reconciler、自动恢复和 P3-02
全量治理仍为 `NOT_PROVEN`。本切片不改变这些入口的行为，也不宣称 P3-02 Epic 或阶段 3
出口完成。
