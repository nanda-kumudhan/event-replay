# EventReplay

A Java testing engine for reproducing failures in local event-driven applications. It generates seeded delivery plans, replays saved plans over HTTP, checks business invariants and removes deliveries while preserving a selected failure.

## Features

- Strict YAML scenarios and immutable event payloads.
- Deterministic duplication, shuffling and delivery offsets, saved as JSON plans.
- Sequential loopback HTTP delivery with bounded requests and execution reports.
- Registered final-state invariants with pass, violation and inconclusive outcomes.
- Failure reduction with fresh-state evaluation and a single-removal audit.

## Demo

The test-only duplicate-capture fixture reduces this sequence:

```text
10 deliveries → 4 deliveries (60% reduction)
order.created → payment.authorised → payment.captured → payment.captured
retained input positions: [1, 3, 6, 9]
planned offsets:         [5, 15, 30, 45] ms
```

The failure is deliberately introduced in a test fixture, not discovered in the normal sample service. Each candidate starts with a fresh fixture. The target is `payments.no-double-capture` / `payments.captured-exceeds-authorised.v1` for `payment-demo-001`. The result is 1-minimal at fixed timing: every single removal stops reproducing that target. It is not proven globally shortest.

## Tech stack

Java 21, Maven, Jackson YAML/JSON and JUnit 5. The separate sample uses Spring Boot, PostgreSQL, JPA, Flyway and Testcontainers.

## Getting started

Install OpenJDK 21 and Maven 3.9+, then run from the repository root:

```bash
mvn clean verify
mvn org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
```

Maven installs the declared dependencies. Check `mvn --version` reports Java 21. If using this checkout's ignored tools, set `JAVA_HOME="$PWD/.tools/jdk-21"`, prepend `$JAVA_HOME/bin:$PWD/.tools/maven/bin` to `PATH`, and add `-Dmaven.repo.local=.tools/m2` to Maven commands.

There is no packaged CLI yet. The commands below run the implemented Java example entry points; the reduction demo needs no database or credentials.

## Usage

Generate a saved plan from the [order/payment YAML](examples/order-payment.yaml):

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment.yaml \
  > target/plan.json
```

Run the complete failure-reduction demonstration:

```bash
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.orders.FailureReductionExample target/reduction-demo \
  > target/reduction-demo-stdout.json
```

The output directory contains original/reduced plans, the reduction report, an independent saved-plan replay and fresh checks of every single removal. Test fixtures are excluded from the framework JAR.

To deliver plans to the correct database-backed application, follow the [sample setup](samples/order-service/README.md) and [saved-plan workflow](docs/reference.md#http-execution). Use isolated state for each independent scenario; never reset development data.

## Testing

```bash
mvn test
mvn clean verify
# Requires the container setup described in the sample README:
mvn -f samples/order-service/pom.xml clean verify
```

Framework tests use local JDK HTTP servers. Sample tests require disposable real PostgreSQL containers and fail if the container runtime is unavailable.

## Results

The controlled reduction removes six irrelevant deliveries while preserving duplicate capture. Independent replay and all four single-removal checks are performed by the demo. See [reduction conditions and outputs](docs/reference.md#failure-sequence-reduction) for budgets, caching and failure identity.

## Limitations

Deterministic plans do not guarantee deterministic behaviour in arbitrary distributed systems. Delivery is sequential and HTTP-only; state inspection and fresh-state provisioning are application-specific. Final-state checks can miss transient failures, and separate GETs are not an atomic snapshot. Budget compliance depends on the candidate evaluator honouring its contract. There is no Kafka adapter, concurrent execution or general database reset/provisioning tool.

[Reference](docs/reference.md) documents validation, timing and reduction contracts; [sample design](docs/order-service.md) explains transactions and event identity.
