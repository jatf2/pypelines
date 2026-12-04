from __future__ import annotations

import asyncio
from pathlib import Path

import pytest

from fake_server import FakeJenkinsServer
from pypelines import (
    BuildResult,
    PipelineDefinitionError,
    StepFailedError,
    build_job,
    echo,
    parallel,
    pipeline,
    sh,
    stage,
)
from pypelines.dsl import reset_registry
from pypelines.models import ErrorInfo, PipelineSpec
from pypelines.protocol import (
    BranchEndMessage,
    BranchStartMessage,
    ExecutionCompleteMessage,
    ParallelEndMessage,
    ParallelStartMessage,
    StageEndMessage,
    StageStartMessage,
    StepInvokeMessage,
    StepResultMessage,
)
from pypelines.runner import execute_pipeline, load_pipeline_script


async def test_milestone1_full_flow() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:
        captured: list[str] = []

        async def body() -> None:
            async with stage("First stage"):
                for idx in range(2):
                    await echo(f"Hello {idx}")
            async with stage("Second stage"):
                out = await sh("uname -a", return_stdout=True)
                assert isinstance(out, str)
                captured.append(out.strip())
                code = await sh("true", return_status=True)
                assert code == 0

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body, agent="linux"), client)

        assert status == "success"
        assert captured == ["stdout:uname -a"]

        stage_starts = [m for m in server.received if isinstance(m, StageStartMessage)]
        stage_ends = [m for m in server.received if isinstance(m, StageEndMessage)]
        steps = [m for m in server.received if isinstance(m, StepInvokeMessage)]
        completes = [m for m in server.received if isinstance(m, ExecutionCompleteMessage)]

        assert [s.name for s in stage_starts] == ["First stage", "Second stage"]
        assert stage_starts[0].parent_node_id == "2"
        # Second stage must chain after first stage's StageEnded node
        assert stage_starts[1].parent_node_id != stage_starts[0].parent_node_id
        assert all(e.status == "success" for e in stage_ends)
        assert [s.step for s in steps] == ["echo", "echo", "sh", "sh"]
        assert steps[2].arguments == {
            "script": "uname -a",
            "returnStdout": True,
            "returnStatus": False,
        }
        assert len(completes) == 1
        assert completes[0].status == "success"
        assert completes[0].error is None
    finally:
        await server.stop()


async def test_exception_inside_stage_marks_stage_and_execution_failed() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:

        async def body() -> None:
            async with stage("Failing stage"):
                await echo("before boom")
                raise RuntimeError("boom")

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)

        assert status == "failure"
        stage_ends = [m for m in server.received if isinstance(m, StageEndMessage)]
        completes = [m for m in server.received if isinstance(m, ExecutionCompleteMessage)]

        assert len(stage_ends) == 1
        assert stage_ends[0].status == "failure"
        assert stage_ends[0].error is not None
        assert stage_ends[0].error.type == "RuntimeError"
        assert stage_ends[0].error.message == "boom"

        assert len(completes) == 1
        assert completes[0].status == "failure"
        assert completes[0].error is not None
        assert "RuntimeError: boom" in (completes[0].error.traceback or "")
    finally:
        await server.stop()


async def test_step_error_raises_step_failed_error() -> None:
    async def failing_step(msg: StepInvokeMessage, node_id: str) -> StepResultMessage:
        return StepResultMessage(
            id=msg.id,
            node_id=node_id,
            status="error",
            value=None,
            error=ErrorInfo(type="hudson.AbortException", message="exit code 1"),
        )

    server = FakeJenkinsServer(step_handler=failing_step)
    await server.start()
    try:
        caught: list[StepFailedError] = []

        async def body() -> None:
            async with stage("Build"):
                try:
                    await sh("exit 1")
                except StepFailedError as exc:
                    caught.append(exc)

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)

        assert status == "success"
        assert len(caught) == 1
        assert caught[0].step == "sh"
        assert caught[0].error_type == "hudson.AbortException"
        assert caught[0].detail == "exit code 1"
    finally:
        await server.stop()


async def test_build_job_returns_typed_build_result() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:
        results: list[BuildResult | None] = []

        async def body() -> None:
            res = await build_job("downstream", parameters={"ENV": "staging"})
            results.append(res)

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)

        assert status == "success"
        assert results == [
            BuildResult(
                number=42,
                result="SUCCESS",
                url="http://jenkins/job/downstream/42/",
                run_id="downstream#42",
            )
        ]
    finally:
        await server.stop()


