# P1-12-B READY：Run Control 与 Run 详情

| 字段 | 值 |
|---|---|
| taskId | P1-12-B |
| 父 Epic | P1-12 前端 Mission Control、Approval 与 Evidence |
| 状态 | READY（仅拆分，未实施） |
| 依赖 | P1-12-A PASS；P1-09/P1-RUN-01 的 Router、Lease 和 RunApplicationService 契约可用；P1-10/P1-11 PASS |
| 文件边界 | 不修改 A 的 Mission 向导/路由表；不修改 C 的 Approval/Evidence 文件 |

## 原子目标

建立 `/runs/{runId}` 的 Run Control 页面和 v1 Run Control transport，使用户在不打开 ChatSurface 的情况下从已确认 Plan 启动 Run，并执行 PAUSE、CANCEL 和明确的状态刷新。路由只认证、校验作用域、解析 DTO、传递 `Idempotency-Key`，不得直接操作 WorkflowEngine、启动线程或调用 Tool。

Run 详情必须展示服务器事实：Mission/PlanVersion、Role、AgentProfile、实际 Executor、AgentInstance、节点状态、Lease 有效期、当前 Action 摘要与 digest、风险、预算状态、Timeline cursor、Artifact 引用。Artifact 正文和 Approval 完整决策卡由 C 负责；B 只展示稳定引用和深链。

## 独占文件白名单

前端：

- `neuron-workflow-ui/src/components/RunControl.tsx`（新增）
- `neuron-workflow-ui/src/lib/runControl.ts`（新增）
- `neuron-workflow-ui/src/test/RunControl.test.tsx`（新增）
- `neuron-workflow-ui/src/test/runControl.test.ts`（新增）

后端：

- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java`（新增）
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1RunControlDtos.java`（新增）
- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneRouteModule.java`（只接入 Run Control route；保留现有 P1-10-D diff）
- 对应 `RunControl` 路由架构/集成测试文件

C 不得修改 B 的 `ControlPlaneRouteModule.java`；C 使用 P1-10 已挂载的 Advanced route 处理 Approval/Evidence。A 的 `ControlCenterRoutes.tsx` 和 `controlCenterRoutes.ts` 也不得修改。

## 最小 v1 命令契约

- `POST /api/v1/missions/{missionId}/runs`：只接受已确认 `planVersion`，返回稳定 `runId`。
- `GET /api/v1/runs/{runId}`：返回稳定 Run 详情 DTO。
- `GET /api/v1/runs/{runId}/events?cursor=...`：按 runId 查询，保留 cursor 和 eventId 去重。
- `POST /api/v1/runs/{runId}/control`：只允许 `PAUSE`、`CANCEL`，必须带 `organizationId`、`Idempotency-Key`、reason 和作用域校验。

终态不可倒退；PAUSE/CANCEL 的确认、超时、旧 Lease/旧回调拒绝必须来自 `RunApplicationService`，不能由 UI 猜测。未确认成功的命令显示“结果未知/请刷新”，不得重复发送造成副作用。

## 必测行为

- 同一 Run 的重复 start/pause/cancel 幂等；同 key 不同 body 返回结构化冲突。
- 两个 Run 的 cursor、Timeline、Lease、Action digest 和 Artifact 引用不串线。
- PAUSING/PAUSED/INTERRUPTED、CANCEL 确认/超时和终态倒退均有真实 DTO 状态。
- 过期 Lease、旧 AgentInstance、旧回调和不匹配 organizationId/runId 被拒绝。
- Realtime 断线后从 cursor 恢复，重复 eventId 不重复展示；dispose 后不重连。
- 无 Run 或无权限时显示空/403，不显示旧 Chat 数据或本地样例。

## 验收命令与证据

```powershell
Set-Location E:\ouisani\neuron-java
mvn -Dtest=RunControlRouteArchitectureTest,RunControlRouteTest,RunApplicationServiceTest test
mvn -DskipTests compile

Set-Location E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run test:run -- RunControl runControl
npm run build
git diff --check
```

使用 Fake Adapter、临时 SQLite 和 local stub，不访问公网/真实 LLM。浏览器完成“确认 Plan → 启动 → 暂停/取消 → 刷新/事件恢复”，输出 `docs/evidence/P1-12-run-control.png`。B 不实现 Approval allow/deny UI 或 Artifact 正文 renderer。

## 禁止范围

不修改 Mission 向导、Policy Rule 编辑器、Approval 决策、永久允许、Artifact 内容读取、Checkpoint/Resume、自动故障切换、WorkflowEngine 兼容逻辑或任何 Tool 执行路径。

