# Architecture

`pypelines` separates **user pipeline execution** (real CPython 3 on isolated Linux/POSIX agents) from **pipeline orchestration** (Jenkins `FlowExecution`, `FlowNode` graph persistence, native Step API dispatch, authentication, and UI rendering).

## High-Level Flow

```mermaid
sequenceDiagram
    participant J as Jenkins Controller (PythonFlowExecution)
    participant Q as Jenkins Queue / WorkspaceList
    participant A as Linux Agent (CPython 3.11+)
    participant S as Jenkins Step API (sh / echo / build)

    J->>Q: Schedule AgentPlaceholderTask (label != built-in)
    Q-->>J: Executor + leased workspace
    J->>A: Stage bundled pypelines-sdk.zip + Jenkinsfile.py
    J->>A: Launch python3 -m pypelines.runner (stdin/stdout=NDJSON, stderr=console)
    A->>J: hello (sdk_version, python_version)
    J->>A: hello_ack (root_node_id, capabilities)
    A->>J: stage_start / parallel_start / branch_start
    J->>A: stage_started / parallel_started / branch_started (node_id)
    A->>J: step_invoke (step, arguments, parent_node_id, branch_id)
    J->>S: DescribableModel.instantiate + StepExecution.start()
    S-->>J: StepContext.onSuccess / onFailure
    J->>A: step_result (node_id, status, value/error)
    A->>J: execution_complete (status, error)
    J->>J: Persist FlowEndNode + flush SimpleXStreamFlowNodeStorage
```

## Core Components

### 1. Versioned Wire Protocol (`protocol/v1/`)
- **Framing:** Newline-delimited JSON (NDJSON), UTF-8, strict 1 MiB maximum frame size.
- **Contract Parity:** `protocol/v1/schema.json` (JSON Schema Draft 2020-12) and golden fixtures under `protocol/v1/fixtures/` are validated by both Python (`pytest` + `jsonschema`) and Java (`JUnit 5` + `ProtocolCodec`).
- **Branch Awareness:** Every graph-mutating message carries `parent_node_id` and `branch_id`, enabling linear stages, nested stages, and multi-head `parallel()` joins without protocol breaks.

### 2. Zero-Dependency Python SDK (`sdk/src/pypelines/`)
- Uses **Python stdlib only** (`asyncio`, `contextvars`, `dataclasses`, `json`, `os`, `runpy`).
- **OS-Level FD Isolation:** `runner.py` duplicates `fd 0`/`fd 1` to private descriptors and executes `os.dup2(2, 1)` before importing user code. `print()`, `os.write(1, ...)`, subprocesses, and C extensions all stream to `stderr` (Jenkins console log) without ever corrupting the NDJSON channel.
- **Bundled Distribution:** Maven zips `sdk/src/pypelines` into `pypelines-sdk.zip` inside `pypelines.hpi`, staging it onto the agent via `PYTHONPATH` at runtime to guarantee zero controller/agent version drift.

### 3. Jenkins Plugin (`plugin/src/main/java/io/jenkins/plugins/pypelines/`)
- **No Groovy CPS execution (`workflow-cps` optional):** Core execution builds directly on `workflow-api` and `workflow-step-api`. `GraphNodeFactory` uses pure `workflow-api` `BlockStartNode` / `AtomNode` subclasses on minimal Groovy-free controllers, and transparently switches to `StepStartNode` / `StepAtomNode` subclasses (`PythonBlockStartNode`, `PythonStepAtomNode` via a single shared `CpsExecutionBridge` per execution) when the optional `workflow-cps` plugin is installed alongside `pipeline-graph-view` or Stage View.
- **Queue & Workspace Leasing:** `AgentSession` acquires executors via Jenkins' `Queue` (always enforcing `(<agentLabel>) && !built-in`) and leases workspaces via `WorkspaceList.allocate`, staging SDK runtime files inside `WorkspaceList.tempDir(workspace)` (`workspace@tmp`) so the build workspace stays clean.
  - *Note on v1 Agent Selection:* In v1.0, node selection is governed by the job's `agentLabel` setting in Jenkins before CPython starts. `@pipeline(agent="...")` in Python verifies `NODE_LABELS` at runtime and logs a warning if they differ (preparing for dynamic `async with node("..."):` in v2.0).
- **Non-Blocking Step Dispatch:** `StepDispatcher` enforces a strict step allowlist, instantiates steps via `DescribableModel`, and forwards `StepContext` callbacks asynchronously over `Computer.threadPoolForRemoting`.
