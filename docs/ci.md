# P0-10 最小 CI 与浏览器测试准备

## 门禁范围

CI 不启动真实后端，不调用 LLM、SSH、Slurm、容器或公网服务。前端 job 只运行
lockfile 安装、TypeScript 检查、ESLint、Vitest 和生产构建；后端 job 只用 Java 21
编译并运行 `ActionGateTest`、`ToolPermissionChannelTest`、`MissionManagerTest`。

工作流位于 [`.github/workflows/ci.yml`](E:/ouisani/.github/workflows/ci.yml)。它不上传
artifact，也不生成或提交 `dist`、`node_modules`、`target`、数据库或运行日志。

## 固定工具链

- 前端 `.nvmrc` 固定 CI 使用 Node `24.19.0`；`package.json`/lockfile 的 engines 同时
  允许 Node `20.19+`、`22.13+` 或 `24+`，npm 要求 `>=10`。
- 根目录 `.java-version` 固定 Java `21`；CI 使用 `actions/setup-java` 的 Temurin 21，
  并同时校验直接 `java` 和 Maven 实际 JVM。
- `npm run ci:toolchain` 拒绝不受支持的 Node 或 npm；不使用 `--force`、
  `--ignore-engines` 或依赖降级。CI 的 `npm ci --ignore-scripts` 只禁止安装脚本，
  不绕过 engine 校验。

本机复现：

```text
cd E:\ouisani\neuron-workflow-ui
npm ci --ignore-scripts --no-audit --no-fund
npm run ci:toolchain
npm run ci:frontend

cd E:\ouisani\neuron-java
mvn -version
mvn -Dtest=ActionGateTest,ToolPermissionChannelTest,MissionManagerTest test
```

若本机直接 `java` 不是 Java 21，`node scripts/check-toolchain.mjs --java` 会明确失败；
这不能用 Maven 的另一套 JVM 输出冒充直接 Jar 门禁通过。

## Fake backend / 浏览器准备

`neuron-workflow-ui/scripts/fake-backend.mjs` 是无第三方依赖的本地假后端，提供：

- `POST /api/auth/session` 短期 HttpOnly Cookie 会话；
- Wiki 查询、permission mode 和 `/health` HTTP 响应；
- 告警/审批 WebSocket 握手、首帧事件、PING/PONG 和 cursor/event envelope；
- 固定 loopback 端口，拒绝 WebSocket URL 中的 `token` 参数。

检查或启动：

```text
cd E:\ouisani\neuron-workflow-ui
node scripts/fake-backend.mjs --check
node scripts/fake-backend.mjs
```

复制 [`browser-test.env.example`](E:/ouisani/docs/browser-test.env.example) 的值到本地
未提交的 `neuron-workflow-ui/.env.local`，前端使用 `127.0.0.1:18080` 假后端、默认
Vite `localhost:5173`。完整 Playwright 浏览器 E2E 留到 Local Alpha；本工单只准备
可控端口和 Fake backend，不把浏览器测试伪装成 CI 已运行。

## 本地 YAML 检查

在已安装 PyYAML 的环境中运行：

```text
cd E:\ouisani
python -c "from pathlib import Path; import yaml; yaml.safe_load(Path('.github/workflows/ci.yml').read_text(encoding='utf-8')); print('CI YAML OK')"
```

CI 文件只包含 actions/setup-node、actions/setup-java、checkout 和本地命令，没有
Secret 正文、固定 API key 或生产 endpoint。
