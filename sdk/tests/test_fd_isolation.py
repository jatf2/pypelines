from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path

from fake_server import load_v1_validator
from pypelines.protocol import (
    ExecutionCompleteMessage,
    HelloAckMessage,
    HelloMessage,
    StageEndedMessage,
    StageEndMessage,
    StageStartedMessage,
    StageStartMessage,
    StepInvokeMessage,
    StepResultMessage,
    decode_message,
    encode_message,
)


async def test_runner_isolates_fd1_from_print_os_write_and_child_subprocesses(
    tmp_path: Path,
) -> None:
    """Verify print(), raw os.write(1, ...), and subprocess stdout go to stderr, not NDJSON."""
    script = tmp_path / "noisy_pipeline.py"
    script.write_text(
        "import os, subprocess, sys\n"
        "from pypelines import echo, pipeline, stage\n"
        "\n"
        "@pipeline(agent='linux')\n"
        "async def main() -> None:\n"
        "    print('python-print-noise')\n"
        "    os.write(1, b'raw-fd1-noise\\n')\n"
        "    subprocess.run(\n"
        "        [sys.executable, '-c', \"print('child-subprocess-noise')\"],\n"
        "        check=True,\n"
        "    )\n"
        "    async with stage('Noisy stage'):\n"
        "        await echo('clean rpc')\n",
        encoding="utf-8",
    )

    proc = await asyncio.create_subprocess_exec(
        sys.executable,
        "-m",
        "pypelines.runner",
        str(script),
        stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    assert proc.stdin is not None
    assert proc.stdout is not None
    assert proc.stderr is not None

    validator = load_v1_validator()
    seen_types: list[str] = []
    node_seq = 2

    def alloc() -> str:
        nonlocal node_seq
        val = str(node_seq)
        node_seq += 1
        return val

    while True:
        raw_line = await asyncio.wait_for(proc.stdout.readline(), timeout=10.0)
        if not raw_line:
            break
        raw_dict = json.loads(raw_line.decode("utf-8"))
        validator.validate(raw_dict)
        msg = decode_message(raw_line)
        seen_types.append(msg.type)

        if isinstance(msg, HelloMessage):
            reply = encode_message(
                HelloAckMessage(
                    id=msg.id,
                    root_node_id=alloc(),
                    capabilities=("stage", "echo", "sh"),
                )
            )
            proc.stdin.write(reply)
            await proc.stdin.drain()
        elif isinstance(msg, StageStartMessage):
            proc.stdin.write(encode_message(StageStartedMessage(id=msg.id, node_id=alloc())))
            await proc.stdin.drain()
        elif isinstance(msg, StepInvokeMessage):
            proc.stdin.write(
                encode_message(
                    StepResultMessage(id=msg.id, node_id=alloc(), status="success", value=None)
                )
            )
            await proc.stdin.drain()
        elif isinstance(msg, StageEndMessage):
            proc.stdin.write(encode_message(StageEndedMessage(id=msg.id, node_id=alloc())))
            await proc.stdin.drain()
        elif isinstance(msg, ExecutionCompleteMessage):
            assert msg.status == "success"
            break

    proc.stdin.close()
    stderr_bytes = await asyncio.wait_for(proc.stderr.read(), timeout=10.0)
    exit_code = await asyncio.wait_for(proc.wait(), timeout=10.0)
    stderr_text = stderr_bytes.decode("utf-8")

    assert exit_code == 0
    assert seen_types == [
        "hello",
        "stage_start",
        "step_invoke",
        "stage_end",
        "execution_complete",
    ]
    assert "python-print-noise" in stderr_text
    assert "raw-fd1-noise" in stderr_text
    assert "child-subprocess-noise" in stderr_text
