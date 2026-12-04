"""User-facing async Python DSL for Jenkinsfile.py pipelines."""

from __future__ import annotations

import asyncio
import inspect
import traceback
from collections.abc import AsyncIterator, Awaitable, Callable, Coroutine
from contextlib import asynccontextmanager
from typing import Any, TypeVar, overload

from pypelines.client import (
    ExecutionScope,
    get_active_client,
    get_current_scope,
    reset_current_scope,
    set_current_scope,
)
from pypelines.exceptions import (
    PipelineAbortedError,
    PipelineDefinitionError,
    StepFailedError,
)
from pypelines.models import BuildResult, ErrorInfo, PipelineSpec
from pypelines.protocol import (
    BranchEndedMessage,
    BranchEndMessage,
    BranchStartedMessage,
    BranchStartMessage,
    ParallelEndedMessage,
    ParallelEndMessage,
    ParallelStartedMessage,
    ParallelStartMessage,
    StageEndedMessage,
    StageEndMessage,
    StageStartedMessage,
    StageStartMessage,
    StepInvokeMessage,
    StepResultMessage,
    TerminalStatus,
    new_message_id,
)

T = TypeVar("T")

_REGISTERED_PIPELINES: list[PipelineSpec] = []


def reset_registry() -> None:
    """Clear registered @pipeline entrypoints (used by runner and tests)."""
    _REGISTERED_PIPELINES.clear()


def get_registered_pipelines() -> tuple[PipelineSpec, ...]:
    """Return all currently registered @pipeline entrypoints."""
    return tuple(_REGISTERED_PIPELINES)


PipelineBody = Callable[[], Coroutine[Any, Any, None]]


@overload
def pipeline(
    func: PipelineBody,
    /,
) -> PipelineBody: ...


@overload
def pipeline(
    *,
    agent: str | None = None,
) -> Callable[[PipelineBody], PipelineBody]: ...


def pipeline(
    func: PipelineBody | None = None,
    /,
    *,
    agent: str | None = None,
) -> PipelineBody | Callable[[PipelineBody], PipelineBody]:
    """Register an async function as the Jenkinsfile.py pipeline entrypoint.

    Supports both `@pipeline` and `@pipeline(agent="linux")`.
    """

    def decorator(fn: PipelineBody) -> PipelineBody:
        if not inspect.iscoroutinefunction(fn):
            raise PipelineDefinitionError(
                f"@pipeline target '{fn.__name__}' must be an async def function"
            )
        _REGISTERED_PIPELINES.append(PipelineSpec(body=fn, agent=agent, name=fn.__name__))
        return fn

    if func is not None:
        return decorator(func)
    return decorator


def _error_info_from_exception(exc: BaseException) -> ErrorInfo:
    tb = "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
    return ErrorInfo(type=type(exc).__name__, message=str(exc), traceback=tb)


@asynccontextmanager
async def stage(name: str) -> AsyncIterator[str]:
    """Execute a Jenkins pipeline stage block."""
    if not name:
        raise ValueError("Stage name must be a non-empty string")

    client = get_active_client()
    scope = get_current_scope()

    async with scope.lock:
        started = await client.request(
            StageStartMessage(
                id=new_message_id(),
                name=name,
                parent_node_id=scope.head_node_id,
                branch_id=scope.branch_id,
            ),
            StageStartedMessage,
        )
        scope.head_node_id = started.node_id

    status: TerminalStatus = "success"
    error_info: ErrorInfo | None = None
    try:
        yield started.node_id
    except (asyncio.CancelledError, PipelineAbortedError) as exc:
        status = "aborted"
        reason = client.cancel_reason or str(exc) or "Pipeline aborted"
        error_info = ErrorInfo(type="PipelineAbortedError", message=reason, traceback=None)
        raise
    except BaseException as exc:
        status = "failure"
        error_info = _error_info_from_exception(exc)
        raise
    finally:
        if not client.is_broken:
            async with scope.lock:
                ended = await asyncio.shield(
                    client.request(
                        StageEndMessage(
                            id=new_message_id(),
                            node_id=started.node_id,
                            branch_id=scope.branch_id,
                            status=status,
                            error=error_info,
                        ),
                        StageEndedMessage,
                    )
                )
                scope.head_node_id = ended.node_id


async def _invoke_step(step: str, arguments: dict[str, Any]) -> Any:
    client = get_active_client()
    scope = get_current_scope()

    async with scope.lock:
        result = await client.request(
            StepInvokeMessage(
                id=new_message_id(),
                step=step,
                arguments=arguments,
                parent_node_id=scope.head_node_id,
                branch_id=scope.branch_id,
            ),
            StepResultMessage,
        )
        scope.head_node_id = result.node_id

    if result.status == "success":
        return result.value
    if result.status == "aborted":
        reason = result.error.message if result.error is not None else "Step aborted"
        raise PipelineAbortedError(reason)

    err_type = result.error.type if result.error is not None else "StepError"
    err_msg = result.error.message if result.error is not None else "Unknown step failure"
    raise StepFailedError(step, err_msg, error_type=err_type)


async def echo(message: str) -> None:
    """Emit a message via Jenkins' native `echo` step."""
    await _invoke_step("echo", {"message": message})


async def sh(
    script: str,
    *,
    return_stdout: bool = False,
    return_status: bool = False,
) -> str | int | None:
    """Execute a shell script via Jenkins' native `sh` step."""
    if return_stdout and return_status:
        raise ValueError("return_stdout and return_status cannot both be True")
    value = await _invoke_step(
        "sh",
        {
            "script": script,
            "returnStdout": return_stdout,
            "returnStatus": return_status,
        },
    )
    if return_stdout:
        return "" if value is None else str(value)
    if return_status:
        return int(value) if value is not None else 0
    return None


