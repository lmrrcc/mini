package com.cherrytest.mini.s3;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * mini-java-api-s3: an S3-compatible server for tests, in one file and with the JDK only. Objects
 * live in memory and in a single append-only text file (see FORMAT.md), shared with mini-rs-api-s3:
 * either server restarts from the file the other wrote.
 *
 * <p>Supported: ListBuckets, CreateBucket, HeadBucket, DeleteBucket, PutObject (with
 * {@code If-None-Match: *} and {@code If-Match}), GetObject, HeadObject, DeleteObject,
 * ListObjectsV2/V1 (prefix, delimiter, start-after, continuation, encoding-type=url), and
 * {@code GET /health}. Path-style and {@code bucket.localhost} virtual-host addressing; aws-chunked
 * uploads. Signatures are not checked: never expose it beyond localhost or a test network.
 *
 * <pre>
 *   java MiniS3.java --addr 127.0.0.1:3200 --file mini-s3.db
 *   MINI_S3_API_ADDR=0.0.0.0:3200 MINI_S3_FILE= java -jar mini-java-api-s3.jar   (empty file = memory)
 * </pre>
 */
public final class MiniS3 implements AutoCloseable {
  private static final String XMLNS = "http://s3.amazonaws.com/doc/2006-03-01/";
  private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
  private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
      .withZone(ZoneOffset.UTC);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Store store;
  private final HttpServer server;
  private final ExecutorService executor;

  private MiniS3(Store store, HttpServer server, ExecutorService executor) {
    this.store = store;
    this.server = server;
    this.executor = executor;
  }

  /** Starts on {@code host:port} (port 0 picks a free one), persisting to {@code file} or only in memory. */
  public static MiniS3 start(String host, int port, Optional<Path> file, boolean fsync) throws IOException {
    var store = new Store(file, fsync);
    var server = HttpServer.create(new InetSocketAddress(host, port), 128);
    var executor = Executors.newVirtualThreadPerTaskExecutor();
    var mini = new MiniS3(store, server, executor);
    server.createContext("/", mini::handle);
    server.setExecutor(executor);
    server.start();
    return mini;
  }

  /** On a free local port, persisting to {@code file}. */
  public static MiniS3 start(Path file) throws IOException {
    return start("127.0.0.1", 0, Optional.of(file), false);
  }

  /** On a free local port, in memory only. */
  public static MiniS3 inMemory() throws IOException {
    return start("127.0.0.1", 0, Optional.empty(), false);
  }

  public int port() {
    return server.getAddress().getPort();
  }

  public URI endpoint() {
    return URI.create("http://127.0.0.1:" + port());
  }

  @Override
  public void close() {
    server.stop(0);
    executor.close();
    store.close();
  }

  public static void main(String[] args) throws IOException {
    var env = System.getenv();
    var addr = env.getOrDefault("MINI_S3_API_ADDR", "127.0.0.1:3200");
    var fileSetting = env.getOrDefault("MINI_S3_FILE", "mini-s3.db");
    Optional<Path> file = fileSetting.isEmpty() ? Optional.empty() : Optional.of(Path.of(fileSetting));
    var fsync = "1".equals(env.get("MINI_S3_FSYNC"));
    for (int i = 0; i < args.length; i++) {
      var hasValue = i + 1 < args.length;
      switch (args[i]) {
        case "--addr" -> {
          if (!hasValue) usage();
          addr = args[++i];
        }
        case "--file" -> {
          if (!hasValue) usage();
          file = Optional.of(Path.of(args[++i]));
        }
        case "--memory" -> file = Optional.empty();
        case "--fsync" -> fsync = true;
        default -> usage();
      }
    }
    var colon = addr.lastIndexOf(':');
    if (colon < 0) usage();
    var mini = start(addr.substring(0, colon), Integer.parseInt(addr.substring(colon + 1)), file, fsync);
    System.out.println("mini-java-api-s3 listening on http://" + addr.substring(0, colon) + ":" + mini.port()
        + file.map(f -> " file " + f).orElse(" in memory"));
    Runtime.getRuntime().addShutdownHook(new Thread(mini::close));
  }

  private static void usage() {
    System.err.println("usage: MiniS3 [--addr 127.0.0.1:3200] [--file mini-s3.db | --memory] [--fsync]");
    System.err.println("env:   MINI_S3_API_ADDR, MINI_S3_FILE (empty = memory), MINI_S3_FSYNC=1");
    System.exit(2);
  }

