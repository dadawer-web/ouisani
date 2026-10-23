# P3-19 — restart evidence continuity

状态：PASS（Resume 结果证据跨重启反查局部切片；阶段 3 仍未整体验收）  
日期：2026-08-26

## 证明范围

新增回归在同一临时 SQLite 中完成一次合法的 Resume Lease 消费和只读 Result 写入，然后
执行真实 `SqliteRunControlJournal.recoverAfterStartup()`。恢复后验证：

- Result fact 仍由同一 `resultId/resumeLeaseId/authorizationId/checkpointId/runId/nodeId`
  读取，checksum 仍有效；
- Evidence 仍能通过唯一 evidenceId 读取，并保留 Approval/PolicyDecision、Delegation、
  Action、Result 的真实引用；没有补造 Route/Artifact/Memory ID；
- Run 从非终态按既有启动边界变为 `INTERRUPTED`；已消费 Lease 不被伪造为新的可消费 Lease；
- Evidence 行只有一条，重启不产生第二次结果、不调用 Adapter、不重放副作用。

这条测试与既有 dispatch `IN_DOUBT`、重启 Lease invalidation、Approval crosscheck 和只读
API 测试互补：未确认外部结果继续保持 `EVIDENCE_GAP`，已确认的本地 Result 只保留摘要和
引用，正文/Secret 不进入 SQLite。

## 测试证据

```text
cd E:\ouisani\neuron-java
$env:Path='D:\JDKS\bin;'+$env:Path
mvn '-Dtest=RunResumeLeaseConsumptionServiceTest' test
```

2026-08-26 15:33:34 +08:00：19 tests，0 failures，0 errors，0 skipped，`BUILD SUCCESS`。
使用临时 SQLite 和离线 fixture；Fake/fixture 仅提供确定性 Lease、Approval、Checkpoint 和
结果输入，不替代真实外部服务。

剩余的跨进程 Adapter exactly-once、真实 Provider 失联/限流、自动恢复、完整 Checkpoint/Resume
编排、真实 cost/budget、P0-11 剩余副作用旁路和 Legacy 生命周期全量迁移仍为 `NOT_PROVEN`。

