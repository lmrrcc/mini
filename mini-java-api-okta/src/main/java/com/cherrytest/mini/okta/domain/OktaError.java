package com.cherrytest.mini.okta.domain;

public final class OktaError extends RuntimeException {
    public enum Kind {
        INVALID_CLIENT("invalid_client", 401),
        INVALID_GRANT("invalid_grant", 400),
        INVALID_REQUEST("invalid_request", 400),
        UNSUPPORTED_GRANT("unsupported_grant_type", 400),
        UNAUTHORIZED("invalid_token", 401),
        SERVER_ERROR("server_error", 500);

        private final String code;
        private final int status;

        Kind(String code, int status) {
            this.code = code;
            this.status = status;
        }

        public String code() {
            return code;
        }

        public int status() {
            return status;
        }
    }

    private final Kind kind;
    private final String description;

    private OktaError(Kind kind, String description) {
        super(kind.code() + ": " + description);
        this.kind = kind;
        this.description = description;
    }

    private OktaError(Kind kind, String description, Throwable cause) {
        super(kind.code() + ": " + description, cause);
        this.kind = kind;
        this.description = description;
    }

    public static OktaError invalidClient() {
        return new OktaError(Kind.INVALID_CLIENT, "invalid client credentials");
    }

    public static OktaError invalidGrant() {
        return new OktaError(Kind.INVALID_GRANT, "invalid or expired grant");
    }

    public static OktaError invalidRequest(String message) {
        return new OktaError(Kind.INVALID_REQUEST, message);
    }

    public static OktaError unsupportedGrant() {
        return new OktaError(Kind.UNSUPPORTED_GRANT, "unsupported grant_type");
    }

    public static OktaError unauthorized() {
        return new OktaError(Kind.UNAUTHORIZED, "invalid access token");
    }

    public static OktaError serverError() {
        return new OktaError(Kind.SERVER_ERROR, "token issuance failed");
    }

    public static OktaError serverError(Throwable cause) {
        return new OktaError(Kind.SERVER_ERROR, "token issuance failed", cause);
    }

    public Kind kind() {
        return kind;
    }

    public String description() {
        return description;
    }
}
