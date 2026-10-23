# Python Executor SDK v1

状态：`P4-02 PASS（本地/离线 SDK 范围）`。

SDK 位于 `aios-sdk-python/neuron_executor_v1`，与旧的
`aios-sdk-python/aios.py` syscall 模块分离，不覆盖旧协议，也不引入第三方运行时依赖。
它实现 Agent Adapter Protocol v1 的开发者边界：

- 不可变、版本化的 `ExecutorDescription`、Capability、Assignment、Lease、Start/Cancel/
  Checkpoint/Resume request、Event、Artifact/Evidence 引用和结构化错误；
- `ExecutorClient` 的注册、心跳、幂等 start/cancel/checkpoint/resume、cursor 事件、
  eventId 去重、sequence 回退拒绝、requestId/traceId 关联校验和 context-manager 关闭；
- `HttpTransport` 的 HTTP(S) 连接/读取/总超时边界、最多三次有限重试、401/403 结构化错误，
  以及只从 `SecretRef` resolver 取凭据并仅放入 Authorization header；URL query/fragment 被拒绝；
- `FakeTransport`、loopback-only `LocalDevServer`、离线 diagnostics 命令和无代码生成特例的
  `StructuredTextExecutor` 示例；Tool Action 只能经注入的控制平面 gateway 请求，SDK 不在本地
  假装授权或执行。

## 可复制验证

```powershell
cd E:\ouisani\aios-sdk-python
python -m unittest discover -s tests -t .
python -m examples.structured_text_executor
python -m neuron_executor_v1 --json
```

本轮结果：`21` tests，`0` failure/error/skipped；示例完成注册、心跳、结构化文本执行并返回
Artifact，第二个 Run 收到 cancel ack。测试只使用 Python 标准库、内存 Fake 和 `127.0.0.1`
loopback，不访问公网、真实控制平面、LLM 或 Provider。

Windows 当前 `python3` 命令解析到 Microsoft Store stub（`C:\Users\lone\AppData\Local\Microsoft\WindowsApps\python3.exe`，退出码 1）；实际 CPython 3.13.3 位于 `D:\Scripts\python.exe`，所以等价的 `python -m unittest` 通过。未修改全局 PATH，也未用 `--force` 或忽略 engine 的方式伪造环境通过。

## 证据边界

Java golden fixture 与 TypeScript/Python 生成 fixture 的语义一致性由
`tests/test_conformance.py` 对跑；这证明公共 v1 wire shape 一致，不等于外部 Executor 的生产
认证。真实远程控制平面、真实 Provider、跨主机部署和生产凭据配置仍需独立 Conformance/发行
工单验证；`StructuredTextExecutor` 和 `FakeTransport` 是离线测试/示例替身，不是生产 Provider。
