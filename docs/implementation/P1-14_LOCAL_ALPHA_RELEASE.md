# P1-14 Local Alpha 启动、自检与干净发行证据

日期：2026-08-24（Asia/Shanghai）

## 结论

| 原子范围 | 状态 | 说明 |
|---|---|---|
| Windows local 启动、自检、停止 | PASS | Java 21、Node 24.19.0、npm 11.6.2、SQLite schema 16、前端资源和两个 Adapter 握手均通过。 |
| 显式 Builtin + 本地 HTTP execution composition | PASS（LOCAL_ALPHA） | 真实 Java Jar 使用注入式 composition；Builtin 为 GOVERNED，HTTP reference 为 MANAGED。 |
| 浏览器 ALLOW_ONCE 与结果回写 | PASS（本地 reference fixture） | 真实浏览器、Java API、ApprovalService、Adapter、SQLite 和 Evidence 页面闭环；Artifact 正文仍由 ResourceSpace 提供。 |
| 干净 PowerShell 发行包 | PASS | 21 个文件，SHA-256 清单全部匹配，发行物禁入扫描为 0。 |
| Linux/macOS 启动 | NOT_PROVEN | 当前 Windows/WSL 没有可用 /bin/bash；未伪造通过。 |
| Docker build/run | NOT_PROVEN | Docker daemon 已启动，但真实 build 在 Docker Hub 拉取基础镜像时被外部网络失败阻断；未伪造容器运行通过。 |

因此 P1-14 的 Windows/Local Alpha 切片完成，整个跨平台 P1-14 暂记为 PARTIAL；P1-13 仍为 PARTIAL。真实 Provider、Checkpoint/Resume 和自动替换继续 NOT_PROVEN。

## 本次实现

- ControlPlaneGatewayComposition 现在显式持有 BuiltinQueryAgentAdapter 和可选 HttpAgentAdapter，按稳定 executorId 注入和查找，不通过全局 Registry 执行阶段回退。
- AdapterExecutionService 是 Local Alpha 的唯一执行编排边界：校验 Run/Node/AgentInstance/Lease/Route，启动 Adapter，读取结构化事件，创建 Approval，消费一次性决定，并把 Adapter result 写回 Run、ArtifactMetadata 和 EvidenceRecord。
- ALLOW_ONCE 消费后只允许当前 action digest 使用一次；拒绝路径不调用 HTTP result endpoint。结果 Artifact 的 digest/身份/作用域不匹配时拒绝写回，不伪造正文。
- scripts/local-http-adapter-stub.mjs 仅监听 loopback，是无公网依赖的 HTTP reference fixture；它不是生产 Provider。/runs 同时支持请求头和结构化 body 的 run/lease/idempotency 字段，覆盖真实 Adapter 的启动协议。
- scripts/start-local.ps1、scripts/start-local.sh 提供启动、自检、结构化诊断和精确 PID 停止；Secret 在子进程环境中生成/传递，不打印正文。默认数据根在临时/用户数据目录，不清理数据库或 node_modules。
- scripts/package-local-release.ps1/.sh、examples/、migrations/、notices/ 和 .dockerignore 建立干净发行边界；Compose 使用固定非 latest 镜像标签，不挂 Docker Socket，不内置固定 Secret。
- 前端 test:run 固定为单 worker、关闭文件级并行，以避免 Windows Vitest worker 调度偶发超时；没有排除任何测试文件。

## Windows 启动证据

工作目录：E:\ouisani\neuron-java。使用显式、进程级 PATH 顺序让 Maven 和直接 Java 都使用 D:\JDKS\bin，没有修改用户或系统环境变量：

~~~powershell
$savedPath=$env:Path
$env:Path='D:\JDKS\bin;'+$savedPath
try {
  & .\scripts\start-local.ps1 -Port 8080 -HttpStubPort 18181 -DataRoot 'C:\Users\lone\AppData\Local\Temp\p1-13-browser-persisted-20260823-222009\data'
} finally {
  $env:Path=$savedPath
}
~~~

最终启动输出的关键字段：

~~~text
status=PASS
code=LOCAL_ALPHA_STARTED
port=8080
dataRoot=C:\Users\lone\AppData\Local\Temp\p1-13-browser-persisted-20260823-222009\data
databaseSchemaVersion=10
javaMajorVersion=21
node=v24.19.0
npm=11.6.2
frontend.status=PASS
executor-local-builtin: builtin-query / protocol 1.0 / AVAILABLE / GOVERNED
executor-local-http: http-agent / protocol 1.0 / AVAILABLE / MANAGED
~~~

