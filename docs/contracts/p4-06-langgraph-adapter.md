# P4-06 LangGraph third-party Adapter

状态：`PASS`（当前 Windows/Java 21/Python 3 的独立进程 conformance）；
适配器整体仍为 `MANAGED`，但固定 host binding
`neuron.langgraph.safe-action.v1` 已通过独立真实 Neuron 进程的 `GOVERNED`
conformance。真实 Provider、远程部署和未绑定框架 Tool 的受管副作用仍保持
`NOT_PROVEN`。

## 只读选型记录

完整候选比较在 [`p4-06-framework-selection.md`](p4-06-framework-selection.md)。
本工单选择 LangGraph：当前环境中的 `langgraph 1.1.10`，可选安装，MIT 许可证，
以 `StateGraph` 表达生命周期，适合将结构化 Assignment 输入映射到事件、Result 和
Artifact。官方资料：

- [LangGraph license](https://github.com/langchain-ai/langgraph/blob/main/LICENSE)
- [LangGraph package metadata](https://github.com/langchain-ai/langgraph/blob/main/libs/langgraph/pyproject.toml)
- [LangGraph interrupt/checkpoint documentation](https://docs.langchain.com/oss/python/langgraph/interrupts)

AutoGen 的官方仓库已标为 maintenance mode；Semantic Kernel 和 CrewAI 没有被加入默认
依赖，且会扩大本仓库的运行时/依赖边界，因此没有被选中。

## 实现边界

`aios-sdk-python/examples/langgraph_adapter/adapter.py` 是独立适配器，不被 Neuron
Mission/Policy 代码导入。它使用一个确定性的 LangGraph `StateGraph`，支持：

- `data-processing`：规范化结构化文本记录并生成 JSON Artifact；
- `software-verification`：验证固定的软件 manifest 并生成 JSON Artifact。

Assignment、Lease、取消、幂等、事件 cursor、Result 和 scope 校验由 Python SDK
`ExecutorRuntime` 负责。适配器没有任意 LangChain Tool registry；Tool Action 只能经
显式注入的 `ToolActionGateway`，未注入时 fail-closed。它声明 `EVENTS`、`CANCEL`，不
声明 `CHECKPOINT`/`RESUME`。未注入 host binding 时最高治理等级为 `MANAGED`。当且仅当
宿主注入固定的 `neuron.langgraph.safe-action.v1`（Tool=`langgraph.safe_action`、
操作=`read`、目标=`resource://langgraph-safe` 和固定 schema digest）及 canonical
gateway 时，适配器才增加这一项 `GOVERNED` capability；Java 宿主会再次校验 binding，
不能由 LangGraph 自报任意工具名或 capability。

`tests/langgraph_adapter_server.py` 是仅用于 conformance 的独立 HTTP 进程。Java 测试
只使用 v1 wire DTO 连接它，不导入 LangGraph 类，也不改核心 Runtime。

## 可复制验收命令

在 Windows PowerShell：

```powershell
cd E:\ouisani
$env:Path = 'D:\JDKS\bin;' + $env:Path
.\scripts\run-p4-06-langgraph-conformance.ps1
```

脚本不会自动安装依赖；LangGraph 只应在隔离的可选环境中按
`aios-sdk-python/examples/langgraph_adapter/requirements.txt` 安装。Java 使用 workspace
reactor，确保独立 SDK artifact 先于主应用构建。

本次实测证据：

- Python `tests.test_langgraph_adapter`：11/11，0 failure/error/skipped；
- `mvn -pl neuron-java -am -Dtest=P4LangGraphAdapterConformanceTest -Dsurefire.failIfNoSpecifiedTests=false test`：1/1，0 failure/error/skipped；
- `neuron-java/target/conformance/p4-06/langgraph-process.json`：18 个公共 case，
  `declaredLevel=MANAGED`、`certifiedLevel=MANAGED`，11 个 CONNECTED/OBSERVED/MANAGED
  case 全部通过；4 个 GOVERNED 与 3 个 RECOVERABLE case 按能力边界明确失败；
- `neuron-java/target/conformance/p4-06/langgraph-safe-action.json`：固定 host binding
  的 4 个 GOVERNED case 全部通过（首次 Gate、Approval 边界、Ledger 重复动作、
  Capability 越权）；该报告只认证这一条 Tool binding，不升级整个 LangGraph 适配器；
- 同一 Java 测试还通过两个任务类型的真实独立进程 E2E，并用兼容 Java
  `ReferenceExecutor` 验证相同 Organization/Profile/Role/ResourceSpace/Policy scope
  可替换，Mission/Policy 不包含框架类名。

所有测试只使用本机 `127.0.0.1`、固定输入、内存 Artifact 引用和本地 Python/Java
进程；不访问公网、LLM、Provider、MCP 或真实用户数据。`langgraph` 导入会产生上游
deprecation warning，但不影响测试退出码。

## 已知治理缺口

1. 未绑定的任意框架 Tool 仍不装配，适配器整体不能因此升级为 `GOVERNED`；只有固定
   `langgraph.safe_action` binding 被认证。
2. 适配器未声明 `RECOVERABLE`：虽然 LangGraph 具有 checkpoint 相关 API，本示例没有把
   它映射到 Neuron 的版本化 Checkpoint/重新鉴权边界，不把第三方机制冒充阶段 3 恢复。
3. 本次是 Windows loopback 证据；Linux/macOS、远程 TLS/信任锚、真实第三方 Provider、
   外部框架 Tool 和生产凭据代理仍为 `NOT_PROVEN`。
