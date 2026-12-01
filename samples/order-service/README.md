# Fictional order service

A local, in-memory application for EventReplay to test. This is an independent
Maven project: neither it nor the framework depends on the other's Java code.
Its `IncomingEvent` DTO accepts the framework's event envelope: `eventId`, `type`,
`timestamp` and an object `payload`. Spring Boot stays entirely in this directory.

Spring Boot 4.2.0 manages Spring MVC, embedded Tomcat, Jackson 3.1.8 and test
dependencies. Its Java/Maven requirements support the repository-local Java 21
and Maven 3.9 toolchain. The framework keeps its existing Jackson 2/JUnit 5 setup;
the sample uses Boot's independently managed Jackson 3/JUnit 6 setup.

From the repository root:

```bash
export JAVA_HOME="$PWD/.tools/jdk-21"
export PATH="$JAVA_HOME/bin:$PWD/.tools/maven/bin:$PATH"
mvn -Dmaven.repo.local="$PWD/.tools/m2" -f samples/order-service/pom.xml clean verify
java -jar samples/order-service/target/order-service-0.1.0-SNAPSHOT.jar
```

The server binds to `127.0.0.1:8080`. Each new process starts empty. There is no
database, external payment system or event execution engine.

## Business rules

| Event type | Required payload | Transition |
| --- | --- | --- |
| `order.created` | `orderId` | Absent order → `CREATED` |
| `payment.authorised` | `orderId`, `paymentId`, `amount`, `currency` | Order `CREATED` → `PAYMENT_AUTHORISED`; absent payment → `AUTHORISED` |
| `payment.captured` | Same fields as authorisation | Order `PAYMENT_AUTHORISED` → `PAID`; payment `AUTHORISED` → `CAPTURED` |

An order has one payment. Authorisation requires an existing order and an unused
payment ID. Capture requires the associated order/payment and the full authorised
amount and currency. Partial captures, refunds and reauthorisation are unsupported.
The authorisation defines the amount; no total is inferred from order items.

Amounts are JSON numbers stored as `BigDecimal`, positive, at most
`9999999999999999.99`, and supplied with at most two decimal places. No rounding
occurs. Currency is a three-uppercase-letter label; this sample does not validate
real currencies or their minor-unit conventions. Additional payload fields,
including the existing example's `items` and `note`, are accepted as inert
metadata and do not change business rules. All timestamps are supplied by callers;
arrival order determines execution, without consulting clocks or sorting events.

Event UUIDs identify deliveries independently of order/payment IDs. A successfully
processed event with the same ID and equivalent parsed envelope is acknowledged
as a duplicate without changing state, even after later transitions. Different
content under an accepted ID is a conflict. A second capture under a new event ID
is also a conflict: captured amounts are assigned once, never accumulated.
Failed events are not remembered and may be retried after prerequisites arrive.

The in-memory store and duplicate ledger share a lock for atomic processing.
Immutable state records are returned as snapshots; the incoming payload is copied
defensively. `OrderService.reset()` clears all three maps for tests and is not
exposed over HTTP. Tests use a new service or explicitly reset a context's store.
