"""Pypelines: Python 3 SDK for Jenkins pipelines."""

from __future__ import annotations

from pypelines.dsl import build_job, echo, parallel, pipeline, sh, stage
from pypelines.exceptions import (
    PipelineAbortedError,
    PipelineDefinitionError,
    ProtocolError,
    PypelinesError,
    StepFailedError,
)
from pypelines.models import BuildResult, ErrorInfo, PipelineSpec

__all__ = [
    "BuildResult",
    "ErrorInfo",
    "PipelineAbortedError",
    "PipelineDefinitionError",
    "PipelineSpec",
    "ProtocolError",
    "PypelinesError",
    "StepFailedError",
    "__version__",
    "build_job",
    "echo",
    "parallel",
    "pipeline",
    "sh",
    "stage",
]

__version__ = "0.1.0"
