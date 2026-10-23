# P3-02-LEGACY-MCP-CALLER-02：DynamicMcpTool 调用方 Ledger 迁移

状态：`PASS`（仅限 `com.ouisani.aios.core.tool.DynamicMcpTool#call`；P3-02 Epic 仍为 `PARTIAL`）
日期：2026-08-27（Asia/Shanghai）

## 精确范围

本切片选择旧 `DynamicMcpTool#call`。它原先在调用阶段从全局
`McpClientRegistry` 查找服务器并直接执行 `callTool`；现在只接受构造时固定的
`GovernedMcpHttpTransport` 和 `ToolContext` 中显式的 `McpToolExecutionContext`。
旧四参数构造器保留兼容，但不绑定 facade，调用时直接 fail-closed。

`McpClientRegistry#callTool`、SubAgent 及其它 MCP/Process/Remote 入口不在本切片；它们仍由
P0-04 精确 allowlist 保护。`SyscallDispatcher#executeMcpTool` 的后续独立迁移见
`P3-02_LEGACY_SYSCALL_MCP_CALLER.md`。

## 实际实现

- `DynamicMcpTool#call` 不再访问全局 Registry。缺少 canonical Action/Delegation/Evidence
  context 或固定 `GovernedMcpHttpTransport` 时返回稳定拒绝码，且不发送 HTTP。
- 新增的五参数构造器固定单个 dynamic tool 的 server/tool 身份；调用时只把受 schema
  约束的参数对象转换为 action-bound JSON-RPC `tools/call`，不会让输入改变服务器或工具。
- 真实执行统一委托给已存在的 `GovernedMcpHttpTransport`，继续复用 ActionGate、委派链、
  digest 二次校验、Durable Action Ledger、`IN_DOUBT` 语义和 Evidence 结果写回。
- 重复调用只发送一次 HTTP POST；Evidence 反查验证 Organization、Run、Executor、
  Delegation、PolicyDecision、Action 和 Result 引用。日志只记录稳定 reason code/class，
  不输出 MCP 参数、响应或凭据正文。
- P0-04 架构护栏移除精确 `DynamicMcpTool.java#call` 一项；没有扩大通配符，剩余 MCP
  旁路为 `SubAgent#executeSingleSkill`；`SyscallDispatcher#executeMcpTool` 已在后续
  `P3-02-LEGACY-MCP-CALLER-03` 切片中完成迁移。

## 可复制证据

执行目录：`E:\ouisani\neuron-java`。测试只使用临时 SQLite 与本地 JVM loopback HTTP
stub，不访问公网或真实 MCP Provider。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn '-Dtest=GovernedMcpHttpTransportTest' test
# 2026-08-27T23:37:42+08:00：13 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=SideEffectArchitectureTest' test
# 2026-08-27T23:40:16+08:00：3 tests，0 failure/error/skipped，BUILD SUCCESS；
# MCP_TOOL_CALL 精确旁路从 3/3 下降为 2/2，总清单为 218 个 entry、343 次直接点

git diff --check
# no output（本切片相关文件）
```

调用方测试覆盖：无 canonical context、无固定 facade、注入 facade 成功、重复调用只发
一次 POST，以及 Action→Evidence 反查；拒绝路径 HTTP POST 计数为 0。

## 未收口项

旧 `McpClientRegistry#callTool`、SubAgent 和其它
副作用入口仍未逐入口迁移；默认构造器因 fail-closed 可能使未完成 composition 的旧
Dynamic MCP 工具不可执行，这属于安全降级，不是默认放行。真实外部 MCP、跨 JVM
exactly-once、人工 `IN_DOUBT` reconciler、自动恢复及其它 Process/Remote/Browser 叶子
仍为 `NOT_PROVEN`。`SyscallDispatcher#executeMcpTool` 的迁移记录见
`P3-02_LEGACY_SYSCALL_MCP_CALLER.md`。P3-02 Epic 仍为 `PARTIAL`。
