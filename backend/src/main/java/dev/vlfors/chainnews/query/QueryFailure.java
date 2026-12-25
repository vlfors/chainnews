package dev.vlfors.chainnews.query;

final class QueryFailure extends RuntimeException {
    private final Code code;

    QueryFailure(Code code) {
        super(code.name());
        this.code = code;
    }

    Code code() {
        return code;
    }

    enum Code {
        INVALID_REQUEST,
        INVALID_CURSOR,
        EVENT_NOT_FOUND,
        CHAIN_NOT_FOUND,
        SERVICE_OVERLOADED
    }
}
