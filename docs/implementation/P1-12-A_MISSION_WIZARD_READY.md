# P1-12-A READY：Mission 向导与 Plan 确认

| 字段 | 值 |
|---|---|
| taskId | P1-12-A |
| 父 Epic | P1-12 前端 Mission Control、Approval 与 Evidence |
| 状态 | READY（仅拆分，未实施） |
| 依赖 | P1-10 PASS；P1-11 PASS；P1-06/P1-07/P1-08 的控制面契约可用 |
| 执行顺序 | 首个子工单；完成后才可执行 P1-12-B、P1-12-C |

## 原子目标

建立不依赖 ChatSurface 的 Mission 创建向导，完成：目标与验收 → Organization → ResourceSpace → Policy/预算 → Capability 缺口预检 → Plan 预览与确认。创建 Mission、发布 PlanVersion 和确认 Plan 必须经过现有 `/api/v1` Application Service 路径，带 `Idempotency-Key`，不在前端生成或伪造 Mission/Run 事实。

Capability 缺口预检只读 `Executor`、`Role`、`AgentProfile`、Assignment 和 Resource/Policy 数据；它只能给出兼容、缺失或阻塞原因，不能自动注册 Executor、改写 Assignment、启动 Run 或执行工具。预算的未知、已确认零值和有限额度必须分开显示。

## 独占文件白名单

本子工单唯一允许修改以下产品文件；B/C 不得修改这些文件：

- `neuron-workflow-ui/src/components/MissionWizard.tsx`（新增）
- `neuron-workflow-ui/src/lib/missionControl.ts`（新增）
- `neuron-workflow-ui/src/test/MissionWizard.test.tsx`（新增）
- `neuron-workflow-ui/src/test/missionControl.test.ts`（新增）
- `neuron-workflow-ui/src/components/ControlCenterRoutes.tsx`（只负责预留并冻结 P1-12 URL 槽位）
- `neuron-workflow-ui/src/lib/controlCenterRoutes.ts`（只扩展 Mission/Run/Approval/Evidence 深链判定）

路由表由 A 独占；B/C 只新增各自页面/API 文件并使用 A 冻结的 URL，不得回写 `App.tsx`、Zustand store 或共享路由表。既有用户 diff 必须先读后合并。

## 允许使用的既有 API

- `GET /api/v1/organizations`
- `GET/POST /api/v1/organizations/{organizationId}/resource-spaces`
- `GET/POST /api/v1/organizations/{organizationId}/policies`
- `GET /api/v1/organizations/{organizationId}/agent-profiles`
- `GET /api/v1/executors`
- `GET/POST /api/v1/organizations/{organizationId}/missions`
- `GET/POST /api/v1/missions/{missionId}/plans`，其中 `PUBLISH` 与 `CONFIRM` 是不同动作

若契约字段不足，先记录后续 API 原子卡；不得在 A 中修改 B/C 的 Run Control 或 Approval/Evidence 文件。

## 必测行为

- 步骤不能跳过必需的 Organization、ResourceSpace、Policy 或验收条件。
- 未绑定、跨组织、未知 ResourceSpace/Policy 或 Capability 缺口必须结构化阻塞。
- Plan 确认后只读展示不可变 `planVersion`；再次编辑生成新版本，不改变旧 Run 关联。
- 相同 `Idempotency-Key` 返回同一 Mission/Plan 结果，冲突 body 不得重复写入。
- 刷新和直接访问 `/missions/{missionId}` 能从 API 恢复；加载、空数据、401/403、离线和部分数据状态完整。
- 不渲染聊天输入、代码编辑器、虚构预算或本地示例数据。

## 验收命令与证据

```powershell
Set-Location E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run test:run -- MissionWizard missionControl
npm run build
git diff --check
```

使用 mock API 或临时 local 控制面验证向导流程、刷新和深链；不得访问真实 LLM、Provider 或公网。输出 `docs/evidence/P1-12-mission-wizard.png`，并在进度账本记录实际测试数量、退出码和未证明的外部依赖。

## 禁止范围

不修改 `RunControl`、暂停/取消/重新分配、Approval 决策、Artifact renderer、Evidence lineage、ChatSurface、WorkflowEngine、QueryEngine、真实模型或全局 Zustand 服务器事实。

