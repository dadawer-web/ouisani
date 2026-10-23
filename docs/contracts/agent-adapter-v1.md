# Agent Adapter Protocol v1

状态：`P4-01 PASS`。Adapter Schema（A）、Control Plane Event（B）、REST/OpenAPI（C）和 Preview 兼容/golden 矩阵（D）均已冻结并通过离线契约测试。

规范源文件：

`neuron-java/src/main/resources/contracts/agent-adapter/v1/agent-adapter-v1.schema.json`

该 schema 描述 transport-neutral JSON，不暴露 Java 类名、SQLite 列、QueryEngine、具体模型或 Provider 名称。`schemaVersion=1.0` 是首个稳定版本；同版本新增字段必须是可选字段，读取方必须忽略未知字段。删除、重命名或改变既有字段语义必须升版本。

## 消息形状

每条消息都有顶层 `schemaVersion`、`messageType` 和 `payload`。支持：

- `describe`：协议、Capability、限制、治理声明和可验证证据；
- `health`：状态、负载、观测时间和 trace；
- `start`：组织、Run、Node、身份、Assignment、Lease、资源范围和预算；
- `events`：Run 作用域的 cursor、eventId、sequence 和结构化事件；
- `cancel`：幂等取消请求和确认结果；
- `checkpoint` / `resume`：显式能力；不支持时返回 `UNSUPPORTED_CAPABILITY`，不能依赖异常探测；
- `result`：结构化状态、Artifact/Evidence 引用、usage/budget 和错误。

参数正文只允许进入受控的 `inputs`；Action 使用摘要、目标和 `actionDigest`，不得把 Secret 放入消息、日志或错误详情。

## 操作语义

以下是 v1 的默认语义。Adapter 可在 `describe.response.payload.semantics` 中声明更严格的限制，但不能放宽安全边界。

| 操作 | 默认超时 | 重试 | 幂等边界 |
|---|---:|---|---|
| `start` | 30 秒 | `SAFE_ONLY`，最多 2 次 | `idempotencyKey + runId` |
| `events` | 10 秒 | `BOUNDED`，最多 3 次 | `requestId + runId + cursor` |
| `cancel` | 10 秒 | `SAFE_ONLY`，最多 2 次 | `idempotencyKey + runId` |
| `checkpoint` | 30 秒 | 不重试 | `idempotencyKey + runId` |
| `resume` | 30 秒 | 不重试 | `idempotencyKey + runId + checkpointId` |
| `result` | 10 秒 | `BOUNDED`，最多 3 次 | `requestId + runId` |
| `health` | 2 秒 | `BOUNDED`，最多 2 次 | `requestId + executorId` |

`events` 以 `sequence` 排序，使用 `eventId` 去重；断线只能从 cursor 继续。重复命令返回原结果，复用不同 digest 或不同作用域的 key 返回结构化冲突。

## 治理等级

Adapter 只能提交 `declaredLevel`。控制平面只把 `verificationStatus=VERIFIED` 且 `verificationMethod=NEURON_CONFORMANCE_V1` 的结果作为已证明等级。`GOVERNED` 至少需要 `ACTION_GATE`、`ACTION_LEDGER` 和 `AUDIT_EVIDENCE`，`RECOVERABLE` 还必须有 `CHECKPOINT_VERIFIED` 与 `RESUME_REAUTHENTICATED`。

因此，`MANAGED` 或更高等级不是任意字符串，也不能由 Adapter 单方面升级。

## 可复制验证

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=AgentAdapterV1SchemaTest" test
```

Preview→v1 兼容 facade 位于 `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/adapter/PreviewToV1Adapter.java`，保留旧 Preview port，不修改 Runtime。跨语言 fixture 位于 `docs/contracts/fixtures/{typescript,python}/agent-adapter-v1`，由 `scripts/generate_public_contracts.py` 从 Java golden 生成，不手工编辑。完整兼容矩阵见 `docs/contracts/compatibility-matrix-v1.md`。

## P4-01 全量验证

```powershell
cd E:\ouisani
python scripts/generate_public_contracts.py
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=AgentAdapterV1SchemaTest,ControlPlaneEventV1SchemaTest,RestV1OpenApiContractTest,PreviewToV1AdapterTest,ApiV1ContractTest,ApiV1ContractArchitectureTest" test
```
