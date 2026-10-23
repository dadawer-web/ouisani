# P2-03 A2A 入站结构化消息切片证据

日期：2026-08-25（Asia/Shanghai）

状态：PARTIAL（canonical A2A 入站入口已迁移；全量 A2A/AgentMailbox 迁移未完成）。

## 实现

StructuredA2aMessageIngress 是显式注入的 AgentMessageService 适配器：

- canonical-looking payload 先按 AgentMessageEnvelope v1 解码；候选但格式错误的
  消息拒绝，不回退到旧自然语言/Map 发送路径；
- 校验 A2A 类型、fromAgentInstanceId 和目标 AgentInstance；
- 通过 AgentMessageService 做 schema、scope、sequence、幂等、委派和引用权限校验；
- 只有成功的 canonical 消息才单向投影到旧 AgentMailbox；重复或拒绝消息不会投影；
- role-only 的结构化消息没有旧 mailbox 目标时，保留 canonical 结果并记录明确的
  legacy_projection_not_applicable，不伪造 AgentInstance；
- A2aFederation 的入站 handler 和 local route 都先走该入口，再决定是否进入旧
  TeamRegistry 兼容桥。

本切片没有新增全局 Registry、后台线程或第二套消息事实源。旧 mailbox 只是兼容
投影，canonical AgentMessageRepository/Timeline/outbox 仍是事实源。

## 证据

    mvn -Dtest=StructuredA2aMessageIngressTest,SideEffectArchitectureTest test

结果：8 tests，0 failure/error/skipped，BUILD SUCCESS。

覆盖：合法消息、重复 messageId、malformed canonical、伪造来源、目标身份不符、
实际 A2aFederation 入站调用和架构 allowlist。

测试为离线结构化 Envelope fixture 和临时 mailbox；没有真实外部 A2A 网络进程。

## 剩余入口

A2aFederation#sendOverHttp 仍是未迁移的 outbound 网络叶子；旧未结构化 A2A、
TeamRegistry 和其他 AgentMailbox/MailMessage 调用方仍列在精确 allowlist 中。
下一步必须逐入口将其改为 AgentMessageService 提交，并为每个入口补 fail-closed、
幂等、跨 scope 拒绝和 Evidence 反查测试。
