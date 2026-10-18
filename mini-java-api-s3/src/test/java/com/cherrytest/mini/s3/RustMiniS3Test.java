package com.cherrytest.mini.s3;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

/**
 * The same suite against mini-rs-api-s3, and the shared file read across languages. Runs when the
 * Rust binary exists: {@code cargo build --release -p mini-rs-api-s3} in the Rust edition, or point
 * {@code -Dmini.rs.api.s3.bin} / {@code MINI_RS_API_S3_BIN} at it.
 */
@EnabledIf("binaryExists")
class RustMiniS3Test extends S3Conformance {
  private static final Pattern LISTENING = Pattern.compile("listening on (http://\\S+)");
  static Process process;
  static URI endpoint;

  static Optional<Path> binary() {
    var configured = Optional.ofNullable(System.getenv("MINI_RS_API_S3_BIN")).or(() -> Optional.ofNullable(System.getProperty("mini.rs.api.s3.bin")));
    return configured.map(Path::of).filter(Files::isExecutable);
  }

  static boolean binaryExists() {
    return binary().isPresent();
  }

  /** Starts the Rust server on a free port and returns its endpoint, read from its first line of output. */
  static Started launch(List<String> args) throws IOException {
    var command = new java.util.ArrayList<String>(List.of(binary().orElseThrow().toString(), "--addr", "127.0.0.1:0"));
    command.addAll(args);
    var started = new ProcessBuilder(command).redirectErrorStream(true).start();
    var reader = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8));
    var line = reader.readLine();
    var matcher = LISTENING.matcher(line == null ? "" : line);
    if (!matcher.find()) {
      started.destroyForcibly();
      throw new IOException("mini-rs-api-s3 did not start: " + line);
    }
    return new Started(started, URI.create(matcher.group(1)));
  }

  record Started(Process process, URI endpoint) implements AutoCloseable {
    @Override
    public void close() {
      process.destroy();
      try {
        process.waitFor();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @BeforeAll
  static void start() throws IOException {
    var started = launch(List.of("--memory"));
    process = started.process();
    endpoint = started.endpoint();
  }

  @AfterAll
  static void stop() {
    process.destroy();
  }

  @Override
  URI endpoint() {
    return endpoint;
  }

  @Test
  void javaAndRustShareTheSameFile(@TempDir Path dir) throws IOException {
    var file = dir.resolve("shared.db");
    try (var java = MiniS3.start(file)) {
      new MiniS3Test.MiniClient(java.endpoint()).put("/jug/from%20java", "text/plain; charset=utf-8", "scritto da Java è");
    }
    try (var rust = launch(List.of("--file", file.toString()))) {
      var client = new MiniS3Test.MiniClient(rust.endpoint());
      assertThat(client.get("/jug/from%20java").body()).isEqualTo("scritto da Java è");
      client.put("/jug/from%20rust", "application/json", "{\"by\":\"rust\"}");
    }
    try (var java = MiniS3.start(file)) {
      var client = new MiniS3Test.MiniClient(java.endpoint());
      var response = client.get("/jug/from%20rust");
      assertThat(response.body()).isEqualTo("{\"by\":\"rust\"}");
      assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
    }
  }
}
