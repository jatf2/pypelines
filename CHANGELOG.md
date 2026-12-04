# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- **Phase 0:** Hermetic Docker dev container (`dev/Dockerfile.dev`), `uv`-managed Python SDK (`pypelines`), Maven Wrapper Jenkins plugin (`io.jenkins.plugins:pypelines`), and OSS governance files.
- **Phase 1:** Versioned NDJSON RPC protocol (`protocol/v1/schema.json`), 25 shared contract fixtures, and zero-dependency Python 3.11+ SDK (`@pipeline`, `stage`, `echo`, `sh`, `build_job`, `parallel`) with OS-level `fd 1` isolation.
- **Phase 2:** `PythonFlowDefinition`, `PythonFlowExecution`, custom `FlowNode` graph subclasses (no `workflow-cps` dependency), and Java `ProtocolCodec` with cross-language contract tests.
- **Phase 3:** Bundled SDK staging inside `pypelines.hpi`, isolated Linux agent acquisition via Jenkins `Queue` + `WorkspaceList`, `RpcSession`, allowlisted `StepDispatcher` (`echo`, `sh`), abort/failure handling, and `JenkinsRule` E2E tests.
- **Phase 4:** `PythonScmFlowDefinition` (`SCMFileSystem` + agent checkout fallback), `build_job()` with native `UpstreamCause` genealogy, and multi-head `parallel()` with `ThreadNameAction` and `fail_fast`.
- **Phase 5:** Local one-command Jenkins dev stack (`make dev-up`) with JCasC, Pipeline Graph View, and `docs/architecture.md` + `docs/security.md`.
- **Phase 6:** Controller restart clean-failure handling in `PythonFlowExecution.onLoad()` verified with `JenkinsSessionExtension`.
