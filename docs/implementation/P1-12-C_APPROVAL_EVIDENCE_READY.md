# P1-12-C READY：Approval 与 Evidence

| 字段 | 值 |
|---|---|
| taskId | P1-12-C |
| 父 Epic | P1-12 前端 Mission Control、Approval 与 Evidence |
| 状态 | READY（仅拆分，未实施） |
| 依赖 | P1-12-B PASS；P1-GOV-01/P1-EVD-01 契约可用；P1-10/P1-11 PASS |
| 文件边界 | 不修改 A 的 Mission 向导/路由表；不修改 B 的 Run Control route、Run 页面或 route module |

## 原子目标

建立 `/approvals`、`/runs/{runId}/approvals` 和 `/runs/{runId}/evidence` 页面，用户可在不打开 ChatSurface 的情况下查看待审批、允许一次或拒绝，并查看通用 Artifact/Evidence 元数据、血缘和缺口。Approval 卡必须显示身份链、Organization/Run/AgentInstance、Capability、目标、参数摘要、Action digest、命中 Policy/Version、ResourceSpace、风险和过期时间。

审批决定只能是 `ALLOW_ONCE` 或 `DENY`。`ALLOW_ALWAYS`、永久允许或无 TTL 的动作必须在 transport 和 UI 双重拒绝，并解释需要进入有作用域、有版本、有 TTL 的 Policy Rule 流程；本子工单不实现该流程。参数摘要/digest 变化后，旧 Approval 卡标记失效，禁止继续提交允许一次。

Evidence 使用通用 Artifact renderer：默认只展示 metadata、locationRef、contentDigest、size、mediaType、schemaVersion、verificationStatus、Evidence gap 和 lineage；代码 Diff 仅作为 `patch` media type 插件，不得把大文件、完整日志或 Secret 读入 SQLite/前端错误正文。

## 独占文件白名单

前端：

- `neuron-workflow-ui/src/components/ApprovalEvidence.tsx`（新增）
- `neuron-workflow-ui/src/lib/approvalEvidence.ts`（新增）
- `neuron-workflow-ui/src/lib/artifactRenderers.ts`（新增）
- `neuron-workflow-ui/src/test/ApprovalEvidence.test.tsx`（新增）
- `neuron-workflow-ui/src/test/approvalEvidence.test.ts`（新增）

后端：

- `neuron-java/src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java`（仅 Approval/Evidence DTO 和决定校验；保留既有 Mission/Run route diff）
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ApprovalEvidenceDtos.java`（新增）
- 对应 Approval/Evidence 架构、HTTP 和脱敏测试文件

C 不得修改 B 独占的 `ControlPlaneRouteModule.java`、`ControlPlaneApiV1RunControlRoutes.java`、`RunControl.tsx` 或 `runControl.ts`；A 的路由表不在 C 白名单内。若现有 Advanced route 的共享字段不足，只能在 C 负责的 DTO/route 文件内增加稳定字段，不得让 Domain 对象直接序列化。

## 必测行为

- 未认证/跨组织/跨 Run/过期 Approval/旧 AgentInstance/旧 digest 均返回结构化 401/403/409/422，不改变审批状态。
- 合法 `ALLOW_ONCE` 只消费当前 decisionId、runId、agentInstanceId、actionId 和 digest；重复提交不产生第二次允许。
- 未知决定、空决定、`ALLOW_ALWAYS`、永久允许和缺失 TTL 均拒绝，并显示 Policy Rule 尚未开放。
- digest 变化后 UI 立即显示“审批已失效”，不能静默重连或继续提交旧决定。
- Artifact 缺失正文、digest 不匹配、缺失血缘或跨组织查询显示 `EVIDENCE_GAP`，不补造 ID。
- `patch` renderer 只处理安全引用/摘要；Secret、完整日志和大文件不进入 API 错误、事件或浏览器日志。
- 刷新、cursor 重连、重复 eventId、空列表、离线、部分数据和无权限状态完整。

## 验收命令与证据

```powershell
Set-Location E:\ouisani\neuron-java
mvn -Dtest=ApprovalEvidenceRouteTest,ApprovalEvidenceArchitectureTest,ApprovalServiceTest,ArtifactEvidenceApplicationServiceTest test
mvn -DskipTests compile

Set-Location E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run test:run -- ApprovalEvidence approvalEvidence
npm run build
git diff --check
```

使用 Fake Approval、临时 SQLite、非代码 Artifact fixture 和 local stub；不得访问真实 LLM、Provider、公网或真实 Secret。浏览器至少输出 `docs/evidence/P1-12-approval.png`、`docs/evidence/P1-12-evidence-gap.png`。所有测试报告只引用本次运行结果。

## 禁止范围

不修改 Mission 向导、Run 控制/暂停/取消、永久 Policy Rule、完整 Diff 编辑器、Artifact 正文上传、第二套 WebSocket、ChatSurface、WorkflowEngine 或 Tool 执行路径。

