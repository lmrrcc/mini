package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class Http {
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final Duration HEALTH_DEADLINE = Duration.ofMinutes(2);
    private static final long HEALTH_POLL_MILLIS = 250;
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(TIMEOUT)
            .build();

    private Http() {}

    record Reply(int status, Body body, Map<String, String> headers) {}

    sealed interface Body {
        record Json(JsonNode value) implements Body {}

        record Text(String value) implements Body {}

        static Body json(String literal) {
            return new Json(JSON.readTree(literal));
        }

        static String repr(Body body) {
            return switch (body) {
                case Json json -> JSON.writeValueAsString(json.value());
                case Text text -> Commands.quoted(text.value());
            };
        }
    }

    static Reply get(String url) throws IOException {
        HttpResponse<String> response;
        try {
            response = CLIENT.send(
                    HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AdapterFailure(PricesAdapter.interruption(), interrupted);
        }
        Map<String, String> headers = new TreeMap<>();
        response.headers().map().forEach((name, values) -> {
            if (!values.isEmpty()) {
                headers.put(name.toLowerCase(Locale.ROOT), values.getLast());
            }
        });
        String contentType = headers.getOrDefault("content-type", "");
        Body body;
        try {
            body = contentType.contains("application/json")
                    ? new Body.Json(JSON.readTree(response.body()))
                    : new Body.Text(response.body());
        } catch (JacksonException malformed) {
            throw new AdapterFailure(String.valueOf(malformed.getOriginalMessage()), malformed);
        }
        return new Reply(response.statusCode(), body, headers);
    }

    static void waitHealthy(String url) {
        Instant deadline = Instant.now().plus(HEALTH_DEADLINE);
        while (Instant.now().isBefore(deadline)) {
            try {
                if (get(url).status() == 200) {
                    return;
                }
            } catch (IOException | AdapterFailure | IllegalArgumentException unavailable) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new AdapterFailure(PricesAdapter.interruption(), unavailable);
                }
            }
            try {
                Thread.sleep(HEALTH_POLL_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AdapterFailure(PricesAdapter.interruption(), interrupted);
            }
        }
        throw new AdapterFailure("service did not become healthy: " + url);
    }
}
