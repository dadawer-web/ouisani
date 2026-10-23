# P2-06 全局 Approval Center、撤销与职责分离

日期：2026-08-24（Asia/Shanghai）

状态：`PASS`（canonical control-plane Approval Center 范围；不代表阶段 2整体出口）。本工单的 Java/SQLite/API/前端实现和本地验收通过；P2-02、P2-05及其 P2-01/P2-03/P2-04 依赖已在本轮完成复验。

## 实现边界

本工单继续使用阶段 1 的唯一 `ApprovalService`、`PolicyDecisionRepository` 和 `approval_requests`/`policy_decisions` 表，没有创建第二套 Approval 生命周期。

- `ApprovalRequest` 固定保存 `decisionId`（API 别名 `approvalId`）、Action/参数摘要与 digest、Organization/Run/AgentInstance、identity chain、Capability、ResourceSpace/target、PolicySet/Version/Rule、requester、required approver role、风险、创建/到期时间和撤销元数据。
- v15 `approval_center` migration 只对 v8 表做 additive `ALTER TABLE` 和索引，保留历史 status CHECK；领域层的 `REVOKED` 由 `DENIED + revoked_at/revoked_by/revocation_reason` 映射，旧 migration 定义未改写。
- `ALLOW_ONCE` 消费使用 Organization、Run、AgentInstance、Action digest、parameter summary、identity chain、Capability、Resource target、PolicySet/Version、requester 和 approver role 的精确绑定；任一变化都拒绝。消费是原子的一次性更新。
- 无审批消费者、未知决定、空决定、异常、过期、撤销、重启后的旧 `ALLOW_ONCE`、已消费和 scope mismatch 均走 DENY/拒绝审计路径。
- 高/关键风险由 `requester != approverPrincipal` 和 `approverRole == requiredApproverRole` 共同约束；角色不匹配或自批返回 `APPROVER_ROLE_NOT_AUTHORIZED` / `SEPARATION_OF_DUTIES`。
- 决定、拒绝原因、撤销、过期、重启失效和消费结果在同一 SQLite 事务写入 Timeline、transactional outbox 和 Evidence；payload 只含稳定摘要，不含参数正文或 Secret。
- `/api/v1/approvals` 支持 Organization/Run/risk/status 过滤；新增 revoke endpoint。`/api/v1/runs/{runId}/policy-leases` 只签发显式 Organization/ResourceSpace/Run/Capability/TTL 受限 Lease，TTL 为 1 秒至 1 小时，不提供永久或全局 bypass。
- 前端 `ApprovalEvidence` 通过统一 API client 展示身份链、目标、摘要、digest、Policy/Version/Rule、ResourceSpace、Requester 和职责角色；刷新从后端恢复，拒绝/允许一次/撤销和受限 Lease 均不复制服务器事实到 Zustand。

## 可复制验证

```powershell
cd E:\ouisani\neuron-java
mvn -version
# Apache Maven 3.9.9; Java version: 21.0.9; runtime: D:\JDKS

mvn "-Dtest=ApprovalServiceTest,ApprovalCenterServiceTest" test
# Tests run: 9, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T12:35:25+08:00

mvn "-Dtest=ApprovalEvidenceRouteTest,ControlPlaneApiV1AdvancedRoutesArchitectureTest,ApiV1ContractTest" test
# Tests run: 7, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS
# 2026-08-24T12:35:42+08:00

mvn -DskipTests package
# BUILD SUCCESS; shaded jar rebuilt at 2026-08-24T12:41:32+08:00
```

后端专项测试使用临时 SQLite，覆盖：完整字段、同 digest/身份/参数绑定、重复请求、单次消费、无消费者、未知决定、空决定、异常/过期、撤销、重启失效、职责分离、跨 Run/Organization 和全局过滤。路由测试使用本地 Javalin、短期 Cookie session 和临时数据库，覆盖 Approval/Lease DTO、revoke、scope 过滤、迁移和旧 Route 兼容。

```powershell
cd E:\ouisani\neuron-workflow-ui
npm run check
# exit 0
npm run lint
# exit 0
npm run test:run
# Test Files 15 passed (15); Tests 37 passed (37); exit 0
# 2026-08-24 12:37:47
npm run build
# Vite 6.4.3; 1858 modules transformed; built successfully; exit 0
```

定向前端测试 `npx vitest run src/test/ApprovalEvidence.test.tsx src/test/approvalEvidence.test.ts --pool=threads --maxWorkers=1 --fileParallelism=false`：2 files、5 tests，全部通过。`git diff --check` 无输出。

## Windows 临时启动与浏览器证据

使用已打包的真实 Java jar、Java 21 显式 PATH、Node `v24.19.0`、npm `11.6.2`、临时数据根和本地 HTTP stub：

