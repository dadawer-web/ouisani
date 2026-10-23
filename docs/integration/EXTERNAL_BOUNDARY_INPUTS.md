# Neuron 外部边界输入与真实验收条件

本文件把 Neuron 主推进文档中的“可插拔 Provider / Executor / Tool / Resource”边界和本机可提供的证据分开。Neuron 的产品目标是本地优先、Provider/框架无关的控制平面；iCAN 只作为确定性 fixture/回归样例，不是 Neuron 的替代产品或验收标准。

## 状态约定

| 状态 | 含义 |
| --- | --- |
| `PASS` | 本机真实实现和本次命令都成功；不等于外部生产可用。 |
| `LOCAL_ALPHA` | 使用本机真实进程/文件/SQLite，但不是外部生产系统。 |
| `MOCK_ONLY` | 仅用于单元测试、故障注入或协议回归。 |
| `NOT_PROVEN` | 缺真实配置、外部服务或本次没有运行；不能写成通过。 |

## 需要用户/部署环境提供的边界

### 1. Provider、费用和调用授权

`NeuronConfig` 只保存非 Secret 配置和 `SecretRef`。优先级是命令行 > 环境变量 > 配置文件 > 安全默认值。真实 Provider 必须在 `team` 或显式 `experimental` profile 中启用，并在启动前具备：

```text
AIOS_PROFILE=team|experimental
AIOS_PROVIDER_ENABLED=true
AIOS_PROVIDER_ID=openai                 # 已安装驱动的稳定 provider id
AIOS_PROVIDER_ENDPOINT=https://...      # 不带 query/fragment
AIOS_PROVIDER_MODEL=...
AIOS_PROVIDER_SECRET_REF=env:provider:OPENAI_API_KEY
OPENAI_API_KEY=<由外部 Secret Manager 注入的进程环境变量>
```

也可以把 `AIOS_PROVIDER_SECRET_REF` 指向受支持的 `handle:`、`file:` 或 `exec:` SecretRef；引用可以进入配置和诊断，Secret 正文只能在出站驱动构造请求的瞬间解析。不要把 key 放进命令历史、`.env`、Mission、Prompt、事件、日志或 SQLite。

Provider 只有返回 `usage`（输入/输出 token，以及带 currency 的实际 cost）时才会生成成本事实；Neuron 不从字符数或模型名估算费用。调用仍必须携带 canonical Organization/Run/AgentInstance/Delegation/PolicyDecision/Approval context；Provider 的健康检查或 API key 本身不能授予 Tool 权限。

当前代码具备 `ProviderRuntimeConfig`、`ProviderCredentialResolver`、`OpenAiAdapter` 和 Durable provider circuit boundary。没有真实 endpoint/key 时，结果是 `NOT_PROVEN`，成本应显示 `UNKNOWN`；不得用 deterministic embedding 或 Fake Provider 冒充外部费用证据。

2026-09-08 复验：Provider SecretRef 在 `env:`、`file:`、`handle:` 和受控 `exec:` 形式统一
走现有解析边界；本地 HTTP Adapter 同样支持 typed SecretRef，旧的裸环境变量名只作为兼容
输入。SecretRef 解析失败在 Provider/Adapter 出站启动前 fail-fast。没有凭据时不会尝试真实
出站请求，也不会用本地 deterministic 值生成费用或向量事实。

### 2. 独立 HTTP/Python Executor

Java `HttpAgentAdapter` 和旧 `neuron-java/scripts/python-http-executor.py` 使用同一 loopback 协议：

```text
GET  /describe
GET  /health
POST /runs
GET  /runs/{runId}/events?cursor=...
GET  /runs/{runId}/result
POST /runs/{runId}/cancel
Authorization: Bearer <SecretRef 解析出的短期凭据>
```

部署真实 worker 时提供：

```text
AIOS_LOCAL_HTTP_ADAPTER_ENDPOINT=http://127.0.0.1:<port>/
AIOS_LOCAL_HTTP_ADAPTER_SECRET_REF=HTTP_EXECUTOR_TOKEN
HTTP_EXECUTOR_TOKEN=<外部 Secret Manager 注入>
AIOS_LOCAL_HTTP_ADAPTER_NODE_ID=<稳定 node id>
```

