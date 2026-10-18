package mini.prices

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PricesTest {
    @Test fun convertsAndRounds() {
        assertEquals(1468L, Prices.convert("68124.19"))
        assertEquals(3L, Prices.convert("40000000"))
    }
    @Test fun rejectsInvalidRates() {
        listOf("0", "-1", "NaN", "Infinity", "invalid", "1e300").forEach { value ->
            assertEquals(500, assertThrows(RateFailure::class.java) { Prices.convert(value) }.status)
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