停止使用启动器生成的精确 PID 文件，未递归杀进程：

~~~powershell
& .\scripts\start-local.ps1 -Stop -DataRoot 'C:\Users\lone\AppData\Local\Temp\p1-13-browser-persisted-20260823-222009\data'
# status=PASS, code=LOCAL_PROCESSES_STOPPED, stoppedPids=7480,15356
~~~

脚本的失败诊断会返回 status=BLOCKED、稳定 code、原因和 remediation；端口占用、Java/Node engine、Jar、数据库根和前端资源检查均在启动前执行。

## 浏览器 ALLOW_ONCE 与真实结果回写

浏览器使用现有 Vite http://localhost:5173，没有前端 API mock。真实 local 数据根中已通过 /api/v1 创建两个显式 Executor、Organization、Profile、Assignment、ResourceSpace、Policy、固定非代码 Plan 和 Run。

成功 Run：run-b46e23f4-0e48-419a-a961-138f2139a628

审批决定：decision-run-b46e23f4-0e48-419a-a961-138f2139a628-node-local-http-action-run-b46e23f4-0e48-419a-a961-138f2139a628-write

浏览器操作顺序和可见事实：

1. Run 页面显示 HTTP Adapter 的结构化 Action，进入 /approvals。
2. 点击“允许一次”；审批卡片显示 CONSUMED · ALLOW_ONCE，而不是永久授权。
3. Adapter result 被服务端消费并写入 SQLite；Evidence 页面显示 status=SUCCEEDED、ADAPTER_RESULT、Artifact location resource://run-b46e23f4-0e48-419a-a961-138f2139a628/result.json、producer Agent instance-local-http-browser-3 和 producer Executor executor-local-http。
4. Artifact digest 为 sha256: 加 64 位摘要；前端只展示元数据，正文没有进入 SQLite/Run DTO。
5. Evidence 状态诚实显示 EVIDENCE_GAP · VERIFIER_NOT_CONFIGURED，这表示结果元数据已回写但当前 composition 没有正文 verifier，不把 reference stub 的结果冒充已验证证据。
6. 最终重启后刷新 Evidence 页面仍可读到上述 Artifact/Evidence；Run 页面将非终态状态归一为 INTERRUPTED，旧 Lease/Approval 不自动复用。审批页显示已消费且过期/STALE，这是 TTL 和重启边界的真实结果。

本地 HTTP stub 和 Fake/loopback 工具只用于 Local Alpha 离线 fixture；Builtin 的 GOVERNED 声明仅覆盖固定的受管读取路径，HTTP Adapter 保持 MANAGED，因为外部执行动作并未全部回到 Neuron Gateway。

## 构建与测试证据

~~~powershell
cd E:\ouisani\neuron-java
mvn "-Dtest=HttpAgentAdapterTest,LocalAlphaHeterogeneousE2ETest,ApprovalEvidenceRouteTest,ControlPlaneNodeRouteTest" test
# Tests run: 9, Failures: 0, Errors: 0; BUILD SUCCESS
# Finished at: 2026-08-24T08:04:01+08:00

mvn -DskipTests package
# BUILD SUCCESS
# Finished at: 2026-08-24T08:04:54+08:00

cd E:\ouisani\neuron-workflow-ui
npm run ci:frontend
# check EXIT 0
# lint EXIT 0
# Vitest: 15 files / 37 tests passed
# build EXIT 0; 1858 modules transformed
~~~

首次直接运行默认 Vitest 调度时曾出现一次 Windows worker timeout（14/15 个文件、34/37 个测试已通过，非断言失败）。将同一测试全集固定为单 worker 后复跑为 15/15、37/37；没有使用 --force、--ignore-engines、依赖降级或测试排除。

git diff --check：无输出，退出码 0。

## 干净发行物

~~~powershell
cd E:\ouisani\neuron-java
& .\scripts\package-local-release.ps1 -OutputDirectory 'C:\Users\lone\AppData\Local\Temp\neuron-p1-14-release-final2-20260824'
# status=PASS, code=LOCAL_ALPHA_RELEASE_CREATED, files=21
~~~

发行目录包含：

- server/aios.jar
- web/
- config/config.template.properties
- migrations/
- examples/
- README.md、notices/NOTICE.txt
- SHA256SUMS.txt

清单：C:\Users\lone\AppData\Local\Temp\neuron-p1-14-release-final2-20260824\SHA256SUMS.txt

