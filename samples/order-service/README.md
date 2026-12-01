# Fictional order service

A local, PostgreSQL-backed application for EventReplay to test. This is an independent
Maven project: neither it nor the framework depends on the other's Java code.
Its `IncomingEvent` DTO accepts the framework's event envelope: `eventId`, `type`,
`timestamp` and an object `payload`. Spring Boot stays entirely in this directory.

Spring Boot 4.2.0 manages Spring MVC, embedded Tomcat, Jackson 3.1.8 and test
dependencies. Its Java/Maven requirements support the repository-local Java 21
and Maven 3.9 toolchain. The framework keeps its existing Jackson 2/JUnit 5 setup;
the sample uses Boot's independently managed Jackson 3/JUnit 6 setup.

## PostgreSQL setup

The sample's database foundation uses Boot-managed Hibernate 7.4.15.Final,
Flyway 12.11.0, PostgreSQL JDBC 42.7.14 and Testcontainers 2.0.5 with PostgreSQL
18.7. Flyway owns schema changes; Hibernate only validates the migrated schema.

From the repository root, copy `samples/order-service/.env.example` to
`samples/order-service/.env` and fill in a local database user and a generated
password. The example contains no credentials. Keep `.env` out of Git. With the
installed Docker Compose provider, first start the temporary rootless Podman API
process shown below and set `DOCKER_HOST` in the terminal running Compose/tests.

```bash
podman compose --env-file samples/order-service/.env \
  -f samples/order-service/compose.yaml up -d --wait
set -a
source samples/order-service/.env
set +a
```

The Compose project and named volume `eventreplay-order-service-data` are separate
from other projects. PostgreSQL binds to `127.0.0.1:55433`; the JDBC URL, port and
database name can be changed in the local environment file. PostgreSQL 18's data
volume mounts at `/var/lib/postgresql`. Stop it without deleting data:

```bash
podman compose --env-file samples/order-service/.env \
  -f samples/order-service/compose.yaml stop
```

Do not use `down -v` to stop development services. Flyway runs automatically on
application startup and records V1 in `flyway_schema_history`. Startup with
`--spring.main.web-application-type=none` also runs migrations without an HTTP
server. No Hibernate `create`, `update` or `create-drop` mode is used.

Tests start disposable PostgreSQL containers, not the development database. For
rootless Podman, run a temporary local API process in a separate terminal from
the repository root, then stop that process with Ctrl+C after testing:

```bash
podman system service --time=0 "unix://$PWD/.tools/er004-podman.sock"
```

In the test terminal:

```bash
export DOCKER_HOST="unix://$PWD/.tools/er004-podman.sock"
export TESTCONTAINERS_RYUK_DISABLED=true
```

The second setting follows Testcontainers' rootless Podman guidance. JUnit closes
the test containers explicitly. Testcontainers tests fail if the runtime is
unavailable; they do not silently skip or fall back to an in-memory database.

From the repository root:

```bash
export JAVA_HOME="$PWD/.tools/jdk-21"
export PATH="$JAVA_HOME/bin:$PWD/.tools/maven/bin:$PATH"
mvn -Dmaven.repo.local="$PWD/.tools/m2" -f samples/order-service/pom.xml clean verify
java -jar samples/order-service/target/order-service-0.1.0-SNAPSHOT.jar
```

The server binds to `127.0.0.1:8080`. There is no external payment system. The
framework's separate [saved-plan HTTP executor](../../README.md#http-execution)
can send the fictional fixtures to this application without adding a framework
dependency to the sample.

ER-007's [final-state checks](../../README.md#invariant-evaluation) inspect these
existing read endpoints without changing the service, its schema or its
transactions. Use isolated state with no concurrent writers during inspection.
Deliberately faulty HTTP fixtures live only in the framework's test sources;
the normal application contains no intentional business defects.

ER-008's [reduction verification](../../README.md#failure-sequence-reduction)
uses separate fresh PostgreSQL databases to confirm that both the longer input
and the four-delivery reproducer for a deliberately faulty fixture pass on this
correct application. The reducer consequently returns no failing reproducer.
No general-purpose reset endpoint, migration or fault mode was added here.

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

## Transactions and persistent identity

