"""Typed domain models for the Pypelines SDK."""

from __future__ import annotations

from collections.abc import Callable, Coroutine
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True, slots=True)
class ErrorInfo:
    """Structured error payload exchanged over the RPC protocol."""

    type: str
    message: str
    traceback: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "type": self.type,
            "message": self.message,
            "traceback": self.traceback,
        }


@dataclass(frozen=True, slots=True)
class BuildResult:
    """Result returned by `await build_job(...)`."""

    number: int
    result: str | None
    url: str | None = None
    run_id: str | None = None


@dataclass(frozen=True, slots=True)
class PipelineSpec:
    """Metadata for a registered `@pipeline` entrypoint."""

    body: Callable[[], Coroutine[Any, Any, None]]
    agent: str | None = None
    name: str = "main"
