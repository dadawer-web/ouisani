# 2026-09-08 非 soak 外部边界收口复验

## 结论

本记录针对 Neuron 的主产品推进路线（`NEURON_DEVELOPMENT_ROADMAP.md`、
`NEURON_PRODUCT_ENGINEERING_MASTER_PLAN.md` 和 `NEURON_AICODING_EXECUTION_PROMPTS.md`）。
`ICAN_PROJECT_PLAN.md` 只作为回归/fixture 资料，不是本项目的产品目标或验收替代物。

状态：`PARTIAL`。

本轮完成了可以在当前机器和临时目录中真实闭环的修复与复验；Provider 已用根目录 `.env`
完成一次最小真实连通请求，但 Provider 费用/预算、外部 MCP、SSH/Slurm、Browser Remote、
Docker 和 24 小时 soak 仍为 `NOT_PROVEN`。
没有用 Fake/loopback 结果替代这些外部证明。

## 本轮完成的真实本地闭环

| 边界 | 修改/行为 | 本次证据 | 状态 |
|---|---|---|---|
| canonical Action/Evidence | 启动时注册 Builtin/HTTP Adapter；Action 需要显式 canonical identity/delegation/policy/approval context；审批完成结果写回 Approval DTO，并由 `AdapterExecutionEvidenceRepository` 反查 | `LocalAlphaHeterogeneousE2ETest.xml`、`ArtifactEvidenceApplicationServiceTest.xml`、`P4LangGraphToolGatewayProcessConformanceTest.xml` | `LOCAL_ALPHA` |
| Python/HTTP v1 | 旧 `scripts/python-http-executor.py` 增加 authenticated `/describe`、identity 校验、标准 Artifact 字段；Java 真实本地进程测试覆盖 describe/health/401/结果和脱敏 | `LegacyPythonHttpExecutorProtocolTest.xml` | `LOCAL_ALPHA` |
| 独立 Python worker ↔ Neuron | Python SDK worker 和当前 Neuron shaded Jar 作为独立进程，经 `/api/v1/adapter/` 完成生命周期；服务重启后 durable operation/run facts 仍可读取 | `python -m unittest tests.real_neuron_conformance -v`：3/3，16.172s，exit 0 | `LOCAL_ALPHA` |
| Memory/Artifact 本地 Provider | `FileMemoryContentProvider` 保存 UTF-8 正文、验证 digest、拒绝 traversal/symlink escape，并以 tombstone 保留删除事实；SQLite metadata/index 为事实源；Artifact verifier 走本地文件边界 | `FileMemoryContentProviderTest.xml` 3/3；`SqliteMemoryIndexProviderTest.xml`；`ArtifactEvidenceApplicationServiceTest.xml` | `LOCAL_ALPHA` |
| Provider 安全边界 | Provider SecretRef 解析失败在出站启动前 fail-fast；已配置外部 embedding 不再静默退化为伪造向量；费用不再按字符/字符串长度估算，只接受 Provider usage/cost | `ProviderRuntimeConfigTest.xml` 5/5；`OpenAiAdapterUsageTest.xml`；`RoleSelectorTest.xml` 18/18 | `PASS`（代码/离线证据） |
| 本地启动 | 临时空数据根、schema migration、Builtin + 本地 HTTP stub describe/health/register/AVAILABLE、健康检查和安全停止 | `start-local.ps1 -Port 20918 -HttpStubPort 28291 -DataRoot <临时目录> -NoFrontendCheck`：schema 46，Java 21，两个 Adapter 握手通过，停止 exit 0 | `LOCAL_ALPHA` |

## 本次门禁命令与结果

### 后端

命令均在 `E:\ouisani\neuron-java` 执行；只为当前进程设置 Java 21：

```powershell
$env:JAVA_HOME='D:\JDKS'
$env:Path="$env:JAVA_HOME\bin;" + (($env:Path -split ';' | Where-Object { $_ -and ($_ -notmatch 'Java\\jdk-17') }) -join ';')
mvn -q clean test
mvn -q -DskipTests compile
mvn -q -DskipTests package
```

结果：

```text
mvn -q clean test       exit 0
fresh Surefire XML      390 files, 2373 tests, 0 failures, 0 errors, 11 skips
mvn -q -DskipTests compile  exit 0
mvn -q -DskipTests package  exit 0
```

