# Neuron Agent Control Plane 产品与工程长期推进总纲

> 文档性质：长期产品、架构与工程执行基线，不以单次比赛日程为边界
>
> 制定日期：2026-08-21
>
> 适用范围：`neuron-java`、`neuron-workflow-ui`、SDK、扩展、测试、部署与产品材料
>
> 文档状态：最终方向基线；后续版本只能细化，不应在没有证据的情况下重新扩大产品边界

---

## 1. 执行摘要

Neuron 现阶段已经拥有 Agent 运行时、安全治理、工作流、记忆、恢复、审计和控制台代码。项目当前的主要问题不是缺少一个更会写代码的 Agent，而是不同 Agent、模型、工具和数据空间还没有被稳定地纳入同一个可信运行体系。

项目最终应落地为：

> **Neuron——本地优先、模型与框架无关的 AI Agent 可信运行与治理控制平面。**

产品使命为：

> **让来自不同厂商、模型和框架的 Agent 作为一个受控数字组织协作，并保证每次身份、授权、行动、记忆、恢复和产物都可追溯。**

Neuron 不以聊天、代码生成或编辑器体验作为产品中心。Codex 类编码 Agent、自研 Agent、本地模型、MCP Agent、规则执行器和人工节点都可以成为 Neuron 管理的 Executor。Neuron 负责注册它们、描述能力、组成团队、分配资源、执行策略、控制风险、维持长期状态并形成证据；具体任务内容由被管理的 Agent 完成。

项目的长期推进只有一条主线：

```text
接入异构执行者和能力
→ 组成有身份、角色和权限边界的数字组织
→ 运行可暂停、可恢复的长期 Mission
→ 对每次副作用行动进行治理
→ 形成可验证、可回放、可追责的结果。
```

不再以“内置 Agent 有多聪明”“支持多少代码操作”“模块数量”作为完成度，而以跨执行者治理覆盖率、长期运行可靠性和真实组织采用结果作为完成度。

项目只设一个北极星指标：

> **受治理 Mission 可靠完成率**：Mission 必须通过约定验收条件并生成规定产物，参与者身份和权限清楚，所有副作用行动都有策略决策与证据，中断后状态语义一致，才算真正完成。

---

## 2. 最终落地成什么产品

Neuron 是一个 Agent Control Plane 产品，不是多个实验模块的拼接，也不是另一个内置编码 Agent。长期形态是“一个产品、四个组件”：

| 组件 | 作用 |
|---|---|
| Neuron Control Center | React 管理控制台，管理执行者、数字组织、Mission、策略、审批和证据 |
| Neuron Control Plane | Java 服务，维护身份、能力、Policy、Run、Memory、Event 和控制 API |
| Neuron Runner / Adapter Host | 隔离执行本地工具，并连接外部 Agent、模型、MCP 与自动化系统 |
| Neuron Gateway / SDK | 提供 Agent Adapter、Tool Adapter、事件和控制协议，使第三方执行者进入同一治理边界 |

### 2.1 类别边界：不做 Codex 替代品

编码代理式产品和 Neuron 的主对象不同：

| 维度 | 编码代理式产品通常关注 | Neuron 必须关注 |
|---|---|---|
| 核心对象 | 一次用户与 Agent 的任务 | Executor、Organization、Policy、Mission 和证据链 |
| 主要入口 | 对话、编辑器或代码任务 | 执行者注册、组织编排、资源授权和运行控制 |
| 执行主体 | 产品内置 Agent | 不同模型、框架、服务和人工节点 |
| 权限范围 | 当前会话或命令确认 | 可委派能力、资源作用域、预算、时限和审批链 |
| 长期状态 | 会话与项目上下文 | 跨 Executor、跨 Run 的组织记忆和持久 Mission |
| 主要结果 | 代码、文本或单次任务结果 | 任务产物加完整的授权、行动、恢复和来源证据 |

责任边界固定为：

| 主体 | 负责内容 |
|---|---|
| 外部或内置 Agent | 推理、领域规划、内容生成和任务策略 |
| 模型 Provider | 提供模型推理能力和使用计量 |
| Neuron Control Plane | 身份、组织、调度、Policy、预算、连续性、Memory 和 Evidence |
| Governed Runner / Gateway | 执行或拦截经过授权的真实副作用 |
| Human Principal | 制定策略、决定高风险行动、处理异常和最终验收 |

代码分析、修改和测试可以是一个高价值 Mission 模板，但不能决定产品导航、领域模型和路线优先级。只提升内置编码能力、却不能增强异构接入或治理能力的功能，不进入控制平面核心。

### 2.2 首个落地产品：Local Control Plane

首个可交付产品采用“本地 Java 控制平面 + Web Control Center + SQLite + Local Runner/Adapter Host”：

1. 注册内置 Agent、通用 HTTP Agent 或本地模型执行器。
2. 读取并展示执行者声明的能力、健康状态、并发和成本信息。
3. 创建数字组织、角色和汇报/委派关系。
4. 建立 Resource Space，配置允许访问的数据、工具、域名和目录。
5. 创建 Mission，选择组织模板、验收标准、预算和 Policy。
6. 启动 Run，观察跨 Agent 分工、消息、行动和阻塞状态。
7. 审批高风险动作，或暂停、撤销授权、替换失效执行者。
8. 在断网、限流或进程重启后安全继续。
9. 查看 Artifact、Memory、Policy Decision 和可回放 Timeline。

Control Center 采用管理控制台心智模型，不以聊天框、代码编辑器和 Diff 页面作为首页。自然语言只用于辅助创建 Mission 或解释状态，不能成为唯一控制接口。

### 2.3 核心组件：Control Plane 与 Runtime

Control Plane 负责：

- Executor、Agent Profile、Capability、Organization 和 Role 生命周期；
- Resource Space、Policy Set、Delegation 和 Approval；
- Mission、Plan、Run、节点、预算、取消、暂停和恢复；
- Memory、Artifact、Timeline、Checkpoint 和 Evidence；
- LLM Provider、MCP、VFS、Sandbox 与外部 Agent Adapter 的统一装配。

Runtime 只执行已经形成明确身份、能力和资源边界的计划。它不把任何具体模型或内置 Agent 当作系统唯一中心。

### 2.4 执行组件：Runner 与 Adapter Host

Runner 和 Adapter Host 承担真实执行，并与控制平面分离：

- Local Runner 执行文件、Shell、Browser 等本地副作用工具；
- Agent Adapter 连接内置循环、HTTP Agent、第三方框架或本地模型；
- MCP 和 Tool Adapter 把外部能力转换为统一 Capability；
- 每个 Run 使用明确的 Resource Scope 和不可变 ToolSet；
- 只接受带身份、委派、参数摘要和授权上下文的 Action；
- 上报结构化心跳、结果、耗时、产物和副作用凭证；
- 适配器故障只能隔离或暂停相关节点，不能破坏控制平面状态。

每个接入项必须诚实标注治理等级：

```text
CONNECTED → OBSERVED → MANAGED → GOVERNED → RECOVERABLE
```

- `CONNECTED`：可以鉴权和通信；
- `OBSERVED`：可以采集状态、日志和结果；
- `MANAGED`：可以启动、取消、限额和隔离；
- `GOVERNED`：声明的所有受管副作用都经过 Neuron Action Gateway；
- `RECOVERABLE`：支持 Checkpoint、幂等恢复或安全重新分配。

只能读取日志、不能拦截真实行动的外部 Agent 不得标记为 `GOVERNED`；不支持恢复协议的执行者不得宣传为可恢复。

### 2.5 接入组件：Gateway 与 SDK

异构接入是产品主链，不是成熟后才附加的外围能力。内部 Adapter SPI 从首个 MVP 就建立；公共协议稳定后再发布兼容承诺：

- Agent Adapter SDK；
- Tool / Capability SDK；
- REST Control API；
- Event Stream；
- MCP Gateway；
- LangGraph、AutoGen、Codex 类执行环境或其他框架的 Adapter；
- 人工任务和确定性程序节点。

第三方执行者不需要把自身业务状态迁入 Neuron，但其身份、能力声明、任务租约、外部行动和结果必须进入 Neuron 的治理与证据边界。

### 2.6 后续部署形态：Team Control Plane

在单机控制平面稳定后，提供可自托管团队版：

- 多用户、组织和 Resource Space；
- 团队 Policy、审批路由和职责分离；
- 集中密钥引用与凭据代理；
- 多个隔离 Runner 和 Adapter Host；
- 审计保留、备份和合规导出；
- Webhook、邮件和消息通知；
- PostgreSQL 与对象存储。

云托管、计费、插件市场和企业销售不是当前阶段目标。

---

## 3. 目标用户和首要场景

### 3.1 第一目标用户

- 同时运行多个 Agent、模型或自动化系统，需要统一观察和控制的 Agent 开发团队；
- 希望将自研 Agent、第三方框架、本地模型和 MCP 工具纳入统一权限边界的小型组织；
- 需要复现实验过程、证明 Agent 身份、输入、行动和结果来源的高校与科研团队；
- 需要长期、多步骤自动化，但不能接受无限工具权限、状态丢失和不可追责结果的技术团队。

第一目标用户不是只想“输入一句话生成代码”的普通用户，而是需要管理 Agent 系统的人。

### 3.2 第一验证场景

第一场景固定为“受治理的异构 Agent 项目交付”：

```text
接入至少两种不同 Executor
→ 声明各自 Capability、成本和健康状态
→ 组成 Coordinator / Specialist / Verifier 数字团队
→ 为团队分配 Resource Space 和 Policy
→ 发布包含验收标准的 Mission
→ 跨 Agent 分工、消息和工具执行
→ 高风险行动等待人工审批
→ 执行者故障时暂停、替换或恢复
→ 聚合产物、记忆和完整证据链
```

参考 Mission 可以是调研与方案、数据处理与报告、软件变更与验证、运营流程或浏览器采集。验收重点不是哪一种内容生成得更漂亮，而是同一个 Mission 能否替换 Executor、限制权限、跨节点恢复并保持证据完整。

### 3.3 后续可扩展场景

只有控制平面主闭环稳定后，才增加场景模板：

- 研究资料收集、交叉核验和报告生成；
- 数据清洗、分析、可视化和人工复核；
- 软件分析、修改、测试和发布准备；
- 浏览器操作、表单处理和受控外部 API 流程；
- 安全扫描、合规检查和证据汇总；
- 教学实验、Agent 行为评测和数字组织沙盘。

这些场景共享同一执行和治理内核，不为每个行业复制一套平台。

### 3.4 明确不做

