# Security Policy

## Architectural Security Model

- CPython **must never** execute inside the Jenkins controller JVM or host process.
- User `Jenkinsfile.py` scripts run in isolated Linux/POSIX Jenkins agents or ephemeral containers.
- The Jenkins plugin enforces an explicit step allowlist and strict NDJSON frame size limits.

## Reporting a Vulnerability

Please **do not** open public GitHub issues for security vulnerabilities.
Report security issues privately via GitHub Security Advisories on this repository, including:

1. A description of the vulnerability and its impact.
2. Steps to reproduce or a minimal proof of concept.
3. Any suggested mitigation or patch.

We aim to acknowledge reports within 72 hours.
