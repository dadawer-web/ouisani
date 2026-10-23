# P2-07 Organization Operations 证据

状态：PASS（本工单控制面聚合与前端视图；不代表阶段 2 全部出口通过）

日期：2026-08-24（Asia/Shanghai）

## 实际交付

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/application/OrganizationOperationsQueryService.java`
  是唯一的只读聚合入口。它返回稳定的 Operations projection，不把 SQLite `ResultSet`、Repository 或 Domain 对象序列化到 API。
- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`
  增加 `GET /api/v1/operations`，支持 `organizationId`、`runId`、`from`、`to`；`X-Organization-Id` 不匹配时返回 403。
- `ControlPlaneGatewayComposition` 注入并持有一个 Operations 查询服务；没有新增全局单例或第二套事实源。
- `neuron-workflow-ui/src/lib/operations.ts` 定义前端快照边界、筛选参数、未知成本语义和 `OperationsEventRefreshGate`。
- `neuron-workflow-ui/src/components/OrganizationOperations.tsx` 增加只读 Operations 页面，并接入 `/operations` 与 `/organizations/:organizationId/operations` 深链；Control Tower 增加入口链接。

## 数据来源与诚实边界

| 指标 | 事实源 | 语义 |
|---|---|---|
| Organization/Mission/Role/Executor Action 数 | `execution_action_facts` + `control_plane_runs` + `agent_instances` + `agent_profiles` | 只计已持久化 Action，不从日志文本估算 |
| Action 风险 | `approval_requests.risk`，无对应审批事实时归入 `UNKNOWN` | 不把“有 Action”猜成低风险 |
| Approval / 拒绝 / 撤销 | `approval_requests`，撤销由 `revoked_at` 判定 | 组织和 Run 过滤均在 SQL 事实边界执行 |
| 路由失败 | `timeline_events` 中明确包含 route rejection/block/no-executor 的结构化 payload | malformed/缺少 reason 只显示 `UNKNOWN_ROUTE_FAILURE` |
| 治理覆盖 | 查询范围内实际出现的 `executor_registry` Capability 声明 | 分母只含 claimed scope；仅 GOVERNED/RECOVERABLE 计入受管覆盖 |
| Token / 调用成本 | 当前控制面没有持久化 Provider usage fact | `known=false,status=UNKNOWN,cost=null`；不会用 Action 数量或时间估算 |
| 预算消耗 | 当前 Run/Policy 表没有持久化预算消费事实 | `known=false,status=UNKNOWN`；不是 0 |

DTO 保留 `UsageSummary.reported(0, 0, 0, currency)` 语义，因此 Provider 将来报告真实零使用时仍区别于 `UNKNOWN`；本轮没有伪造 Provider 写入。

## 实际验证命令

后端（Maven JVM 显式使用 Java 21）：

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=OrganizationOperationsQueryServiceTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest' test
# Tests run: 5, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T19:56:20+08:00
```

测试覆盖：确定性临时 SQLite、跨 Organization/Run 隔离、风险/Approval/撤销、明确 route rejection、治理覆盖、重复读取一致性和 unknown/known-zero 区分。测试 fixture 不访问公网、LLM、Provider 或用户数据。

前端：

```powershell
cd E:\ouisani\neuron-workflow-ui
npm run ci:frontend
# check/lint/build exit 0; Vitest 17 files / 40 tests passed
# 2026-08-24T20:04:48+08:00
```

本轮 `check`、`lint`、`build` 均 exit 0；Vitest `17 files / 40 tests` 全部通过；生产构建转译 1860 modules。构建仅产生既有 `dist` 输出，不纳入交付或 Git。

后端发行包也用当前源码重打包：

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -DskipTests package
# BUILD SUCCESS；2026-08-24T20:03:34+08:00
```

## 实时与刷新一致性

Realtime 连接继续使用现有 `/api/system/stream` 与统一 `RealtimeClient`。它负责 cursor/eventId 去重；Operations 页面再按 Run sequence 丢弃旧事件，并在接受事件后重新请求 `/api/v1/operations`，不在 Zustand 或组件内复制服务器聚合事实。显式 `dispose` 后不会继续刷新。

## 浏览器证据

使用当前源码打包的 Java 21 jar、`local` profile、既有临时 SQLite 数据根和
`http://localhost:5173/operations` 做只读验证：页面显示 `ONLINE`、实时连接、真实
`EXPIRED/CONSUMED` Approval 聚合、治理声明范围 5、受管范围 2、覆盖率 40.0%，并将
Provider token/cost 和 Run budget 显示为 `unknown`。页面没有 Action 记录时保留空的风险分布，
没有把 Approval 数量推算成 Action 数量。

- [真实 local Operations 聚合截图](evidence/P2-07-operations-real-local.png)
- [后端不可用时的错误态截图](evidence/P2-07-operations-offline.png)

截图使用临时 local 数据和真实 API 读取；没有前端数据 mock，也没有访问公网或真实 Provider。

## 未解决边界

真实 Provider token/cost 上报、真实计费和跨平台发行仍未被本工单宣称；在 Provider 没有结构化 usage fact 前页面显示 `unknown`。本工单不引入计费模型、不引入多租户、不修改旧 Mission/Policy 生命周期。