- 不做另一个聊天优先或编辑器优先的编码 Agent；
- 不以替代 Codex、Claude Code、Cursor 或某个 Agent 框架为目标；
- 不重新训练基础模型，也不把模型能力包装成自身核心壁垒；
- 不承诺已经实现 AGI；持续学习、世界模型和自我改进只进入独立研究轨；
- 不允许第三方 Agent、MCP 或插件绕过统一治理边界；
- 不模拟完整真实操作系统；
- 不同时推进硬件、摄像头、音频、集群、云平台和插件市场；
- 不把论文实验功能直接暴露为默认产品功能；
- 不用固定脚本和自动生成演示数据代替异构 Executor 的真实接入。

### 3.5 与 AGI 研究的关系

Neuron 可以为长期自主智能体提供身份、工具、记忆、反馈、恢复和安全实验底座，但控制平面本身不等于 AGI。产品主线优先解决可靠运行和治理；持续学习、跨域迁移、世界模型、元认知和自主策略更新在 `research` / `experimental` 中使用独立数据集和评测门禁推进。只有形成可重复的能力提升证据，才能逐步迁入产品，不能用 Dream、Evolution 等类名代替研究结论。

---

## 4. 当前代码基础与主要矛盾

### 4.1 已有基础

当前仓库已经具备：

- Java 21、Javalin、虚拟线程和事件总线；
- 自然语言拓扑编译与 DAG 执行；
- Agent 工具调用循环和 LLM 路由；
- Action Gate、Permission、Delegation 和 Approval；
- Mission、Run、Continuation 和 Recovery；
- SQLite 持久化 Memory、版本和来源信息；
- Audit、Trace、Telemetry 和后端日志流；
- React/TypeScript 控制台；
- VFS、Artifact、Wiki、Skill、MCP、Browser 和远程执行原型；
- 大量单元测试、安全测试、评估与复现材料。

### 4.2 当前关键问题

1. **产品入口断裂**：Mission 首页创建的是记录，不一定启动真实 Plan 和 Run。
2. **运行对象不统一**：session、mission、workflow、run、trace 和 workspace 之间存在隐式或全局关联。
3. **编译与执行契约不一致**：高级拓扑模型不能完整传递到部署和执行路径。
4. **治理边界并非完全 fail-closed**：无审批订阅者、未知决策和全局工具回退仍可能放宽执行。
5. **运行状态持久化不足**：服务重启后 Mission 可以存在，但 Run、节点和继续计划不能完整恢复。
6. **前端服务器状态和页面状态混合**：全局 Zustand 状态容易使旧计划、并发 Run 和事件串线。
7. **默认界面暴露过多内部模块**：用户需要理解 Mission、Run、Workflow、Kernel、Telemetry、VFS、Wiki 等多个概念。
8. **研究代码与产品代码混杂**：测试报告、论文评估和实验依赖影响构建、发布和理解成本。
9. **发行体验不足**：启动步骤、配置、密钥、前端构建和数据库迁移还没有成为完整产品能力。
10. **缺少持久 Executor 与 Adapter 契约**：当前 Agent 主要作为内部 Run 角色存在，无法诚实表达外部 Agent 的协议、能力、健康和治理等级。
11. **内置推理循环仍是隐式中心**：`QueryEngine` 和 `TopologyCompiler` 容易把控制平面重新拉回“由内置 Agent 完成任务”的产品路径。
12. **数字组织模型不完整**：Team、Role、Agent、Executor 和一次运行实例尚未形成清楚、可替换、可持久化的关系。

### 4.3 功能成熟度口径

后续规划必须区分“代码存在”和“产品完成”。统一使用六级成熟度：

| 等级 | 定义 | 对外表达 |
|---|---|---|
| L0 Research | 想法、论文、实验或独立原型 | 研究储备，不称为产品功能 |
| L1 Implemented | 存在实现和单元测试，但没有进入主用户链路 | 已实现原型 |
| L2 Integrated | 已接入 API/UI 和真实运行链 | 内测功能 |
| L3 Durable | 可持久化，刷新和服务重启后语义一致 | 可恢复内测功能 |
| L4 Operational | 有安全边界、指标、E2E、安装、升级和回滚 | 可发布候选 |
| L5 Validated | 经真实用户和真实项目持续验证 | 稳定支持 |

当前大致判断：

| 能力 | 当前成熟度 | 主要缺口 |
|---|---|---|
| Mission / Run 控制 | L2 | 统一启动、状态持久化、重启恢复 |
| DAG 与 Agent 执行 | L2 | canonical manifest、复杂依赖契约、拆分巨型类 |
| Action Gate / Permission | L1–L2 | fail-closed、工具集硬隔离、持久审批 |
| SQLite Memory | L2 | ACL、容量、并发冲突、真实召回证据 |
| Recovery / Continuation | L1–L2 | 单一恢复入口、幂等副作用、跨重启恢复 |
| Timeline / Telemetry | L2 | 统一事件事实源、游标和持久化 |
| React 控制台 | L2 | 信息架构、服务器状态归属、前端 E2E |
| Executor Registry / Adapter | L0–L1 | 标准协议、能力声明、健康、取消、租约和一致性测试 |
| Organization / Role / Assignment | L1 | 持久组织、可替换 Executor、Policy Binding 和 UI |
| Python SDK | L0–L1 | 正式包、类型、测试、版本和稳定 API |
| Browser / Remote / Cluster | L0–L1 | 隔离、治理、主链和真实用户场景 |

某项能力只有达到 L5 才能写入“稳定支持”列表；L1 不得在材料中写成“已落地”。

### 4.4 推进方式

项目不做推倒重写，采用“收缩边界 + 纵向替换”的方式：

1. 先定义统一领域对象和接口。
2. 在现有类外增加稳定的 Application Service。
3. 让现有 HTTP、WebSocket 和 UI 逐步切换到新服务。
4. 对旧接口建立兼容适配器并标记弃用。
5. 完成一条链路后再删除重复实现。
6. 包边界稳定后才拆 Maven 模块，不在第一阶段进行大规模目录移动。

---

## 5. 最终用户流程

### 5.1 接入 Executor 与 Capability

用户先把实际执行者接入 Neuron，而不是直接进入聊天：

- 选择内置 Agent、本地模型、通用 HTTP Agent、框架 Adapter、MCP 或人工节点；
- 为每个 Executor 建立稳定身份和凭据引用，不把真实密钥写入配置正文；
- 读取其 Capability、输入输出 Schema、风险级别、并发、成本和超时声明；
- 运行健康检查和最小握手任务；
- 标记可用、降级、隔离和离线状态；
- 未完成能力验证的 Executor 不能承接生产 Mission。

### 5.2 组建数字组织

用户创建 Organization 和角色模板：

- 定义 Coordinator、Specialist、Verifier、Approver 或自定义角色；
- 创建长期 Agent Profile，并将其绑定到角色；
- 为 Agent Profile 分配主 Executor 和兼容备用 Executor；
- 设置汇报关系、职责分离和最大委派深度；
- 为角色配置默认 Capability、预算和数据边界；
- 允许在 Run 前替换具体 Executor，而不重写 Mission 语义。

Organization 描述“谁以什么身份协作”，Agent Profile 描述长期逻辑成员，Executor Registration 描述“实际由谁执行”，三者不能混成同一个对象。

### 5.3 建立 Resource Space 与 Policy

Resource Space 是一次或一组 Mission 可以使用的资源边界，可以包含：

- 本地目录、对象存储或知识库；
- 允许访问的 API、域名和 MCP Server；
- Tool、数据集、数据库和凭据引用；
- 可写范围、只读范围和禁止范围；
- 数据保留、导出和删除规则。

Policy Set 定义哪些身份可以在何种条件下使用这些资源。默认拒绝，显式授权；自动执行模式只改变 Approval 策略，不移除身份、作用域、审计和 Sandbox。

### 5.4 创建 Mission 与确认 Plan

用户为 Mission 输入：

- 目标和业务上下文；
- 预期 Artifact 与机器/人工验收标准；
- 使用的 Organization 和 Resource Space；
- 时间、Token、费用和工具调用预算；
- 自主等级、必须人工确认的节点和禁止事项；
- 故障时暂停、替换、降级或终止策略。

Plan 可以来自固定模板、外部系统导入或可选 Planner Adapter，包括角色、节点依赖、输入输出 Schema、Capability 要求、资源范围、完成条件和失败策略。确认后形成不可变 Plan Version；更换具体 Executor 可以在兼容能力范围内进行，但不得静默扩大权限或改变验收标准。

### 5.5 执行 Run

Run 根据 Plan Version 实例化 Agent Identity、Role Assignment 和限时 Delegation：

- 调度内置节点或向外部 Executor 发放带租约的工作；
- 对 Agent 消息、工具调用、资源访问和 Artifact 统一关联 `runId`；
- 所有副作用行动进入 Governed Tool Executor；
- 持续检查 Executor 心跳、预算、租约和取消信号；
- 支持暂停、替换兼容 Executor、等待审批、继续和取消；
- 任何 Agent 的自然语言“已完成”都不能替代验收器判定。

### 5.6 人工治理与运行控制

Control Center 必须让操作者随时看见：

- 哪个 Organization、Role 和 Agent Instance 正在执行；
- 具体由哪个 Executor 承载；
- 权限来自哪个 Policy 和 Delegation；
- 正在访问哪个资源、调用哪个 Capability；
- 当前预算、风险、阻塞和健康状态；
- 失败会触发暂停、替换、重试还是终止。

高风险 Action 展示身份链、目标、参数摘要、风险理由和潜在副作用。用户可以允许一次、拒绝、撤销委派、暂停 Run 或修改下一版计划。前端断开、审批服务异常和未知决策都不能自动放行。

### 5.7 结果、证据与知识沉淀

Run 完成后形成与场景无关的 Result Package：

- 验收结果和未完成事项；
- 文档、数据、补丁、图片、报告等 Artifact；
- 参与的 Executor、Agent、Role 和 Capability；
- Policy Decision、Approval、Delegation 和 Action 记录；
- 失败、替换、恢复和预算消耗；
- 使用与产生的 Memory 及其来源；
- Timeline、版本、校验值和导出清单。

代码 Diff 和测试报告只是 `patch`、`test-report` 类型的 Artifact 渲染器，不是所有 Mission 的默认结果。只有经过验收或用户确认的事实、决策和经验才能晋升为长期组织知识。

---

## 6. 统一领域模型

领域模型必须先表达“谁被管理、如何组成组织、可以使用什么”，再表达“任务如何执行”。所有模块围绕下列对象开发，不再创建新的平行 Agent、Team、Task 或 Session 生命周期。

```mermaid
flowchart LR
    ER[Executor Registration] --> CAP[Capability]
    ORG[Organization] --> ROLE[Role Definition]
    ROLE --> PROF[Agent Profile]
    PROF --> ASG[Executor Assignment]
    ASG --> ER
    RS[Resource Space] --> M[Mission]
    POL[Policy Set] --> M
    ORG --> M
    M --> P[Plan Version]
    P --> R[Run]
    R --> N[Run Node]
    R --> AI[Agent Instance]
    AI --> D[Delegation]
    AI --> X[Action]
    X --> AP[Approval]
    X --> TE[Tool Execution]
    AI --> MEM[Memory]
    R --> AR[Artifact]
    R --> EV[Timeline Event]
    R --> CP[Checkpoint]
    CP --> CR[Continuation Run]
```