  // ---------------------------------------------------------------- HTTP

  @SuppressWarnings("ArrayRecordComponent") // bodies are never compared or hashed
  private record Response(int status, byte[] body, Map<String, String> headers) {
    static Response empty(int status) {
      return new Response(status, new byte[0], new LinkedHashMap<>());
    }

    static Response of(int status, String contentType, String body) {
      var headers = new LinkedHashMap<String, String>();
      headers.put("Content-Type", contentType);
      return new Response(status, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    static Response error(int status, String code, String message, String resource) {
      return of(status, "application/xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code + "</Code><Message>"
          + escape(message) + "</Message><Resource>" + escape(resource) + "</Resource><RequestId>" + requestId()
          + "</RequestId></Error>");
    }
  }

  private void handle(HttpExchange exchange) throws IOException {
    Response response;
    try {
      response = route(exchange);
    } catch (RuntimeException e) {
      response = Response.error(500, "InternalError", String.valueOf(e.getMessage()), exchange.getRequestURI().getRawPath());
    }
    var headers = exchange.getResponseHeaders();
    headers.set("x-amz-request-id", requestId());
    headers.set("Server", "mini-java-api-s3");
    response.headers().forEach(headers::set);
    var head = exchange.getRequestMethod().equals("HEAD");
    if (head || response.status() == 204 || response.status() == 304 || response.body().length == 0) {
      exchange.sendResponseHeaders(response.status(), -1);
    } else {
      exchange.sendResponseHeaders(response.status(), response.body().length);
      try (var out = exchange.getResponseBody()) {
        out.write(response.body());
      }
    }
    exchange.close();
  }

  private Response route(HttpExchange exchange) throws IOException {
    var method = exchange.getRequestMethod();
    var uri = exchange.getRequestURI();
    var rawQuery = uri.getRawQuery();
    var query = query(rawQuery == null ? "" : rawQuery);
    var path = uri.getRawPath();
    var headers = exchange.getRequestHeaders();
    if (method.equals("GET") && path.equals("/health") && query.isEmpty()) {
      return Response.of(200, "application/json", "{\"status\":\"ok\"}");
    }
    String bucket;
    String key;
    var hostBucket = virtualHostBucket(header(headers, "Host"));
    if (hostBucket.isPresent()) {
      bucket = hostBucket.get();
      key = path.length() > 1 ? decode(path.substring(1)) : "";
    } else {
      var rest = path.startsWith("/") ? path.substring(1) : path;
      var slash = rest.indexOf('/');
      bucket = decode(slash < 0 ? rest : rest.substring(0, slash));
      key = slash < 0 ? "" : decode(rest.substring(slash + 1));
    }
    if (bucket.isEmpty()) {
      return method.equals("GET") ? listBuckets() : Response.error(405, "MethodNotAllowed", "Unsupported method", path);
    }
    if (key.isEmpty()) {
      return switch (method) {
        case "PUT" -> {
          store.createBucket(bucket);
          var created = Response.empty(200);
          created.headers().put("Location", "/" + bucket);
          yield created;
        }
        case "HEAD" -> store.bucketExists(bucket) ? Response.empty(200)
            : Response.error(404, "NoSuchBucket", "The specified bucket does not exist", bucket);
        case "DELETE" -> store.deleteBucket(bucket) ? Response.empty(204)
            : Response.error(409, "BucketNotEmpty", "The bucket you tried to delete is not empty", bucket);
        case "GET" -> list(bucket, query);
        default -> Response.error(501, "NotImplemented", "Not implemented in mini-java-api-s3", path);
      };
    }
    var resource = "/" + bucket + "/" + key;
    return switch (method) {
      case "PUT" -> {
        if (header(headers, "x-amz-copy-source").isPresent()) {
          yield Response.error(501, "NotImplemented", "CopyObject is not implemented in mini-java-api-s3", path);
        }
        var body = body(exchange);
        var contentType = header(headers, "Content-Type").orElse("application/octet-stream");
        yield store.put(bucket, key, body, contentType, header(headers, "If-None-Match"), header(headers, "If-Match"))
            .map(stored -> {
              var ok = Response.empty(200);
              ok.headers().put("ETag", "\"" + stored.etag() + "\"");
              return ok;
            })
            .orElseGet(() -> Response.error(412, "PreconditionFailed", "At least one of the pre-conditions you specified did not hold", resource));
      }
      case "GET", "HEAD" -> store.get(bucket, key).map(object -> {
        var etag = "\"" + object.etag() + "\"";
        var notModified = header(headers, "If-None-Match").filter(v -> v.equals(etag) || v.equals("*")).isPresent();
        var found = notModified ? Response.empty(304) : new Response(200, object.body(), new LinkedHashMap<>());
        found.headers().put("ETag", etag);
        found.headers().put("Last-Modified", HTTP_DATE.format(Instant.ofEpochMilli(object.lastModified())));
        found.headers().put("Content-Type", object.contentType());
        found.headers().put("Accept-Ranges", "bytes");
        if (method.equals("HEAD")) found.headers().put("Content-Length", Integer.toString(object.body().length));
        return found;
      }).orElseGet(() -> Response.error(404, "NoSuchKey", "The specified key does not exist.", resource));
      case "DELETE" -> {
        store.delete(bucket, key);
        yield Response.empty(204);
      }
      default -> Response.error(501, "NotImplemented", "Not implemented in mini-java-api-s3", path);
    };
  }

  private static Optional<String> header(Headers headers, String name) {
    return Optional.ofNullable(headers.getFirst(name));
  }

  /** {@code my-bucket.localhost:3200} addresses the bucket {@code my-bucket}. */
  private static Optional<String> virtualHostBucket(Optional<String> host) {
    return host.map(h -> h.toLowerCase(Locale.ROOT)).map(name -> {
      var colon = name.lastIndexOf(':');
      return colon > 0 && !name.endsWith("]") ? name.substring(0, colon) : name;
    }).filter(name -> name.endsWith(".localhost")).map(name -> name.substring(0, name.length() - ".localhost".length()));
  }

  private Response listBuckets() {
    var xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListAllMyBucketsResult xmlns=\"" + XMLNS
        + "\"><Owner><ID>mini</ID><DisplayName>mini</DisplayName></Owner><Buckets>");
    for (var bucket : store.buckets()) {
      xml.append("<Bucket><Name>").append(escape(bucket)).append("</Name><CreationDate>").append(ISO_DATE.format(Instant.EPOCH))
          .append("</CreationDate></Bucket>");
    }
    return Response.of(200, "application/xml", xml.append("</Buckets></ListAllMyBucketsResult>").toString());
  }

