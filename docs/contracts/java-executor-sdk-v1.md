# Java Executor SDK v1

状态：`P4-03 PASS；P4-03-JAVA-SDK-ARTIFACT-EXTRACTION-01 PASS；P4-03-JAVA-SDK-COMPATIBILITY-COPY-REMOVAL-01 PASS`

## 独立 Maven artifact

artifact 坐标为 `com.ouisani:neuron-executor-sdk-java:1.0.0`，源码和模块描述位于
`neuron-java/executor-sdk`。它不继承主应用 POM，也不依赖 Javalin、SQLite、QueryEngine、
EventBus、Repository 或 Provider。

```powershell
cd E:\ouisani\neuron-java\executor-sdk
$env:Path = "D:\JDKS\bin;$env:Path"
mvn clean package
```

`jdeps` 结果仅为 `java.base,java.net.http`；JAR 不包含 `com.ouisani.aios.core`、
`com.ouisani.aios.user` 或其它主应用内部类。主应用中的同包名兼容源码副本已删除，
主应用现在显式依赖该 artifact。可复现的单命令构建入口是工作区根目录的 Maven
reactor：`cd E:\ouisani; mvn -DskipTests compile`，由 reactor 先构建 SDK 再编译主应用。

## Public surface

The Java 21 public surface is exported from the `com.ouisani.aios` module:

- `com.ouisani.aios.sdk.v1`: `ExecutorDescriptor`, `CapabilityDescriptor`, `Assignment`,
  `ExecutionLease`, `AgentInstance`, `RunnerContext`, `AgentEvent`, `AgentResult`,
  `Cancellation`, `Checkpoint`, `ResumeContext`, `ActionRequest`, `ActionResult`,
  `EventCursor`, `RunnerHealth`, structured errors and version/value types;
- `com.ouisani.aios.sdk.v1.spi`: `AgentRunner`, `ActionClient` and the governed `Tool` SPI;
- `com.ouisani.aios.sdk.v1.reference`: `ReferenceExecutor`.

Every public DTO is immutable, uses v1 schema names in `toWire()` mappings, validates stable
IDs and digests, and redacts Secret/token values from summaries, targets and maps. Governance
is an enum plus verification status, method and evidence codes; it is not an arbitrary label.

`AgentRunner` has explicit `describe`, `health`, `start`, cursor-based `events`, `cancel`,
`result`, optional `checkpoint` and optional `resume` operations. Unsupported checkpoint or
resume is returned as `UNSUPPORTED_CAPABILITY` with `capabilitySupported=false`; an adapter
does not discover this by throwing an unchecked exception.

## Local Maven verification

Run from the main Java module:

```powershell
cd E:\ouisani\neuron-java\executor-sdk
$env:Path = "D:\JDKS\bin;$env:Path"
mvn clean package
```

The child-module test suite uses only the public SDK package and starts a local
`ReferenceExecutor`, then obtains a structured text result containing Artifact and Evidence
references. It covers duplicate start, changed-input conflict, cursor continuation, expiry,
scope rejection, cancel idempotency, optional capability flags and the injected Action boundary.

The reference implementation is a deterministic local test/example substitute. It is not a
remote Executor, a production Provider, or proof of cross-process authentication.
