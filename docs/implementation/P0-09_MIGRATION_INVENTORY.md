# P0-09 前端 API / Realtime 迁移清单

本清单先记录 P0-09 的样板范围；P0-03 随后按 B/C 原子批次完成其余 HTTP/Realtime
入口迁移。历史表保留作为迁移轨迹，当前状态以“P0-03 完成后复核”一节为准。

## 本工单已迁移样板

| 类型 | 入口 | 统一层 | 结果 |
|---|---|---|---|
| HTTP 查询/确认 | `neuron-workflow-ui/src/store/wikiStore.ts` 的 `fetchWiki`、`confirmEntry` | `src/lib/api.ts` 的 `apiClient` | 使用统一 base URL、Cookie/Bearer、超时、JSON 错误和 traceId；不再拼接 URL token |
| Realtime 事件流 | `neuron-workflow-ui/src/store/alertsStore.ts` 的系统告警流 | `src/lib/realtime.ts` 的 `RealtimeClient` | 使用 cursor、eventId 去重、ID scope 分发、指数退避、心跳和显式 dispose；不再把 token 放入 WS URL |

## 统一契约

- `ApiError` 只暴露结构化 `status`、`code`、`message`、`traceId` 和受控 `details`；401/403 统一为“会话失效”。
- `AuthSession` 只接受内存中的 `cookie` 或 `bearer` 会话；默认通过 `credentials: include` 使用安全 Cookie，不写入 localStorage，不从 URL 读取凭据。
- `EventEnvelope` 包含 `schemaVersion`、`eventId`、`type`、`sequence`、`timestamp`、`traceId`、`payload`，并支持 `organizationId`、`executorId`、`runId` 等关联 ID。
- `RealtimeClient.subscribe(scope, handler)` 按 `type`、`organizationId`、`executorId`、`runId` 做精确过滤；页面不解析自然语言日志来判断服务器事实。
- WS 的 Bearer 会话通过连接后的首帧 `AUTH` 发送；Cookie 会话不发送凭据首帧。`cursor` 可以出现在 URL，凭据不得出现。

## P0-09 样板时尚未迁移的直接入口（历史记录）

| 文件 | 入口/通道 | 后续迁移项 | 当前边界 |
|---|---|---|---|
| `src/App.tsx` | dashboard alerts WS；workflow control WS；VFS read/resume/refresh | P0-03-C/D、后续 API/Realtime 样板 | 保留用户现有改动；本工单未触碰导航和视觉 |
| `src/components/CapabilityWorkspace.tsx` | skills、diffs、browser、channels 的 fetch/mutate | P0-09-B | 含多条受治理写操作，未批量迁移 |
| `src/components/ChatSurface.tsx` | artifacts GET | P0-09-B | 页面现有用户交互保持不变 |
| `src/components/KernelStatusBar.tsx` | kernel status 3 秒轮询 | P0-09-B | 可作为后续低风险查询，但本工单只迁移 Wiki |
| `src/components/RunConsole.tsx` | runs、timeline、continuation、control、continue | P0-09-B/C | 含控制写操作，暂不迁移 |
| `src/components/VfsWorkspaceBridge.tsx` | VFS upload/list/read/write/download | P0-09-B/C | 文件读写边界，暂不迁移 |
| `src/lib/chatStream.ts` | `/api/chat` fetch + SSE body parser | P0-09-C | 保留现有流式行为，另行迁移 |
| `src/store/memoryStore.ts` | memory GET/PATCH/DELETE | P0-09-B/C | 查询与写入混合，暂不迁移 |
| `src/store/missionStore.ts` | missions CRUD | P0-09-B/C | 仍有 URL token 和 Bearer 旧路径，等待 P0-03 |
| `src/store/permissionStore.ts` | permission WS、mode、approval resolve | P0-03-C/D、P0-09-C | 高风险审批通道，不在样板工单改行为 |
| `src/store/systemStore.ts` | system stream WS | P0-09-C | 事件兼容逻辑复杂，保留现有行为 |
| `src/store/telemetryStore.ts` | dashboard alerts WS | P0-09-C | 与 App 共享旧告警通道，避免本工单重复迁移 |
| `src/store/workflowStore.ts` | registry/catalogs、workflow compile/deploy | P0-09-B/C | 含 axios、控制 WS 和写操作，暂不迁移 |

## P0-03 完成后复核

- `App.tsx` 的 VFS HTTP、告警 WS 和 workflow control WS 已接入 `apiClient`/
  `RealtimeClient`；无固定密钥或 URL token。
- Capability、Chat、Kernel、Memory、Run、VFS 组件，chat SSE，以及 memory、mission、
  permission、telemetry、workflow store 的 HTTP/WS 调用已迁移到统一层。
- `systemStore` 保留旧事件解析器，但使用无 query 的 Cookie WebSocket；其认证由后端
  在订阅前执行，过期/断线重连有边界，不是新的 token 旁路。
- 当前 `rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=" src` 无命中；当前 `fetch`/原生
  WebSocket 仅存在于 `src/lib/api.ts`、`src/lib/realtime.ts` 和保留旧事件解析的
  `systemStore.ts`。

## 2026-08-22 验收复核

- `npm run check`、`npm run lint`、`npm run test:run`、`npm run build` 均退出 0；Vitest 为 4 个测试文件、7 个测试通过。
- mock 覆盖 401/403 结构化会话错误与 traceId、超时、Cookie bootstrap、URL token 拒绝、Bearer 首帧鉴权、cursor 恢复、eventId 去重、ID scope、指数退避、认证失败停止重连和 `dispose` 后不重连。
- `rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=" src` 无命中；Wiki/alerts 样板扫描无 `fetch`、`axios`、原生 `WebSocket` 或凭据拼接。
- 全量前端仍保留 `systemStore.ts` 的旧事件兼容 WebSocket；它不携带 query token，属于后续迁移项，不计入本样板已迁移路径。
- P0-03 代码/离线验收已完成，但其 ENV-01 直接 Java PATH 门仍未通过；因此本工单的严格依赖状态为 `BLOCKED_BY_ENV_GATE`，不影响上述前端离线证据的真实性。

## 扫描边界

本清单由 `rg` 扫描 `neuron-workflow-ui/src` 得到；未扫描 `node_modules`、`dist`、后端 `target` 或 vendor。P0-09 只将 Wiki 和 alerts 两条路径接入统一层，不能作为固定密钥、URL token 或所有直接 `fetch`/`WebSocket` 路径已清除的证明。
