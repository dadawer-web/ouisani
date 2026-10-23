# P0-11-B Remote 叶子治理证据

日期：2026-08-25（Asia/Shanghai）

状态：PASS（仅限本文件列出的一个 Remote 执行叶子；P0-11 Epic 仍未完成）。

## 完成范围

本切片把 ModalRestExecutor 的 HTTP 叶子收敛到一个可审计的受治理入口：

1. ModalRestExecutor.execute 是保留兼容的公开入口。没有 ActionEnvelope、身份、
   委派、Policy、Approval、digest、幂等键和 Evidence 上下文时，它直接返回
   fail-closed 配置错误，不发出 HTTP 请求。
2. GovernedModalRestExecutor 持有固定 Tool remote_modal_rest，调用
   GovernedToolExecutor。只有治理顺序全部通过后，才调用
   ModalRestExecutor.executeTransport。
3. 同一 actionId/idempotency key 不会产生第二次 HTTP 副作用；digest 变化不会
   复用旧 ALLOW_ONCE。
4. 成功、拒绝、重复和 digest 变化均写入 AdapterExecutionEvidenceRepository；
   测试可按 action、identity、delegation、policy、approval、result 反查。
5. 日志和错误只包含稳定 reason code、状态和脱敏 endpoint，不输出 Secret、完整
   command 或响应正文。

## 精确 allowlist 变化

本轮从原来的
com/ouisani/aios/core/remote/ModalRestExecutor.java#execute
移除直接 HTTP 叶子，改为仅保留：

com/ouisani/aios/core/remote/ModalRestExecutor.java#executeTransport

这是一个精确方法级条目，不是包级排除。架构测试仍会扫描全部源码并报告其余
Process、MCP、Remote、Browser、Tool 和网络入口；它们没有因本切片被声称已治理。

## 证据命令

在 E:\ouisani\neuron-java、显式 Java 21 PATH 下：

    mvn -Dtest=ModalRestExecutorTest,GovernedModalRestExecutorTest test

结果：14 tests，0 failure/error/skipped，BUILD SUCCESS。

    mvn -Dtest=ModalRestExecutorTest,GovernedModalRestExecutorTest,StructuredA2aMessageIngressTest,SideEffectArchitectureTest test

结果：22 tests，0 failure/error/skipped，BUILD SUCCESS，完成时间
2026-08-25T14:36:13+08:00。

    mvn -DskipTests compile
    git diff --check

两条命令均通过；后者无输出。

测试中的 HTTP server 是 JDK 临时本地 stub，SQLite 使用临时目录；没有公网、真实
Provider 或用户数据。产品代码保留真实 HTTP transport，测试替身没有替换生产执行器。

## 未完成项

A2aFederation#sendOverHttp、MCP transport、Browser/Remote 其他叶子以及 Process/
Shell/ToolExecutionPipeline 旧入口仍需逐条补负面测试、幂等和 Evidence 反查后迁移。
因此默认产品副作用旁路数量尚未为零，P0-11 Epic 不能 PASS。
