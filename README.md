# EventReplay

An event-driven failure reproduction framework under development. ER-001
establishes the Java project and core event representation. Scenario parsing,
delivery, invariant checking and sequence reduction are not implemented.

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
There are no runtime dependencies or external services in this increment.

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
enforced. There is no event-type registry, business-schema validation or
serialisation layer yet. Any non-null `Instant` is accepted, including historical
timestamps useful for replay.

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
