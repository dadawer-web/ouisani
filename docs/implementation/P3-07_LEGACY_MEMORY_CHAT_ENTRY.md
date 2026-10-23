# P3-07-LEGACY-MEMORY-CHAT-ENTRY-01

状态：PASS（仅完成 `ChatRoutes` 的精确 canonical Memory 读写切片；P3-07 全量旧
Memory 入口仍为 PARTIAL）

## 范围

本切片只迁移旧 `ChatRoutes` 的回合记忆入口：原来的
`MemoryLifecycleRuntime.recall(...)` 和 `turnCompleted/turnFailed(...)` 在带控制平面
组合的 Chat 路径中不再执行。对话解析、LLM 流式输出和 SSE 生命周期保持原样。

没有控制平面组合的旧 `ChatRoutes.attachTo(Javalin)` 重载仍保留给明确的旧实验嵌入；
它不是 canonical 产品 composition，也不能影响带 canonical service 的分支。

## 实现

- 新增 `CanonicalChatMemoryService`，要求显式 organization、Run、authenticated
  principal、AgentInstance 和服务端 turn id；缺失、非法或 Run/organization 不匹配时
  返回结构化 DENY，不读取旧全局 `VersionedMemoryStore`。
- Chat 回合成功/失败只写 canonical `MemoryGovernanceService` 的 RUN-scoped candidate
  metadata。正文通过 `contentRef` 表示，摘要只保存 user/assistant digest、长度和
  状态，不把对话正文或 Throwable 写入 SQLite。
- 同一 organization + Run + turn 的 memory/evidence ID 稳定；重复回合返回
  `IDEMPOTENT`，Evidence 写入失败返回 `EVIDENCE_GAP`，不宣称完整捕获。
- 每个 Chat memory capture 写 `memoryRefId`、sourceRef、principal 和 AgentInstance
  摘要到唯一 `EvidenceRepository`；可按 organization + Run + memoryId 反查，其他
  组织或兄弟 Run 不可读取。
- `AppGateway` 只有在拥有 `ControlPlaneGatewayComposition` 时给 Chat 注入 canonical
  Memory/Evidence service；旧无组合重载仍为兼容路径。没有新增全局 Registry 或第二套
  Memory 生命周期。

## 证据

`CanonicalChatMemoryServiceTest` 覆盖：

1. 缺 canonical context 时不创建 metadata，也不触达 content provider；
2. 成功 Chat turn 的 canonical metadata、Evidence `memoryRefId`、principal/source
   反查和相同 turn 幂等；
3. 兄弟 Run 与错误 organization 的读取隔离；
4. 失败回合只保存 digest metadata，Evidence 不含异常正文。

`ChatMemoryCanonicalBoundaryTest` 检查 `ChatRoutes` 的 canonical 分支调用新服务、
`AppGateway` 传入 composition-owned service，并删除无作用域
`MemoryLifecycleRuntime.recallContext` 入口。

## 验证

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=CanonicalChatMemoryServiceTest,ChatMemoryCanonicalBoundaryTest" test
mvn -DskipTests compile
git diff --check
```

2026-08-28 23:38:24 +08:00：定向 `CanonicalChatMemoryServiceTest,ChatMemoryCanonicalBoundaryTest`
执行 5 tests，0 failure/error/skipped，BUILD SUCCESS；23:39:21 +08:00：与既有
Memory/架构回归组合执行 31 tests，0 failure/error/skipped，BUILD SUCCESS；23:39:39
+08:00：`mvn -DskipTests compile` BUILD SUCCESS。所有测试使用临时 SQLite、固定
Clock、计数型本地 connector，无公网、真实 LLM 或外部 Memory Provider。

## 未解决项

旧 `MemoryLifecycleRuntime`、`VersionedMemoryStore`、`MemoryViewerRoutes`、
`SharedMemoryManager` 和无 composition 的 Chat 兼容路径尚未全量迁移；默认
`ReferenceMemoryContentProvider` 不提供正文读取，真实正文/向量 Provider、跨进程
exactly-once 和跨存储原子提交仍为 `NOT_PROVEN`。本切片不宣称 P3-07 Epic 或阶段 3
出口完成。
