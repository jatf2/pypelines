from pypelines import build_job, echo, pipeline, stage


@pipeline(agent="linux")
async def main() -> None:
    async with stage("Trigger downstream"):
        result = await build_job(
            "downstream-job",
            parameters={"ENV": "staging", "DRY_RUN": False},
            wait=True,
            propagate=True,
        )
        assert result is not None
        await echo(f"Downstream #{result.number} finished with {result.result}")
