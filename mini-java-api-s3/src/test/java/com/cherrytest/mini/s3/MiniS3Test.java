package com.cherrytest.mini.s3;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The conformance suite against the Java server, plus what only the Java side can check directly. */
class MiniS3Test extends S3Conformance {
  static MiniS3 server;

  @BeforeAll
  static void start() throws IOException {
    server = MiniS3.inMemory();
  }

  @AfterAll
  static void stop() {
    server.close();
  }

  @Override
  URI endpoint() {
    return server.endpoint();
  }

  @Test
  void theFileSurvivesARestartAndIsCompacted(@TempDir Path dir) throws IOException {
    var file = dir.resolve("data.db");
    try (var mini = MiniS3.start(file)) {
      var client = new MiniClient(mini.endpoint());
      client.put("/jug/a%20b%09c", "text/plain; charset=utf-8", "ciao è");
      for (int i = 0; i < 5; i++) client.put("/jug/counter", "text/plain", "v" + i);
      client.delete("/jug/counter");
    }
    var written = Files.readString(file);
    assertThat(written).startsWith("MINI-S3 1\nB\tjug\n").contains("P\tjug\ta%20b%09c\ttext/plain%3B%20charset%3Dutf-8\t");
    assertThat(written.lines()).as("header, bucket, 1 + 5 puts, 1 delete").hasSize(9);

    try (var mini = MiniS3.start(file)) {
      var client = new MiniClient(mini.endpoint());
      assertThat(client.get("/jug/a%20b%09c").body()).isEqualTo("ciao è");
      assertThat(client.get("/jug/counter").statusCode()).isEqualTo(404);
    }
    assertThat(Files.readString(file).lines()).as("superseded records compacted at start").hasSize(3);
  }

  @Test
  void aTruncatedLastLineIsIgnored(@TempDir Path dir) throws IOException {
    var file = dir.resolve("data.db");
    Files.writeString(file, "MINI-S3 1\nB\tjug\nP\tjug\tok\ttext/plain\t444bcb3a3fcf8389296c49467f27e1d6\t0\tb2s=\nP\tjug\tbroken\ttext/pl");
    try (var mini = MiniS3.start(file)) {
      var client = new MiniClient(mini.endpoint());
      assertThat(client.get("/jug/ok").body()).isEqualTo("ok");
      assertThat(client.get("/jug/broken").statusCode()).isEqualTo(404);
    }
    assertThat(Files.readString(file)).doesNotContain("broken");
  }

  @Test
  void healthAndVirtualHostAddressing() throws IOException {
    var client = new MiniClient(server.endpoint());
    assertThat(client.get("/health").body()).isEqualTo("{\"status\":\"ok\"}");
    client.put("/vhost/key", "text/plain", "via path");
    // java.net.http refuses to set Host, so speak HTTP/1.1 directly.
    try (var socket = new java.net.Socket(java.net.InetAddress.getLoopbackAddress(), server.port())) {
      socket.getOutputStream().write(("GET /key HTTP/1.1\r\nHost: vhost.localhost:" + server.port() + "\r\nConnection: close\r\n\r\n")
          .getBytes(StandardCharsets.US_ASCII));
      var response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertThat(response).startsWith("HTTP/1.1 200").endsWith("via path");
    }
  }

  @Test
  void encodingHelpersMatchTheFileFormat() {
    assertThat(MiniS3.encode("a b/ç\t%")).isEqualTo("a%20b/%C3%A7%09%25");
    assertThat(MiniS3.decode("a%20b/%C3%A7%09%25")).isEqualTo("a b/ç\t%");
    assertThat(MiniS3.decode("100%")).isEqualTo("100%");
    assertThat(MiniS3.split("a\t\tb\t", '\t')).containsExactly("a", "", "b", "");
    var chunked = "5;chunk-signature=x\r\nhello\r\n0;chunk-signature=y\r\nx-amz-checksum-crc32:NhCmhg==\r\n\r\n";
    assertThat(new String(MiniS3.awsChunked(chunked.getBytes(StandardCharsets.US_ASCII)), StandardCharsets.US_ASCII)).isEqualTo("hello");
  }

  /** Plain HTTP, no SDK: what curl would do. */
  record MiniClient(URI endpoint) {
    static final HttpClient HTTP = HttpClient.newHttpClient();

    HttpResponse<String> send(HttpRequest.Builder request) throws IOException {
      try {
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException(e);
      }
    }

    void put(String path, String contentType, String body) throws IOException {
      send(HttpRequest.newBuilder(endpoint.resolve(path)).header("Content-Type", contentType)
          .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    HttpResponse<String> get(String path) throws IOException {
      return send(HttpRequest.newBuilder(endpoint.resolve(path)).GET());
    }

    void delete(String path) throws IOException {
      send(HttpRequest.newBuilder(endpoint.resolve(path)).DELETE());
    }
  }
}
