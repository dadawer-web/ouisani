# P4-05 MCP Gateway 的受治理接入

状态：`PASS`（离线确定性 conformance 与现有 canonical MCP boundary；真实外部 MCP 仍单独标记 `NOT_PROVEN`）。

## 边界

`GovernedMcpGateway` 是 MCP 的唯一新 application boundary。它只接受构造时固定的
`DiscoveryPort`、`CallPort`、服务器 identity、`SecretRef` 和只读能力验证器；不读取
`McpClientRegistry` 的 client map，不从自然语言或 MCP 自报字符串推断治理等级。

发现流程为：

1. canonical discovery context 与连接状态校验；
2. 解析 `tools/list`，拒绝缺失/不兼容 JSON Schema；
3. 对每个工具生成 `McpCapabilityDescriptor v1.0`，保存 server identity、protocol
   version、输入 schema digest 和 governance boundary；
4. 形成不可变 `McpCapabilityManifest`。已有 manifest 的 digest 变化返回
   `mcp_schema_changed`，旧快照继续有效，不静默换审批面。

执行流程为：

1. 仅从当前 manifest 查找工具；未知工具、连接断开、缺失 schema digest、非法参数和
   非 canonical 写调用均在远端触达前拒绝；
2. 根据 JSON Schema 校验并按对象键排序规范化参数；
3. 用规范化 MCP JSON-RPC message 物化 `ActionEnvelope`，重新计算 action digest；
4. 通过 `EvidenceFactory` 生成并反查 Route/Action/Result scope；
5. `CallPort.governed(...)` 将请求交给现有 `GovernedMcpHttpTransport`，由
   ActionGate、Delegation、Approval、Action Ledger 和 Evidence boundary 决定是否触达 MCP；
6. 调用结果必须有连接状态、当前 schema digest 和唯一 response id。超时、schema 漂移、
   重复 response、缺失 response id 和断线均失败关闭；Gateway 不自动重试。

凭据只以 `core.controlplane.domain.resource.SecretRef` 传过 `CallRequest`。Capability
wire DTO、Action summary、错误和结果摘要不保存/输出凭据正文；MCP Server 自报的
`readOnly` annotation 不被信任，只有宿主 `ReadOnlyVerifier` 通过时才可得到
`VERIFIED_READ_ONLY`。无法拦截 Server 内部副作用的工具最高为 `MANAGED`，不能标记
`GOVERNED`。

## 证据

本次测试命令（Java 21、Windows、无公网）为：

```powershell
cd E:\ouisani
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn -q -pl neuron-java -am "-Dtest=McpGatewayConformanceTest,GovernedMcpHttpTransportTest,McpClientCanonicalBoundaryTest,McpDiscoveryCanonicalBoundaryTest,SideEffectArchitectureTest,DefaultProfileSideEffectArchitectureTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

本次报告：

- `McpGatewayConformanceTest`：7/7，0 failure/error/skipped；覆盖 descriptor、规范化
  digest、unknown tool、非法 schema/identity、schema change、断线、timeout、重复 response、
  Secret 脱敏和不受管写入；使用恶意 Fake MCP Server。
- `GovernedMcpHttpTransportTest`：26/26，0 failure/error/skipped；覆盖真实
  `ActionGate`/Approval/Action Ledger/Evidence loopback boundary、拒绝和重复副作用计数。
- `McpClientCanonicalBoundaryTest`：16/16；`McpDiscoveryCanonicalBoundaryTest`：4/4；
  `SideEffectArchitectureTest`：3/3；`DefaultProfileSideEffectArchitectureTest`：2/2；合计 58/58。
- 本次 XML 报告写入 `neuron-java/target/surefire-reports/`，时间戳为
  `2026-09-05 22:42:42 +08:00`；`mvn -q -pl neuron-java -am -DskipTests compile`
  与 `git diff --check` 均为 exit 0。

`McpClientRegistry#configureGovernedMcpGatewayBindings` 仅发布显式不可变 gateway
bindings；`discoverCapabilitiesGoverned`/`executeGoverned` 缺 binding 时结构化拒绝，
不会回退到旧 client、工具目录或 global Registry。

## 独立进程补充证据

独立进程补充见 [`p4-05-process-conformance.md`](p4-05-process-conformance.md)：
Java 生产 MCP client 已连接独立 Python MCP 子进程，独立 Python Executor SDK worker
也已连接真实本地 Neuron Jar。补充回归为 59/59，未访问公网；原本的 loopback/Fake
结果没有被扩大为第三方生产 MCP 证明。

## 未证明项

真实外部 MCP、真实 Provider、Linux/macOS、远程 TLS/信任锚、跨 JVM exactly-once、
MCP Server 内部副作用的完整可拦截性和凭据代理的生产实现仍为 `NOT_PROVEN`；不得用
本地独立进程结果替代这些证明。
