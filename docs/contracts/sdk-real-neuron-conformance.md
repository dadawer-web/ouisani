# Real Neuron SDK process conformance

This run is separate from `process_conformance`, which uses a standard-library
loopback peer. `real_neuron_conformance` starts the shaded Neuron application
(`neuron-java/target/aios.jar`) and points the independent Java worker from
`neuron-java/executor-sdk` and the Python worker at:

```text
POST /api/v1/adapter/{describe|register|health|start|events|cancel|result}
```

The route is attached by `SyscallServer` only for the `local`/`test` profile.
Registration and health are delegated to the composition-owned persistent
`ExecutorRegistry`.  The operation state is intentionally a bounded protocol
boundary fixture: it validates identity, scope, lease and idempotency and
returns deterministic events/results, but does not claim to be a Mission/Run
runtime and does not invoke a Tool, LLM, MCP or external Provider.

## Windows

Run with a Java 21 bin directory first in this process's `PATH`; do not change
the machine-wide environment and do not use engine bypass flags:

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
.\scripts\run-sdk-real-neuron-conformance.ps1
```

The test starts Neuron with a random process secret, `127.0.0.1`, and a fresh
temporary data root.  It checks `/api/health`, the adapter handshake, the
durable `/api/v1/executors` view, and the local diagnostic operation counts.
The worker summaries must show the same v1 lifecycle for Java and Python:
describe, register, health, start, event de-duplication, cursor replay,
result, cancel and cancel confirmation.  The temporary server is stopped by
the test and its data/logs are not written into the repository.

## Linux/macOS

The shell entry point is provided for the same check, but it is **NOT PROVEN**
until it is run on that platform with Java 21 and the required native
dependencies:

```bash
cd /path/to/ouisani
./scripts/run-sdk-real-neuron-conformance.sh
```

This evidence proves a real local Neuron process and independent SDK workers,
not external HTTP/TLS trust, production credentials, real Provider/MCP
execution, cross-host deployment, or durable restart recovery of the adapter
operation boundary.
