# P2-03 AgentMessageEnvelope v1 证据矩阵

日期：2026-08-25。状态：`PASS`（P2-03 canonical message boundary 已实现并通过本轮离线验收；旧 MailMessage 调用方仍明确保留为兼容遗留面，不宣称全产品路径已迁移）。

## 已实现边界

| 需求 | 实现 | 证据 |
|---|---|---|
| 结构化 Envelope | `AgentMessageEnvelope` 固定 `schemaVersion/messageId/organizationId/runId/planVersionId/from/to/type/causation/correlation/sequence/createdAt/payloadType/payload/artifactRefs/memoryRefs/delegationId` | `core/controlplane/domain/message/AgentMessageEnvelope.java` |
| 五类消息 | `TASK_HANDOFF`、`RESULT`、`QUESTION`、`ANSWER`、`CONTROL`，每类有 v1 payload DTO 和构造校验 | `AgentMessageType.java`、`*Payload.java`、`AgentMessageContractTest` |
| Handoff 权限边界 | acceptance、input refs、Capability、ResourceSpace grants 和 expiresAt 必填；TaskHandoff 必须带 delegationId；payload refs 必须同时声明在 envelope refs 中 | `TaskHandoffPayload.java`、`AgentMessageService.java` |
| 委派校验 | 通过 `DelegationLeaseAgentMessageAuthorizer` 复用完整 root-to-leaf 校验；跨 Run/Organization、过期、撤销、缺父链、Capability/Scope 不匹配和 Handoff 超过任一父/子 Lease TTL 均 DENY | `DelegationLeaseAgentMessageAuthorizer.java`、`DelegationLeaseService.java`、`AgentMessageServiceTest` |
| Artifact/Memory 引用 | SQLite 只存稳定引用；应用服务要求显式 ReferenceAuthorizer。Artifact 适配器只调用 Evidence 元数据读取并校验组织/Run，Memory 必须由注入的 checker 决定，不读取正文 | `ArtifactEvidenceAgentMessageReferenceAuthorizer.java`、`AgentMessageReferenceAuthorizer.java` |
| 持久事实 | v13 `agent_messages`、`agent_message_deliveries`、`agent_message_audit`；写入 message、`timeline_events`、`transactional_outbox` 在同一 SQLite transaction | `AgentMessageMigrations.java`、`AgentMessageRepository.java` |
| 顺序和幂等 | `(run_id, from_agent_instance_id, sequence)` 唯一约束；同 messageId 相同 DTO DUPLICATE，内容冲突或 sequence 回退拒绝 | `AgentMessageRepository.java`、`AgentMessageServiceTest` |
| 审计 | ACCEPTED、DUPLICATE、CONFLICT、REJECTED、CONVERTED、PUBLISHED、DELIVERY_FAILED；审计保存经过白名单化的提交 source 和稳定 code/ID，不写 payload 正文或 Secret | `agent_message_audit`、`AgentMessageService.send(message, source)`、`recordConversion`、脱敏 contract test |
| 旧 EventBus | `LegacyAgentMessageEventAdapter` 只在 integration 层将稳定 JSON 投递到 `sys.controlplane.agent_messages`；Domain/Application 不导入 EventBus | `LegacyAgentMessageEventAdapter.java`、`AgentMessageArchitectureTest` |
| 旧 Mailbox 兼容 | canonical Envelope 可单向投影为旧 `MailMessage`；旧邮箱不回写、不改变 canonical message、sequence 或审计事实 | `LegacyAgentMailboxProjection.java`、`LegacyAgentMailboxProjectionTest` |

PlanVersion 现有持久模型使用 `(mission_id, plan_version)` 复合键。本工单的稳定 Envelope 引用采用兼容形式 `plan:<missionId>:v<version>`，Repository 在写入时按 Run 的 mission/version 反查并拒绝不匹配引用；后续若 PlanVersion 获得独立值对象，只需替换 adapter，不改变 Envelope v1 字段。

## 本次真实命令

```text
cd E:\ouisani\neuron-java
mvn "-Dtest=AgentMessageContractTest,AgentMessageServiceTest,AgentMessageArchitectureTest,LegacyAgentMailboxProjectionTest,EventBusUpstreamMetaTest" test
# Tests run: 18, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-25T11:10:13+08:00

mvn "-Dtest=AgentMessageContractTest,AgentMessageServiceTest,AgentMessageArchitectureTest,LegacyAgentMailboxProjectionTest,DelegationLeaseServiceTest,P2_08ThreeAgentHeterogeneousE2ETest" test
# Tests run: 16, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-25T11:14:13+08:00

mvn "-Dtest=SqliteMigrationRunnerTest,EventBusUpstreamMetaTest,AgentMessageContractTest,AgentMessageArchitectureTest,AgentMessageServiceTest,LegacyAgentMailboxProjectionTest,DelegationLeaseServiceTest,DelegationLeaseArchitectureTest,ActionGateTest,GovernedToolExecutorTest" test
# Tests run: 39, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS; 2026-08-25T11:18:37+08:00

mvn -DskipTests compile
# BUILD SUCCESS; Java 21; 2026-08-25T11:17:14+08:00; `D:\JDKS\bin` prepended to PATH

git diff --check
# 收尾时执行；必须无输出
```

测试使用 JUnit 临时 SQLite、临时 ResourceSpace、确定性 Clock、Fake Domain/Message Publisher；它们只用于离线故障注入和回归。生产实现是真实 SQLite migration/repository、事务边界、授权端口和 EventBus compatibility adapter；本工单没有访问公网、真实 LLM、Provider 或用户数据。

## 本轮收口变化

- Handoff 的有效期现在必须不晚于完整 Delegation root-to-leaf 链中的最早 Lease 过期时间；不能以自然语言或子 Lease 延长父级权限。
- `AgentMessageService.send(message, source)` 与 repository 接受白名单化 source，接受、拒绝、转换和投递结果均能按稳定来源反查；不保存来源正文。
- `LegacyAgentMailboxProjection` 只把已接受的结构化 Envelope 编码后投影到旧邮箱，旧 Mailbox/MailMessage 没有成为新事实源。
- Envelope v1 对 wire schema 严格要求 `1.0`；未来 minor schema 必须先提供显式 decoder/migration，避免晚到 SQLite CHECK 才失败。

## 未完成与影响

- P2-01 的 OrganizationVersion 依赖和 P2-02 的全产品 ActionContext 接入仍是 `PARTIAL`，所以本工单不能把阶段 2 或 P2-03 父验收宣称为 PASS。
- 既有 `AgentMailbox`/`MailMessage`、A2A 和旧团队工具调用方没有在本工单批量迁移；它们仍是 legacy 路径。新控制面业务必须通过 `AgentMessageService`，旧调用方只有单向兼容投影，全面迁移仍需独立工单。
- Memory 的真实存储/权限 checker 尚未接入具体 Provider；未注入 checker 时默认 DENY，不能把引用存在误报为可读取。
