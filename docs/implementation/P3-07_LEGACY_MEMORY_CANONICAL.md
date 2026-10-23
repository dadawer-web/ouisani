# P3-07-LEGACY-MEMORY-CANONICAL-01

状态：PASS（单一旧入口切片；P3-07 全量旧 Memory 迁移仍未完成）
日期：2026-08-28

## 迁移边界

本切片只迁移 `MemoryManager#processMemorySyscall(String, MemoryPayload)`，即
`SyscallDispatcher#routeMemory` 的带 Agent 身份入口。服务器启动时由
`ControlPlaneGatewayComposition` 显式挂载 `LegacyMemoryCanonicalGateway`；没有挂载时保留旧
MemoryManager 兼容行为，挂载后不再回退到旧 provider。

| 操作 | canonical 边界 | 旧 provider 的职责 | 失败语义 |
|---|---|---|---|
| `store` | `MemoryGovernanceService.propose` 写入 RUN-scoped、CANDIDATE 元数据；稳定 memory/source ID | 仅保存正文的兼容 body connector | canonical context、Run、正文或 Evidence 任一失败均拒绝；canonical 拒绝后尝试删除正文补偿 |
| `retrieve` | 先由 `MemoryGovernanceService.list` 按 Organization/Run/Agent 校验可见元数据 | 在 canonical 元数据已证明可见后检索正文 | 缺少 canonical 记录时不触碰旧正文；正文读取失败拒绝 |
| `delete` | 尚未提供 canonical memory-id tombstone 命令 | 不允许调用旧的 namespace `clear` | `MEMORY_DELETE_REQUIRES_CANONICAL_MEMORY_ID`，无副作用 |

旧 provider 不再决定记录是否存在、是否跨组织可读或是否有权写入。它是通过构造器注入的
正文连接器，不是 canonical metadata fact source；旧 `AiosAppManager`、无 Agent 重载和其它
Memory/Chat/VersionedMemoryStore 入口没有在本切片内改动。

## 身份、作用域与来源

- 运行时从旧 IPC `MemoryAccessContext.current()` 提取签名 delegation token 的
  `childAgentId`、tenant 和 workflow；缺任一 Organization/Run/Agent，或 Agent 参数不匹配，
  直接 `MEMORY_CANONICAL_CONTEXT_REQUIRED`。
- 显式应用上下文要求 `agentInstanceId == principalId`，并且 Run 在 durable
  `control_plane_runs` 中属于该 Organization；跨 Organization/未知 Run 在正文写入前拒绝。
- 每次 `store` 的 canonical record 使用 `MemoryScope.RUN`、`subjectId=runId`、
  `createdByAgentInstanceId=agentInstanceId`、非空稳定 `sourceRefs` 和正文 `contentRef`。
  正文与原始 query/content 不写入 Evidence summary；summary 只保留 content digest。
- `EvidenceRepository.findByMemoryRef(organizationId, runId, memoryId)` 是受作用域保护的
  反查入口。测试从 Evidence 的 `memoryRefId` 找回 canonical MemoryRecord，再核对
  `sourceRefs`，并验证错误 Organization 查询返回空集。

## 实际证据

命令（均在 `E:\ouisani\neuron-java`，通过 `D:\JDKS\bin` 置于 PATH 首位）：

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -DskipTests compile
mvn "-Dtest=LegacyMemoryCanonicalGatewayTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test
```

结果：

- `mvn -DskipTests compile`：BUILD SUCCESS，Java 21 编译 1077 个 main source files。
- 组合回归：20 tests，0 failure，0 error，0 skipped，BUILD SUCCESS（2026-08-28T22:41:24+08:00）。
- `LegacyMemoryCanonicalGatewayTest`：4 tests，覆盖无 canonical context、canonical 写入、
  读取前元数据证明、重复 store、删除 fail-closed、跨 Organization/未知 Run 和
  Evidence → Memory → sourceRefs 反查。
- `MemoryGovernanceServiceTest`：8 tests，保持既有 scope/lifecycle/provenance 回归。
- `SqliteMemoryProviderTest`：2 tests，保持旧正文 provider 的临时 SQLite 回归。
- `ControlPlaneMemoryRoutesTest`：1 test，证明当前 canonical Memory HTTP 路由仍可启动并正常
  停止；本切片未把 HTTP 路由改成第二套 Memory 生命周期。
- `SideEffectArchitectureTest`：3 tests，精确 allowlist 与当前源码一致；P3-08 的
  `EvidenceReplayService#exportInternal` 已补入既有明确 entry，不使用包级通配。
- `DefaultProfileSideEffectArchitectureTest`：2 tests，默认产品副作用旁路数为 0。
- `git diff --check`：无输出。

测试使用临时 SQLite、固定 Clock 和内存中的正文 fake；没有公网、真实 LLM 或真实外部
Memory Provider。服务器组成在实际产品中连接显式选定的旧 provider 正文实现；这不是外部
Provider 的生产 Conformance 证明。

## 未解决项

以下仍属于后续原子工单，不能由本切片外推为 PASS：

- `MemoryManager#processMemorySyscall(MemoryPayload)` 无身份重载、`AiosAppManager`、旧
  Chat/Memory/VersionedMemoryStore 及其它 Memory 读写入口的全量 canonical 迁移；
- canonical body connector 与 metadata 的跨存储事务/进程崩溃补偿，目前只有拒绝后的 best-effort
  body remove，未宣称 exactly-once；
- canonical delete/tombstone 的旧 query→memory-id 迁移；
- 真实外部向量索引、真实 Provider 和跨进程 evidence/event ledger 证明。