### 6.1 核心对象

| 对象 | 含义 | 必须持久化的关键字段 |
|---|---|---|
| ExecutorRegistration | 实际执行端或外部 Agent 的注册记录 | `executorId`、adapterType、endpointRef、health、version |
| Capability | Executor 或 Tool 声明的能力 | `capabilityId`、schema、riskLevel、limits、version |
| Organization | 数字团队及治理边界 | `organizationId`、name、policySetId、status |
| RoleDefinition | 组织内职责与默认权限 | `roleId`、responsibilities、capabilityRefs、constraints |
| AgentProfile | 长期逻辑 Agent 成员，不绑定具体运行端 | `agentProfileId`、roleId、instructions、memoryScope、status |
| ExecutorAssignment | Executor 对 Agent Profile 的可替换分配 | `assignmentId`、agentProfileId、executorId、priority、validity |
| ResourceSpace | 数据、工具与执行资源隔离边界 | `resourceSpaceId`、resources、secretRefs、retention |
| PolicySet | 身份、能力、资源和审批规则集合 | `policySetId`、version、rules、defaultDecision |
| Mission | 长期用户目标 | `missionId`、goal、organizationId、resourceSpaceId、status |
| PlanVersion | 一次不可变计划 | `planId`、version、manifest、riskSummary、acceptance |
| Run | 一次具体执行 | `runId`、planId、status、budget、timestamps |
| RunNode | DAG 节点执行状态 | `nodeId`、roleId、capabilityReqs、dependencies、status |
| AgentInstance | Run 内实际执行身份 | `agentId`、agentProfileId、roleId、executorId、parentAgentId、runId |
| Delegation | 父子或角色权限授权 | `delegationId`、capabilities、resourceScope、expiry、revokedAt |
| Action | 一次真实动作 | `actionId`、capabilityId、target、paramsDigest、decision |
| Approval | 人工审批 | `approvalId`、actionId、decision、actor、expiry |
| Memory | 有作用域的知识或状态 | owner、scope、version、source、confidence |
| Artifact | 可交付结果 | `artifactId`、mediaType、location、hash、producer |
| TimelineEvent | 统一事件证据 | `eventId`、type、runId、agentId、sequence、timestamp |
| Checkpoint | 可恢复快照 | `checkpointId`、runId、stateHash、reason |

ExecutorRegistration、AgentProfile 和 AgentInstance 必须分开：同一个 Executor 可以承载不同 Profile，同一个 Profile 可以替换执行端，一次 Run 的 Agent 身份不能反向修改长期成员或全局注册信息。

### 6.2 统一关联键

```text
organizationId
roleId
agentProfileId
assignmentId
executorId
capabilityId
resourceSpaceId
policySetId
missionId
planId
runId
traceId
nodeId
agentId
parentAgentId
delegationId
actionId
artifactId
```

这些字段必须显式传递。ThreadLocal 只允许承担日志上下文，不能作为业务关联的唯一来源。所有外部 Executor 回调至少携带 `executorId`、`runId`、`nodeId`、租约和幂等键。

### 6.3 状态机

Executor、Mission、Plan、Run 和 Node 不再共享一组模糊状态。

```text
Executor: REGISTERING → AVAILABLE → DEGRADED / OFFLINE / QUARANTINED

Mission: DRAFT → ACTIVE → COMPLETED / ARCHIVED

Plan: DRAFT → READY → SUPERSEDED

Run: QUEUED → RUNNING
                ├→ WAITING_APPROVAL
                ├→ PAUSED
                ├→ DEGRADED
                ├→ SUCCEEDED
                ├→ FAILED
                └→ CANCELLED

Node: PENDING → LEASED → RUNNING
                          ├→ WAITING_APPROVAL
                          ├→ PAUSED
                          ├→ SUCCEEDED
                          ├→ FAILED
                          ├→ SKIPPED
                          └→ CANCELLED
```

Executor 离线不能直接把整个 Mission 标记失败：系统应依据节点幂等性、租约和兼容 Capability 决定暂停、替换或失败。任何部分失败或等待人工的 Run 都不能先广播 `SUCCEEDED` 再由前端修正。

---

## 7. 最终功能地图

### 7.1 Executor 与 Adapter Registry

- 注册内置、HTTP、进程、本地模型、框架和人工 Executor；
- Adapter 协议版本、身份认证和凭据引用；
- Capability 自动发现、Schema、风险和版本；
- 心跳、健康、并发、速率、成本和可用区；
- 上线、下线、隔离、替换和兼容性检查；
- 同一 Mission 对等能力 Executor 的可替换性验证。

### 7.2 Digital Organization

- Organization、Role Definition、Agent Profile 和 Executor Assignment；
- 固定团队模板和可审核的动态组队；
- 汇报关系、职责分离和最大委派深度；
- 角色默认 Capability、预算、模型和资源边界；
- 同一 Executor 承担多角色时的身份隔离；
- 组织版本、变更审计和 Mission 绑定。

### 7.3 Resource Space 与 Capability Catalog

- 本地目录、知识库、数据集、API、MCP 和工具资源；
- 只读、可写、禁止、数据分级和保留规则；
- Capability 输入输出 Schema、幂等性和副作用等级；
- Secret 引用和凭据代理，密钥正文不进入 Agent 上下文；
- Resource Space 导入、导出、备份和删除；
- Workspace 作为本地目录型 Resource Space，而不是产品唯一入口。

### 7.4 Mission 与 Plan

- 结构化目标、约束、Artifact 和验收标准；
- Organization、Resource Space、Policy 和自主等级选择；
- 场景模板与动态规划；
- Plan Version、变更比较和人工确认；
- 角色需求与 Capability Requirement，不硬编码具体 Executor；
- 风险、预算、预计耗时和失败策略；
- 一个 Mission 对应多个 Run 和后续计划。

### 7.5 Multi-Agent Run

- 串行、并行、条件、汇聚和人工节点；
- 外部工作租约、心跳、幂等回调和取消传播；
- Agent 间结构化消息与来源追踪；
- 父子委派和能力子集；
- Executor 替换、降级和故障隔离；
- 节点超时、并发、预算和速率限制；
- Run 暂停、继续、取消和人工接管。

### 7.6 Governance 与 Approval

- 身份、角色、Capability、资源、域名、命令和风险策略；
- `ALLOW`、`DENY`、`REQUIRE_APPROVAL`；
- 允许一次、拒绝、过期、撤销和职责分离；
- 审批与参数摘要、Agent 身份和 Policy Version 绑定；
- Delegation 不能扩大父权限，过期或恢复后重新授权；
- Secret Boundary、输出脱敏和敏感资源保护；
- 免确认模式显式、限时、按 Resource Space/Run 生效且全程审计。

### 7.7 Memory 与 Organizational Knowledge

- PRIVATE、RUN、MISSION、TEAM、ORGANIZATION 作用域；
- 版本、来源、创建 Executor、Agent 和 Policy 上下文；
- SQLite 本地持久化与团队版可替换 Provider；
- ACL、配额、TTL、冲突检测和删除语义；
- 用户或 Verifier 确认后晋升长期知识；
- 召回理由、引用和访问决策显示；
- Wiki 只做受治理 Memory 的投影视图，不存第二份不可追溯正文。

### 7.8 Reliability 与 Recovery

- Executor 心跳、租约和僵尸工作回收；
- 节点级 Checkpoint 和可复用只读结果；
- 幂等 Action Ledger，副作用步骤不重复执行；
- 429、模型、Adapter、工具、策略和业务失败分类；
- 有限重试、替换、降级、暂停和人工接管；
- 恢复后撤销旧 Delegation、租约和 Approval；
- 服务重启后重建 Run、Node 和 Executor 关联状态。

### 7.9 Evidence、Artifact 与 Observability

- 任意 MIME 类型 Artifact、版本、校验值、预览和下载；
- Artifact 反查 Organization、Executor、Agent、Action、Memory 和审批；
- 强类型 Run Timeline、跨 Agent 消息和关键路径；
- Executor 健康、利用率、故障和替换历史；
- LLM Token、外部服务费用、工具耗时和预算；
- Policy Decision、待审批、风险、熔断和失联告警；
- JSONL、HTML 和人类可读证据报告；
- Patch、测试报告、表格、演示文稿等作为可插拔 Artifact Renderer。

### 7.10 Integrations

- 内置 Agent Loop 和 OpenAI 兼容模型 Provider；
- 通用 HTTP / Webhook Agent Adapter；
- MCP Server 和 Tool Adapter；
- LangGraph、AutoGen 等框架 Adapter；
- 本地进程、人工任务和确定性程序节点；
- GitHub/GitLab、CI、Browser 和通知系统；
- 外部 Agent SDK 与 Adapter Conformance Kit。

所有集成必须通过统一身份、租约、Action Gate 和证据协议，不能成为旁路。一个集成只有通过 Conformance Test 才能标记为可用于生产 Mission。

---

## 8. 后端代码推进方案

### 8.1 总体目标分层

不立即修改 Java 根包名，先建立逻辑分层：

```text
Domain
  Organization / Role / AgentProfile / Executor / Capability / ResourceSpace
  Mission / Plan / Run / AgentInstance / Action / Artifact / Evidence

Application
  ExecutorRegistryService / OrganizationService / MissionService
  PolicyService / RunService / ApprovalService / RecoveryService

Runtime
  MissionDispatcher / WorkflowExecutor / NodeExecutor
  AgentGateway / AdapterHost / ToolRuntime

Governance
  PolicyEngine / ActionGate / Delegation / SecretBoundary

Infrastructure
  SQLite / VFS / Sandbox / LLM / MCP / Browser / Event Store / Adapter Transport

Interfaces
  HTTP / SSE / WebSocket / CLI / Java SDK / Python SDK
```

只允许外层依赖内层；Domain 不依赖 Javalin、WebSocket、Gson、具体 LLM 或具体数据库。

### 8.2 模块级推进表

