"""CLI runner entrypoint for executing Jenkinsfile.py with OS-level FD isolation."""

from __future__ import annotations

import argparse
import asyncio
import os
import platform
import runpy
import sys
import traceback
from pathlib import Path

from pypelines import __version__
from pypelines.client import (
    ExecutionScope,
    ProtocolClient,
    reset_active_client,
    reset_current_scope,
    set_active_client,
    set_current_scope,
)
from pypelines.dsl import get_registered_pipelines, reset_registry
from pypelines.exceptions import (
    PipelineAbortedError,
    PipelineDefinitionError,
    ProtocolError,
)
from pypelines.models import ErrorInfo, PipelineSpec
from pypelines.protocol import (
    DEFAULT_MAX_FRAME_BYTES,
    ExecutionCompleteMessage,
    HelloAckMessage,
    HelloMessage,
    TerminalStatus,
    new_message_id,
)


def isolate_stdio() -> tuple[int, int]:
    """Isolate stdin/stdout for exclusive NDJSON RPC traffic at the OS FD level.

    Duplicates fd 0 and fd 1 to private descriptors and redirects fd 1 -> fd 2
    so Python print(), child subprocesses, and C extensions writing to fd 1
    stream to stderr (Jenkins build console) without corrupting NDJSON frames.
    """
    sys.stdout.flush()
    sys.stderr.flush()
    proto_in_fd = os.dup(0)
    proto_out_fd = os.dup(1)
    os.dup2(2, 1)
    sys.stdout = sys.stderr
    return proto_in_fd, proto_out_fd


def load_pipeline_script(script_path: str | Path) -> PipelineSpec:
    """Load a Jenkinsfile.py script and return its single @pipeline entrypoint."""
    path = Path(script_path).resolve()
    if not path.is_file():
        raise PipelineDefinitionError(f"Pipeline script not found: {path}")

    reset_registry()
    for candidate_dir in (str(path.parent), os.getcwd()):
        if candidate_dir not in sys.path:
            sys.path.insert(0, candidate_dir)
    runpy.run_path(str(path), run_name="__main__")
    specs = get_registered_pipelines()
    if len(specs) == 0:
        raise PipelineDefinitionError(
            f"No @pipeline entrypoint registered in {path.name}. "
            "Decorate an async function with @pipeline."
        )
    if len(specs) > 1:
        names = ", ".join(spec.name for spec in specs)
        raise PipelineDefinitionError(
            f"Multiple @pipeline entrypoints registered in {path.name}: {names}. "
            "Expected exactly one."
        )
    return specs[0]


async def execute_pipeline(spec: PipelineSpec, client: ProtocolClient) -> TerminalStatus:
    """Run the full RPC lifecycle for a loaded PipelineSpec."""
    await client.start()
    client_token = set_active_client(client)
    scope_token = None

    status: TerminalStatus = "success"
    error_info: ErrorInfo | None = None

    try:
        ack = await client.request(
            HelloMessage(
                id=new_message_id(),
                sdk_version=__version__,
                python_version=platform.python_version(),
            ),
            HelloAckMessage,
        )
        scope_token = set_current_scope(
            ExecutionScope(branch_id="main", head_node_id=ack.root_node_id)
        )
        _warn_if_agent_mismatch(spec.agent)

        main_task = asyncio.create_task(spec.body(), name=f"pipeline:{spec.name}")
        client.set_main_task(main_task)
        try:
            await main_task
        except (asyncio.CancelledError, PipelineAbortedError) as exc:
            if client.is_broken:
                raise ProtocolError("Protocol connection lost during pipeline execution") from exc
            status = "aborted"
            reason = client.cancel_reason or str(exc) or "Pipeline aborted"
            error_info = ErrorInfo(type="PipelineAbortedError", message=reason, traceback=None)
        except BaseException as exc:
            status = "failure"
            tb = "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
            error_info = ErrorInfo(type=type(exc).__name__, message=str(exc), traceback=tb)
        finally:
            client.set_main_task(None)

        if not client.is_broken:
            await client.send_notification(
                ExecutionCompleteMessage(
                    id=new_message_id(),
                    status=status,
                    error=error_info,
                )
            )
        return status
    finally:
        if scope_token is not None:
            reset_current_scope(scope_token)
        reset_active_client(client_token)
        await client.close()


def _warn_if_agent_mismatch(declared_agent: str | None) -> None:
    if not declared_agent:
        return
    node_labels_raw = os.environ.get("NODE_LABELS")
    if node_labels_raw is None:
        return
    labels = set(node_labels_raw.split())
    node_name = os.environ.get("NODE_NAME", "")
    if node_name:
        labels.add(node_name)
    if declared_agent not in labels:
        print(
            f"[pypelines] Warning: @pipeline(agent={declared_agent!r}) does not match "
            f"assigned Jenkins node labels ({node_labels_raw!r}). In v1, node selection is "
            "controlled by the Jenkins job 'agentLabel' setting.",
            file=sys.stderr,
            flush=True,
        )


async def _run_from_fds(
    script_path: str,
    proto_in_fd: int,
    proto_out_fd: int,
    *,
    max_frame_bytes: int,
) -> int:
    client = await ProtocolClient.from_fds(
        proto_in_fd, proto_out_fd, max_frame_bytes=max_frame_bytes
    )
    try:
        spec = load_pipeline_script(script_path)
    except BaseException as exc:
        tb = "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
        await client.start()
        try:
            await client.request(
                HelloMessage(
                    id=new_message_id(),
                    sdk_version=__version__,
                    python_version=platform.python_version(),
                ),
                HelloAckMessage,
            )
            await client.send_notification(
                ExecutionCompleteMessage(
                    id=new_message_id(),
                    status="failure",
                    error=ErrorInfo(type=type(exc).__name__, message=str(exc), traceback=tb),
                )
            )
        finally:
            await client.close()
        return 1

    status = await execute_pipeline(spec, client)
    return 0 if status == "success" else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="python3 -m pypelines.runner",
        description="Execute a Jenkinsfile.py pipeline over NDJSON RPC.",
    )
    parser.add_argument("script", help="Path to the Python pipeline script (e.g. Jenkinsfile.py)")
    parser.add_argument(
        "--max-frame-bytes",
        type=int,
        default=DEFAULT_MAX_FRAME_BYTES,
        help="Maximum NDJSON frame size in bytes (default: 1 MiB)",
    )
    args = parser.parse_args(argv)

    proto_in_fd, proto_out_fd = isolate_stdio()
    try:
        return asyncio.run(
            _run_from_fds(
                args.script,
                proto_in_fd,
                proto_out_fd,
                max_frame_bytes=args.max_frame_bytes,
            )
        )
    except ProtocolError as exc:
        print(f"[pypelines] Protocol error: {exc}", file=sys.stderr, flush=True)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
