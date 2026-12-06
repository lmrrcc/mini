# Mini-Slack delivery verification

Verified locally on 2026-10-15 with JDK 25 and the current Java Cherry Test CLI.

## Delivered component

Mini-Slack belongs to the Mini repository at `mini-slack/` (`app/mini/mini-slack/` in the Cherry Test checkout). It is an independent Maven project. No Cherry Test Java source, reactor module, dependency or configuration schema was changed.

| Files | Delivery |
|---|---|
| `pom.xml`, `mvnw`, `.mvn/` | Standalone Java 25 build, executable shaded JAR, pinned wrapper and dependencies, static analysis, formatting and coverage |
| `src/main/java/mini/slack/` | HTTP service, in-memory workspace state, Web API and SCIM adapters, protected controls, fixtures, faults and sanitized evidence |
| `src/main/resources/fixtures/` | Empty, small and 1,000-member fixture recipes with configurable subscription plan |
| `src/test/java/mini/slack/` | HTTP contracts, reporting checks, five JUG consumer workflows and external-process/container contract |
| `cherry-test.yaml`, `examples/compose/cherry-test.yaml` | Existing Maven adapter and Compose scope configuration |
| `Dockerfile`, `docker-compose.test.yml`, `scripts/` | Pinned base images, health check, isolated network, process/container smoke commands and teardown |
| `../cherry-test.yaml` | Registration of the `mini-slack` package in Mini's aggregate configuration |
| `../.github/workflows/mini-slack.yml` | Maven verification, network-disabled tests and container consumer CI example |
| `README.md` | Architecture analysis, protocol support, exact commands, controls, fixtures, security and compatibility limits |

The HTTP adapters share workspace state while retaining separate protocol contracts: `/api/*` uses Slack envelopes, `/scim/v2/Users*` uses SCIM schemas/statuses, and `/_test/*` provides secret-protected scenario controls. Workspace removal and account deactivation remain distinct operations. Students and Professionals exist only in the test consumer's domain model.

## Executed checks

| Check | Result |
|---|---|
| Maven unit/HTTP contracts | 39 passed; 0 failed, 0 errors, 0 skipped |
| JUG integration workflows | 5 passed; 0 failed, 0 errors, 0 skipped |
| Cherry Test aggregation with external networking denied | 44 unique tests passed; no duplicate workflow rows |
| HTTP evidence ingestion | 47 sanitized protocol records associated with the five workflow identities |
| Evidence integrity | All recorded outcomes passed; Authorization absent; synthetic bearer values absent |
| Separate packaged-JAR process | Started on a dynamic loopback port; external HTTP consumer contract passed; process stopped automatically |
| Error Prone, NullAway, Spotless, Maven Enforcer | Passed |
| JaCoCo and Cherry Test HTML | Generated successfully |
| Compose configuration | Validated successfully |
| Docker image build and container execution | Blocked by the local Docker daemon returning HTTP 500 |

The final Cherry Test run is `20261015-125333-c9da38`. Its local artifacts are under `target/cherry-test/runs/20261015-125333-c9da38/`, including `reports/index.html`, adapter JSON results, sanitized `reports/integration/*.jsonl`, Maven reports and coverage. Build and report artifacts are ignored by Git.

The deliberately failing nested probe in `EvidenceTest` confirmed that assertion failures remain failures and include the scenario and sanitized HTTP request/response diagnostics. That probe is an assertion about reporting behavior, not a suppressed failing top-level test.

## Executed consumer scenarios

1. Free plan: approved Student generates an assisted invitation task; ACTIVE is recorded only after explicit invitation acceptance and successful HTTP observation.
2. Free plan: expired Professional loses protected application access immediately; previously verified Slack state remains ACTIVE until manual deactivation is observed.
3. Enterprise: administrative invitation, acceptance and synchronization; workspace removal leaves the separately represented SCIM account active.
4. Outage: three HTTP 503 responses, bounded retry/backoff and unchanged persisted verification data, followed by successful recovery.
5. Bulk: 1,000 seeded members, 100 new invitations, 20 existing active members, 15 deactivations, missing emails, conflicting mappings, cursor pagination, a consumed HTTP 429 fault and channel invitation batches.

All consumer interactions used local HTTP. No real Slack workspace or JUG production database was accessed.

## Reproduce

From `mini-slack/`, after dependencies have been downloaded:

```sh
./mvnw -o -B -ntp verify
python3 scripts/local-smoke.py
```

From the Cherry Test checkout:

```sh
java -jar java/cherry-test-cli/target/cherry-test-java.jar \
  --root app/mini/mini-slack --no-open
```

The local offline verification used this macOS-only network restriction, inherited by Maven and its test JVMs:

```sh
JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true \
sandbox-exec -p '(version 1)(allow default)(deny network-outbound)(allow network-outbound (remote ip "localhost:*"))' \
java -jar java/cherry-test-cli/target/cherry-test-java.jar \
  --root app/mini/mini-slack --no-open
```

The CI workflow provides the portable Linux equivalent through Docker's `--network none` for embedded tests and an internal Compose network for the separate consumer.

## Remaining verification and compatibility limits

Both the attempted image build and a later `docker version` check failed at the Docker daemon with `500 Internal Server Error`; no successful local Docker build/run is claimed. The daemon was not restarted because that could disrupt unrelated workloads. Once it is healthy, run `sh scripts/container-smoke.sh` from `mini-slack/` to complete container verification. The added CI workflow has not been executed on a remote CI runner during this session.

This is a documented API subset, not a complete Slack implementation. Enterprise identities are isolated per workspace; cross-workspace organization accounts, message/event APIs, SCIM groups/PUT, secondary emails and several administrative policy options are unsupported. Some error/status mappings are deliberate approximations, listed in the README. The JUG consumer uses a small persisted JSON verification repository and does not duplicate or validate JUG production code.

Future extensions should prioritize recorded live-contract fixtures obtained in a separately authorized environment, organization-wide account relationships and additional SCIM attributes. Passing simulator tests does not establish that provisioning is available on Slack Free.
