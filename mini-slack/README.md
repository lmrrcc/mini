# Mini-Slack

Mini-Slack is a stateful local Slack simulator in the **Mini project**. It has its own Maven build and executable JAR. It does not depend on Cherry Test, Slack SDKs, a database, or an Internet service. Cherry Test can orchestrate it and consume its standard JUnit and HTTP evidence files.

Use it to exercise HTTP integrations from Java, Kotlin, TypeScript, Python, or another client. It simulates account and channel lifecycle, permissions, subscription capabilities and failures. Passing these tests is not proof of live Slack compatibility or paid provisioning availability on Slack Free.

See [the delivery verification](VERIFICATION.md) for executed checks, report artifacts and the outstanding Docker verification.

## Architecture and repository integration

The current Java Cherry Test implementation was inspected before implementation:

| Cherry Test location | Existing responsibility used by Mini-Slack |
|---|---|
| `java/pom.xml` | Java 25, Jackson 3, JUnit 6, Maven quality gates |
| `java/cherry-test-core/.../Workspace.java` | Scope startup/teardown and `CHERRY_TEST_<PROJECT>_<SERVICE>_URL` |
| `java/cherry-test-core/.../ComposeCliProvisioner.java`, `TestcontainersProvisioner.java` | Existing container lifecycle |
| `java/cherry-test-cli/.../adapters/Builtins.java` | Maven adapter, Surefire/Failsafe and JaCoCo import |
| `java/cherry-test-junit/.../IntegrationReport.java` | Existing integration JSONL schema |
| `java/cherry-test-core/.../IntegrationRecords.java` | Integration evidence ingestion |

Mini-Slack is located in `mini/mini-slack`, not in that Java reactor. The sample's `cherry-test.yaml` registers the `mini-slack` package using the existing Maven adapter. No runner or Cherry Test configuration schema was added.

| Mini-Slack component | Responsibility |
|---|---|
| `MiniSlackServer` | JDK HTTP server, bounded requests, dynamic ports, lifecycle, dispatch |
| `SlackState` | Workspaces, users, channels, invitations, token capabilities and audit history |
| `WebApi`, `ScimApi` | Separate wire protocols sharing the state |
| `TestController` | Protected fixture, reset, lifecycle and fault operations |
| `Faults`, `Evidence` | Ordered fault consumption and sanitized HTTP evidence |
| `Fixtures` | Atomic JSON fixture import and deterministic community generation |
| `SlackEndpoints` | Example application endpoint/environment guard |
| `src/test/.../MiniSlackExtension` | Per-test embedded service and actual JUnit outcomes in Cherry Test evidence |
| `src/test/.../JugReconciler`, `JugWorkflowIT` | Executable consumer example and five domain workflows |

State mutations are serialized per server. Delayed responses do not hold the state lock. Each embedded test owns a server and a dynamic port; parallel tests do not modify process-global endpoint variables. A container scope should own a unique Compose project. Multiple workspaces in one instance have independent users, channels and tokens. This version models each Enterprise workspace as an isolated organization; shared identities across several Enterprise workspaces are not implemented.

User membership has `INVITED`, `ACTIVE`, `DEACTIVATED`, and `REMOVED` states. Account activation is stored separately. Removing a workspace membership does not globally deactivate the account, and SCIM reactivation does not rejoin a removed workspace. New invitations require explicit acceptance. Administrative re-invitation of a deactivated account reactivates it, matching the documented special case.

IDs and state timestamps are deterministic for a fixture and sequence of operations. Token expiration uses the injected `Clock` (system UTC by default). Request timestamps/durations and allocated ports reflect actual execution. Lists use stable ID order without assigning domain meaning to that order.

## Build and run

Requires JDK 25. The Maven wrapper is pinned and checksum checked. Runtime dependencies are Jackson 3.2.3 and JSpecify; JUnit 6.1.3 and AssertJ are test-only. Compilation enables Error Prone and NullAway; `verify` checks formatting and runs JaCoCo.

From this directory:

```sh
./mvnw -B -ntp verify
./mvnw -o -B -ntp verify
python3 scripts/local-smoke.py
```

