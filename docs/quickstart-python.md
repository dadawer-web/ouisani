# Python Executor quickstart

This example is a structured text Executor, not a code-generation special
case.  It registers the public descriptor, sends a heartbeat, starts a
Lease-scoped run, produces one `ArtifactRef`, and confirms cancellation for a
second run.  It uses only Python standard library and in-memory
`FakeTransport`.

## Windows

```powershell
cd E:\ouisani\aios-sdk-python
python --version
python -m unittest tests.test_p4_07_tools -v
python -m examples.quickstart_executor
python -m tools.neuron_adapter_diagnose --mode fake
```

## Linux/macOS

```bash
cd /path/to/ouisani/aios-sdk-python
python3 --version
python3 -m unittest tests.test_p4_07_tools -v
python3 -m examples.quickstart_executor
python3 -m tools.neuron_adapter_diagnose --mode fake
```

The Fake Control Plane is the smallest HTTP integration.  To connect a real
control plane, replace only the transport construction with `HttpTransport`
and resolve a `SecretRef` from the environment or a credential broker.  Do
not add a local Tool implementation: Tool Actions must return to the host
Action Gateway.

## Registration-to-Artifact checklist

1. `describe` exchanges the Executor identity, `protocolVersion=1.0`,
   capability manifest, limits and honest `MANAGED` declaration.
2. `register` accepts the descriptor; the example then sends a structured
   `health` heartbeat.
3. `start` carries the Organization, Profile, Assignment, Lease, Resource
   Scope, budget and idempotency key.  The host rejects an expired or
   cross-scope request before execution.
4. `result` returns `SUCCEEDED` plus one `ArtifactRef` containing media type,
   location reference, size and content digest.  The example prints the
   Artifact ID; it does not print or store a credential.
5. `events` is read with a cursor and the diagnostic reconnects from the next
   cursor.  Duplicate or out-of-order events are rejected by the SDK.
6. `cancel` is exercised on a second run and must return a confirmation.
   `action-gate` is separately checked as a fail-closed denial because this
   local Executor declares no host-authorized side effect.