  private Response list(String bucket, Map<String, String> query) {
    var v2 = "2".equals(query.get("list-type"));
    var prefix = query.getOrDefault("prefix", "");
    var delimiter = query.getOrDefault("delimiter", "");
    var maxKeys = Math.max(0, Math.min(1000, Integer.parseInt(query.getOrDefault("max-keys", "1000"))));
    var url = "url".equals(query.get("encoding-type"));
    var token = query.getOrDefault("continuation-token", "");
    var startAfter = query.getOrDefault("start-after", "");
    String after;
    if (!v2) after = query.getOrDefault("marker", "");
    else if (!token.isEmpty()) after = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
    else after = startAfter;

    var keys = new ArrayList<String>();
    var contents = new ArrayList<Obj>();
    var prefixes = new TreeSet<String>();
    var truncated = false;
    var last = "";
    for (var entry : store.tail(bucket, prefix, after).entrySet()) {
      var key = entry.getKey();
      var common = "";
      if (!delimiter.isEmpty()) {
        var at = key.indexOf(delimiter, prefix.length());
        if (at >= 0) common = key.substring(0, at + delimiter.length());
      }
      if (!common.isEmpty() && prefixes.contains(common)) continue;
      if (keys.size() + prefixes.size() >= maxKeys) {
        truncated = true;
        break;
      }
      if (!common.isEmpty()) {
        prefixes.add(common);
        last = common;
      } else {
        keys.add(key);
        contents.add(entry.getValue());
        last = key;
      }
    }

    var xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult xmlns=\"" + XMLNS + "\">");
    xml.append("<Name>").append(escape(bucket)).append("</Name>");
    xml.append("<Prefix>").append(escape(url ? encode(prefix) : prefix)).append("</Prefix>");
    if (!delimiter.isEmpty()) xml.append("<Delimiter>").append(escape(url ? encode(delimiter) : delimiter)).append("</Delimiter>");
    xml.append("<MaxKeys>").append(maxKeys).append("</MaxKeys>");
    if (url) xml.append("<EncodingType>url</EncodingType>");
    xml.append("<IsTruncated>").append(truncated).append("</IsTruncated>");
    if (v2) {
      xml.append("<KeyCount>").append(keys.size() + prefixes.size()).append("</KeyCount>");
      if (!token.isEmpty()) xml.append("<ContinuationToken>").append(escape(token)).append("</ContinuationToken>");
      if (!startAfter.isEmpty()) xml.append("<StartAfter>").append(escape(url ? encode(startAfter) : startAfter)).append("</StartAfter>");
      if (truncated) {
        xml.append("<NextContinuationToken>")
            .append(Base64.getUrlEncoder().withoutPadding().encodeToString(last.getBytes(StandardCharsets.UTF_8)))
            .append("</NextContinuationToken>");
      }
    } else {
      xml.append("<Marker>").append(escape(after)).append("</Marker>");
      if (truncated) xml.append("<NextMarker>").append(escape(url ? encode(last) : last)).append("</NextMarker>");
    }
    for (int i = 0; i < keys.size(); i++) {
      var object = contents.get(i);
      xml.append("<Contents><Key>").append(escape(url ? encode(keys.get(i)) : keys.get(i))).append("</Key><LastModified>")
          .append(ISO_DATE.format(Instant.ofEpochMilli(object.lastModified()))).append("</LastModified><ETag>&quot;")
          .append(object.etag()).append("&quot;</ETag><Size>").append(object.body().length)
          .append("</Size><StorageClass>STANDARD</StorageClass></Contents>");
    }
    for (var common : prefixes) {
      xml.append("<CommonPrefixes><Prefix>").append(escape(url ? encode(common) : common)).append("</Prefix></CommonPrefixes>");
    }
    return Response.of(200, "application/xml", xml.append("</ListBucketResult>").toString());
  }

