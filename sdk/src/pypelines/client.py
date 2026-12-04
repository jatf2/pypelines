"""Asyncio NDJSON RPC client and execution context tracking."""

from __future__ import annotations

import asyncio
import contextlib
import contextvars
import os
import sys
from dataclasses import dataclass, field
from typing import TypeVar

from pypelines.exceptions import PipelineAbortedError, ProtocolError
from pypelines.protocol import (
    DEFAULT_MAX_FRAME_BYTES,
    CancelMessage,
    ClientMessage,
    ServerMessage,
    decode_message,
    encode_message,
)

TResponse = TypeVar("TResponse", bound=ServerMessage)


@dataclass(slots=True)
class ExecutionScope:
    """Mutable per-branch pointer to the latest FlowNode ID in Jenkins."""

    branch_id: str
    head_node_id: str
    lock: asyncio.Lock = field(default_factory=asyncio.Lock)


_CURRENT_CLIENT: contextvars.ContextVar[ProtocolClient | None] = contextvars.ContextVar(
    "pypelines_current_client", default=None
)
_CURRENT_SCOPE: contextvars.ContextVar[ExecutionScope | None] = contextvars.ContextVar(
    "pypelines_current_scope", default=None
)


def get_active_client() -> ProtocolClient:
    """Return the active ProtocolClient or raise RuntimeError if outside a pipeline."""
    client = _CURRENT_CLIENT.get()
    if client is None:
        raise RuntimeError("No active Pypelines session. Are you running outside @pipeline?")
    return client


def get_current_scope() -> ExecutionScope:
    """Return the active branch ExecutionScope."""
    scope = _CURRENT_SCOPE.get()
    if scope is None:
        raise RuntimeError("No active Pypelines execution scope.")
    return scope


def set_active_client(client: ProtocolClient | None) -> contextvars.Token[ProtocolClient | None]:
    return _CURRENT_CLIENT.set(client)


def reset_active_client(token: contextvars.Token[ProtocolClient | None]) -> None:
    _CURRENT_CLIENT.reset(token)


def set_current_scope(scope: ExecutionScope | None) -> contextvars.Token[ExecutionScope | None]:
    return _CURRENT_SCOPE.set(scope)


def reset_current_scope(token: contextvars.Token[ExecutionScope | None]) -> None:
    _CURRENT_SCOPE.reset(token)


class _PipeWriteProtocol(asyncio.Protocol):
    """Minimal asyncio write protocol for raw OS pipe file descriptors."""

    def __init__(self, loop: asyncio.AbstractEventLoop) -> None:
        self._loop = loop
        self._paused = False
        self._drain_waiter: asyncio.Future[None] | None = None
        self._connection_lost = False

    def pause_writing(self) -> None:
        self._paused = True

    def resume_writing(self) -> None:
        self._paused = False
        waiter = self._drain_waiter
        if waiter is not None:
            self._drain_waiter = None
            if not waiter.done():
                waiter.set_result(None)

    def connection_lost(self, exc: Exception | None) -> None:
        self._connection_lost = True
        waiter = self._drain_waiter
        if waiter is not None:
            self._drain_waiter = None
            if not waiter.done():
                if exc is not None:
                    waiter.set_exception(exc)
                else:
                    waiter.set_result(None)

    async def _drain_helper(self) -> None:
        if self._connection_lost:
            raise ConnectionResetError("Protocol output pipe closed")
        if not self._paused:
            return
        waiter = self._loop.create_future()
        self._drain_waiter = waiter
        await waiter


