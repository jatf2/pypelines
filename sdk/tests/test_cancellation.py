from __future__ import annotations

import asyncio

import pytest

from fake_server import FakeJenkinsServer
from pypelines import ProtocolError, sh, stage
from pypelines.models import PipelineSpec
from pypelines.protocol import (
    ExecutionCompleteMessage,
    StageEndMessage,
    StepInvokeMessage,
    StepResultMessage,
)
from pypelines.runner import execute_pipeline


async def test_server_cancel_interrupts_inflight_step_and_closes_cleanly() -> None:
    step_started = asyncio.Event()

    async def slow_step(msg: StepInvokeMessage, node_id: str) -> StepResultMessage:
        step_started.set()
        await asyncio.sleep(60)
        return StepResultMessage(id=msg.id, node_id=node_id, status="success", value=None)

    server = FakeJenkinsServer(step_handler=slow_step)
    await server.start()
    try:

        async def body() -> None:
            async with stage("Long step"):
                await sh("sleep 60")

        client = await server.connect_client()
        exec_task = asyncio.create_task(execute_pipeline(PipelineSpec(body=body), client))

        await asyncio.wait_for(step_started.wait(), timeout=5.0)
        await server.send_cancel("User clicked abort")

        status = await asyncio.wait_for(exec_task, timeout=5.0)
        assert status == "aborted"

        stage_ends = [m for m in server.received if isinstance(m, StageEndMessage)]
        completes = [m for m in server.received if isinstance(m, ExecutionCompleteMessage)]
        assert len(stage_ends) == 1
        assert stage_ends[0].status == "aborted"
        assert len(completes) == 1
        assert completes[0].status == "aborted"
        assert completes[0].error is not None
        assert "User clicked abort" in completes[0].error.message
    finally:
        await server.stop()


async def test_corrupt_server_frame_raises_protocol_error() -> None:
    step_started = asyncio.Event()

    async def hanging_step(msg: StepInvokeMessage, node_id: str) -> StepResultMessage:
        step_started.set()
        await asyncio.sleep(60)
        return StepResultMessage(id=msg.id, node_id=node_id, status="success", value=None)

    server = FakeJenkinsServer(step_handler=hanging_step)
    await server.start()
    try:

        async def body() -> None:
            await sh("echo hi")

        client = await server.connect_client()
        exec_task = asyncio.create_task(execute_pipeline(PipelineSpec(body=body), client))

        await asyncio.wait_for(step_started.wait(), timeout=5.0)
        await server.send_raw(b"{not-json\n")

        with pytest.raises(ProtocolError):
            await asyncio.wait_for(exec_task, timeout=5.0)
    finally:
        await server.stop()


async def test_unexpected_eof_raises_protocol_error() -> None:
    step_started = asyncio.Event()

    async def hanging_step(msg: StepInvokeMessage, node_id: str) -> StepResultMessage:
        step_started.set()
        await asyncio.sleep(60)
        return StepResultMessage(id=msg.id, node_id=node_id, status="success", value=None)

    server = FakeJenkinsServer(step_handler=hanging_step)
    await server.start()
    try:

        async def body() -> None:
            await sh("echo hi")

        client = await server.connect_client()
        exec_task = asyncio.create_task(execute_pipeline(PipelineSpec(body=body), client))

        await asyncio.wait_for(step_started.wait(), timeout=5.0)
        await server.force_disconnect()

        with pytest.raises(ProtocolError):
            await asyncio.wait_for(exec_task, timeout=5.0)
    finally:
        await server.stop()
