"""Custom exception hierarchy for the Pypelines SDK."""

from __future__ import annotations


class PypelinesError(Exception):
    """Base exception for all Pypelines SDK errors."""


class ProtocolError(PypelinesError):
    """Raised on malformed NDJSON frames, schema violations, or unexpected EOF."""


class PipelineDefinitionError(PypelinesError):
    """Raised when a Jenkinsfile.py pipeline entrypoint is missing or invalid."""


class PipelineAbortedError(PypelinesError):
    """Raised when Jenkins aborts or cancels the running pipeline."""

    def __init__(self, reason: str = "Pipeline aborted") -> None:
        super().__init__(reason)
        self.reason = reason


class StepFailedError(PypelinesError):
    """Raised when a Jenkins step fails on the controller or agent."""

    def __init__(
        self,
        step: str,
        message: str,
        *,
        error_type: str = "StepError",
    ) -> None:
        super().__init__(f"Step '{step}' failed ({error_type}): {message}")
        self.step = step
        self.error_type = error_type
        self.detail = message
