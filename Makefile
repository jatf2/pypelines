SHELL := /usr/bin/env bash
.DEFAULT_GOAL := help

HOST_UID ?= $(shell id -u)
HOST_GID ?= $(shell id -g)
COMPOSE_DEV := HOST_UID=$(HOST_UID) HOST_GID=$(HOST_GID) docker compose -f dev/docker-compose.dev.yml

ifdef LOCAL
  RUN := bash -lc
else
  RUN := $(COMPOSE_DEV) run --rm dev bash -lc
endif

.PHONY: help dev-image shell check lint format test-sdk test-plugin build-sdk dev-up dev-down clean-caches

help: ## Show available targets
	@grep -E '^[a-zA-Z0-9_-]+:.*?## .*$$' $(MAKEFILE_LIST) | \
		awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-16s\033[0m %s\n", $$1, $$2}'

dev-image: ## Build the hermetic Docker development image
	$(COMPOSE_DEV) build dev

shell: ## Open an interactive bash shell inside the dev container
	$(COMPOSE_DEV) run --rm dev bash

check: ## Run all quality gates (lint, typecheck, SDK tests, SDK build, Jenkins plugin verify)
	$(RUN) "set -euo pipefail && \
		(cd sdk && uv sync --frozen && uv run ruff check . && uv run ruff format --check . && uv run mypy src tests && uv run pytest && (uv build --offline || uv build)) && \
		(cd plugin && ./mvnw -B verify)"

lint: ## Run linters and static checks (ruff, mypy, Spotless check)
	$(RUN) "set -euo pipefail && \
		(cd sdk && uv sync --frozen && uv run ruff check . && uv run ruff format --check . && uv run mypy src tests) && \
		(cd plugin && ./mvnw -B spotless:check)"

format: ## Auto-format Python (ruff) and Java (Spotless) sources
	$(RUN) "set -euo pipefail && \
		(cd sdk && uv sync --frozen && uv run ruff check --fix . && uv run ruff format .) && \
		(cd plugin && ./mvnw -B spotless:apply)"

test-sdk: ## Run Python SDK unit and contract tests
	$(RUN) "set -euo pipefail && cd sdk && uv sync --frozen && uv run pytest"

test-plugin: ## Run Jenkins plugin unit and JenkinsRule integration tests
	$(RUN) "set -euo pipefail && cd plugin && ./mvnw -B verify"

build-sdk: ## Build the Python SDK wheel and sdist
	$(RUN) "set -euo pipefail && cd sdk && uv build"

dev-up: ## Build plugin .hpi and start local Jenkins controller + Linux Python agent (http://localhost:8080)
	$(RUN) "set -euo pipefail && cd plugin && ./mvnw -B -DskipTests package"
	docker compose -f dev/docker-compose.yml up --build

dev-down: ## Stop local Jenkins dev stack and remove temporary volumes
	docker compose -f dev/docker-compose.yml down -v

clean-caches: ## Remove Docker named caches (Maven .m2, uv cache, SDK venv)
	$(COMPOSE_DEV) down -v