11 个 skip 来自没有外部主机/容器/本地模型的集成测试：`ModalExecutorIntegrationTest`、
`ScpFileTransferIntegrationTest`、`SlurmExecutorIntegrationTest`、`SshExecutorIntegrationTest`、
`LocalOnnxEmbedderTest` 的外部项和 `B1OomDataCollectorTest`。它们没有被改成通过，也没有把
benchmark 放进普通门禁；`pom.xml` 的 `benchmarks` 与 `p3-09-soak` 都是显式 profile。

本次 clean 后的短故障注入报告位于
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.application.P309FaultInjectionShortTest.xml`，
其 `Report[...]` 为：`iterations=20`、`safeBoundarySuccesses=240`、`duplicateSideEffects=0`、
`oldAuthorizationReuse=0`、`lostFacts=0`、`permanentRunning=0`、`rateLimitSelfHealingCalls=0`、
`replacementEvidenceIncomplete=0`；12 类场景各执行 20 次。该报告是短 CI 结果，不是 24 小时
soak 结果。

### Python 与真实本地 Java operation boundary

```powershell
cd E:\ouisani\aios-sdk-python
python -m unittest discover -s tests -t .
python -m unittest tests.real_neuron_conformance -v
```

结果：标准 SDK 测试 `37/37`，exit 0；真实本地 Neuron 进程边界 `3/3`，exit 0。
测试使用独立 Python worker、当前 Java 进程、loopback、随机短期进程 Secret 和临时 SQLite；
不访问公网、真实 Provider 或用户数据。

### 前端

`E:\ouisani\neuron-workflow-ui` 的本次结果：

```text
npm run check    exit 0
npm run lint     exit 0
npm run test:run exit 0 — 20 files, 47 tests
npm run build    exit 0 — Vite 6.4.3
```

构建只产生既有 dynamic-import/chunk-size warning，没有失败；没有把 `node_modules` 或 `dist`
纳入交付。

### 工具链和外部边界诊断

默认 PATH 的只读诊断仍显示首个 Java 为 `C:\Users\lone\Java\jdk-17\bin\java.exe`；
Maven JVM 实际为 Java 21。使用上面的进程级 Java 21 顺序后诊断为：Java 21、Maven JVM 21、
Node `v24.19.0`、npm `11.6.2`，exit 0。系统 PATH 没有被修改。

```powershell
cd E:\ouisani
.\scripts\doctor-external-boundaries.ps1 -CheckDocker
# 默认 PATH：exit 3（直接 java=17；只读诊断）

