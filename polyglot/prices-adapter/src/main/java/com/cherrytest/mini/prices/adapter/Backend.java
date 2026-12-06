package com.cherrytest.mini.prices.adapter;

import java.util.Arrays;
import java.util.Locale;

enum Backend {
    RUST("cherry-test-rust:1.96.0", "mini-rs-lib-mcap"),
    JAVA("maven:3.9.11-eclipse-temurin-25", "mini-java-spring-mcap"),
    JAVA_GRADLE("gradle:9.3.1-jdk25-noble", "mini-java-gradle-mcap"),
    C("cherry-test-native:bookworm", "mini-c-mcap"),
    CPP("cherry-test-native:bookworm", "mini-cpp-mcap");

    private final String image;
    private final String packageName;

    Backend(String image, String packageName) {
        this.image = image;
        this.packageName = packageName;
    }

    static Backend of(String option) {
        return Arrays.stream(values())
                .filter(backend -> backend.option().equals(option))
                .findFirst()
                .orElseThrow(() -> new AdapterFailure("unknown sample backend"));
    }

    String option() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    String image() {
        return image;
    }

    String packageName() {
        return packageName;
    }

    boolean jvm() {
        return this == JAVA || this == JAVA_GRADLE;
    }

    String cacheVolume() {
        return switch (this) {
            case RUST -> "cherry-test-polyglot-cargo:/usr/local/cargo/registry";
            case JAVA -> "cherry-test-polyglot-maven:/root/.m2";
            case JAVA_GRADLE -> "cherry-test-polyglot-gradle:/home/gradle/.gradle";
            case C, CPP -> "";
        };
    }
}