| 当前区域 | 当前作用 | 下一步代码目标 | 完成条件 |
|---|---|---|---|
| `core.config` | 路径和环境配置 | 建立唯一 `NeuronConfig`，支持 dev/test/local/team profile | 启动时一次校验；源码和前端无固定密钥 |
| `core.workspace` / `core.vfs` | 工作区与文件映射 | 演化为目录型 `ResourceSpace` Adapter；每个 Run 使用隔离根目录 | 两个并发 Run 资源完全隔离，非文件资源可使用同一授权模型 |
| `core.agent` / 新 Adapter 层 | 内置 Agent 与零散接入 | 建立 `ExecutorRegistry`、`AgentAdapter`、`CapabilityManifest` 和治理等级 | 内置与外部 Executor 使用同一身份、事件、取消和结果协议 |
| `core.mission` | Mission JSON 持久化 | 引入 `MissionRepository` 和 `MissionApplicationService` | 创建 Mission 可选择规划并启动 Run；不只是创建卡片 |
| `core.plan` | 计划相关能力 | 建立不可变 `PlanVersion` 和 canonical manifest | 前端确认的计划与后端执行内容完全一致 |
| `user.apps.omnifactory` | 编译器和工作流执行混合 | 把图模型、验证、执行和 LLM 规划分离；保留兼容 facade | 执行器不依赖自然语言编译器即可运行 manifest |
| `WorkflowEngine` | DAG 调度和 Run 状态 | 拆为 `GraphValidator`、`RunCoordinator`、`NodeScheduler`、`RunEventPublisher` | 串行、分支、汇聚、取消、暂停均有集成测试 |
| `TopologyCompiler` | LLM 生成拓扑 | 降级为可选 `PlannerAdapter`；同时支持外部 Plan 和固定模板 | 无 LLM Planner 时仍能执行合法 canonical manifest |
| `core.task` / `core.team` / `core.role` | 多种任务和角色模型 | 收敛为 `Organization`、`RoleDefinition`、`AgentProfile`、`ExecutorAssignment` 和 RunNode | Team/Profile 独立于 Run 持久化；替换 Executor 不修改角色语义 |
| `core.tool` | 工具定义和 QueryEngine | 节点 ToolSet 不可变；删除执行时全局 Registry 回退 | 未授权工具调用 100% 拒绝 |
| `QueryEngine` | LLM-工具循环 | 拆分并包装为内置参考 `AgentAdapter`，不再成为所有 Mission 必经大脑 | 可以被外部 Executor 替换且 Mission/Policy/Event 语义不变 |
| `core.action` | Action Envelope/Gate | 成为所有副作用工具唯一执行入口 | 绕过 Action Gate 的副作用调用为 0 |
| `core.permission` | 权限判断和审批通道 | 无订阅者、未知决策、异常全部 DENY；审批持久化 | 前端断开时危险动作不执行 |
| `PermissionModeRoutes` | 全局免确认 | 改为用户会话 + Organization/ResourceSpace/Run + TTL 的 Autonomy Policy Lease | 重启、超时、撤销或切换作用域后自动失效 |
| `core.security` | 文件和安全策略 | 建立 SecretBoundary、路径规范化和输出脱敏 | `.env`、密钥目录、路径穿越测试全部通过 |
| `core.memory` | 多种 Memory Provider | SQLite 作为本地事实来源；统一版本、作用域、来源和访问策略 | 重启恢复；并发写不丢；越权读取为 0 |
| `core.wiki` | 知识展示 | 只做受治理 Memory 的投影和搜索 | 删除任何第二份不可追溯正文 |
| `core.continuation` | 继续计划 JSON | 使用 Repository 持久化节点、工具结果和幂等键 | 后端重启后能重建 Continue Plan |
| `core.snapshot` / `core.recovery` | 快照和自愈 | 合并重复恢复入口；恢复由单一 Orchestrator 决策 | 一个故障只触发一次恢复；旧授权失效 |
| `core.llm` | Provider 与限流 | 保留全局并发门和 429 熔断；增加 per-provider 指标和取消 | 限流时暂停，不进入自愈循环 |
| `core.audit` / `core.trace` / `core.provenance` | 多套证据记录 | 统一 append-only Timeline Event Schema | 任一动作可沿 ID 反查完整链路 |
| `core.observability` / `core.telemetry` / `core.cost` | 日志、指标、成本 | 结构化事件为事实来源，stdout 桥接仅作兼容 | UI 不依赖解析自然语言日志判断状态 |
| `core.network` | 路由和部分业务逻辑 | 路由只做鉴权、校验和 DTO 映射，业务进入 Application Service | 单个路由类不再直接编排 Agent/线程/存储 |
| `core.mcp` / `core.skill` / `core.plugin` | 扩展能力 | 建立统一 CapabilityDescriptor 和风险元数据 | 插件工具不能绕过 ToolSet 和 Action Gate |
| `core.browser` | 浏览器工作区 | 冻结到主闭环稳定；恢复时按 Run 隔离会话 | 无连接时不影响核心产品 |
| `core.remote` / `core.cluster` | 远程与分布式原型 | 迁入 experimental profile，默认构建不启动 | 核心产品无集群依赖仍能完整运行 |
| `a2a` / Agent 通信原型 | 外部 Agent 通信 | 提炼协议无关的 Adapter Port、租约、心跳和事件契约；旧实现留实验区 | 至少两种 Executor 通过同一 Conformance Suite |
| `dream` / `evolution` / `learning` / `swarm` | 研究性能力 | 移出默认装配和主导航 | 不影响 build、启动、测试和发行包 |

### 8.3 Agent Gateway 与 Adapter Protocol

新增稳定的 `AgentAdapter` Port，使内置和外部执行者至少实现：

```text
describe()       # 身份、协议、Capability 和限制
health()         # 心跳、负载和可用性
start(lease)     # 接受带租约、预算和资源范围的 Assignment
events(cursor)   # 输出结构化状态、消息和 Action Request
cancel(reason)   # 可确认的取消
checkpoint()     # 可选；返回可验证恢复点
resume(state)    # 可选；使用新租约恢复
result()         # 结构化结果、Artifact 和证据引用
```

协议必须支持版本协商、幂等键、租约过期、背压和取消确认。Adapter 只能声明自身实际达到的治理等级。`QueryEngine` 首先通过适配器包装为内置参考实现，再接入通用 HTTP/SDK Executor；控制平面不得根据具体执行者类型写业务分支。

### 8.4 `AppGateway` 的推进

`AppGateway` 当前承担 WebSocket、编译、部署和大量业务装配。它先作为兼容 facade，目标拆分为：

- `ExecutorRoutes`：注册、能力、健康、隔离和治理等级；
- `OrganizationRoutes`：组织、角色和执行者分配；
- `ResourceSpaceRoutes`：资源连接和作用域；
- `PolicyRoutes`：Policy Version、绑定和模拟；
- `PlanningRoutes`：创建和读取 Plan；
- `RunCommandRoutes`：启动、暂停、取消和继续；
- `RunQueryRoutes`：快照、节点和 Timeline；
- `ApprovalRoutes`：审批列表和决策；
- `ArtifactRoutes`：产物查询；
- `SystemStreamRoutes`：结构化系统事件；
- `RouteModule`：统一鉴权、CORS 和异常映射。

路由不得直接 `Thread.startVirtualThread` 执行业务。启动 Run 应提交给 `RunApplicationService`，由其返回稳定的 `runId` 和幂等结果。

### 8.5 `WorkflowEngine` 的推进

当前大类不应继续横向增加功能。逐步抽出：

1. `CanonicalWorkflowManifest`：唯一执行输入。
2. `WorkflowGraphValidator`：节点、边、环、端口和 Schema 校验。
3. `RunStateMachine`：统一状态转换。
4. `DagScheduler`：只负责依赖与调度。
5. `NodeExecutor`：只负责节点执行。
6. `RunRepository`：持久化运行与节点快照。
7. `RunEventPublisher`：发布结构化事件。
8. `RunControlService`：暂停、取消、继续和租约。

节点只声明 Role/Capability Requirement，调度时由 `ExecutorRouter` 选择满足条件的执行端。旧 `WorkflowEngine` 先变成 facade，内部逐项委托，完成后再缩小或删除。

### 8.6 `QueryEngine` 的推进

目标不是让循环更复杂，也不是把它培养成 Neuron 的核心智能，而是把它变成一个遵守统一协议的内置 Executor：

- 构造时注入固定 ToolSet；
- 不允许执行阶段回退全局工具；
- 每次 LLM 调用支持取消、超时、预算和 trace；
- 工具调用按风险决定串行或并行；
- 参数解析错误与工具业务错误分开；
- 429 直接抛出结构化暂停原因；
- 最终回复、Review Gate 和 Memory 写入各自独立；
- 工具描述只注入当前节点所需内容。

### 8.7 治理代码的推进

治理层必须满足“默认拒绝，显式授权”：

```text
Agent Identity
→ Delegation Token
→ ToolSet 检查
→ Policy Decision
→ Approval（如需要）
→ 参数摘要复核
→ Tool Execution
→ Result + Audit
```

任何异常、无订阅者、未知字符串、过期授权、参数变化和恢复上下文缺失都必须拒绝，而不是为了保持流水线运行而放行。

有限自主模式可以保留，但它只是一个显式、限时、有作用域的 Policy Lease，不能绕过身份、审计、Resource Space 隔离、Secret Boundary 和 Sandbox。

治理层最终通过唯一的 `GovernedToolExecutor` 执行真实副作用。现有 `QueryEngine`、`ToolExecutionPipeline`、`ActionGovernor`、`SyscallDispatcher`、`AiosAppManager`、Skill 和 MCP 中的直接 `tool.call()` 或直接 Shell 路径必须逐条迁移，迁移完成后通过架构测试禁止旁路：

```text
ActionEnvelope
→ Identity / Delegation
→ ToolSet
→ Policy Engine
→ Approval Service
→ Digest Recheck
→ GovernedToolExecutor
→ Sandbox / Tool Adapter
→ Result / Artifact / Timeline
```

`ActionEnvelope` 至少包含：

```text
organizationId / resourceSpaceId / executorId / agentProfileId / agentId
missionId / runId / capabilityId / target / paramsDigest
delegationId / policyVersion / budgetContext / idempotencyKey
```

缺少关联身份或作用域时不得执行副作用。

同一个 `actionId` 最多产生一次副作用。重复请求返回已经记录的结果或明确冲突，不能再次执行。

### 8.8 API 与事件兼容

当前 HTTP、WebSocket、SSE 和 EventBus 事件需要收敛为有版本的公共契约：

- REST 使用 `/api/v1`，旧路由保留一个明确弃用周期；
- 请求和响应使用稳定 DTO，不直接序列化内部对象；
- 所有命令接口支持 `Idempotency-Key`，防止重复点击创建多个 Run 或重复副作用；
- 错误统一包含 `code`、`message`、`retryable`、`traceId` 和可选 details；
- 事件统一包含 `schemaVersion`、`eventId`、`sequence`、`timestamp`、`organizationId`、`executorId`、`agentProfileId`、`agentId`、`resourceSpaceId`、`missionId`、`runId` 和 `traceId`；
- WebSocket/SSE 支持 cursor 重连，刷新后从最后序号继续；
- 事件 Schema 只允许向后兼容增加字段，破坏性变化必须升版本；
- OpenAPI 和事件 Schema 作为 Java、TypeScript、Python 客户端类型的生成来源；
- 内部 EventBus 与对外事件通过适配器隔离，不能把内部类名直接暴露给客户端。

