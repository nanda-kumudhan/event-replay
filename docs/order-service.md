# Order service design

## Transactions and event identity

`OrderService.receive` runs in one JPA `READ_COMMITTED` transaction. Before reading
the ledger it obtains `pg_advisory_xact_lock(1487569137)`. This lock works across application instances, including requests for rows that do not yet exist. It serialises all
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

## Verification evidence

The original local persistence verification (1 December 2026) passed 58 sample tests against PostgreSQL 18.7. A packaged-JAR restart retained three accepted events and recognised duplicate capture. A separate 16-request concurrent capture produced one application and fifteen duplicate acknowledgements; SQL confirmed two paid orders, two captured payments at 12.50 and six accepted event IDs. These are functional checks, not throughput measurements.

`PersistenceTransactionTest` checks nanosecond identity, cross-instance duplicates, conflicts, competing capture IDs and database constraints. A test-only deferred trigger forces commit failure, verifies rollback and permits retry; it is excluded from migrations and the normal service.
