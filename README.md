# EventReplay

An event-driven failure reproduction framework under development. ER-001 provides
immutable events; ER-002 adds immutable scenario definitions and validated YAML
loading. Mutation execution, delivery, invariant checking and sequence reduction
are not implemented.

## Development

Use OpenJDK 21 and Maven 3.9 or later on native Fedora. Check the active tools:

```bash
java -version
javac -version
mvn --version
```

If several JDKs are installed, set `JAVA_HOME` to your JDK 21 installation and put
`$JAVA_HOME/bin` first on `PATH`. Maven's version output should show Java 21.
The POM compiles with `--release 21` and runs JUnit 5 tests through Surefire.

```bash
mvn test
mvn clean verify
```

Production code belongs in `src/main/java`; tests belong in `src/test/java`.
Jackson YAML and Java Time support are aligned using the Jackson 2.23.0 BOM.
SnakeYAML 2.5 supplies low-level YAML syntax checks. No external services are used.

This checkout also has a locally downloaded OpenJDK 21.0.13.1 and Maven 3.9.16
under ignored `.tools/`. To use these without changing Fedora's system tools:

```bash
export JAVA_HOME="$PWD/.tools/jdk-21"
export PATH="$JAVA_HOME/bin:$PWD/.tools/maven/bin:$PATH"
mvn -Dmaven.repo.local=.tools/m2 clean verify
```

The `.tools/` downloads and dependency cache are local to this checkout and are
not included in Git. Other checkouts need their own JDK 21 and Maven installation.

## Event model

`io.eventreplay.core.Event` is a Java record containing:

| Field | Meaning |
| --- | --- |
| `eventId` | Required UUID identifying the event itself. |
| `type` | Required, non-blank string such as `order.created` or `shipment.delivered`. |
| `timestamp` | Required `Instant`, supplied by the caller for repeatability. |
| `payload` | Required map containing structured business data; an empty map is allowed. |

Business identifiers such as `orderId` and `paymentId` live in the payload.
Several events can refer to one order while having different event IDs. Callers
are responsible for assigning IDs; the record does not enforce global uniqueness.
`equals` and `hashCode` compare all four fields. Compare `eventId()` explicitly
when checking event identity; an ID alone does not imply equal event contents.

Construction validates the envelope and recursively copies payload maps and
lists into unmodifiable containers. Later changes to the input containers cannot
change the event or its hash code. Supported values are strings, booleans, null,
`Byte`, `Short`, `Integer`, `Long`, finite `Float`/`Double`, `BigInteger`,
`BigDecimal`, lists, and maps with non-null string keys. Numeric subclasses,
arbitrary objects, arrays, sets and cyclic containers are rejected rather than
retaining potentially mutable data. Numeric equality follows Java's normal
rules: for example, `1` and `1L` are different, as are `BigDecimal` values with
different scales. Missing envelope fields throw `NullPointerException`; blank
types and invalid payload content throw `IllegalArgumentException`.

Input containers must remain stable during construction. Copying is recursive
and intended for ordinary, bounded event payloads; no size or depth limit is
enforced. There is no event-type registry or business-schema validation. Any
non-null `Instant` is accepted, including historical timestamps useful for replay.

## Fictional example

After building, run the fixed order/payment example:

```bash
java -cp target/classes io.eventreplay.example.OrderEventsExample
```

`OrderEventsExample.events()` constructs an `order.created` event containing a
nested item list, then a `payment.authorised` event for the same fictional order.
The events have different event IDs, explicit timestamps and a fictional payment
ID. The example prints the records and performs no external calls.

To explore the identity rules, add an event with a new event ID and the same
`orderId`, then check that the two events are unequal while their order IDs match.

## YAML scenarios

See [examples/order-payment.yaml](examples/order-payment.yaml) for a complete,
fictional example. Every configuration field shown below is required:

```yaml
name: fictional order
seed: 42
events:
  - eventId: "00000000-0000-4000-8000-000000000001"
    type: order.created
    timestamp: "2026-01-01T12:00:00Z"
    payload: {orderId: order-demo-001}
mutations:
  shuffle: false
  duplicateCount: 0
  maxDelayMillis: 0
invariants: [orders.payment-consistent]
```

`name` must be non-blank and at most 128 characters. `seed` is a signed 64-bit
integer. `events` is a non-empty, ordered sequence of the existing `Event` records;
event IDs may repeat for intentional duplicate delivery. Timestamps must be
ISO-8601 strings with `Z` or an explicit UTC offset. Payloads use the event model's
structured maps, lists, scalars and nulls. Decimal values retain their scale.

The only mutation options are `shuffle` (boolean), `duplicateCount` (integer
0–100) and `maxDelayMillis` (integer 0–60000). These record intended shuffling,
additional copies per event and maximum delay; ER-002 does not apply them. Use
`false`, `0`, `0` to disable all options. Numeric and boolean strings are rejected
where configuration requires numbers or booleans.

`invariants` is a non-empty list of reference names, each starting with a letter
and containing only letters, digits, `.`, `_` or `-`, up to 128 characters.
References are stored without looking them up or evaluating expressions.

`new ScenarioLoader().load(path)` reads one UTF-8 YAML mapping, validates it and
returns an immutable `Scenario`. Unknown configuration fields (including event
and mutation fields), duplicate keys, tags, anchors, aliases, merge keys, complex
or non-string keys, and multiple documents are rejected. Payload property names
are otherwise unrestricted and remain inert data; no default typing, shell
execution or Java class construction from YAML names is enabled.

Files are limited to 1 MiB, nesting to 32 levels, scalars to 65,536 characters,
numbers to 128 characters and parsing to 50,000 YAML events. These limits apply to
files loaded through `ScenarioLoader`; programmatic `Event` construction keeps
its existing contract. Invalid syntax/configuration throws
`ScenarioValidationException` with a field path or line/column where available;
file access errors remain `IOException`.

To print the parsed example, prepare the runtime classpath and run the example
entry point (add `-Dmaven.repo.local=.tools/m2` to Maven when using the local cache):

```bash
mvn clean verify
mvn org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.ScenarioLoadingExample examples/order-payment.yaml
```

The loading flow is bounded file read → YAML structure check → strict Jackson
binding → record validation and immutable copies. As a small exercise, misspell
`duplicateCount` in a copy of the example and inspect the validation message.

## Sample application

ER-003 adds an isolated [fictional order service](samples/order-service/README.md)
under `samples/order-service`, with its own Maven POM and Spring Boot dependencies.
The framework's POM, source code and test configuration remain independent of
Spring. Build the framework and sample separately. The sample listens on
`127.0.0.1:8080` and processes order creation, payment authorisation and full payment
capture events. ER-004 persists orders, payments and accepted event identities in
PostgreSQL using JPA transactions and Flyway migrations. Its README documents
rootless Podman setup, transitions, transaction/concurrency decisions, test
isolation and restart verification. The reusable framework remains independent
of Spring Boot and JPA.
