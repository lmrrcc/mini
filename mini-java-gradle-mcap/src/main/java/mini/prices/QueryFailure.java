package mini.prices;

final class QueryFailure extends RuntimeException {
    QueryFailure(String message) {
        super("Failed to deserialize query string: " + message);
    }
}
