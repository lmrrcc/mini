package mini.prices;

import java.math.BigInteger;
import java.util.List;
import java.util.regex.Pattern;

final class Timestamps {
    static final long EARLIEST = 1_577_836_800L;
    static final long LATEST = 2_000_000_000L;
    private static final Pattern UNSIGNED = Pattern.compile("\\+?[0-9]+");
    private static final int UNSIGNED_BITS = 64;

    private Timestamps() {}

    static long parse(List<String> values) {
        if (values.isEmpty()) {
            throw new QueryFailure("missing field `timestamp`");
        }
        if (values.size() != 1) {
            throw new QueryFailure("duplicate field `timestamp`");
        }
        String text = values.getFirst();
        if (text.isEmpty()) {
            throw new QueryFailure("timestamp: cannot parse integer from empty string");
        }
        if (!UNSIGNED.matcher(text).matches()) {
            throw new QueryFailure("timestamp: invalid digit found in string");
        }
        BigInteger number = new BigInteger(text);
        if (number.bitLength() > UNSIGNED_BITS) {
            throw new QueryFailure("timestamp: number too large to fit in target type");
        }
        if (number.compareTo(BigInteger.valueOf(EARLIEST)) < 0 || number.compareTo(BigInteger.valueOf(LATEST)) > 0) {
            throw new RateFailure(400, "invalid timestamp");
        }
        return number.longValueExact();
    }
}
