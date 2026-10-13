package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

final class Commands {
    private Commands() {}

    static void run(List<String> argv, Path cwd, Map<String, String> environment, Path log, @Nullable Path stdout,
            Duration timeout) {
        ProcessBuilder builder = builder(argv, cwd, environment);
        builder.redirectError(ProcessBuilder.Redirect.appendTo(log.toFile()));
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo((stdout == null ? log : stdout).toFile()));
        finish(argv, start(argv, builder), timeout);
    }

    static String capture(List<String> argv, Path cwd, Map<String, String> environment, Path log, Duration timeout) {
        ProcessBuilder builder = builder(argv, cwd, environment);
        builder.redirectError(ProcessBuilder.Redirect.appendTo(log.toFile()));
        Process process = start(argv, builder);
        byte[] output;
        try {
            output = process.getInputStream().readAllBytes();
        } catch (IOException failure) {
            process.destroyForcibly();
            throw new AdapterFailure("read output of " + repr(argv) + ": " + failure.getMessage(), failure);
        }
        finish(argv, process, timeout);
        return new String(output, StandardCharsets.UTF_8).strip();
    }

    static Process spawn(List<String> argv, Path cwd, Map<String, String> environment, Path log) {
        ProcessBuilder builder = builder(argv, cwd, environment);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        return start(argv, builder);
    }

    static int status(List<String> argv, Path cwd, Map<String, String> environment, Path log, Duration timeout) {
        ProcessBuilder builder = builder(argv, cwd, environment);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        Process process = start(argv, builder);
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new AdapterFailure("Command " + repr(argv) + " timed out after " + timeout.toSeconds() + " seconds");
            }
            return process.exitValue();
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new AdapterFailure(PricesAdapter.interruption(), interrupted);
        }
    }

    static String repr(List<String> argv) {
        return "'" + argv.stream().map(Commands::quoted).collect(Collectors.joining(", ", "[", "]")) + "'";
    }

    static String quoted(String value) {
        if (value.contains("'") && !value.contains("\"")) {
            return "\"" + value + "\"";
        }
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static ProcessBuilder builder(List<String> argv, Path cwd, Map<String, String> environment) {
        ProcessBuilder builder = new ProcessBuilder(argv).directory(cwd.toFile());
        builder.environment().putAll(environment);
        builder.redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()));
        return builder;
    }

    private static Process start(List<String> argv, ProcessBuilder builder) {
        try {
            return builder.start();
        } catch (IOException failure) {
            throw new AdapterFailure("[Errno 2] No such file or directory: '" + argv.getFirst() + "'", failure);
        }
    }

    private static void finish(List<String> argv, Process process, Duration timeout) {
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new AdapterFailure("Command " + repr(argv) + " timed out after " + timeout.toSeconds() + " seconds");
            }
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new AdapterFailure(PricesAdapter.interruption(), interrupted);
        }
        if (process.exitValue() != 0) {
            throw new AdapterFailure(
                    "Command " + repr(argv) + " returned non-zero exit status " + process.exitValue() + ".");
        }
    }
}
