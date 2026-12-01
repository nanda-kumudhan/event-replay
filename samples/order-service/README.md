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

## HTTP interface

| Request | Result |
| --- | --- |
| `POST /events` | Process one JSON event; `200` with `{eventId, duplicate}`. |
| `GET /orders/{orderId}` | Immutable order snapshot. |
| `GET /payments/{paymentId}` | Immutable payment snapshot. |
| `GET /health` | `200` with `{"status":"UP"}`. |

Malformed JSON/envelopes and invalid payload fields return `400 INVALID_EVENT`.
Missing business entities return `404 NOT_FOUND`, unsupported event types return
`422 UNSUPPORTED_EVENT`, and conflicting identities or invalid state transitions
return `409 CONFLICT`. Errors contain `code` and an actionable `message`.
Envelope fields are required and unknown envelope fields are rejected. Timestamps
must be ISO-8601 strings with an explicit UTC offset; numeric epochs are rejected.
Duplicate JSON keys and trailing JSON documents are rejected.

With a fresh application running, execute these from the repository root:

```bash
curl -sS http://127.0.0.1:8080/health
curl -sS -H 'Content-Type: application/json' \
  --data-binary @samples/order-service/examples/order-created.json http://127.0.0.1:8080/events
curl -sS -H 'Content-Type: application/json' \
  --data-binary @samples/order-service/examples/payment-authorised.json http://127.0.0.1:8080/events
curl -sS -H 'Content-Type: application/json' \
  --data-binary @samples/order-service/examples/payment-captured.json http://127.0.0.1:8080/events
curl -sS http://127.0.0.1:8080/orders/order-demo-001
curl -sS http://127.0.0.1:8080/payments/payment-demo-001
# Repeating capture acknowledges the duplicate without increasing the amount.
curl -sS -H 'Content-Type: application/json' \
  --data-binary @samples/order-service/examples/payment-captured.json http://127.0.0.1:8080/events
```

The first two JSON files match the events in `../../examples/order-payment.yaml`.
The third adds full capture. Order and payment finish in `PAID` and `CAPTURED`
states with `capturedAmount: 12.50`. The repeated request returns
`"duplicate": true`. Changing only the capture event ID returns `409`.
Stop the application with Ctrl+C; restarting clears all test data and accepted
event IDs. Do not expose this unauthenticated sample outside localhost.

## Tests and scope

`mvn ... clean verify` above runs service unit tests, MockMvc controller tests,
and `@SpringBootTest` integration tests using real HTTP on a random localhost
port. Test services are reset between methods, HTTP clients close after use and
the integration context shuts down its server. None of the tests requires a
running service or external infrastructure.

The store is unbounded and loses all data on restart. There is no persistence,
authentication, real payment processing, partial capture or event ordering beyond
arrival order. Health reports process availability only. The framework's mutation,
generation and delivery engines remain outside ER-003.

Exercise: change the capture amount in a copy of the fixture, check the `409`
response, and verify that the authorised payment still has zero captured amount.