class ProtocolClient:
    """Bidirectional NDJSON RPC client supporting concurrent multiplexed requests."""

    def __init__(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        *,
        max_frame_bytes: int = DEFAULT_MAX_FRAME_BYTES,
    ) -> None:
        self._reader = reader
        self._writer = writer
        self._max_frame_bytes = max_frame_bytes
        self._write_lock = asyncio.Lock()
        self._pending: dict[str, asyncio.Future[ServerMessage]] = {}
        self._reader_task: asyncio.Task[None] | None = None
        self._main_task: asyncio.Task[None] | None = None
        self._cancel_reason: str | None = None
        self._fatal_error: BaseException | None = None
        self._closed = False

    @classmethod
    async def from_fds(
        cls,
        in_fd: int,
        out_fd: int,
        *,
        max_frame_bytes: int = DEFAULT_MAX_FRAME_BYTES,
    ) -> ProtocolClient:
        """Create a ProtocolClient bound directly to raw POSIX file descriptors."""
        loop = asyncio.get_running_loop()
        reader = asyncio.StreamReader(limit=max_frame_bytes + 1)
        read_protocol = asyncio.StreamReaderProtocol(reader)
        in_file = os.fdopen(in_fd, "rb", buffering=0)
        await loop.connect_read_pipe(lambda: read_protocol, in_file)

        out_file = os.fdopen(out_fd, "wb", buffering=0)
        write_protocol = _PipeWriteProtocol(loop)
        write_transport, _ = await loop.connect_write_pipe(lambda: write_protocol, out_file)
        writer = asyncio.StreamWriter(write_transport, write_protocol, reader, loop)
        return cls(reader, writer, max_frame_bytes=max_frame_bytes)

    @property
    def cancel_reason(self) -> str | None:
        return self._cancel_reason

    @property
    def is_broken(self) -> bool:
        return self._fatal_error is not None or self._closed

    def set_main_task(self, task: asyncio.Task[None] | None) -> None:
        self._main_task = task

    async def start(self) -> None:
        """Start the background frame reader loop."""
        if self._reader_task is None:
            self._reader_task = asyncio.create_task(self._read_loop(), name="pypelines-rpc-reader")

    async def close(self) -> None:
        """Close the transport and cancel the background reader."""
        self._closed = True
        if self._reader_task is not None and not self._reader_task.done():
            self._reader_task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self._reader_task
        self._reader_task = None
        with contextlib.suppress(Exception):
            self._writer.close()
            await self._writer.wait_closed()

    async def send_notification(self, message: ClientMessage) -> None:
        """Send a one-way message without waiting for a response."""
        if self._fatal_error is not None:
            raise ProtocolError(f"Protocol channel failed: {self._fatal_error}")
        frame = encode_message(message, max_frame_bytes=self._max_frame_bytes)
        async with self._write_lock:
            with contextlib.suppress(Exception):
                sys.stderr.flush()
            try:
                self._writer.write(frame)
                await self._writer.drain()
            except OSError as exc:
                err = ProtocolError(f"Failed to write protocol frame: {exc}")
                self._fail_all(err)
                raise err from exc

    async def request(
        self,
        message: ClientMessage,
        expected_type: type[TResponse],
    ) -> TResponse:
        """Send a correlated RPC request and await the matching response."""
        if self._fatal_error is not None:
            raise ProtocolError(f"Protocol channel failed: {self._fatal_error}")

        loop = asyncio.get_running_loop()
        future: asyncio.Future[ServerMessage] = loop.create_future()
        self._pending[message.id] = future

        try:
            await self.send_notification(message)
            response = await future
        finally:
            self._pending.pop(message.id, None)

        if not isinstance(response, expected_type):
            raise ProtocolError(
                f"Expected '{expected_type.__name__}' for id={message.id}, "
                f"got '{type(response).__name__}'"
            )
        return response

    async def _read_loop(self) -> None:
        try:
            while True:
                try:
                    raw_line = await self._reader.readline()
                except ValueError as exc:
                    raise ProtocolError(
                        f"Incoming frame exceeded limit ({self._max_frame_bytes} bytes)"
                    ) from exc

                if not raw_line:
                    if not self._closed:
                        self._fail_all(ProtocolError("Unexpected EOF on protocol input stream"))
                    return

                msg = decode_message(raw_line, max_frame_bytes=self._max_frame_bytes)
                if isinstance(msg, CancelMessage):
                    self._handle_cancel(msg)
                    continue

                if isinstance(msg, ServerMessage):
                    future = self._pending.get(msg.id)
                    if future is not None and not future.done():
                        future.set_result(msg)
                    continue

                raise ProtocolError(f"Unexpected client-bound message type: {msg.type!r}")
        except asyncio.CancelledError:
            return
        except ProtocolError as exc:
            self._fail_all(exc)
        except Exception as exc:
            self._fail_all(ProtocolError(f"Protocol reader failed: {exc}"))

    def _handle_cancel(self, msg: CancelMessage) -> None:
        self._cancel_reason = msg.reason or "Pipeline aborted"
        abort_err = PipelineAbortedError(self._cancel_reason)
        had_pending = False
        for future in list(self._pending.values()):
            if not future.done():
                future.set_exception(abort_err)
                had_pending = True
        if not had_pending and self._main_task is not None and not self._main_task.done():
            self._main_task.cancel(self._cancel_reason)

    def _fail_all(self, error: BaseException) -> None:
        if self._fatal_error is None:
            self._fatal_error = error
        for future in list(self._pending.values()):
            if not future.done():
                future.set_exception(error)
        if self._main_task is not None and not self._main_task.done():
            self._main_task.cancel()
