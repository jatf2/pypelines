# RPC Wire Protocol (`v1`)

This directory holds the versioned NDJSON RPC protocol specification shared between the Python SDK (`sdk/`) and the Jenkins plugin (`plugin/`).

- `v1/schema.json` — JSON Schema (Draft 2020-12) covering all protocol messages (populated in Phase 1).
- `v1/fixtures/` — Golden valid and invalid JSON test vectors validated by both Python (`pytest`) and Java (`JUnit 5`) contract tests.
