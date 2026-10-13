package mini.prices;

final class RateFailure extends RuntimeException {
    private final int status;

    RateFailure(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }
}
