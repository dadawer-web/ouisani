# Control Plane Event v1

状态：`P4-01-B PASS`（事件 Schema、关联 ID 矩阵和 golden fixtures 已冻结）。

规范源文件：

`neuron-java/src/main/resources/contracts/control-plane-event/v1/control-plane-event-v1.schema.json`

事件的通用字段是 `schemaVersion`、`eventId`、`type`、`sequence`、`timestamp`、`traceId` 和结构化 `payload`。关联 ID 按 `x-associationMatrix` 校验；不适用的 ID 必须省略，不能填充虚假值。

## 顺序与幂等

- 没有 `runId` 的系统/注册级事件使用 `sequence=0`。
- 同一 `runId` 的事件 sequence 严格递增；消费者以全局唯一 `eventId` 去重。
- `traceId`、关联 ID 和 payload 只包含受界定的标量或稳定 DTO，不序列化 Java 类名、Throwable、Secret 或 Provider 客户端。
- v1 消费者忽略未知可选字段。删除、重命名或改变字段语义必须升级到 v2。

## Golden 验证

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=ControlPlaneEventV1SchemaTest" test
```

该测试把 schema 的类型和关联矩阵与纯 Java `ControlPlaneEvent` 契约逐项比对，并扫描 golden event 的内部实现名和凭据模式。
