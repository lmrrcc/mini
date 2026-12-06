package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class PriceRun {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int PASSWORD_BYTES = 24;
    private static final int PROJECT_BYTES = 6;
    private static final Duration STOP_GRACE = Duration.ofSeconds(30);
    private static final long SECONDS_PER_DAY = 86_400L;
    private static final Map<String, String> SECURITY_HEADERS = securityHeaders();
    private final JsonNode request;
    private final Path root;
    private final Path output;
    private final Path log;
    private final Backend backend;
    private final Toolchain toolchain;
    private final String password;
    private final Compose compose;
    private final Path profile;
    private final boolean live;
    private final List<Process> processes = new ArrayList<>();
    private final List<TestRecord> tests = new ArrayList<>();
    private final List<String> coverage = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();
    private boolean started;
    private boolean serviceStarted;
    private String url = "";

    PriceRun(JsonNode request) throws IOException {
        this.request = request;
        this.root = Path.of(request.path("root").asString());
        this.output = Path.of(request.path("output").asString());
        Files.createDirectories(output);
        this.log = output.resolve("services.log");
        Files.writeString(log, "", StandardCharsets.UTF_8);
        this.backend = Backend.of(request.path("options").path("backend").asString(""));
        this.toolchain = new Toolchain(root, execution(), log);
        this.password = hex(PASSWORD_BYTES);
        Map<String, String> environment = new LinkedHashMap<>(System.getenv());
        environment.put("POLYGLOT_DATABASE_PASSWORD", password);
        this.compose = new Compose("cherry-test-prices-" + hex(PROJECT_BYTES), output.resolve("compose.json"),
                toolchain.root(), log, environment);
        this.profile = output.resolve("service-coverage");
        this.live = "1".equals(System.getenv("CHERRY_TEST_LIVE_BINANCE"));
    }

    ObjectNode run() {
        try {
            launch();
            switch (request.path("phase").asString("")) {
                case "integration" -> {
                    if (live) {
                        check("live Binance price", this::livePrice);
                    } else {
                        contract();
                    }
                }
                case "functional", "visual" -> BrowserTests.run(this);
                default -> throw new AdapterFailure("sample adapter supports integration, functional and visual phases");
            }
        } catch (RuntimeException | IOException failure) {
            diagnostics.add(message(failure));
        } finally {
            try {
                stop();
                if (request.path("coverage").asBoolean(false) && serviceStarted) {
                    collect();
                }
            } catch (RuntimeException | IOException failure) {
                diagnostics.add(message(failure));
            }
            if (started) {
                try {
                    compose.run("logs", "--no-color");
                    compose.run("down", "--volumes", "--remove-orphans", "--timeout", "30");
                } catch (RuntimeException failure) {
                    diagnostics.add("cleanup failed: " + message(failure));
                }
            }
        }
        return response();
    }

    Toolchain toolchain() {
        return toolchain;
    }

    Compose compose() {
        return compose;
    }

    Path root() {
        return root;
    }

    Path output() {
        return output;
    }

    Path log() {
        return log;
    }

    String url() {
        return url;
    }

    String password() {
        return password;
    }

    String execution() {
        return request.path("execution").asString("");
    }

    String phase() {
        return request.path("phase").asString("");
    }

    List<TestRecord> tests() {
        return tests;
    }

    List<String> diagnostics() {
        return diagnostics;
    }

    void track(Process process) {
        processes.add(process);
    }

    static int freePort() throws IOException {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return listener.getLocalPort();
        }
    }

    private void launch() throws IOException {
        List<String> command = new ArrayList<>(toolchain.build(backend));
        Files.createDirectories(profile);
        if (backend.jvm()) {
            command.add(1, "-javaagent:" + root.resolve("polyglot/prices-adapter/target/jacocoagent.jar")
                    + "=destfile=" + profile.resolve("service.exec"));
        }
        String mount = toolchain.mount() + ":" + toolchain.mount();
        ObjectNode services = compose.services();
        ObjectNode database = services.putObject("db");
        database.put("image", "postgres:17.6-bookworm");
        ObjectNode databaseEnvironment = database.putObject("environment");
        databaseEnvironment.put("POSTGRES_USER", "mini");
        databaseEnvironment.put("POSTGRES_DB", "mini");
        databaseEnvironment.put("POSTGRES_PASSWORD", "${POLYGLOT_DATABASE_PASSWORD}");
        database.putArray("ports").add("127.0.0.1::5432");
        database.putArray("tmpfs").add("/var/lib/postgresql/data");
        healthcheck(database, List.of("CMD-SHELL", "pg_isready -U mini -d mini"), "1s", 60);
        ObjectNode upstream = services.putObject("upstream");
        upstream.put("image", "cherry-test-polyglot-upstream:0.1.0");
        upstream.put("pull_policy", "build");
        ObjectNode build = upstream.putObject("build");
        build.put("context", root.toString());
        build.put("dockerfile", "mini-java-mock-upstream/Dockerfile");
        upstream.putArray("ports").add(toolchain.container() ? "127.0.0.1::8080" : "127.0.0.1:" + freePort() + ":8080");
        healthcheck(upstream, List.of("CMD", "wget", "-q", "-O", "-", "http://127.0.0.1:8080/health"), "1s", 30);
        compose.write();
        started = true;
        compose.run("up", "-d", "--wait", "db", "upstream");
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("DATABASE_URL", "postgresql://mini:${POLYGLOT_DATABASE_PASSWORD}@db:5432/mini");
        environment.put("BINANCE_API_BASE", live ? "https://api.binance.com" : "http://upstream:8080");
        environment.put("OPENAPI_PATH", root.resolve("polyglot/contracts/openapi.json").toString());
        environment.put("LLVM_PROFILE_FILE", profile.resolve("service-%p.profraw").toString());
        environment.put("HTTPS", "true");
        environment.put("RUST_LOG", "warn");
        if (toolchain.container()) {
            ObjectNode prices = services.putObject("prices");
            prices.put("image", backend.image());
            ArrayNode arguments = prices.putArray("command");
            command.forEach(arguments::add);
            prices.putArray("volumes").add(mount);
            ObjectNode pricesEnvironment = prices.putObject("environment");
            environment.forEach(pricesEnvironment::put);
            prices.putArray("ports").add("127.0.0.1::3001");
            prices.put("stop_grace_period", "30s");
            healthcheck(prices, List.of("CMD", "curl", "-fsS", "http://127.0.0.1:3001/health"), "2s", 60);
            compose.write();
            serviceStarted = true;
            compose.run("up", "-d", "--wait", "prices");
            url = compose.endpoint("prices", 3001);
        } else {
            int port = freePort();
            environment.put("DATABASE_URL", compose.endpoint("db", 5432)
                    .replace("http://", "postgresql://mini:" + password + "@") + "/mini");
            environment.put("BINANCE_API_BASE", live ? "https://api.binance.com" : compose.endpoint("upstream", 8080));
            environment.put("PORT", Integer.toString(port));
            environment.put("MINI_RUST_LIB_MCAP_ADDR", "127.0.0.1:" + port);
            processes.add(Commands.spawn(command, root, environment, log));
            serviceStarted = true;
            url = "http://127.0.0.1:" + port;
        }
        Http.waitHealthy(url + "/health");
    }

    static void healthcheck(ObjectNode service, List<String> test, String interval, int retries) {
        ObjectNode healthcheck = service.putObject("healthcheck");
        ArrayNode command = healthcheck.putArray("test");
        test.forEach(command::add);
        healthcheck.put("interval", interval);
        healthcheck.put("timeout", "3s");
        healthcheck.put("retries", retries);
    }

    private void check(String name, Check action) {
        long start = System.nanoTime();
        String failure = null;
        try {
            action.run();
        } catch (RuntimeException | IOException | AssertionError thrown) {
            failure = message(thrown);
        }
        long duration = Math.round((System.nanoTime() - start) / 1_000_000.0);
        tests.add(new TestRecord(name, failure == null, duration, failure, List.of()));
    }

    private interface Check {
        void run() throws IOException;
    }

    private void response(String path, int status, Http.Body expected) throws IOException {
        Http.Reply reply = Http.get(url + path);
        if (reply.status() != status || !reply.body().equals(expected)) {
            throw new AssertionError(path + ": expected (" + status + ", " + Http.Body.repr(expected) + "), received ("
                    + reply.status() + ", " + Http.Body.repr(reply.body()) + ")");
        }
        for (Map.Entry<String, String> header : SECURITY_HEADERS.entrySet()) {
            if (!header.getValue().equals(reply.headers().get(header.getKey()))) {
                throw new AssertionError(path + ": security header " + header.getKey() + " differs");
            }
        }
    }

    private void contract() throws IOException {
        check("health", () -> response("/health", 200, Http.Body.json("{\"status\": \"ok\"}")));
        Http.Body spec = new Http.Body.Json(Http.JSON.readTree(
                Files.readString(root.resolve("polyglot/contracts/openapi.json"), StandardCharsets.UTF_8)));
        check("OpenAPI contract", () -> response("/api-docs/openapi.json", 200, spec));
        pair(new Pair("", "/btc/usdt", "btc_usdt", "sat_usdt", 1468));
        pair(new Pair("eth ", "/eth/usdt", "eth_usdt", "gwei_usdt", 293581));
    }

    private record Pair(String label, String path, String key, String unit, long rate) {
        Http.Body body(long timestamp, long value) {
            return Http.Body.json(
                    "{\"timestamp\": " + timestamp + ", \"" + key + "\": " + value + ", \"unit\": \"" + unit + "\"}");
        }

        String invalidRate() {
            return "invalid " + key.replace('_', ' ') + " rate";
        }

        String table() {
            return key + "_rate";
        }
    }

    private void pair(Pair pair) throws IOException {
        String label = pair.label();
        String path = pair.path();
        for (long[] expected : new long[][] {
            {1577836800L, pair.rate()}, {2000000000L, pair.rate()}, {1700000000L, pair.rate()}, {1700000004L, 3}
        }) {
            check(label + "rate and rounding " + expected[0], () -> response(path + "?timestamp=" + expected[0], 200,
                    pair.body(expected[0], expected[1])));
        }
        for (String query : List.of("timestamp=1577836799", "timestamp=2000000001", "timestamp=0")) {
            check(label + query, () -> response(path + "?" + query, 400, error("invalid timestamp")));
        }
        for (String query : List.of("%74imestamp=1700000000", "timestamp=%2B1700000000")) {
            check(label + "encoded query " + query, () -> response(path + "?" + query, 200,
                    pair.body(1700000000L, pair.rate())));
        }
        check(label + "sign without digits", () -> response(path + "?timestamp=%2B", 400, new Http.Body.Text(
                "Failed to deserialize query string: timestamp: invalid digit found in string")));
        for (String[] malformed : new String[][] {
            {"", "missing field `timestamp`"},
            {"timestamp=", "timestamp: cannot parse integer from empty string"},
            {"timestamp=no", "timestamp: invalid digit found in string"},
            {"timestamp=-1", "timestamp: invalid digit found in string"},
            {"timestamp=18446744073709551616", "timestamp: number too large to fit in target type"},
            {"timestamp=1700000000&timestamp=1700000001", "duplicate field `timestamp`"}
        }) {
            check(label + "query " + malformed[0], () -> response(path + "?" + malformed[0], 400,
                    new Http.Body.Text("Failed to deserialize query string: " + malformed[1])));
        }
        for (Object[] failure : new Object[][] {
            {1700000001L, 502, "rate upstream unavailable"},
            {1700000002L, 502, "rate upstream unavailable"},
            {1700000003L, 500, pair.invalidRate()}
        }) {
            check(label + "upstream failure " + failure[0], () -> response(path + "?timestamp=" + failure[0],
                    (int) failure[1], error((String) failure[2])));
        }
        check(label + "persisted upstream value", () -> equal(
                compose.sql("SELECT " + pair.key() + " FROM " + pair.table() + " WHERE timestamp=1700000000"),
                Long.toString(pair.rate())));
        compose.sql("INSERT INTO " + pair.table() + " VALUES (1700000005, 42) ON CONFLICT (timestamp) DO UPDATE SET "
                + pair.key() + "=42");
        check(label + "cached database value", () -> response(path + "?timestamp=1700000005", 200,
                pair.body(1700000005L, 42)));
        compose.sql("INSERT INTO " + pair.table() + " VALUES (1700000006, 0) ON CONFLICT (timestamp) DO UPDATE SET "
                + pair.key() + "=0");
        check(label + "reject zero cached rate", () -> response(path + "?timestamp=1700000006", 500,
                error(pair.invalidRate())));
        compose.sql("ALTER TABLE " + pair.table() + " RENAME TO unavailable_" + pair.table());
        check(label + "database failure", () -> response(path + "?timestamp=1700000007", 503,
                error("storage unavailable")));
    }

    private static Http.Body error(String message) {
        ObjectNode body = Http.JSON.createObjectNode();
        body.put("error", message);
        return new Http.Body.Json(body);
    }

    private static void equal(String actual, String expected) {
        if (!actual.equals(expected)) {
            throw new AssertionError("expected " + Commands.quoted(expected) + ", received " + Commands.quoted(actual));
        }
    }

    private void livePrice() throws IOException {
        long timestamp = Instant.now().getEpochSecond() / SECONDS_PER_DAY * SECONDS_PER_DAY - SECONDS_PER_DAY;
        Http.Reply reply = Http.get(url + "/btc/usdt?timestamp=" + timestamp);
        JsonNode body = reply.body() instanceof Http.Body.Json json ? json.value() : Http.JSON.missingNode();
        boolean valid = reply.status() == 200
                && body.path("timestamp").asLong(-1) == timestamp
                && body.path("unit").asString("").equals("sat_usdt")
                && body.path("btc_usdt").isIntegralNumber()
                && body.path("btc_usdt").asLong() > 0;
        if (!valid) {
            throw new AssertionError("live Binance lookup failed: " + reply.status() + ", " + Http.Body.repr(reply.body()));
        }
        equal(compose.sql("SELECT btc_usdt FROM btc_usdt_rate WHERE timestamp=" + timestamp),
                Long.toString(body.path("btc_usdt").asLong()));
    }

    private void stop() {
        for (Process process : processes) {
            process.destroy();
            try {
                if (!process.waitFor(STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor();
                    throw new AdapterFailure("service required forced termination; coverage may be incomplete");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new AdapterFailure(PricesAdapter.interruption(), interrupted);
            }
        }
        if (toolchain.container() && serviceStarted) {
            compose.run("stop", "-t", "30", "prices");
        }
    }

    private void collect() throws IOException {
        Path lcov = output.resolve("coverage.lcov");
        if (backend.jvm()) {
            Files.writeString(lcov, JvmCoverage.lcov(profile.resolve("service.exec"), toolchain.classes(backend),
                    toolchain.sources(backend)), StandardCharsets.UTF_8);
        } else {
            List<String> profiles;
            try (Stream<Path> files = Files.list(profile)) {
                profiles = files.filter(path -> path.toString().endsWith(".profraw")).map(Path::toString).sorted().toList();
            }
            if (profiles.isEmpty()) {
                throw new AdapterFailure("service did not produce LLVM coverage profiles");
            }
            String profileData = "llvm-profdata";
            String llvmCov = "llvm-cov";
            if (backend == Backend.RUST) {
                Path tools = output.resolve("rust-tools.txt");
                toolchain.run(backend, List.of("rustc", "--print", "target-libdir"), null, Map.of(), tools);
                Path libraries = Path.of(Files.readString(tools, StandardCharsets.UTF_8).strip());
                Path bin = Objects.requireNonNullElse(libraries.getParent(), libraries).resolve("bin");
                profileData = bin.resolve("llvm-profdata").toString();
                llvmCov = bin.resolve("llvm-cov").toString();
            }
            Path merged = profile.resolve("coverage.profdata");
            List<String> merge = new ArrayList<>(List.of(profileData, "merge", "-sparse", "-o", merged.toString()));
            merge.addAll(profiles);
            toolchain.run(backend, merge, null, Map.of(), null);
            Files.writeString(lcov, "", StandardCharsets.UTF_8);
            toolchain.run(backend, List.of(llvmCov, "export", toolchain.binary(backend).toString(),
                    "-instr-profile=" + merged, "-format=lcov",
                    "-ignore-filename-regex=(_deps|/usr/|/rustc/|/tests/|/test/cherry-test)"), null, Map.of(), lcov);
        }
        if (!Files.isRegularFile(lcov) || !Files.readString(lcov, StandardCharsets.UTF_8).contains("DA:")) {
            throw new AdapterFailure("service coverage is empty");
        }
        coverage.add(lcov.toString());
    }

    private ObjectNode response() {
        ObjectNode response = Http.JSON.createObjectNode();
        response.put("protocol", 1);
        response.put("success", !tests.isEmpty() && diagnostics.isEmpty() && tests.stream().allMatch(TestRecord::passed));
        ArrayNode testArray = response.putArray("tests");
        for (TestRecord test : tests) {
            ObjectNode node = testArray.addObject();
            node.put("name", test.name());
            node.put("status", test.passed() ? "passed" : "failed");
            node.put("duration_ms", test.durationMs());
            String message = test.message();
            if (message != null) {
                node.put("message", message);
            }
            ArrayNode attachments = node.putArray("attachments");
            for (TestRecord.Attachment attachment : test.attachments()) {
                ObjectNode entry = attachments.addObject();
                entry.put("name", attachment.name());
                entry.put("path", attachment.path());
                entry.put("media_type", attachment.mediaType());
            }
        }
        ArrayNode coverageArray = response.putArray("coverage");
        coverage.forEach(coverageArray::add);
        ArrayNode diagnosticArray = response.putArray("diagnostics");
        diagnostics.forEach(diagnosticArray::add);
        return response;
    }

    static String message(Throwable failure) {
        return String.valueOf(failure.getMessage());
    }

    private static String hex(int bytes) {
        byte[] random = new byte[bytes];
        RANDOM.nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private static Map<String, String> securityHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-content-type-options", "nosniff");
        headers.put("x-frame-options", "DENY");
        headers.put("referrer-policy", "no-referrer");
        headers.put("content-security-policy", "default-src 'none'");
        headers.put("strict-transport-security", "max-age=31536000; includeSubDomains");
        return headers;
    }
}