清单逐项 Get-FileHash -Algorithm SHA256 校验：status=PASS、entries=21、mismatches=0。发行物禁入扫描：forbiddenMatches=0，未发现 .env、Token、.aios、workspaces、Continuation、数据库、日志、论文或研究数据。

## Linux/macOS 与 Docker 边界

Linux/macOS 启动脚本已提供，但当前主机的 WSL 不能执行 /bin/bash，实际探测返回：

~~~text
WSL ... CreateProcessCommon: execvpe(/bin/bash) failed: No such file or directory
~~~

所以 Linux/macOS 启动证据为 NOT_PROVEN。Docker Compose 静态校验：

可用的本地 Debian Linux 容器仅用于 shell 语法校验，未将其冒充应用运行时：

```powershell
docker run --rm --mount type=bind,source=E:/ouisani/neuron-java/scripts,target=/scripts,readonly openclaw:local bash -n /scripts/start-local.sh
# LINUX_CONTAINER_BASH_SYNTAX_EXIT=0
```

该镜像不含 Java，因此 Linux 应用启动、migration 和双 Adapter handshake 仍为 NOT_PROVEN。

~~~powershell
docker compose -f docker-compose.yml config --quiet
# EXIT 0

docker version --format '{{.Server.Version}}'
# 28.4.0（daemon 已启动）
~~~

cluster Compose 在缺少 AIOS_FORMAL_IDENTITY/AIOS_GATEWAY_SECRET 时按设计 fail-fast；没有以空值或固定密钥冒充可启动。Dockerfile 已修复为使用 JAR 入口、安装 healthcheck 所需的 curl、固定 Java 21 runtime、非 root 数据目录；Compose 使用外部 `AIOS_FORMAL_IDENTITY`/`AIOS_GATEWAY_SECRET`，不含固定 Secret、不挂 Docker Socket、不使用 `latest`。实际 build 仍因 Docker Hub token 网络错误未完成，故容器启动和容器内双 Adapter handshake 保持 NOT_PROVEN。

## 未解决项

- 真实第三方 Provider、真实远程 Agent 的生产握手和动作拦截：NOT_PROVEN，不影响本地 reference fixture。
- HTTP Adapter 的治理等级仍为 MANAGED；只有所有 ActionRequest 都经 Neuron Gateway 才能升级 GOVERNED。
- 正文 verifier 未配置，当前 Evidence 回写为 EVIDENCE_GAP；这是安全的缺口状态，不自动补正文或摘要。
- Checkpoint/Resume、进程重启后继续执行、自动替换：NOT_PROVEN，并按阶段边界未实现。
- Linux/macOS 和 Docker 需要可用运行环境后再补证据；当前不阻塞已完成的 Windows Local Alpha composition 和浏览器回写切片。

## P1-14-DOCKER-01 修复复验（2026-08-24 14:30 +08:00）

| 检查 | 命令/结果 | 状态 |
|---|---|---|
| Compose schema | `AIOS_FORMAL_IDENTITY=fixture-operator`, `AIOS_GATEWAY_SECRET=fixture-secret-not-real`; `docker compose config --quiet` exit 0 | PASS |
| 禁止项扫描 | `rg -n "latest|docker.sock|AIOS-SUPER-SECRET-KEY|\.env|token=" Dockerfile docker-compose.yml .dockerignore scripts/start-local.ps1 scripts/start-local.sh` 无匹配 | PASS |
| Docker daemon | `docker version --format '{{.Server.Version}}'` → `28.4.0` | PASS |
| 实际 build/run | `docker build --tag neuron-local-alpha:0.1.0 .` 在拉取 `eclipse-temurin:21-jre-jammy` 时 Docker Hub token 网络错误 | NOT_PROVEN |

Windows 本轮干净临时目录启动证据：

```text
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path
try { .\scripts\start-local.ps1 -Port 18080 -HttpStubPort 18181 -DataRoot "$env:TEMP\neuron-stage1-startup-evidence-20260824" -NoFrontendCheck }
finally { .\scripts\start-local.ps1 -Stop -DataRoot "$env:TEMP\neuron-stage1-startup-evidence-20260824" }
# LOCAL_ALPHA_STARTED; schema=16; Java=21; Builtin=AVAILABLE/GOVERNED; HTTP=AVAILABLE/MANAGED
# LOCAL_PROCESSES_STOPPED; stoppedPids=17928,35216
```

Dockerfile/Compose 修复已进入代码，但 Docker Hub 外部网络是当前跨平台证据的硬边界；Linux/macOS 启动也仍未运行，均保持 NOT_PROVEN。
