package io.eventreplay.scenario;

/** A scenario could be read, but its syntax or configuration is invalid. */
public final class ScenarioValidationException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public ScenarioValidationException(String message) {
        super(message);
    }

    public ScenarioValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
