"""Immutable public DTOs and validation for Agent Adapter Protocol v1.

Only Python standard-library types are used.  The wire format intentionally
matches the checked-in Java golden fixtures without importing Java classes or
the legacy syscall SDK.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone
from enum import Enum
import hashlib
import json
from types import MappingProxyType
import re
from typing import Any, Mapping, Sequence

from .errors import ProtocolError


SCHEMA_VERSION = "1.0"
# Stable identifiers are not filesystem paths.  This mirrors the Java v1
# schema and keeps a slash from being smuggled into a cross-process scope.
_ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
_CODE = re.compile(r"^[A-Z][A-Z0-9_:-]{1,79}$")
_SCHEMA = re.compile(r"^[1-9][0-9]*\.[0-9]+$")
_FIXED_SECRET = re.compile(r"(?i)AIOS-SUPER-SECRET-KEY|(?:sk|key)-[A-Za-z0-9_-]{16,}")
_BEARER = re.compile(r"(?i)(\b(?:authorization\s*:\s*bearer|bearer)\s+)[^\s,;]+")
_QUERY_SECRET = re.compile(r"(?i)([?&](?:token|secret|api[_-]?key|password)=)[^&\s]+")
_ASSIGNMENT_SECRET = re.compile(
    r"(?i)(\b(?:token|secret|password|api[_-]?key)\s*[:=]\s*)[^\s,;]+"
)
_SENSITIVE_KEY = re.compile(r"(?i)(token|secret|password|api[_-]?key|credential)")


def redact_text(value: str | None) -> str | None:
    """Remove common credential forms from log/error-safe text."""

    if value is None:
        return None
    result = _FIXED_SECRET.sub("[REDACTED]", str(value))
    result = _BEARER.sub(r"\1[REDACTED]", result)
    result = _QUERY_SECRET.sub(r"\1[REDACTED]", result)
    return _ASSIGNMENT_SECRET.sub(r"\1[REDACTED]", result)


def _safe_map(values: Mapping[str, Any] | None) -> MappingProxyType:
    result: dict[str, str] = {}
    for key, value in (values or {}).items():
        key_text = require_text(str(key), "mapping key", 128)
        text = "" if value is None else str(value)
        result[key_text] = "[REDACTED]" if _SENSITIVE_KEY.search(key_text) else redact_text(text)
    return MappingProxyType(result)


def _safe_string_map(values: Mapping[str, Any] | None) -> dict[str, str]:
    return dict(_safe_map(values))


def require_text(value: str, field_name: str, max_length: int = 4096) -> str:
    if value is None or not isinstance(value, str) or not value.strip() or value != value.strip():
        raise ProtocolError(f"{field_name} is invalid", code="INVALID_TEXT")
    if len(value) > max_length:
        raise ProtocolError(f"{field_name} is too long", code="INVALID_TEXT")
    return value


def require_id(value: str, field_name: str) -> str:
    value = require_text(value, field_name, 128)
    if not _ID.fullmatch(value):
        raise ProtocolError(f"{field_name} is invalid", code="INVALID_ID")
    return value


def require_schema(value: str, field_name: str = "schemaVersion") -> str:
    value = require_text(value, field_name, 32)
    if not _SCHEMA.fullmatch(value):
        raise ProtocolError(f"{field_name} is invalid", code="INVALID_SCHEMA_VERSION")
    return value


def require_v1_schema(value: str, field_name: str = "schemaVersion") -> str:
    value = require_schema(value, field_name)
    if not value.startswith("1."):
        raise ProtocolError(f"{field_name} is not supported by v1", code="UNSUPPORTED_SCHEMA_VERSION")
    return value


def require_code(value: str, field_name: str = "error code") -> str:
    value = require_text(value.upper(), field_name, 80)
    if not _CODE.fullmatch(value):
        raise ProtocolError(f"{field_name} is invalid", code="INVALID_CODE")
    return value


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def validate_timestamp(value: str, field_name: str = "timestamp") -> str:
    value = require_text(value, field_name, 64)
    try:
        datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as error:
        raise ProtocolError(f"{field_name} is invalid", code="INVALID_TIMESTAMP") from error
    return value


def canonical_digest(value: Mapping[str, Any]) -> str:
    encoded = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return "sha256:" + hashlib.sha256(encoded.encode("utf-8")).hexdigest()


class GovernanceLevel(str, Enum):
    CONNECTED = "CONNECTED"
    OBSERVED = "OBSERVED"
    MANAGED = "MANAGED"
    GOVERNED = "GOVERNED"
    RECOVERABLE = "RECOVERABLE"


class VerificationStatus(str, Enum):
    VERIFIED = "VERIFIED"
    UNVERIFIED = "UNVERIFIED"
    REJECTED = "REJECTED"


class VerificationMethod(str, Enum):
    NONE = "NONE"
    NEURON_CONFORMANCE_V1 = "NEURON_CONFORMANCE_V1"


class HealthState(str, Enum):
    STARTING = "STARTING"
    AVAILABLE = "AVAILABLE"
    DEGRADED = "DEGRADED"
    OFFLINE = "OFFLINE"
    QUARANTINED = "QUARANTINED"


class RunState(str, Enum):
    STARTING = "STARTING"
    RUNNING = "RUNNING"
    CANCELLING = "CANCELLING"
    SUCCEEDED = "SUCCEEDED"
    CANCELLED = "CANCELLED"
    FAILED = "FAILED"
    REJECTED = "REJECTED"

    def terminal(self) -> bool:
        return self in {RunState.SUCCEEDED, RunState.CANCELLED,
                        RunState.FAILED, RunState.REJECTED}


@dataclass(frozen=True)
class SecretRef:
    """A name for a resolver-owned secret; never the secret value itself."""

    name: str

    def __post_init__(self) -> None:
        object.__setattr__(self, "name", require_id(self.name, "secretRef"))

    def to_dict(self) -> dict[str, str]:
        return {"ref": self.name}


@dataclass(frozen=True)
class StructuredError:
    code: str
    message: str
    retryable: bool = False
    details: Mapping[str, str] = field(default_factory=dict)
    trace_id: str | None = None

    def __post_init__(self) -> None:
        object.__setattr__(self, "code", require_code(self.code))
        object.__setattr__(self, "message", redact_text(require_text(self.message, "error message", 2000)))
        object.__setattr__(self, "details", _safe_map(self.details))
        if self.trace_id is not None:
            object.__setattr__(self, "trace_id", require_id(self.trace_id, "traceId"))

    def to_dict(self) -> dict[str, Any]:
        value: dict[str, Any] = {
            "code": self.code,
            "message": self.message,
            "retryable": self.retryable,
        }
        if self.details:
            value["details"] = dict(self.details)
        if self.trace_id is not None:
            value["traceId"] = self.trace_id
        return value

    @classmethod
    def from_dict(cls, value: Mapping[str, Any]) -> "StructuredError":
        return cls(str(value.get("code", "PROTOCOL_ERROR")),
                   str(value.get("message", "protocol error")),
                   bool(value.get("retryable", False)),
                   value.get("details", {}),
                   value.get("traceId"))


@dataclass(frozen=True)
class GovernanceDeclaration:
    declared_level: GovernanceLevel
    verification_status: VerificationStatus = VerificationStatus.UNVERIFIED
    verification_method: VerificationMethod = VerificationMethod.NONE
    evidence_codes: frozenset[str] = frozenset()
    evidence_refs: tuple[str, ...] = ()

    def __post_init__(self) -> None:
        object.__setattr__(self, "declared_level", GovernanceLevel(self.declared_level))
        object.__setattr__(self, "verification_status", VerificationStatus(self.verification_status))
        object.__setattr__(self, "verification_method", VerificationMethod(self.verification_method))
        object.__setattr__(self, "evidence_codes", frozenset(require_code(code, "evidence code") for code in self.evidence_codes))
        object.__setattr__(self, "evidence_refs", tuple(require_id(ref, "evidenceRef") for ref in self.evidence_refs))
        if self.verification_status is VerificationStatus.VERIFIED:
            if self.verification_method is VerificationMethod.NONE or not self.evidence_refs:
                raise ProtocolError("verified governance needs method and evidence", code="GOVERNANCE_EVIDENCE_MISSING")

    def to_dict(self) -> dict[str, Any]:
        return {
            "declaredLevel": self.declared_level.value,
            "verificationStatus": self.verification_status.value,
            "verificationMethod": self.verification_method.value,
            "evidenceCodes": sorted(self.evidence_codes),
            "evidenceRefs": list(self.evidence_refs),
        }


@dataclass(frozen=True)
class Capability:
    capability_id: str
    name: str
    schema_version: str
    operations: frozenset[str]
    minimum_governance: GovernanceLevel = GovernanceLevel.MANAGED

    def __post_init__(self) -> None:
        object.__setattr__(self, "capability_id", require_id(self.capability_id, "capabilityId"))
        object.__setattr__(self, "name", require_text(self.name, "capability name", 256))
        object.__setattr__(self, "schema_version", require_schema(self.schema_version, "capability schemaVersion"))
        object.__setattr__(self, "operations", frozenset(require_text(value, "capability operation", 128) for value in self.operations))
        object.__setattr__(self, "minimum_governance", GovernanceLevel(self.minimum_governance))

    def to_dict(self) -> dict[str, Any]:
        return {
            "capabilityId": self.capability_id,
            "name": self.name,
            "schemaVersion": self.schema_version,
            "operations": sorted(self.operations),
            "minimumGovernance": self.minimum_governance.value,
        }


@dataclass(frozen=True)
class ExecutorDescription:
    executor_id: str
    adapter_type: str
    protocol_version: str
    capabilities: tuple[Capability, ...]
    flags: frozenset[str]
    governance: GovernanceDeclaration
    max_concurrent_runs: int = 1
    max_event_batch: int = 64
    max_budget_millis: int = 60_000

    def __post_init__(self) -> None:
        object.__setattr__(self, "executor_id", require_id(self.executor_id, "executorId"))
        object.__setattr__(self, "adapter_type", require_text(self.adapter_type, "adapterType", 128))
        object.__setattr__(self, "protocol_version", require_v1_schema(self.protocol_version, "protocolVersion"))
        object.__setattr__(self, "capabilities", tuple(self.capabilities))
        object.__setattr__(self, "flags", frozenset(require_text(flag, "capability flag", 64) for flag in self.flags))
        if not isinstance(self.governance, GovernanceDeclaration):
            raise ProtocolError("governance must be a GovernanceDeclaration", code="INVALID_GOVERNANCE")
        if min(self.max_concurrent_runs, self.max_event_batch, self.max_budget_millis) < 1:
            raise ProtocolError("adapter limits must be positive", code="INVALID_LIMIT")

    def to_payload(self) -> dict[str, Any]:
        return {
            "executorId": self.executor_id,
            "adapterType": self.adapter_type,
            "protocolVersion": self.protocol_version,
            "capabilities": [value.to_dict() for value in self.capabilities],
            "flags": sorted(self.flags),
            "governance": self.governance.to_dict(),
            "limits": {
                "maxConcurrentRuns": self.max_concurrent_runs,
                "maxEventBatch": self.max_event_batch,
                "maxBudgetMillis": self.max_budget_millis,
            },
        }


@dataclass(frozen=True)
class HealthReport:
    state: HealthState
    load: float
    observed_at: str
    message: str = ""

    def __post_init__(self) -> None:
        object.__setattr__(self, "state", HealthState(self.state))
        if not isinstance(self.load, (int, float)) or not 0 <= float(self.load) <= 1:
            raise ProtocolError("health load must be between 0 and 1", code="INVALID_HEALTH")
        object.__setattr__(self, "observed_at", validate_timestamp(self.observed_at, "observedAt"))
        object.__setattr__(self, "message", redact_text(str(self.message or "")))

    def to_payload(self) -> dict[str, Any]:
        return {
            "state": self.state.value,
            "load": float(self.load),
            "observedAt": self.observed_at,
            "message": self.message,
        }


@dataclass(frozen=True)
class Assignment:
    assignment_id: str
    organization_id: str
    agent_profile_id: str
    role_id: str
    executor_id: str
    priority: int
    valid_from: str
    valid_until: str | None = None

    def __post_init__(self) -> None:
        for attr in ("assignment_id", "organization_id", "agent_profile_id", "role_id", "executor_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        if self.priority < 0:
            raise ProtocolError("priority must not be negative", code="INVALID_ASSIGNMENT")
        object.__setattr__(self, "valid_from", validate_timestamp(self.valid_from, "validFrom"))
        if self.valid_until is not None:
            object.__setattr__(self, "valid_until", validate_timestamp(self.valid_until, "validUntil"))
            if _time(self.valid_until) <= _time(self.valid_from):
                raise ProtocolError("assignment validity is invalid", code="INVALID_ASSIGNMENT")

    def is_valid_at(self, observed_at: str) -> bool:
        point = _time(observed_at)
        return point >= _time(self.valid_from) and (self.valid_until is None or point < _time(self.valid_until))

    def to_dict(self) -> dict[str, Any]:
        return {
            "assignmentId": self.assignment_id,
            "organizationId": self.organization_id,
            "agentProfileId": self.agent_profile_id,
            "roleId": self.role_id,
            "executorId": self.executor_id,
            "priority": self.priority,
            "validFrom": self.valid_from,
            "validUntil": self.valid_until,
        }


@dataclass(frozen=True)
class Lease:
    lease_id: str
    assignment_id: str
    organization_id: str
    run_id: str
    issued_at: str
    expires_at: str
    status: str = "ACTIVE"

    def __post_init__(self) -> None:
        for attr in ("lease_id", "assignment_id", "organization_id", "run_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        object.__setattr__(self, "issued_at", validate_timestamp(self.issued_at, "issuedAt"))
        object.__setattr__(self, "expires_at", validate_timestamp(self.expires_at, "expiresAt"))
        if _time(self.expires_at) <= _time(self.issued_at):
            raise ProtocolError("lease expiry must be after issue time", code="INVALID_LEASE")
        object.__setattr__(self, "status", require_code(self.status, "lease status"))

    def is_valid_at(self, observed_at: str) -> bool:
        return self.status == "ACTIVE" and _time(self.issued_at) <= _time(observed_at) < _time(self.expires_at)

    def to_dict(self) -> dict[str, Any]:
        return {
            "leaseId": self.lease_id,
            "assignmentId": self.assignment_id,
            "organizationId": self.organization_id,
            "runId": self.run_id,
            "issuedAt": self.issued_at,
            "expiresAt": self.expires_at,
            "status": self.status,
        }


@dataclass(frozen=True)
class ResourceScope:
    resource_space_id: str
    policy_set_id: str
    policy_version: int
    permissions: frozenset[str]

    def __post_init__(self) -> None:
        object.__setattr__(self, "resource_space_id", require_id(self.resource_space_id, "resourceSpaceId"))
        object.__setattr__(self, "policy_set_id", require_id(self.policy_set_id, "policySetId"))
        if self.policy_version < 1:
            raise ProtocolError("policyVersion must be positive", code="INVALID_POLICY")
        object.__setattr__(self, "permissions", frozenset(require_text(value, "permission", 128) for value in self.permissions))

    def to_dict(self) -> dict[str, Any]:
        return {
            "resourceSpaceId": self.resource_space_id,
            "policySetId": self.policy_set_id,
            "policyVersion": self.policy_version,
            "permissions": sorted(self.permissions),
        }


@dataclass(frozen=True)
class CanonicalGovernanceContext:
    """References to the control plane's canonical authorization facts.

    The SDK carries references only.  It cannot turn a caller-provided
    reference into authorization: the Neuron operation boundary resolves the
    Action, DelegationLease, PolicyDecision and Approval in its own durable
    transaction before an operation becomes verified.
    """

    action_id: str
    action_digest: str
    delegation_id: str
    policy_decision_id: str
    approval_id: str

    schema_version: str = SCHEMA_VERSION

    def __post_init__(self) -> None:
        object.__setattr__(self, "schema_version",
                           require_v1_schema(self.schema_version, "governanceContext schemaVersion"))
        for attr in ("action_id", "delegation_id", "policy_decision_id", "approval_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), f"governanceContext.{attr}"))
        digest = require_text(self.action_digest, "governanceContext.actionDigest", 256)
        if not re.fullmatch(r"sha256:[0-9a-fA-F]{16,128}", digest):
            raise ProtocolError("governanceContext.actionDigest is invalid", code="INVALID_GOVERNANCE_CONTEXT")
        object.__setattr__(self, "action_digest", digest)

    def to_dict(self) -> dict[str, str]:
        return {
            "schemaVersion": self.schema_version,
            "actionId": self.action_id,
            "actionDigest": self.action_digest,
            "delegationId": self.delegation_id,
            "policyDecisionId": self.policy_decision_id,
            "approvalId": self.approval_id,
        }

    def digest(self) -> str:
        """Return the reference digest used by the Java operation ledger."""

        value = "|".join((self.action_id, self.action_digest, self.delegation_id,
                           self.policy_decision_id, self.approval_id))
        return "sha256:" + hashlib.sha256(value.encode("utf-8")).hexdigest()


@dataclass(frozen=True)
class Budget:
    max_duration_millis: int
    max_actions: int
    max_output_bytes: int

    def __post_init__(self) -> None:
        if min(self.max_duration_millis, self.max_actions, self.max_output_bytes) < 1:
            raise ProtocolError("budget values must be positive", code="INVALID_BUDGET")

    def to_dict(self) -> dict[str, int]:
        return {
            "maxDurationMillis": self.max_duration_millis,
            "maxActions": self.max_actions,
            "maxOutputBytes": self.max_output_bytes,
        }


@dataclass(frozen=True)
class StartRequest:
    request_id: str
    idempotency_key: str
    organization_id: str
    run_id: str
    node_id: str
    agent_profile_id: str
    agent_instance_id: str
    executor_id: str
    assignment: Assignment
    lease: Lease
    budget: Budget
    resource_scope: ResourceScope
    inputs: Mapping[str, str]
    requested_at: str
    governance_context: CanonicalGovernanceContext | None = None

    def __post_init__(self) -> None:
        for attr in ("request_id", "idempotency_key", "organization_id", "run_id", "node_id", "agent_profile_id", "agent_instance_id", "executor_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        object.__setattr__(self, "inputs", _safe_map(self.inputs))
        object.__setattr__(self, "requested_at", validate_timestamp(self.requested_at, "requestedAt"))
        if self.governance_context is not None and not isinstance(
                self.governance_context, CanonicalGovernanceContext):
            raise ProtocolError("governanceContext is invalid", code="INVALID_GOVERNANCE_CONTEXT")
        if self.assignment.organization_id != self.organization_id or self.assignment.executor_id != self.executor_id:
            raise ProtocolError("assignment scope does not match start request", code="SCOPE_MISMATCH")
        if self.lease.organization_id != self.organization_id or self.lease.run_id != self.run_id:
            raise ProtocolError("lease scope does not match start request", code="SCOPE_MISMATCH")
        if self.lease.assignment_id != self.assignment.assignment_id:
            raise ProtocolError("lease does not belong to assignment", code="SCOPE_MISMATCH")
        if self.agent_profile_id != self.assignment.agent_profile_id:
            raise ProtocolError("profile does not match assignment", code="SCOPE_MISMATCH")

    def to_payload(self) -> dict[str, Any]:
        result: dict[str, Any] = {
            "requestId": self.request_id,
            "idempotencyKey": self.idempotency_key,
            "organizationId": self.organization_id,
            "runId": self.run_id,
            "nodeId": self.node_id,
            "agentProfileId": self.agent_profile_id,
            "agentInstanceId": self.agent_instance_id,
            "executorId": self.executor_id,
            "assignment": self.assignment.to_dict(),
            "lease": self.lease.to_dict(),
            "budget": self.budget.to_dict(),
            "resourceScope": self.resource_scope.to_dict(),
            "inputs": dict(self.inputs),
            "requestedAt": self.requested_at,
        }
        if self.governance_context is not None:
            result["governanceContext"] = self.governance_context.to_dict()
        return result

    def semantic_digest(self) -> str:
        value = self.to_payload()
        value.pop("requestId", None)
        return canonical_digest(value)


@dataclass(frozen=True)
class CancelRequest:
    request_id: str
    idempotency_key: str
    organization_id: str
    executor_id: str
    run_id: str
    reason: str
    requested_at: str

    def __post_init__(self) -> None:
        for attr in ("request_id", "idempotency_key", "organization_id", "executor_id", "run_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        object.__setattr__(self, "reason", redact_text(require_text(self.reason, "cancel reason", 512)))
        object.__setattr__(self, "requested_at", validate_timestamp(self.requested_at, "requestedAt"))

    def to_payload(self) -> dict[str, Any]:
        return {
            "requestId": self.request_id,
            "idempotencyKey": self.idempotency_key,
            "organizationId": self.organization_id,
            "executorId": self.executor_id,
            "runId": self.run_id,
            "reason": self.reason,
            "requestedAt": self.requested_at,
        }


@dataclass(frozen=True)
class CheckpointRequest:
    """Typed request for an adapter-declared checkpoint operation."""

    request_id: str
    idempotency_key: str
    executor_id: str
    organization_id: str
    run_id: str
    checkpoint_id: str
    requested_at: str

    def __post_init__(self) -> None:
        for attr in ("request_id", "idempotency_key", "executor_id", "organization_id",
                     "run_id", "checkpoint_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        object.__setattr__(self, "requested_at", validate_timestamp(self.requested_at, "requestedAt"))

    def to_payload(self) -> dict[str, str]:
        return {
            "requestId": self.request_id,
            "idempotencyKey": self.idempotency_key,
            "executorId": self.executor_id,
            "organizationId": self.organization_id,
            "runId": self.run_id,
            "checkpointId": self.checkpoint_id,
            "requestedAt": self.requested_at,
        }


@dataclass(frozen=True)
class ResumeRequest(CheckpointRequest):
    """Typed request for an adapter-declared resume operation."""


@dataclass(frozen=True)
class ActionRequest:
    action_id: str
    idempotency_key: str
    capability_id: str
    operation: str
    action_digest: str
    input_summary: Mapping[str, str]

    def __post_init__(self) -> None:
        for attr in ("action_id", "idempotency_key", "capability_id"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr))
        object.__setattr__(self, "operation", require_text(self.operation, "operation", 128))
        object.__setattr__(self, "action_digest", require_text(self.action_digest, "actionDigest", 256))
        object.__setattr__(self, "input_summary", _safe_map(self.input_summary))

    def to_dict(self) -> dict[str, Any]:
        return {
            "actionId": self.action_id,
            "idempotencyKey": self.idempotency_key,
            "capabilityId": self.capability_id,
            "operation": self.operation,
            "actionDigest": self.action_digest,
            "inputSummary": dict(self.input_summary),
        }


@dataclass(frozen=True)
class ArtifactRef:
    artifact_id: str
    media_type: str
    location_ref: str
    content_digest: str
    size: int = 0

    def __post_init__(self) -> None:
        object.__setattr__(self, "artifact_id", require_id(self.artifact_id, "artifactId"))
        object.__setattr__(self, "media_type", require_text(self.media_type, "mediaType", 128))
        object.__setattr__(self, "location_ref", require_text(self.location_ref, "locationRef", 1024))
        object.__setattr__(self, "content_digest", require_text(self.content_digest, "contentDigest", 256))
        if self.size < 0:
            raise ProtocolError("artifact size must not be negative", code="INVALID_ARTIFACT")

    def to_dict(self) -> dict[str, Any]:
        return {
            "artifactId": self.artifact_id,
            "mediaType": self.media_type,
            "locationRef": self.location_ref,
            "contentDigest": self.content_digest,
            "size": self.size,
        }


@dataclass(frozen=True)
class EvidenceRef:
    evidence_id: str
    kind: str
    digest: str

    def __post_init__(self) -> None:
        object.__setattr__(self, "evidence_id", require_id(self.evidence_id, "evidenceId"))
        object.__setattr__(self, "kind", require_text(self.kind, "evidence kind", 128))
        object.__setattr__(self, "digest", require_text(self.digest, "evidence digest", 256))

    def to_dict(self) -> dict[str, str]:
        return {"evidenceId": self.evidence_id, "kind": self.kind, "digest": self.digest}


@dataclass(frozen=True)
class EventCursor:
    sequence: int = 0
    token: str = ""

    def __post_init__(self) -> None:
        if self.sequence < 0:
            raise ProtocolError("cursor sequence must not be negative", code="INVALID_CURSOR")
        object.__setattr__(self, "token", str(self.token or ""))

    def to_dict(self) -> dict[str, Any]:
        return {"sequence": self.sequence, "token": self.token}


@dataclass(frozen=True)
class Event:
    event_id: str
    event_type: str
    sequence: int
    timestamp: str
    trace_id: str
    organization_id: str
    executor_id: str
    run_id: str
    payload_type: str
    payload: Mapping[str, str]
    agent_profile_id: str | None = None
    agent_instance_id: str | None = None
    resource_space_id: str | None = None
    mission_id: str | None = None
    node_id: str | None = None
    state: str | None = None
    message: str | None = None
    action_request: ActionRequest | None = None
    schema_version: str = SCHEMA_VERSION

    def __post_init__(self) -> None:
        for attr in ("event_id", "event_type", "trace_id", "organization_id", "executor_id", "run_id", "payload_type"):
            object.__setattr__(self, attr, require_id(getattr(self, attr), attr) if attr.endswith("_id") else require_text(getattr(self, attr), attr, 128))
        object.__setattr__(self, "schema_version", require_v1_schema(self.schema_version))
        if self.event_type != "agent.adapter.event":
            raise ProtocolError("event type is not supported by Agent Adapter v1", code="INVALID_EVENT_TYPE")
        if self.sequence < 1:
            raise ProtocolError("run event sequence must be positive", code="INVALID_SEQUENCE")
        object.__setattr__(self, "timestamp", validate_timestamp(self.timestamp))
        object.__setattr__(self, "payload", _safe_map(self.payload))
        for attr in ("agent_profile_id", "agent_instance_id", "resource_space_id", "mission_id", "node_id"):
            value = getattr(self, attr)
            if value is not None:
                object.__setattr__(self, attr, require_id(value, attr))
        if self.state is not None:
            object.__setattr__(self, "state", require_text(self.state, "state", 64))
        object.__setattr__(self, "message", redact_text(self.message))

    @classmethod
    def from_dict(cls, value: Mapping[str, Any]) -> "Event":
        action_value = value.get("actionRequest")
        action = ActionRequest(**_action_kwargs(action_value)) if isinstance(action_value, Mapping) else None
        return cls(
            event_id=str(value.get("eventId", "")), event_type=str(value.get("type", "")),
            sequence=int(value.get("sequence", 0)), timestamp=str(value.get("timestamp", "")),
            trace_id=str(value.get("traceId", "")), organization_id=str(value.get("organizationId", "")),
            executor_id=str(value.get("executorId", "")), run_id=str(value.get("runId", "")),
            payload_type=str(value.get("payloadType", value.get("payload", {}).get("kind", "EVENT"))),
            payload=value.get("payload", {}).get("fields", value.get("payload", {})),
            agent_profile_id=value.get("agentProfileId"), agent_instance_id=value.get("agentInstanceId"),
            resource_space_id=value.get("resourceSpaceId"), mission_id=value.get("missionId"),
            node_id=value.get("nodeId"), state=value.get("state"), message=value.get("message"),
            action_request=action, schema_version=str(value.get("schemaVersion", SCHEMA_VERSION)),
        )

    def to_dict(self) -> dict[str, Any]:
        value: dict[str, Any] = {
            "schemaVersion": self.schema_version,
            "eventId": self.event_id,
            "type": self.event_type,
            "sequence": self.sequence,
            "timestamp": self.timestamp,
            "traceId": self.trace_id,
            "organizationId": self.organization_id,
            "executorId": self.executor_id,
            "runId": self.run_id,
            "payloadType": self.payload_type,
            "payload": dict(self.payload),
        }
        for field_name in ("agent_profile_id", "agent_instance_id", "resource_space_id", "mission_id", "node_id"):
            wire_name = _camel(field_name)
            field_value = getattr(self, field_name)
            if field_value is not None:
                value[wire_name] = field_value
        if self.state is not None:
            value["state"] = self.state
        if self.message is not None:
            value["message"] = self.message
        if self.action_request is not None:
            value["actionRequest"] = self.action_request.to_dict()
        return value


@dataclass(frozen=True)
class RequestContext:
    request_id: str
    trace_id: str

    def __post_init__(self) -> None:
        object.__setattr__(self, "request_id", require_id(self.request_id, "requestId"))
        object.__setattr__(self, "trace_id", require_id(self.trace_id, "traceId"))


@dataclass(frozen=True)
class RetryPolicy:
    max_attempts: int = 2
    backoff_seconds: float = 0.05
    max_backoff_seconds: float = 1.0

    def __post_init__(self) -> None:
        if not 1 <= self.max_attempts <= 3:
            raise ProtocolError("max_attempts must be between 1 and 3", code="INVALID_RETRY_POLICY")
        if self.backoff_seconds < 0 or self.max_backoff_seconds < self.backoff_seconds:
            raise ProtocolError("retry backoff is invalid", code="INVALID_RETRY_POLICY")


@dataclass(frozen=True)
class WireMessage:
    schema_version: str
    message_type: str
    request_id: str
    trace_id: str | None
    payload: Mapping[str, Any]
    error: StructuredError | None = None

    def __post_init__(self) -> None:
        object.__setattr__(self, "schema_version", require_v1_schema(self.schema_version))
        object.__setattr__(self, "message_type", require_text(self.message_type, "messageType", 128))
        object.__setattr__(self, "request_id", require_id(self.request_id, "requestId"))
        if self.trace_id is not None:
            object.__setattr__(self, "trace_id", require_id(self.trace_id, "traceId"))
        if not isinstance(self.payload, Mapping):
            raise ProtocolError("payload must be an object", code="INVALID_PAYLOAD")
        payload = dict(self.payload)
        payload.setdefault("requestId", self.request_id)
        if self.trace_id is not None:
            payload.setdefault("traceId", self.trace_id)
        error = self.error
        if error is None and isinstance(payload.get("error"), Mapping):
            error = StructuredError.from_dict(payload["error"])
        if error is not None and error.trace_id is None and self.trace_id is None:
            raise ProtocolError("structured error requires traceId", code="ERROR_TRACE_MISSING")
        if error is not None and error.trace_id is None:
            error = StructuredError(error.code, error.message, error.retryable,
                                    error.details, self.trace_id)
        if error is not None:
            object.__setattr__(self, "error", error)
            payload["error"] = error.to_dict()
        object.__setattr__(self, "payload", MappingProxyType(payload))

    @classmethod
    def from_dict(cls, value: Mapping[str, Any], expected_type: str | None = None) -> "WireMessage":
        if not isinstance(value, Mapping):
            raise ProtocolError("response must be an object", code="INVALID_RESPONSE")
        payload = value.get("payload", {})
        if not isinstance(payload, Mapping):
            raise ProtocolError("payload must be an object", code="INVALID_PAYLOAD")
        message = cls(
            schema_version=str(value.get("schemaVersion", "")),
            message_type=str(value.get("messageType", "")),
            request_id=str(payload.get("requestId", value.get("requestId", ""))),
            trace_id=(str(payload.get("traceId", value.get("traceId")))
                      if payload.get("traceId", value.get("traceId")) is not None else None),
            payload=payload,
            error=StructuredError.from_dict(
                payload.get("error", value.get("error")))
            if isinstance(payload.get("error", value.get("error")), Mapping) else None,
        )
        if expected_type is not None and message.message_type != expected_type:
            raise ProtocolError("unexpected response message type", code="MESSAGE_TYPE_MISMATCH",
                                details={"expected": expected_type, "actual": message.message_type})
        return message

    def to_dict(self) -> dict[str, Any]:
        value: dict[str, Any] = {
            "schemaVersion": self.schema_version,
            "messageType": self.message_type,
            "payload": _json_safe(self.payload),
        }
        return value


def _time(value: str) -> datetime:
    validate_timestamp(value)
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def _camel(value: str) -> str:
    head, *tail = value.split("_")
    return head + "".join(part.capitalize() for part in tail)


def _action_kwargs(value: Mapping[str, Any]) -> dict[str, Any]:
    return {
        "action_id": str(value.get("actionId", "")),
        "idempotency_key": str(value.get("idempotencyKey", "")),
        "capability_id": str(value.get("capabilityId", "")),
        "operation": str(value.get("operation", "")),
        "action_digest": str(value.get("actionDigest", "")),
        "input_summary": value.get("inputSummary", {}),
    }


def _json_safe(value: Any) -> Any:
    if isinstance(value, Mapping):
        return {str(key): _json_safe(item) for key, item in value.items()}
    if isinstance(value, (list, tuple, frozenset)):
        return [_json_safe(item) for item in value]
    if isinstance(value, Enum):
        return value.value
    return value