首批稳定资源接口建议围绕：

```text
/api/v1/executors
/api/v1/capabilities
/api/v1/organizations
/api/v1/organizations/{organizationId}/roles
/api/v1/organizations/{organizationId}/agent-profiles
/api/v1/resource-spaces
/api/v1/policies
/api/v1/missions
/api/v1/missions/{missionId}/plans
/api/v1/plans/{planId}/runs
/api/v1/runs/{runId}
/api/v1/runs/{runId}/control
/api/v1/runs/{runId}/events
/api/v1/approvals
/api/v1/artifacts
/api/v1/memories
```

### 8.9 事件体系收敛

业务状态与动态日志不能继续共用无可靠语义的字符串广播：

- `DomainEventPublisher`：Executor、Organization、Mission、Run、Node、Action、Approval、Memory、Artifact 等重要状态，强类型、持久化、可重放；
- `TelemetryPublisher`：日志、指标、Trace 和 UI 动效，允许采样或丢弃；
- `WebEventAdapter`：把领域事件转换为对外 SSE/WebSocket DTO；
- 重要状态先与业务数据写入同一事务 Outbox，再异步发布；
- 每个 Run 内事件保持 sequence 顺序，消费者按 `eventId` 幂等；
- `core.network.EventBus` 不再被领域层直接依赖，旧调用通过适配器迁移。

### 8.10 作用域与依赖注入

逐步减少全局单例和业务代码中的 `getInstance()`：

| 作用域 | 持有内容 |
|---|---|
| Application | 配置、数据库、Provider Registry、路由组合根 |
| Organization | Role、Policy、Executor Assignment、审批路由 |
| ResourceSpace | Resource Connector、Capability Catalog、Secret 引用 |
| Executor | Adapter、健康、并发、协议版本和治理等级 |
| Run | 状态机、预算、取消令牌、Agent Instance、事件序号 |
| AgentInstance | 身份、Delegation、固定 ToolSet、租约和上下文 |
| Request/Action | Trace、参数摘要、幂等键、一次执行上下文 |

先以构造器注入的 facade 包裹现有单例，新代码禁止新增全局可变状态。业务关联不能依赖 ThreadLocal，ThreadLocal 只保留日志和 Trace 辅助上下文。

### 8.11 物理模块化时机

第一阶段只做包级模块化单体。依赖方向稳定并有架构测试后，再拆为：

```text
neuron-domain
neuron-application
neuron-runtime
neuron-adapters-local
neuron-server
neuron-integrations
neuron-experimental
```

拆模块的目标是约束依赖和独立测试，不是追求仓库目录数量。不得在 canonical model 和 Application Service 尚未稳定时大规模移动 700 多个类。

---

## 9. 数据与持久化推进方案

### 9.1 本地版

SQLite 是本地版默认数据库。逐步建立版本化 migration，并将以下元数据迁入数据库：

```text
executor_registrations
capability_descriptors
organizations
role_definitions
agent_profiles
executor_assignments
resource_spaces
resource_bindings
policy_sets
policy_versions
missions
plan_versions
runs
run_nodes
agent_instances
delegations
actions
approvals
policy_decisions
agent_messages
memories
artifacts
evidence_records
timeline_events
checkpoints
adapter_leases
incidents
schema_migrations
```

本地目录、代码仓库、数据集、大型日志和 Artifact 正文保存在对应 Resource Connector 或内容存储中，SQLite 只保存控制平面元数据、索引、校验值和位置。

### 9.2 数据规则

- 所有表使用稳定 ID，不以自然语言名称作为主键；
- 所有写入包含 `createdAt`、`updatedAt` 和 schema version；
- Timeline 采用追加写，业务更新不覆盖历史事件；
- Action、Approval 和 Artifact 保存参数或内容摘要；
- 删除 Organization、Resource Space 或 Executor 前显示受影响的 Mission、Policy 和证据，提供确认与可恢复窗口；
- 数据库升级必须具备备份、迁移和回滚说明。

### 9.3 从 JSON 文件迁移

现有 Mission、Continuation 等 JSON 文件采用一次性导入策略：

1. 启动时检测旧文件；
2. 在事务中导入 SQLite；
3. 写入 migration marker；
4. 旧文件改名为只读备份；
5. 后续不再双写两套事实来源。

### 9.4 团队版

当 Repository 接口和 SQLite schema 稳定后再实现 PostgreSQL。不要为了未来团队版提前在核心业务中加入分布式复杂度。

---

## 10. 前端代码推进方案

### 10.1 最终信息架构

前端必须呈现“管理 Agent 系统”的控制台，而不是“与一个 Agent 对话”的工作台。一级区域收敛为：

1. **Control Tower**：全局健康、运行 Mission、待审批、Incident、预算和紧急控制。
2. **Organization**：数字团队、角色、Agent Profile、Executor Assignment、Capability 和 Resource Space。
3. **Missions**：目标契约、计划、Run、跨 Agent 交接、暂停、替换和恢复。
4. **Governance**：Policy、Delegation、Approval、Secret 引用、预算和风险事件。
5. **Knowledge & Evidence**：Memory、Artifact、Validation、Timeline、血缘和回放。
6. **Operations**：Executor Fleet、Provider、Adapter、队列、成本、熔断和 Incident。
7. **Integrations & Settings**：连接器、MCP、SDK、数据、会话和实验功能。

顶栏始终显示当前 Organization/Environment、连接健康、预算、待审批、Incident 和紧急暂停入口。Mission 是运行目标的主入口，但 Executor、Organization、Policy 和 Evidence 都是独立可管理的一等资源。

首页不得使用大聊天框或代码编辑器作为主画布。“连接 Executor”“组建组织”“创建 Mission”是三个并列主操作，自然语言助手只作为 Mission 创建向导中的可选侧栏。

### 10.2 目标目录

不要求一次迁移完成，按功能逐页迁移：

```text
src/
  app/
    router/
    providers/
    layout/
  entities/
    executor/
    capability/
    organization/
    role/
    agent-profile/
    executor-assignment/
    resource-space/
    policy/
    delegation/
    mission/
    plan/
    run/
    agent-instance/
    incident/
    approval/
    memory/
    artifact/
    evidence/
  features/
    connect-executor/
    verify-adapter/
    compose-organization/
    assign-role/
    bind-resource/
    simulate-policy/
    create-mission/
    review-plan/
    control-run/
    decide-approval/
    replace-executor/
    continue-run/
    replay-evidence/
  pages/
    control-tower/
    organization/
    agent-network/
    resource-spaces/
    missions/
    mission-detail/
    run-detail/
    governance/
    knowledge-evidence/
    operations/
    integrations-settings/
  shared/
    api/
    events/
    ui/
    config/
```

### 10.3 状态管理

- 服务器事实：Executor、Organization、Policy、Resource Space、Mission、Run、Approval、Memory 和 Artifact，由统一 API Query 层管理；
- 实时事件：必须按 `organizationId`、`executorId`、`runId`、`traceId` 和 event cursor 路由与去重；
- UI 状态：面板开关、主题和临时输入才放 Zustand；
- Plan Card：保存自己的 immutable manifest，不读取全局当前拓扑部署；
- Policy Editor：保存明确 Version，模拟结果与实际决策使用同一后端引擎；
- Activity：刷新后从 Run/Executor API 和事件游标恢复；
- Agent 消息：顺序、来源、截断、租约和持久化必须有测试；
- 任一全局紧急暂停或授权撤销先由服务器确认，再更新 UI 状态。

### 10.4 页面推进

#### Control Tower

采用异常优先布局：

- 离线、降级或隔离的 Executor；
- 等待审批、被拒绝或需要人工接管的 Action；
- 超预算、超时和证据不完整的 Mission；
- 熔断中的 Provider、积压队列和高风险 Capability；
- 当前数字组织健康度和最近完成结果；
- 按 Organization、Mission、Executor 和风险筛选；
- 全局或指定范围的紧急暂停。

#### Agent Network 与 Organization

- Executor 注册、协议、治理等级、版本、健康和历史；
- Capability Manifest、风险、Schema 和兼容性；
- Organization/Team 拓扑、Role、Agent Profile 和 Executor Assignment；
- 主 Executor、备用 Executor 和能力缺口；
- Resource Space、Policy 和预算绑定；
- 移除成员或禁用 Executor 前显示影响预览。

#### Mission 创建向导

```text
目标与验收
→ 选择数字组织
→ 绑定 Resource Space
→ 选择 Policy、自主等级和预算
→ 预演能力缺口、权限和风险
→ 确认 Plan 并启动
```

自然语言可以帮助填写目标和生成 Plan，但所有关键约束必须以结构化字段确认。

#### Mission 与 Run

- Mission 概览、目标契约、Plan Version 和历史 Run；
- Organization、Role、Agent Instance 与实际 Executor 映射；
- 节点拓扑、结构化交接和 Agent 消息；
- Action、Policy Decision、Approval 和预算；
- 暂停、取消、重新分配、替换 Executor、继续和人工接管；
- Incident、Checkpoint、恢复原因和证据连续性。

#### Governance Center

- Policy Set、Version、Diff、模拟和绑定范围；
- Delegation 当前有效范围、来源、TTL 和撤销；
- 全局 Approval 队列及审批路由；
- 参数摘要或 Policy Version 变化后的失效提示；
- “长期允许”必须创建有资源范围、期限和版本的 Policy Rule，并先展示影响预览；
- Secret 引用、预算、拒绝事件和旁路告警。

#### Knowledge & Evidence

- 通用 Artifact Renderer，按 MIME 类型选择预览；
- Memory 来源、作用域、版本、引用位置和晋升记录；
- Executor → Agent → Delegation → Decision → Action → Artifact 因果链；
- Run Timeline、两个 Run 对比和证据回放；
- 机器验收结果、人工结论和导出报告；
- 代码 Diff、测试报告仅在对应 Artifact 类型出现。

#### Operations

- Executor Fleet、Adapter 和 Provider 健康；
- Run 队列、租约、并发、成本和预算；
- 429 熔断、退避和恢复；
- Incident Center、失联隔离和重新调度；
- 数据库、事件、存储和备份状态。

### 10.5 产品文案

产品面对用户统一使用 Neuron 品牌：

| 当前名称 | 产品名称建议 |
|---|---|
| AIOS Atelier | Neuron Control Center |
| God Hand | Mission Controls / 运行控制 |
| God's Eye | Control Tower / Operations |
| OmniMother | Built-in Coordinator Adapter |
| 创世进程 | Mission Run |
| 母体 | Executor / Agent Instance |
| 永久允许此目标 | 创建有范围和期限的 Policy Rule |
| 全局免确认 | 限时 Autonomy Policy / 自主策略租约 |

