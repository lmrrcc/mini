# Polyglot price backends

This sample checks the same price service in five implementations:

| Package | Language and server | Unit tests |
| --- | --- | --- |
| `mini-rs-lib-mcap` | Rust / Axum | Cargo |
| `mini-java-spring-mcap` | Java 25 / Spring Boot | JUnit / Maven |
| `mini-java-gradle-mcap` | Java 25 / Spring Boot | JUnit / Gradle |
| `mini-c-mcap` | C / CivetWeb | Unity / CTest |
| `mini-cpp-mcap` | C++ / cpp-httplib | GoogleTest / CTest |

In this Java edition the two Kotlin backends of the Rust edition are replaced by `mini-java-gradle-mcap`, which keeps
the Gradle adapter covered. The harness, the controlled upstream and the wallet API are Java 25 as well; only the
native backends and the TypeScript frontends stay native.

Every implementation exposes `GET /health`, `GET /btc/usdt?timestamp=...`, and `GET /api-docs/openapi.json`. They return the same JSON, use the same timestamp range and rounding rule, read and write PostgreSQL, and use the same upstream HTTP request. The checked-in OpenAPI document comes from the Rust reference implementation.

The integration contract checks normal responses, timestamp boundaries, malformed queries, upstream failures, cached prices, persistence, database errors, and security headers. PostgreSQL is real. The controlled Binance and blockchain HTTP responses are test fixtures, so CI does not depend on live market data.

Functional tests run Chromium through the existing React and Vue components, the Java wallet API, and the selected price backend. Visual tests compare actual screenshots with checked-in baselines. Both phases exercise the running price service and collect its coverage after graceful shutdown. The browser image is fixed for reproducible screenshots, including when backend toolchains run locally.

## Run from the cherry-test checkout

```bash
java app/mini-java/polyglot/tools/Prepare.java
cherry-test-java prices --root app/mini-java --execution container --strict --no-open
```

Run one backend or phase:

```bash
cherry-test-java mini-java-spring-mcap --root app/mini-java --execution container --strict --no-open
cherry-test-java prices --root app/mini-java --execution container --kinds unit,integration --strict --no-open
```

The adapter protocol and all five packages are registered in `app/mini-java/cherry-test.yaml`. `prices` selects this matrix. The `mini` group holds the Java wallet API, the Okta mock, and the Vitest tests. The Rust CLI runs the same configuration: `cherry-test --root app/mini-java`.

Open `app/mini-java/target/cherry-test/latest/reports/index.html`. Follow the phase link for screenshots, traces, failures, and source coverage. Each phase has fresh service processes and its own coverage files. Combined coverage counts each source line once.

## Local toolchains

Use `--execution local` to build and run backends on your machine. Install Rust 1.96 or newer, cargo-llvm-cov, LLVM tools, JDK 25, Maven 3.9, Gradle 9.3, Clang, LLVM, CMake, and the native PostgreSQL/HTTP libraries. On Debian the native toolchain package list is in `tools/native.Dockerfile`. Install frontend dependencies with `pnpm install --frozen-lockfile` in `app/mini-java`.

Docker is still needed for PostgreSQL, the controlled upstream, and the pinned browser. Backend build outputs are separated by execution mode under `target/polyglot/`.

Each service reads `DATABASE_URL`, `BINANCE_API_BASE`, and optional `HTTPS`. JVM and native services also read `OPENAPI_PATH`. The harness generates an ephemeral database password for each run. No live API keys are needed.

## Screenshot changes

Review baseline changes as code changes. To deliberately create new baselines:

```bash
CHERRY_TEST_UPDATE_SNAPSHOTS=1 cherry-test-java mini-rs-lib-mcap --root app/mini-java --execution container --kinds visual --strict --no-open
```

Then run the visual phase normally across all backends. CI never updates baselines. A pixel difference, browser failure, missing screenshot, skipped test, or missing requested coverage fails strict validation.

## Adapter layout

- `prices-adapter/` (Java 25, launched by `prices-adapter/run.sh`) implements the executable adapter protocol, builds
  the real services with local or container toolchains, runs the HTTP contract, the service lifecycle, the browser
  matrix with the real Java wallet API, and collects coverage.
- `../mini-java-mock-upstream/` (Spring Boot) supplies controlled external HTTP responses for tests.
- `tools/Prepare.java` builds the pinned toolchain images.
- `browser/` contains Playwright functional tests and screenshot tests.
- `contracts/openapi.json` is the shared public contract.

Mutation runs are opt-in. Cherry Test does not create mutants or score them. It starts the configured tool when you pass `--kinds mutation`:

```bash
cherry-test-java --root app/mini-java --kinds mutation --no-open
```

Rust uses cargo-mutants, C and C++ use Mull, Java uses PIT, and Node, React, and Vue use StrykerJS. A missing tool fails that package. The tool's own report and exit status decide the job.

CRAP is part of a normal Cherry Test run. It calculates cyclomatic complexity and combines it with measured line coverage. Pass `--no-crap` to skip that report. Rust, C, C++, Java, Kotlin, JavaScript, TypeScript, and Vue script blocks are scored.

```bash
cherry-test-java --root app/mini-java --no-open
cherry-test-java --root app/mini-java --no-crap --no-open
```

## Optional live upstream check

The normal matrix uses controlled upstream responses. To check actual Binance access separately:

```bash
CHERRY_TEST_LIVE_BINANCE=1 cherry-test-java prices --root app/mini-java --execution container --kinds integration --strict --no-open
```

This checks a recent completed day and confirms the rate is persisted. It can fail because of network access, rate limits, or regional restrictions. Keep it separate from the deterministic required CI job.
