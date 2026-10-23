# P0-03-D READY / 执行记录

| 字段 | 值 |
|---|---|
| taskId | P0-03-D |
| 日期 | 2026-08-22 |
| 状态 | PASS（负面扫描与 CORS 护栏） |
| 前置 | P0-03-B、C 代码验收通过 |

## 原子边界

删除后端所有网络源码的 `queryParam("token")`/`extractFromQuery` 路径，移除
前端固定 `AIOS-SUPER-SECRET-KEY` 与 URL token；后端 CORS 从 `*` 收敛为明确的
localhost/127.0.0.1 UI allowlist。旧 query token 不再是兼容路径，也没有替换成
另一个硬编码凭据。

## 本次证据

```text
rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=" E:\ouisani\neuron-workflow-ui\src
No matches

rg -n 'queryParam\("token"\)|extractFromQuery' E:\ouisani\neuron-java\src\main\java
No matches

rg -n 'Access-Control-Allow-Origin.*\*|anyHost\(\)' E:\ouisani\neuron-java\src\main\java
No matches

mvn "-Dtest=AuthManagerTest,LocalSessionManagerTest,P003AuthBoundaryArchitectureTest" test
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```
