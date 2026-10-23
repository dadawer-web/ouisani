# Adapter Conformance Kit

The kit is a black-box check of the public v1 operation boundary.  It is run
against the Builtin/HTTP/Python/Java implementations through the same DTO and
negative cases.  It does not certify an arbitrary framework merely because it
returns a happy-path result.

## Quick local run

Windows (PowerShell):

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
.\scripts\run-p4-07-sandbox.ps1
```

Python-only from a clean temporary directory:

```powershell
$env:PYTHONPATH = "E:\ouisani\aios-sdk-python"
python -m tools.neuron_adapter_diagnose --mode fake --json
```

Linux/macOS:

```bash
cd /path/to/ouisani
PYTHONPATH="$PWD/aios-sdk-python${PYTHONPATH:+:$PYTHONPATH}" \
  python3 -m tools.neuron_adapter_diagnose --mode fake --json
bash scripts/run-p4-07-cold-start.sh
```

The Fake Control Plane is loopback-only, in-memory, standard-library-only and
does not contact an LLM, Provider, cloud account or public network.  Its
`action` endpoint deliberately returns `ACTION_GATE_REQUIRED` with
`sideEffect=NOT_EXECUTED`; that is a negative boundary proof, not a production
Action Gateway.

## Required case groups

| Group | Cases |
| --- | --- |
| handshake | describe, version, identity, registration |
| schema | required fields, unknown optional field tolerance, unsupported major rejection |
| auth | missing/invalid credential rejected; secret is absent from output |
| health | monotonic observed timestamp, state and bounded load |
| start | valid Assignment/Lease, duplicate same digest, conflicting digest, expired Lease |
| events | scope, event ID dedupe, sequence order, cursor reconnect and gap handling |
| cancel | acknowledgement, repeated request, timeout/unknown result semantics |
| action-gate | missing/changed context denied, approval/expiry/revocation checked by host |
| result | structured status, Artifact/Evidence references and redacted fields |
| recovery | only adapters declaring checkpoint/resume; old Lease/approval re-authenticated |

The machine-readable report records each case, protocol version, implementation
identifier, evidence references and certified level.  A failure at a level
invalidates that level and all higher levels.  The report is not a declaration
that an untested external process or Provider is safe.

## Existing repository commands

For the SDKs and existing loopback workers:

```powershell
cd E:\ouisani\aios-sdk-python
python -m unittest discover -s tests -t .

cd E:\ouisani\neuron-java\executor-sdk
mvn -q test
```

The repository's process conformance scripts are separate from the P4-07 Fake
Control Plane and should be used when testing an actual Java/Python worker.
They require Java 21 but do not require a cloud Provider.

## Cold-start evidence

Use `scripts/run-p4-07-cold-start.ps1` for the timed onboarding run.  It starts
from a newly-created temporary working directory, runs the diagnostics and
quickstart, builds the Java SDK example, and prints elapsed milliseconds and
the first blocking command.  The resulting report is evidence for this
workspace only.  Linux is marked `NOT_PROVEN` until the Linux script is
actually run on Linux; a successful PowerShell run is not cross-platform
proof.
