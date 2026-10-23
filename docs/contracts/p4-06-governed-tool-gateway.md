# P4-06 governed LangGraph Tool gateway

This slice adds one explicit LangGraph Tool node.  LangGraph remains an
orchestrator; it is not an authorization source and it does not receive a
Neuron Tool registry.

## Boundary

The node is selected only for a `StartRequest` that contains `toolAction`.
It requires all of the following before it calls a gateway:

- `StartRequest.governanceContext` with `actionId`, `actionDigest`,
  `delegationId`, `policyDecisionId`, and `approvalId` references;
- a `CanonicalToolActionGateway`, not the compatibility `ToolActionGateway`
  port;
- an action id and digest that match the context.

The Python node submits an `ActionRequest` containing the capability,
operation, idempotency key, and redacted input summary.  It never executes a
Tool locally.  A gateway response is accepted as a successful result only
when it is terminal (`SUCCEEDED`/`COMPLETED`) and contains an Evidence
reference.

The Java host implementation is
`com.ouisani.aios.core.controlplane.integration.LangGraphToolGateway`.  Its
order is:

1. validate identity, fixed Tool binding, delegation context, and route/action
   Evidence facts;
2. persist the route and Action facts in the scoped Evidence repository;
3. call `GovernedToolExecutor`, which invokes ActionGate and the durable Action
   Ledger claim before the fixed Tool;
4. persist a scoped result fact;
5. expose `findEvidence` for the route/action/result reverse lookup.

Any missing or inconsistent context is rejected before the Tool leaf.  The
same idempotency key and digest replays the durable ledger result, including
after a new gateway/ledger composition is constructed.  An approval request
with no consumer remains DENY and still records a rejected result fact when a
complete Evidence context was supplied.

## Honest governance boundary

This proves a governed slice for the explicit Tool node.  The LangGraph
adapter remains `MANAGED` overall because arbitrary framework Tools are not
registered, external side effects are not inferred from a framework callback,
and Checkpoint/Resume is not declared.  A caller must mount a concrete host
gateway and fixed Tool binding; the SDK does not manufacture one.

The Python unit tests use an in-memory canonical-gateway test double.  The
Java regression uses a temporary SQLite database, the production ActionGate,
DelegationLeaseService, ActionLedgerRepository, and
AdapterExecutionEvidenceRepository.  The independent-process regression in
`p4-06-governed-tool-gateway-process-conformance.md` additionally starts the
current shaded Neuron JAR and a separate Python LangGraph worker, proving the
same boundary across HTTP, process restart, durable replay and stale
authorization rejection.  No public network, LLM, provider, MCP server, or
user data is used.