内部类名可以渐进迁移，不要为了改名一次性修改所有包和测试。

### 10.6 前端安全

- Token 不硬编码在源码或 URL；
- 本地版启动时建立短期会话；
- WebSocket 使用同一会话鉴权；
- iframe 不同时授予不必要的 script 与 same-origin 权限；
- Artifact 预览按 Run 隔离；
- 高自主等级显示持续风险状态、作用域、到期时间和撤销入口；
- 所有 destructive 操作提供目标和影响范围。
- 不提供脱离 Organization、Resource Space 和 TTL 的全局永久 BYPASS；
- Executor 接入页明确显示治理等级，避免把仅可观察的 Agent 宣传成完全受控。

### 10.7 现有组件迁移地图

| 当前组件 | 推进方向 |
|---|---|
| `ChatSurface` | 降级为 Mission Assistant Drawer，不再承担应用主画布 |
| `ToolsOverlay` | 退役为正式 Router 和可深链页面 |
| `MissionHome` | 拆为 Control Tower 与 Mission Portfolio |
| `WorkflowSurface` | 拆为 Organization Designer 与 Run Topology，两者模型分离 |
| `RunConsole` | 拆为 Run Overview、Actions、Incidents 和 Artifacts |
| `PermissionApprovalPopup` | 接入全局 Approval Center，弹窗只处理当前紧急请求 |
| `PermissionModeToggle` | 改为限时、可撤销、有作用域的 Autonomy Policy Lease |
| `MemoryViewer` / `WikiViewer` | 合并进入 Knowledge Governance，Wiki 只读投影 |
| `KernelMonitor` / `TelemetryRadar` | 合并进入 Operations 与 Incident Center |
| `VfsWorkspaceBridge` | 降为文件型 Resource Connector |
| `CapabilityWorkspace` | 拆入 Capability Catalog 与 Integrations |

迁移采用路由旁路替换，不一次删除旧页面。新页面达到服务器状态恢复、深链和 E2E 门槛后，旧 Overlay 才能退出默认导航。

---

## 11. SDK 与扩展推进方案

### 11.1 Python SDK

当前轻量脚本逐步变为可安装包：

```text
aios-sdk-python/
  pyproject.toml
  src/neuron_sdk/
    client.py
    adapter.py
    executor.py
    capabilities.py
    leases.py
    models.py
    events.py
    tools.py
    errors.py
  tests/
  examples/
```

首批 Preview 接口优先解决外部 Executor 接入：

- 注册 Executor 并提交 Capability Manifest；
- 发送心跳、负载、版本和治理等级；
- 接受带租约、预算和 Resource Scope 的 Assignment；
- 上报 Agent Event、Action Request、Checkpoint 和 Result；
- 响应取消并确认租约终止；
- 处理 Approval 和 Policy 拒绝；
- 写入 Artifact 和受控 Memory；
- 通过 Control Client 创建 Mission、控制 Run 和读取 Evidence。

SDK 不直接暴露内部单例、VFS 实现和数据库模型。Preview 期先稳定 Adapter 语义和一致性测试，不急于承诺所有管理 API 永久兼容。

### 11.2 Java SDK

从现有 `user.sdk` 中提炼：

- 稳定 DTO；
- `NeuronClient`；
- Tool SPI；
- `AgentAdapter` / `PlannerAdapter` SPI；
- Capability、Lease、Action Request 和 Checkpoint 契约；
- Event Listener；
- 兼容策略和弃用周期。

现有 `QueryEngine` 通过 Java `AgentAdapter` SPI 接入，作为第一个参考实现，用于证明内置和外部执行者没有两套生命周期。

### 11.3 MCP

MCP Server/Tool 作为外部 Capability：

- 安装时声明风险和所需凭据；
- 运行时绑定 Agent ToolSet；
- 调用经过 Action Gate；
- 凭据不进入模型上下文；
- 结果标记外部来源；
- 支持超时、取消和审计。

### 11.4 Chrome Extension

当前扩展冻结为实验模块。只有在 Browser Resource Space 已具备会话隔离、权限和审计后才恢复开发。

### 11.5 Adapter Conformance Kit

每个 Adapter 必须在声明相应治理等级前通过自动化套件：

- 协议版本和 Capability Schema；
- 身份伪造、过期租约和重复回调；
- 心跳丢失、取消确认和背压；
- Action Gateway 旁路检测；
- Artifact、Event 和 Result 幂等；
- Checkpoint 与恢复一致性；
- Secret 不进入日志、模型上下文和错误正文。

认证通过只说明 Adapter 符合协议，不代表底层 Agent 的推理质量得到保证。

---

## 12. 测试与质量体系

### 12.1 测试分层

| 套件 | 内容 | 目标耗时 | 默认执行 |
|---|---|---:|---|
| Unit | 领域、解析、状态机和单模块 | 2 分钟以内 | 是 |
| Core Integration | DB、Action Gate、Tool、Memory、Run | 5 分钟以内 | 是 |
| Product E2E | 浏览器到后端完整任务 | 10–20 分钟 | PR/每日 |
| Security Invariant | 越权、审批、路径、恢复重新鉴权 | 10 分钟以内 | PR/每日 |
| Reliability | 重启、断网、重复事件、长运行 | 小时级 | 定时 |
| Benchmark | 延迟、吞吐、资源和论文实验 | 独立 | 否 |

普通构建不能因为论文评测、外部模型、SSH、Slurm 或容器环境缺失而失败。

### 12.2 必须永久保持的安全不变量

1. 未经过 Action Gate 的副作用工具调用数量为 0。
2. 无审批消费者时危险动作执行数量为 0。
3. 未知审批字符串不能转换为允许。
4. 子 Agent 权限不能超过父 Agent。
5. Agent 不能调用 ToolSet 之外的全局工具。
6. `.env`、密钥目录和路径穿越越权成功数量为 0。
7. 参数变化后旧审批复用成功数量为 0。
8. 恢复后旧 Delegation 和危险动作审批复用成功数量为 0。
9. PRIVATE Memory 越权读取成功数量为 0。
10. 审计写入失败不能静默放行危险动作。
11. 伪造 Executor 身份或过期租约产生副作用数量为 0。
12. 跨 Organization / Resource Space 数据和 Capability 越权成功数量为 0。
13. 仅 `OBSERVED` 或 `MANAGED` 的 Adapter 不能被误标为已治理其全部副作用。

### 12.3 必须建立的产品 E2E

- 注册内置 Adapter 与不同实现方式的外部 Executor；
- 验证 Capability Manifest、心跳和治理等级；
- 创建持久 Organization、Role、Agent Profile 和 Executor Assignment；
- 绑定 Resource Space、Policy、Delegation 和预算；
- 创建带机器验收条件的 Mission 与不可变 Plan；
- 两个异构 Executor 在同一 Run 中按角色协作和交接；
- 低风险 Action 按策略自动执行，高风险 Action 进入统一审批；
- 拒绝、过期租约和撤销授权均不产生副作用；
- 一个 Executor 失联后节点暂停，并由用户或策略替换兼容 Executor；
- 替换执行者不要求重写 Mission、Policy 和验收标准；
- Run 完成并聚合通用 Artifact、Memory 和 Evidence；
- 任一副作用可反查 Executor、Agent、Delegation、Policy Decision 和 Approval；
- 页面刷新与后端重启后恢复 Organization、Mission、Run 和 Evidence；
- 创建后续 Run 并按权限召回已确认组织知识；
- 同一控制平面分别运行非代码 Mission 和软件验证 Mission。

### 12.4 测试报告治理

- 每次 CI 使用独立报告目录；
- 构建前清理上次报告，避免把历史失败当成当前结果；
- 报告保存 commit、JDK、OS 和配置摘要；
- 对外只声明可复现套件的结果；
- `evaluation` 和产品回归分别输出，不混合统计。

---

## 13. 构建、启动与发布

### 13.1 本地开发

提供统一启动入口，完成：

- Java 21、Node、数据库和端口检查；
- 依赖安装；
- 后端和前端启动；
- 浏览器打开；
- 健康状态汇总；
- 停止和日志位置说明。

本地模式默认只监听 Loopback，启动时生成短期会话。团队/生产 Profile 未配置安全密钥、允许来源和数据目录时必须拒绝启动，不能回退到固定默认密钥。CORS、认证和错误处理由统一 Middleware 管理，Token 不通过 Query String 传输。

Windows、Linux/macOS 分别提供原生脚本；需要 Python 时统一使用 `python3`。

### 13.2 本地发行

首选一个发行目录：

```text
neuron/
  bin/
  server/
  web/
  config/
  examples/
  migrations/
  README.md
  THIRD_PARTY_NOTICES.md
```

发行包不得包含真实 `.env`、个人目录、旧 Mission、测试数据库、论文原稿和无关实验结果。

### 13.3 Docker 自托管

默认 Compose 只启动 Neuron Control Plane，不挂载 Docker Socket，不附带安全攻击工具容器。扩展 Sandbox 和研究环境使用单独 profile。

### 13.4 发布要求

- Semantic Version；
- Changelog；
- 数据库迁移说明；
- 配置变更说明；
- 已知问题；
- SHA-256；
- 第三方许可证；
- 回滚和备份说明；
- 至少一次全新环境安装验证。

### 13.5 仓库治理基线

当前运行数据和部分生成工作区已经进入 Git 跟踪范围，长期必须整改：

- `neuron-java/.aios/`、`neuron-java/workspaces/`、`var/db/`、运行日志、临时产物和 Continuation 文件不再作为源码提交；
- 需要保留的确定性样例迁移到 `examples/fixtures/`，使用人工审核的小数据集；
- 运行数据根目录默认位于用户数据目录或显式配置目录，而不是源码目录；
- 整改已跟踪文件时先确认备份和保留清单，再从 Git 索引移除，不能直接删除用户数据；
- 增加根级 `LICENSE`、`SECURITY.md`、`CONTRIBUTING.md`、`CHANGELOG.md` 和 `CODEOWNERS`；
- 增加 Maven Wrapper、Node 版本锁定和统一版本来源；
- 后端、前端和 SDK 共享同一产品版本，包名和 UI 不再长期停留在 `0.0.0` 或混合 AIOS/Neuron 品牌。

### 13.6 CI 与发布门禁

#### Pull Request

- Java 编译和离线 Unit/Core Integration；
- TypeScript 类型检查、Lint 和前端单元测试；
- Action Gate、Approval、Delegation、Memory 隔离等安全不变量；
- Agent Adapter Protocol、Capability Schema 和 Conformance 测试；
- API/Event Schema 契约测试；
- 临时 SQLite migration 测试；
- Secret、依赖漏洞和许可证扫描；
- 不访问真实公网 LLM。

