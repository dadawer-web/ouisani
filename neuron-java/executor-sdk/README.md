# Neuron Executor SDK for Java

独立的 Agent Adapter Protocol v1 Java artifact：
`com.ouisani:neuron-executor-sdk-java:1.0.0`。

从本目录执行：

```powershell
$env:Path = "D:\JDKS\bin;$env:Path"
mvn clean package
```

产物只依赖 Java 21 的 `java.base` 与 `java.net.http` 模块，公开
`com.ouisani.aios.sdk.v1`、`.spi`、`.reference` 和 `.transport` 包。
`ReferenceExecutor` 是确定性的本地 conformance fixture；宿主必须通过
`ActionClient` 提供受治理副作用边界。

主应用中的同包名兼容源码副本已移除，主应用通过 `com.ouisani:neuron-executor-sdk-java`
显式依赖此 artifact。为保持可复现的单命令构建，从 `E:\ouisani` 工作区根目录执行
Maven reactor；reactor 会先构建 SDK，再编译主应用：

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -DskipTests compile
```

The public quickstart source is under `examples/`. It can be compiled and run
with the commands in [`docs/quickstart-java.md`](../../docs/quickstart-java.md);
it uses only `ReferenceExecutor`, returns one Artifact, and makes no network
request. The operation diagnostics and version/deprecation rules are in
[`docs/adapter-protocol.md`](../../docs/adapter-protocol.md) and
[`docs/conformance.md`](../../docs/conformance.md).