The first build resolves Maven dependencies. Subsequent offline runs require the populated Maven cache. The smoke script starts the packaged service as a separate process on a dynamic loopback port, runs an HTTP consumer via Maven, and terminates the process even on failure.

For interactive use:

```sh
export MINI_SLACK_ENV=test
export MINI_SLACK_TEST_API=true
export MINI_SLACK_TEST_SECRET="$(openssl rand -hex 32)"
export MINI_SLACK_FIXTURE="$PWD/src/main/resources/fixtures/empty.json"
export MINI_SLACK_ENDPOINT_FILE="$PWD/target/endpoint.json"
java -jar target/mini-slack.jar
```

The service writes its endpoint map to `target/endpoint.json`. `MINI_SLACK_PORT=0` is the default and asks the OS for a port. Stop with Ctrl-C. In another terminal that has the same test secret, use the URL from the file:

```sh
export MINI_SLACK_URL="$(jq -r .CHERRY_TEST_MINI_SLACK_SLACK_URL target/endpoint.json)"
curl -fsS "$MINI_SLACK_URL/health"
curl -fsS "$MINI_SLACK_URL/_test/state" -H "X-Mini-Slack-Secret: $MINI_SLACK_TEST_SECRET"
```

`/_test` is disabled by default in the standalone executable. The embedded convenience factory enables it using a newly generated secret.

| Variable | Default / behavior |
|---|---|
| `MINI_SLACK_ENV` | `test`; only `test` or `development` accepted |
| `MINI_SLACK_BIND` | `127.0.0.1`; `::1` also supported |
| `MINI_SLACK_PORT` | `0` (dynamic) |
| `MINI_SLACK_CONTAINER` | `false`; explicit opt-in required for `0.0.0.0` |
| `MINI_SLACK_TEST_API` | `false` in the executable |
| `MINI_SLACK_TEST_SECRET` | Required, at least 32 characters, when controls are enabled |
| `MINI_SLACK_FIXTURE` | Optional JSON path loaded before readiness is published |
| `MINI_SLACK_ENDPOINT_FILE` | Optional path for endpoint discovery; contains no credentials |

`APP_ENV`, `ENVIRONMENT`, `NODE_ENV`, or `SPRING_PROFILES_ACTIVE` containing `prod`/`production` also block startup. Do not deploy the simulator publicly. Wildcard binding cannot itself enforce network topology; use the provided internal Docker network and loopback-only host publication. Controls reject browser `Origin` headers and require `X-Mini-Slack-Secret` even on loopback. No real Slack credential is accepted by the token factory: generated/imported tokens must start with `xoxb-mini-` or `xoxp-mini-`.

## Supported Slack methods

Web API responses use Slack's `ok` envelope. Ordinary API errors return HTTP 200; injected rate limiting and outages use their configured HTTP status. JSON and form-encoded POST parameters, query parameters and bearer authentication are supported. Workspace-level tokens ignore `team_id` for ordinary Web methods; organization tokens are limited to their configured workspace.

| Route | Capabilities / authorization |
|---|---|
| `POST /api/auth.test` | User/bot identity, no scope; missing/invalid/revoked/expired/inactive token errors |
| `GET /api/users.list` | `users:read`; invited and deactivated members; cursor and limit (1–1000) |
| `GET /api/users.info` | `users:read`; user/profile and role flags |
| `GET /api/users.lookupByEmail` | `users:read.email`; active users; inactive lookup returns `users_not_found` |
| `GET /api/conversations.list` | `channels:read` / `groups:read`; public/private channels, archive filter, pagination |
| `GET /api/conversations.info` | Scope appropriate to visibility; private membership required |
| `GET /api/conversations.members` | Same read scopes; cursor pagination |
| `POST /api/conversations.invite` | Caller must belong to the channel; 1–1000 existing active users; atomic default, explicit `force` partial processing |
| `POST /api/conversations.kick` | Removes channel membership; prevents self/general-channel removal |
| `POST /api/admin.users.invite` | Enterprise, user token, `admin.users:write`, administrator, `orgLevel: true` |
| `POST /api/admin.users.remove` | Same authorization; workspace removal, primary-owner protection |

