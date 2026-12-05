# Contributing to `pypelines`

Thank you for your interest in contributing! All code, documentation, issues, and pull requests are in **English**.

## Development Environment

This repository provides a hermetic Docker-based toolchain (`dev/Dockerfile.dev`) and a `.devcontainer/devcontainer.json` configuration so every contributor works with identical Java, Maven, Python, and `uv` versions.

```bash
make check          # Full lint, typecheck, contract, unit, and JenkinsRule verification
make format         # Auto-format Python (ruff) and Java (Spotless)
make test-sdk       # Run Python SDK tests
make test-plugin    # Run Jenkins plugin tests
make shell          # Interactive shell inside the dev container
```

## Coding & Quality Standards

- **Commits:** Follow [Conventional Commits](https://www.conventionalcommits.org/) (e.g. `feat(sdk): add stage context manager`, `fix(plugin): flush NDJSON frames`).
- **Python (`sdk/`):** Zero external runtime dependencies (stdlib only). Managed with `uv`. Must pass `ruff check`, `ruff format --check`, `mypy --strict`, and `pytest`.
- **Java (`plugin/`):** Managed with Maven Wrapper (`./mvnw`) and the Jenkins Plugin BOM. Must pass Spotless, SpotBugs, Checkstyle, and `JenkinsRule` tests. Never execute Groovy CPS or make `workflow-cps` a mandatory runtime dependency (`workflow-cps` may only be `<optional>true</optional>` for `pipeline-graph-view` / Stage View `FlowNode` compatibility, with a pure `workflow-api` fallback).
- **Protocol (`protocol/`):** Any change to `protocol/v1/schema.json` must include matching fixtures in `protocol/v1/fixtures/` validated by both Python and Java contract tests.

## Pre-commit Hooks

Optional (if using `pre-commit` locally):

```bash
pre-commit install
```
