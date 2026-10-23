# Neuron Public Contract v1 Compatibility Matrix

状态：`P4-01 PASS`。三项协议分别冻结后，下面的兼容边界由契约测试覆盖；这不是对外部 Provider 或生产 Executor 的 conformance 认证。

| 契约 | 规范源/生成物 | v1 行为 | 证据 |
|---|---|---|---|
| Agent Adapter | `neuron-java/src/main/resources/contracts/agent-adapter/v1/agent-adapter-v1.schema.json` | Preview operation 通过 `PreviewToV1Adapter` 映射；重复命令按旧 adapter 结果幂等；不支持 checkpoint/resume 显式返回 `UNSUPPORTED_CAPABILITY`；治理只保留 declared/unverified | `AgentAdapterV1SchemaTest`、`PreviewToV1AdapterTest` |
| Control Plane Event | `neuron-java/src/main/resources/contracts/control-plane-event/v1/control-plane-event-v1.schema.json` | `eventId` 全局去重；同一 Run 使用单调 sequence；关联 ID 按 type 矩阵校验；未知可选字段可忽略；缺失适用 ID 拒绝 | `ControlPlaneEventV1SchemaTest`、`ControlPlaneEventTest` |
| REST | `docs/contracts/rest-v1.routes.json` → `scripts/generate_public_contracts.py` → `neuron-java/src/main/resources/contracts/rest/v1/openapi.json` | `/api/v1` 使用 Bearer session；命令使用 `Idempotency-Key`；cursor 不透明；401/403/409 使用 `ErrorResponse`；旧 `/api/*` 通过 `x-legacyPath` 记录 adapter 映射 | `RestV1OpenApiContractTest`、`ApiV1ContractTest`、既有 Route 架构测试 |

## 版本规则

- 同一 major 版本只可增加可选字段；读取方忽略未知字段。
- 删除、重命名或改变语义必须进入下一个 major 版本，并保留迁移说明。
- Event `schemaVersion`、`eventId`、`sequence`、`timestamp`、`traceId` 和适用关联 ID 不可静默降级。
- REST 命令的相同作用域、相同 key 和相同 digest 返回原结果；digest 或作用域变化返回结构化冲突。
- `PreviewToV1Adapter` 每个响应带结构化 `PREVIEW_PROTOCOL_DEPRECATED`，但不延长 Preview 的安全能力，也不把 Adapter 自报治理等级升级为 VERIFIED。

## 跨语言 golden

`python scripts/generate_public_contracts.py` 从 Java Adapter golden 生成 `docs/contracts/fixtures/typescript/agent-adapter-v1` 和 `docs/contracts/fixtures/python/agent-adapter-v1`。`PreviewToV1AdapterTest` 对 Java、TypeScript、Python 三份 JSON 做语义 round-trip 比较；这些 fixture 不代表 Python SDK，SDK 由 `P4-02` 单独交付。
