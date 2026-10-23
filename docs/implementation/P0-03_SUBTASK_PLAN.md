# P0-03 子工单拆分与 Preflight

| 字段 | 值 |
|---|---|
| 父工单 | P0-03：移除固定前端密钥与 URL Token（Epic） |
| 日期 | 2026-08-22 |
| 状态 | 代码与离线验收完成；直接 Jar/全栈启动仍受 ENV-01 的 Java PATH 阻塞 |
| 拆分依据 | `NEURON_AICODING_EXECUTION_PROMPTS.md` 第 5.3 节 |
| 当前工作树 | 相关前后端文件存在用户未提交修改，实施前必须按白名单逐块合并 |

## 入口门禁

- `P0-CFG-01`：已有 PASS。
- `ENV-01`：整体仍 FAIL。Maven 实际 JVM 为 Java 21.0.9，直接 `java` 仍为 17.0.10；Node 已切换为 v24.19.0，满足 lockfile 要求。
- 未使用 `--force`、`--ignore-engines` 或依赖降级；前端 npm 验收已在 Node 24 下运行。
- Preflight 末次检查无 Vite/Rollup/Node 进程；未停止任何用户进程。

## 代码事实

- 已删除前端源码固定密钥和 URL token；所有 HTTP 调用经过 `src/lib/api.ts`，WS 使用 Cookie/受控 RealtimeClient 或无 query 的 Cookie 连接。
- 后端 WS 在订阅前统一调用 `AuthManager.verifyWebSocket`；HTTP 由全局认证和 route facade 统一调用 `verifyContext`。
- 后端 CORS 已收敛到 localhost/127.0.0.1 UI allowlist；没有 `*` 或 `anyHost()`。
- `LocalSessionManager` 只保存摘要，`AuthSessionRoutes` 发放短期 HttpOnly/SameSite Cookie；team 缺正式身份/Secret 仍由启动校验拒绝。
- 保留了既有用户 diff；App/store 只改网络边界，没有重写导航或视觉。

## 子工单 A：P0-03-A 后端短期会话

状态：`PASS（代码与离线验收）`。直接 Jar 仍受 ENV-01 Java PATH 阻塞。

依赖：`P0-CFG-01 PASS`、`ENV-01 PASS`。

生产文件白名单（最多 8 个）：

- `neuron-java/src/main/java/com/ouisani/aios/core/network/AuthManager.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/AppGateway.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/LocalSessionManager.java`（新增）
- `neuron-java/src/main/java/com/ouisani/aios/core/network/AuthSessionRoutes.java`（新增）

测试白名单：

- `neuron-java/src/test/java/com/ouisani/aios/core/network/AuthManagerTest.java`（新增）
- `neuron-java/src/test/java/com/ouisani/aios/core/network/LocalSessionManagerTest.java`（新增）
- `neuron-java/src/test/java/com/ouisani/aios/core/network/AuthSessionRoutesTest.java`（新增，若 Javalin 测试边界需要）

只读参考：`NeuronConfig.java`、`RuntimeProfile.java`、`StartupValidator.java`、`AiosPaths.java`、`SyscallServer.java` 及上述文件当前 diff。

实现边界：local 仅 loopback、短 TTL、HttpOnly/SameSite 会话；team/prod 缺正式身份或 Secret 必须启动前失败；会话过期/撤销和 401/403 使用统一结构化错误；不得将会话写入 localStorage 或日志。

验收命令（环境门通过后才运行）：

```powershell
Set-Location E:\ouisani\neuron-java
mvn -DskipTests compile
mvn "-Dtest=AuthManagerTest,LocalSessionManagerTest,AuthSessionRoutesTest" test
git diff --check
```

## 子工单 B：P0-03-B 统一 HTTP Client

状态：`PASS`。已按 B-1/B-2 原子批次迁移并完成前端验收。

依赖：`P0-03-A PASS`、`ENV-01 PASS`。

B-1 首批白名单（最多 8 个生产文件）：

- `neuron-workflow-ui/src/lib/apiClient.ts`（新增）
- `neuron-workflow-ui/src/lib/chatStream.ts`
- `neuron-workflow-ui/src/App.tsx`
- `neuron-workflow-ui/src/store/missionStore.ts`
- `neuron-workflow-ui/src/store/memoryStore.ts`
- `neuron-workflow-ui/src/store/wikiStore.ts`
- `neuron-workflow-ui/src/store/workflowStore.ts`
- `neuron-workflow-ui/src/store/permissionStore.ts`

B-2 后续白名单（最多 8 个生产文件）：