`OrderService.receive` runs in one JPA `READ_COMMITTED` transaction. Before reading
the ledger it obtains `pg_advisory_xact_lock(1487569137)`. This database-wide event
processing lock replaces the old JVM monitor and works across application
instances, including requests for rows that do not yet exist. It serialises all
event writes deliberately; this small sample makes no throughput claim. The lock
is released by PostgreSQL on commit or rollback, including a lost connection.

After the lock, the service reads the accepted envelope by UUID, checks for a
duplicate/conflict, applies the business transition and explicitly inserts the
accepted event. Spring commits before returning the receipt to the controller.
Business exceptions and database failures roll back all changes. Failed events
remain retryable. Accepted events are never merged/upserted over an existing ID.
Read endpoints return immutable record snapshots, not managed JPA entities.

Flyway V1 creates `orders`, `payments` and `processed_events`. Business IDs and
event UUIDs are separate primary keys. Unique payment/order links enforce one
payment per order; foreign keys also enforce that an order's linked payment
belongs to that order. The reverse link is deferred until commit to allow both
records to change atomically. State and monetary checks reject invalid rows.
Amounts use `numeric(18,2)` and `BigDecimal`; API validation rejects excess scale
before PostgreSQL can round it. The event UUID index handles duplicate lookup;
`processed_events.order_id` is indexed for inspection.

The ledger stores validated JSON payload text and the complete ISO `Instant`
string. This preserves nanoseconds and parsed JSON number types during identity
comparison; PostgreSQL timestamps alone have only microsecond precision.
There is no TTL or automatic pruning. Restarts keep both state and accepted IDs.
No reset or delete endpoint exists.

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

With an empty sample database and the application running, execute these from the
repository root (existing accepted fixtures instead return `duplicate: true`):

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
Stop the application with Ctrl+C. Restarting now retains all business state and
accepted event IDs. Do not expose this unauthenticated sample outside localhost.

To reproduce restart verification, stop only the application, leave PostgreSQL
running, then restart the same JAR with the same database environment settings.
Repeat the capture request above: it must return `duplicate: true`, and the two
GET requests must still show `PAID`, `CAPTURED` and `12.50`. Inspect persistence:

```bash
podman compose --env-file samples/order-service/.env -f samples/order-service/compose.yaml \
  exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  -c "SELECT order_id, state, captured_amount FROM orders;" \
  -c "SELECT payment_id, state, authorised_amount, captured_amount FROM payments;" \
  -c "SELECT event_id, event_type, order_id FROM processed_events;"'
```

## Tests and scope

After configuring the local toolchain and Podman socket, run the projects
separately from the repository root:

```bash
mvn -Dmaven.repo.local="$PWD/.tools/m2" clean verify
mvn -Dmaven.repo.local="$PWD/.tools/m2" -f samples/order-service/pom.xml clean verify
```

Sample regression tests now exercise real PostgreSQL instead of an in-memory
store. Each test class gets a fresh Testcontainers database, Flyway migration and
Hibernate validation. Only that disposable database is truncated between methods;
development data is never cleared. HTTP clients and integration contexts close
after use, and the container extension stops its containers. No H2 dependency or
fallback exists. The root framework tests still run without containers.

`PersistenceTransactionTest` covers accepted-envelope reloads, nanosecond identity,
cross-instance duplicates, conflicting identities, competing capture IDs and
database constraints. Its explicitly test-only deferred SQL trigger forces a
commit failure after verifying all capture writes, then checks rollback and a
successful retry. The trigger is never part of a migration or normal application.

The database and event ledger grow without automatic retention. The sample uses
one local database account for migrations and application access; separate roles
and authentication are outside this local demonstration. There is no real payment
processing, partial capture or event ordering beyond arrival order. Health reports
process availability only. The framework's mutation, generation and delivery
engines remain outside ER-004.

Exercise: change the capture amount in a copy of the fixture, check the `409`
response, and verify that the authorised payment still has zero captured amount.

ER-004 verification on 1 December 2026 used rootless Podman 6.2.1 and its Docker
Compose 5.8.0 provider. Both builds passed: 141 framework tests and 58 sample
tests, with real PostgreSQL 18.7 for all sample persistence checks. A packaged-JAR
restart retained the three accepted fixtures and recognised repeated capture.
A separate 16-request concurrent capture produced one application and fifteen
duplicate acknowledgements. SQL confirmed two paid orders, two captured payments
at 12.50 each and six distinct accepted event IDs. Temporary processes were
stopped; the local development volume was retained. These are verification
results for this revision, not a performance benchmark.
