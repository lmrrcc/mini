package com.cherrytest.mini.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * The same checks for every implementation, through the real AWS SDK for Java v2 with its default
 * settings (path style, CRC32 trailing checksums, aws-chunked uploads over plain HTTP).
 */
abstract class S3Conformance {
  abstract URI endpoint();

  S3Client s3;
  String bucket;

  @BeforeEach
  void client() {
    s3 = S3Client.builder()
        .endpointOverride(endpoint())
        .region(Region.of("auto"))
        .forcePathStyle(true)
        .httpClient(UrlConnectionHttpClient.create())
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("mini", "mini-secret")))
        .build();
    bucket = "b-" + UUID.randomUUID().toString().substring(0, 8);
    s3.createBucket(b -> b.bucket(bucket));
  }

  @AfterEach
  void closeClient() {
    s3.close();
  }

  void put(String key, String body) {
    s3.putObject(p -> p.bucket(bucket).key(key).contentType("text/plain; charset=utf-8"), RequestBody.fromString(body, StandardCharsets.UTF_8));
  }

  String get(String key) {
    return s3.getObjectAsBytes(g -> g.bucket(bucket).key(key)).asString(StandardCharsets.UTF_8);
  }

  @Test
  void objectsRoundTripWithMetadata() throws Exception {
    var put = s3.putObject(p -> p.bucket(bucket).key("events/log/000000000001.json").contentType("application/json"),
        RequestBody.fromString("{\"seq\":1}"));
    var md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest("{\"seq\":1}".getBytes(StandardCharsets.UTF_8)));
    assertThat(put.eTag()).isEqualTo("\"" + md5 + "\"");

    var object = s3.getObjectAsBytes(g -> g.bucket(bucket).key("events/log/000000000001.json"));
    assertThat(object.asUtf8String()).isEqualTo("{\"seq\":1}");
    assertThat(object.response().contentType()).isEqualTo("application/json");
    assertThat(object.response().eTag()).isEqualTo(put.eTag());
    assertThat(s3.headObject(h -> h.bucket(bucket).key("events/log/000000000001.json")).contentLength()).isEqualTo(9);

    s3.deleteObject(d -> d.bucket(bucket).key("events/log/000000000001.json"));
    assertThatThrownBy(() -> get("events/log/000000000001.json")).isInstanceOf(NoSuchKeyException.class);
  }

  @Test
  void conditionalWritesRefuseStaleWriters() {
    s3.putObject(p -> p.bucket(bucket).key("seq").ifNoneMatch("*"), RequestBody.fromString("first"));
    assertThatThrownBy(() -> s3.putObject(p -> p.bucket(bucket).key("seq").ifNoneMatch("*"), RequestBody.fromString("second")))
        .isInstanceOfSatisfying(S3Exception.class, e -> assertThat(e.statusCode()).isEqualTo(412));
    assertThat(get("seq")).isEqualTo("first");

    var etag = s3.headObject(h -> h.bucket(bucket).key("seq")).eTag();
    assertThatThrownBy(() -> s3.putObject(p -> p.bucket(bucket).key("seq").ifMatch("\"0000\""), RequestBody.fromString("x")))
        .isInstanceOfSatisfying(S3Exception.class, e -> assertThat(e.statusCode()).isEqualTo(412));
    s3.putObject(p -> p.bucket(bucket).key("seq").ifMatch(etag), RequestBody.fromString("third"));
    assertThat(get("seq")).isEqualTo("third");
  }

  @Test
  void ofManyRacingWritersExactlyOneWins() throws Exception {
    var winners = new AtomicInteger();
    var tasks = new ArrayList<Callable<Void>>();
    for (int i = 0; i < 16; i++) {
      var body = "writer-" + i;
      tasks.add(() -> {
        try {
          s3.putObject(p -> p.bucket(bucket).key("race"), RequestBody.fromString(body));
          s3.putObject(p -> p.bucket(bucket).key("race-once").ifNoneMatch("*"), RequestBody.fromString(body));
          winners.incrementAndGet();
        } catch (S3Exception e) {
          if (e.statusCode() != 412) throw e;
        }
        return null;
      });
    }
    try (var pool = Executors.newFixedThreadPool(8)) {
      for (var future : pool.invokeAll(tasks)) future.get();
    }
    assertThat(winners.get()).isEqualTo(1);
  }

  @Test
  void listingsPageThroughPrefixesInOrder() {
    for (var key : List.of("a/3", "a/1", "b/1", "a/2", "c", "a/sub/x")) put(key, key);
    var keys = s3.listObjectsV2Paginator(l -> l.bucket(bucket).prefix("a/").maxKeys(2)).contents().stream().map(S3Object::key).toList();
    assertThat(keys).containsExactly("a/1", "a/2", "a/3", "a/sub/x");

    var top = s3.listObjectsV2(l -> l.bucket(bucket).delimiter("/"));
    assertThat(top.contents()).extracting(S3Object::key).containsExactly("c");
    assertThat(top.commonPrefixes()).extracting(CommonPrefix::prefix).containsExactly("a/", "b/");
    assertThat(s3.listObjectsV2(l -> l.bucket(bucket).prefix("a/").startAfter("a/2")).contents()).extracting(S3Object::key)
        .containsExactly("a/3", "a/sub/x");
    assertThat(s3.listObjects(l -> l.bucket(bucket).prefix("b/")).contents()).extracting(S3Object::key).containsExactly("b/1");
  }

  @Test
  void unusualKeysSurviveUrlsListingsAndXml() {
    var keys = List.of("spazio e accento è/1.json", "plus+percent%25&amp<>.txt", "emoji-🍒", "tab\tquote\"'");
    for (var key : keys) put(key, key);
    for (var key : keys) assertThat(get(key)).isEqualTo(key);
    assertThat(s3.listObjectsV2Paginator(l -> l.bucket(bucket)).contents().stream().map(S3Object::key).toList())
        .containsExactlyInAnyOrderElementsOf(keys);
  }

  @Test
  void largeAndEmptyBodiesAreStoredExactly() {
    var large = new byte[5 * 1024 * 1024 + 17];
    new Random(42).nextBytes(large);
    s3.putObject(p -> p.bucket(bucket).key("large.bin"), RequestBody.fromBytes(large));
    assertThat(s3.getObjectAsBytes(g -> g.bucket(bucket).key("large.bin")).asByteArray()).isEqualTo(large);

    s3.putObject(p -> p.bucket(bucket).key("empty"), RequestBody.empty());
    assertThat(s3.getObjectAsBytes(g -> g.bucket(bucket).key("empty")).asByteArray()).isEmpty();
  }

  @Test
  void bucketsExistOnceCreatedAndRefuseDeletionWhenNotEmpty() {
    assertThat(s3.listBuckets().buckets()).anySatisfy(b -> assertThat(b.name()).isEqualTo(bucket));
    s3.headBucket(h -> h.bucket(bucket));
    put("k", "v");
    assertThatThrownBy(() -> s3.deleteBucket(d -> d.bucket(bucket)))
        .isInstanceOfSatisfying(S3Exception.class, e -> assertThat(e.statusCode()).isEqualTo(409));
    s3.deleteObject(d -> d.bucket(bucket).key("k"));
    s3.deleteBucket(d -> d.bucket(bucket));
    assertThatThrownBy(() -> s3.headBucket(h -> h.bucket(bucket)))
        .isInstanceOfSatisfying(S3Exception.class, e -> assertThat(e.statusCode()).isEqualTo(404));
    s3.createBucket(b -> b.bucket(bucket));
  }
}
