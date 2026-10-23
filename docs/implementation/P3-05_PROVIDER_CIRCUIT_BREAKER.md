# P3-05 Provider 429 全局熔断与健康状态

| taskId | 状态 | 日期 |
|---|---|---|
| P3-05 | PARTIAL（Provider 熔断、节点等待、Incident、持久恢复和离线验证完成；canonical UI 的人工恢复/Provider 切换命令尚未接通） | 2026-08-28 |

## 已实现的真实产品边界

- `ProviderFailureCategory` 统一分类 `RATE_LIMITED`、`QUOTA_EXHAUSTED`、`AUTH_FAILED`、`TRANSIENT` 和 `PERMANENT`。配额/计费错误即使不是 HTTP 429 也归入 `QUOTA_EXHAUSTED`；只保留经过格式校验的 provider request id，不持久化响应正文或凭据。
- `ProviderCircuitKey` 以 `provider/accountRef/model` 为作用域。`accountRef` 在 OpenAI 适配器中是 API key 的 SHA-256 指纹，不是密钥正文。`ProviderCircuitBreaker` 实现 `CLOSED → OPEN → HALF_OPEN`，限制半开探针，解析秒数/RFC1123 `Retry-After`，失败使用带抖动退避。
- 熔断状态写入 SQLite `provider_circuit_states`。v39 是新增熔断/Incident 迁移，v40 是针对既有运行时事实表的顺序约束修复，使 `WAITING_PROVIDER` 能被持久化；未修改已发布 migration。重启由 store reload 保持 OPEN、Retry-After 和失败元数据。
- `OpenAiAdapter` 在发送请求前取得 circuit permit；OPEN 时在 HTTP client 之外拒绝，首个 429/配额错误打开共享 circuit，后续请求不会离开进程。成功响应关闭/完成探针；429/配额异常直接返回，不进入工具循环或 OmniMother 自愈。
- `ProviderCircuitIncidentCoordinator` 将全局 provider Incident 与 Organization/Run/Node 作用域 Incident 分开持久化；节点先写作用域 Incident，再在同一 Run journal 事务中转为 `WAITING_PROVIDER`、写 Timeline/outbox/Evidence。重复通知不重复切换节点或制造事件风暴，Evidence 可从受影响 Incident 反查到 Run/Node。
- `/api/v1/provider-circuits` 和 Incident Center 展示 provider scope、状态、Retry-After、分类、探针和受影响组织/Run；组织过滤通过后端作用域查询，避免跨组织泄露。当前“人工切换 Provider / Executor”导航到 Agent Network；Canonical Run Control 可暂停/取消，恢复仍需 P3-04 的显式重新鉴权流程，未伪造自动恢复。

## 本轮证据

Java 21 环境：

```powershell
$env:Path = 'D:\JDKS\bin;' + $env:Path
java -version
mvn -version
```

结果：Maven 3.9.9 的实际 JVM 为 Microsoft OpenJDK `21.0.9`。

后端编译与离线目标套件：

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
mvn '-Dtest=ProviderCircuitBreakerTest,ProviderCircuitIncidentCoordinatorTest,IncidentRepositoryTest,LlmCallGateTest,OpenAiAdapterUsageTest,RuntimeStateRepositoryTest,ExecutorHealthServiceTest' test
mvn -DskipTests compile
```

结果：2026-08-28 13:20:39，`26` tests，`0` failure/error/skipped，`BUILD SUCCESS`；13:23:09，`mvn -DskipTests compile`，`BUILD SUCCESS`。覆盖：并发 429 单次开闸、作用域隔离、Retry-After、半开探针上限与恢复/失败抖动、SQLite 重启、节点 `WAITING_PROVIDER`、Incident/Evidence 作用域反查、429 后第二次请求零 HTTP 调用，以及 Fake Provider 自愈调用计数为 0。

前端环境与门禁：

```powershell
cd E:\ouisani\neuron-workflow-ui
node --version
npm --version
npm run check
npm run lint
npm run test:run
npm run build
```

结果：Node `v24.19.0`、npm `11.6.2`、lockfileVersion `3`；check/lint/build 退出码 0；Vitest `18` files、`43` tests 全部通过（退出码 0）。build 仅有既有 chunk/dynamic import warning，无编译失败。

```powershell
cd E:\ouisani
git diff --check
```

结果：无输出，退出码 0。

## 测试替身与未证明项

测试只使用临时 SQLite、固定 Clock、内存 Fake Provider、临时 loopback HTTP stub（`127.0.0.1`）；没有触发真实 Provider、没有公网请求，也没有用 fake 响应冒充生产 Provider 证据。生产代码是真实的 circuit 状态、OpenAI 请求前 gate、SQLite 持久化、Incident/Runtime journal 和 API/UI 查询边界。

仍为 `NOT_PROVEN` 或本工单未完成：

1. 没有真实 Provider 配额/429 证据，按要求禁止故意触发真实 API；真实 Provider 行为仍 `NOT_PROVEN`。
2. Canonical UI 尚未提供带重新鉴权、Checkpoint/Lease 重签发和安全作用域校验的“恢复”命令；Provider 切换目前是进入 Agent Network 的人工入口，不是静默改写既有 Lease。P3-04 的 Resume 流程仍是前置安全边界。
3. 全产品其它旧 LLM/Process/MCP/Remote/Browser 旁路和跨 JVM exactly-once 不因本切片而改变，继续按各自迁移卡记录。

因此本卡的核心 Provider 429 fail-closed/持久健康闭环已通过离线证据，但整卡按要求标记 `PARTIAL`，不能宣称生产 Provider 或自动恢复已通过。

