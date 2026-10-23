# Agent Adapter v1 operation ledger

The Neuron `/api/v1/adapter/{describe,register,health,start,events,cancel,result}`
boundary now has a durable operation ledger. It is owned by the configured
`ControlPlaneGatewayComposition` and uses the same SQLite database and
migration runner as the canonical control plane.

## Durable facts

Migration `43 / adapter_operation_ledger` creates four fact surfaces:

- `adapter_operation_ledger`: request/trace correlation, organization/run/
  executor/node/profile/instance/assignment/lease context, idempotency key,
  semantic digest, response summary and canonical-link status.
- `adapter_operation_run_facts`: the protocol Run projection needed to serve
  `start`, `events`, `cancel` and `result` after a process restart. It is not a
  replacement for `control_plane_runs`.
- `adapter_operation_event_facts`: versioned adapter events with a globally
  unique event ID and a unique `(run_id, sequence)` pair.
- `adapter_operation_evidence_links`: scoped reverse links from an adapter
  operation to the canonical `evidence_records` row.

Migrations `44 / adapter_operation_governance_references` and
`45 / adapter_operation_action_digest` are append-only additions to the
operation and Run fact surfaces. They persist canonical Action,
DelegationLease, PolicyDecision and Approval references, a verification status
and context digest, plus the Action digest used for the second authorization
check. They do not alter migration 43 or create a second authorization
lifecycle.

`start` writes its operation row, protocol Run row and event rows in one
SQLite transaction. If a supplied Run already exists in the canonical control
plane, the transaction also appends the canonical Timeline/outbox event and
Evidence row through `SqliteRunControlJournal.appendOnConnection`. The same
connection is used for the bridge, so a context mismatch rolls back both
adapter and canonical writes.

## Idempotency and scope

The idempotency lookup is scoped by operation, organization, Run and key. The
semantic digest excludes transport correlation fields (`requestId` and
`traceId`) but includes the operation context. A matching key and digest
returns the durable response; a different digest returns
`IDEMPOTENCY_CONFLICT`. A Run, event page, result or evidence reverse lookup
must match its organization and executor scope. Protocol event cursors are
durable sequence offsets, not process-local tokens.

Non-mutating exchanges are also recorded durably. Only a sanitized response
summary is stored; request bodies are represented by a digest and known
credential fields are replaced with `[REDACTED]` before persistence.

## Canonical Run/Evidence bridge

An adapter request without an existing canonical Run is recorded as
`UNLINKED`. The ledger does not manufacture a Mission, Run, AgentInstance,
Lease or Evidence ID for SDK-only conformance.

When `organizationId`, `runId`, node, resource scope and policy scope resolve
to an existing canonical Run, the start operation is `LINKED` and receives a
deterministic Evidence ID. Identity and active-lease proof is checked against
canonical `agent_instances` and `runtime_execution_lease_facts`. The bridge
stores verified Executor/Profile/Instance IDs in the canonical Timeline event.

The start request may additionally carry a reference-only
`governanceContext` containing `actionId`, `actionDigest`, `delegationId`,
`policyDecisionId` and `approvalId`. These values are claims, not authority.
The same SQLite transaction resolves and verifies the four canonical fact
families before it writes the operation and canonical bridge:

- Action Ledger scope, digest, AgentInstance/Executor and an executable
  state;
- the complete active DelegationLease parent chain, with no cycle and no
  expansion of Organization, Run, ResourceSpace, TTL or identity;
- PolicyDecision scope, policy set, ResourceSpace, Action digest, effect and
  expiry; and
- Approval scope, Action digest, Policy version/rule, status and expiry.

Only a complete match is stored as `VERIFIED` and receives the four immutable
Evidence references. Missing context, a missing fact, or any
scope/digest/lease/expiry mismatch is rejected before the operation fact is
committed. A canonical Run without a supplied complete context remains a
linked but explicit `EVIDENCE_GAP` operation
(`ADAPTER_OPERATION_CONTEXT_GAP`); it never fabricates Action, Delegation,
PolicyDecision or Approval IDs. A valid identity without a valid governance
context is not represented as a governed Action.

`ALLOW_ONCE` may already be `CONSUMED` when the adapter boundary is entered if
the canonical execution service consumed it before dispatch. It remains a
historical authorization reference only; the boundary never treats a
caller-provided reference as a new approval and still verifies its exact
digest, scope and expiry.

Later `result` exchanges create a separate `RESULT` Evidence row for the same
operation context and insert its operation link only when an actual canonical
`execution_result_facts` row matches
the complete organization/Run/node/action/AgentInstance/Executor/Action
digest scope. A response `resultId` is checked against that fact; if it is
omitted, exactly one matching canonical result must exist. Missing or
ambiguous results remain `EVIDENCE_GAP`, and the adapter's self-reported ID is
never accepted as proof.

`findEvidenceByOperation` and `findOperationsByEvidence` provide scoped
two-way lookup for replay and audit consumers. The same repository exposes
reverse operation lookup by Action, Delegation, PolicyDecision and Approval,
so each canonical authorization fact can be traced back to the v1 operation
and its Evidence row without crossing Organization or Run scope.

## Verification

The repository regression covers empty temporary databases, restart reads,
same-key replay, digest conflict, organization scope rejection, response
redaction, canonical Timeline/Evidence creation, complete governance-context
verification, Action-digest rejection before commit, result reverse lookup and
transaction rollback on canonical context mismatch. The real-process
conformance starts the shaded Neuron application with Java 21, a random
loopback secret and a temporary data root, then runs independent Python and
Java workers before and after server restart. It does not contact a provider,
MCP service, public network or user data directory.

This ledger proves durable v1 protocol boundary facts and their honest
canonical bridge. It does not claim that an SDK-only request has completed a
full Mission or a governed Tool Action; those require the corresponding
canonical Action/Delegation/Approval facts at the caller boundary.
