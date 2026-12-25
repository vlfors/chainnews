# Modular monolith architecture

## Purpose

The backend is one Spring Boot deployable application and one Gradle project.
Spring Modulith defines business boundaries inside that application; the
packages are not independent services or Gradle subprojects.

The [processing overview](../../README.md#how-chainnews-processes-articles)
describes how the modules work together.

## Application modules

| Module | Responsibility |
|---|---|
| `ingestion` | Accept and normalize news articles |
| `events` | Extract event mentions and resolve canonical events |
| `candidates` | Retrieve plausible causal candidates |
| `causality` | Produce structured causal assessments |
| `validation` | Validate assessments and make deterministic decisions |
| `graph` | Project accepted decisions into the rebuildable graph |
| `query` | Combine operational details with graph traversal results |

Only packages carrying `@ApplicationModule` are included in the module model.
The technical `stack` diagnostics are deliberately outside it.

## Dependency policy

Modules expose only explicit root-package or named-interface contracts. A
consumer lists the exact public interfaces it needs in `allowedDependencies`;
modules with no synchronous public dependency keep an empty list. Current
cross-module behavior also uses versioned messages and transactional
outbox/inbox delivery. Imports from another module's `internal` packages remain
forbidden.

Within a module:

```text
adapter -> application -> domain
```

Domain and application code must not depend on adapters. Domain code must not
depend on Spring, Kafka, Neo4j, or persistence APIs.

## Tests

Fast checks run without containers:

```bash
./gradlew test
```

They verify Spring context startup, the exact module set, Spring Modulith
boundaries, and additional ArchUnit dependency rules.

The stack compatibility test is isolated because it starts PostgreSQL, Kafka,
and Neo4j through Testcontainers:

```bash
./gradlew integrationTest
```

On the validated local Podman setup, expose its Docker-compatible socket first:

```bash
systemctl --user start podman.socket
DOCKER_HOST=unix:///run/user/$(id -u)/podman/podman.sock \
TESTCONTAINERS_RYUK_DISABLED=true \
./gradlew integrationTest
```
