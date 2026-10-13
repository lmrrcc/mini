package mini.prices;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class PricesTest {
    @Test
    void convertsAndRounds() {
        assertEquals(1468L, Prices.convert("68124.19"));
        assertEquals(3L, Prices.convert("40000000"));
    }

    @Test
    void rejectsInvalidRates() {
        for (String value : List.of("0", "-1", "NaN", "Infinity", "invalid", "1e300")) {
            assertEquals(500, assertThrows(RateFailure.class, () -> Prices.convert(value)).status());
        }
    }

    @Test
    void validatesTimestampBoundaries() {
        assertEquals(1577836800L, Timestamps.parse(List.of("1577836800")));
        assertEquals(2000000000L, Timestamps.parse(List.of("2000000000")));
        assertThrows(RateFailure.class, () -> Timestamps.parse(List.of("2000000001")));
        assertThrows(QueryFailure.class, () -> Timestamps.parse(List.of("1", "2")));
        assertThrows(QueryFailure.class, () -> Timestamps.parse(List.of()));
    }
}
