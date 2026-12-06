package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

final class Toolchain {
    private static final Duration TIMEOUT = Duration.ofMinutes(30);
    private final Path root;
    private final Path mount;
    private final String execution;
    private final Path log;
    private final Path cache;

    Toolchain(Path root, String execution, Path log) {
        this.root = root.toAbsolutePath().normalize();
        Path parent = this.root.getParent();
        Path grandparent = parent == null ? null : parent.getParent();
        this.mount = grandparent == null ? this.root : grandparent;
        this.execution = execution;
        this.log = log;
        this.cache = this.root.resolve("target/polyglot").resolve(execution);
        try {
            Files.createDirectories(cache);
        } catch (IOException failure) {
            throw new AdapterFailure("create " + cache + ": " + failure.getMessage(), failure);
        }
    }

    Path root() {
        return root;
    }

    Path mount() {
        return mount;
    }

    Path cache() {
        return cache;
    }

    boolean container() {
        return execution.equals("container");
    }

    void run(Backend backend, List<String> arguments, @Nullable Path cwd, Map<String, String> environment,
            @Nullable Path stdout) {
        Path directory = cwd == null ? root : cwd;
        List<String> command = new ArrayList<>();
        if (container()) {
            command.addAll(List.of("docker", "run", "--rm", "--init", "--label", "cherry-test.polyglot=toolchain",
                    "-v", mount + ":" + mount, "-w", directory.toString()));
            if (!backend.cacheVolume().isEmpty()) {
                command.addAll(List.of("-v", backend.cacheVolume()));
            }
            environment.forEach((key, value) -> command.addAll(List.of("-e", key + "=" + value)));
            command.add(backend.image());
        }
        command.addAll(arguments);
        Commands.run(command, directory, container() ? Map.of() : environment, log, stdout, TIMEOUT);
    }

    List<String> build(Backend backend) {
        Path directory = cache.resolve(backend.option());
        Path project = root.resolve(backend.packageName());
        createDirectories(directory);
        return switch (backend) {
            case RUST -> {
                run(backend, List.of("cargo", "build", "--locked", "--manifest-path", root.resolve("Cargo.toml").toString(),
                        "--package", backend.packageName()), null, Map.of(
                                "CARGO_TARGET_DIR", directory.toString(),
                                "RUSTFLAGS", "-Cinstrument-coverage",
                                "LLVM_PROFILE_FILE", directory.resolve("build-%p.profraw").toString()), null);
                yield List.of(directory.resolve("debug").resolve(backend.packageName()).toString());
            }
            case JAVA -> {
                run(backend, List.of("mvn", "-B", "-ntp", "package", "-DskipTests",
                        "-Dtestit.buildDirectory=" + directory), project, Map.of(), null);
                yield List.of("java", "-jar", directory.resolve(backend.packageName() + "-0.1.0.jar").toString());
            }
            case JAVA_GRADLE -> {
                run(backend, List.of("gradle", "--no-daemon", "--console=plain", "bootJar",
                        "-PtestItBuildDir=" + directory), project, Map.of(), null);
                yield List.of("java", "-jar", bootJar(directory.resolve("libs")).toString());
            }
            case C, CPP -> {
                run(backend, List.of("cmake", "-S", project.toString(), "-B", directory.toString(),
                        "-DCHERRY_TEST_COVERAGE=ON", "-DCMAKE_C_COMPILER=clang", "-DCMAKE_CXX_COMPILER=clang++"),
                        null, Map.of(), null);
                run(backend, List.of("cmake", "--build", directory.toString(), "--parallel", "2"), null, Map.of(), null);
                yield List.of(directory.resolve("prices").toString());
            }
        };
    }

    List<String> buildWalletApi() {
        Path directory = cache.resolve("java-api");
        createDirectories(directory);
        run(Backend.JAVA, List.of("mvn", "-B", "-ntp", "package", "-DskipCherryTest", "-Dmaven.test.skip=true",
                "-Dtestit.buildDirectory=" + directory), root.resolve("mini-java-api"), Map.of(), null);
        return List.of("java", "-jar", directory.resolve("mini-java-api.jar").toString());
    }

    Path classes(Backend backend) {
        Path directory = cache.resolve(backend.option());
        return backend == Backend.JAVA ? directory.resolve("classes") : directory.resolve("classes/java/main");
    }

    Path sources(Backend backend) {
        return root.resolve(backend.packageName()).resolve("src/main/java");
    }

    Path binary(Backend backend) {
        Path directory = cache.resolve(backend.option());
        return backend == Backend.RUST ? directory.resolve("debug").resolve(backend.packageName())
                : directory.resolve("prices");
    }

    private static Path bootJar(Path libraries) {
        List<Path> jars;
        try (Stream<Path> files = Files.list(libraries)) {
            jars = files.filter(path -> path.toString().endsWith(".jar"))
                    .filter(path -> !path.getFileName().toString().endsWith("-plain.jar"))
                    .toList();
        } catch (IOException failure) {
            throw new AdapterFailure("list " + libraries + ": " + failure.getMessage(), failure);
        }
        if (jars.size() != 1) {
            throw new AdapterFailure("expected one Spring Boot executable jar");
        }
        return jars.getFirst();
    }

    private static void createDirectories(Path directory) {
        try {
            Files.createDirectories(directory);
        } catch (IOException failure) {
            throw new AdapterFailure("create " + directory + ": " + failure.getMessage(), failure);
        }
    }
}