# 在显式 Java 21 进程中重复执行同一命令
.\scripts\doctor-external-boundaries.ps1 -CheckDocker
# exit 0；外部边界仍逐项打印 NOT_PROVEN，不会被当作 PASS
```

当前自动诊断未加载仓库 `.env`，所以它把 Provider 标为 `NOT_PROVEN`；单请求复验已证明 Provider
连通性为 `PASS`，费用/预算仍为 `NOT_PROVEN`。HTTP 外部 endpoint、MCP、SSH/Slurm 为
`NOT_PROVEN`；本地 Artifact/Memory
为 `LOCAL_ALPHA`；Docker daemon 为 `NOT_PROVEN`；24 小时 soak 为 `NOT_PROVEN`。

## 仍未完成且不能靠代码伪造的输入

| 项目 | 当前状态 | 缺什么 | 影响 |
|---|---|---|---|
| 真实 Provider 连通性 | `PASS`（单请求） | 根 `.env` 中的 OpenAI-compatible endpoint/model/key 已经由用户授权使用 | 只证明一次非生产请求；不等于完整 Mission/Run 账单 |
| 真实 Provider 费用/预算 | `NOT_PROVEN` | Provider 本次只返回 token usage，没有 cost；尚无可核验账单/预算事实 | 页面必须继续显示 `UNKNOWN` |
| 外部 HTTP Executor | `LOCAL_ALPHA`，外部部署 `NOT_PROVEN` | 独立部署 endpoint、executor identity 和 SecretRef；本机已有 loopback worker 只证明协议 | 不能扩展为生产/远程 Executor |
| MCP | `NOT_PROVEN` | endpoint、server identity、trust anchor、credential、schema digest | 不能证明真实 server discovery/call |
| SSH/Slurm | `NOT_PROVEN` | approved host/user/key Ref、固定 known_hosts、partition/account | 不能证明远程执行 |
| Browser Remote | `NOT_PROVEN` | 真实绑定端点、身份和可审计控制通道 | 普通浏览器/Vite 不构成 Remote 证明 |
| Docker | `NOT_PROVEN` | 可用 Docker daemon；本次 `-CheckDocker` 未启动容器 | 不能证明容器路径 |
| P3-09 24h | `NOT_PROVEN` | 按用户要求未启动 86400 秒 profile | 短 CI 结果不能替代 soak |
| 全产品治理 | `NOT_PROVEN` | `SIDE_EFFECT_PATHS.md` 中仍有精确 legacy Process/Remote/Browser/VFS/编排入口 | 默认 local 旁路测试为 0，不等于全历史入口已迁移 |

## 结论边界

本轮已修复“旧 Python HTTP worker 404/协议不兼容”、Provider 配置 fail-open/伪造费用路径、
本地 Memory/Artifact 的无正文假象，以及本地 canonical Action 结果/Evidence 回写缺口。
真实外部 Provider、外部 MCP/SSH/Slurm/Browser、Docker 和全产品 legacy 治理仍不能在没有
端点、凭据、主机或 daemon 的情况下标记 `PASS`；24 小时 soak 明确未运行。

## 2026-09-08 真实 Provider 单请求证据

操作者明确要求使用仓库根目录 `.env`。只在当前 Java 进程中读取
`OPENAI_BASE_URL`、`OPENAI_MODEL` 和 `OPENAI_API_KEY`，未打印或写回密钥：

```powershell
cd E:\ouisani\neuron-java
# 将 .env 的非空值仅注入当前进程后执行
jshell --class-path target\aios.jar
```

实际结果：endpoint host 为 `api.siliconflow.cn`，model 为
`Qwen/Qwen2.5-72B-Instruct`，请求返回 `OK`，`LlmUsage` 为 `inputTokens=29`、
`outputTokens=1`、`cost=null`，退出码 0。该调用证明真实 Provider endpoint/model/key
可用，但不证明 Neuron 已取得 Provider 账单金额；因为 Provider 未返回 cost，成本仍显示
`UNKNOWN`。没有调用工具、MCP、SSH、Slurm、Browser 或 Docker。

## 2026-09-08 真实 Provider Run/Application 边界复验

本次把根目录 `.env` 中已授权的 OpenAI-compatible Provider 接入真实的
`RunApplicationService → ExecutorRouter → AdapterExecutionService → ProviderAgentAdapter`
边界。真实 Provider 只在审批消费之后调用；测试使用临时 SQLite、临时 ResourceSpace 和固定
非代码 Plan，不调用 Tool 或其它副作用。

```powershell
cd E:\ouisani\neuron-java
$env:JAVA_HOME='D:\JDKS'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
mvn '-Dtest=RealProviderRunBoundaryTest' '-Daios.real.provider.run=true' test
```

结果：Java 21、`BUILD SUCCESS`，`RealProviderRunBoundaryTest` `1/1`，0 failure、0 error、
0 skipped；本次测试结束时间为 `2026-09-08T21:24:58+08:00`，报告为
`neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.RealProviderRunBoundaryTest.xml`。
真实 endpoint host 为 `api.siliconflow.cn`，model 为 `Qwen/Qwen2.5-72B-Instruct`；Provider
返回可用的 token usage，没有返回 cost，因此成本仍为 `UNKNOWN`。

验证链条：

* `execute` 首先返回 `WAITING_APPROVAL`，Provider 调用计数为 0；未消费授权不会触发网络请求。
* `ALLOW_ONCE` 消费后继续同一 Run，真实 Provider 调用计数恰为 1；Provider 线程实际收到
  organization、run、node、agentInstance、executor、action 和 `llm.inference` operation
  的 `ProviderCallContext`。
* 结果写回 `AdapterExecutionService` 的 Result fact；`ActionLedger` 为 `COMPLETED` 并保存
  resultRef。按 action 反查的 Evidence 同时返回 route、action、delegation、policy decision、
  approval 和 result，状态为 `VERIFIED`；UsageFact 保存真实 token usage。
* 外部 Run/Node/Action ID 较长时，审批 decision ID 保持可审计短 ID；超过稳定 ID 上限时使用
  引用哈希，不把输入正文或 Secret 写入 ID、日志或 Evidence。

本测试是受显式 `aios.real.provider.run` 开关保护的真实网络集成测试；普通 `mvn test` 不访问
Provider。`CountingProvider` 仅用于计数和捕获上下文，模型调用仍委托给真实 `OpenAiAdapter`；
它不是 Provider 替身。该切片对“真实 Provider 经 Run/Application boundary 完成
ALLOW_ONCE → Action → Result → Evidence 回写”记为 `PASS`，但不升级真实成本/预算、生产
Provider 稳定性、Artifact 正文、MCP、远程 Executor 或全产品治理结论。
