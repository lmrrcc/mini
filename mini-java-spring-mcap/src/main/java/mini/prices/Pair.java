package mini.prices;

public enum Pair {
    BTC_USDT("BTCUSDT", "btc_usdt", 100000000.0, "sat_usdt"),
    ETH_USDT("ETHUSDT", "eth_usdt", 1000000000.0, "gwei_usdt");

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
    public String symbol() { return symbol; }
    public String key() { return key; }
    public double unitsPerCoin() { return unitsPerCoin; }
    public String unit() { return unit; }
    public String table() { return key + "_rate"; }
    public String invalidRate() { return "invalid " + key.replace('_', ' ') + " rate"; }
}
