# pypelines

Write real Python 3 pipelines (`Jenkinsfile.py`) for Jenkins instead of Groovy. Runs isolated CPython workers on Linux/POSIX agents while delegating stage graphs, native steps (`sh`, `echo`, `build`, `parallel`), logs, and cancellation to Jenkins via a versioned NDJSON RPC protocol.

## Architecture

- **`protocol/`**: Versioned NDJSON RPC protocol specification (`v1`), JSON Schema, and cross-language contract fixtures.
- **`sdk/`**: Zero-dependency Python 3.11+ SDK (`pypelines`) managed with [`uv`](https://docs.astral.sh/uv/).
- **`plugin/`**: Jenkins plugin (`io.jenkins.plugins.pypelines`) built with Maven Wrapper (`./mvnw`) and tested with `JenkinsRule`.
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

# Start a local Jenkins controller + Linux Python agent + Pipeline Graph View (http://localhost:8080, admin/admin)
make dev-up
```

If you prefer running natively with local tools installed, pass `LOCAL=1` (for example, `LOCAL=1 make check`).

## Documentation

- [Architecture](docs/architecture.md)
- [Security Model](docs/security.md)
- [Wire Protocol (`v1`)](protocol/README.md)
- [Roadmap](docs/roadmap.md)

## License

Released under the [MIT License](LICENSE).
