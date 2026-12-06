package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

final class Compose {
    private static final Duration TIMEOUT = Duration.ofMinutes(3);
    private final String project;
    private final Path file;
    private final Path root;
    private final Path log;
    private final Map<String, String> environment;
    private final ObjectNode services = Http.JSON.createObjectNode();

    Compose(String project, Path file, Path root, Path log, Map<String, String> environment) {
        this.project = project;
        this.file = file;
        this.root = root;
        this.log = log;
        this.environment = Map.copyOf(environment);
    }

    ObjectNode services() {
        return services;
    }

    void write() {
        ObjectNode document = Http.JSON.createObjectNode();
        document.set("services", services);
        try {
            Files.writeString(file, Http.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(document),
                    StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AdapterFailure("write " + file + ": " + failure.getMessage(), failure);
        }
    }

    void run(String... arguments) {
        Commands.run(command(arguments), root, environment, log, null, TIMEOUT);
    }

    String capture(String... arguments) {
        return Commands.capture(command(arguments), root, environment, log, TIMEOUT);
    }

    String endpoint(String service, int port) {
        String value = capture("port", service, Integer.toString(port)).lines().findFirst().orElse("");
        return "http://127.0.0.1:" + value.substring(value.lastIndexOf(':') + 1);
    }

    String sql(String statement) {
        return capture("exec", "-T", "db", "psql", "-U", "mini", "-d", "mini", "-v", "ON_ERROR_STOP=1", "-Atc",
                statement);
    }

    private List<String> command(String... arguments) {
        List<String> command = new ArrayList<>(List.of("docker", "compose", "--project-name", project, "-f",
                file.toString()));
        command.addAll(List.of(arguments));
        return command;
    }
}