Read scopes do not imply write scopes. Invitations use `channels:manage` for bots or `channels:write` for users, or the narrower `channels:write.invites`; private channels use `groups:write` or `groups:write.invites`. Kicks require the broad write scope. Private channels are hidden from nonmembers. Workspace users are never created by a channel invitation.

Email is omitted from list/info unless the token has `users:read.email`. Bot profiles and explicit `email: null` users may lack email even with that scope. Student/Professional categories exist only in the consumer example, never as Slack roles.

| Plan | Ordinary Web API | Admin invite/remove | SCIM |
|---|---|---|---|
| `FREE` | Available with scopes | `feature_not_enabled` | HTTP 403, `plus_teams_only` |
| `BUSINESS_PLUS` | Available with scopes | `feature_not_enabled` | Available with authorization |
| `ENTERPRISE` | Available with scopes | Available with authorization | Organization token required |

The Admin API distinction follows [Slack's invitation contract](https://docs.slack.dev/reference/methods/admin.users.invite/). Removal follows the [workspace removal contract](https://docs.slack.dev/reference/methods/admin.users.remove/). Neither synthetic Enterprise access nor a manual test-control action enables provisioning on Slack Free.

## SCIM v2 subset

`GET /scim/v2/Users`, `GET /scim/v2/Users/{id}`, `POST /scim/v2/Users`, `PATCH /scim/v2/Users/{id}` and `DELETE /scim/v2/Users/{id}` use SCIM schemas and HTTP statuses, without Slack Web envelopes. Authorization requires a user token with `admin`, an Owner/Admin principal and a paid supported plan; Enterprise requires `orgLevel`. Higher-privilege accounts are protected.

Creation supports `userName`, one primary `emails` entry, `name.givenName`, `name.familyName`, `displayName`, `externalId`, and `active`. PATCH supports `add`/`replace` on those fields using the `Operations` envelope; updates validate before commit. DELETE deactivates and returns 204. Pagination uses `startIndex` (one-based) and `count`.

The [Slack SCIM reference](https://docs.slack.dev/reference/scim-api/) marks its documented filtering section as not applicable to v2. Mini-Slack rejects `filter` instead of silently returning unrelated results. Unsupported fields, PATCH removal operations and multiple emails are rejected. SCIM Free-plan HTTP 403 is Mini-Slack's explicit mapping of the documented `plus_teams_only` error; Slack's reference does not prescribe every error/status combination.

## Fixtures and test controls

`src/main/resources/fixtures/{empty,small,large}.json` are compact reproducible fixture recipes:

- `empty`: admin + bot, eight public community channels and private `staff`.
- `small`: Owner, Admin, bot, six ordinary members with Student/Professional example names, one pending invitation and one deactivated member.
- `large`: 1,000 ordinary synthetic members plus Owner, Admin and bot.

All emails use `example.test`. Recipes accept `plan: FREE|BUSINESS_PLUS|ENTERPRISE`; the same fixture is exercised across all three plans by parameterized tests. They contain no tokens: create scoped tokens explicitly after seeding.

Seed and reset replace the instance state, remove faults/captured calls and invalidate cursors. A malformed fixture leaves the previous state intact. Keep one instance per suite when resetting in parallel.

```sh
curl -fsS -X POST "$MINI_SLACK_URL/_test/seed" \
  -H "X-Mini-Slack-Secret: $MINI_SLACK_TEST_SECRET" -H 'Content-Type: application/json' \
  --data-binary @src/main/resources/fixtures/small.json

export SLACK_TOKEN="$(curl -fsS -X POST "$MINI_SLACK_URL/_test/tokens" \
  -H "X-Mini-Slack-Secret: $MINI_SLACK_TEST_SECRET" -H 'Content-Type: application/json' \
  -d '{"workspaceId":"TTEST0001","principalId":"UBOT000001","scopes":["users:read","users:read.email","channels:read","channels:write.invites"]}' | jq -r .token)"

curl -fsS -X POST "$MINI_SLACK_URL/api/auth.test" -H "Authorization: Bearer $SLACK_TOKEN"
curl -fsS "$MINI_SLACK_URL/api/users.list?limit=3" -H "Authorization: Bearer $SLACK_TOKEN"
```

For custom fixtures use a `workspaces` array instead of `community`:

```json
{
  "workspaces": [{
    "id": "TLOCAL001", "name": "Local", "plan": "ENTERPRISE",
    "users": [{"id": "UADMIN001", "name": "admin", "email": "admin@example.test", "is_admin": true}],
    "channels": [{"id": "CLOCAL001", "name": "general", "creator": "UADMIN001", "members": ["UADMIN001"]}],
    "invitations": [{"email": "new@example.test", "channel_ids": "CLOCAL001"}]
  }]
}
```

Users accept `real_name`, `display_name`, `first_name`, `last_name`, `avatar_url`, `is_bot`, `is_admin`, `is_owner`, `is_primary_owner`, `is_restricted`, `is_ultra_restricted`, `state` and optional `email`. Owners imply administrator capabilities. Channels accept `is_private`, `is_archived`, `is_general`. Tokens accept `type` (`bot`/`user`), `workspaceId`, `principalId`, `scopes`, `orgLevel`, `revoked`, `expiresAt` (epoch seconds) and optional synthetic `token`.

| Test route | Input / action |
|---|---|
| `POST /_test/reset` | Clear the instance |
| `POST /_test/seed` | Fixture document; atomic replacement |
| `GET /_test/state` | Users, channels, invitations, token metadata, audit events; no bearer values |
| `POST /_test/workspaces` | `id`, `name`, optional `url`, `plan` |
| `PATCH /_test/workspaces/{id}` | `workspaceId`, `plan` |
| `POST /_test/users` | `workspaceId` and user attributes |
| `PATCH /_test/users/{id}` | `workspaceId` and changed attributes/roles/state |
| `POST /_test/channels` | `workspaceId`, `name`, `creator`, optional members/visibility |
| `POST /_test/tokens` | Token configuration; returns the synthetic token once |
| `POST /_test/invitations` | `workspaceId`, `email`, `channel_ids`; manual invitation on any plan |
| `POST /_test/invitations/{id}/accept` or `/reject` | `workspaceId`; pending invitations only |
| `POST /_test/users/{id}/activate` or `/deactivate` | `workspaceId`; manual account action |
| `POST /_test/faults` | Rule below |
| `DELETE /_test/faults` | Clear rules |
| `GET /_test/requests` | Sanitized recorded protocol requests |
| `DELETE /_test/requests` | Clear request history |

Control errors use HTTP 4xx and a simple `error` object. Controls deliberately allow operations unavailable through Free Web APIs; consuming applications must not call them.

## Fault injection and evidence

```json
{"method":"users.list","failNext":2,"httpStatus":429,"retryAfterSeconds":1}
```

Rules match Web method names, `METHOD /scim/v2/Users...`, or `*`. Optional `workspaceId` restricts a rule to the token's workspace. Matching rules run in insertion order, consume exactly `failNext` calls and then stop applying.

Supported options: `httpStatus` (200 or 4xx/5xx), `error` (including HTTP-200 Slack errors), `retryAfterSeconds`, `delayMs` (0–30000), `malformed`, `responseBody` (explicit replacement JSON), and `incompletePage` (clear the next cursor early). Delay longer than the consumer's timeout simulates a timeout while other requests remain responsive. Use `error: invalid_cursor` to interrupt pagination explicitly. Redirect faults are rejected.

Captured entries contain timestamp, HTTP method, path, sanitized query/body/response, status, error, duration, consumed fault ID, and optional `X-Cherry-Test-Id`. Authorization is never captured. Token/secret/password fields, emails and profile name fields are redacted. Malformed response bodies are recorded as malformed rather than copied verbatim. Raw privileged fixture/state data is not written to evidence.

The retention limit is 10,000 protocol requests. Export fails if evidence overflowed; it cannot silently produce a complete-looking report. Reset/clear explicitly discards history. Audit history retains the latest 10,000 events.

## Cherry Test execution

After the first Maven build, run the existing Java CLI from the Cherry Test checkout:

```sh
java -jar java/cherry-test-cli/target/cherry-test-java.jar \
  --root app/mini/mini-slack --no-open
```

Or select it through Mini's aggregate configuration:

```sh
cherry-test-java --root app/mini mini-slack --no-open
```

The Maven adapter uses `testit.buildDirectory` for run isolation. Surefire supplies unit/HTTP results, Failsafe supplies workflows, and JaCoCo supplies coverage. `MiniSlackExtension` writes actual per-test outcomes and HTTP details to `$CHERRY_TEST_REPORT_DIR/integration/*.jsonl`. Those are ingested by Cherry Test's existing report. No precomputed pass rows are emitted. Failed assertions include the scenario and the last three sanitized HTTP interactions in their diagnostic message, so Maven results and Cherry Test's existing HTML show the request, response and assertion together. Individual interactions in this diagnostic excerpt are limited to 8,000 characters; complete sanitized details remain in JSONL.

Cherry Test also runs PIT on changed production sources after the ordinary tests. The sample configurations pass `-DexcludedTestClasses=mini.slack.ContainerContract` because that explicit `-Pcontainer` fixture requires a separately running service, whose classes PIT cannot mutate in its test JVM. The embedded `EvidenceTest`, `MiniSlackHttpTest`, and `JugWorkflowIT` tests remain available to PIT. The exclusion applies only to mutation testing; the scoped container integration run still executes `ContainerContract`.

Standalone Maven evidence defaults to `target/cherry-test/reports/integration/`. Embedded consumers may call `server.writeReport(reportDirectory, packageName, fullTestName, passed, reason)` after closing their server. The test-only annotation and extension are examples in `src/test`; they are not included in the runtime JAR.

For Maven/HTTP evidence deduplication, integration test methods use the `{project}_project_{suite}_suite_{test}_test` naming convention and have no parameters. Inject `MiniSlackServer` into a `@BeforeEach` method as in `JugWorkflowIT`. Surefire otherwise appends method parameter types to its report names, which the current Cherry Test adapter does not normalize.

## Embedded consumers and JUG example

```java
try (MiniSlackServer slack = MiniSlackServer.local()) {
    slack.seed(Fixtures.load("small"));
    applicationProcess.environment().putAll(slack.environment("mini_slack", "slack"));
    applicationProcess.start();
}
```

The environment map contains `SLACK_API_BASE_URL`, `SLACK_SCIM_BASE_URL`, and Cherry Test service URL/host/port variables. The caller owns application teardown and must stop the application before closing Mini-Slack. Pass scoped synthetic credentials separately; do not pass the control secret to the application.

`JugWorkflowIT` is executable via `./mvnw verify` or `./mvnw -o -Dit.test=JugWorkflowIT verify`. It runs all requests through HTTP:

1. Approved Student on Free: lookup, assisted task, manual invitation, explicit acceptance, observed ACTIVE.
2. Expired Professional on Free: protected access denied immediately, Slack remains verified ACTIVE until manual deactivation is observed.
3. Enterprise: administrative invitation, acceptance, synchronization and workspace removal; SCIM account remains active after removal.
4. Outage: three 503 responses, bounded exponential backoff, unchanged persisted verification file, successful recovery.
5. Bulk: 1,000 members, 100 new invitations, 20 active matches, 15 deactivations, five missing emails, two conflicting mappings, pagination, 429 retries and channel batches of 50.

The consumer is an example, not JUG production code. It persists a small local JSON verification repository to demonstrate outage preservation; it does not assert anything about JUG's real database. Backoff tests record the requested waits instead of sleeping. Other scenarios use actual sleeps if a retry occurs.

Use the application-side `SlackEndpoints.forEnvironment` pattern in JUG's own configuration: production must select `https://slack.com/api` and `https://api.slack.com/scim/v2`; test/development endpoints are explicitly local. The example HTTP client rejects external hosts and does not follow redirects. Changing the real JUG production deployment is outside this repository.

## Docker, scope lifecycle and CI

```sh
sh scripts/container-smoke.sh
```

This creates a unique Compose project and secret, builds the service and consumer images, waits for health, runs `ContainerContract` through Maven, exports HTTP evidence, and tears down on success/failure. Both containers share an internal network; the service's optional host port is dynamically mapped only on `127.0.0.1`. The runtime runs as UID 10001 with a read-only root filesystem and no extra capabilities. The image includes a Java health-check command; no curl package or external database is needed.

For a Cherry Test-managed container scope:

```sh
export MINI_SLACK_TEST_SECRET="$(openssl rand -hex 32)"
export CHERRY_TEST_COMPOSE_PROJECT="mini-slack-$USER-$$"
cherry-test-java --root examples/compose --no-open
```

Run that command from this directory. The example uses the actual `compose`, `services`, `scope` and Maven adapter syntax. Cherry Test exports `CHERRY_TEST_MINI_SLACK_SLACK_URL`; the consumer uses it. In-container consumers use `http://mini-slack:8080/api` and `/scim/v2`. Port 8080 is only the container listener, never a fixed host port. The existing Testcontainers provisioner can be selected with `CHERRY_TEST_PROVISIONER=testcontainers`.

The Mini repository workflow `.github/workflows/mini-slack.yml` runs Maven, builds pinned-digest Java images, reruns tests with `docker run --network none`, and exercises both containers on an internal network. Dependency/image acquisition happens during preparation; the test run itself needs no Internet. No live Slack contract suite is included.

## Compatibility limits and future work

- No messages, files, OAuth authorization flow, Slack Connect, events delivery, IM/MPIM, SCIM groups, SCIM PUT, Audit Logs API or role-management Web APIs. Audit events are test-state history.
- Enterprise organization modeling is intentionally one workspace per isolated token/account context. Cross-workspace organization identities and org-wide SCIM propagation need a future account graph.
- SCIM supports one email, a small attribute set and `add`/`replace`; secondary emails, guest extensions and `remove` patches are rejected. Some validation details and error/status mappings remain a documented approximation.
- Admin guest expiration, resend policy and password-policy arguments are rejected. Invitations send no emails and have no real expiration. Removed members are omitted from Web list/info; their account remains inspectable through SCIM/test state.
- Guest permission policy is conservative; public/private channels are supported, not every organization-specific channel restriction. There is no SSO, IP allowlist, custom role or app-installation policy simulator.
- Cursors bind workspace, principal token, method and reset generation. They paginate current state, not a historical snapshot; do not mutate membership during a reconciliation scan. Incomplete-page faults intentionally expose the fact that Web `users.list` has no total-count guarantee.
- No natural rate-limit scheduler, actual broken TCP stream or persistent workspace database. Faults explicitly model HTTP failures, malformed JSON, delay/timeouts and pagination faults. Snapshots are diagnostic state; custom seed fixtures are the replay format.
- `/_test` operates on one instance, not concurrent tenant namespaces. Prefer a server/container per scope and unique Compose project names.

Contract references checked during implementation: [auth.test](https://docs.slack.dev/reference/methods/auth.test/), [users.list](https://docs.slack.dev/reference/methods/users.list/), [users.lookupByEmail](https://docs.slack.dev/reference/methods/users.lookupByEmail/), [users.info](https://docs.slack.dev/reference/methods/users.info/), [conversations.list](https://docs.slack.dev/reference/methods/conversations.list/), [conversations.info](https://docs.slack.dev/reference/methods/conversations.info/), [conversations.members](https://docs.slack.dev/reference/methods/conversations.members/), [conversations.invite](https://docs.slack.dev/reference/methods/conversations.invite/), [conversations.kick](https://docs.slack.dev/reference/methods/conversations.kick/), and [SCIM authorization](https://docs.slack.dev/admins/scim-api/). These are documentation-based compatibility tests, not recordings from a real workspace.