- `neuron-workflow-ui/src/components/CapabilityWorkspace.tsx`
- `neuron-workflow-ui/src/components/ChatSurface.tsx`
- `neuron-workflow-ui/src/components/KernelStatusBar.tsx`
- `neuron-workflow-ui/src/components/MemoryViewer.tsx`
- `neuron-workflow-ui/src/components/RunConsole.tsx`
- `neuron-workflow-ui/src/components/VfsWorkspaceBridge.tsx`

只读参考：`config.ts`、其余只建立 WebSocket 的 store、当前 App/store diff。

实现边界：所有 HTTP 经过单一 client；优先同源安全 Cookie，或显式 Bearer；统一 401/403 `{code,message,retryable,traceId}`；前端会话失效只显示一次失效状态并停止无限静默重试；禁止 query token、固定字符串和长期 localStorage secret。

验收命令（每个批次独立运行）：

```powershell
Set-Location E:\ouisani\neuron-workflow-ui
npm run check
npm run lint
npm run build
```

## 子工单 C：P0-03-C WS 一次性鉴权与重连

状态：`PASS`。已按后端/前端边界迁移并完成受控重连、认证失败和 dispose 验收。

依赖：`P0-03-A PASS`、`P0-03-B PASS`、`ENV-01 PASS`。

C-1 后端白名单：

- `neuron-java/src/main/java/com/ouisani/aios/core/network/AppGateway.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/SystemAlertRoutes.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/SystemStreamRoutes.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/PermissionApprovalRoutes.java`
- `neuron-java/src/test/java/com/ouisani/aios/core/network/WebSocketAuthRoutesTest.java`（新增）

C-2 前端白名单：

- `neuron-workflow-ui/src/App.tsx`
- `neuron-workflow-ui/src/store/alertsStore.ts`
- `neuron-workflow-ui/src/store/permissionStore.ts`
- `neuron-workflow-ui/src/store/systemStore.ts`
- `neuron-workflow-ui/src/store/telemetryStore.ts`

实现边界：浏览器 WS 不再使用 URL query token；使用同源安全 Cookie 或连接后首帧一次性鉴权，并在 EventBus 订阅前验证。401/403/会话过期必须停止重连并呈现“会话失效”；网络短暂断开才允许有界重试；保留心跳、去重和现有事件 payload。

验收重点：刷新后重新获取会话、合法/非法首帧、过期会话、连接关闭、一次性鉴权重放、EventBus 未授权订阅数为 0、重连次数有界。

## 子工单 D：P0-03-D 删除固定/Query Token 兼容

状态：`PASS`。已按 D-1/D-2/D-3 原子批次删除全部网络源码 query-token 读取并完成负面扫描。

依赖：`P0-03-B PASS`、`P0-03-C PASS`、`ENV-01 PASS`。

D-1 后端白名单：`AppGateway.java`、`AuthManager.java`、`VfsBridgeRoutes.java`、`SystemAlertRoutes.java`、`SystemStreamRoutes.java`、`PermissionApprovalRoutes.java`、`SyscallServer.java`。

D-2 后端白名单：`BrowserWorkspaceRoutes.java`、`ChannelRoutes.java`、`DiffRoutes.java`、`IcanRehearsalRoutes.java`、`MigrationRoutes.java`、`MissionRoutes.java`、`PermissionModeRoutes.java`、`RemoteDeviceRoutes.java`。

D-3 后端白名单：`RunRoutes.java`、`SkillRoutes.java`、`WikiRoutes.java`，以及与每批直接对应的认证测试；前端固定字符串清除由 B-1/B-2 的迁移完成后以负面扫描验收，不重复改写调用方。

只读参考、不在本 Epic 子工单默认白名单：`evaluation/` 评估脚本、`evaluation/release/` 可复现快照、`neuron-java/docker-compose.yml`、工单提示词文档。它们仍有默认 token/Secret 文本，需要另行决定是否作为发布/评估基线迁移，不能借本工单静默覆盖。

实现边界：query token 默认完全拒绝；如确有 dev 兼容，必须由 local/dev profile 显式开关、输出弃用 reason code、设置删除日期/测试，且默认路径和 team/prod 均关闭；CORS 改为同源或明确 allowlist，禁止 `*`。

最终负面验收：

```powershell
rg -n "AIOS-SUPER-SECRET-KEY|[?&]token=" E:\ouisani\neuron-workflow-ui\src
rg -n 'queryParam\("token"\)|extractFromQuery' E:\ouisani\neuron-java\src\main\java
```

## Preflight 结论

本轮按 A、B-1/B-2、C、D-1/D-2/D-3 原子卡顺序完成实现和验收。代码路径、前端 check/lint/test/build、后端 Java 21 compile、认证单测和架构负面扫描均通过；未启动真实 LLM、SSH、Slurm、容器、公网或发行流程。ENV-01 的直接 `java` 仍解析到 Java 17，因此 P0-03 的代码完成不等于直接 Jar/全栈发行门 PASS。
