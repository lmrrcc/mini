# Mini

Mini is the sample workspace of [Cherry Test](https://github.com/lmrrcc/cherry-test). It is checked out as `app/mini` in a cherry-test checkout: the Rust services build against the Cherry Test crates of that checkout.

A wallet API returns the value in USDT of a Bitcoin address. It asks a price service for the BTC/USDT rate, keeps registered addresses in PostgreSQL, and protects them with an Okta mock. React and Vue pages show the value.

## Projects

`cherry-test.yaml` registers one project per group of packages:

| Project | Content |
| --- | --- |
| `mini` | Rust wallet API (`mini-rs-api`), Okta mock, S3 mock, and the TypeScript price library with its React and Vue pages |
| `mini_java` | The same wallet API, Okta mock and S3 mock in Java 25 |
| `prices` | The price service in seven implementations, see [polyglot/README.md](polyglot/README.md) |
| `mini_slack` | [Mini-Slack](mini-slack/README.md), a local Slack simulator |
| `mini_discord` | [Mini-Discord](mini-discord/README.md), a local Discord simulator |

## Rust and Java side by side

| Rust | Java |
| --- | --- |
| `mini-rs-api` | `mini-java-api` (same routes, status codes, error bodies and security headers) |
| `mini-rs-api-okta` | `mini-java-api-okta` (same OAuth errors, PKCE S256, refresh rotation, `cherry_test` grant and login page) |
| `mini-rs-api-s3` | `mini-java-api-s3` (S3/R2 mock on the JDK only; same routes, conditional writes and storage file, see `mini-java-api-s3/FORMAT.md`) |
| `mini-rs-lib-mcap` as the `mcap` service | `mini-java-spring-mcap` |
| `polyglot/tools/*.py` | `polyglot/prices-adapter` (Java, adapter protocol v1) and `mini-java-mock-upstream` (Spring Boot) |
| `docker-compose.test.yml` | `docker-compose.java.yml` |

The two sides have their own Compose services, database and login profile (`okta` and `okta_java`), so they can run in the same Cherry Test run.

## Run

From the cherry-test checkout:

```bash
git submodule update --init app/mini
pnpm --dir app/mini install --frozen-lockfile
cargo cherry-test mini --root app/mini --no-open
```

The Java project needs JDK 25, Maven 3.9 on the `PATH`, and the Cherry Test Java libraries in the local Maven repository:

```bash
./java/mvnw -f java/pom.xml install -DskipTests
cargo cherry-test mini_java --root app/mini --no-open
```

The price backends run in containers:

```bash
python3 app/mini/polyglot/tools/prepare.py
cargo cherry-test prices --root app/mini --execution container --strict --no-open
```

`java app/mini/polyglot/tools/Prepare.java` builds the same toolchain images without Python.

Reports are written under `app/mini/target/cherry-test/`.
