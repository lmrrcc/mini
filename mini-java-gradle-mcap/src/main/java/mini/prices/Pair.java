package mini.prices;

enum Pair {
    BTC_USDT("BTCUSDT", "btc_usdt", 100_000_000.0, "sat_usdt"),
    ETH_USDT("ETHUSDT", "eth_usdt", 1_000_000_000.0, "gwei_usdt");

    private final String symbol;
    private final String key;
    private final double unitsPerCoin;
    private final String unit;

    Pair(String symbol, String key, double unitsPerCoin, String unit) {
        this.symbol = symbol;
        this.key = key;
        this.unitsPerCoin = unitsPerCoin;
        this.unit = unit;
    }

    String symbol() {
        return symbol;
    }

    String key() {
        return key;
    }

    double unitsPerCoin() {
        return unitsPerCoin;
    }

    String unit() {
        return unit;
    }

    String table() {
        return key + "_rate";
    }

    String invalidRate() {
        return "invalid " + key.replace('_', ' ') + " rate";
    }
}
