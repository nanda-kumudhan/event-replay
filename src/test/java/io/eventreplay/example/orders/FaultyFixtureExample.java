package io.eventreplay.example.orders;

import io.eventreplay.example.InvariantExecutionExample;

/** Standalone verification of deliberately constructed faults; compiled only in target/test-classes. */
public final class FaultyFixtureExample {
    private FaultyFixtureExample() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("usage: FaultyFixtureExample <fault-enum> <saved-plan.json>");
        var fault = FaultyOrderServiceFixture.Fault.valueOf(args[0]);
        try (var fixture = new FaultyOrderServiceFixture(fault)) {
            System.err.println("deliberately faulty test fixture: " + fault + " at " + fixture.origin());
            InvariantExecutionExample.main(new String[] {args[1], fixture.origin().toString()});
        }
    }
}
