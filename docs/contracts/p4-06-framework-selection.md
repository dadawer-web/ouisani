# P4-06 第三方框架 Adapter 只读选型记录

记录日期：2026-09-05。此文件记录实施前的候选比较，不改变 Neuron Runtime、Mission、
Policy 或默认 Python SDK 依赖。

## 当前仓库约束

- `aios-sdk-python/pyproject.toml` 的核心 `dependencies` 为空，P4-06 不能把第三方
  框架变成默认安装依赖。
- 当前 Python 3 环境已存在 `langgraph 1.1.10` 和 `langchain 1.2.18`；Java/Python
  v1 DTO、`ExecutorRuntime` 和 P4-04 Conformance Kit 已可复用。
- Adapter 必须独立于 QueryEngine、SQLite、EventBus 和 Neuron 全局 Registry；测试只
  使用确定性输入，不启动真实 LLM 或 Provider。

## 候选比较

| 候选 | 许可证/维护状态（选型时核对） | 生命周期映射 | 事件/取消/工具边界 | 决定 |
|---|---|---|---|---|
| LangGraph Python | MIT；官方仓库和 PyPI 仍有近期发布，标为 Production/Stable；当前环境已有 1.1.10 | Assignment → graph `thread_id`；start → `invoke`；节点更新 → structured events；cancel → SDK cancellation callback | StateGraph 节点天然可观测；本 Adapter 只启用纯函数节点，任意 LangChain Tool 不自动注册；Action Gateway 仅作为显式可选注入 | **选择**：已有依赖可验证，独立边界小，可诚实标 MANAGED |
| Microsoft AutoGen | 代码 MIT，文档 CC-BY-4.0；官方已明确 maintenance mode，停止新功能 | AgentChat/Core 生命周期可映射，但多 Agent runtime 与取消/工具扩展需额外适配 | 事件能力存在，工具/代码执行面较大；维护状态不适合作为首个长期 Adapter | 不选 |
| Microsoft Semantic Kernel | MIT；官方 Python 包标为 Production/Stable，维护活跃 | Kernel/Process/Agent 生命周期可映射 | 插件/Connector 依赖较重，当前仓库没有该依赖；工具拦截与取消需要额外宿主集成 | 不选：超出本切片依赖边界 |
| CrewAI | MIT；官方仓库持续维护 | Crew/Task/Flow 可映射，但其调度和工具运行时需额外包 | 工具执行/异步任务面较宽，当前环境未安装，需引入大量间接依赖 | 不选：无法保持最小可选 profile |

## 选择与治理预判

选择 LangGraph 仅用于独立 Python Adapter 示例，目录与 Neuron 核心模块隔离。适配器
使用一个通用状态图承载两类确定性输入：非代码结构化数据处理和软件制品验证；任务类型
只存在于 Adapter 的输入/节点映射中，不进入 Mission 或 Policy 的品牌分支。

LangGraph 任意 Tool/插件路径默认禁用。若未来启用工具，必须由显式 `ToolActionGateway`
转成 Neuron ActionRequest，并在控制平面完成身份、Policy、Approval、digest 和 Ledger
验证；在此证明出现前，Adapter 最高声明 `MANAGED`，不声明 `GOVERNED`。本切片不声明
`CHECKPOINT`/`RESUME`，不把 LangGraph 的内存状态误报为 Neuron durable Checkpoint。

### 复核来源

- LangGraph [MIT license](https://github.com/langchain-ai/langgraph/blob/main/LICENSE)
  与 [package metadata](https://github.com/langchain-ai/langgraph/blob/main/libs/langgraph/pyproject.toml)。
- LangGraph 官方 [interrupt/checkpoint 文档](https://docs.langchain.com/oss/python/langgraph/interrupts)。
- AutoGen 官方仓库明确的 [maintenance mode 与许可证说明](https://github.com/microsoft/autogen)。
- Semantic Kernel 官方 [Python package metadata](https://github.com/microsoft/semantic-kernel/blob/main/python/pyproject.toml)。
- CrewAI 官方 [仓库与 MIT 许可证说明](https://github.com/crewAIInc/crewAI)。

只有上述边界和可选依赖确认后，才进入 P4-06 实施。
