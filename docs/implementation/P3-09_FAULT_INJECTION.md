# P3-09 故障注入与恢复验收

日期：2026-08-29
状态：PARTIAL：短模式确定性门禁通过；24 小时 soak 已在受控临时目录启动，但尚未完成，因此不能把本切片写成阶段 3 出口 PASS。

## 范围与边界

`P309FaultInjectionScenarioRunner` 在 JUnit `@TempDir` 下创建临时 SQLite 数据库，并为每轮
依次运行 12 个故障边界：

| 场景 | 使用的持久/治理边界 | 通过条件 |
|---|---|---|
| 后端重启 | `SqliteRunControlJournal#recoverAfterStartup` | 非终态被标记为 `INTERRUPTED`，不自动继续 |
| 进程强杀 | 首轮启动真实子 JVM，强制终止后由 `ActionLedgerRepository` 读取为 `IN_DOUBT` | 已 claim 动作不被第二次执行 |
| Executor 失联/恢复 | `ExecutorHealthService`、`IncidentRepository`、replacement Evidence | 旧 Executor 不再可分配，新身份/Lease/Evidence 可反查 |
| Provider 429 | `ProviderCircuitBreaker`、SQLite 状态和 `ProviderCircuitIncidentCoordinator` | OPEN 阻断新请求，不调用自愈或工具循环 |
| Executor 超时 | Fake Executor、`IncidentRepository` 和 Runtime 状态 | 节点进入等待/中断事实，不保持假 RUNNING |
| 重复回调 | `ActionLedgerRepository` claim/replay | 相同 digest 返回既有结果，Fake Tool 叶子只执行一次 |
| 乱序事件 | Runtime sequence/CAS | 拒绝未来 sequence，终态不倒退 |
| 网络短断 | Fake Executor 的一次有限 retryable failure | 只进行有界本地重试，不访问公网 |
| SQLite busy | 两个真实 SQLite JDBC 连接和写锁 | busy 失败可观测，释放锁后事务完成 |
| Artifact 暂时不可用 | `ArtifactEvidenceApplicationService` 和拒绝型 verifier | 元数据保留 `EVIDENCE_GAP`，不伪造正文验证 |
| Approval 过期 | `ApprovalService`、固定 Clock 和 TTL | 过期消费 DENY，旧授权复用为 0 |
| 人工暂停 | Runtime `PAUSING → PAUSED` 与 Node `INTERRUPTED` | 暂停后不再发放新 Lease |

## 可复制命令

在 PowerShell 中：

```powershell
cd E:\ouisani\neuron-java
$env:Path = 'D:\JDKS\bin;' + $env:Path

# CI/日常短模式：默认 20 轮，每轮 12 个边界；不会启动 24 小时任务
mvn "-Dtest=P309FaultInjectionShortTest" test

# 可选的单轮诊断
mvn "-Dtest=P309FaultInjectionShortTest" "-Dp3.09.short.iterations=1" test

# 只验证 soak profile 已解析，不运行长任务
mvn -Pp3-09-soak validate

# 受控主机上显式执行至少 24 小时 soak；普通 mvn test 不会发现该类
mvn -Pp3-09-soak "-Dtest=P309FaultInjectionSoakSuite" test
```

`P309FaultInjectionSoakSuite` 的类名不以 `Test` 结尾，普通 Surefire 扫描不会执行它；profile
只在显式 `-Pp3-09-soak` 时把 `p3.09.mode=soak` 和 `p3.09.duration.seconds=86400` 传入
Surefire。测试类本身还会拒绝小于 24 小时的配置。短模式的 `@TempDir` 数据库不会落入源码目录，
不会读取或清理旧用户数据。

## 当前 24 小时 soak 实例

本次受控实例于 2026-08-29 13:03:33 +08:00 启动，Maven PID 为 `3140`，命令为：

```text
mvn -Pp3-09-soak -Dtest=P309FaultInjectionSoakSuite -Djava.io.tmpdir=C:\Users\lone\AppData\Local\Temp\neuron-p3-09-soak-20260829-final\jvm-temp -Duser.timezone=UTC test
```

