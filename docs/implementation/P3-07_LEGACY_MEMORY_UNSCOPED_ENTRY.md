# P3-07-LEGACY-MEMORY-UNSCOPED-ENTRY-01

状态：PASS（仅迁移无 Agent 参数的一个 `MemoryManager` 入口；P3-07 全量旧 Memory 迁移仍为 PARTIAL）
日期：2026-08-28

## 精确入口与边界

本切片迁移 `MemoryManager#processMemorySyscall(MemoryPayload)`。它不再根据进程或
`default` namespace 猜造身份。`MemoryManager` 已挂载
`LegacyMemoryCanonicalGateway` 时，gateway 从当前 IPC 上下文解析 Agent、Organization
和 Run，并复用同一个 canonical Memory service、正文 connector、Evidence 记录和作用域检查。

活动 `SyscallServer` 组成在启动时显式挂载 gateway，因此该入口在产品组成中没有旧
`MemoryProvider` 回退。未挂载 gateway 的行为仅作为尚未接入组成的旧兼容 facade 保留，
不构成本切片的产品路径。

## 安全与事实源

- 无当前 IPC 上下文直接返回 `MEMORY_CANONICAL_CONTEXT_REQUIRED`，不触碰正文 provider。
- 只有 Agent/Organization 而缺少 Run 的上下文同样拒绝；未知 Run 或 Organization/Run
  不匹配在正文写入前返回 `MEMORY_RUN_SCOPE_INVALID`。
- 当前签名 delegation token 的 child Agent、tenant 和 workflow 是上下文的权威来源；
  不接受调用线程的默认 namespace。
- `store` 仍由 `MemoryGovernanceService.propose` 创建 RUN-scoped CANDIDATE metadata，
  稳定绑定 `memoryId`、`sourceRefs`、`contentRef`、creator Agent 和 content digest；旧
  `MemoryProvider` 只保存正文。
- 成功写入同步建立 `EvidenceRecord.memoryRefId`，其摘要只含安全的 source reference 和
  digest。`EvidenceRepository.findByMemoryRef(organizationId, runId, memoryId)` 可反查
  Evidence → canonical Memory → sourceRefs，错误 Organization 返回空集。
- 无 Agent 参数的 `delete` 仍返回 `MEMORY_DELETE_REQUIRES_CANONICAL_MEMORY_ID`，不调用
  旧的 namespace `clear`。

## 实际证据

命令均在 `E:\ouisani\neuron-java` 执行，并将 `D:\JDKS\bin` 置于 PATH 首位：

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=LegacyMemoryCanonicalGatewayTest" test
mvn "-Dtest=LegacyMemoryCanonicalGatewayTest,MemoryGovernanceServiceTest,SqliteMemoryProviderTest,ControlPlaneMemoryRoutesTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" test
mvn -DskipTests compile
git diff --check
```

结果：

- `LegacyMemoryCanonicalGatewayTest` 于 22:50:03 运行 5 tests，0 failure/error/skipped，
  BUILD SUCCESS；新增用例专门验证 no-agent overload 的无上下文、缺 Run、canonical store、
  Evidence 反查和 delete fail-closed。
- 组合回归于 22:50:46 运行 21 tests，0 failure/error/skipped，BUILD SUCCESS：gateway 5、
  Memory governance 8、旧 SQLite provider 2、临时控制平面路由 1、精确副作用护栏 3、
  默认 Profile 护栏 2。
- `mvn -DskipTests compile` 于 22:52:08 在 Java 21 下 BUILD SUCCESS；`git diff --check` 无输出。
- `DefaultProfileSideEffectArchitectureTest` 报告默认旁路数为 0；没有新增 allowlist 项。

测试使用临时 SQLite、固定 Clock、拒绝型 Policy/Index provider 和计数型内存正文 connector；
这些是离线故障注入替身，不是外部 Provider。生产代码仍使用实际注入的旧 `MemoryProvider`
作为正文 connector；本切片没有访问公网、真实 LLM 或真实外部 Memory Provider。

## 未解决项

- `AiosAppManager`、`ChatRoutes`、`VersionedMemoryStore`、`SharedMemoryManager` 及其它
  Memory 读写入口仍未全量迁移。
- 正文 connector 与 canonical metadata 的跨存储原子性、跨 JVM exactly-once、磁盘/连接
  中断后的补偿回滚仍为 `NOT_PROVEN`。
- canonical delete/tombstone、真实向量索引、外部 Memory Provider 和跨进程 Evidence/Event
  ledger 仍为 `NOT_PROVEN`。
