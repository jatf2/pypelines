# Security Model

## 1. Controller Isolation (Non-Negotiable)

CPython **never** runs inside the Jenkins controller JVM or host process.
- `AgentSession` defaults to label `!built-in` and explicitly rejects execution if the assigned `Node` is an instance of `Jenkins` (`BuiltInNode`).
- In production deployments, configure `numExecutors: 0` on the built-in node and run Python pipelines on **ephemeral container agents** (Kubernetes pods, Docker agents, or short-lived VMs).

> **Important:** Jenkins `ScriptSecurity` sandboxes Groovy running on the controller. Because CPython has full access to its own OS process and environment, **the container/agent boundary is the real security sandbox**, not an in-process AST filter.

## 2. Step Allowlist & Argument Validation

- `StepDispatcher` enforces an explicit allowlist of Jenkins step function names (`echo`, `sh`, `build`, `waitForBuild` in v1).
- Any `step_invoke` targeting a step outside the allowlist is rejected immediately with a `SecurityException` error result without instantiating the step.
- Authentication context is propagated via `FlowExecution.getAuthentication2()`, ensuring downstream `build_job()` calls respect Jenkins' RBAC / authorization strategy.

## 3. Protocol Hardening

- **Frame Size Limit:** Both Python (`protocol.py`) and Java (`ProtocolCodec.java`) enforce a strict **1 MiB** maximum NDJSON frame size on encode and decode to prevent memory exhaustion from malformed or oversized payloads.
- **Strict Schema Validation:** Unknown fields, unknown message types, invalid UUIDs, or unsupported protocol versions immediately fail the session with `ProtocolException` / `ProtocolError`.
- **Stream Isolation:** `runner.py` isolates `fd 1` at the OS level (`os.dup` + `os.dup2(2, 1)`) so untrusted command output cannot inject forged RPC frames.

## 4. Secrets Handling

- **Never hardcode secrets** in `Jenkinsfile.py` or pass raw secret strings to `echo()`.
- Avoid passing secrets as plain command-line arguments in `sh()` where they may appear in `ps` output or build logs; prefer environment variables injected by Jenkins credentials bindings.
- **v2.0 Roadmap:** Native `async with with_credentials([...]):` wrapping Jenkins' `CredentialsBindingStep` with automatic console log masking and environment-only injection (never returning raw secret values over RPC).
