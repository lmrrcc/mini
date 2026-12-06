package mini.prices;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class Api {
    private static final MediaType PLAIN_TEXT = MediaType.parseMediaType("text/plain;charset=utf-8");
    private final Prices prices;

    Api(Prices prices) {
        this.prices = prices;
    }

    @GetMapping("/health")
    Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @GetMapping("/btc/usdt")
    Map<String, Object> btcUsdt(HttpServletRequest request) {
        return price(Pair.BTC_USDT, request);
    }

    @GetMapping("/eth/usdt")
    Map<String, Object> ethUsdt(HttpServletRequest request) {
        return price(Pair.ETH_USDT, request);
    }

    private Map<String, Object> price(Pair pair, HttpServletRequest request) {
        String[] values = request.getParameterValues("timestamp");
        long timestamp = Timestamps.parse(values == null ? List.of() : List.of(values));
        return Map.of("timestamp", timestamp, pair.key(), prices.rate(pair, timestamp), "unit", pair.unit());
    }

    @GetMapping(value = "/api-docs/openapi.json", produces = "application/json")
    String openapi() throws IOException {
        return Files.readString(Path.of(Environment.required("OPENAPI_PATH")));
    }

    @ExceptionHandler(RateFailure.class)
    ResponseEntity<Map<String, String>> rateFailure(RateFailure failure) {
        return ResponseEntity.status(failure.status()).body(Map.of("error", String.valueOf(failure.getMessage())));
    }

    @ExceptionHandler(QueryFailure.class)
    ResponseEntity<String> queryFailure(QueryFailure failure) {
        return ResponseEntity.badRequest().contentType(PLAIN_TEXT).body(failure.getMessage());
    }
}
