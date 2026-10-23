# P3-02-LEGACY-MCP-CALLER-01：McpTool 调用方 Ledger 迁移

状态：`PASS`（仅限 `com.ouisani.aios.core.tool.McpTool#call`；P3-02 Epic 仍为 `PARTIAL`）
日期：2026-08-27（Asia/Shanghai）

## 精确范围

本切片选择旧 `McpTool#call`。它原先从全局 `McpClientRegistry` 查找服务器并调用
`callTool`；现在只接受构造时固定的 `server → GovernedMcpHttpTransport` 绑定和
`ToolContext` 中显式的 `McpToolExecutionContext`。默认构造器没有绑定，直接 fail-closed。
`DynamicMcpTool#call`、`McpClientRegistry#callTool` 以及其它 MCP/Process/Remote 入口不在
本切片；`DynamicMcpTool#call` 和 `SyscallDispatcher#executeMcpTool` 的后续独立迁移见
`P3-02_LEGACY_DYNAMIC_MCP_CALLER.md` 与 `P3-02_LEGACY_SYSCALL_MCP_CALLER.md`。

## 实际实现

- `McpTool#call` 不再访问全局 Registry；缺少 canonical Action/Delegation/Evidence
  context 或固定服务器绑定时，返回稳定拒绝码且不发送 HTTP。
- 新增不可变 `McpToolExecutionContext`，携带 ActionEnvelope、PermissionChecker、
  Delegation ActionContext 和完整 Evidence context；`ToolContext` 保留旧构造器并支持
  显式注入。
- `McpTool` 使用注入的 `GovernedMcpHttpTransport` 生成 action-bound JSON-RPC `tools/call`。
  facade 继续负责 ActionGate、digest 二次校验、同一 Durable Action Ledger 和 Evidence
  结果写回；MCP payload 不进入 Ledger/Evidence 正文。
- 同一 action 重复调用只发送一次 POST，完成结果可由 Ledger replay；Action → Evidence
  反查校验组织、Run、Executor、Delegation、Policy 和 Result 引用。
- P0-04 架构护栏仅移除已真实迁移的 `McpTool.java#call`，其它精确 MCP 旁路保持清单。

## 可复制证据

执行目录：`E:\ouisani\neuron-java`。测试只使用临时 SQLite 和本地 JVM loopback HTTP
stub，不访问公网或真实 MCP Provider。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn '-Dtest=GovernedMcpHttpTransportTest' test
# 2026-08-27T23:18:26+08:00：10 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,GovernedModalRestExecutorTest,ModalRestExecutorTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-27T23:26:08+08:00：53 tests，0 failure/error/skipped，BUILD SUCCESS

mvn -DskipTests compile
# 2026-08-27T23:26:50+08:00：BUILD SUCCESS；Java 21

git diff --check
# no output
```

调用方测试覆盖：无 canonical context、无固定服务器绑定、成功调用、重复调用、
Action→Evidence 反查；HTTP POST 计数在拒绝路径为 0，重复成功路径为 1。

## 未收口项

旧 `McpClientRegistry#callTool` 和其它副作用入口仍未逐入口迁移；
它们不因本切片而获得默认放行。真实外部 MCP、跨 JVM exactly-once、
人工 IN_DOUBT reconciler、自动恢复及其它 Process/Remote/Browser 叶子仍为
`NOT_PROVEN`。P3-02 Epic 仍为 `PARTIAL`。
