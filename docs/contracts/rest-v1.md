# REST API v1

状态：`P4-01-C PASS`（当前 `/api/v1` route inventory、OpenAPI、公共错误、幂等和 cursor 约定已冻结）。

规范输入是 `docs/contracts/rest-v1.routes.json`；生成器是 `scripts/generate_public_contracts.py`；生成物是：

`neuron-java/src/main/resources/contracts/rest/v1/openapi.json`

生成命令：

```powershell
cd E:\ouisani
python scripts/generate_public_contracts.py
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn "-Dtest=RestV1OpenApiContractTest,ApiV1ContractTest,ApiV1ContractArchitectureTest" test
```

所有 `/api/v1` 操作都使用 Neuron session Bearer 认证并返回结构化 `ErrorResponse`。命令（心跳观察除外）必须带 `Idempotency-Key`；相同 key/digest 返回原结果，不同 digest 返回冲突。事件和分页 cursor 是不透明值，消费者按 `eventId` 去重并从 `nextCursor` 继续。

旧 `/api/*` 路由不删除；OpenAPI 在对应操作的 `x-legacyPath` 中记录兼容映射。生成物不应手工编辑，修改 route inventory 后重新运行生成器并提交测试证据。
