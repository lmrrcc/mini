package mini.prices

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PricesTest {
    @Test fun convertsAndRounds() {
        assertEquals(1468L, Prices.convert(Pair.BTC_USDT, "68124.19"))
        assertEquals(3L, Prices.convert(Pair.BTC_USDT, "40000000"))
    }
    @Test fun convertsEtherToGweiPerUsdt() {
        assertEquals(293581L, Prices.convert(Pair.ETH_USDT, "3406.21"))
        assertEquals(3L, Prices.convert(Pair.ETH_USDT, "400000000"))
    }
    @Test fun namesTheTableAndTheUnitOfEachPair() {
        assertEquals(listOf("btc_usdt_rate", "sat_usdt", "BTCUSDT"), Pair.BTC_USDT.let { listOf(it.table, it.unit, it.symbol) })
        assertEquals(listOf("eth_usdt_rate", "gwei_usdt", "ETHUSDT"), Pair.ETH_USDT.let { listOf(it.table, it.unit, it.symbol) })
    }
    @Test fun rejectsInvalidRates() {
        Pair.entries.forEach { pair ->
            listOf("0", "-1", "NaN", "Infinity", "invalid", "1e300").forEach { value ->
                val failure = assertThrows(RateFailure::class.java) { Prices.convert(pair, value) }
                assertEquals(500, failure.status)
                assertEquals("invalid ${pair.key.replace('_', ' ')} rate", failure.message)
            }
        }
    }
    @Test fun validatesTimestampBoundaries() {
        assertEquals(1577836800L, timestamp(listOf("1577836800")))
        assertEquals(2000000000L, timestamp(listOf("2000000000")))
        assertThrows(RateFailure::class.java) { timestamp(listOf("2000000001")) }
        assertThrows(QueryFailure::class.java) { timestamp(listOf("1", "2")) }
        assertThrows(QueryFailure::class.java) { timestamp(null) }
    }
}