#### 主分支

- Fake LLM/Fake Tool 与两个参考 Executor 的确定性 E2E；
- 浏览器核心流程 E2E；
- 数据迁移和重启恢复；
- Windows 与 Linux 支持矩阵；
- 本地发行包与最小容器构建。

#### Nightly

- 真实 Provider 参考流程；
- 429、超时、Executor 失联、重复回调、断网和进程终止故障注入；
- 长时间稳定性、并发和性能测试；
- 备份、升级和回滚演练。

#### Release Candidate

- 未治理副作用、跨 Run/Organization 串线、旧审批复用均为 0；
- Adapter 声明的治理等级与 Conformance 结果一致；
- 确定性 E2E 成功率 ≥ 99%；
- 真实模型参考流程成功率 ≥ 95%；
- 阻断级缺陷为 0；
- 关键依赖无未处理高危漏洞；
- 干净环境安装、升级、备份、恢复和回滚全部通过；
- 输出 SBOM、签名或校验值，正式镜像不使用 `latest`。

---

## 14. 分阶段产品路线

阶段按完成条件推进，不因日期到达自动升级版本。

### 阶段 0：可信协议与工程基线（建议 2–4 周）

目标：让现有仓库可重复构建，修复治理失效点，并冻结控制平面的 canonical contract。

实现：

- 统一配置、版本和启动检查；
- 删除固定密钥和 URL Token；
- Permission fail-closed，删除全局工具执行回退；
- 定义 Executor、Capability、Organization、Agent Profile、Resource Space、Policy、Agent Instance 和 ActionEnvelope；
- 建立 Adapter Protocol Preview 和治理等级；
- 统一 ID、状态和事件 Envelope；
- 核心测试与研究测试分离；
- 清理旧演示数据和发行目录。

出口条件：

- 新环境一次启动成功；
- 安全不变量套件通过；
- Action Gate 旁路数为 0；
- 两个并发 Run 不串状态、日志、资源和证据；
- 前端或审批消费者断开不导致危险动作放行；
- 每个现有 Agent 接入项都能诚实标记治理等级。

### 阶段 1：Local Control Plane Alpha（建议 4–6 周）

目标：证明 Neuron 可以管理执行者，而不是只能运行自己的 Agent。

实现：

- Executor Registry、Capability Manifest、心跳、取消和隔离；
- 将 `QueryEngine` 包装为内置 Agent Adapter；
- 实现一种不同运行方式的通用 HTTP 或 Python SDK Executor；
- 最小 Organization、Role、Agent Profile、Executor Assignment 和 Resource Space；
- Mission、Plan、Run、Policy、Approval 和 Evidence 闭环；
- SQLite 控制平面元数据；
- Control Tower、Agent Network 和 Mission Control 最小页面；
- 一键启动和 Adapter 握手自检。

出口条件：

- 至少两个不同实现方式的 Executor 使用同一 Mission/Event/Result 契约；
- 同一 Role 更换兼容 Executor 时不修改 Mission 和 Policy；
- 禁用或离线 Executor 不再获得新租约；
- 所有受管副作用能反查身份、授权、决策和结果；
- 用户不打开聊天或代码编辑器也能完成注册、组队、启动、暂停和验收。

### 阶段 2：受治理数字组织（建议 4–6 周）

目标：让多个异构 Executor 以长期组织、角色和委派关系协作。

实现：

- 持久 Organization、Role Definition、Agent Profile、Executor Assignment 和团队模板；
- Capability Requirement、Executor Router 和备用执行者；
- 结构化 Agent 消息、交接和来源追踪；
- Delegation Lease、能力子集、资源范围和预算；
- Policy Version、模拟、Diff 和绑定；
- 全局 Approval Center、撤销和职责分离；
- 组织、Mission 和 Agent 维度的成本与风险视图。

出口条件：

- 至少 3 个 Agent、来自至少 2 种 Executor 实现完成协作 Mission；
- 子 Agent 权限扩大成功数为 0；
- 100% 受管 Action 可追溯到 Organization、Role、Executor 和 Delegation；
- Agent 交接通过 Schema 校验并保存来源；
- 连续 20 次协作 Mission 至少 19 次进入正确终态。

### 阶段 3：长期 Mission、恢复与证据（建议 6–8 周）

目标：让数字组织能够持续运行，并在失联、限流和进程重启后保持语义连续。

实现：

- Run、Node、Agent Instance、Lease 和 Incident 持久化；
- Checkpoint、Continuation 和幂等 Action Ledger；
- Executor 失联检测、替换和重新调度；
- 429 全局熔断、Provider 健康和人工接管；
- 恢复重新鉴权，旧 Delegation、Lease 和 Approval 失效；
- 组织 Memory 的来源、作用域、晋升、冲突和访问控制；
- Evidence Replay、Artifact 血缘和证据导出。

出口条件：

- 服务重启后的指定 Run 继续成功率 ≥ 95%；
- 已完成副作用重复执行数为 0；
- 24 小时故障注入任务无状态或证据丢失；
- 429 不进入无限自愈或工具循环；
- 恢复后旧授权复用成功数为 0；
- Executor 替换后已有 Evidence 链保持连续。

### 阶段 4：Adapter 开发者平台（建议 6–8 周）

目标：把阶段 1 的内部 Preview 契约稳定为可被第三方采用的接入平台。

实现：

- 稳定 REST、Event 和 Agent Adapter API；
- Python SDK、Java SDK 和 Tool/Runner SPI；
- Adapter Conformance Kit 与治理等级认证；
- MCP Gateway；
- 至少一个第三方框架 Adapter；
- API 版本、兼容矩阵和弃用策略；
- 示例 Executor、开发者文档和诊断工具。

出口条件：

- 外部开发者在 60 分钟内接入自定义 Executor；
- 至少 3 个非内置 Adapter 通过一致性套件；
- MCP 和框架 Agent 的受管 Action 无法绕过治理；
- SDK 具备独立版本、测试和发布；
- 调研、数据处理和软件验证 Mission 无需修改核心 Runtime 即可执行。

### 阶段 5：团队自托管控制平面（建议 8–12 周）

目标：让真实团队管理自己的 Agent Fleet 和长期数字组织。

实现：

- 多用户、Human Principal、Organization 和 Resource Space；
- RBAC、团队 Policy、审批路由和职责分离；
- PostgreSQL、对象存储和远程 Runner；
- 集中 Secret Manager 与凭据代理；
- 配额、通知、Webhook 和运维面板；
- 备份、恢复、审计保留和合规导出；
- 安全升级、回滚和数据迁移测试。

出口条件：

- 3 个真实团队连续使用 4 周；
- 跨 Organization 权限和数据泄漏数为 0；
- 安装、备份、恢复、升级和回滚演练全部通过；
- 无高危未处理安全问题；
- 核心 API、事件、Adapter 和数据模型达到兼容承诺。

### v1.0 完成定义

Neuron v1.0 不是“所有模块开发完毕”，而是满足：

1. 本地版和团队自托管版均可重复安装和升级。
2. 多个不同来源的 Executor 使用统一协议接入，内置 Agent 不享有旁路。
3. Mission、Policy、Memory 和 Evidence 不绑定某个特定执行者。
4. 所有声称受管的副作用动作经过治理和审计。
5. 多 Agent 委派、资源、记忆和恢复边界经过测试。
6. Run 可持久化、替换 Executor、继续和追责。
7. 第三方可以通过稳定 SDK 接入并验证自己的治理等级。
8. 至少两个不同任务类别和真实团队持续使用，而不仅是演示数据。

Neuron v1.0 的标志不是拥有一个更强的内置 Agent，而是不同 Agent 无需改变核心推理逻辑即可被统一接入、授权、协作、替换、恢复和追责。

---

## 15. 最近六周的具体代码顺序

### 第 1 周：协议、安全和构建基线

- 建立统一配置、版本和 profile；
- 删除前端固定 Token；
- 审批无订阅/未知决策改为 DENY；
- 删除 `QueryEngine` 全局工具回退；
- 盘点全部 `tool.call`、Shell、MCP 和外部副作用旁路；
- 定义 Agent 接入治理等级和快速核心测试 profile。

### 第 2 周：控制平面领域对象与 SQLite

- 定义 ExecutorRegistration、Capability、Organization、Role、AgentProfile 和 ExecutorAssignment；
- 定义 ResourceSpace、PolicySet、Mission、PlanVersion、Run 和 AgentInstance；
- 增加 Repository 接口和 SQLite migration；
- 导入旧 Mission/Continuation JSON；
- 统一 ID、ActionEnvelope 和 Timeline Event Schema。

### 第 3 周：Agent Adapter 与 Registry

- 定义 `AgentAdapter` Preview 协议；
- 将 `QueryEngine` 包装为内置 Adapter；
- 实现通用 HTTP 或 Python SDK 参考 Adapter；
- 建立 Executor Registry、Capability Manifest、心跳、取消和隔离；
- 实现 Adapter Conformance 基础用例；
- 前端增加 Agent Network 最小页面。

### 第 4 周：数字组织与治理闭环

- 创建持久 Organization、Role、Agent Profile 和 Executor Assignment；
- Resource Space 和 Policy Binding；
- canonical manifest 节点使用 Role/Capability Requirement；
- 节点固定 ToolSet，Action Gate 覆盖文件与 Shell；
- Approval 持久化；
- 免确认模式改为 Resource Space/Run + TTL 的 Autonomy Policy Lease。

### 第 5 周：异构 Mission 与证据

- Mission Application Service 和 immutable Plan Version；
- 两个不同 Executor 按角色完成同一 Run；
- 统一 Artifact、Memory 和 Evidence 元数据；
- Executor、Agent、Delegation、Action 和 Artifact 血缘；
- Control Tower、Mission Control、Approval 和 Evidence 最小页面；
- 刷新后按事件游标恢复 Active Run。

### 第 6 周：故障、替换、E2E 和发行

- 测试 Executor 失联、拒绝、撤销、429、重复回调和后端重启；
- 测试兼容 Executor 替换且 Mission/Policy 不变；
- 建立非代码 Mission 与软件验证 Mission 两条浏览器 E2E；
- 一键启动、Adapter 握手自检和干净发行包；
- 邀请外部试用，记录接入耗时、治理覆盖、完成率和失败原因。

六周 Alpha 的完成定义是：同一个 Mission 由两个异构 Executor 受控协作；其中一个失效时可以安全暂停或替换；所有受管 Action 和 Artifact 具有连续证据链。能够修改代码不构成 Alpha 完成条件。

---

## 16. 指标与质量门槛

### 16.1 产品指标

