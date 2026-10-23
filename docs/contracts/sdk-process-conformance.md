# SDK v1 独立进程传输 Conformance

本验收只覆盖本机 loopback 的确定性传输边界，不代表真实 Provider、生产身份系统或公网互操作已通过。

## 运行

Windows PowerShell（在当前进程显式选择 Java 21）：

```powershell
cd E:\ouisani
$env:Path = 'D:\JDKS\bin;' + $env:Path
.\scripts\run-sdk-process-conformance.ps1
```

Linux/macOS：

```bash
cd /path/to/ouisani
./scripts/run-sdk-process-conformance.sh
```

脚本先通过工作区 reactor 编译 `neuron-java/executor-sdk` 的 Java worker，再运行
`python -m unittest tests.process_conformance -v`。普通 Maven/Python 测试不会隐式拉起长时间或公网服务。

## 边界和断言

测试进程关系为：

```text
Python unittest
  ├─ loopback_control_plane.py  (独立进程，唯一绑定 127.0.0.1，内存状态)
  ├─ process_worker.py          (独立 Python SDK worker)
  └─ JavaSdkLoopbackWorker      (独立 Java SDK artifact 的 test worker)
```

控制平面 fixture 验证 `schemaVersion/messageType`、request/trace header 关联、Bearer header 认证、executor/run/lease 作用域、注册幂等、event cursor、重复 `eventId`、顺序和结构化结果。两个 worker 都完成 `describe → register → health → start → events → result`，并完成 `cancel` 确认与重复调用；未声明的 checkpoint 在客户端本地被拒绝，不发送伪造能力请求。

响应包含固定的非代码 Artifact/Evidence 引用和摘要，绝不包含 Secret 正文。认证失败、未知可选字段和 query URL 拒绝均有断言。服务器启动时要求子进程环境中的 `NEURON_LOOPBACK_SECRET`，该值不写入 URL、请求 payload、日志或 worker 输出；测试结束只终止本次子进程和临时目录。

## 证据解释

成功只证明独立 Java artifact 与 Python SDK 能在独立进程间使用同一 v1 wire envelope
与本地确定性 peer 互操作；Java worker 不再从主应用源码或主应用 JAR 加载。真实 Neuron
应用服务器的 REST 会话、真实外部 HTTP Executor、Provider 成本、跨主机 TLS/信任锚和
生产部署仍需独立证据，不得由本测试升级为生产 PASS。
