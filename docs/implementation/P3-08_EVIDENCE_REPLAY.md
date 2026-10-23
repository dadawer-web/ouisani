# P3-08 Evidence Replay、Artifact 血缘与导出

状态：PASS（本工单的本地确定性实现与验证）；不代表阶段 3 或 P3-02/P3-04/P3-07 Epic 全部通过。

## 实现边界

`EvidenceReplayService` 是一个只读的 Run-scoped application service。它从既有
SQLite repositories 聚合 Run/Plan/Organization 版本、Timeline、身份链、RouteDecision、
Delegation、PolicyDecision、Approval、Action Ledger、Adapter execution facts、结构化
AgentMessage、Run Memory 引用、Artifact metadata 和 Evidence lineage；没有第二套事实表，
也不调用 LLM、Tool、Adapter、EventBus publisher、网络或外部服务。

Timeline 在读取时按 `eventId` 去重，冲突和 sequence 缺口形成显式 `Gap`，不生成占位事件。
Bundle 是不可变 DTO，使用固定字段顺序生成 `sha256:` checksum；`hasValidChecksum` 可在
消费侧重新验证。Artifact 正文不在 SQLite，只有在调用方显式注入只读
`ArtifactContentReader` 时才进行字节 digest 校验；读取器不可用或失败会显示
`ARTIFACT_CONTENT_UNVERIFIED`/读取失败 gap。

导出包含稳定 `manifest.json` 和 `contents/` 下的 Artifact 内容或引用文件。导出内容只允许
受支持的文本 media type，并通过 `EvidenceSanitizer` 脱敏；默认不携带 PRIVATE Memory，
manifest 明示 `privateMemory=REDACTED`。每次导出记录 organization、run、operator、scope、
manifest digest 和 item count 到 `evidence_export_audit`。输出目录被规范化并限制在调用方目录内。

## API 与前端

- `GET /api/v1/runs/{runId}/evidence/replay`（`/evidence/bundle` 为同一只读兼容别名）。
- `POST /api/v1/runs/{runId}/evidence/export`，要求 `Idempotency-Key`，只返回脱敏 manifest/file
  描述并记录审计；服务端不会接受客户端指定的任意写入路径。
- `EvidenceReplayPanel` 挂载在既有 Run Control 页面，展示版本、身份关联、按 sequence 的
  因果 Timeline、校验状态、缺口和 Artifact metadata。Artifact 正文不在页面加载；代码 Diff
  仅由现有 metadata renderer 标识为 patch renderer，不增加第二套内容存储或执行路径。

## Migration 与文件

- v42 `evidence_replay_facts`：为 `artifact_metadata` 增加可空 `resource_space_id`/
  `retention_policy`，并建立 `evidence_export_audit`；不修改已发布 migration，不移动旧数据。
- `ArtifactMetadata` 保留旧构造器，旧 Artifact API DTO 保持兼容；新 Adapter result 写回
  ResourceSpace 引用，历史缺失值在 Replay 中标为 gap。
- 后端：`EvidenceReplayService`、`ArtifactContentReader`、`EvidenceReplayMigrations`、
  `ArtifactMetadataRepository`、`AdapterExecutionEvidenceRepository`、
  `DelegationLeaseRepository`、`ControlPlaneApiV1AdvancedRoutes`、
  `ControlPlaneGatewayComposition`、`AdapterExecutionService`。
- 前端：`src/lib/evidenceReplay.ts`、`src/components/EvidenceReplayPanel.tsx`、Run Control
  的增量挂载及对应 Vitest 测试。

## 本次证据

以下命令均使用 `D:\JDKS\bin` 置于当前 PowerShell PATH 首位；数据库和文件均由 JUnit
`@TempDir` 创建，不访问公网、真实 LLM、真实 Provider 或用户数据：

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -DskipTests compile
# BUILD SUCCESS；Java 21；2026-08-28

mvn "-Dtest=EvidenceReplayServiceTest,ApprovalEvidenceRouteTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest" test
# Tests run: 8, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 其中 ApprovalEvidenceRouteTest 使用临时 Javalin 端口实际验证 replay=200、export=201。
```

`EvidenceReplayServiceTest` 的 5 个测试覆盖：临时 SQLite 重启后一致 checksum、跨组织拒绝、
eventId 去重/冲突/sequence gap、脱敏稳定导出与导出审计、Artifact 篡改 digest gap。
`ApprovalEvidenceRouteTest` 还验证 HTTP 端点的认证/作用域边界、稳定 bundle digest 和
`REDACTED` 输出。`ControlPlaneApiV1AdvancedRoutesArchitectureTest` 确认路由不直接启动
线程、数据库或工具。

```powershell
cd E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run test:run
# Test Files 20 passed；Tests 46 passed；exit 0
npm run build
# vite build 成功；exit 0

cd E:\ouisani
git diff --check
# 无输出
```

## 未证明项

本工单不把 Fake/loopback 测试替身提升为真实 Provider 或跨进程 exactly-once 证据。真实
Artifact Connector、真实外部 MCP/HTTP、完整 Checkpoint/Resume、自动恢复、跨 JVM Ledger
协调、剩余 legacy 副作用入口和前端真实浏览器截图仍按既有阶段账本标记
`NOT_PROVEN`；Replay 对没有注入内容读取器的历史 VERIFIED Artifact 会诚实显示正文未重放
校验的 gap，而不是宣称字节级验证完成。
