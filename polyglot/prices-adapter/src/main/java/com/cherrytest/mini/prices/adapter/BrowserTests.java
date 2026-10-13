package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class BrowserTests {
    private static final String BROWSER_IMAGE = "cherry-test-browser:1.64.0";
    private static final int RSA_BITS = 2048;
    private static final Duration PLAYWRIGHT_TIMEOUT = Duration.ofMinutes(5);

    private BrowserTests() {}

    static void run(PriceRun run) throws IOException {
        List<String> api = run.toolchain().buildWalletApi();
        String mount = run.toolchain().mount() + ":" + run.toolchain().mount();
        ObjectNode services = run.compose().services();
        ((ObjectNode) services.get("upstream")).putObject("environment").put("TEST_RSA_MODULUS", modulus());
        run.compose().write();
        run.compose().run("up", "-d", "--wait", "upstream");
        Map<String, String> apiEnvironment = new LinkedHashMap<>();
        apiEnvironment.put("DATABASE_URL", "postgresql://mini:${POLYGLOT_DATABASE_PASSWORD}@db:5432/mini");
        apiEnvironment.put("MCAP_URL", "http://prices:3001");
        apiEnvironment.put("BLOCKCHAIN_API_BASE", "http://upstream:8080");
        apiEnvironment.put("OKTA_ISSUER", "http://upstream:8080");
        apiEnvironment.put("OKTA_AUDIENCE", "mini-java-api");
        apiEnvironment.put("RUST_LOG", "warn");
        Map<String, String> browserEnvironment = new LinkedHashMap<>();
        browserEnvironment.put("CHERRY_TEST_PHASE", run.phase());
        browserEnvironment.put("MINI_BROWSER_REPORT", run.output().resolve("browser.json").toString());
        browserEnvironment.put("MINI_BROWSER_OUTPUT", run.output().resolve("browser-artifacts").toString());
        browserEnvironment.put("MINI_SNAPSHOT_DIR", run.root().resolve("polyglot/browser/snapshots").toString());
        browserEnvironment.put("CHERRY_TEST_UPDATE_SNAPSHOTS",
                System.getenv().getOrDefault("CHERRY_TEST_UPDATE_SNAPSHOTS", "0"));
        if (run.toolchain().container()) {
            ObjectNode wallet = services.putObject("api");
            wallet.put("image", Backend.JAVA.image());
            ArrayNode walletCommand = wallet.putArray("command");
            api.forEach(walletCommand::add);
            wallet.putArray("volumes").add(mount);
            ObjectNode walletEnvironment = wallet.putObject("environment");
            apiEnvironment.forEach(walletEnvironment::put);
            walletEnvironment.put("MINI_JAVA_ADDR", "0.0.0.0:3000");
            wallet.putArray("ports").add("127.0.0.1::3000");
            PriceRun.healthcheck(wallet, List.of("CMD", "curl", "-fsS", "http://127.0.0.1:3000/health"), "2s", 60);
            for (String framework : List.of("react", "vue")) {
                ObjectNode web = services.putObject(framework);
                web.put("image", BROWSER_IMAGE);
                web.put("working_dir", "/opt/mini/mini-ts-web-" + framework);
                ArrayNode vite = web.putArray("command");
                List.of("node", "node_modules/vite/bin/vite.js", "--host", "0.0.0.0", "--port", "4173").forEach(vite::add);
                web.putObject("environment").put("MINI_API_URL", "http://api:3000");
                PriceRun.healthcheck(web, List.of("CMD", "curl", "-fsS", "http://127.0.0.1:4173"), "2s", 30);
                browserEnvironment.put("MINI_" + framework.toUpperCase(Locale.ROOT) + "_URL", "http://" + framework + ":4173/");
            }
            ObjectNode browser = services.putObject("browser");
            browser.put("image", BROWSER_IMAGE);
            browser.put("init", true);
            browser.put("working_dir", "/opt/mini/polyglot/browser");
            browser.putArray("volumes").add(mount);
            ObjectNode environment = browser.putObject("environment");
            browserEnvironment.forEach(environment::put);
            ArrayNode command = browser.putArray("command");
            List.of("node", "node_modules/@playwright/test/cli.js", "test").forEach(command::add);
            browser.put("shm_size", "1gb");
            run.compose().write();
            run.compose().run("up", "-d", "--wait", "api", "react", "vue");
            try {
                run.compose().run("run", "--rm", "-T", "--no-deps", "browser");
            } catch (AdapterFailure failure) {
                if (!Files.isRegularFile(run.output().resolve("browser.json"))) {
                    throw failure;
                }
                run.diagnostics().add("Playwright exited with status " + exitStatus(failure));
            }
        } else {
            int apiPort = PriceRun.freePort();
            Map<String, String> environment = new LinkedHashMap<>(apiEnvironment);
            environment.put("DATABASE_URL", run.compose().endpoint("db", 5432)
                    .replace("http://", "postgresql://mini:" + run.password() + "@") + "/mini");
            environment.put("MCAP_URL", run.url());
            environment.put("BLOCKCHAIN_API_BASE", run.compose().endpoint("upstream", 8080));
            environment.put("OKTA_ISSUER", run.compose().endpoint("upstream", 8080));
            environment.put("MINI_JAVA_ADDR", "127.0.0.1:" + apiPort);
            run.track(Commands.spawn(api, run.root(), environment, run.log()));
            Http.waitHealthy("http://127.0.0.1:" + apiPort + "/health");
            for (String framework : List.of("react", "vue")) {
                int port = PriceRun.freePort();
                run.track(Commands.spawn(
                        List.of("node", "node_modules/vite/bin/vite.js", "--host", "0.0.0.0", "--port", Integer.toString(port)),
                        run.root().resolve("mini-ts-web-" + framework),
                        Map.of("MINI_API_URL", "http://127.0.0.1:" + apiPort),
                        run.log()));
                browserEnvironment.put("MINI_" + framework.toUpperCase(Locale.ROOT) + "_URL", "http://127.0.0.1:" + port + "/");
                Http.waitHealthy("http://127.0.0.1:" + port + "/");
            }
            List<String> command = new ArrayList<>(List.of("docker", "run", "--rm", "--init", "--add-host",
                    "host.docker.internal:host-gateway", "--shm-size", "1gb", "-v", mount, "-w",
                    "/opt/mini/polyglot/browser"));
            browserEnvironment.forEach((key, value) -> command.addAll(List.of("-e",
                    key + "=" + value.replace("127.0.0.1:", "host.docker.internal:"))));
            command.addAll(List.of(BROWSER_IMAGE, "node", "node_modules/@playwright/test/cli.js", "test"));
            int status = Commands.status(command, run.root(), Map.of(), run.log(), PLAYWRIGHT_TIMEOUT);
            if (status != 0) {
                run.diagnostics().add("Playwright exited with status " + status);
            }
        }
        JsonNode report = Http.JSON.readTree(Files.readString(run.output().resolve("browser.json"), StandardCharsets.UTF_8));
        BrowserReport.Parsed parsed = BrowserReport.parse(report, run.root(), run.output(), run.tests().size());
        run.tests().addAll(parsed.tests());
        run.diagnostics().addAll(parsed.errors());
    }

    static String modulus() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(RSA_BITS);
            byte[] bytes = ((RSAPublicKey) generator.generateKeyPair().getPublic()).getModulus().toByteArray();
            byte[] unsigned = bytes.length > 1 && bytes[0] == 0 ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("RSA is required by every Java platform", missing);
        }
    }

    private static String exitStatus(AdapterFailure failure) {
        String message = String.valueOf(failure.getMessage());
        String marker = "returned non-zero exit status ";
        int index = message.lastIndexOf(marker);
        return index < 0 ? message : message.substring(index + marker.length()).replaceAll("\\.$", "");
    }
}
