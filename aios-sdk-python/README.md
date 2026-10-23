# Neuron Executor SDK v1

`neuron_executor_v1` is an independent Python package for implementing a Neuron Agent Adapter v1 Executor. It does not replace or import the legacy [`aios.py`](./aios.py) syscall interface.

## Offline verification

```powershell
cd E:\ouisani\aios-sdk-python
python -m unittest discover -s tests -t .
python -m neuron_executor_v1 --json
python -m examples.structured_text_executor
```

The tests use only the Python standard library, `FakeTransport`, and a loopback-only `LocalDevServer`. They do not contact a real control plane, model provider, or public network.

The public boundary is deliberately small: immutable `ExecutorDescription`, `Capability`,
`Assignment`, `Lease`, `StartRequest`, `Event`, `ArtifactRef`, and structured errors are
validated before transport. `ExecutorClient` provides bounded registration/heartbeat,
idempotent start/cancel/checkpoint/resume commands, cursor-based events, correlation IDs,
and explicit context-manager disposal. `HttpTransport` accepts a `SecretRef` resolver and
sends the resolved value only as an `Authorization` header; it rejects URL queries and
never logs the credential.

## Minimal Executor

```python
from neuron_executor_v1 import ExecutorRuntime, StructuredTextExecutor

runtime = ExecutorRuntime(StructuredTextExecutor("text-executor-1"))
# A control-plane host supplies a validated StartRequest, then:
# runtime.start(request)
# runtime.execute(request.run_id)
```

The complete deterministic lifecycle example is runnable without installation:

```powershell
cd E:\ouisani\aios-sdk-python
python -m examples.structured_text_executor
```

It uses `FakeTransport`, registers and heartbeats the adapter, executes a normalized
text request to an `ArtifactRef`, and confirms a second run's cancellation. A real
Executor should replace the handler and provide a real control-plane transport; the SDK
does not claim external conformance from this local fixture.

Tool Actions have no local execution method. An Executor must receive an injected `ToolActionGateway`; its response is a control-plane decision and is never treated as local authorization.

## 60-minute onboarding path

From a clean temporary working directory, the loopback Fake Control Plane and
diagnostics can be run without installing a model or contacting the network:

```powershell
$env:PYTHONPATH = "E:\ouisani\aios-sdk-python"
python -m tools.neuron_adapter_diagnose --mode fake --json
python -m examples.quickstart_executor
```

See [`docs/adapter-protocol.md`](../docs/adapter-protocol.md),
[`docs/conformance.md`](../docs/conformance.md), and
[`docs/adapter-diagnostics.md`](../docs/adapter-diagnostics.md) for the
version/deprecation policy, governance limits, live credential handling, and
the measured cold-start result. The Fake Control Plane is an offline test
substitute; its Action endpoint is fail-closed.
