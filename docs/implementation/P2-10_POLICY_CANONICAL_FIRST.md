# P2-10 Policy canonical-first route

日期：2026-08-25   
状态：`PASS`（`ControlPlaneApiV1Routes#createPolicy` 原子切片；阶段 2 仍为 `PARTIAL`）

## 范围

本切片只迁移 `ControlPlaneApiV1Routes#createPolicy`。旧 `policy_sets` 行保留为 P1 兼容投影；canonical `PolicyVersion` 才是新写入的第一事实。

执行顺序固定为：

1. 校验 Organization、ResourceSpace 存在且属于同一 Organization；
2. 检查已有 P1 投影是否相同，冲突立即拒绝；
3. 由 `PolicyVersionApplicationService#importLegacyPolicyWithProjection` 在一个
   `SqliteTransaction` 内幂等导入并发布 immutable `PolicyVersion`，再写 P1
   `policy_sets` 投影；
4. 已有相同 canonical/投影直接返回 200，不重复写入；任一投影写入异常回滚同一事务；
5. Run 启动前仍通过 canonical `PolicyVersionBinding`，并可由 `findRunBinding(runId)` 反查固定版本。

## 证据

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=PolicyCanonicalProjectionTransactionTest,PolicyCanonicalFirstRouteTest,ControlPlaneApiV1RoutesArchitectureTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest,ApiV1ContractArchitectureTest,PolicyVersionApplicationServiceTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,ControlPlaneNodeRouteTest,CleanLocalStartupTest,LegacyControlPlaneApiAdapterTest,SideEffectArchitectureTest' test
Tests run: 47, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-08-25T22:50:52+08:00

mvn '-Dtest=CleanLocalStartupTest' test
Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-08-25T22:00:20+08:00
```

`PolicyCanonicalFirstRouteTest` 使用真实 Javalin 路由、真实应用服务和临时 SQLite，验证：

- 首次创建返回 201，`policy_versions` 和 `policy_sets` 各只有一行；
- 换 Idempotency-Key 重试返回 200，两个表都不重复；
- 同一 policy ID 的不同投影内容在 canonical 写入前返回 `POLICY_SET_PROJECTION_CONFLICT`；
- 跨 Organization ResourceSpace 返回 `RESOURCE_ORGANIZATION_MISMATCH`，canonical 与旧表均无残留；
- 跳过 canonical v1 直接请求 v2 返回 `POLICY_VERSION_CONFLICT`，两边均无残留；
- 建立旧绑定、Mission、固定 Plan 和 Run 后，`findRunBinding(runId)` 返回同一 Organization、PolicySet 和版本。

`PolicyCanonicalProjectionTransactionTest` 使用真实临时 SQLite 和注入的投影写入故障，验证运行时异常和连接中断时
`policy_versions` 与 `policy_sets` 均为 0 行；正常写入和重复请求各保持 1 行。`ControlPlaneApiV1RoutesArchitectureTest`
额外锁定源码顺序：`validatePolicySet` → `importLegacyPolicyWithProjection` → `canonical.projection()`。

## 回滚边界

本切片把所有当前可预测的拒绝条件放在写入前，并将 canonical 写入与 P1 投影写入收敛到同一个
`PolicyVersionApplicationService`/`SqliteTransaction`。投影 writer 接收同一个 JDBC `Connection`；运行时异常由
事务 helper 回滚，故不存在 canonical 成功后再由第二个应用服务补偿删除的窗口。磁盘满、连接在提交瞬间中断等
操作系统级故障仍没有被声称为可稳定注入；事务原子性由真实 SQLite 故障注入 writer 和双表计数回归证明。

提交后的 EventBus 发布属于 outbox/事件边界之外的通知步骤；通知失败不会撤销已提交的数据库事实，返回结果带有
发布失败状态，后续事件重放/补发仍是独立工单。

## 真实实现与测试替身

真实实现：API 路由、PolicyVersion/Application Service、P1 projection、SQLite migrations/repositories、Mission Run binding。测试替身仅为 `NoopPublisher`、临时目录数据库和 loopback HTTP 客户端；没有访问公网、真实 LLM、Provider 或用户数据。

## 后续

阶段 2 仍为 `PARTIAL`。本切片未迁移其他 P1 PolicySet writer；下一张原子任务为
`P2-10-LEGACY-MISSION-OBSERVATION-01`，处理 `LegacyMissionGateway#observeRun/accept` 的旧投影。