  /** The request body, decoding the aws-chunked framing that SDKs use for streaming and trailing checksums. */
  private static byte[] body(HttpExchange exchange) throws IOException {
    byte[] raw;
    try (InputStream in = exchange.getRequestBody()) {
      raw = in.readAllBytes();
    }
    var headers = exchange.getRequestHeaders();
    var streaming = header(headers, "x-amz-content-sha256").filter(v -> v.startsWith("STREAMING-")).isPresent()
        || header(headers, "Content-Encoding").filter(v -> v.contains("aws-chunked")).isPresent();
    return streaming ? awsChunked(raw) : raw;
  }

  static byte[] awsChunked(byte[] raw) {
    var out = new ByteArrayOutputStream(raw.length);
    int at = 0;
    while (at < raw.length) {
      int lineEnd = crlf(raw, at);
      if (lineEnd < 0) throw new IllegalArgumentException("Malformed aws-chunked body");
      var line = new String(raw, at, lineEnd - at, StandardCharsets.US_ASCII);
      var semicolon = line.indexOf(';');
      int size = Integer.parseInt((semicolon < 0 ? line : line.substring(0, semicolon)).strip(), 16);
      at = lineEnd + 2;
      if (size == 0) break; // trailers (checksums) follow; the SDK already verified what it sent
      out.write(raw, at, size);
      at += size + 2;
    }
    return out.toByteArray();
  }

  private static int crlf(byte[] data, int from) {
    for (int i = from; i + 1 < data.length; i++) {
      if (data[i] == '\r' && data[i + 1] == '\n') return i;
    }
    return -1;
  }

  private static Map<String, String> query(String raw) {
    var params = new LinkedHashMap<String, String>();
    for (var pair : split(raw, '&')) {
      if (pair.isEmpty()) continue;
      var eq = pair.indexOf('=');
      var name = decode((eq < 0 ? pair : pair.substring(0, eq)).replace('+', ' '));
      var value = eq < 0 ? "" : decode(pair.substring(eq + 1).replace('+', ' '));
      params.put(name, value);
    }
    return params;
  }

