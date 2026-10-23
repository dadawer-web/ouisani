# P3-07-LEGACY-MEMORY-AIOSAPP-ENTRY-01

状态：PASS（仅完成 `AiosAppManager` 的精确启动注入边界；P3-07 全量旧 Memory 入口仍为 PARTIAL）

## 范围

本切片只处理 `AiosAppManager#wirePrimaryMemoryStore`。旧入口会把
`MemoryManager.currentProvider()` 包装为进程级 `VersionedMemoryStore`，而
`MemoryViewerRoutes` 没有 organization/Run/delegation 参数，因此该投影不能在
canonical 控制平面中继续作为事实源。

## 实现

- `MemoryManager#configureCanonicalGateway` 现在是同步的显式 composition 边界。
  挂载 canonical gateway 时撤销旧 `VersionedMemoryStore` primary 引用；只清理
  进程内引用，不删除旧 provider 的数据。
- `MemoryManager#isCanonicalGatewayMounted` 为旧启动兼容层提供只读状态。
- `AiosAppManager#wirePrimaryMemoryStore` 在 canonical gateway 已挂载时稳定拒绝
  重装无作用域 primary，并输出 `CANONICAL_SCOPE_REQUIRED` 弃用/拒绝告警。
- 无 canonical gateway 的旧/experimental 启动仍保留原 source-compatible 注入，
  供尚未迁移的兼容调用方使用；这不是默认 canonical 产品路径。

## 证据

`LegacyMemoryCanonicalGatewayTest#appManagerBootstrapCannotReinstallUnscopedPrimaryAfterCanonicalMount`
覆盖真实启动顺序：先创建旧 primary，再挂载 canonical gateway，随后调用
`AiosAppManager.configure`；断言 primary 保持为空、旧 MemoryViewer 端点返回 503，
不会重新建立无作用域旁路。测试随后通过 `MemoryManager` 的 canonical 入口写入，
按 organization/Run 反查到唯一 Evidence，并确认其他 organization 查询为 0。

同一测试类的其它回归覆盖：缺 canonical context、跨 organization/未知 Run、旧
body provider 零调用、重复写入幂等和 `EvidenceRepository#findByMemoryRef` 来源反查。

## 验证

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=LegacyMemoryCanonicalGatewayTest,AiosAppManagerMemoryWiringTest" test
mvn -DskipTests compile
git diff --check
```

2026-08-28 23:12:27 +08:00：组合套件 26 tests，0 failure/error/skipped，BUILD
SUCCESS；2026-08-28 23:11:54 +08:00 的 `mvn -DskipTests compile` 也为 BUILD
SUCCESS，均使用 Java 21。目标代码未访问公网、真实 Provider 或用户数据；测试使用
临时 SQLite/固定时钟/本地内存 body fixture。

## 未解决项

`MemoryViewerRoutes`、`VersionedMemoryStore`、Chat/SharedMemoryManager 以及其它
旧 Memory 入口尚未全部迁移；canonical body connector 与 metadata 的跨存储原子
提交、真实 vector/external Provider、跨 JVM exactly-once、delete/tombstone 和
跨进程 Event/Evidence ledger 仍为 `NOT_PROVEN`。本切片不宣称 P3-07 Epic 或阶段
3 出口完成。
