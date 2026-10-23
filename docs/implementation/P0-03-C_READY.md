# P0-03-C READY / 执行记录

| 字段 | 值 |
|---|---|
| taskId | P0-03-C |
| 日期 | 2026-08-22 |
| 状态 | PASS（Cookie WS/受控重连离线验收） |
| 前置 | P0-03-A、B 代码验收通过 |

## 原子边界

后端 `AppGateway`、`SyscallServer`、`SystemAlertRoutes`、`SystemStreamRoutes`、
`PermissionApprovalRoutes`、`MigrationRoutes`、`RemoteDeviceRoutes` 在订阅前统一
验证 Cookie/Bearer；前端 App、alerts、permission、telemetry、control 使用
`RealtimeClient`。`RealtimeClient` 提供 cursor、eventId 去重、scope 分发、指数
退避、显式 dispose，并在认证失败时停止重连；系统流保留现有事件解析和兼容通道。

## 本次证据

```text
cd E:\ouisani\neuron-workflow-ui
npm run test:run
Test Files  4 passed (4)
Tests       7 passed (7)

mock 覆盖：首帧 Bearer 不进 URL、Cookie session 前置、cursor 恢复、eventId 去重、
scope、指数重连、认证失败停止重连、dispose 后不重连。
```

后端 `P003AuthBoundaryArchitectureTest` 同时确认 WS/HTTP 源码不存在 query token。
