# P4-07 cold-start usability report

Date: 2026-09-06 (Asia/Shanghai)
Environment: Windows PowerShell, Java 21, Python 3.13.3
Result: `PARTIAL` for the cross-platform requirement; Windows cold start
passed. Linux runtime is `NOT_PROVEN` because this host has no usable WSL
distribution and Docker Engine was not running.

## Reproduction command

```powershell
cd E:\ouisani
$env:Path = "D:\JDKS\bin;$env:Path"
.\scripts\run-p4-07-cold-start.ps1
```

The script created a new empty directory under the user temporary directory,
set `PYTHONPATH` only for the child process, and did not install packages or
read `.env`, `.aios`, `workspaces`, a database, or a runtime log.

## Observed run

The command completed with:

```text
Python fake control plane: 1018 ms
Python Executor example: 307 ms
Java SDK package: 3683 ms
Java quickstart: 1182 ms
COLD_START_RESULT=PASS elapsedMs=7051 blockers=0 network=not-contacted
```

The diagnostic JSON reported seven passing checks:

| Check | Evidence |
|---|---|
| handshake | v1 describe and register, same Executor identity |
| schema | v1.0 and 8 discovered operations |
| auth | invalid ephemeral credential rejected as `AUTH_FAILED` |
| heartbeat | `AVAILABLE`, load `0.0` |
| cursor | 3 events, cursor sequence 3, resumed page empty |
| cancel | `CONFIRMED` |
| action-gate | `ACTION_GATE_REQUIRED`, `sideEffect=NOT_EXECUTED` |

The Python and Java examples each returned one structured text Artifact.  The
Java SDK package and example were compiled/run with the public artifact only;
the Java process printed `network: not contacted`.

## 60-minute usability result

The measured Windows path took 7.930 seconds on this machine, so the target
was met for the tested local path.  No implementation blocker was observed.
The path was then repeated through `scripts/run-p4-07-sandbox.ps1`; it also
completed with the same seven checks and the Python Artifact lifecycle.

This is a local onboarding result, not a production or external Provider
certification.  The Fake Control Plane is an in-memory test substitute and
its Action endpoint is intentionally fail-closed.

## Linux status

The repository includes `scripts/run-p4-07-sandbox.sh` and
`scripts/run-p4-07-cold-start.sh`.  On this Windows host:

```text
wsl: no Linux distribution /bin/bash available
docker: daemon unavailable (dockerDesktopLinuxEngine pipe not found)
```

Therefore Linux/macOS execution remains `NOT_PROVEN`; the shell scripts were
not marked as executed evidence.  Run them on a real Linux host before making
a cross-platform PASS claim.
