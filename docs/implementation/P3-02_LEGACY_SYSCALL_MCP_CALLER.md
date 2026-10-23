# P3-02-LEGACY-MCP-CALLER-03：SyscallDispatcher MCP 调用方 Ledger 迁移

状态：`PASS`（仅限 `com.ouisani.aios.core.syscall.SyscallDispatcher#executeMcpTool`；P3-02 Epic 仍为 `PARTIAL`）
日期：2026-08-28（Asia/Shanghai）

## 精确范围

本切片选择旧 `SyscallDispatcher#executeMcpTool`。旧实现按
`McpClientRegistry` 查找 server 并直接调用 `callTool`；现在 MCP syscall 只能通过显式
请求作用域的 `McpToolExecutionContext` 和构造时固定的
`server → GovernedMcpHttpTransport` 绑定执行。

公共两参数 `SyscallDispatcher#execute(agentId, request)` 保持源码兼容，但 MCP 请求没有
canonical context 时在 Registry/HTTP 访问前返回稳定拒绝码。新三参数重载只把 context
作为本次请求输入，不从当前 Run、线程、单例或展示名称猜测身份、委派、Policy 或 Evidence。
空绑定表用于明确禁用尚未完成 composition 的旧路径。

`McpClientRegistry#callTool`、SubAgent、其它 MCP/Process/Remote 入口不在本切片；它们仍由
P0-04 精确 allowlist 或各自迁移工单保护。

## 实际实现

- `SyscallDispatcher#executeMcpTool` 解析固定 `mcp.{server}.{tool}` 形式，并拒绝空名称、
  缺少 canonical context 或缺少固定 facade；不再读取 `McpClientRegistry`。
- Dispatcher 用固定的 `McpTool.toJsonRpcMessage` 生成 action-bound JSON-RPC 消息，再调用
  `GovernedMcpHttpTransport`。因此真实 POST 仍位于既有唯一治理边界之后：ActionGate/审批、
  委派链、二次 digest、Durable Action Ledger、真实 MCP leaf 和 Evidence 结果写回。
- Dispatcher 的兼容调用不会自动补造 Organization/Run/Agent/Delegation/Policy；旧调用
  因缺 context 拒绝，而不是获得隐式放行。
- 日志只输出稳定 reason code、工具名/键集合或异常 class；MCP 参数正文、响应正文和凭据
  不写入本入口的拒绝日志。

## 可复制证据

执行目录：`E:\ouisani\neuron-java`。测试只使用临时 SQLite 和本地 JVM loopback HTTP
stub，不访问公网或真实 MCP Provider。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn '-Dtest=GovernedMcpHttpTransportTest' test
# 2026-08-28T00:18:21+08:00：17 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=SideEffectArchitectureTest' test
# 2026-08-28T00:20:21+08:00：3 tests，0 failure/error/skipped，BUILD SUCCESS；
# MCP_TOOL_CALL 精确旁路从 2/2 下降为 1/1，总清单为 217 个 entry、342 次直接点

mvn '-Dtest=GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-28T00:31:37+08:00：60 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-DskipTests' compile
# 2026-08-28T00:14:25+08:00：BUILD SUCCESS；Java 21

git diff --check
# no output（本切片相关文件）
```

调用方测试覆盖：无 canonical context、固定 server 未绑定、伪造 agent 的拒绝路径均为
0 HTTP POST；注入 context 的两次相同 Syscall 只产生 1 次 HTTP POST，并通过 Action→Evidence
反查验证 Organization、Run、AgentInstance、Executor、Delegation、PolicyDecision、Action
和 Result 引用。`SideEffectArchitectureTest` 仍验证扫描器不读取 `target/vendor`，并验证
临时旁路 fixture 会失败。

## 未收口项

旧 `McpClientRegistry#callTool`、SubAgent、其它 MCP/Process/Remote/Browser 入口仍未逐入口
接入同一 facade；本切片只删除了 `SyscallDispatcher#executeMcpTool` 这一精确 allowlist 项。
真实外部 MCP、跨 JVM exactly-once、人工 `IN_DOUBT` reconciler、自动恢复和 P3-02 全量治理
仍为 `NOT_PROVEN`，因此 P3-02 Epic 仍为 `PARTIAL`。