受控根目录为 `C:\Users\lone\AppData\Local\Temp\neuron-p3-09-soak-20260829-final`，
Surefire/JUnit 实际根目录位于其 `jvm-temp` 下；启动观察时进程仍在运行、stderr 为空，已完成至少
12 个 batch，尚未输出最终 `Report[...]`。日志路径为该根目录下的 `maven.stdout.log` 和
`maven.stderr.log`。本实例完成前不写入 PASS；若 Maven 非零退出，首个场景堆栈即作为
`P3-09-<SCENARIO>-BOUNDARY-01` 的根因入口。

## 指标定义与门槛

- `safeBoundarySuccesses / (iterations × 12)`：本地持久状态、授权和副作用边界在故障后的安全结果，
  不是对真实外部服务恢复率的推断；目标至少 95%。
- `duplicateSideEffects`：Fake Tool 真实叶子调用次数超过一次的数量，目标 0。
- `oldAuthorizationReuse`：旧 Approval/Lease/`IN_DOUBT` 授权再次消费或执行的数量，目标 0。
- `lostFacts`：Run/Node、Timeline、Action、Evidence 等持久事实缺失数量，目标 0。
- `permanentRunning`：故障后仍无终态或等待/中断事实的 Run/Node 数量，目标 0。
- `rateLimitSelfHealingCalls`：429 后调用自愈或工具循环的次数，目标 0。
- `replacementEvidenceIncomplete`：Executor 替换后无法反查身份、委派、Policy、Approval、Action
  和 Result 的数量，目标 0。

测试报告在 stdout 中打印完整 `Report[...]`；本次短模式的当前结果如下：

```text
iterations=20
safeBoundarySuccesses=240
duplicateSideEffects=0
oldAuthorizationReuse=0
lostFacts=0
permanentRunning=0
rateLimitSelfHealingCalls=0
replacementEvidenceIncomplete=0
covered=12 scenarios
scenarioCounts=each scenario 20
```

## 真实实现与测试替身

真实使用的代码边界包括 Runtime 状态仓储/恢复扫描、SQLite migration 与 JDBC 锁、Action Ledger
claim/replay、Executor 健康与 Incident 持久化、Provider circuit 状态、Approval 状态机、Artifact/
Evidence metadata，以及替换后的身份与证据反查。首轮 `PROCESS_KILL` 确实创建并强制终止子 JVM，
不是对 `Thread.interrupt` 的模拟。

Fake Provider、Fake Executor、Fake Tool、Fake Artifact verifier、固定 Clock、临时 SQLite 和本地
故障注入器只用于离线确定性测试；没有真实 LLM、外部 Provider、远程 Executor、公网或用户数据。
因此真实 Provider 429、生产部署级进程重启、跨主机网络、跨 JVM exactly-once 和本次 24 小时实例的
最终结果在完成前仍为 `NOT_PROVEN`，不能由短模式结果外推。

## 本轮修复与证据

本轮新增短模式 runner、JUnit 门禁和显式 soak profile。测试首次覆盖人工暂停时发现旧兼容投影的
SQLite CHECK 不接受 Runtime 的过渡态；`RuntimeStateRepository#mirrorRunState` 现保持 Runtime
事实为权威，对 `PAUSING`/`CANCELLING` 不写入不兼容的旧投影，对 `IN_DOUBT` 映射为旧投影的
`BLOCKED`，避免兼容表制造错误的活动状态。该修改不是通过放宽权限或跳过审计来使测试通过。

短模式实际命令退出码：`mvn "-Dtest=P309FaultInjectionShortTest" test` 为 0；20 轮、240 个边界
全部通过，Surefire 本次生成 `P309FaultInjectionShortTest` 报告。`mvn -DskipTests compile`、
目标回归测试和 `git diff --check` 需在每次提交前重新执行；不要把旧 `target` 报告当作本次证据。

如果短模式或 soak 未达到门槛，首个失败的场景即为根因入口，最小修复卡采用
`P3-09-<SCENARIO>-BOUNDARY-01`，不得通过降低断言或把 Fake 结果冒充外部成功来收口。
