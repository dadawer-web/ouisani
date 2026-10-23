# Java Executor quickstart

The Java example uses only the public `neuron-executor-sdk-java` artifact and
the deterministic reference Executor.  It produces an Artifact without a
network, model, cloud account, or Neuron internal dependency.

## Windows / Java 21

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
mvn -q -f neuron-java\executor-sdk\pom.xml -DskipTests package
$jar = (Resolve-Path neuron-java\executor-sdk\target\neuron-executor-sdk-java-1.0.0.jar).Path
$classes = Join-Path (Resolve-Path neuron-java\executor-sdk\target).Path "quickstart-classes"
New-Item -ItemType Directory -Force $classes | Out-Null
javac --release 21 -cp $jar -d $classes neuron-java\executor-sdk\examples\com\ouisani\aios\sdk\v1\quickstart\QuickstartExecutor.java
java -cp ($jar + [IO.Path]::PathSeparator + $classes) com.ouisani.aios.sdk.v1.quickstart.QuickstartExecutor
```

## Linux/macOS / Java 21

```bash
cd /path/to/ouisani
mvn -q -f neuron-java/executor-sdk/pom.xml -DskipTests package
jar="$PWD/neuron-java/executor-sdk/target/neuron-executor-sdk-java-1.0.0.jar"
classes="$PWD/neuron-java/executor-sdk/target/quickstart-classes"
mkdir -p "$classes"
javac --release 21 -cp "$jar" -d "$classes" \
  neuron-java/executor-sdk/examples/com/ouisani/aios/sdk/v1/quickstart/QuickstartExecutor.java
java -cp "$jar:$classes" com.ouisani.aios.sdk.v1.quickstart.QuickstartExecutor
```

For a real remote operation boundary, use the SDK transport and a
`SecretRef`.  The reference Executor is a test substitute; it does not prove
that an external Java process is connected to a production control plane.

