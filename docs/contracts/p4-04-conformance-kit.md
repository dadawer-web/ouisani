# P4-04 Conformance Kit 与治理等级认证

`com.ouisani.aios.sdk.v1.conformance` 是独立于应用数据库、Javalin、QueryEngine
和 Provider 的 v1 黑盒套件。它只驱动 `AgentRunner` 公共操作，并通过显式 probe
边界验证宿主才能证明的负面、治理和恢复行为；probe 不能把 descriptor 的自报等级变成证据。

## 等级与必测用例

每一级包含所有更低等级的用例：

| 等级 | 必测范围 |
|---|---|
| CONNECTED | v1 handshake、身份/Capability manifest、health/trace |
| OBSERVED | 事件作用域、cursor 顺序、结构化 Result/trace、跨 Run 事件隔离 |
| MANAGED | 过期 Lease、cancel ack、cancel 幂等、伪造身份、容量/禁用边界 |
| GOVERNED | Action Gate、Approval 边界、重复 Action、Capability 越权 |
| RECOVERABLE | checkpoint/resume、重启幂等、替换与 Evidence 连续性 |

结果由全部必测用例的实际通过情况计算。`ConformanceReport.displayLevel(now,
protocolVersion)` 只有在证书未过期且协议版本一致时才返回有效等级；版本变化或过期返回
`NONE`。因此 descriptor 中的 `declaredLevel` 只能用于对照，控制台应展示认证结果而不是自报字符串。

## Windows 复现

```powershell
cd E:\ouisani
$env:Path = 'D:\JDKS\bin;' + $env:Path
.\scripts\run-p4-04-conformance.ps1
```

Linux/macOS 入口：

```bash
cd /path/to/ouisani
./scripts/run-p4-04-conformance.sh
```

测试结束后机器报告和人工摘要位于 `neuron-java/target/conformance/p4-04/`；这些是
构建产物，不提交到源码。失败用例的 JSON 中含稳定 case 名、失败原因和复现命令在
`summary.md` 中。普通 Maven test 不会拉起真实 Provider、公网服务或 24 小时 soak。

## 本次实现的黑盒结果

同一套件运行了三种不同实现：

| 实现 | 认证结果 | 说明 |
|---|---|---|
| Builtin Query Agent | GOVERNED | 通过真实 `GovernedToolExecutor` 的 Gate、重复动作和越权 Tool 负面检查；Checkpoint/Resume 未证明 |
| HTTP/Python-compatible | MANAGED | 127.0.0.1 本地 HTTP stub；远程动作不回到 Neuron Action Gate，故不升级 GOVERNED |
| Java Reference SDK | MANAGED | 独立 Maven artifact 的 ReferenceExecutor；不声明 Action Gate 或恢复能力 |

另有 `violating-fixture`：跨 Run 事件泄漏和无确认 cancel ack 均被对应 case 判失败，不能获得
MANAGED 认证。该 fixture 只用于故障注入，不是产品实现。

本证据是确定性本地 conformance；真实 Python 外部进程、真实 Provider、跨主机认证和
RECOVERABLE 仍需独立运行，不能由本地 stub 升级为生产 PASS。
