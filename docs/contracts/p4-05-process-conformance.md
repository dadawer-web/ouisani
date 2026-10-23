# P4-05 独立 MCP/Python Executor 进程 Conformance

状态：`PASS`（Windows/Java 21/本机 loopback 的真实独立进程证据；真实第三方 MCP、外网和生产凭据仍为 `NOT_PROVEN`）。

## 证明边界

本切片包含两条不同的进程边界：

1. `McpPythonProcessConformanceTest` 启动独立的标准库 Python MCP HTTP
   Server 子进程。Java 生产代码使用 `McpClient`、`McpHttpTransport`、
   `DurableMcpHttpConnectionBoundary`、`GovernedMcpToolDiscovery`、
   `GovernedMcpHttpTransport` 和 `GovernedMcpGateway` 连接它；不是 Java 内存
   Fake transport。
2. `tests.real_neuron_conformance` 启动真实 Neuron shaded Jar，再启动独立的
   Python Executor SDK worker 和 Java SDK worker；两者通过 `/api/v1/adapter/`
   真实 REST operation boundary 完成 describe/register/health/start/events/cancel/result。

两条链路都只绑定 `127.0.0.1`，使用临时数据根、临时 SQLite 和每次随机生成的
短期 Secret。MCP 进程不访问公网、不调用 Provider，且不把 Authorization 或请求体写入
日志。

## MCP 进程验收

生产边界在远端触达前验证：

- `tools/list` 的 server identity、protocol 和 input schema digest；schema 变化返回
  `mcp_schema_changed`，旧 manifest 不被静默替换。
- `read_value` 通过固定的 Action/Delegation/Policy/Evidence context，真实外部
  Python 进程返回结构化结果，Action Ledger 为 `COMPLETED`。
- `write_value` 使用需要审批的 PermissionChecker；没有审批订阅者时 Action Gate
  fail-closed，Python 进程 `writeCalls` 保持 `0`。
- 第二次返回已使用过的 response id 时，MCP client 将调用置为 `action_in_doubt`，
  不自动重试；断开连接返回 `mcp_connection_unavailable`。
- Java 测试按 action 反查 Route/Action/Result Evidence，验证 executor、delegation
  和结果 actionId；随机 Secret 不在 Python server log 中。

## 可复制命令与结果

在 Windows PowerShell：

```powershell
cd E:\ouisani
$env:Path = 'D:\JDKS\bin;' + $env:Path
.\scripts\run-p4-05-process-conformance.ps1
```

本次实际结果（2026-09-05，Java 21，Python 3.13.3）：

- `McpPythonProcessConformanceTest`：1/1，0 failure/error/skipped；最后一次组合回归报告
  `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.action.McpPythonProcessConformanceTest.xml`，写入 `2026-09-05 23:14:00 +08:00`。
- 组合 P4-05 回归（MCP process、Gateway、HTTP transport、client/discovery boundary、
  side-effect architecture 和 default-profile architecture）：59/59，0
  failure/error/skipped；`mvn` exit 0。
- 独立 Python Executor ↔ 真实 Neuron Jar：`tests.real_neuron_conformance` 3/3，
  0 failure/error/skipped，`unittest` 用时 16.620 秒；包含服务重启后 durable
  operation/run facts、401 fail-closed 和未知可选字段兼容。
- 统一脚本中的 SDK worker `test-compile`、Neuron Jar `package` 和上述两组测试均
  exit 0；脚本没有安装依赖、访问公网或修改用户数据。
- `git diff --check` exit 0；测试产物仍在 `target`，没有提交数据库、日志、token 或
  Python 运行数据。

Linux/macOS `.sh` 入口已提供但本机未执行，保持 `NOT_PROVEN`，不能由 Windows 结果推导。

## 仍未证明

本证据不等于真实第三方 MCP Server、远程 TLS/信任锚、凭据代理生产部署、MCP Server
内部副作用可完全拦截、跨 JVM exactly-once 或真实 Provider 成本/限流已通过。下一步应
在不改变 canonical boundary 的前提下接入受控的真实外部 MCP/Python Executor 环境，
并单独记录其凭据、网络和跨主机证据。
