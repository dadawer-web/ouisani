# P3-07 组织 Memory 治理

| 字段 | 结果 |
|---|---|
| taskId | P3-07 |
| 状态 | PASS：本工单的元数据治理闭环、SQLite 事实源、作用域/冲突/tombstone、Provider ports、canonical API/UI 和验收测试已完成；真实外部内容/向量 Provider 与旧 Memory 生命周期全量迁移单独标记 `NOT_PROVEN` |
| 日期 | 2026-08-28 |
| 数据库 migration | v41 `governed_memory_facts`，独立于已发布的 v1-v40 |

## 已实现

- `core.controlplane.domain.memory` 提供不可变 `MemoryRecord`、`MemoryScope`、`MemoryStatus`、`MemoryAccessContext`、`MemoryPolicyDecision`、`MemoryPolicyPort` 和 `MemoryResolutionTask`。
- `MemoryRecord` 固定 memoryId/version、organizationId、scope、owner/subject、sourceRefs、contentRef/summary、classification、creator、时间、状态、supersedes 和 confidence；正文和向量不进入领域对象或 SQLite。
- `MemoryMetadataRepository` 使用 P0-08 的 SQLite 连接、migration 和事务 helper，作为 canonical metadata fact source；每个版本使用 `(memory_id, version)` 主键，历史不覆盖。
- v41 创建 `governed_memory_records`、`memory_resolution_tasks` 和 `memory_governance_audit`，包含生命周期/有效期/引用约束、索引状态和 Provider 名称。既有 migration 未改写。
- `MemoryGovernanceService` 强制 Agent 写入为 `CANDIDATE`；显式 successor、Policy 批准晋升、冲突任务、过期、CAS tombstone、索引失败和审计写入均有明确结果。
- PRIVATE/ROLE/RUN/ORGANIZATION 读取先校验 organization，再校验 owner、role/run membership 或可信的显式 grant；跨组织即使带 grant 也拒绝。
- 冲突保留两条来源并创建 `MemoryResolutionTask`；冲突状态仍在列表可见，显式选择后创建新 ACTIVE 版本，不静默覆盖来源。
- 删除先写 `TOMBSTONE_INDEX_PENDING`；内容或索引删除失败时保留该状态和 `TOMBSTONE_INCOMPLETE` 审计，不返回完成。
- 内容存储和索引通过 `MemoryContentProvider`/`MemoryIndexProvider` 注入。默认 composition 使用 `ReferenceMemoryContentProvider` 与 `UnavailableMemoryIndexProvider`，因此不会伪造正文或向量索引成功。
- `/api/v1/organizations/{organizationId}/memories` 默认 `classification=chat`，仅序列化稳定 DTO、引用、摘要、Provider、计数、最近写入和 `indexState`；旧 `/api/memory/{agentId}` 仅保留为明确的 404 兼容回退。
- Memory HTTP 端点的主体来自已验证 Session/Bearer 身份；不信任浏览器提交的 `X-Principal-Id`、role/run/grant 头。`AuthManager.verifiedIdentity` 和 `LocalSessionManager.subject` 不暴露会话 token。
- `MemoryViewer` 增加 organization 输入，优先加载 canonical chat 查询；canonical 记录显示 scope/status/source/contentRef/index state，并禁用旧 projection 的原地编辑控件。

## 本次真实验证

所有 Maven 命令均在 PowerShell 显式把 `D:\JDKS\bin` 放在 PATH 首位后执行；没有访问公网、真实 LLM、真实向量库或外部 Provider。

```powershell
Set-Location E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -DskipTests compile
```

2026-08-28 17:41:00：编译 1073 个 Java 源文件，`BUILD SUCCESS`。

```powershell
mvn "-Dtest=MemoryGovernanceServiceTest,MemoryDomainArchitectureTest,ControlPlaneMemoryRoutesTest,ControlPlaneMemoryRoutesArchitectureTest,IncidentRepositoryTest,SqliteMigrationRunnerTest,SqliteMemoryProviderTest,AuthManagerTest,LocalSessionManagerTest,ControlPlaneApiV1RoutesArchitectureTest" test
```

2026-08-28 18:04:01：30 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。其中：

- `MemoryGovernanceServiceTest`：8 项，覆盖重启恢复、PRIVATE/ROLE/RUN/显式 grant、跨组织拒绝、Policy 晋升、冲突来源/解析、过期、索引写入/删除失败。
- `MemoryDomainArchitectureTest`：1 项，确认 memory domain/port 不依赖 network、Javalin、SQLite、QueryEngine、drivers。
- `ControlPlaneMemoryRoutesArchitectureTest`：1 项，确认 HTTP 层使用窄 CORS、验证主体和 reference DTO，不接受原始 content 或浏览器伪造的授权声明。
- `IncidentRepositoryTest`：4 项，验证新增 v41 不破坏既有 migration 升级断言。
- `SqliteMigrationRunnerTest`/`SqliteMemoryProviderTest`：8 项，使用 JUnit 临时目录；没有在源码树创建数据库。
- `AuthManagerTest`/`LocalSessionManagerTest`/路由架构测试：7 项，验证认证主体解析和 transport-only 约束。
- `ControlPlaneMemoryRoutesTest`：1 项，启动临时 local server，通过真实 HTTP 验证 canonical 写入/读取、Provider/index 状态、伪造 owner 拒绝和跨组织读取拒绝。

```powershell
Set-Location E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run test:run
npm run build
```

2026-08-28 17:52:08 开始的同一命令链全部退出 0；Vitest 19 files/44 tests 全部通过；Vite 6.4.3 build 成功。另有 `src/test/memoryStore.test.ts` 在 17:43:21 单独运行 1 file/1 test，验证 canonical chat URL、组织/主体作用域、Provider、sourceRefs/scope/status/indexState 与时间字段映射。

## 真实实现与测试替身

真实实现是 Java immutable domain、SQLite v41 metadata/repository/transaction boundary、Policy port、认证主体边界、canonical API DTO 和前端 canonical 查询/展示。测试替身只包括临时 SQLite、`RecordingContent`、`RecordingIndex`、故障注入 Index 以及显式 allow/deny `MemoryPolicyPort`；它们没有替代生产 Provider，也没有声称连接真实向量库或外部 Memory 服务。

## 未解决风险 / 影响范围

1. 默认 composition 的内容 Provider 只接受 reference，不挂载正文存储；默认索引 Provider 明确为 unavailable，写入后的 `indexState` 可为 `FAILED`，因此语义检索和索引清理仍是 `NOT_PROVEN`，不会冒充成功。
2. 旧 `VersionedMemoryStore`、`SqliteMemoryProvider`、`MemoryManager` 及旧 `/api/memory` 仍是兼容投影/旧生命周期；本工单没有全量迁移旧调用方，也没有双向长期双写保证。
3. 默认 `MemoryPolicyPort.denyAll()` 使默认组合中的晋升/删除 API fail-closed；测试中的 allow policy 仅用于验证应用服务契约，不能当作生产 Policy binding 证据。
4. HTTP 层暂未接入可信的角色、Run membership 和显式 grant claim provider；为避免伪造，浏览器头部声明会被忽略。PRIVATE owner 读取可用，ROLE/RUN/组织授权应由后续身份/Policy 应用服务注入可信 claims。
5. 本次没有运行真实外部 Provider、向量索引、跨进程 Memory service 或公网；这些状态为 `NOT_PROVEN`。

`git diff --check` 需在工作区根目录执行；本次新增测试/文档不包含 node_modules、dist、数据库、WAL、日志或用户 Memory 正文。
