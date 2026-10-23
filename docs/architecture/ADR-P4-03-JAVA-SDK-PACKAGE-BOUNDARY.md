# ADR P4-03: Java SDK package boundary and artifact extraction

状态：Accepted for P4-03

## Context

Neuron currently builds as one Java 21 Maven module. The existing application module
contains the control-plane implementation, transport adapters, persistence providers and
legacy SDKs. Moving those packages and changing the module graph in the same change as a
public protocol extraction would make it difficult to distinguish an SDK contract change
from a runtime regression.

## Decision

P4-03 exposes a deliberately small public boundary in:

- `com.ouisani.aios.sdk.v1` — immutable versioned DTOs and value objects;
- `com.ouisani.aios.sdk.v1.spi` — `AgentRunner`, `ActionClient` and governed Tool SPI;
- `com.ouisani.aios.sdk.v1.reference` — the local, in-process reference executor.

The new packages import only Java SE and sibling SDK packages. They do not import the
Neuron Domain, Repository, EventBus, Javalin, SQLite, QueryEngine, a Provider or a global
registry. The application remains the host of authorization, ActionGate, Action Ledger,
artifact persistence and side-effect execution.

`ReferenceExecutor` is intentionally loopback/local behavior for conformance and examples.
It creates no threads, performs no network request and cannot execute a Tool locally. An
Action is sent only to the injected host `ActionClient`, whose implementation is responsible
for routing through the host's governed executor.

## Compatibility and extraction plan

The v1 wire names are aligned with
`neuron-java/src/main/resources/contracts/agent-adapter/v1/agent-adapter-v1.schema.json`.
The `SchemaVersion` value is independent of Java package or Maven artifact version. Unknown
wire fields remain forward-compatible for v1 readers; removing or changing a required field
requires a new major protocol version.

The public packages are now published by the separate `neuron-executor-sdk-java` Maven
artifact. The extraction preserves package names, v1 schema fixtures and the no-internal-
import test. The application consumes the artifact through an explicit Maven dependency;
the source compatibility copy is not retained.

## Consequences

The application remains the host of authorization, Action Ledger, artifact persistence and
side-effect execution. The SDK artifact is independently compilable and contains no
application implementation classes. Runtime behavior is unchanged by the source-copy
removal; only the build/package ownership of the public SDK moved.

## Artifact extraction record — 2026-09-05

`neuron-java/executor-sdk` builds the independent `com.ouisani:neuron-executor-sdk-java:1.0.0`
artifact with its own `module-info.java`, tests and v1 schema resources. The source package
and public names are unchanged. The main application's matching production and test source
copies were removed, `module-info.java` now requires the SDK module, and the workspace root
reactor builds the SDK before the application. No second authorization or persistence
boundary was introduced, and runtime behavior is unchanged.
