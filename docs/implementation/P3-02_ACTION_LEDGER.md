# P3-02 Durable Action Ledger

状态：`PARTIAL`（Durable Action Ledger 与 GovernedToolExecutor 注入切片完成；P3-01 Epic 尚未收口，旧 legacy facade 仍未全部接入）
日期：2026-08-27

## 已实现边界

- 新增 `core.controlplane.domain.action.ActionRecord`，与旧的
  `core.action.ActionRecord` 分离。旧模型继续承担 Undo/快照兼容职责；新模型保存
  `actionId`、`idempotencyKey`、`actionDigest`、组织/Run/Node/Agent/Executor/Delegation/
  Policy/Approval 引用、工具/Capability、目标、状态、attempt、时间、结果引用/摘要、
  错误和 CAS version。
- 新增追加式 v34 `action_ledger` migration。唯一作用域是
  `(organization_id, run_id, idempotency_key)`，`action_id` 全局唯一；不保存原始 ToolInput、
  大对象或 Throwable 正文。
- `ActionLedgerRepository#claim` 在 SQLite 事务内用唯一约束原子领取；只有插入成功的
  owner 进入 `EXECUTING`。相同 key + digest 返回 `REPLAY`/`IN_FLIGHT`，digest/context
  不一致返回结构化冲突。
- 新仓库实例启动时把上一 owner 遗留的 `EXECUTING` 标为 `IN_DOUBT`。该状态没有自动重试
  路径；完成、失败和 IN_DOUBT 转换均使用 owner/version/组织/Run CAS。
- `GovernedToolExecutor` 增加注入构造器。使用 Durable Ledger 的路径固定为：Gate/审批与
  二次 digest → durable claim → 固定 Tool leaf → complete/fail/IN_DOUBT → audit。工具异常
  和结果落盘失败按副作用可能已发生处理，不自动重跑。
- `ControlPlaneGatewayComposition` 持有一个与控制平面 SQLite 相同的 Ledger 实例，供
  当前 composition 注入；旧无参数/兼容构造器保留，但不被宣称为跨重启 durable。
- Ledger 摘要经过脱敏并限制长度；GovernedToolExecutor 不将 ToolOutput 正文作为事实源，
  只写有界摘要和 `ledger-result:<actionId>` 引用。

## 可复制验证

执行目录：`E:\ouisani\neuron-java`。以下命令使用显式 Java 21；测试只使用临时 SQLite、
Fake Tool 和本地 JVM，不访问公网、真实 LLM 或真实 Provider。

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn '-Dtest=ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest' test
# Tests run: 11, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T17:11:43+08:00

mvn '-Dtest=ActionGateTest,GovernedToolExecutorTest,GovernedFileBackendTest,GovernedShellBoundaryTest,GovernedVfsWriteBoundaryTest,QueryEngineOnActingBoundaryTest,QueryEngineRiskPartitionTest,ActionLedgerRepositoryTest,GovernedToolExecutorDurableLedgerTest' test
# Tests run: 48, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T17:12:04+08:00

mvn '-Dtest=LocalAlphaHeterogeneousE2ETest,BuiltinQueryAgentAdapterTest' test
# Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-27T17:12:38+08:00

mvn -DskipTests compile
# BUILD SUCCESS; 2026-08-27T17:14:18+08:00

git diff --check
# no output
```

## 未收口项

- `GovernedModalRestExecutor` 的精确 Modal REST 叶子已经接入 Durable Ledger，详见
  `P3-02_LEGACY_TOOL_PIPELINE.md`；`ToolExecutionPipeline`、旧 SDK/研究工具、
  `ToolForgeService` 和其它 legacy 副作用入口仍使用兼容构造器，需按入口单独迁移。
- Durable result reference 当前是 Ledger-owned reference；真实大对象 Artifact connector、
  Tool Reconciler 和人工 IN_DOUBT 结算流程不在本切片。
- 本切片的重启证据通过两个独立 repository composition 观察 SQLite 状态；没有宣称完整
  生产多 JVM/多节点副作用 exactly-once。P3-01-C/D、跨进程运行时和自动恢复仍为
  `NOT_PROVEN`。

## 后续精确叶子切片

- `P3-02-LEGACY-MCP-HTTP-LEAF-01` 已将 `McpHttpTransport#send` 的 `tools/call` POST
  接入 `GovernedMcpHttpTransport` 与同一 Durable Ledger，并加入旧直发 fail-closed、跨重启
  replay、`IN_DOUBT` 和 Action→Evidence 反查测试；详见
  `P3-02_LEGACY_MCP_HTTP_LEAF.md`。
- MCP Stdio/Process、Browser、A2A 和其它 Remote 入口仍需各自的精确迁移；`SubAgent` 的
  旧技能入口仍未治理，不得用本切片的 Registry 测试代替全产品治理证明。
- `P3-02-LEGACY-MCP-CALLER-01` 已将 `McpTool#call` 改为固定 server→`GovernedMcpHttpTransport`
  绑定；默认无绑定时 fail-closed，并由 `McpToolExecutionContext` 显式携带 Action、Delegation
  和 Evidence 事实。该切片的 10 个调用方/叶子回归与组合门禁已通过，详见
  `P3-02_LEGACY_MCP_CALLER.md`。
- `P3-02-LEGACY-MCP-CALLER-02` 已将 `DynamicMcpTool#call` 改为固定
  `GovernedMcpHttpTransport` 绑定；默认构造或缺少 canonical context 时 fail-closed，并复用
  同一 Action Ledger、digest 二次校验和 Action→Evidence 反查。该切片的调用方回归与组合
  门禁已通过，详见 `P3-02_LEGACY_DYNAMIC_MCP_CALLER.md`。
- `P3-02-LEGACY-MCP-CALLER-03` 已将 `SyscallDispatcher#executeMcpTool` 改为固定
  server→`GovernedMcpHttpTransport` 绑定；旧两参数 MCP syscall 无 canonical context 时
  fail-closed，新显式重载复用同一 Action Ledger、digest 二次校验和 Action→Evidence 反查。
  详见 `P3-02_LEGACY_SYSCALL_MCP_CALLER.md`。
- `P3-02-LEGACY-MCP-CALLER-04` 已将 `McpClientRegistry#callTool` 改为固定
  server→`GovernedMcpHttpTransport` 绑定；旧三参数 API 在缺少 canonical context 时
  fail-closed，带 context 的调用复用同一 Action Ledger、digest 二次校验和 Action→Evidence
  反查，不再从 Registry client/connection 或旧 stub 回退。详见
  `P3-02_LEGACY_MCP_REGISTRY_CALLER.md`。
- `P3-02-LEGACY-MCP-CALLER-05` 已将 `SubAgent#executeSingleSkill` 改为显式注入的
  `SubAgentSkillExecutionPort`；canonical workflow 可按 node 注入
  `GovernedSubAgentSkillExecutor`，旧构造器缺少 context 时 fail-closed。MCP skill 只使用
  固定 server→facade 绑定，并复用同一 Action Ledger、digest 和 Action→Evidence 反查。
  详见 `P3-02_LEGACY_SUBAGENT_MCP_CALLER.md`。