  /** Like {@code String.split} with a literal separator, keeping empty fields. */
  static List<String> split(String value, char separator) {
    var parts = new ArrayList<String>();
    int start = 0;
    for (int i = 0; i < value.length(); i++) {
      if (value.charAt(i) == separator) {
        parts.add(value.substring(start, i));
        start = i + 1;
      }
    }
    parts.add(value.substring(start));
    return parts;
  }

  private static String requestId() {
    var bytes = new byte[8];
    RANDOM.nextBytes(bytes);
    return HexFormat.of().withUpperCase().formatHex(bytes);
  }

  static String escape(String value) {
    var out = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      var c = value.charAt(i);
      switch (c) {
        case '&' -> out.append("&amp;");
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '"' -> out.append("&quot;");
        case '\'' -> out.append("&apos;");
        default -> {
          if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') out.append("&#").append((int) c).append(';');
          else out.append(c);
        }
      }
    }
    return out.toString();
  }

  /** RFC 3986 percent-encoding keeping {@code A-Z a-z 0-9 - . _ ~ /}: used in the file and for encoding-type=url. */
  static String encode(String value) {
    var out = new StringBuilder();
    for (var b : value.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xff;
      if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_' || c == '~' || c == '/') {
        out.append((char) c);
      } else {
        out.append('%').append(HexFormat.of().withUpperCase().toHexDigits((byte) c));
      }
    }
    return out.toString();
  }

  static String decode(String value) {
    if (value.indexOf('%') < 0) return value;
    var bytes = value.getBytes(StandardCharsets.UTF_8);
    var out = new ByteArrayOutputStream(bytes.length);
    for (int i = 0; i < bytes.length; i++) {
      if (bytes[i] == '%' && i + 2 < bytes.length && Character.digit(bytes[i + 1], 16) >= 0 && Character.digit(bytes[i + 2], 16) >= 0) {
        out.write(Character.digit(bytes[i + 1], 16) * 16 + Character.digit(bytes[i + 2], 16));
        i += 2;
      } else {
        out.write(bytes[i]);
      }
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  // ---------------------------------------------------------------- storage

  @SuppressWarnings("ArrayRecordComponent") // bodies are never compared or hashed
  record Obj(byte[] body, String contentType, String etag, long lastModified) {}

  /** Where mutations go: nowhere in memory mode, otherwise appended to the file. */
  private interface Log extends AutoCloseable {
    void append(String record);

    @Override
    void close();
  }

  private record FileLog(FileChannel channel, boolean fsync) implements Log {
    @Override
    public void append(String record) {
      try {
        var buffer = ByteBuffer.wrap(record.getBytes(StandardCharsets.UTF_8));
        while (buffer.hasRemaining()) channel.write(buffer);
        if (fsync) channel.force(false);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    @Override
    public void close() {
      try {
        channel.close();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  /** In-memory buckets backed by the append-only file; every mutation is appended under the same lock. */
  static final class Store {
    private final Map<String, TreeMap<String, Obj>> buckets = new TreeMap<>();
    private final Log log;

    Store(Optional<Path> file, boolean fsync) throws IOException {
      if (file.isEmpty()) {
        log = new Log() {
          @Override
          public void append(String record) {}

          @Override
          public void close() {}
        };
        return;
      }
      var path = file.get();
      var lines = 0;
      var partial = false;
      if (Files.exists(path)) {
        var data = Files.readAllBytes(path);
        var complete = data.length;
        while (complete > 0 && data[complete - 1] != '\n') complete--;
        partial = complete != data.length;
        for (var row : split(new String(data, 0, complete, StandardCharsets.UTF_8), '\n')) {
          if (row.isEmpty()) continue;
          if (lines++ == 0) {
            if (!row.equals("MINI-S3 1")) throw new IOException(path + " is not a mini-s3 file (expected header MINI-S3 1)");
            continue;
          }
          replay(path, row);
        }
      }
      var live = buckets.size() + buckets.values().stream().mapToInt(Map::size).sum();
      if (lines == 0 || partial || lines - 1 > 2 * Math.max(live, 1)) compact(path);
      log = new FileLog(FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.APPEND), fsync);
    }

    private void replay(Path path, String row) throws IOException {
      var f = split(row, '\t');
      switch (f.get(0) + f.size()) {
        case "B2" -> buckets.computeIfAbsent(decode(f.get(1)), b -> new TreeMap<>());
        case "P7" -> buckets.computeIfAbsent(decode(f.get(1)), b -> new TreeMap<>())
            .put(decode(f.get(2)), new Obj(Base64.getDecoder().decode(f.get(6)), decode(f.get(3)), f.get(4), Long.parseLong(f.get(5))));
        case "D3" -> {
          var objects = buckets.get(decode(f.get(1)));
          if (objects != null) objects.remove(decode(f.get(2)));
        }
        case "X2" -> buckets.remove(decode(f.get(1)));
        default -> throw new IOException("Bad record in " + path + ": " + row);
      }
    }

    /** Rewrites the file with live records only, atomically. */
    private void compact(Path path) throws IOException {
      var text = new StringBuilder("MINI-S3 1\n");
      buckets.forEach((bucket, objects) -> {
        text.append("B\t").append(encode(bucket)).append('\n');
        objects.forEach((key, object) -> text.append(putRecord(bucket, key, object)));
      });
      var parent = path.toAbsolutePath().getParent();
      if (parent != null) Files.createDirectories(parent);
      var temp = path.resolveSibling(path.getFileName() + ".tmp");
      Files.writeString(temp, text, StandardCharsets.UTF_8);
      Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String putRecord(String bucket, String key, Obj object) {
      return "P\t" + encode(bucket) + "\t" + encode(key) + "\t" + encode(object.contentType()) + "\t" + object.etag() + "\t"
          + object.lastModified() + "\t" + Base64.getEncoder().encodeToString(object.body()) + "\n";
    }

    synchronized void createBucket(String bucket) {
      if (buckets.containsKey(bucket)) return;
      buckets.put(bucket, new TreeMap<>());
      log.append("B\t" + encode(bucket) + "\n");
    }

    synchronized boolean bucketExists(String bucket) {
      return buckets.containsKey(bucket);
    }

    synchronized boolean deleteBucket(String bucket) {
      var objects = buckets.get(bucket);
      if (objects == null) return true;
      if (!objects.isEmpty()) return false;
      buckets.remove(bucket);
      log.append("X\t" + encode(bucket) + "\n");
      return true;
    }

    synchronized List<String> buckets() {
      return List.copyOf(buckets.keySet());
    }

    /** Empty when a precondition fails: the check and the write happen under one lock, as on S3. */
    synchronized Optional<Obj> put(String bucket, String key, byte[] body, String contentType, Optional<String> ifNoneMatch,
        Optional<String> ifMatch) {
      var current = get(bucket, key);
      if (ifNoneMatch.map(String::strip).filter("*"::equals).isPresent() && current.isPresent()) return Optional.empty();
      if (ifMatch.isPresent()) {
        var expected = ifMatch.get().strip();
        var matches = current.filter(c -> expected.equals("*") || expected.equals(c.etag()) || expected.equals("\"" + c.etag() + "\""));
        if (matches.isEmpty()) return Optional.empty();
      }
      createBucket(bucket);
      var object = new Obj(body, contentType, md5(body), System.currentTimeMillis());
      buckets.computeIfAbsent(bucket, b -> new TreeMap<>()).put(key, object);
      log.append(putRecord(bucket, key, object));
      return Optional.of(object);
    }

    synchronized Optional<Obj> get(String bucket, String key) {
      var objects = buckets.get(bucket);
      return objects == null ? Optional.empty() : Optional.ofNullable(objects.get(key));
    }

    synchronized void delete(String bucket, String key) {
      var objects = buckets.get(bucket);
      if (objects == null || objects.remove(key) == null) return;
      log.append("D\t" + encode(bucket) + "\t" + encode(key) + "\n");
    }

    /** A snapshot of the keys under {@code prefix} that sort strictly after {@code after} (empty for no bound). */
    synchronized NavigableMap<String, Obj> tail(String bucket, String prefix, String after) {
      var result = new TreeMap<String, Obj>();
      var objects = buckets.get(bucket);
      if (objects == null) return result;
      var from = after.compareTo(prefix) >= 0 ? objects.tailMap(after, false) : objects.tailMap(prefix, true);
      for (var entry : from.entrySet()) {
        if (!entry.getKey().startsWith(prefix)) break;
        result.put(entry.getKey(), entry.getValue());
      }
      return result;
    }

    synchronized void close() {
      log.close();
    }

    private static String md5(byte[] body) {
      try {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(body));
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
