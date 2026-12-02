# Fictional order service

A local PostgreSQL-backed application for EventReplay to test. It handles fictional order creation, payment authorisation and full capture. It is an independent Maven project and does not depend on the framework's Java code. The normal service has no intentional faults.

## Features

- Transactional order/payment transitions and persistent accepted-event identities.
- Duplicate acknowledgement without applying the same event twice; changed content under an accepted ID is a conflict.
- GET endpoints for order/payment state and process health.
- Flyway migrations and disposable real-PostgreSQL regression tests.

## Tech stack

Java 21, Maven 3.9+, Spring Boot, Spring MVC, JPA/Hibernate, PostgreSQL 18, Flyway and Testcontainers. The sample uses Boot-managed Jackson 3/JUnit 6; the framework uses Jackson 2/JUnit 5.

## Getting started

Run all commands from the repository root. Copy `samples/order-service/.env.example` to `.env` in the same directory and replace the user/password placeholders. Keep credentials out of Git.

For rootless Podman with the Docker Compose provider, start a private API process in a separate terminal and stop it with Ctrl+C when finished:

```bash
mkdir -p .tools
(umask 077; podman system service --time=0 "unix://$PWD/.tools/order-service-podman.sock")
```

In the application terminal:

```bash
export DOCKER_HOST="unix://$PWD/.tools/order-service-podman.sock"
podman compose --env-file samples/order-service/.env \
  -f samples/order-service/compose.yaml up -d --wait
set -a
source samples/order-service/.env
set +a
mvn -f samples/order-service/pom.xml package -DskipTests
java -jar samples/order-service/target/order-service-0.1.0-SNAPSHOT.jar
```

Maven installs declared dependencies. PostgreSQL binds to `127.0.0.1:55433`; the server binds to `127.0.0.1:8080`. Flyway migrates on startup; Hibernate validates the schema. The named volume `eventreplay-order-service-data` preserves state. Stop the database with the same Compose arguments and `stop`; do not remove the volume to run tests.

## Usage

With the application running, submit the three fixtures in order:

```bash
for event in order-created payment-authorised payment-captured; do
  curl --fail --silent -H 'Content-Type: application/json' \
    --data-binary "@samples/order-service/examples/$event.json" http://127.0.0.1:8080/events
done
curl --fail --silent http://127.0.0.1:8080/orders/order-demo-001
curl --fail --silent http://127.0.0.1:8080/payments/payment-demo-001
```

The order finishes `PAID`, payment `CAPTURED`, both with captured amount 12.50 GBP. Repeating capture returns `duplicate: true` without increasing the amount. Restart the JAR with the same database settings and repeat to verify persistence. Independent scenarios need separate fresh databases because fixtures reuse IDs. See [saved-plan execution](../../docs/reference.md#http-execution).

## Testing

With a working container runtime, from the repository root:

```bash
# Rootless Podman only; the test extension closes its disposable containers.
export TESTCONTAINERS_RYUK_DISABLED=true
mvn -f samples/order-service/pom.xml clean verify
```

Tests fail if containers are unavailable. They migrate their own databases and never clear development data. Use the root README's local toolchain settings if Java/Maven are under `.tools/`; use an absolute Maven cache path when building this subproject.

## Behaviour and limitations

`POST /events` returns 200 with `{eventId, duplicate}`. `GET /orders/{id}`, `/payments/{id}` and `/health` expose snapshots/health. Invalid JSON or fields return 400, missing entities 404, conflicts 409 and unsupported event types 422. Timestamps need explicit offsets; duplicate JSON keys, trailing documents and unknown envelope fields are rejected. Extra payload metadata is inert.

Authorisation needs an existing order and unused payment ID. Capture needs the linked authorised payment, exact amount and currency. Amounts are positive `BigDecimal` values, at most 9999999999999999.99 with at most two decimal places; no rounding occurs. Currency is a three-uppercase-letter label, not real-currency validation. Arrival order determines processing. Failed events remain retryable.

There is no real payment system, partial capture, refund, authentication or reset endpoint. Keep it local. Writes are deliberately serialised; state and the accepted-event ledger grow without automatic pruning. Health reports process availability, not database readiness. [Design notes](../../docs/order-service.md) explain transaction locking, identity precision and retained verification evidence.