`/describe` 必须返回与注册一致的 `executorId`、`adapterType`、`protocolVersion`、Capability Manifest 和治理声明；事件/结果必须回显并通过 `executorId`、`runId`、`nodeId`、Lease、`eventId`、`schemaVersion` 校验。没有独立进程和真实 endpoint 时最多是 `LOCAL_ALPHA` 或 `NOT_PROVEN`。本仓库的 Node/Python stub 只用于离线测试，不是外部 Executor 证明。

### 3. MCP

需要一个由操作者批准的 MCP server binding：

```text
AIOS_MCP_ENDPOINT=https://.../mcp
AIOS_MCP_SERVER_ID=<稳定 server identity>
AIOS_MCP_TRUST_ANCHOR_REF=env:mcp:MCP_TRUST_ANCHOR
AIOS_MCP_CREDENTIAL_REF=env:mcp:MCP_CREDENTIAL
MCP_TRUST_ANCHOR=<Secret Manager 注入的信任锚/证书指纹材料>
MCP_CREDENTIAL=<Secret Manager 注入的短期凭据>
```

还需要 discovery 得到的 schema digest 和明确的只读/写入治理边界。Server identity、endpoint、schema digest、SecretRef 只能作为 binding 元数据；凭据正文不能进入 Agent prompt、事件、错误正文或日志。断线、schema digest 变化、未知 tool、重复 response 和过期 Action context 必须拒绝。无法拦截 Server 内部副作用时最高是 `MANAGED`，不能宣称 `GOVERNED`。

当前 MCP 类、信任锚和 canonical gateway 具备离线边界测试；没有真实 MCP server、trust anchor 和 credential 时是 `NOT_PROVEN`。

### 4. SSH / Slurm

需要由操作者指定、可验证的主机和主机密钥边界：

```text
AIOS_SSH_HOST=<approved host>
AIOS_SSH_USER=<approved user>
AIOS_SSH_PORT=22
AIOS_SSH_KEY_REF=env:ssh:SSH_PRIVATE_KEY
AIOS_SSH_KNOWN_HOSTS=<只读、版本化 known_hosts 的绝对路径>
AIOS_SLURM_PARTITION=<approved partition>       # 使用 Slurm 时
AIOS_SLURM_ACCOUNT=<approved account>           # 使用 Slurm 时
SSH_PRIVATE_KEY=<Secret Manager 注入，不写入配置文件>
```

必须在受治理叶子中使用 `StrictHostKeyChecking=yes`、`BatchMode=yes`、明确 timeout、ResourceSpace/Policy scope 和 Action Ledger。不能通过当前用户 `~/.ssh/config`、未知 host key 或交互式密码提示绕过。没有明确主机、用户、密钥、known-hosts 和审批授权时保持 `NOT_PROVEN`；本仓库不会替用户生成或接受未知 host key。

### 5. Browser / Remote

需要一个显式绑定的本地或远程浏览器端点、身份和可审计控制通道。普通浏览器刷新或本地 Vite 页面不能证明 Remote Browser；页面事件也不能替代 Action/Evidence。当前默认 local profile 不装配此类危险模块，缺端点和授权时为 `NOT_PROVEN`。

### 6. Artifact verifier 与 Memory Provider

默认本地 composition 已接入真实本地边界：

```text
<database-parent>/memory-content/       # UTF-8 Memory 正文，SQLite 只存引用/摘要
SQLite: MemoryMetadataRepository        # 作用域、版本、来源和状态事实
SQLite: SqliteMemoryIndexProvider       # 本地可查询索引事实
FileArtifactContentVerifier + FileResourceConnector
```

本地 File provider 会校验 content digest、拒绝路径穿越/符号链接越界，并用 tombstone 保留删除证据。它证明的是 `LOCAL_ALPHA` 文件/SQLite 行为，不是向量数据库、对象存储或外部 Artifact verifier。若配置外部内容/索引 Provider，必须通过构造器注入同等的 `contentRef`、digest、scope、sourceRefs 和错误语义；Provider 失败返回 `EVIDENCE_GAP`/拒绝，不补造正文或索引成功。

### 7. Docker

容器路径需要实际可用的 Docker daemon，并且操作者明确授权：

```text
docker info
docker version
```

默认 Compose 不需要、不挂载 Docker Socket、不使用 `latest` 和固定 Secret。没有 daemon 时不能把 Docker build context 修复或 Compose 文件存在写成容器启动证据；状态为 `NOT_PROVEN`。

## 当前真实边界结论

