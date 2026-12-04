# Roadmap

## v1.0 (Current Target)
- Isolated CPython 3.11+ worker on Linux/POSIX Jenkins agents (single agent per pipeline).
- Decorator-based `@pipeline(agent=...)` Python SDK with zero external runtime dependencies.
- Versioned NDJSON RPC protocol (`v1`) with OS-level `fd 1` isolation.
- Native Jenkins graph construction (`stage`, `echo`, `sh`, `build_job`, `parallel`) compatible with Pipeline Graph View.
- SCM `Jenkinsfile.py` loading and clean failure handling on controller restart (`onLoad()`).

## v1.2 — CI/CD Hosting & Release Automation
- Activate automated CI workflows on chosen runners across Python 3.11–3.13 and Java 17/21.
- Automated Docker E2E smoke tests (`docker compose` + Pipeline Graph View).
- Automated release pipelines publishing `jenkins-pipeline` to PyPI and `.hpi` artifacts to GitHub Releases.

## v2.0 — Multi-Agent Orchestration & Restart Reconnection
- **Multi-Agent Execution (`async with node("label"):`):** Decouple the Python orchestrator from build agents by dynamically dispatching Jenkins' native `ExecutorStep` per `node()` block.
- **Controller Restart Reconnection (Mode 2 Durability):** Persistent agent-side Unix domain socket with buffered RPC responses reattached via Remoting in `onLoad()`.
- **Native Secrets (`with_credentials()`):** Wrapper over `CredentialsBindingStep` with console masking.
- **Extensible Step SPI:** Allow third-party Jenkins plugins to register typed Python step bindings.
