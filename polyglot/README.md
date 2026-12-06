# Polyglot price backends

This sample checks the same price service in seven implementations:

| Package | Language and server | Unit tests |
| --- | --- | --- |
| `mini-rs-lib-mcap` | Rust / Axum | Cargo |
| `mini-java-spring-mcap` | Java / Spring Boot | JUnit / Maven |
| `mini-java-gradle-mcap` | Java 25 / Spring Boot | JUnit / Gradle |
| `mini-kotlin-spring-mcap` | Kotlin / Spring Boot | JUnit / Gradle |
| `mini-kotlin-ktor-mcap` | Kotlin / Ktor | JUnit / Gradle |
| `mini-c-mcap` | C / CivetWeb | Unity / CTest |
| `mini-cpp-mcap` | C++ / cpp-httplib | GoogleTest / CTest |

Every implementation exposes `GET /health`, `GET /btc/usdt?timestamp=...`, `GET /eth/usdt?timestamp=...`, and `GET /api-docs/openapi.json`. The BTC rate is in satoshis per USDT and the ETH rate in gwei per USDT. They return the same JSON, use the same timestamp range and rounding rule, read and write PostgreSQL, and use the same upstream HTTP request. The checked-in OpenAPI document comes from the Rust reference implementation.

The integration contract checks normal responses, timestamp boundaries, malformed queries, upstream failures, cached prices, persistence, database errors, and security headers. PostgreSQL is real. The controlled Binance and blockchain HTTP responses are test fixtures, so CI does not depend on live market data.

Functional tests run Chromium through the existing React and Vue components, the wallet API, and the selected price backend. `mini-java-gradle-mcap` runs with the Java wallet API, the other backends with the Rust wallet API. Visual tests compare actual screenshots with checked-in baselines. Both phases exercise the running price service and collect its coverage after graceful shutdown. The browser image is fixed for reproducible screenshots, including when backend toolchains run locally.

## Run from the cherry-test checkout

```bash
python3 app/mini/polyglot/tools/prepare.py
cargo cherry-test prices --root app/mini --execution container --strict --no-open
```

Run one backend or phase:

```bash
cargo cherry-test mini-java-spring-mcap --root app/mini --execution container --strict --no-open
cargo cherry-test prices --root app/mini --execution container --kinds unit,integration --strict --no-open
```

The adapters and all seven packages are registered in `app/mini/cherry-test.yaml`. `prices` selects this matrix. The `mini` group retains the existing Rust API, authentication, and Vitest tests; `mini_java` holds the Java wallet API, Okta mock, and S3 mock.

Open `app/mini/target/cherry-test/latest/reports/index.html`. Follow the phase link for screenshots, traces, failures, and source coverage. Each phase has fresh service processes and its own coverage files. Combined coverage counts each source line once.

## Local toolchains

Use `--execution local` to build and run backends on your machine. Install Rust 1.96 or newer, cargo-llvm-cov, LLVM tools, JDK 21, JDK 25 for `mini-java-gradle-mcap` and the Java adapter, Maven 3.9, Gradle 9.3, Clang, LLVM, CMake, and the native PostgreSQL/HTTP libraries. On Debian the native toolchain package list is in `tools/native.Dockerfile`. Install frontend dependencies with `pnpm install --frozen-lockfile` in `app/mini`.

Docker is still needed for PostgreSQL, the controlled upstream, and the pinned browser. Backend build outputs are separated by execution mode under `target/polyglot/`.

Each service reads `DATABASE_URL`, `BINANCE_API_BASE`, and optional `HTTPS`. JVM and native services also read `OPENAPI_PATH`. The harness generates an ephemeral database password for each run. No live API keys are needed.

## Screenshot changes

Review baseline changes as code changes. To deliberately create new baselines:

```bash
CHERRY_TEST_UPDATE_SNAPSHOTS=1 cargo cherry-test mini-rs-lib-mcap --root app/mini --execution container --kinds visual --strict --no-open
```

Then run the visual phase normally across all backends. CI never updates baselines. A pixel difference, browser failure, missing screenshot, skipped test, or missing requested coverage fails strict validation.

## Adapter layout

