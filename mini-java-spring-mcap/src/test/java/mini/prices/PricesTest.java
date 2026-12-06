package mini.prices;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PricesTest {
    @Test void convertsPriceToSatoshisPerUsdt() { assertEquals(1468, Prices.convert(Pair.BTC_USDT, "68124.19")); }
    @Test void roundsHalfUp() { assertEquals(3, Prices.convert(Pair.BTC_USDT, "40000000")); }
    @Test void convertsPriceToGweiPerUsdt() {
        assertEquals(293581, Prices.convert(Pair.ETH_USDT, "3406.21"));
        assertEquals(3, Prices.convert(Pair.ETH_USDT, "400000000"));
    }
    @Test void rejectsInvalidRates() {
        for (Pair pair : Pair.values()) {
            for (String value : new String[]{"0", "-1", "NaN", "Infinity", "invalid", "1e300"}) {
                RateFailure failure = assertThrows(RateFailure.class, () -> Prices.convert(pair, value));
                assertEquals(500, failure.status());
                assertEquals("invalid " + pair.key().replace('_', ' ') + " rate", failure.getMessage());
            }
        }
    }
    @Test void namesTheTableAndTheUnitOfEachPair() {
        assertEquals("btc_usdt_rate", Pair.BTC_USDT.table());
        assertEquals("sat_usdt", Pair.BTC_USDT.unit());
        assertEquals("BTCUSDT", Pair.BTC_USDT.symbol());
        assertEquals("eth_usdt_rate", Pair.ETH_USDT.table());
        assertEquals("gwei_usdt", Pair.ETH_USDT.unit());
        assertEquals("ETHUSDT", Pair.ETH_USDT.symbol());
    }
}
