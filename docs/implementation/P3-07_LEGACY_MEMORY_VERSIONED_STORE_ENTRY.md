# P3-07-LEGACY-MEMORY-VERSIONED-STORE-ENTRY-01

状态：PASS（精确迁移 `MemoryLifecycleRuntime#recall`；P3-07 全量旧 Memory 入口仍为 PARTIAL）

## 范围

本切片只迁移旧 `MemoryLifecycleRuntime#recall` 的 VersionedMemoryStore 读取入口。旧的无
composition 兼容路径仍保留，但 canonical composition 挂载后不再由 recall 初始化或读取
进程级 `VersionedMemoryStore`。

## 实现

- 新增注入式 `LegacyVersionedMemoryStoreRecallGateway`。它从当前 IPC 身份和签名
  delegation token 解析 Agent、Organization、Run 与 `memory:read` 能力；缺失、伪造、跨
  Organization、跨 Run 或不支持的 loadout 一律 DENY。
- 先验证 SQLite 中 Run 的 Organization 归属，再通过 `MemoryGovernanceService` 查询同
  Run 的 canonical metadata。正文仍只保留 `contentRef`/摘要，不把旧 provider 当作事实源。
- 只有存在相同 Organization + Run + `memoryId` 的 `EvidenceRepository` 反查记录时，
  canonical metadata 才会投影为旧 `MemoryRecallHook.RecallResult`；无反查记录被过滤，
  不能进入 prompt 上下文。
- `ControlPlaneGatewayComposition` 显式拥有并挂载该 gateway，`SyscallServer` 在组合
  启动时装配，关闭时按拥有者卸载；没有新增全局 Registry。`MemoryLifecycleRuntime` 的
  `shutdown` 同时清理该 composition hook，避免测试/重启残留。
- 投影上下文有固定记录数/字符上限、控制字符清理、XML 字符转义和 `EvidenceSanitizer`
  脱敏；仅说明为低信任 canonical metadata，不把摘要当作指令或已验证正文。

## 证据

`LegacyVersionedMemoryStoreRecallGatewayTest` 使用临时 SQLite、固定 Clock、本地 index
替身和一个会抛错的旧 `MemoryProvider`：

1. 有 Evidence 的 canonical memory 可按 Run 读取；没有反向 Evidence 的 metadata 不会
   出现在 recall 结果或上下文中。
2. canonical gateway 挂载后 `MemoryLifecycleRuntime#recall` 返回 canonical 投影；旧
   throwing provider 未被触达，也不会新建旧 VMS pipeline。
3. 缺少当前身份、错误 Organization 或错误 Run 均 fail-closed。
4. Evidence 反查使用同一 Organization + Run 条件，不能用兄弟 Run/组织的引用越界。

## 验证

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=LegacyVersionedMemoryStoreRecallGatewayTest" test
mvn -DskipTests compile
git diff --check
```

2026-08-29 08:04:11 +08:00：定向测试运行 2 tests，0 failure/error/skipped，BUILD
SUCCESS；08:06:48 的 `mvn -DskipTests compile` 与 08:07:23 的组合回归均使用 Java 21；
组合回归运行 33 tests，0 failure/error/skipped，BUILD SUCCESS。测试过程使用临时 SQLite、
固定 Clock 和本地替身，无公网、真实 LLM、真实外部 Provider 或用户数据。

## 未解决项

`VersionedMemoryStore` 的旧 capture pipeline、`MemoryViewerRoutes`、
`SharedMemoryManager`、无 composition 兼容路径和其它旧 Memory 入口尚未全量迁移；canonical
metadata 与正文/向量 Provider 的跨存储原子性、真实外部 Provider、跨 JVM exactly-once、
canonical delete/tombstone 和跨进程 Event/Evidence ledger 仍为 `NOT_PROVEN`。本切片不宣称
P3-07 Epic 或阶段 3 出口完成。
