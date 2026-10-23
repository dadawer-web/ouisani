# P0-07 READY：版本化事件 Envelope 与旧 EventBus 适配器

状态：PASS（已实施并验收，2026-08-21）

任务编号：P0-07  
依赖：P0-06 PASS（A/B/C 已分别通过；父 Epic 汇总 13 项测试通过）  
产品能力：治理 / 连续性 / 证据  
涉及数据库：否  
涉及 HTTP/WebSocket：否；只保留旧 EventBus 兼容适配  
涉及公共 API/Event：是，新控制平面事件契约；旧 channel 名和旧发布方不迁移

## 当前代码证据

- `core.network.EventBus` 是旧的字符串 channel pub/sub，内部订阅异步执行；本工单不得改变其语义。
- `core.network.AiosEventSchema` 已存在，但依赖 Gson/EventBus、字段偏向内置 Agent Loop，不能直接作为新的 Domain 契约。
- `EventBusUpstreamMetaTest` 是现有兼容基线，必须作为目标测试的一部分重新运行。
- `GraphEngineEvent` / `EventBusBridgeLayer` 属于旧 Workflow/DAG 发布路径，本工单只新增适配器，不迁移它们。
- P0-06 Domain 包已冻结 `StableId`、`SchemaVersion`、Executor/Organization/Resource 引用模型。

## 精确修改白名单

生产文件（6 个）：

- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/event/ControlPlaneEvent.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/event/EventEnvelope.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/event/EventPayload.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/event/DomainEventPublisher.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyEventBusAdapter.java`
- `neuron-java/src/main/java/module-info.java`

测试文件：

- `ControlPlaneEventTest.java`
- `LegacyEventBusAdapterTest.java`
- `ControlPlaneEventArchitectureTest.java`

只读参考：

- `core/network/EventBus.java`
- `core/network/AiosEventSchema.java`
- `core/network/EventBusUpstreamMetaTest.java`
- `user/apps/omnifactory/GraphEngineEvent.java`
- `user/apps/omnifactory/EventBusBridgeLayer.java`
- `module-info.java` 当前完整 diff

禁止修改：

- 旧 EventBus、所有旧 channel 名、AiosEventSchema、GraphEngine/EventBusBridgeLayer
- AppGateway、SystemStreamRoutes、前端 WebSocket/SSE、数据库和所有旧发布方
- Domain 包对 `core.network.EventBus` 的 import

## 实现契约

1. `EventEnvelope` 使用不可变字段：`SchemaVersion schemaVersion`、`StableId eventId`、稳定 `type`、非负 `sequence`、`Instant timestamp`、可选 `traceId`、稳定 `EventPayload`，以及明确的 organization/executor/profile/instance/resource/mission/run/node/policy 关联 ID。
2. `ControlPlaneEvent` 定义事件类型和 required/optional ID 矩阵。注册/组织事件不能伪造 Run ID；Run 事件必须有 `runId`，适用的组织、Executor、Profile、Instance、ResourceSpace、Mission ID 缺失时拒绝构造或发布。
3. `EventPayload` 只允许稳定 DTO 字段和结构化错误 payload（`code`、安全 `message`、`retryable`、可选 details）；不得保存 Throwable、内部类名、堆栈或任意对象图。
4. `DomainEventPublisher` 是纯 Java port；Domain event 包不能依赖 `core.network.EventBus`、Javalin、Gson/Jackson、SQLite、QueryEngine 或 Provider。
5. `LegacyEventBusAdapter` 位于 integration 包，接收显式 channel mapping 和旧 EventBus；新事件转换为稳定 legacy DTO 后发布，不改变旧 channel。缺少映射返回结构化拒绝。
6. Adapter 在本进程内维护 `eventId` 去重和每个 `runId` 的 sequence；同一 eventId 返回 duplicate，不重复广播；同一 Run 的 sequence 不严格递增则拒绝。系统级事件不伪造 Run sequence。
7. 不增加异步线程来“修复”顺序；EventBus 原有 fire-and-forget 只由 adapter 兼容调用承担。
8. `module-info.java` 只新增真正公共的 `event` 与 `integration` 包 export，保留当前用户 diff；不新增依赖。

## 验收命令

修改前基线：

```powershell
cd E:\ouisani\neuron-java
mvn "-Dtest=EventBusUpstreamMetaTest" test
```

实现后：

```powershell
mvn -DskipTests compile
mvn "-Dtest=ControlPlaneEventTest,LegacyEventBusAdapterTest,ControlPlaneEventArchitectureTest,EventBusUpstreamMetaTest" test
rg -n "com\.ouisani\.aios\.core\.network\.EventBus|io\.javalin|com\.google\.gson|com\.fasterxml\.jackson|org\.xerial\.sqlitejdbc|QueryEngine|drivers|memory\.providers" src/main/java/com/ouisani/aios/core/controlplane/event
git diff --check
```

测试必须覆盖：round-trip/稳定 DTO、未知或缺失 required ID、错误事件、schema 兼容、同 Run sequence 单调性、eventId 幂等、旧 channel 映射、旧 `EventBusUpstreamMetaTest` 回归，以及 domain 包不依赖旧 EventBus。

## 停止条件

- P0-06 任一子工单证据消失或 Domain 字段需要重新改名。
- 需要修改旧发布方、旧 channel、数据库、HTTP 或前端才能通过测试。
- 生产文件超过 8 个，或发现 required/optional ID 矩阵无法在一个稳定事件类型表中表达。
- 只能通过序列化内部对象、Throwable 或异步重排事件来实现。

## 实际实现与验收证据

- 新增纯 Java `ControlPlaneEvent`、不可变 `EventEnvelope`、稳定 `EventPayload` 和 `DomainEventPublisher` port；事件类型带 required/optional 关联 ID 矩阵，构造时拒绝缺失 required ID。
- 新增 `LegacyEventBusAdapter`：显式 channel mapping、稳定 JSON DTO、结构化拒绝、同 Run sequence 严格递增、进程内 eventId 幂等；不修改旧 EventBus、旧 channel 或旧发布方。
- `EventPayload.Error` 只携带 code/message/retryable/details；适配器 round-trip 不序列化 Throwable 或内部类对象图；同主版本 minor schema 可兼容，major version 拒绝。
- `mvn -DskipTests compile` 于 22:29:05 BUILD SUCCESS。
- `mvn "-Dtest=ControlPlaneEventTest,LegacyEventBusAdapterTest,ControlPlaneEventArchitectureTest,EventBusUpstreamMetaTest" test` 于 22:31:12 运行 17 项，0 failure/error/skipped，BUILD SUCCESS。
- 架构扫描 `src/main/java/com/ouisani/aios/core/controlplane/event` 未命中 EventBus、Javalin、Gson/Jackson、SQLite、QueryEngine、drivers 或 Provider；`git diff --check` 无输出。
- 未迁移旧发布方、未创建第二套 UI 通道、未引入数据库/HTTP/异步重排；持久化事件账本仍不在本工单范围。