```powershell
cd E:\ouisani\neuron-java
$env:PATH = 'D:\JDKS\bin;' + $env:PATH
.\scripts\start-local.ps1 -Port 8080 -HttpStubPort 18183 -DataRoot `"$env:TEMP\neuron-p2-06-browser-20260824-1242-8080`"
# status=PASS; code=LOCAL_ALPHA_STARTED; profile=local; javaMajorVersion=21
# databaseSchemaVersion=15; frontend=PASS
# executor-local-builtin=AVAILABLE/GOVERNED
# executor-local-http=AVAILABLE/MANAGED

.\scripts\start-local.ps1 -Stop -DataRoot `"$env:TEMP\neuron-p2-06-browser-20260824-1242-8080`"
# status=PASS; code=LOCAL_PROCESSES_STOPPED
```

本地 `http://localhost:5173/approvals` 使用该后端进行浏览器验证，数据全部在上述临时 SQLite；未访问公网、LLM、Provider 或用户数据：

| 浏览器操作 | 可观察结果 |
|---|---|
| Organization filter=`p2-06-browser-org2` | 只显示该组织审批 |
| 点击拒绝 | `DENIED`，提示“不会产生副作用” |
| 使用错误 `security-approver` 角色决定 | `APPROVER_ROLE_NOT_AUTHORIZED`，不放行 |
| 使用合法 `local-owner` 角色允许一次 | `ALLOWED_ONCE`，提示只可消费一次，刷新后仍来自 API |
| `file.write` 受限 Lease | 现有 observe-only Policy 返回 `POLICY_OPERATION_DENIED` |
| `observe` + binding `p2-06-binding2` + TTL 300 秒 | 创建受限 Lease，SQLite 记录 `allowed_operations=["observe"]`、当前 Organization/Run/ResourceSpace 和到期时间 |
| 撤销该审批 | 页面显示 `REVOKED`/`STALE`，旧决定不能继续使用 |

浏览器种子中的 `agent_instances` 是临时验收 fixture；它不替代生产 Router/Executor。真实审批生命周期、SQLite、路由和前端组件是产品实现；Fake/临时 session、临时目录、种子 instance 和本地 stub 仅用于离线/本地验证。

## 未解决风险

- P2-02 DelegationLease 和 P2-05 PolicyVersion 的 canonical control-plane 依赖现已达到 `PASS`；阶段 2整体仍不能因此提前通过，旧兼容入口和外部 Provider风险继续单独跟踪。
- 旧兼容调用方仍可通过 `LegacyApprovalAdapter` 使用同一服务；旧请求缺少正式字段时使用显式 `legacy` 标记，不能被当作完整治理证据。新控制面请求不接受缺失 scope/identity/digest 作为放行条件。
- 当前 shell 的无前缀 `java` 仍是 17.0.10；本轮 Windows 启动证据使用 `D:\JDKS\bin\java.exe` 的显式 PATH，因此只证明该可复现入口，不宣称全局 PATH 已修复。
- 浏览器验证确认 Approval 决定和受限 Lease 的持久读写；实际 Tool 副作用消费的一次性计数由 `ApprovalCenterServiceTest`/`ApprovalServiceTest` 覆盖，本轮没有接入真实 Provider 或公网。

## P2-06 依赖闭环后正式验收（2026-08-24 15:03:54 +08:00）

| 验收项 | 证据 | 结果 |
|---|---|---|
| P2-02/P2-05 依赖闭合 | P2-02 15 tests、P2-03 29 tests、P2-04 13 tests、P2-05 22 tests均 0 failure/error/skipped | PASS |
| ApprovalService 唯一生命周期 | `ApprovalServiceTest`、`ApprovalCenterServiceTest`、`ApprovalArchitectureTest`覆盖单次消费、重启失效、撤销、过期、断开、职责分离和唯一 approval 表 | PASS |
| API/前端边界 | `ApprovalEvidenceRouteTest`、`ApprovalEvidenceArchitectureTest`、`ControlPlaneApiV1AdvancedRoutesArchitectureTest`、`ApiV1ContractTest`及前端既有审批测试 | PASS |
| 代码编译 | `mvn -DskipTests compile`，Java 21，BUILD SUCCESS，15:06:15 | PASS |
| 当前前端门禁 | `npm run ci:frontend`：check/lint/build exit 0；Vitest 15 files/37 tests，15:09:44 开始，全部通过 | PASS |
| 合并控制面回归 | 87 tests，0 failure/error/skipped，BUILD SUCCESS，14:59:08 | PASS |

因此 P2-06 从 `PARTIAL` 提升为 `PASS`，但范围严格限定为 canonical control-plane Approval Center：旧兼容调用方仍通过同一服务并显式标记 legacy；P2-02 的旧非控制面执行入口、P2-05 的旧 PolicySet 投影、真实 Provider、自动恢复和跨平台发行仍不得解释为已完成。