| 边界 | 当前可交付证据 | 真实外部状态 |
| --- | --- | --- |
| Builtin + 本地 HTTP/Python | Java 21、临时 SQLite、临时 ResourceSpace、独立 loopback worker、ALLOW_ONCE/Result/Evidence 回写 | `LOCAL_ALPHA`；不等于生产 Executor |
| Provider endpoint/model/key | 根目录 `.env` 已授权做过一次真实 OpenAI-compatible 请求；SecretRef/环境变量解析、401 fail-closed、usage/circuit 代码 | 连通性 `PASS`（单请求、非生产）；cost/budget 未返回，仍 `NOT_PROVEN` |
| MCP | canonical discovery/call gateway 和负面测试 | 无真实 server/trust anchor/credential，`NOT_PROVEN` |
| SSH/Slurm | 受治理适配器和拒绝边界 | 无 approved host/key/known-hosts，`NOT_PROVEN` |
| Browser Remote | 默认不装配/拒绝边界 | 无真实端点，`NOT_PROVEN` |
| Artifact/Memory | 本地文件正文、digest verifier、SQLite metadata/index | 外部 verifier/vector/index `NOT_PROVEN` |
| Docker | 配置/扫描边界 | 未确认 Docker daemon，`NOT_PROVEN` |
| P3-09 24 小时 soak | 短 CI 故障注入 | 本次不运行 24 小时，`NOT_PROVEN` |

## 2026-09-08 真实 Provider Run/Application boundary

已用用户授权的仓库根 `.env` 在单次 Java 21 进程内解析 endpoint/model/key，并把 Provider
接入真实的 `RunApplicationService → ExecutorRouter → AdapterExecutionService`。测试命令：

```powershell
cd E:\ouisani\neuron-java
$env:JAVA_HOME='D:\JDKS'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
mvn '-Dtest=RealProviderRunBoundaryTest' '-Daios.real.provider.run=true' test
```

本次结果：`1/1`、0 failure/error/skipped、Java 21、`BUILD SUCCESS`。测试先证明无审批时
Provider 请求数为 0，再消费同一 action digest 的 `ALLOW_ONCE`，真实 Provider 请求数为 1，
并断言 Provider 实际接收 canonical `ProviderCallContext`。ActionLedger、Result fact、
UsageFact 和 Evidence 反查均通过；报告位于
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.RealProviderRunBoundaryTest.xml`。

这不是生产账单证明：Provider 返回 token usage 但没有 cost，费用/预算仍为 `UNKNOWN`；
测试没有执行 Tool/MCP/SSH/Slurm/Browser/Docker，普通 Maven 门禁也不会触发网络调用。

缺少上述外部输入时，能修的是安全边界、配置校验、协议、持久事实和离线回归；不能凭代码或 fixture 宣称真实 Provider、真实远程节点、生产成本或 24 小时恢复通过。

## 2026-09-08 非 soak 复验

Neuron 主产品路线的本地可复现闭环已重新验证：Java 21 下 `mvn -q clean test` 为 2373
tests、0 failure、0 error、11 skips，`mvn -q -DskipTests compile/package` 均 exit 0；
Python SDK 为 37/37，`tests.real_neuron_conformance` 为 3/3，包含真实本地 Neuron 进程重启
后的 durable operation/run facts；前端 `check/lint/test/build` 均 exit 0（20 个文件、47 个
测试）。本地空目录启动产生 schema 46，Builtin 与 HTTP Adapter 均握手并安全停止。

外部 Provider/MCP/SSH/Slurm/Browser/Docker 没有操作者提供的 endpoint、SecretRef、信任锚、
主机或 daemon，仍为 `NOT_PROVEN`；本地文件/SQLite Memory/Artifact 为 `LOCAL_ALPHA`。
P3-09 24 小时 profile 按要求没有启动，仍为 `NOT_PROVEN`。完整证据见
`docs/implementation/NONSOAK_EXTERNAL_BOUNDARY_RECHECK_20260908.md`。

## 2026-09-08 真实 Provider 连接复验

操作者授权使用根目录 `.env` 后，使用 Java 21 当前 shaded Jar 对其中的 OpenAI-compatible
Provider 发出一次最小请求。请求返回 `OK`，model 为 `Qwen/Qwen2.5-72B-Instruct`，Provider
返回 `inputTokens=29`、`outputTokens=1`，没有返回 cost；Secret 正文未出现在终端或报告。
因此 Provider 连通性更新为 `PASS（单请求/非生产证明）`，真实费用仍为 `NOT_PROVEN`，
页面必须继续显示 `UNKNOWN`。该请求没有执行 Tool 或其它副作用。