- `tools/build.py` builds the real services using local or container toolchains.
- `tools/adapter.py` implements the executable adapter protocol, HTTP contract, service lifecycle, and coverage collection.
- `tools/upstream.py` supplies controlled external HTTP responses for tests.
- `tools/browser.py` runs the real wallet API and browser matrix.
- `prices-adapter/` (Java 25, started by `prices-adapter/run.sh`) implements the same adapter protocol for `mini-java-gradle-mcap`: it builds the service, runs the HTTP contract and the browser matrix with the Java wallet API, and collects coverage.
- `../mini-java-mock-upstream/` (Spring Boot) supplies the controlled external HTTP responses for the Java adapter.
- `tools/prepare.py` and `tools/Prepare.java` build the pinned toolchain images.
- `browser/` contains Playwright functional tests and screenshot tests.
- `contracts/openapi.json` is the shared public contract.

Java and Kotlin packages automatically run PIT after the ordinary phases of a Cherry Test run. Cherry Test selects changed production source files against the configured `diff_base`, including staged, unstaged, and untracked edits, then targets their compiled classes. The terminal and HTML report include mutation scores, killed and surviving mutants, uncovered mutants, and source locations. Mutants stay separate from ordinary test counts and line coverage.

Mutation runs use a local JDK and Maven or Gradle even when the ordinary phases use containers. The Kotlin packages require a local JDK 21 for their Gradle toolchain. Cherry Test supplies temporary PIT configuration, so the Java/Kotlin packages do not need an external mutation adapter or the old Gradle init script. Files outside conventional production source directories, deleted files, and test-only changes are not mutation targets. No changed production source is reported explicitly without running PIT.

Run only JVM mutation testing, or select ordinary phases explicitly to omit it:

```bash
cargo cherry-test mini-java-spring-mcap --root app/mini --kinds mutation --no-open
cargo cherry-test mini-kotlin-spring-mcap --root app/mini --kinds mutation --no-open
cargo cherry-test prices --root app/mini --kinds unit,integration --no-open
```

Other runtimes retain opt-in mutation tools. Passing `--kinds mutation` without a package filter also runs their configured external commands:

```bash
cargo cherry-test --root app/mini --kinds mutation --no-open
```

Rust uses cargo-mutants, C and C++ use Mull, and Node, React, and Vue use StrykerJS. A missing tool fails that package. These external tools keep their own reports and exit-status policies. PIT tool errors and missing or invalid mutation reports fail the JVM phase; surviving mutants are reported and do not fail it unless a PIT threshold is configured.

CRAP is part of a normal Cherry Test run. It calculates cyclomatic complexity and combines it with measured line coverage. Pass `--no-crap` to skip that report. Rust, C, C++, Java, Kotlin, JavaScript, TypeScript, and Vue script blocks are scored.

```bash
cargo cherry-test --root app/mini --no-open
cargo cherry-test --root app/mini --no-crap --no-open
```

## Optional live upstream check

The normal matrix uses controlled upstream responses. To check actual Binance access separately:

```bash
CHERRY_TEST_LIVE_BINANCE=1 cargo cherry-test prices --root app/mini --execution container --kinds integration --strict --no-open
```

This checks a recent completed day and confirms the rate is persisted. It can fail because of network access, rate limits, or regional restrictions. Keep it separate from the deterministic required CI job.

## Native IDE coverage evidence

With the Java Cherry CLI's native integration, the Java backend opts into compiler/process provenance when `CHERRY_TEST_IDE_EVENTS` requests native results (the CLI also supplies the capture token). Build/install Cherry's `cherry-test-provenance:0.3.16` artifact first. Ordinary standalone runs do not require it.

The Java service builds into a fresh per-invocation directory, captures javac inputs and class hashes, and runs JaCoCo before the process agent. Server packaging sets `skipUnitTests=true`: unit tests belong to their own reported phase. Shutdown completes before server coverage export. `coverage-evidence.json` points Cherry to the actual sources, original classes and execution files. The native CLI preserves instructions and branches and can merge probes across the unit, integration, functional and visual phases.

Kotlin still exports real precise counters through the same evidence manifest, but has no javac compiler capture and must remain unverified in the IDE. Rust/LLVM coverage remains a standalone LCOV collection without a native source/bytecode proof. Neither is presented as current merely because tests pass.
