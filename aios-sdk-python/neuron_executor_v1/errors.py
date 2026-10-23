"""Stable exception hierarchy for the Neuron Executor SDK."""

from __future__ import annotations

from typing import Mapping


class ExecutorSdkError(Exception):
    """Base class for expected SDK failures."""

    def __init__(self, message: str, *, code: str = "SDK_ERROR", details: Mapping[str, str] | None = None):
        self.code = code
        self.details = dict(details or {})
        super().__init__(message)


class ProtocolError(ExecutorSdkError):
    """A peer response or DTO violates the versioned public contract."""


class TransportError(ExecutorSdkError):
    """The configured transport failed before a valid response was received."""

    def __init__(self, message: str, *, retryable: bool = False, **kwargs):
        self.retryable = retryable
        super().__init__(message, **kwargs)


class AuthenticationError(TransportError):
    """The control plane rejected the session credential."""


class SdkTimeoutError(TransportError):
    """A connect, read or total operation timeout elapsed."""


class RetryExhaustedError(TransportError):
    """A bounded retry policy was exhausted."""


class ConflictError(ExecutorSdkError):
    """An idempotency key or protocol version was reused incompatibly."""


class UnsupportedCapabilityError(ExecutorSdkError):
    """The adapter did not declare an optional operation."""
