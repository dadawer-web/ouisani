# P0-03-A READY / 执行记录

| 字段 | 值 |
|---|---|
| taskId | P0-03-A |
| 日期 | 2026-08-22 |
| 状态 | PASS（代码与离线验收）；直接 Jar 仍受 ENV-01 Java PATH 门阻塞 |
| 前置 | P0-CFG-01 PASS；Maven 使用 JDK 21.0.9；Node 不参与本批 |

## 原子边界

只建立本地短期会话和认证入口：`LocalSessionManager` 只保存 SHA-256 摘要，
`AuthSessionRoutes` 通过 HttpOnly/SameSite Cookie 发放和撤销会话；`AuthManager`
统一验证 Cookie/Bearer，并输出结构化 `SESSION_INVALID/会话失效` 错误。team
身份和 Secret 仍由 `StartupValidator` 在启动前校验。

生产修改：`AuthManager.java`、`LocalSessionManager.java`、`AuthSessionRoutes.java`、
`AppGateway.java`、`SyscallServer.java`、`CorsSupport.java`。

## 本次证据

```text
cd E:\ouisani\neuron-java
mvn -DskipTests compile
Finished: 2026-08-22T08:30:08+08:00
BUILD SUCCESS

mvn "-Dtest=AuthManagerTest,LocalSessionManagerTest,P003AuthBoundaryArchitectureTest" test
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
Finished: 2026-08-22T08:30:46+08:00
BUILD SUCCESS
```

未写入 localStorage、未记录凭据正文、未移动用户数据；前端不参与本批生产改动。
