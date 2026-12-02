# EventReplay

A Java testing engine for reproducing failures in local event-driven applications.
Generate a delivery plan, replay it over HTTP, check business invariants and reduce
it to a smaller sequence that preserves the same failure.

Actual output (excerpt) from the deliberately faulty duplicate-capture fixture:

```text
REDUCE   SEARCH_COMPLETE
         deliveries: 10 -> 4 (60.0% removed)
         retained positions: [1, 3, 6, 9]
         final replay: VERIFIED
         minimality: 1-minimal at fixed timing; not proven globally shortest
```

This is a constructed test fault, not a defect discovered in the normal sample
application. The demo independently replays the saved result and checks every
single removal against fresh state.

- Seeded duplication, shuffling and delivery offsets; immutable events and JSON plans.
- Bounded, sequential loopback HTTP delivery with no automatic retry.
- Pass, violation and inconclusive invariant outcomes with inspectable evidence.
- Target-preserving reduction, fresh-state evaluation and an explicit minimality audit.

Java 21, Maven, Jackson and JUnit 5. The separate fictional order service uses
Spring Boot, PostgreSQL, Flyway and Testcontainers. No packaged CLI or GUI is provided.

## Build and run

Use OpenJDK 21 and Maven 3.9+. [Local toolchain settings](docs/reference.md#local-toolchain)
cover this checkout's ignored tools if Java/Maven are not on your PATH.

```bash
mvn clean verify
mvn org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
ER_CP="target/test-classes:target/classes:$(cat target/runtime-classpath.txt)"
java -cp "$ER_CP" io.eventreplay.example.SequenceGenerationExample \
  examples/order-payment.yaml > target/plan.json
java -cp "$ER_CP" io.eventreplay.example.orders.FailureReductionExample \
  target/reduction-demo > target/reduction.json
```

The examples write **JSON to stdout and readable summaries to stderr**. The reduction
directory contains original/reduced plans, the report, independent replay evidence
and single-removal checks. Test fixtures stay outside the framework JAR.

To exercise the correct database-backed application, follow the
[sample setup](samples/order-service/README.md) and [HTTP example](docs/reference.md#http-execution).
Use isolated state for each scenario; never reset development data.

## Test

```bash
mvn test
# With the rootless container environment configured in the sample guide:
mvn -f samples/order-service/pom.xml clean verify
```

Framework tests use local HTTP servers. Sample integration tests require real,
disposable PostgreSQL; unavailable infrastructure fails rather than skipping them.

A deterministic plan does not guarantee deterministic behaviour in an arbitrary
distributed system. Delivery is sequential and HTTP-only. Final-state checks can
miss transient failures; separate state GETs are not atomic. There is no Kafka,
parallel execution or generic database reset tool. [Engine reference](docs/reference.md)
explains timing and reduction guarantees; [sample design](docs/order-service.md)
explains transactions and event identity.
