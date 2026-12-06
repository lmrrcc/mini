package mini.prices;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class PricesTest {
    @Test
    void convertsAndRounds() {
        assertEquals(1468L, Prices.convert(Pair.BTC_USDT, "68124.19"));
        assertEquals(3L, Prices.convert(Pair.BTC_USDT, "40000000"));
    }

    @Test
    void convertsEtherToGweiPerUsdt() {
        assertEquals(293581L, Prices.convert(Pair.ETH_USDT, "3406.21"));
        assertEquals(3L, Prices.convert(Pair.ETH_USDT, "400000000"));
    }

    @Test
    void namesTheTableAndTheUnitOfEachPair() {
        assertEquals("btc_usdt_rate", Pair.BTC_USDT.table());
        assertEquals("sat_usdt", Pair.BTC_USDT.unit());
        assertEquals("BTCUSDT", Pair.BTC_USDT.symbol());
        assertEquals("eth_usdt_rate", Pair.ETH_USDT.table());
        assertEquals("gwei_usdt", Pair.ETH_USDT.unit());
        assertEquals("ETHUSDT", Pair.ETH_USDT.symbol());
    }

    @Test
    void rejectsInvalidRates() {
        for (Pair pair : Pair.values()) {
            for (String value : List.of("0", "-1", "NaN", "Infinity", "invalid", "1e300")) {
                RateFailure failure = assertThrows(RateFailure.class, () -> Prices.convert(pair, value));
                assertEquals(500, failure.status());
                assertEquals(pair.invalidRate(), failure.getMessage());
            }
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
