# P3-02-LEGACY-MCP-CALLER-05：SubAgent 单技能 MCP 调用迁移

状态：`PASS`（仅限 `com.ouisani.aios.user.apps.omnifactory.SubAgent#executeSingleSkill`；P3-02 Epic 仍为 `PARTIAL`）

日期：2026-08-28（Asia/Shanghai）

## 精确范围

本切片只迁移 `SubAgent#executeSingleSkill`。旧实现通过
`AiosSdk.callTool` 进入 `SyscallDispatcher`，执行阶段无法证明固定 Tool、canonical
Action、委派链和 Evidence 事实。现在 SubAgent 只依赖显式注入的
`SubAgentSkillExecutionPort`；旧构造器使用 fail-closed port，缺少治理上下文时不会
触达 MCP。

`GovernedSubAgentSkillExecutor` 是本切片的 MCP 实现，只接受稳定的
`mcp.<server>.<tool>` skill 名称，并使用构造时固定的
`server → GovernedMcpHttpTransport` 绑定。该 facade 继续统一执行 ActionGate、委派链、
action digest 二次校验、Durable Action Ledger、`IN_DOUBT` 和
`AdapterExecutionEvidenceRepository` 写回；SubAgent 不再读取 `McpClientRegistry` 或
调用 `AiosSdk.callTool`。

## canonical 注入边界

`WorkflowEnginePort.CanonicalExecutionContext` 增加可选的逐 node
`SubAgentSkillExecutionPort` 映射。缺少映射时由 `skillExecutorFor(nodeId)` 返回拒绝
实现；因此一个不完整的旧 Workflow context 不能静默降级到旧 SDK。映射必须同时拥有
对应的 handoff grant，避免把执行端口与 Run/Node 作用域分离。

非 MCP 的旧 `sub:<skill>` 实现没有被本切片伪装成已治理；如需支持，必须另建一个固定
ToolSet + GovernedToolExecutor 的端口，并单独测试/移除相应 allowlist。

## 测试与证据

执行目录：`E:\ouisani\neuron-java`。测试使用临时 SQLite、固定时间、loopback HTTP
stub 和本地 `WorkflowNode/WorkflowContext`；没有公网、真实 MCP Provider 或真实 LLM。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Maven JVM: Java 21.0.9，runtime: D:\JDKS

mvn '-Dtest=SubAgentMcpExecutionTest' test
# 2026-08-28T14:11:47+08:00：5 tests，0 failure/error/skipped，BUILD SUCCESS

mvn '-Dtest=SubAgentMcpExecutionTest,GovernedMcpHttpTransportTest,McpToolDefParseTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest,ActionGateTest,SideEffectArchitectureTest' test
# 2026-08-28T14:19:01+08:00：54 tests，0 failure/error/skipped，BUILD SUCCESS
# 架构 inventory 的 MCP_TOOL_CALL 为 none；其它历史 PROCESS/NETWORK/FILE 点仍按精确清单保留

mvn -DskipTests compile
# 2026-08-28T14:07:11+08:00：BUILD SUCCESS

git diff --check
# no output
```

回归覆盖：

1. 默认/缺少 canonical context 的 SubAgent 在 HTTP 前拒绝；副作用计数为 0；
2. 参数变化在 MCP 前被 action digest 拒绝；
3. 伪造 SubAgent agentId 在 MCP 前被拒绝；
4. 相同 action 两次调用只产生一次 loopback MCP POST；
5. Action Ledger 为 `COMPLETED`，并可按 organization/run/action 反查 Executor、
   AgentInstance、Delegation、PolicyDecision、Action 和 Result；
6. 重建 Ledger/facade 后已完成 action replay，不产生第二次 MCP POST。

测试替身只替代远端 MCP 响应和网络环境；固定 transport、ActionGate、委派验证、Ledger
claim 与 Evidence 写回是真实产品代码。

## 未解决风险

真实外部 MCP、MCP Stdio/Process、其它 Browser/Remote/A2A/Process 副作用入口、跨 JVM
exactly-once、人工 `IN_DOUBT` reconciler、完整 P3-01/P3-04 恢复仍为 `NOT_PROVEN`。
本切片将 `MCP_TOOL_CALL` 旁路清零，不代表其它 `NETWORK_WRITE` 叶子或全产品 Action
已全部治理；P3-02 Epic 仍为 `PARTIAL`。
