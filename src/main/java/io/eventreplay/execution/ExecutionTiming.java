package io.eventreplay.execution;

import java.util.concurrent.TimeUnit;

/** nanoTime has System.nanoTime semantics; sleep may wake early and must be interruptible. */
public interface ExecutionTiming {
    long nanoTime();
    void sleepNanos(long nanos) throws InterruptedException;

    static ExecutionTiming system() {
        return new ExecutionTiming() {
            @Override public long nanoTime() { return System.nanoTime(); }
            @Override public void sleepNanos(long nanos) throws InterruptedException { TimeUnit.NANOSECONDS.sleep(nanos); }
        };
    }
}
