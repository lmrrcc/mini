# Mini (Java edition)

Mini sample for [Cherry Test](https://github.com/lmrrcc/cherry-test): Java 25 Spring Boot wallet API and Okta mock,
TypeScript frontends, and the polyglot price backends.

This `java` branch is the Java twin of the Rust edition:

| Rust edition | Java edition |
|---|---|
| `mini-rs-api` | `mini-java-api` (same routes, status codes, error bodies and security headers) |
| `mini-rs-api-okta` | `mini-java-api-okta` (same OAuth errors, PKCE S256, refresh rotation, `cherry_test` grant, login page) |
| `mini-rs-api-s3` | `mini-java-api-s3` (S3/R2 mock with the JDK only; same routes, conditional writes and storage file, see `FORMAT.md`) |
| `mini-rs-lib-mcap` as the compose `mcap` service | `mini-java-spring-mcap` on Java 25 |
| `mini-kotlin-spring-mcap`, `mini-kotlin-ktor-mcap` | `mini-java-gradle-mcap` (Gradle build) |
| `polyglot/tools/*.py` | `polyglot/prices-adapter` (Java, protocol v1) and `mini-java-mock-upstream` (Spring Boot) |

The native price backends (`mini-rs-lib-mcap`, `mini-c-mcap`, `mini-cpp-mcap`), the TypeScript packages and the
Playwright suites are unchanged.

```bash
pnpm install --frozen-lockfile
./mvnw -f ../../java/pom.xml install -DskipTests
cherry-test-java mini --no-open
./mvnw cherry-test:run -Dcherry-test.args="mini --no-open"
java polyglot/tools/Prepare.java
cherry-test-java prices --execution container --strict --no-open
```

The Rust CLI runs the same configuration (`cherry-test --root app/mini-java`). The Maven packages need `mvn` on
`PATH`.

`./mvnw verify` runs the unit tests and the `@CherryTest` integration tests in `mini-java-api`; without a Cherry Test
runner they boot the `mini_wallet` and `mini_auth` scopes themselves with Testcontainers.
