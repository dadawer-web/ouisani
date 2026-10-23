# Neuron Agent Adapter Protocol v1

This is the public onboarding contract for an Executor.  It is transport
neutral: an Executor can be a separate Python/Java process or another host
implementation.  The contract does not expose Java class names, SQLite
columns, QueryEngine details, or a Provider brand.

## 1. Operation boundary

The operation base URL is an operator-configured value with no query string.
Each HTTP request is a JSON envelope:

```json
{
  "schemaVersion": "1.0",
  "messageType": "start.request",
  "payload": { "requestId": "...", "traceId": "..." }
}
```

The v1 operations are:

| Operation | Purpose | Safe retry | Required response property |
| --- | --- | --- | --- |
| `describe` | exchange identity, protocol, capability and limits | yes | same `executorId` and `protocolVersion` |
| `register` | register the descriptor | idempotency key | stable registration result |
| `health` | monotonic heartbeat and load | no replay of stale sample | `executorId`, state, `observedAt` |
| `start` | accept one Assignment/Lease | same key + same digest only | same `runId` |
| `events` | read structured events after a cursor | yes | scoped events and `nextCursor` |
| `result` | read the run result | yes | scoped result and Artifact refs |
| `cancel` | request cancellation | same key + same digest only | `confirmed` or structured timeout |
| `checkpoint`/`resume` | optional recovery capability | only when declared | explicit unsupported response otherwise |

The SDK applies connect, read and total timeouts and bounded retries.  The
server must not interpret a timeout as successful execution.  A caller must
reconcile `IN_DOUBT` or an unknown result through the control plane before
retrying a non-idempotent action.

## 2. Identity and scope

Every start carries `organizationId`, `runId`, `nodeId`, `agentProfileId`,
`agentInstanceId`, `executorId`, a versioned `Assignment`, a time-bounded
`Lease`, `ResourceScope`, budget, and an idempotency key.  Events repeat the
applicable organization, executor, run, node and trace identifiers.  A peer
must reject an identity, Lease, event, result, or callback from another scope.

The SDK accepts the credential only as an `Authorization: Bearer ...` header
resolved from a `SecretRef`.  It never puts the credential in a URL, payload,
event, artifact, exception, or log.  Production callers should use the
control plane's credential broker; the local sandbox generates an ephemeral
process credential and never prints it.

## 3. Events and cursor

An event has `schemaVersion`, `eventId`, `type`, positive per-Run `sequence`,
timestamp, `traceId`, scope identifiers, a stable `payloadType`, and a
structured payload.  Consumers deduplicate by `eventId` and reject reuse of an
event ID with different content or sequence regression.  A cursor is opaque
to the caller except for its stable sequence/token fields.  Reconnect by
requesting the last accepted cursor; do not infer state from natural-language
logs.

## 4. Errors

Errors use `code`, redacted `message`, `retryable`, optional safe `details`,
and `traceId`.  Examples include `AUTH_FAILED`, `UNSUPPORTED_SCHEMA_VERSION`,
`IDEMPOTENCY_CONFLICT`, `LEASE_EXPIRED`, `EVENT_SCOPE_MISMATCH`,
`ACTION_GATE_REQUIRED`, and `UNSUPPORTED_CAPABILITY`.  A missing approval,
unknown decision, expired Lease, or missing canonical Action context is a
denial, never a prompt instruction or an implicit allow.

## 5. Tool Actions

An Executor has no local authorization API.  A Tool Action is sent back to the
host Action Gateway with a canonical Action/Delegation/Policy/Approval context.
The host revalidates the digest, Lease, identity and policy, claims the durable
Action Ledger, and writes Evidence before/after the side effect.  An adapter
may report `GOVERNED` only when its conformance evidence proves this boundary;
otherwise the highest honest level is `MANAGED` or below.

## 6. Governance levels

The levels are cumulative and are certification results, not arbitrary labels:

| Level | What it proves | What it does not prove |
| --- | --- | --- |
| `CONNECTED` | handshake, identity and version negotiation | event/result correctness or authorization |
| `OBSERVED` | scoped events, result, status and trace | cancellation or side-effect control |
| `MANAGED` | Lease, cancellation, capacity, disable and heartbeat behavior | interception of every external side effect |
| `GOVERNED` | every declared side effect returns through the host Action Gate with approval/revocation/expiry and Ledger evidence | checkpoint/restart continuity |
| `RECOVERABLE` | versioned checkpoint/resume, re-authentication, idempotency, restart/replacement and evidence continuity | availability of an external Provider |

The Conformance Kit calculates the certified level from passing cases.  A
descriptor's self-declaration is only a claim until the corresponding report
is current for the same protocol version.

## 7. Version and deprecation policy

`1.x` keeps the wire names and semantics.  A minor version may add optional
fields; consumers must ignore unknown optional fields.  Removing or renaming a
field, changing requiredness or changing operation semantics requires the next
major version.  A peer must reject an unsupported major version with a
structured error before starting work.

Preview clients use the Preview-to-v1 compatibility adapter during the
published deprecation window.  The adapter returns a structured
`DEPRECATION_NOTICE` containing the accepted Preview version, v1 version,
sunset date and migration guide reference.  It must not silently reinterpret a
Preview field as authorization.  The compatibility window is documented in
[`docs/adapter-versioning.md`](adapter-versioning.md).

