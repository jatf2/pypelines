"""In-memory fake Jenkins RPC server for SDK integration tests."""

from __future__ import annotations

import asyncio
import contextlib
import json
from collections.abc import Awaitable, Callable
from pathlib import Path
from typing import Any

from jsonschema import Draft202012Validator

from pypelines.client import ProtocolClient
from pypelines.protocol import (
    BranchEndedMessage,
    BranchEndMessage,
    BranchStartedMessage,
    BranchStartMessage,
    CancelMessage,
    ExecutionCompleteMessage,
    HelloAckMessage,
    HelloMessage,
    ParallelEndedMessage,
    ParallelEndMessage,
    ParallelStartedMessage,
    ParallelStartMessage,
    ProtocolMessage,
    ServerMessage,
    StageEndedMessage,
    StageEndMessage,
    StageStartedMessage,
    StageStartMessage,
    StepInvokeMessage,
    StepResultMessage,
    decode_message,
    encode_message,
    new_message_id,
)

REPO_ROOT = Path(__file__).resolve().parents[2]
SCHEMA_PATH = REPO_ROOT / "protocol" / "v1" / "schema.json"


def load_v1_validator() -> Draft202012Validator:
    schema = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    return Draft202012Validator(schema)


StepHandler = Callable[[StepInvokeMessage, str], Awaitable[StepResultMessage]]


class FakeJenkinsServer:
    """Async TCP loopback server speaking protocol v1 and validating every frame."""

    def __init__(self, *, step_handler: StepHandler | None = None) -> None:
        self._validator = load_v1_validator()
        self._step_handler = step_handler
        self._next_node_id = 2
        self._server: asyncio.Server | None = None
        self._writer: asyncio.StreamWriter | None = None
        self._port = 0
        self.received: list[ProtocolMessage] = []
        self.client_connected = asyncio.Event()
        self.execution_completed = asyncio.Event()

    def _alloc_node(self) -> str:
        node_id = str(self._next_node_id)
        self._next_node_id += 1
        return node_id

    async def start(self) -> int:
        self._server = await asyncio.start_server(self._handle_client, "127.0.0.1", 0)
        sock = self._server.sockets[0]
        self._port = int(sock.getsockname()[1])
        return self._port

    async def connect_client(self, *, max_frame_bytes: int = 1_048_576) -> ProtocolClient:
        reader, writer = await asyncio.open_connection("127.0.0.1", self._port)
        return ProtocolClient(reader, writer, max_frame_bytes=max_frame_bytes)

    async def send_cancel(self, reason: str = "User aborted build") -> None:
        assert self._writer is not None
        await self._send(CancelMessage(id=new_message_id(), reason=reason))

    async def send_raw(self, raw: bytes) -> None:
        assert self._writer is not None
        self._writer.write(raw)
        await self._writer.drain()

    async def force_disconnect(self) -> None:
        if self._writer is not None:
            self._writer.close()
            await self._writer.wait_closed()

    async def stop(self) -> None:
        if self._writer is not None:
            self._writer.close()
            with contextlib.suppress(Exception):
                await self._writer.wait_closed()
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()

    async def _send(self, msg: ServerMessage) -> None:
        self._validator.validate(msg.to_dict())
        assert self._writer is not None
        self._writer.write(encode_message(msg))
        await self._writer.drain()

    async def _handle_client(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
    ) -> None:
        self._writer = writer
        self.client_connected.set()
        tasks: list[asyncio.Task[None]] = []
        try:
            while True:
                line = await reader.readline()
                if not line:
                    break
                raw_dict: dict[str, Any] = json.loads(line.decode("utf-8"))
                self._validator.validate(raw_dict)
                msg = decode_message(line)
                self.received.append(msg)

                if isinstance(msg, HelloMessage):
                    await self._send(
                        HelloAckMessage(
                            id=msg.id,
                            root_node_id=self._alloc_node(),
                            capabilities=("stage", "echo", "sh", "build", "parallel"),
                        )
                    )
                elif isinstance(msg, StageStartMessage):
                    await self._send(StageStartedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, StageEndMessage):
                    await self._send(StageEndedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, ParallelStartMessage):
                    await self._send(ParallelStartedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, BranchStartMessage):
                    await self._send(BranchStartedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, BranchEndMessage):
                    await self._send(BranchEndedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, ParallelEndMessage):
                    await self._send(ParallelEndedMessage(id=msg.id, node_id=self._alloc_node()))
                elif isinstance(msg, StepInvokeMessage):
                    node_id = self._alloc_node()
                    tasks.append(asyncio.create_task(self._dispatch_step(msg, node_id)))
                elif isinstance(msg, ExecutionCompleteMessage):
                    self.execution_completed.set()
        except (ConnectionResetError, BrokenPipeError):
            pass
        finally:
            for t in tasks:
                if not t.done():
                    t.cancel()
            if tasks:
                await asyncio.gather(*tasks, return_exceptions=True)

    async def _dispatch_step(self, msg: StepInvokeMessage, node_id: str) -> None:
        if self._step_handler is not None:
            result = await self._step_handler(msg, node_id)
        else:
            value: Any = None
            if msg.step == "sh" and msg.arguments.get("returnStdout"):
                value = f"stdout:{msg.arguments['script']}\n"
            elif msg.step == "sh" and msg.arguments.get("returnStatus"):
                value = 0
            elif msg.step == "build":
                value = {
                    "number": 42,
                    "result": "SUCCESS",
                    "url": "http://jenkins/job/downstream/42/",
                    "run_id": "downstream#42",
                }
            result = StepResultMessage(
                id=msg.id,
                node_id=node_id,
                status="success",
                value=value,
                error=None,
            )
        with contextlib.suppress(ConnectionResetError, BrokenPipeError):
            await self._send(result)
