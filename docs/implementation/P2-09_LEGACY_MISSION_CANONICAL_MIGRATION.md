# P2-09 Legacy Mission canonical migration

日期：2026-08-25 15:23（Asia/Shanghai）  
状态：`PARTIAL`（一个单入口迁移切片已完成；全量 Legacy Mission/Policy/Approval/AgentMailbox 仍未完成）

## 本轮边界

本轮只处理 Legacy Mission 的一个明确边界：

1. `LegacyMissionRouteAdapter` 仍保留旧 `/api/missions` 的读取兼容，但所有 create/update/attach/knowledge/approval/complete 操作返回空结果，`resolveApproval` 返回 `false`。因此实验 profile 的旧路由不会再写 `.aios/missions.json`，也不会为了兼容旧 UI 继续 fail-open。
2. `LegacyMissionCanonicalImporter` 要求调用方显式提供稳定 Mission ID、Organization、ResourceSpace、PolicySet、PlanVersion、迁移操作者和旧 JSON 只读备份引用；目标和稳定 ID 不匹配时拒绝。
3. 导入通过 `MissionApplicationService` 写入 canonical `mission_specs`、不可变 `plan_versions`、确认状态以及同事务 Timeline/Outbox 事件。导入源进入事件 `traceId`/稳定 payload 字段，不把旧 Mission 的自然语言当作权限或执行上下文。
4. 新增 v20 `legacy_mission_migration` marker，只保存来源引用、canonical ID、操作者和时间；不复制、移动或删除旧 JSON。相同请求重试返回 `IDEMPOTENT`，冲突返回结构化 `CONFLICT`。

## 证据矩阵

| 断言 | 证据 | 结论 |
|---|---|---|
| 旧路由不再产生旧 JSON 写入 | `LegacyMissionRouteAdapterTest` 覆盖七类 mutation 和 `resolveApproval`，调用后 legacy 快照不变 | PASS（本切片） |
| 导入需要显式 canonical scope | `LegacyMissionCanonicalImporter.MigrationRequest` 校验 legacy/canonical/plan ID 一致；服务仍校验 Organization/Resource/Policy 关系 | PASS（本切片） |
| 目标变化不产生 canonical 写入 | `LegacyMissionCanonicalImporterTest.goalMismatchIsRejectedWithoutCanonicalWritesOrMarker` | PASS |
| 导入可重试且 marker 可重启读取 | `LegacyMissionCanonicalImporterTest.importsWithExplicitScopePersistsMarkerAndIsIdempotentAfterRestart` | PASS |
| 导入事件可追踪 | 测试查询 `timeline_events.trace_id = legacy-mission-import/migration-test`，create/plan/confirm 三条均命中；Outbox 数量未因重复请求增加 | PASS |
| 全产品 Legacy Mission 已消失 | `LegacyMissionGateway`、旧 MissionManager 兼容调用方仍存在，尚未全部委托 canonical importer | NOT PROVEN |
| 迁移动作已有 Action/Evidence 反查 | Mission 数据迁移本身没有受管 Tool Action；本轮以 Timeline/Outbox/marker 作为迁移审计事实，Action Evidence 反查留给下一条执行入口迁移 | NOT APPLICABLE / NEXT |

## 可复现命令

在 `E:\ouisani\neuron-java` 执行，使用显式 Java 21：

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=LegacyMissionRouteAdapterTest,LegacyMissionCanonicalImporterTest,LegacyMissionAdapterTest,MissionApplicationServiceTest,OrganizationApplicationServiceTest,LegacyControlPlaneApiAdapterTest' test
# Tests run: 15, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# Finished at: 2026-08-25T15:23:24+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Finished at: 2026-08-25T15:19:44+08:00

git diff --check
# 见本轮收尾输出；无 whitespace error
```

测试使用 JUnit `@TempDir`、临时 SQLite、临时旧 JSON 和固定 Clock；没有访问公网、真实 LLM、真实 Provider 或用户数据。SQLite、canonical service、migration runner 和 read-only adapter 是真实产品代码；`RecordingPublisher` 仅是发布结果的确定性测试替身。

## 尚未完成与下一入口

旧 `LegacyMissionGateway` 仍直接委托 `MissionManager`，所以本轮不能把 Legacy Mission 宣称为全量 canonical。下一张应迁移 Legacy Policy 的一个仍写旧事实入口，并先补默认拒绝、幂等、跨 Organization/Run 和已有 Approval/Evidence 反查测试；随后再处理 Legacy Approval 和 AgentMailbox/A2A 调用方。阶段 2出口仍保持 `FAIL/PARTIAL`，不因本切片的绿色回归降级为“可演示通过”。
