# jenkins-python-pipeline

A Jenkins Pipeline engine that executes real **Python 3** (`Jenkinsfile.py`) in an isolated CPython worker on Linux/POSIX agents, delegating pipeline graph orchestration and native step execution (`stage`, `echo`, `sh`, `build`, `parallel`) to Jenkins via `FlowExecution` and the Step API.

## Architecture

- **`protocol/`**: Versioned NDJSON RPC protocol specification (`v1`), JSON Schema, and cross-language contract fixtures.
- **`sdk/`**: Zero-dependency Python 3.11+ SDK (`jenkins-pipeline`) managed with [`uv`](https://docs.astral.sh/uv/).
- **`plugin/`**: Jenkins plugin (`io.jenkins.plugins.pythonpipeline`) built with Maven Wrapper (`./mvnw`) and tested with `JenkinsRule`.
- **`dev/`**: Hermetic Docker development toolchain and local Jenkins stack.

## Quick Start (Docker Only)

You do **not** need Java, Maven, or Python installed on your host machine. Everything runs inside a reproducible Docker dev container by default:

```bash
# Show all available commands
make help

# Run the full verification suite (protocol + Python SDK + Jenkins plugin)
make check

# Open an interactive shell inside the dev container
make shell
```

If you prefer running natively with local tools installed, pass `LOCAL=1` (for example, `LOCAL=1 make check`).

## License

Released under the [MIT License](LICENSE).
