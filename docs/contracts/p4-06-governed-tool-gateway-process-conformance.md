# P4-06 governed Tool gateway: independent-process conformance

This slice proves the explicit LangGraph `governed-tool` node against the
real local Neuron operation boundary. It certifies only the fixed
`neuron.langgraph.safe-action.v1` host binding as `GOVERNED`; arbitrary
framework Tools still keep the adapter-wide `MANAGED` level, and
checkpoint/resume is not declared.

## Process boundary

```text
Python LangGraph worker
  -> HttpTransport (Bearer header only)
  -> POST /api/v1/adapter/action
  -> real Neuron LangGraphToolActionOperationService
  -> canonical SQLite facts
  -> LangGraphToolGateway
  -> ActionGate + DelegationLeaseService + Action Ledger + Evidence repository
```

The operation is intentionally narrow. It accepts only the fixed read leaf
`langgraph.safe_action` at `resource://langgraph-safe`, binding id
`neuron.langgraph.safe-action.v1` and its fixed schema digest; it does not look
up a Tool from a registry and it does not execute a framework callback locally.
The worker supplies references to an existing Organization/Run/Node/Agent,
Assignment/Lease, Delegation, PolicyDecision and Approval. Neuron verifies
those references and the digest before the fixed Tool can run.

## Deterministic scenario

`P4LangGraphToolGatewayProcessConformanceTest` starts the current shaded
`neuron-java/target/aios.jar` on `127.0.0.1` with a random loopback port, a
random short-lived gateway secret, a temporary data root and the real SQLite
database. It then starts
`aios-sdk-python/tests/langgraph_tool_process_worker.py` as a separate Python
process with the installed LangGraph package.

The test proves:

1. the first worker request executes once and writes `COMPLETED` Action Ledger
   plus route/action/result Evidence;
2. the second independent worker request returns a durable replay and does not
   call the leaf a second time;
3. after a real Neuron process restart, the completed Ledger and Evidence are
   still queryable, while the old Delegation/Approval is invalidated and the
   stale request is rejected before a new Action/Result fact is fabricated;
4. a caller-controlled digest change is rejected and produces no new Evidence;
5. host-binding substitution is rejected before the canonical facts are
   consumed;
6. the worker output and Neuron process log do not contain the loopback
   credential.

The test's SQLite database and logs are created only below JUnit's temporary
directory. No source-tree database, user data, public network, real LLM,
external MCP server or provider is used.

## Evidence

On Windows with Java 21:

```powershell
$env:Path='D:\JDKS\bin;' + $env:Path
mvn -q -pl neuron-java -am -DskipTests package
mvn -q -pl neuron-java -am `
  "-Dtest=P4LangGraphToolGatewayProcessConformanceTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The final local run passed 1/1 process test. The combined regression run also
passed:

```powershell
mvn -q -pl neuron-java -am `
  "-Dtest=LangGraphToolGatewayTest,P4LangGraphAdapterConformanceTest,P4LangGraphToolGatewayProcessConformanceTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The corresponding reports were 4/4, 1/1 and 1/1 with zero failures, errors
or skips. The durable process evidence is the test source and its fresh
Surefire report:

- `neuron-java/src/test/java/com/ouisani/aios/core/controlplane/integration/P4LangGraphToolGatewayProcessConformanceTest.java`
- `neuron-java/target/surefire-reports/TEST-com.ouisani.aios.core.controlplane.integration.P4LangGraphToolGatewayProcessConformanceTest.xml`
- `neuron-java/src/main/java/com/ouisani/aios/core/network/AgentAdapterV1Routes.java`
- `neuron-java/src/main/java/com/ouisani/aios/core/controlplane/integration/LangGraphToolActionOperationService.java`
- `aios-sdk-python/tests/langgraph_tool_process_worker.py`

The focused machine report is
`neuron-java/target/conformance/p4-06/langgraph-safe-action.json`; its four
GOVERNED cases are all backed by the real local Neuron process and temporary
SQLite facts. The separate `langgraph-process.json` remains the honest
adapter-wide MANAGED report.

This is real local cross-process evidence, not proof of external HTTP,
production MCP, remote TLS/trust anchors, provider usage reporting or
RECOVERABLE LangGraph execution.
