# P0-03-B READY / 执行记录

| 字段 | 值 |
|---|---|
| taskId | P0-03-B |
| 日期 | 2026-08-22 |
| 状态 | PASS（HTTP 迁移与前端离线验收） |
| 前置 | P0-03-A 代码验收通过；Cookie session bootstrap 已接入 |

## 原子批次

- B-1：`src/lib/api.ts`、`chatStream.ts`、`App.tsx`、memory/mission/permission/workflow store。
- B-2：Capability、Chat、Kernel、Memory、Run、VFS 组件及其余 HTTP 调用点。

所有 HTTP 请求现在经过 `apiClient`，支持 Cookie/Bearer、AbortSignal、超时、
traceId 和统一 401/403；凭据不进入 URL、localStorage 或生产组件常量。原有
App/store 用户状态和视觉结构保留，仅替换网络边界。

## 本次证据

```text
cd E:\ouisani\neuron-workflow-ui
npm run check       EXIT_CODE=0
npm run lint        EXIT_CODE=0
npm run test:run    4 files / 7 tests passed, EXIT_CODE=0
npm run build       EXIT_CODE=0
```

测试运行时间：2026-08-22 08:31（Asia/Shanghai）。
