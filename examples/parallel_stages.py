from pypelines import echo, parallel, pipeline, sh, stage


async def run_lint() -> str:
    async with stage("Lint"):
        out = await sh("echo lint-ok", return_stdout=True)
        assert isinstance(out, str)
        return out.strip()


async def run_tests() -> str:
    async with stage("Tests"):
        out = await sh("echo tests-ok", return_stdout=True)
        assert isinstance(out, str)
        return out.strip()


@pipeline(agent="linux")
async def main() -> None:
    results = await parallel({"lint": run_lint(), "tests": run_tests()}, fail_fast=True)
    await echo(f"Parallel results: {results}")