async def test_parallel_branches_and_fail_fast() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:
        branch_outputs: dict[str, str] = {}

        async def branch_a() -> str:
            await echo("from a")
            return "A"

        async def branch_b() -> str:
            await echo("from b")
            return "B"

        async def body() -> None:
            nonlocal branch_outputs
            branch_outputs = await parallel({"a": branch_a(), "b": branch_b()})

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)

        assert status == "success"
        assert branch_outputs == {"a": "A", "b": "B"}

        p_starts = [m for m in server.received if isinstance(m, ParallelStartMessage)]
        b_starts = [m for m in server.received if isinstance(m, BranchStartMessage)]
        b_ends = [m for m in server.received if isinstance(m, BranchEndMessage)]
        p_ends = [m for m in server.received if isinstance(m, ParallelEndMessage)]
        steps = [m for m in server.received if isinstance(m, StepInvokeMessage)]

        assert len(p_starts) == 1
        assert len(p_ends) == 1
        assert {b.name for b in b_starts} == {"a", "b"}
        assert {b.branch_id for b in b_starts} == {"main/a", "main/b"}
        assert all(b.status == "success" for b in b_ends)
        # Each branch's step ran under its own isolated branch_id
        assert {s.branch_id for s in steps} == {"main/a", "main/b"}
    finally:
        await server.stop()


async def test_parallel_fail_fast_cancels_sibling_branch() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:
        slow_cancelled = False

        async def fast_fail() -> None:
            await asyncio.sleep(0.02)
            raise ValueError("fast failure")

        async def slow_branch() -> None:
            nonlocal slow_cancelled
            try:
                await asyncio.sleep(10)
            except asyncio.CancelledError:
                slow_cancelled = True
                raise

        async def body() -> None:
            await parallel({"fast": fast_fail(), "slow": slow_branch()}, fail_fast=True)

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)

        assert status == "failure"
        assert slow_cancelled is True
    finally:
        await server.stop()


def test_decorator_validation_and_script_loading(tmp_path: Path) -> None:
    reset_registry()
    with pytest.raises(PipelineDefinitionError, match="async def"):

        @pipeline  # type: ignore[arg-type]
        def not_async() -> None:
            pass

    empty_script = tmp_path / "empty.py"
    empty_script.write_text("x = 1\n", encoding="utf-8")
    with pytest.raises(PipelineDefinitionError, match="No @pipeline"):
        load_pipeline_script(empty_script)

    dup_script = tmp_path / "dup.py"
    dup_script.write_text(
        "from pypelines import pipeline\n"
        "@pipeline\nasync def a(): pass\n"
        "@pipeline(agent='linux')\nasync def b(): pass\n",
        encoding="utf-8",
    )
    with pytest.raises(PipelineDefinitionError, match="Multiple @pipeline"):
        load_pipeline_script(dup_script)

    valid_script = tmp_path / "Jenkinsfile.py"
    valid_script.write_text(
        "from pypelines import pipeline\n@pipeline(agent='linux')\nasync def main(): pass\n",
        encoding="utf-8",
    )
    spec = load_pipeline_script(valid_script)
    assert spec.agent == "linux"
    assert spec.name == "main"


async def test_sh_rejects_conflicting_return_flags() -> None:
    with pytest.raises(ValueError, match="cannot both be True"):
        await sh("echo hi", return_stdout=True, return_status=True)


async def test_asyncio_gather_within_same_branch_chains_parent_node_ids() -> None:
    server = FakeJenkinsServer()
    await server.start()
    try:

        async def body() -> None:
            async with stage("Gather stage"):
                await asyncio.gather(echo("one"), echo("two"), echo("three"))

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body), client)
        assert status == "success"

        steps = [m for m in server.received if isinstance(m, StepInvokeMessage)]
        assert len(steps) == 3
        parent_ids = [s.parent_node_id for s in steps]
        assert len(set(parent_ids)) == 3, "Same-branch steps must chain distinct parent_node_ids"
    finally:
        await server.stop()


def test_load_pipeline_script_supports_sibling_module_imports(tmp_path: Path) -> None:
    subdir = tmp_path / "ci"
    subdir.mkdir()
    (subdir / "local_ci_helper.py").write_text("AGENT_NAME = 'linux'\n", encoding="utf-8")
    script = subdir / "Jenkinsfile.py"
    script.write_text(
        "from local_ci_helper import AGENT_NAME\n"
        "from pypelines import pipeline\n"
        "@pipeline(agent=AGENT_NAME)\n"
        "async def main() -> None:\n"
        "    pass\n",
        encoding="utf-8",
    )
    spec = load_pipeline_script(script)
    assert spec.agent == "linux"


async def test_parallel_closes_coroutines_when_invoked_outside_session() -> None:
    import warnings

    async def dummy() -> int:
        return 1

    with warnings.catch_warnings(record=True) as caught:
        warnings.simplefilter("always")
        with pytest.raises(RuntimeError, match="No active Pypelines session"):
            await parallel({"a": dummy(), "b": dummy()})
    unawaited = [w for w in caught if issubclass(w.category, RuntimeWarning)]
    assert unawaited == []


async def test_agent_label_mismatch_emits_warning(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    monkeypatch.setenv("NODE_LABELS", "linux docker")
    monkeypatch.setenv("NODE_NAME", "agent-1")

    server = FakeJenkinsServer()
    await server.start()
    try:

        async def body() -> None:
            await echo("hello")

        client = await server.connect_client()
        status = await execute_pipeline(PipelineSpec(body=body, agent="gpu"), client)
        assert status == "success"
        captured = capsys.readouterr()
        assert "Warning: @pipeline(agent='gpu') does not match" in captured.err
    finally:
        await server.stop()
