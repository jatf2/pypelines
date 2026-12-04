from pypelines import echo, pipeline, sh, stage


def greeting(target: str) -> str:
    return f"Hello from Python, {target}!"


@pipeline(agent="linux")
async def main() -> None:
    async with stage("First stage"):
        for idx in range(2):
            await echo(greeting(f"step-{idx}"))

    async with stage("Second stage"):
        output = await sh("uname -a", return_stdout=True)
        assert isinstance(output, str)
        await echo(f"Running on: {output.strip()}")
