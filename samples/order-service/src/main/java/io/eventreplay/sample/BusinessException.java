package io.eventreplay.sample;

/** A business failure, kept independent of HTTP and Spring. */
public final class BusinessException extends RuntimeException {
    public enum Kind { INVALID_EVENT, NOT_FOUND, CONFLICT, UNSUPPORTED_EVENT }

    private final Kind kind;

    public BusinessException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
