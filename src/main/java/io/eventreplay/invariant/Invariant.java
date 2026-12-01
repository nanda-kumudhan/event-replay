package io.eventreplay.invariant;

/** Application-specific checks consume an application's observed state, not HTTP delivery statuses. */
public interface Invariant<S> {
    String id();
    String expectedBehaviour();
    InvariantResult evaluate(S state);
}