async def build_job(
    job: str,
    *,
    parameters: dict[str, Any] | None = None,
    wait: bool = True,
    propagate: bool = True,
) -> BuildResult | None:
    """Trigger a downstream Jenkins job via the native `build` step."""
    if not job:
        raise ValueError("Job name must be a non-empty string")
    args: dict[str, Any] = {
        "job": job,
        "wait": wait,
        "propagate": propagate,
    }
    if parameters is not None:
        args["parameters"] = parameters

    value = await _invoke_step("build", args)
    if value is None:
        return None
    if isinstance(value, dict):
        return BuildResult(
            number=int(value["number"]),
            result=value.get("result"),
            url=value.get("url"),
            run_id=value.get("run_id"),
        )
    raise StepFailedError("build", f"Unexpected build step result payload: {value!r}")


async def parallel(
    branches: dict[str, Awaitable[T]],
    *,
    fail_fast: bool = False,
) -> dict[str, T]:
    """Run named coroutines concurrently as parallel Jenkins pipeline branches."""
    if not branches:
        raise ValueError("parallel() requires at least one branch")

    try:
        client = get_active_client()
        parent_scope = get_current_scope()
        branch_names = tuple(branches.keys())

        async with parent_scope.lock:
            p_started = await client.request(
                ParallelStartMessage(
                    id=new_message_id(),
                    parent_node_id=parent_scope.head_node_id,
                    branch_id=parent_scope.branch_id,
                    branches=branch_names,
                    fail_fast=fail_fast,
                ),
                ParallelStartedMessage,
            )
            parent_scope.head_node_id = p_started.node_id
    except BaseException:
        for awaitable in branches.values():
            if inspect.iscoroutine(awaitable):
                awaitable.close()
        raise

    async def _run_branch(branch_name: str, awaitable: Awaitable[T]) -> tuple[str, T]:
        child_branch_id = f"{parent_scope.branch_id}/{branch_name}"
        b_started = await client.request(
            BranchStartMessage(
                id=new_message_id(),
                name=branch_name,
                parent_node_id=p_started.node_id,
                branch_id=child_branch_id,
            ),
            BranchStartedMessage,
        )
        branch_scope = ExecutionScope(branch_id=child_branch_id, head_node_id=b_started.node_id)
        token = set_current_scope(branch_scope)
        b_status: TerminalStatus = "success"
        b_error: ErrorInfo | None = None
        try:
            result = await awaitable
            return branch_name, result
        except (asyncio.CancelledError, PipelineAbortedError) as exc:
            b_status = "aborted"
            reason = client.cancel_reason or str(exc) or "Branch aborted"
            b_error = ErrorInfo(type="PipelineAbortedError", message=reason, traceback=None)
            raise
        except BaseException as exc:
            b_status = "failure"
            b_error = _error_info_from_exception(exc)
            raise
        finally:
            reset_current_scope(token)
            if not client.is_broken:
                await asyncio.shield(
                    client.request(
                        BranchEndMessage(
                            id=new_message_id(),
                            node_id=b_started.node_id,
                            branch_id=child_branch_id,
                            status=b_status,
                            error=b_error,
                        ),
                        BranchEndedMessage,
                    )
                )

    tasks: dict[str, asyncio.Task[tuple[str, T]]] = {
        name: asyncio.create_task(_run_branch(name, coro), name=f"branch:{name}")
        for name, coro in branches.items()
    }

    p_status: TerminalStatus = "success"
    p_error: ErrorInfo | None = None
    results: dict[str, T] = {}

    try:
        if fail_fast:
            pending = set(tasks.values())
            while pending:
                done, pending = await asyncio.wait(pending, return_when=asyncio.FIRST_EXCEPTION)
                first_exc: BaseException | None = None
                for task in done:
                    exc = task.exception()
                    if exc is not None:
                        first_exc = exc
                        break
                    b_name, b_val = task.result()
                    results[b_name] = b_val
                if first_exc is not None:
                    for other in pending:
                        other.cancel()
                    if pending:
                        await asyncio.gather(*pending, return_exceptions=True)
                    raise first_exc
        else:
            outcomes = await asyncio.gather(*tasks.values(), return_exceptions=True)
            first_error: BaseException | None = None
            for outcome in outcomes:
                if isinstance(outcome, BaseException):
                    if first_error is None:
                        first_error = outcome
                else:
                    b_name, b_val = outcome
                    results[b_name] = b_val
            if first_error is not None:
                raise first_error
        return results
    except (asyncio.CancelledError, PipelineAbortedError) as exc:
        p_status = "aborted"
        reason = client.cancel_reason or str(exc) or "Parallel aborted"
        p_error = ErrorInfo(type="PipelineAbortedError", message=reason, traceback=None)
        for task in tasks.values():
            if not task.done():
                task.cancel()
        await asyncio.gather(*tasks.values(), return_exceptions=True)
        raise
    except BaseException as exc:
        p_status = "failure"
        p_error = _error_info_from_exception(exc)
        raise
    finally:
        if not client.is_broken:
            async with parent_scope.lock:
                p_ended = await asyncio.shield(
                    client.request(
                        ParallelEndMessage(
                            id=new_message_id(),
                            node_id=p_started.node_id,
                            branch_id=parent_scope.branch_id,
                            status=p_status,
                            error=p_error,
                        ),
                        ParallelEndedMessage,
                    )
                )
                parent_scope.head_node_id = p_ended.node_id