- 新用户首次成功启动时间：不超过 10 分钟；
- 内置参考 Adapter 完成注册和自检：不超过 5 分钟；
- 外部开发者接入参考 Executor：Preview ≤ 60 分钟，稳定版 ≤ 30 分钟；
- 受治理异构 Mission 正确终态率：Alpha ≥ 90%，Beta ≥ 95%；
- 同等 Capability Executor 替换后 Mission 连续成功率：Beta ≥ 90%；
- 用户不依赖聊天或终端完成注册、组队、运行和验收的比例：≥ 80%；
- 受管 Action 与 Artifact 证据完整率：100%；
- 至少两个任务类别持续通过同一控制平面 E2E。

### 16.2 安全指标

- Action Gate 绕过数：0；
- 越权委派成功数：0；
- 未审批危险副作用数：0；
- PRIVATE Memory 越权成功数：0；
- 旧审批跨参数/恢复复用成功数：0；
- 跨 Organization/Resource Space 数据泄漏数：0；
- 过期租约、伪造 Executor 身份和重复回调产生副作用数：0；
- 真实密钥进入 Agent 上下文、前端、日志或发行包数量：0。

### 16.3 接入与可靠性指标

- Adapter Conformance 通过率：标记为稳定的 Adapter 必须为 100%；
- Executor 失联检测并停止新调度：不超过配置的两个心跳窗口；
- 取消信号确认率：Beta ≥ 99%；
- 服务重启后 Run 继续成功率：≥ 95%；
- 已完成副作用重复执行率：0；
- 429 后进入无意义 LLM 自愈的次数：0；
- Mission Service 中按具体 Executor 品牌编写的业务分支：持续趋近于 0。

### 16.4 工程指标

- 核心回归：5 分钟以内；
- 主分支构建成功率：≥ 95%；
- P0/P1 flaky test：0；
- 核心领域和治理模块分支覆盖：逐步达到 80%；
- API breaking change：必须有版本、迁移和弃用说明；
- 每个发布版本至少一次全新环境安装验证。

### 16.5 性能指标

- Action Gate 决策 P95：< 10 ms；
- 治理层单动作额外开销 P95：< 100 ms；
- 100 个在线 Executor 的心跳与状态聚合不阻塞 Run 调度；
- 1000 条 Timeline 查询：< 2 秒；
- 控制台核心页面可交互：< 3 秒；
- 本地服务冷启动：< 60 秒；
- 空闲状态资源占用必须可测量并持续下降。

---

## 17. 模块取舍与资源分配

### 17.1 持续投入

- Executor Registry、Agent Adapter、Gateway 和 Conformance Kit；
- Organization、Role、Agent Profile、Executor Assignment 和 Resource Space；
- Capability Catalog、Mission、Plan、Run 和租约；
- Action Gate、Permission、Delegation、Approval；
- Policy、Memory、Evidence、Artifact、Checkpoint 和 Recovery；
- Control Tower、Operations、SDK 和 MCP；
- 构建、测试、迁移、发行和文档。

### 17.2 保留但冻结

- Browser/RPA；
- AST/LSP 高级分析；
- 图记忆和语义缓存；
- WASM 插件沙箱；
- Remote、SSH、Slurm、Modal；
- 特定 A2A Federation 实现和 Cluster；
- Chrome Extension。

### 17.3 移出默认产品路径

- Dream、Evolution、类脑命名和未经验证的自动生命化产品功能；
- Camera、Audio、Display 等设备隐喻；
- HackingTool 默认容器；
- 论文专用评估和生成数据；
- iCAN 预演接口的用户入口；
- 聊天框、代码编辑器和代码 Diff 作为产品默认首页；
- 只提升内置编码 Agent、不能增强接入或治理能力的专用模块；
- 任何没有真实用户流程的实验面板。

代码可以保留在 `experimental`、`research` 或独立仓库，但不能进入默认启动装配、核心回归和普通用户导航。

### 17.4 AGI 研究轨的资源边界

持续学习、世界模型、元认知、自动策略更新和多智能体涌现可以保留为长期研究方向，但必须与产品主线分账：

- 独立模块、依赖、数据集、评测和发布 Profile；
- 默认不获得真实副作用权限；
- 不修改生产 Policy 和长期 Memory，除非经过人工晋升；
- 每项研究必须有基线、消融、可重复结果和失败记录；
- 在控制平面 Alpha 稳定前，研究投入不超过团队容量的 15%–20%；
- 只有证明跨任务能力持续提升且安全不变量不退化，才提交迁入产品的 ADR。

Neuron 可以成为 AGI 系统的实验与运行底座，但不能让远期研究反过来阻塞当前控制平面的可用性。

---

## 18. 团队推进方式

如果团队为 2–5 人，建议按长期责任域分工，而不是按临时页面分工：

| 责任域 | 主要职责 |
|---|---|
| Platform/Adapters | Executor Registry、Agent Gateway、SDK、Capability 和一致性套件 |
| Runtime | Mission、Run、调度、租约、恢复、性能和稳定性 |
| Governance | Action、Permission、Delegation、Approval、Secret |
| Product | Organization、Mission Control、Control Tower、Evidence 和用户体验 |
| Data/Quality | SQLite、Memory、Event、测试、迁移和发布 |
| Product/Research | 用户访谈、文档、评估、演示和对外材料 |

人数较少时可以兼任，但每个核心模块必须有明确负责人。

### 每个迭代的 Definition of Done

一个功能只有同时满足以下条件才算完成：

1. 有明确用户入口和返回结果；
2. 使用统一领域 ID 和状态机；
3. 通过权限和审计边界；
4. 有单元或集成测试；
5. 有失败、取消和重试行为；
6. 页面刷新或服务重启后的行为明确；
7. 有用户文档和配置说明；
8. 不依赖个人机器上的隐式文件或密钥；
9. 已在全新环境验证；
10. 指标能够证明它解决了问题；
11. 明确支持哪些 Executor 和治理等级；
12. 替换兼容 Executor 后 Mission、Policy 和 Evidence 语义仍成立。

---

## 19. 风险和止损规则

| 风险 | 表现 | 止损规则 |
|---|---|---|
| 范围再次膨胀 | 每周新增包和概念，主流程仍不通 | 新能力必须替换或完成现有用户步骤，否则进入实验区 |
| 大规模重写 | 数月不能交付可运行版本 | 使用 facade 和迁移适配器，每两周交付纵向结果 |
| 只做后端 | 控制台看不到真实状态 | 每个 Runtime 能力必须有 API、事件和最小 UI 证据 |
| 重新变成编码 Agent | 首页回到聊天/编辑器，成功只看代码生成 | 内置编码能力只能是 Adapter 或模板；核心里程碑必须由异构 Executor 验收 |
| 平台空心化 | 只有抽象接口，没有第二种真实 Executor | 阶段 1 必须接入两个不同实现，阶段 4 至少三个 Adapter 通过一致性测试 |
| 虚假治理 | 只能看日志却宣传能控制外部 Agent | 按 Connected/Observed/Managed/Governed/Recoverable 明确标级，不可拦截就不能称 Governed |
| 只做演示 | 固定输入能跑，替换 Agent 或换任务类型就失败 | 每阶段至少测试两个 Executor；Beta 同时验证非代码与软件任务 |
| 权限为提示词 | 模型被要求“不要做”，工具仍能做 | 权限必须在执行边界强制检查 |
| 自动恢复失控 | 错误导致无限 LLM 和工具循环 | 有限预算，429 暂停，恢复由状态机驱动 |
| 研究测试污染产品 | 构建慢、历史报告混乱 | 产品 CI、Benchmark、论文评估完全分离 |
| 数据双写 | JSON、内存和 SQLite 状态不一致 | 每类数据只有一个事实来源 |
| 前端全局状态串线 | 旧计划部署新拓扑、事件串 Run | 所有服务器实体按 ID 查询，实时事件按 cursor 归属 |
| 过早商业化 | 核心产品未稳定就做多租户、计费 | Local Control Plane 的真实采用和稳定性达标后再做团队版 |
| AGI 口号替代产品 | Dream/Evolution 命名增加，评测与主链无改善 | 研究轨独立评测与资源上限，未经证据不得进入产品声明 |

---

## 20. 文档体系

长期应维护：

- `README.md`：10 分钟快速启动；
- `docs/product.md`：产品和用户流程；
- `docs/architecture.md`：模块边界和依赖方向；
- `docs/domain-model.md`：对象、字段和状态机；
- `docs/adapter-protocol.md`：Executor 接入、Capability、租约、事件、取消和恢复协议；
- `docs/conformance.md`：Adapter 治理等级和一致性测试；
- `docs/organization-model.md`：Organization、Role、Assignment、Resource Space 和 Policy Binding；
- `docs/security-model.md`：威胁模型和安全不变量；
- `docs/api/`：REST、事件和 SDK；
- `docs/deployment/`：本地、Docker、备份和升级；
- `docs/troubleshooting.md`：常见故障；
- `docs/adr/`：关键架构决策记录；
- `CHANGELOG.md`：版本变化；
- `THIRD_PARTY_NOTICES.md`：第三方依赖。

现有比赛规划和论文材料只作为特定时期材料，不再承担产品架构事实来源。

---

## 21. 最终判断

Neuron 已经拥有足够多的运行时和治理模块。接下来真正决定项目价值的，不是再造一个更会回答问题或写代码的内置 Agent，而是建立一层不会随着模型和执行者更换而消失的控制平面。

最终产品应让操作者清楚感受到：

1. 我可以接入来自不同模型、框架和运行环境的 Executor；
2. 我可以把它们组成长期存在的数字组织，并明确角色和替补关系；
3. 我可以限制每个身份能使用的 Capability、数据、预算和时间；
4. 我知道每次 Action 的授权来源，高风险行为会等待正确审批人；
5. Agent 失联、限流或失败后，我可以暂停、替换、恢复或人工接管；
6. 替换 Executor 后，Mission、Policy、Memory 和 Evidence 不会一起丢失；
7. 每个结果都能反查 Executor、Agent、Delegation、Action、Memory 和 Approval；
8. 整套控制平面可以在本地或自己的服务器上持续运行。

因此，项目推进总原则确定为：

> **先做成能管理异构 Agent 数字组织的可信控制平面，再扩展 Adapter 生态和团队部署；软件研发只是首批验证模板，不是产品类别。**

Codex 类编码 Agent、自研 Agent、本地模型、第三方框架和确定性程序都可以是 Neuron 管理的执行者。Neuron 的壁垒不是替它们推理，而是提供跨执行者的身份、组织、治理、连续性和证据。

任何新代码都应该回答四个问题：

1. 它是否增强了异构 Agent 的接入、组织、治理、连续性或证据能力？
2. 替换其中一个兼容 Executor 后，Mission、Policy 和 Evidence 语义是否仍然成立？
3. 它属于哪一个核心领域对象和生命周期？
4. 如何通过测试证明不存在未经治理的受管副作用？

如果不能回答，就只进入场景 Adapter、实验区或研究轨，不进入控制平面核心。
