package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

final class BrowserReport {
    private BrowserReport() {}

    record Parsed(List<TestRecord> tests, List<String> errors) {}

    static Parsed parse(JsonNode report, Path root, Path output, int existingTests) throws IOException {
        List<TestRecord> tests = new ArrayList<>();
        collect(report, root, output, existingTests, tests);
        List<String> errors = new ArrayList<>();
        for (JsonNode error : report.path("errors")) {
            errors.add(error.has("message") ? error.get("message").asString() : Http.JSON.writeValueAsString(error));
        }
        return new Parsed(List.copyOf(tests), List.copyOf(errors));
    }

    private static void collect(JsonNode suite, Path root, Path output, int existingTests, List<TestRecord> tests)
            throws IOException {
        for (JsonNode spec : suite.path("specs")) {
            for (JsonNode test : spec.path("tests")) {
                JsonNode results = test.path("results");
                List<TestRecord.Attachment> attachments = new ArrayList<>();
                for (JsonNode result : results) {
                    for (JsonNode attachment : result.path("attachments")) {
                        if (attachment.has("path")) {
                            attachments.add(attachment(attachment, root, output, existingTests + tests.size(),
                                    attachments.size()));
                        }
                    }
                }
                boolean passed = test.path("status").asString("").equals("expected")
                        && !results.isEmpty()
                        && results.valueStream().allMatch(result -> result.path("status").asString("").equals("passed"));
                long duration = results.valueStream().mapToLong(result -> result.path("duration").asLong(0)).sum();
                String message = results.valueStream()
                        .flatMap(result -> result.path("errors").valueStream())
                        .map(error -> error.path("message").asString(""))
                        .collect(Collectors.joining("\n"));
                tests.add(new TestRecord(spec.path("title").asString(""), passed, duration, message, attachments));
            }
        }
        for (JsonNode child : suite.path("suites")) {
            collect(child, root, output, existingTests, tests);
        }
    }

    private static TestRecord.Attachment attachment(JsonNode attachment, Path root, Path output, int testIndex,
            int attachmentIndex) throws IOException {
        Path path = Path.of(attachment.get("path").asString()).toRealPath();
        Path realRoot = root.toRealPath();
        if (!path.startsWith(realRoot)) {
            throw new AdapterFailure("'" + path + "' is not in the subpath of '" + realRoot + "'");
        }
        Path realOutput = output.toRealPath();
        if (!path.startsWith(realOutput) || path.equals(realOutput)) {
            Path imported = output.resolve("browser-artifacts/imported");
            Files.createDirectories(imported);
            Path destination = imported.resolve(testIndex + "-" + attachmentIndex + "-" + path.getFileName());
            Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
            path = destination;
        }
        return new TestRecord.Attachment(attachment.path("name").asString(""), path.toString(),
                attachment.path("contentType").asString(""));
    }
}
