# P2-05 Policy Version、模拟与 Diff 证据

日期：2026-08-25（Asia/Shanghai）

状态：`PASS`（canonical control-plane PolicyVersion 范围）。P2-01、P2-02、P2-03、P2-04 已完成依赖复验；这不等同于阶段 2 全部完成。旧 P1 `PolicySet`/`PolicyBinding` 仍是兼容投影，新控制面用例通过本工单的 `PolicyVersionApplicationService` 读取版本事实，兼容投影的全量迁移仍单独跟踪。

## 实现边界

- `PolicyVersion` 是不可变值对象，状态为 `DRAFT`、`PUBLISHED`、`RETIRED`。草稿只能通过乐观锁更新；发布后版本和退休版本不能原地编辑。
- `createDraftFrom` 只能从已发布版本复制，保存 `sourceVersion`、递增版本号、创建者、创建时间和 `effectiveScope`。
- 发布在一个 SQLite 事务中写入校验摘要、`publishedBy`、`publishedAt`，并将同一 PolicySet 的旧发布版本标为 `RETIRED`。高风险扩权缺少显式确认时返回 `HIGH_RISK_POLICY_EXPANSION_CONFIRMATION_REQUIRED`。
- `PolicyRule` 固定保存 subject、Capability、resource selector、condition、effect、risk、approval route、TTL 和 priority。`PolicyDecisionEngine` 是纯函数：默认 DENY，Deny 覆盖 Allow，Approval 比普通 Allow 更严格，匹配排序按 priority 和稳定 rule ID，不依赖 Map 或输入顺序。
- `PolicyVersionDiff` 输出新增、删除、修改和潜在扩权规则；`ALLOW → REQUIRE_APPROVAL` 被视为收紧，`REQUIRE_APPROVAL → ALLOW`、Deny 到授权、主体/资源范围扩大等进入扩权集合；无法由最小条件语言证明收紧的 condition/priority 变化按潜在扩权处理，并按变更前后最高风险要求确认。
- `PolicyVersionBinding` 保存绑定操作者、来源版本、subject/resource scope 和校验摘要，并拒绝与版本 lineage 不一致的来源。`RunPolicyVersionBinding` 使用唯一 `runId` 保存一次性固定绑定；不同版本发布不会改写旧 Run；已固定旧版本的 Run 仍可读取/使用 RETIRED 版本，只有新绑定要求 PUBLISHED。

## 新增持久化边界

`PolicyVersionMigrations` 追加 v14 `policy_versions`、`policy_version_bindings`、`run_policy_version_bindings` 及索引；v1-v13 migration 定义未修改。SQLite 约束校验状态、版本、组织、来源版本、digest 和 Run/Binding 外键。没有把规则正文写入 Timeline/Approval，也没有双写旧 JSON。

## 可复制验证

```powershell
cd E:\ouisani\neuron-java
mvn "-Dtest=PolicyDecisionEngineTest,PolicyVersionDiffTest,PolicyVersionApplicationServiceTest" test
# Tests run: 11, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS；2026-08-25T12:36:11+08:00

mvn "-Dtest=PolicyDecisionEngineTest,PolicyVersionDiffTest,PolicyVersionApplicationServiceTest,SqliteMigrationRunnerTest,ResourceSpaceApplicationServiceTest,MissionApplicationServiceTest,ExecutorRouterTest,ExecutorRouterP204Test,ExecutorRouterArchitectureTest,OrganizationVersionApplicationServiceTest,DelegationLeaseServiceTest,ApprovalArchitectureTest,ArtifactEvidenceApplicationServiceTest,ControlPlaneEventTest" test
# Tests run: 64, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS；2026-08-25T12:39:53+08:00

mvn -DskipTests compile
# Maven JVM Java 21；BUILD SUCCESS；2026-08-25T12:41:00+08:00
git diff --check
# 无输出；2026-08-25T12:41:00+08:00
```

测试覆盖：默认拒绝、显式允许、审批、Deny-overrides、条件/selector、不可变发布、发布操作者/时间、草稿乐观锁、并发/重复发布、扩权确认、条件/priority 保守 Diff、来源 lineage 校验、纯模拟零 Approval/Lease/Tool 副作用、绑定幂等、跨组织/不存在 Run 拒绝、重启恢复、旧 Run 固定旧 PolicyVersion 和 v14 migration 追加。测试数据库均位于 JUnit 临时目录；没有访问公网、LLM、真实 Tool、真实 Provider 或用户数据。

## 未解决风险

- 旧 ResourceSpace `PolicySet` service 尚未全部切换到规则型 `PolicyDecisionEngine`；它仍作为 Stage 1 兼容 facade，不能宣称所有旧入口都已使用 PolicyVersion。
- `MissionApplicationService` 的旧启动入口不会自动替新控制面调用 `bindRun`；新的 Mission composition 必须在执行前显式完成 `PolicyVersionApplicationService.bindRun`。因此“所有新 Run 强制绑定已发布 PolicyVersion”的端到端路由证明留作后续整合工单。
- 没有实现成本/预算视图、自动恢复或真实外部 Provider；相关结论继续按当前账本标记为 NOT_PROVEN/PARTIAL。
- 当前 shell 的直接 `java -version` 是 17.0.10；本工单只证明 Maven 使用 Java 21 的编译和离线测试，直接 Jar 启动仍受 ENV-01 的 PATH 顺序约束。

## P2-05 依赖闭环复验（2026-08-24 15:03:12 +08:00）

当前 `PASS` 依据如下：

| 依赖/检查 | 真实证据 | 结果 |
|---|---|---|
| P2-01 OrganizationVersion | 合并控制面回归包含 `OrganizationVersionApplicationServiceTest`、`OrganizationVersionArchitectureTest`，并通过旧 Run 固定版本和乐观锁测试 | PASS（P2 后端依赖范围） |
| P2-02 DelegationLease | `DelegationLeaseServiceTest`、`DelegationLeaseArchitectureTest`、`ActionGateTest`、`GovernedToolExecutorTest`：15 tests，0 failure/error/skipped，15:02:46 | PASS |
| P2-03 AgentMessage/Handoff | `AgentMessageContractTest`、`AgentMessageServiceTest`、`AgentMessageArchitectureTest`、`EventBusUpstreamMetaTest`及委派回归：29 tests，0 failure/error/skipped，15:05:09 | PASS |
| P2-04 Capability Router | `ExecutorRouterP204Test`、`ExecutorRouterTest`、`ExecutorRouterArchitectureTest`：13 tests，0 failure/error/skipped，15:05:37 | PASS |
| P2-05 PolicyVersion | `PolicyDecisionEngineTest`、`PolicyVersionDiffTest`、`PolicyVersionApplicationServiceTest`、`ResourceSpaceApplicationServiceTest`、`SqliteMigrationRunnerTest`：22 tests，0 failure/error/skipped，15:03:12 | PASS |
| Java 21 编译 | `mvn -DskipTests compile`，Maven JVM Java 21，BUILD SUCCESS，15:06:15 | PASS |

本次没有修改 v1-v15 migration；此前发现的 v16 追加 migration 旧断言已更新为当前迁移目录期望。PASS 只覆盖不可变 PolicyVersion、纯模拟、绑定和 canonical control-plane 依赖；旧 P1 PolicySet 兼容投影、成本视图、自动恢复和真实外部 Provider不在本工单的 PASS 声明内。
